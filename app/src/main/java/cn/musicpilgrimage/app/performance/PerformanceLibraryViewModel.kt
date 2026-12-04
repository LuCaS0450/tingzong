package cn.musicpilgrimage.app.performance

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cn.musicpilgrimage.app.BuildConfig
import cn.musicpilgrimage.app.data.AppConnectivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class PerformanceLibraryUi(
    val loaded: Boolean = false,
    val syncing: Boolean = false,
    val items: List<PerformanceCatalogItem> = emptyList(),
    val entries: List<PerformanceEntry> = emptyList(),
    val error: String? = null,
    val catalogError: String? = null,
    val downloads: Map<String, AudioDownloadState> = emptyMap(),
)

internal class PerformanceLibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val catalogStore = PerformanceCatalogStore(application)
    private val catalogSync = PerformanceCatalogSync(catalogStore)
    private val store = PerformanceAudioStore(application)
    private val mutable = MutableStateFlow(PerformanceLibraryUi())
    val state = mutable.asStateFlow()
    private var lastSuccessSyncAtMs = 0L
    private val checkedDownloads = mutableMapOf<java.util.UUID, java.io.File?>()
    private val preparingSongs = mutableMapOf<String, SongPreparation>()
    private var prefetchUsed = false
    private var workObserverStarted = false

    private class SongPreparation(requested: Boolean) {
        val requested = AtomicBoolean(requested)
        val audioCall = AtomicReference<Call?>()
        lateinit var job: Job
    }

    private fun matches(work: WorkInfo, song: SongPackage): Boolean {
        val opus = PerformanceAudioDownloadWorker.opusTag(song)
        return "audio-song:${song.id}" in work.tags && "audio-version:${song.version}" in work.tags &&
            work.tags.firstOrNull { it.startsWith("audio-opus:") } == opus
    }

    private var entranceJob: Job? = null

    private fun ensureWorkObserverStarted() {
        if (workObserverStarted) return
        workObserverStarted = true
        val application = getApplication<Application>()
        viewModelScope.launch {
            WorkManager.getInstance(application).getWorkInfosByTagFlow(PerformanceAudioDownloadWorker.TAG).collect { infos ->
                val old = mutable.value
                if (old.items.isEmpty() || infos.isEmpty()) return@collect
                val updatedItems = withContext(Dispatchers.IO) {
                    old.items.map { item ->
                        val entry = item.entry ?: return@map item
                        if (entry.downloadReady) return@map item
                        val completed = infos.filter { matches(it, entry.song) && it.state == WorkInfo.State.SUCCEEDED }
                        val directory = completed.firstNotNullOfOrNull { work ->
                            val cached = synchronized(checkedDownloads) {
                                if (checkedDownloads.containsKey(work.id)) true to checkedDownloads[work.id] else false to null
                            }
                            if (cached.first) {
                                cached.second
                            } else {
                                val verified = store.verifiedDownloadDirectory(entry.song)
                                synchronized(checkedDownloads) { checkedDownloads[work.id] = verified }
                                verified
                            }
                        }
                        if (directory != null) {
                            val readyEntry = entry.copy(audioDirectory = directory, downloadReady = true)
                            item.copy(audioReady = readyEntry.audioReady, entry = readyEntry)
                        } else {
                            item
                        }
                    }
                }
                val workStates = buildMap {
                    for (item in updatedItems) {
                        val entry = item.entry ?: continue
                        if (entry.downloadReady) continue
                        val matching = infos.filter { matches(it, entry.song) && it.state != WorkInfo.State.CANCELLED }
                        val work = matching.firstOrNull { !it.state.isFinished } ?: matching.lastOrNull() ?: continue
                        val status = when (work.state) {
                            WorkInfo.State.RUNNING -> AudioDownloadState(
                                "正在准备 ${(work.progress.getFloat("fraction", 0f) * 100).toInt()}%",
                                work.progress.getFloat("fraction", 0f),
                            )
                            WorkInfo.State.FAILED -> AudioDownloadState("这首歌还没准备好", failed = true)
                            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> AudioDownloadState("音乐准备中")
                            else -> null
                        }
                        if (status != null) put(item.id, status)
                    }
                }
                // Preserve in-flight chart fetch states for songs currently being prepared, remove finished ones.
                val readyIds = updatedItems.filter { it.entry?.audioReady == true }.mapTo(mutableSetOf()) { it.id }
                val mergedDownloads = (mutable.value.downloads - readyIds) + workStates
                if (mutable.value.items == old.items) {
                    mutable.value = mutable.value.copy(
                        items = updatedItems,
                        entries = updatedItems.mapNotNull { it.entry },
                        downloads = mergedDownloads,
                    )
                }
            }
        }
    }

    private fun publishItems(
        items: List<PerformanceCatalogItem>,
        loaded: Boolean = mutable.value.loaded,
        syncing: Boolean = mutable.value.syncing,
        catalogError: String? = mutable.value.catalogError,
    ) {
        mutable.value = mutable.value.copy(
            loaded = loaded,
            syncing = syncing,
            items = items,
            entries = items.mapNotNull { it.entry },
            catalogError = catalogError,
        )
    }

    private suspend fun loadFromLocalCache(): List<PerformanceCatalogItem> = withContext(Dispatchers.IO) {
        val tracks = catalogStore.loadManifestTracks()
        if (tracks.isEmpty()) return@withContext emptyList()
        buildItems(tracks)
    }

    private fun buildEntry(song: SongPackage): PerformanceEntry {
        val downloaded = store.verifiedDownloadDirectory(song)
        val legacy = if (downloaded == null && song.recording?.opus != null) store.verifiedLegacyDirectory(song) else null
        return PerformanceEntry(
            song = song,
            audioDirectory = downloaded ?: legacy,
            downloadReady = downloaded != null || song.recording?.local != true,
        )
    }

    private fun buildItems(tracks: List<CloudCatalogTrack>): List<PerformanceCatalogItem> =
        tracks.mapNotNull { track ->
            val cachedSong = catalogStore.loadCachedSong(track)
            if (cachedSong != null) {
                val entry = buildEntry(cachedSong)
                PerformanceCatalogItem(
                    id = track.id,
                    version = track.version,
                    title = track.title.ifBlank { cachedSong.title },
                    artist = track.artist.ifBlank { cachedSong.artist },
                    durationUs = if (track.durationUs > 0L) track.durationUs else cachedSong.durationUs,
                    placeIds = track.placeIds.ifEmpty { cachedSong.placeIds },
                    workKey = track.workKey,
                    opusBytes = track.opus.bytes,
                    chartReady = true,
                    audioReady = entry.audioReady,
                    track = track,
                    entry = entry,
                )
            } else if (track.hasDisplayMetadata) {
                PerformanceCatalogItem(
                    id = track.id,
                    version = track.version,
                    title = track.title,
                    artist = track.artist,
                    durationUs = track.durationUs,
                    placeIds = track.placeIds,
                    workKey = track.workKey,
                    opusBytes = track.opus.bytes,
                    chartReady = false,
                    audioReady = store.verifiedOpusDirectory(track.opus) != null,
                    track = track,
                    entry = null,
                )
            } else {
                null
            }
        }

    fun onWallEntered() {
        ensureWorkObserverStarted()
        warmCatalog()
    }

    fun warmCatalog() = startCatalogLoad(force = false)

    fun retryCatalog() = startCatalogLoad(force = true)

    private fun startCatalogLoad(force: Boolean) {
        if (entranceJob?.isActive == true) return
        val elapsed = SystemClock.elapsedRealtime() - lastSuccessSyncAtMs
        if (!force && mutable.value.items.isNotEmpty() && lastSuccessSyncAtMs != 0L && elapsed < SYNC_COOLDOWN_MS) return
        entranceJob = viewModelScope.launch {
            if (mutable.value.items.isEmpty()) {
                mutable.value = mutable.value.copy(loaded = false, catalogError = null)
                val cached = loadFromLocalCache()
                if (cached.isNotEmpty()) publishItems(cached, loaded = true, catalogError = null)
            }
            if (AppConnectivity.isOnline(getApplication())) {
                refreshCatalog(force)
            } else if (mutable.value.items.isEmpty()) {
                publishItems(emptyList(), loaded = true, catalogError = "等待联网")
            }
        }
    }

    private suspend fun refreshCatalog(force: Boolean) {
        mutable.value = mutable.value.copy(syncing = true)
        try {
            val outcome = withContext(Dispatchers.IO) { catalogSync.sync(force = force) }
            lastSuccessSyncAtMs = SystemClock.elapsedRealtime()
            when (outcome) {
                CatalogSyncOutcome.Unchanged -> {
                    val current = if (mutable.value.items.isEmpty()) loadFromLocalCache() else mutable.value.items
                    publishItems(current, loaded = true, syncing = false, catalogError = null)
                }
                is CatalogSyncOutcome.Updated -> {
                    val updatedItems = withContext(Dispatchers.IO) {
                        val tracks = outcome.tracks.ifEmpty { catalogStore.loadManifestTracks() }
                        store.pruneUnusedManifest(tracks)
                        buildItems(tracks)
                    }
                    synchronized(checkedDownloads) { checkedDownloads.clear() }
                    publishItems(updatedItems, loaded = true, syncing = false, catalogError = null)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w("PerformanceCatalog", "Cloud catalog sync skipped or failed", error)
            val fallbackItems = if (mutable.value.items.isEmpty()) loadFromLocalCache() else mutable.value.items
            publishItems(
                fallbackItems,
                loaded = true,
                syncing = false,
                catalogError = if (fallbackItems.isEmpty()) "曲库加载未完成，点此重试" else null,
            )
        }
    }

    /** Downloads and verifies the selected song's chart (~80 KB) and audio (~1.3 MB) in parallel over a warm HTTP/2 pool. */
    fun prepareSong(songId: String, retry: Boolean = false) {
        val currentItem = mutable.value.items.find { it.id == songId } ?: return
        preparingSongs.entries.firstOrNull { it.key != songId && !it.value.requested.get() }?.value?.let { prefetch ->
            prefetch.job.cancel()
            prefetch.audioCall.get()?.cancel()
        }
        if (currentItem.entry?.audioReady == true || !AppConnectivity.isOnline(getApplication())) return

        val active = preparingSongs[songId]
        if (active != null) {
            if (active.job.isCancelled) {
                viewModelScope.launch {
                    active.job.join()
                    prepareSong(songId, retry)
                }
            } else {
                active.requested.set(true)
            }
            return
        }
        startPreparation(currentItem, requested = true, retry = retry)
    }

    fun prefetchSong(songId: String) {
        if (prefetchUsed || preparingSongs.isNotEmpty() || !AppConnectivity.isUnmetered(getApplication())) return
        val currentItem = mutable.value.items.find { it.id == songId } ?: return
        if (currentItem.track == null || currentItem.entry?.audioReady == true) return
        prefetchUsed = true
        startPreparation(currentItem, requested = false)
    }

    private fun startPreparation(currentItem: PerformanceCatalogItem, requested: Boolean, retry: Boolean = false) {
        val songId = currentItem.id
        val needsAudioDownload = !currentItem.audioReady
        val preparation = SongPreparation(requested)
        preparingSongs[songId] = preparation
        if (retry) mutable.value = mutable.value.copy(error = null)

        preparation.job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val track = currentItem.track
                if (preparation.requested.get()) {
                    val status = AudioDownloadState(
                        if (needsAudioDownload) "正在准备 0%" else "正在加载音乐",
                        if (needsAudioDownload) 0f else null,
                    )
                    mutable.update { it.copy(downloads = it.downloads + (songId to status)) }
                } else {
                    Log.i("PerformanceTiming", "Song preload started $songId")
                }

                val (song, audioDir) = coroutineScope {
                    val chartJob = async(Dispatchers.IO) {
                        val t0 = SystemClock.elapsedRealtime()
                        val loaded = currentItem.entry?.song ?: run {
                            requireNotNull(track) { "曲目清单信息不可用" }
                            catalogSync.ensureChart(track)
                        }
                        Log.i("PerformanceTiming", "Chart ready ${loaded.id}: ${SystemClock.elapsedRealtime() - t0}ms")
                        loaded
                    }

                    val audioJob = async(Dispatchers.IO) {
                        val t0 = SystemClock.elapsedRealtime()
                        val opusSpec = track?.opus?.let { RecordingFile(it.bytes, it.sha256) }
                            ?: currentItem.entry?.song?.recording?.opus
                            ?: return@async null
                        val part = store.partialForOpus(opusSpec)
                        val job = currentCoroutineContext()
                        AudioHttpTransfer.withPartialFile(part) {
                            val existing = track?.let { store.verifiedOpusDirectory(it.opus) }
                                ?: currentItem.entry?.song?.let { store.verifiedDownloadDirectory(it) }
                            if (existing != null) {
                                Log.i("PerformanceTiming", "Audio cache hit $songId: ${SystemClock.elapsedRealtime() - t0}ms")
                                return@withPartialFile existing
                            }
                            val base = BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1/object/public/performance-audio/excerpt"
                            check(base.startsWith("https://")) { "音乐下载服务尚未配置" }
                            var lastUiMs = 0L
                            AudioHttpTransfer.download(
                                PerformanceHttp.client,
                                "$base/${opusSpec.sha256}.ogg",
                                part,
                                opusSpec,
                                onCallReady = { call ->
                                    preparation.audioCall.set(call)
                                    job.ensureActive()
                                },
                            ) { copied ->
                                job.ensureActive()
                                val now = SystemClock.elapsedRealtime()
                                if (preparation.requested.get() && (now - lastUiMs >= 60L || copied >= opusSpec.bytes)) {
                                    lastUiMs = now
                                    val fraction = (copied.toFloat() / opusSpec.bytes).coerceIn(0f, 1f)
                                    val pct = (fraction * 100).toInt()
                                    mutable.update { state ->
                                        state.copy(
                                            downloads = state.downloads + (
                                                songId to AudioDownloadState("正在准备 $pct%", fraction)
                                            ),
                                        )
                                    }
                                }
                            }
                            job.ensureActive()
                            val dir = store.installVerifiedOpus(opusSpec, part)
                            Log.i("PerformanceTiming", "Audio downloaded $songId (${opusSpec.bytes}B): ${SystemClock.elapsedRealtime() - t0}ms")
                            dir
                        }
                    }

                    val resolvedSong = chartJob.await()
                    val resolvedDir = audioJob.await() ?: withContext(Dispatchers.IO) {
                        store.verifiedDownloadDirectory(resolvedSong)
                    }
                    resolvedSong to resolvedDir
                }

                if (audioDir != null) {
                    val readyEntry = PerformanceEntry(
                        song = song,
                        audioDirectory = audioDir,
                        downloadReady = true,
                    )
                    updateSingleItem(songId) { item ->
                        item.copy(
                            title = item.title.ifBlank { song.title },
                            artist = item.artist.ifBlank { song.artist },
                            durationUs = if (item.durationUs > 0L) item.durationUs else song.durationUs,
                            placeIds = item.placeIds.ifEmpty { song.placeIds },
                            chartReady = true,
                            audioReady = readyEntry.audioReady,
                            entry = readyEntry,
                        )
                    }
                    mutable.update { it.copy(downloads = it.downloads - songId) }
                    Log.i("PerformanceTiming", "Song prepared $songId total: ${SystemClock.elapsedRealtime() - startedAt}ms")
                    return@launch
                }

                val entry = withContext(Dispatchers.IO) { buildEntry(song) }
                updateSingleItem(songId) { item ->
                    item.copy(chartReady = true, audioReady = entry.audioReady, entry = entry)
                }
                if (entry.audioReady) {
                    mutable.update { it.copy(downloads = it.downloads - songId) }
                } else {
                    PerformanceAudioDownloadWorker.enqueue(getApplication(), entry.song, mobileAllowed = true)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                Log.w("PerformanceLibrary", "On-demand song preparation failed for $songId", error)
                if (preparation.requested.get()) {
                    mutable.update { state ->
                        state.copy(
                            error = "音乐准备暂不可用，请重试",
                            downloads = state.downloads + (songId to AudioDownloadState("音乐准备未完成，请重试", failed = true)),
                        )
                    }
                }
            } finally {
                preparingSongs.remove(songId)
            }
        }
        preparation.job.start()
    }

    private fun updateSingleItem(songId: String, transform: (PerformanceCatalogItem) -> PerformanceCatalogItem) {
        mutable.update { state ->
            val nextItems = state.items.map { if (it.id == songId) transform(it) else it }
            state.copy(items = nextItems, entries = nextItems.mapNotNull { it.entry })
        }
    }

    companion object {
        private const val SYNC_COOLDOWN_MS = 60_000L
    }
}
