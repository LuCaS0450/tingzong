package cn.musicpilgrimage.app.performance

import kotlin.math.abs

internal enum class Judgment { WAITING, HOLDING, PERFECT, GOOD, MISSED, PARTIAL }
internal data class TargetProgress(var judgment:Judgment=Judgment.WAITING,var startedUs:Long=0,var heldUs:Long=0,var holdingFromUs:Long?=null,var attack:Judgment=Judgment.WAITING)
internal data class Hit(val target:Target,val judgment:Judgment)

internal fun firstCandidateIndex(targets: List<Target>, onsetFloorUs: Long): Int {
    var low = 0
    var high = targets.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (targets[mid].onsetUs < onsetFloorUs) low = mid + 1 else high = mid
    }
    return low
}

/** Music time is supplied by Oboe. Wall time never advances notes or hold progress. */
internal class RhythmJudge(val targets:List<Target>,val progress:List<TargetProgress> = List(targets.size){TargetProgress()},val speed:Double=1.0) {
    var combo=0
    var bestCombo=0
    var wrongInputs=0
    private var paused=false
    init {require(progress.size==targets.size && speed>0 && speed.isFinite())}
    private val goodWindow=(220_000*speed).toLong()
    private val perfectWindow=(90_000*speed).toLong()
    private val lanes = targets.groupBy { it.lane }
    private val holding = targets.filterTo(ArrayList()) { progress[it.id].judgment == Judgment.HOLDING }
    private val due = ArrayList<Int>()
    private var expiryCursor = 0
    private val changes = sortedSetOf<Int>()
    val changedIds: Set<Int> get() = changes
    fun acknowledgeChanges() = changes.clear()
    fun activeHolds(): List<Target> = holding.sortedBy { it.id }
    var holdRevision = 0L
        private set
    private fun points(grade: Judgment) = when (grade) {
        Judgment.PERFECT -> 1000
        Judgment.GOOD -> 700
        Judgment.PARTIAL -> 350
        else -> 0
    }
    private var earned = progress.sumOf { points(it.judgment) }
    private fun mark(target: Target, grade: Judgment) {
        val row = progress[target.id]
        earned += points(grade) - points(row.judgment)
        row.judgment = grade
        changes.add(target.id)
        if (target.hold) holdRevision++
    }

