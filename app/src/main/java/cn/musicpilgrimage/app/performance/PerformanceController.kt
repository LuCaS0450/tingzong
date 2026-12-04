package cn.musicpilgrimage.app.performance

import android.app.Application
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import java.util.UUID
import java.io.File
import cn.musicpilgrimage.app.design.AppPreferences

internal enum class PlayMode { PLAY, LISTEN, PRACTICE, COMPARE }
internal enum class PlayState { LOADING, READY, STARTING, PLAYING, PAUSED, RECOVERING, AUDIO_FAILED, FINISHED, FAILED }
internal data class PlayOptions(val difficulty:Int=2,val mode:PlayMode=PlayMode.PLAY,
    val section:Int?=null,val loop:Boolean=false) {
    // Playback is always the release speed, including listening and section practice.
    val speed:Double get()=1.0
    init {require(difficulty in 1..2);require(mode==PlayMode.PRACTICE || (section==null && !loop))}
    val storageKey get()=if(mode==PlayMode.PRACTICE) "practice:$section:1.0:$loop"
        else if(mode==PlayMode.COMPARE) "compare:1.0" else mode.name.lowercase()
}
internal enum class FeedbackKind(val label:String,val success:Boolean) {
    TAP("正好",true), FLICK("轻划",true), HOLD_START("按住",true), HOLD_COMPLETE("长按完成",true),
    HOLD_BREAK("松早了",false), MISS("错过",false), EMPTY("未接住",false)
}
internal data class MusicFeedback(
    val lane:Int,
    val atUs:Long,
    val kind:FeedbackKind,
    val grade:Judgment=Judgment.WAITING,
    val angleRad:Float=-1.5707964f,
    val chordPartnerLane:Int?=null,
) {
    val label get()=when {
        kind==FeedbackKind.TAP && grade==Judgment.GOOD -> "接住"
        kind==FeedbackKind.FLICK && grade==Judgment.PERFECT -> "轻划"
        kind==FeedbackKind.FLICK && grade==Judgment.GOOD -> "划中"
        else -> kind.label
    }
}
internal data class PerformanceUi(val state:PlayState=PlayState.LOADING,val positionUs:Long=0,
    val countIn:Int=0,val score:Int=0,val combo:Int=0,val bestCombo:Int=0,
    val judgments:List<Judgment> = emptyList(),
    val feedbacks:List<MusicFeedback> = emptyList(),val message:String?=null,val saved:Boolean=false,
    val highestScore:Int?=null,val newRecord:Boolean=false,val activeHolds:List<Target> = emptyList())