    private fun nearest(lane: Int, time: Long, flickOnly: Boolean = false): Target? {
        val notes = lanes[lane] ?: return null
        val low = firstCandidateIndex(notes, time - goodWindow)
        var best: Target? = null
        var distance = Long.MAX_VALUE
        for (index in low until notes.size) {
            val note = notes[index]
            if (note.onsetUs > time + goodWindow) break
            if (progress[note.id].judgment != Judgment.WAITING || (flickOnly && !note.flick)) continue
            val delta = abs(note.onsetUs - time)
            if (delta < distance) { best = note; distance = delta }
        }
        return best
    }
    private fun success(){combo++;bestCombo=maxOf(bestCombo,combo)}
    fun isFlickPending(lane:Int,musicUs:Long):Boolean {
        if(paused)return false
        val target=nearest(lane,musicUs)
        return target?.flick==true
    }
    fun down(lane:Int,musicUs:Long):Hit? {
        if(paused)return null
        tick(musicUs)
        val target=nearest(lane,musicUs)
        if(target==null){wrongInputs++;combo=0;return null}
        // Flick targets wait for swipe displacement without penalizing the initial finger touch.
        if(target.flick)return null
        val grade=if(abs(target.onsetUs-musicUs)<=perfectWindow)Judgment.PERFECT else Judgment.GOOD
        val row=progress[target.id];row.startedUs=musicUs;row.attack=grade
        if(target.hold){mark(target,Judgment.HOLDING);holding.add(target);row.holdingFromUs=maxOf(musicUs,target.onsetUs)}
        else {mark(target,grade);success()}
        return Hit(target,grade)
    }
    fun flick(lane:Int,musicUs:Long,touchDownUs:Long?=null):Hit? {
        if(paused)return null
        tick(musicUs)
        val atSwipe = nearest(lane,musicUs,flickOnly=true)
        val atTouch = touchDownUs?.let { nearest(lane,it,flickOnly=true) }
        val target = when {
            atSwipe == null -> atTouch
            atTouch == null -> atSwipe
            else -> {
                val swipeDelta = abs(atSwipe.onsetUs-musicUs)
                val touchDelta = abs(atTouch.onsetUs-touchDownUs)
                if (touchDelta < swipeDelta || (touchDelta == swipeDelta && atTouch.id < atSwipe.id)) atTouch else atSwipe
            }
        } ?: return null
        val bestDelta=minOf(abs(target.onsetUs-musicUs), touchDownUs?.let{abs(target.onsetUs-it)} ?: Long.MAX_VALUE)
        val grade=if(bestDelta<=perfectWindow)Judgment.PERFECT else Judgment.GOOD
        val row=progress[target.id];row.startedUs=musicUs;row.attack=grade;mark(target,grade)
        success()
        return Hit(target,grade)
    }
    fun up(lane:Int,musicUs:Long):Target? {
        if(paused)return null
        val target=holding.filter { it.lane==lane }.minByOrNull { it.id } ?: return null
        finishHold(target,musicUs);return target
    }
    private fun finishHold(target:Target,musicUs:Long) {
        val row=progress[target.id]
        row.holdingFromUs?.let{row.heldUs+=(minOf(musicUs,target.endUs)-it).coerceAtLeast(0)}
        row.holdingFromUs=null
        holding.remove(target)
        mark(target,if(row.heldUs.toDouble()/target.durationUs>=.8)row.attack else Judgment.PARTIAL)
        if(row.judgment in listOf(Judgment.PERFECT,Judgment.GOOD))success()else combo=0
    }
    fun heldFraction(target:Target,musicUs:Long):Float {
        val row=progress[target.id]
        val active=row.holdingFromUs?.let{(minOf(musicUs,target.endUs)-it).coerceAtLeast(0)} ?: 0L
        return ((row.heldUs+active).toDouble()/target.durationUs).toFloat().coerceIn(0f,1f)
    }
    fun tick(musicUs:Long) {
        if(paused)return
        while (expiryCursor < targets.size && musicUs > targets[expiryCursor].onsetUs + goodWindow) {
            val id = targets[expiryCursor++].id
            if (progress[id].judgment == Judgment.WAITING) due.add(id)
        }
        for (i in holding.indices) {
            val target = holding[i]
            if (musicUs >= target.endUs) due.add(target.id)
        }
        // Misses and completed holds on the same frame must update combo in chart order.
        if (due.isEmpty()) return
        due.sort()
        for (id in due) {
            if (progress[id].judgment == Judgment.HOLDING) finishHold(targets[id],musicUs)
            else { mark(targets[id],Judgment.MISSED); combo=0 }
        }
        due.clear()
    }
    /** Interrupted holds replay with a short musical lead-in; resolved notes never change. */
    fun pause(musicUs:Long):Long {
        if(!paused)tick(musicUs)
        val interrupted=holding.toList()
        holding.clear()
        interrupted.forEach {target->progress[target.id].apply {
            expiryCursor=minOf(expiryCursor,target.id)
            mark(target,Judgment.WAITING);startedUs=0;heldUs=0;holdingFromUs=null;attack=Judgment.WAITING
        }}
        paused=true
        return interrupted.minOfOrNull{(it.onsetUs-2_000_000).coerceAtLeast(0)} ?: musicUs
    }
    fun resume(musicUs:Long) {
        paused=false
    }
    fun score():Int {
        return if(targets.isEmpty())0 else ((earned-wrongInputs*100).coerceAtLeast(0).toLong()*100000/(targets.size*1000L)).toInt()
    }
}