/** Control and judgments run on Main. Only sample decoding and Room writes leave that thread. */
internal class PerformanceController(application:Application,val song:SongPackage,val owner:String,
    val options:PlayOptions,private val localAudioDirectory:File?=null,private val respectMute:Boolean=false):AndroidViewModel(application) {
    private val dao=LibraryDatabase.open(application).performance()
    private val writes=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val writeQueue=Channel<Pair<suspend ()->Unit,CompletableDeferred<Unit>>>(Channel.UNLIMITED)
    private val mutableUi=MutableStateFlow(PerformanceUi())
    private val framePositionState = mutableLongStateOf(options.section?.let{song.sections[it].startUs} ?: 0L)
    internal val framePositionUs: State<Long> get() = framePositionState
    /**
     * Collectors (Compose UI) only recompose on semantic changes & whole-second ticks,
     * while direct `.value` readers always observe the exact live audio clock position.
     */
    val ui: kotlinx.coroutines.flow.StateFlow<PerformanceUi> = object : kotlinx.coroutines.flow.StateFlow<PerformanceUi> by mutableUi {
        override val value: PerformanceUi
            get() {
                val base = mutableUi.value
                val livePos = framePositionState.longValue
                return if (base.state == PlayState.PLAYING && livePos != base.positionUs) base.copy(positionUs = livePos) else base
            }
    }
    internal fun audioOutputPeak():Float?=piano?.let{it.outputPeak(it.handle)}
    val startUs=options.section?.let{song.sections[it].startUs} ?: 0L
    val endUs=options.section?.let{song.sections[it].endUs} ?: song.durationUs
    val targets=if(options.mode==PlayMode.LISTEN)emptyList() else song.targets(options.difficulty)
        .filter{it.onsetUs>=startUs && it.onsetUs<endUs}.mapIndexed{i,t->t.copy(id=i)}
    internal val maxHoldDurationUs: Long = targets.maxOfOrNull { if (it.hold) it.endUs - it.onsetUs else 0L } ?: 0L
    private var publishedJudge: RhythmJudge? = null
    private var lastPublishedSecond = -1L
    private var judge=RhythmJudge(targets,speed=options.speed)
    private var piano:NativePiano?=null
    private var attempt=UUID.randomUUID().toString()
    private var revision=0L
    private var persistedAtUs=startUs
    private var checkpointedHoldRevision = 0L
    private var shouldRestoreHolds=false
    private var cleared=false
    private var initialized=false
    private var startGeneration=0
    private var muted=respectMute
    private var resultSaving=false
    private val preferences=AppPreferences(application)
    private val focus=PlaybackAudioSession(application){pause("音乐已暂停")}

    private fun chartPositionUs(rawPositionUs:Long):Long = rawPositionUs.coerceIn(startUs, endUs)

    init {
        viewModelScope.launch {
            preferences.changes.collect { value ->
                if(respectMute) {
                    muted=value.muted
                    piano?.let{it.setMuted(it.handle,muted)}
                }
            }
        }
        writes.launch {
            for((block,done) in writeQueue) {
                try {block();done.complete(Unit)} catch(error:Exception) {
                    done.completeExceptionally(error)
                    withContext(Dispatchers.Main.immediate) {
                        if(!cleared)mutableUi.value=mutableUi.value.copy(message="本次记录尚未保存，请重试",saved=false)
                    }
                }
            }
            writes.cancel()
        }
        viewModelScope.launch {
            var loaded:NativePiano?=null
            try {
                // A single loader owns the stopped native engine until it is handed to Main.
                val bestDeferred = async(Dispatchers.IO) { dao.bestResult(owner,song.id,options.difficulty)?.score }
                val savedDeferred = async(Dispatchers.IO) { dao.checkpoint(owner,song.id,song.version,options.difficulty,options.storageKey) }
                withContext(Dispatchers.IO) {
                    val engine=NativePiano();loaded=engine
                    loadAudio(engine)
                }
                ensureActive()
                piano=loaded;loaded=null
                piano?.let{it.setMuted(it.handle,muted)}
                val previousBest=bestDeferred.await()
                mutableUi.value=mutableUi.value.copy(highestScore=previousBest)
                val saved=savedDeferred.await()
                val restoredJudge = saved?.let {
                    runCatching {
                        require(it.positionUs in startUs..endUs)
                        CheckpointCodec.decode(targets, it.snapshot, options.speed)
                    }.getOrNull()
                }
                if(saved!=null && restoredJudge!=null) {
                    judge=restoredJudge
                    val restoredPosition=judge.pause(saved.positionUs).coerceIn(startUs,endUs)
                    attempt=saved.attemptId;revision=saved.revision;persistedAtUs=restoredPosition
                    publish(PlayState.PAUSED,restoredPosition,
                        if(restoredPosition!=saved.positionUs)"上次的长按已回退，继续后重新演奏" else "可以继续上次的旅程",true)
                } else {
                    if (saved != null) {
                        dao.removeCheckpoint(owner, saved.attemptId)
                        dao.closeRun(owner, saved.attemptId)
                    }
                    publish(PlayState.READY,startUs)
                }
                initialized=true
            } catch(cancel:CancellationException) {throw cancel}
            catch(error:Exception) {
                piano?.close();piano=null
                android.util.Log.w("PerformancePlayback", "Unable to load the song", error)
                mutableUi.value=PerformanceUi(PlayState.FAILED,message="这首歌暂时无法播放，请再试一次")
            } finally {loaded?.close()}
        }
    }

    private fun loadAudio(engine:NativePiano) {
        val application=getApplication<Application>()
        if(song.recording!=null)song.recording.load(application,song,engine,options.speed,localAudioDirectory)
        else {
            PianoSamples.load(application,engine)
            val events=song.nativeEvents()
            song.events.forEach{event->events[event.id*5+4]=0.0}
            check(engine.setScore(engine.handle,events)){"音乐资源无法读取"}
        }
    }

    /** A failed Oboe stream cannot restart. Recreate it, then wait for an explicit Continue. */
    private fun recoverAudioOutput() {
        if(!initialized || cleared || mutableUi.value.state==PlayState.RECOVERING)return
        pause("声音输出中断，进度已保留")
        val position=mutableUi.value.positionUs
        startGeneration++
        focus.abandon();piano?.close();piano=null
        publish(PlayState.RECOVERING,position,"正在恢复声音，进度已保留")
        viewModelScope.launch {
            var loaded:NativePiano?=null
            try {
                withContext(Dispatchers.IO) {
                    val engine=NativePiano();loaded=engine
                    loadAudio(engine)
                }
                ensureActive()
                piano=loaded;loaded=null
                piano?.let{it.setMuted(it.handle,muted)}
                publish(PlayState.PAUSED,position,"声音已恢复，点击继续演奏")
            } catch(cancel:CancellationException){throw cancel}
            catch(error:Exception) {
                piano?.close();piano=null
                publish(PlayState.AUDIO_FAILED,position,"声音暂时无法恢复，进度已保留，请重试")
            } finally {loaded?.close()}
        }
    }

    private fun enqueue(block:suspend ()->Unit):CompletableDeferred<Unit> {
        val done=CompletableDeferred<Unit>()
        if(!writeQueue.trySend(block to done).isSuccess)done.completeExceptionally(IllegalStateException("存储队列已关闭"))
        return done
    }
    internal fun heldFractionAt(target: Target, positionUs: Long): Float =
        if (target.hold) judge.heldFraction(target, positionUs) else 0f

    private fun publish(
        state:PlayState,
        position:Long,
        message:String?=null,
        saved:Boolean=false,
        countInOverride:Int?=null,
        extraFeedback:MusicFeedback?=null,
        resetNewRecord:Boolean=false,
    ) {
        framePositionState.longValue = position
        val previous=mutableUi.value
        val progress = judge.progress
        val replaceAll = publishedJudge !== judge
        val changedIds = judge.changedIds
        val judgments = when {
            replaceAll -> progress.map { it.judgment }
            changedIds.isEmpty() -> previous.judgments
            else -> previous.judgments.toMutableList().apply {
                for (i in changedIds) this[i] = progress[i].judgment
            }
        }
        var transitions: MutableList<MusicFeedback>? = null
        val trackTransitions = state == PlayState.PLAYING && previous.state == PlayState.PLAYING
        for (i in changedIds) {
            val after = progress[i].judgment
            if (trackTransitions && !replaceAll) {
                val before = previous.judgments[i]
                if (before != after) {
                    val kind = when {
                        before == Judgment.WAITING && after == Judgment.MISSED -> FeedbackKind.MISS
                        before == Judgment.HOLDING && (after == Judgment.PERFECT || after == Judgment.GOOD) -> FeedbackKind.HOLD_COMPLETE
                        before == Judgment.HOLDING && after == Judgment.PARTIAL -> FeedbackKind.HOLD_BREAK
                        else -> null
                    }
                    if (kind != null) {
                        val list = transitions ?: ArrayList<MusicFeedback>(4).also { transitions = it }
                        list.add(MusicFeedback(targets[i].lane, position, kind, after))
                    }
                }
            }
        }
        publishedJudge = judge
        judge.acknowledgeChanges()
        val feedbacks = if (state == PlayState.PLAYING) {
            val active = if (previous.feedbacks.isEmpty() && transitions == null && extraFeedback == null) {
                emptyList()
            } else {
                val merged = ArrayList<MusicFeedback>(previous.feedbacks.size + (transitions?.size ?: 0) + if (extraFeedback != null) 1 else 0)
                for (fb in previous.feedbacks) {
                    if (position - fb.atUs in 0..700_000) merged.add(fb)
                }
                transitions?.let { merged.addAll(it) }
                extraFeedback?.let { merged.add(it) }
                val cap = if (extraFeedback != null) 12 else 8
                if (merged.size > cap) merged.subList(merged.size - cap, merged.size) else merged
            }
            active
        } else emptyList()
        lastPublishedSecond = position / 1_000_000L
        mutableUi.value = previous.copy(
            state = state,
            positionUs = position,
            countIn = countInOverride ?: previous.countIn,
            score = judge.score(),
            combo = judge.combo,
            bestCombo = judge.bestCombo,
            judgments = judgments,
            activeHolds = judge.activeHolds(),
            feedbacks = feedbacks,
            message = message,
            saved = saved,
            newRecord = if (resetNewRecord) false else previous.newRecord,
        )
    }
    private fun snapshot(position: Long): () -> PerformanceCheckpoint {
        val nextRevision = ++revision
        val attemptId = attempt
        val timestamp = System.currentTimeMillis()
        val encode = CheckpointCodec.capture(judge, position)
        checkpointedHoldRevision = judge.holdRevision
        return {
            PerformanceCheckpoint(owner,song.id,song.version,options.difficulty,options.storageKey,
                attemptId,position,encode(),timestamp,nextRevision)
        }
    }
    private fun saveProgress(position:Long) {
        persistedAtUs=position
        val checkpoint = snapshot(position)
        enqueue { dao.save(checkpoint()) }
    }
    fun start() {
        if(initialized && mutableUi.value.state==PlayState.AUDIO_FAILED){recoverAudioOutput();return}
        if(!initialized || mutableUi.value.state !in listOf(PlayState.READY,PlayState.PAUSED))return
        val engine=piano ?: return
        if(engine.failed(engine.handle)){recoverAudioOutput();return}
        if(!focus.acquire()){mutableUi.value=mutableUi.value.copy(message="另一段音频正在播放，请稍后再试");return}
        val position=judge.pause(mutableUi.value.positionUs).coerceIn(startUs,endUs)
        persistedAtUs=position
        shouldRestoreHolds=true
        val checkpoint = snapshot(position)
        val generation=++startGeneration
        publish(PlayState.STARTING,position)
        // The active attempt and first checkpoint are durable before audio is started.
        viewModelScope.launch {
          try {
            enqueue {
                val row = checkpoint()
                dao.activate(PerformanceRun(owner,song.id,song.version,options.difficulty,options.storageKey,row.attemptId))
                dao.save(row)
            }.await()
            if(cleared || generation!=startGeneration || mutableUi.value.state!=PlayState.STARTING)return@launch
            if(engine.start(engine.handle,position/1e6,endUs/1e6,options.speed,
                    0,60.0,3)) {
                publish(PlayState.PLAYING,position,countInOverride=3)
            } else if(engine.failed(engine.handle)){recoverAudioOutput()}
            else {focus.abandon();publish(PlayState.PAUSED,position,"音频输出暂时不可用，请稍后重试")}
          } catch(cancel:CancellationException){throw cancel}
          catch(error:Exception){focus.abandon();publish(PlayState.PAUSED,position,"本次记录尚未保存，请重试")}
        }
    }
    /** Called each visual frame; the visual frame timestamp never becomes music time. */
    fun frame() {
        val currentUi = mutableUi.value
        if (currentUi.state != PlayState.PLAYING) return
        val engine = piano ?: return
        val rawPosition = engine.position(engine.handle).coerceAtMost(endUs)
        val chartPosition = chartPositionUs(rawPosition)
        val count = engine.counting(engine.handle)
        if (engine.failed(engine.handle)) { recoverAudioOutput(); return }
        if (count == 0 && shouldRestoreHolds) {
            shouldRestoreHolds = false; judge.resume(chartPosition)
        }
        if (count == 0) judge.tick(chartPosition)

        // Always update the lightweight draw-phase clock without triggering full-screen recomposition.
        framePositionState.longValue = chartPosition

        val feedbackExpired = currentUi.feedbacks.isNotEmpty() &&
            currentUi.feedbacks.any { chartPosition - it.atUs !in 0..700_000 }
        val secondChanged = (chartPosition / 1_000_000L) != lastPublishedSecond
        val needsUiPublish = judge.changedIds.isNotEmpty() ||
            count != currentUi.countIn ||
            judge.score() != currentUi.score ||
            judge.combo != currentUi.combo ||
            feedbackExpired ||
            secondChanged
        if (needsUiPublish) {
            publish(PlayState.PLAYING, chartPosition, countInOverride = count)
        }
        if (checkpointedHoldRevision != judge.holdRevision || rawPosition - persistedAtUs >= 2_000_000) saveProgress(rawPosition)
        if (count == 0 && !engine.isPlaying(engine.handle)) {
            if (rawPosition >= endUs - 20_000) finish() else pause("音乐已暂停")
        }
    }
    private fun chordPartnerLane(hitTarget: Target): Int? {
        val first = firstCandidateIndex(targets, hitTarget.onsetUs)
        val partner = if (first == hitTarget.id) first + 1 else first
        return targets.getOrNull(partner)?.takeIf { it.onsetUs == hitTarget.onsetUs }?.lane
    }

    internal fun currentChartPositionUs():Long {
        val engine=piano ?: return mutableUi.value.positionUs
        return chartPositionUs(engine.position(engine.handle))
    }

    fun down(lane:Int):Boolean {
        if(mutableUi.value.state!=PlayState.PLAYING || mutableUi.value.countIn>0 || options.mode==PlayMode.LISTEN)return false
        val engine=piano ?: return false
        val rawPosition=engine.position(engine.handle)
        val chartPosition=chartPositionUs(rawPosition)
        if(judge.isFlickPending(lane,chartPosition)) {
            publish(PlayState.PLAYING,chartPosition)
            return false
        }
        val hit=judge.down(lane,chartPosition)
        val kind=when {hit==null->FeedbackKind.EMPTY;hit.target.hold->FeedbackKind.HOLD_START;else->FeedbackKind.TAP}
        val partner=hit?.target?.let(::chordPartnerLane)
        publish(PlayState.PLAYING,chartPosition,
            extraFeedback=MusicFeedback(lane,chartPosition,kind,hit?.judgment ?: Judgment.WAITING,chordPartnerLane=partner))
        if(checkpointedHoldRevision!=judge.holdRevision)saveProgress(rawPosition)
        return hit!=null
    }
    fun flick(lane:Int,angleRad:Float,touchDownChartUs:Long?=null):Boolean {
        if(mutableUi.value.state!=PlayState.PLAYING || mutableUi.value.countIn>0 || options.mode==PlayMode.LISTEN)return false
        val engine=piano ?: return false
        val rawPosition=engine.position(engine.handle)
        val chartPosition=chartPositionUs(rawPosition)
        val hit=judge.flick(lane,chartPosition,touchDownChartUs) ?: return false
        val partner=chordPartnerLane(hit.target)
        publish(PlayState.PLAYING,chartPosition,
            extraFeedback=MusicFeedback(lane,chartPosition,FeedbackKind.FLICK,hit.judgment,angleRad=angleRad,chordPartnerLane=partner))
        if(checkpointedHoldRevision!=judge.holdRevision)saveProgress(rawPosition)
        return true
    }
    fun up(lane:Int) {
        if(mutableUi.value.state!=PlayState.PLAYING || mutableUi.value.countIn>0)return
        val engine=piano ?: return
        val rawPosition=engine.position(engine.handle)
        val chartPosition=chartPositionUs(rawPosition)
        judge.up(lane,chartPosition)
        publish(PlayState.PLAYING,chartPosition)
        if(checkpointedHoldRevision!=judge.holdRevision)saveProgress(rawPosition)
    }
    fun pause(reason:String?=null) {
        startGeneration++
        if(!initialized || mutableUi.value.state !in listOf(PlayState.PLAYING,PlayState.STARTING,PlayState.PAUSED,PlayState.READY))return
        val engine=piano ?: return
        if(mutableUi.value.state==PlayState.READY)return
        engine.pause(engine.handle)
        val sourcePosition=if(mutableUi.value.state in listOf(PlayState.STARTING,PlayState.PAUSED))mutableUi.value.positionUs
            else engine.position(engine.handle).coerceAtMost(endUs)
        val position=judge.pause(sourcePosition).coerceIn(startUs,endUs)
        persistedAtUs=position;focus.abandon()
        val message=reason ?: if(position!=sourcePosition)"长按已回退，继续后重新演奏"
            else if(mutableUi.value.state==PlayState.PAUSED)mutableUi.value.message else null
        publish(PlayState.PAUSED,position,message,countInOverride=0)
        val checkpoint = snapshot(position)
        enqueue {
            val row = checkpoint()
            dao.save(row)
            withContext(Dispatchers.Main.immediate) {
                if(!cleared && attempt==row.attemptId && revision==row.revision && mutableUi.value.state==PlayState.PAUSED)
                    mutableUi.value=mutableUi.value.copy(saved=true)
            }
        }
    }
    fun retrySave() {
        if(mutableUi.value.state==PlayState.FINISHED)persistResult() else pause()
    }
    fun restart() {
        if(!initialized)return
        startGeneration++
        piano?.let{it.pause(it.handle)};focus.abandon()
        attempt=UUID.randomUUID().toString();revision=0;persistedAtUs=startUs
        judge=RhythmJudge(targets,speed=options.speed);shouldRestoreHolds=false
        publish(PlayState.READY,startUs,countInOverride=0,resetNewRecord=true)
        val checkpoint = snapshot(startUs)
        enqueue {
            val row = checkpoint()
            dao.activate(PerformanceRun(owner,song.id,song.version,options.difficulty,options.storageKey,row.attemptId))
            dao.save(row)
        }
    }
    private fun finish() {
        piano?.let{it.pause(it.handle)};focus.abandon();judge.tick(endUs)
        if(options.mode==PlayMode.PRACTICE && options.loop){restart();start();return}
        publish(PlayState.FINISHED,endUs,countInOverride=0)
        persistResult()
    }
    private fun persistResult() {
        if(resultSaving || mutableUi.value.saved)return
        resultSaving=true
        val thisAttempt=attempt
        val row=PerformanceResult(owner,thisAttempt,song.id,song.version,options.difficulty,judge.score(),judge.bestCombo,
            judge.progress.count{it.judgment==Judgment.PERFECT},judge.progress.count{it.judgment==Judgment.GOOD},
            judge.progress.count{it.judgment in listOf(Judgment.MISSED,Judgment.PARTIAL)},System.currentTimeMillis())
        viewModelScope.launch {
          try {
            var outcome:PerformanceSaveOutcome?=null
            enqueue {
                if(options.mode==PlayMode.PLAY)outcome=dao.finish(row)
                else {dao.removeCheckpoint(owner,thisAttempt);dao.closeRun(owner,thisAttempt)}
            }.await()
            if(!cleared && attempt==thisAttempt)mutableUi.value=mutableUi.value.copy(saved=true,message=null,
                highestScore=outcome?.highestScore ?: mutableUi.value.highestScore,newRecord=outcome?.newRecord==true)
          } catch(cancel:CancellationException){throw cancel}
          catch(error:Exception){if(!cleared&&attempt==thisAttempt)mutableUi.value=mutableUi.value.copy(message="本次记录尚未保存，请重试",saved=false)}
          finally {resultSaving=false}
        }
    }
    override fun onCleared() {
        pause();cleared=true;focus.close();piano?.close();piano=null
        // Queued writes finish independently of the screen lifecycle; then release their scope.
        writeQueue.close()
    }
}
