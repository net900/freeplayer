@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.download

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Parcel
import android.util.Base64
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.Stream
import cn.freeplayer.mini.core.player.CencMediaDataSource
import cn.freeplayer.mini.core.player.DirectMedia
import cn.freeplayer.mini.core.player.DirectMediaDataSource
import cn.freeplayer.mini.core.player.DirectMediaRejected
import cn.freeplayer.mini.core.player.PlaybackEnvironment
import cn.freeplayer.mini.core.player.directMediaHttpClient
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceRegistry
import cn.freeplayer.mini.core.storage.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SeriesEnqueueResult(
    val added: Int,
    val total: Int,
    val failed: Int,
    val incomplete: Boolean,
)

data class OfflineItem(
    val download: Download,
    val meta: OfflineMeta,
) {
    val id: String get() = download.request.id
    val isCompleted: Boolean get() = download.state == Download.STATE_COMPLETED
    val isActive: Boolean
        get() = download.state == Download.STATE_QUEUED ||
            download.state == Download.STATE_DOWNLOADING ||
            download.state == Download.STATE_RESTARTING
    val isFailed: Boolean get() = download.state == Download.STATE_FAILED
    val isStopped: Boolean get() = download.state == Download.STATE_STOPPED
    val percent: Int get() = download.percentDownloaded.takeIf { it >= 0f }?.toInt() ?: 0
    val bytes: Long get() = download.bytesDownloaded
}

data class OfflineState(
    val items: List<OfflineItem> = emptyList(),
    val ready: Boolean = false,
    val paused: Boolean = false,
    val cacheBytes: Long = 0L,
) {
    val activeCount: Int get() = items.count { it.isActive }
    val completedCount: Int get() = items.count { it.isCompleted }
    val hasDownloads: Boolean get() = items.isNotEmpty()
}

/**
 * Media3 offline downloads owned by the application, not an Activity.
 *
 * Explicit actions only: single episode (player → 更多 → 下载本集) and whole
 * series (detail → 下载全集). The download manager runs in a foreground
 * service so a phone can be locked or the app can be backgrounded. Explicit
 * downloads may use Wi-Fi or mobile data; only the first mobile download is
 * gated by a one-time warning in the UI. The data-saver setting is intentionally
 * not consulted here.
 */
class OfflineDownloads(
    context: Context,
    private val cache: OfflineMediaCache,
    private val settings: SettingsStore,
    private val playback: PlaybackEnvironment,
    private val sources: SourceRegistry,
    private val scope: CoroutineScope,
) {

    private val appContext = context.applicationContext
    private val metaStore = OfflineMetaStore(appContext)
    private val executor = Executors.newFixedThreadPool(2)
    private val seriesJobs = Collections.synchronizedMap(mutableMapOf<String, Job>())
    private val queuedIds = Collections.synchronizedSet(mutableSetOf<String>())
    private val pausedDownloads = Collections.synchronizedMap(mutableMapOf<String, PausedDownload>())
    private val pausedPrefs = appContext.getSharedPreferences("fp_paused_downloads", Context.MODE_PRIVATE)
    private val directPrefs = appContext.getSharedPreferences("fp_direct_downloads", Context.MODE_PRIVATE)
    private val directTasks = appContext.getSharedPreferences("fp_direct_tasks", Context.MODE_PRIVATE)
    private val directEntries = Collections.synchronizedMap(mutableMapOf<String, DirectEntry>())
    private val directRetryPending = Collections.synchronizedSet(mutableSetOf<String>())
    private val seriesRemoved = Collections.synchronizedSet(mutableSetOf<String>())
    private val directGate = Semaphore(2)
    private val directLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val directDir = File(appContext.filesDir, "offline_direct")
    @Volatile private var downloadGeneration = 0
    @Volatile private var directHostRunning = false
    private val downloadTokens = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun downloadToken(id: String): Long = downloadTokens[id] ?: 0L
    private fun bumpDownloadToken(id: String) { downloadTokens.merge(id, 1L, Long::plus) }

    private data class PausedDownload(val download: Download, val meta: OfflineMeta)
    private data class DirectEntry(
        val meta: OfflineMeta,
        var path: String = "",
        var state: Int = Download.STATE_QUEUED,
        var bytes: Long = 0L,
        var total: Long = 0L,
        var updateAt: Long = System.currentTimeMillis(),
        var job: Job? = null,
    )

    val manager = DownloadManager(
        appContext,
        cache.database,
        cache.cache,
        cache.downloadDataSourceFactory,
        executor,
    )

    private val _state = MutableStateFlow(OfflineState())
    val state: StateFlow<OfflineState> = _state.asStateFlow()

    private var refreshJob: Job? = null

    private val listener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) {
            // Resume unfinished work from a previous process in the same
            // foreground-service host, otherwise a queued episode only gets
            // the app process lifetime.
            if (!downloadManager.downloadsPaused &&
                downloadManager.currentDownloads.any { !it.isTerminalState }
            ) {
                runCatching {
                    DownloadService.startForeground(appContext, OfflineDownloadService::class.java)
                }
            }
            refresh(immediate = true)
        }

        override fun onDownloadsPausedChanged(downloadManager: DownloadManager, downloadsPaused: Boolean) {
            refresh()
        }

        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            finalException?.let { Log.w(TAG, "download ${download.request.id} failed or stopped", it) }
            // Completed/failed/stopped requests are represented by the index
            // state; dropping the in-memory marker allows a failed episode to
            // be queued again from the player/detail page.
            if (download.state != Download.STATE_QUEUED &&
                download.state != Download.STATE_DOWNLOADING &&
                download.state != Download.STATE_RESTARTING
            ) {
                queuedIds.remove(download.request.id)
            }
            refresh()
        }

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
            queuedIds.remove(download.request.id)
            refresh(immediate = true)
        }
    }

    init {
        manager.addListener(listener)
        applyRequirements()
        restoreDirect()
        restorePaused()
        if (manager.isInitialized) {
            refresh(immediate = true)
        }
    }

    /**
     * Explicit downloads are user-intent traffic, so mobile data is allowed.
     * The UI warns once before the first mobile download; the download manager
     * itself must not silently wait for Wi-Fi or the feature looks broken.
     */
    fun refreshRequirements() {
        applyRequirements()
        refresh(immediate = true)
    }

    private fun applyRequirements() {
        manager.setRequirements(
            Requirements(Requirements.NETWORK or Requirements.DEVICE_STORAGE_NOT_LOW),
        )
    }

    fun downloadMaxHeight(): Int = when (settings.settings.value.defaultQuality) {
        "1080" -> 1080
        "720" -> 720
        "480" -> 480
        else -> 0
    }

    fun meta(
        sourceId: String,
        itemId: String,
        episode: Episode,
        seriesTitle: String,
        cover: String,
        stream: Stream,
        contentType: String = "",
    ): OfflineMeta = OfflineMeta(
        id = OfflineKeys.key(sourceId, itemId, episode.id, stream),
        sourceId = sourceId,
        itemId = itemId,
        episodeId = episode.id,
        episodeIndex = episode.index,
        seriesTitle = seriesTitle,
        episodeTitle = episode.displayTitle,
        cover = cover,
        quality = stream.label,
        contentType = contentType,
    )

    /** Queue one episode. Returns true when a new request was added. */
    suspend fun enqueue(meta: OfflineMeta, plan: MediaPlan, stream: Stream): Result<Boolean> =
        runCatching {
            val generationAtStart = downloadGeneration
            val directId = meta.id
            if (plan.directPlayback != null) {
                require(stream.url.isNotEmpty()) { "视频地址为空" }
                val entry = synchronized(directEntries) {
                    val existing = directEntries[directId]
                    if (directRetryPending.contains(directId) ||
                        (existing != null && (existing.state == Download.STATE_QUEUED ||
                            existing.state == Download.STATE_DOWNLOADING ||
                            existing.state == Download.STATE_COMPLETED)) ||
                        state.value.items.any { it.id == directId && !it.isFailed && !it.isStopped }
                    ) {
                        null
                    } else {
                        DirectEntry(
                            meta, state = Download.STATE_QUEUED,
                            total = existing?.total ?: 0L,
                            updateAt = System.currentTimeMillis(),
                        ).also { directEntries[directId] = it }
                    }
                } ?: return@runCatching false
                try {
                    startDirectHost()
                } catch (e: Throwable) {
                    synchronized(directEntries) {
                        if (directEntries[directId] === entry) directEntries.remove(directId)
                    }
                    refresh(immediate = true)
                    throw e
                }
                if (generationAtStart != downloadGeneration ||
                    synchronized(directEntries) { directEntries[directId] } !== entry
                ) {
                    synchronized(directEntries) {
                        if (directEntries[directId] === entry) directEntries.remove(directId)
                    }
                    refresh(immediate = true)
                    return@runCatching false
                }
                metaStore.put(meta)
                persistDirectTask(entry)
                if (generationAtStart != downloadGeneration ||
                    synchronized(directEntries) { directEntries[directId] } !== entry
                ) {
                    metaStore.remove(directId)
                    directTasks.edit().remove(directId).apply()
                    synchronized(directEntries) {
                        if (directEntries[directId] === entry) directEntries.remove(directId)
                    }
                    refresh(immediate = true)
                    return@runCatching false
                }
                refresh(immediate = true)
                entry.job = scope.launch(Dispatchers.IO) {
                    directGate.withPermit { runDirectGuarded(entry, plan, stream) }
                }
                return@runCatching true
            }
            require(stream.url.isNotEmpty()) { "视频地址为空" }
            val decryption = stream.decryption ?: plan.decryption
            val algorithm = decryption.algorithm
            require(!decryption.required && (algorithm.isEmpty() || algorithm.equals("none", true))) {
                "该视频受 DRM 保护，暂不支持下载"
            }
            val id = meta.id
            if (queuedIds.contains(id) || state.value.items.any { it.id == id && !it.isFailed }) {
                return@runCatching false
            }
            applyRequirements()
            // Start the dataSync foreground service while the initiating
            // Activity is still visible. Preparing an HLS manifest can take a
            // few seconds; starting the service later from the background is
            // forbidden on Android 12+ and would drop the download.
            withContext(Dispatchers.Main.immediate) {
                runCatching {
                    DownloadService.startForeground(appContext, OfflineDownloadService::class.java)
                }.getOrElse {
                    throw IllegalStateException("无法启动下载服务，请保持应用在前台后重试", it)
                }
            }
            val request = prepare(meta, stream)
            if (generationAtStart != downloadGeneration) return@runCatching false
            var cancelled = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (generationAtStart != downloadGeneration) {
                        cancelled = true
                        return@withContext
                    }
                    metaStore.put(meta)
                    queuedIds.add(id)
                    DownloadService.sendAddDownload(
                        appContext,
                        OfflineDownloadService::class.java,
                        request,
                        true,
                    )
                }
            } catch (error: Throwable) {
                // Do not leave a phantom "already queued" marker when the
                // service/intent could not accept the request.
                queuedIds.remove(id)
                metaStore.remove(id)
                throw error
            }
            if (cancelled) {
                queuedIds.remove(id)
                metaStore.remove(id)
                return@runCatching false
            }
            refresh()
            true
        }.onFailure {
            Log.w(TAG, "cannot enqueue ${meta.id}", it)
        }

    /**
     * Start the dataSync host while the user is still in the app. Long series
     * resolution continues on the application scope; without this early start,
     * the first episode could be resolved after the Activity is backgrounded
     * and Android 12+ would reject the foreground-service launch.
     */
    fun startForegroundHost() {
        runCatching {
            DownloadService.startForeground(appContext, OfflineDownloadService::class.java)
        }
    }

    /** Direct downloads are outside Media3's index and need their own FGS host. */
    private suspend fun startDirectHost() {
        withContext(Dispatchers.Main.immediate) {
            try {
                DirectDownloadService.start(appContext)
            } catch (e: Exception) {
                throw IllegalStateException("无法启动下载服务，请保持应用在前台后重试", e)
            }
        }
        directHostRunning = true
    }

    /** Single-episode enqueue that survives the initiating screen closing. */
    fun enqueueAsync(
        meta: OfflineMeta,
        plan: MediaPlan,
        stream: Stream,
        callback: (Result<Boolean>) -> Unit = {},
    ): Job = scope.launch {
        val result = enqueue(meta, plan, stream)
        withContext(Dispatchers.Main.immediate) { callback(result) }
    }

    private suspend fun prepare(meta: OfflineMeta, stream: Stream): DownloadRequest =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                val mediaItem = MediaItem.Builder()
                    .setUri(stream.url)
                    .setMediaId(meta.id)
                    .setMimeType(stream.mimeType.takeIf { it.isNotEmpty() })
                    .setCustomCacheKey(meta.id)
                    .build()
                // DownloadHelper resolves HLS playlists/tracks, but its request
                // factory is also used for progressive MP4. The cache key is
                // forced to our stable ID so playback finds the same spans.
                val trackParameters = DownloadHelper
                    .getDefaultTrackSelectorParameters(appContext)
                    .buildUpon()
                    .apply {
                        // A master HLS stream has no height; cap the offline
                        // copy at 1080p so "download whole series" cannot
                        // silently fill the phone with 4K renditions.
                        setMaxVideoSize(Int.MAX_VALUE, stream.height.takeIf { it > 0 } ?: 1080)
                    }
                    .build()
                val helper = DownloadHelper.forMediaItem(
                    mediaItem,
                    trackParameters,
                    DefaultRenderersFactory(appContext),
                    cache.downloadDataSourceFactory,
                )
                continuation.invokeOnCancellation { helper.release() }
                helper.prepare(object : DownloadHelper.Callback {
                    override fun onPrepared(helper: DownloadHelper, ignored: Boolean) {
                        val result = runCatching {
                            val base = helper.getDownloadRequest(meta.id, null)
                            if (base.customCacheKey == meta.id) {
                                base
                            } else {
                                DownloadRequest.Builder(meta.id, base.uri)
                                    .setMimeType(base.mimeType)
                                    .setStreamKeys(base.streamKeys)
                                    .setCustomCacheKey(meta.id)
                                    .build()
                            }
                        }
                        helper.release()
                        if (!continuation.isActive) return
                        result.onSuccess(continuation::resume)
                            .onFailure(continuation::resumeWithException)
                    }

                    override fun onPrepareError(helper: DownloadHelper, e: java.io.IOException) {
                        helper.release()
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                })
            }
        }

    /**
     * Resolve and queue every episode of [item]. Plans are resolved one at a
     * time so signed CDN URLs are as fresh as possible and the source is not
     * hammered. The job lives on the application scope: closing the detail
     * page does not stop the queue.
     */
    fun enqueueSeries(
        adapter: SourceAdapter,
        item: Item,
        initialEpisodes: List<Episode>,
        nextCursor: String = "",
        maxHeight: Int = downloadMaxHeight(),
        onlyEpisodeIds: Set<String>? = null,
        onResult: ((SeriesEnqueueResult) -> Unit)? = null,
    ): Job {
        val jobKey = "${adapter.record.id}|${item.id}"
        seriesJobs[jobKey]?.takeIf { it.isActive }?.let { return it }
        val generation = downloadGeneration
        val tombstonePrefix = "${adapter.record.id}|${item.id}|"
        // A fresh "download whole series" should include episodes removed from
        // a previous run, but never ones the user deletes during this run.
        synchronized(seriesRemoved) { seriesRemoved.removeAll { it.startsWith(tombstonePrefix) } }
        val job = scope.launch {
            val subsetInInitial = onlyEpisodeIds != null &&
                onlyEpisodeIds.all { id -> initialEpisodes.any { it.id == id } }
            val collected = if (subsetInInitial) {
                initialEpisodes.toList() to false
            } else {
                collectEpisodes(adapter, item, initialEpisodes, nextCursor)
            }
            val all = if (onlyEpisodeIds == null) collected.first
                else collected.first.filter { it.id in onlyEpisodeIds }
            var incomplete = collected.second
            var added = 0
            var failed = 0
            for (episode in all) {
                if (generation != downloadGeneration) {
                    incomplete = true
                    break
                }
                if (episode.id.isEmpty()) continue
                if (synchronized(seriesRemoved) { tombstonePrefix + episode.id in seriesRemoved }) continue
                val episodeAlreadyQueued = synchronized(queuedIds) {
                    queuedIds.any { it.startsWith("${adapter.record.id}|${item.id}|${episode.id}|") }
                } || state.value.items.any {
                    it.meta.sourceId == adapter.record.id &&
                        it.meta.itemId == item.id &&
                        it.meta.episodeId == episode.id &&
                        !it.isFailed
                }
                if (episodeAlreadyQueued) continue
                val plan = try {
                    adapter.play(
                        PlayRequest(
                            itemId = item.id,
                            episodeId = episode.id,
                            quality = "auto",
                            maxHeight = maxHeight,
                            contentType = item.extraString("content_type"),
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (plan == null) {
                    failed++
                    continue
                }
                val stream = playback.chooseStream(plan, maxHeight)
                if (stream == null) {
                    failed++
                    continue
                }
                val meta = meta(
                    sourceId = adapter.record.id,
                    itemId = item.id,
                    episode = episode,
                    seriesTitle = item.title,
                    cover = item.cover,
                    stream = stream,
                    contentType = item.extraString("content_type"),
                )
                val queued = enqueue(meta, plan, stream)
                if (queued.getOrDefault(false)) {
                    added++
                    // Yield between episodes without adding an artificial
                    // 200 ms sleep to a 300-episode series queue.
                    kotlinx.coroutines.yield()
                } else if (queued.isFailure) {
                    failed++
                }
            }
            val result = SeriesEnqueueResult(added, all.size, failed, incomplete)
            Log.i(TAG, "series queue ${item.id}: $added/${all.size} failed=$failed incomplete=$incomplete")
            if (onResult != null) {
                withContext(Dispatchers.Main.immediate) { onResult(result) }
            }
        }
        seriesJobs[jobKey] = job
        job.invokeOnCompletion {
            synchronized(seriesJobs) {
                if (seriesJobs[jobKey] === job) seriesJobs.remove(jobKey)
            }
        }
        return job
    }

    private suspend fun collectEpisodes(
        adapter: SourceAdapter,
        item: Item,
        initial: List<Episode>,
        startCursor: String,
    ): Pair<List<Episode>, Boolean> {
        val out = LinkedHashMap<String, Episode>()
        initial.forEach { if (it.id.isNotEmpty()) out[it.id] = it }
        var cursor = startCursor.trim()
        val visitedCursors = HashSet<String>()
        var pages = 0
        var incomplete = false
        // A repeated/cyclic cursor stops instead of hammering the source 40 times.
        while (cursor.isNotEmpty() && pages < 40 && out.size < 2000 && visitedCursors.add(cursor)) {
            val page = try {
                adapter.episodes(item.id, cursor)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                incomplete = true
                break
            }
            kotlin.coroutines.coroutineContext.ensureActive()
            page.episodes.forEach { if (it.id.isNotEmpty()) out.putIfAbsent(it.id, it) }
            cursor = page.next.trim()
            pages++
        }
        if (cursor.isNotEmpty()) incomplete = true
        return out.values.sortedBy { it.index } to incomplete
    }

    fun mediaItem(id: String): MediaItem? {
        val item = state.value.items.firstOrNull { it.id == id } ?: return null
        return mediaItem(item.download)
    }

    /**
     * Offline-only MediaSource. Normal online players never see this cache;
     * DownloadHelper preserves the HLS stream keys selected when downloading.
     */
    fun offlineMediaSource(request: DownloadRequest): MediaSource {
        val local = directPath(request.id)
        if (local != null) {
            return ProgressiveMediaSource.Factory(DefaultDataSource.Factory(appContext))
                .createMediaSource(MediaItem.fromUri(Uri.fromFile(File(local))))
        }
        return DownloadHelper.createMediaSource(request, cache.playbackFactory)
    }

    fun mediaItem(download: Download): MediaItem {
        val request = download.request
        val local = directPath(request.id)
        if (local != null) {
            return MediaItem.Builder()
                .setUri(Uri.fromFile(File(local)))
                .setMediaId(download.request.id)
                .build()
        }
        return request.toMediaItem()
            .buildUpon()
            .setMediaId(download.request.id)
            .setCustomCacheKey(request.customCacheKey.orEmpty().ifEmpty { request.id })
            .build()
    }

    private fun directPath(id: String): String? {
        val fromMap = directEntries[id]?.path?.takeIf { it.isNotBlank() && File(it).isFile }
        if (fromMap != null) return fromMap
        return directPrefs.getString(id, null)?.takeIf { it.isNotBlank() && File(it).isFile }
    }

    fun item(id: String): OfflineItem? = state.value.items.firstOrNull { it.id == id }

    /**
     * Resolve one completed download even when the activity was launched from
     * the foreground notification before the index's async init finished.
     */
    suspend fun find(id: String): OfflineItem? {
        val direct = directEntries[id]
        if (direct != null && direct.state == Download.STATE_COMPLETED && File(direct.path).isFile) {
            return directItem(direct)
        }
        state.value.items.firstOrNull { it.id == id }?.let { return it }
        repeat(40) {
            if (manager.isInitialized) {
                val download = withContext(Dispatchers.IO) {
                    runCatching { manager.downloadIndex.getDownload(id) }.getOrNull()
                }
                if (download != null && download.state == Download.STATE_COMPLETED) {
                    val meta = metaStore.get(id)
                        ?: OfflineMeta.fromRequest(id, download.request.uri.toString())
                    return OfflineItem(download, meta)
                }
                return null
            }
            delay(100)
        }
        return null
    }

    /**
     * Per-task pause without Media3's global pause API: remove the request
     * from the index (cached spans stay in SimpleCache), keep a synthetic
     * STOPPED row and persist enough to restore it after a process restart.
     * Resume goes through [retry], so an expired signed URL is re-resolved.
     */
    @SuppressLint("ApplySharedPref")
    fun pause(id: String, onResult: (Result<Unit>) -> Unit = {}) {
        val direct = directEntries[id]
        if (direct != null) {
            direct.job?.cancel()
            direct.job = null
            if (direct.state == Download.STATE_QUEUED || direct.state == Download.STATE_DOWNLOADING) {
                direct.state = Download.STATE_STOPPED
                direct.updateAt = System.currentTimeMillis()
                syncDirectBytes(direct)
                persistDirectTask(direct)
            }
            refresh(immediate = true)
            onResult(Result.success(Unit))
            return
        }
        val item = item(id) ?: return
        if (!item.isActive) return
        scope.launch {
            val result = runCatching {
                val progress = DownloadProgress().apply {
                    bytesDownloaded = item.bytes
                    percentDownloaded = item.download.percentDownloaded
                }
                val paused = Download(
                    item.download.request,
                    Download.STATE_STOPPED,
                    item.download.startTimeMs,
                    System.currentTimeMillis(),
                    item.download.contentLength,
                    Download.STOP_REASON_NONE,
                    Download.FAILURE_REASON_NONE,
                    progress,
                )
                pausedDownloads[id] = PausedDownload(paused, item.meta)
                // Commit before removing the request from Media3's index: a
                // process death after sendRemoveDownload must not lose the
                // paused row (this coroutine runs on the IO dispatcher).
                pausedPrefs.edit()
                    .putString(
                        PAUSED_PREFIX + id,
                        encodePausedRequest(
                            item.download.request,
                            item.bytes,
                            item.download.contentLength,
                            item.download.percentDownloaded,
                        ),
                    )
                    .commit()
                withContext(Dispatchers.Main.immediate) {
                    DownloadService.sendRemoveDownload(
                        appContext,
                        OfflineDownloadService::class.java,
                        id,
                        false,
                    )
                }
                queuedIds.remove(id)
                refresh(immediate = true)
            }
            withContext(Dispatchers.Main.immediate) { onResult(result) }
        }
    }

    /**
     * Retry with a fresh signed URL. Re-sending [OfflineItem.download.request]
     * (the old implementation) kept the expired URI and failed forever. The
     * source must be active because only it can resolve /play; Media3 has no
     * per-task pause API, so this path intentionally re-queues the same stable
     * download id after dropping the failed request.
     */
    fun retry(id: String, onResult: (Result<Unit>) -> Unit = {}) {
        val generationAtStart = downloadGeneration
        val direct = directEntries[id]
        if (direct != null) {
            val conflict = synchronized(directEntries) {
                val current = directEntries[id]
                if (current !== direct || current == null ||
                    current.state == Download.STATE_QUEUED || current.state == Download.STATE_DOWNLOADING ||
                    directRetryPending.contains(id)
                ) {
                    true
                } else {
                    directRetryPending.add(id)
                    false
                }
            }
            if (conflict) {
                onResult(Result.failure(IllegalStateException("下载任务正在进行")))
                return
            }
            scope.launch {
                val result = try {
                 runCatching {
                    startDirectHost()
                    val meta = direct.meta
                    val adapter = sources.active.value
                        ?.takeIf { it.record.id == meta.sourceId }
                        ?: throw IllegalStateException("请先切换到「${meta.sourceId}」内容源再重试下载")
                    val maxHeight = qualityHeight(meta.quality)
                    val plan = adapter.play(
                        PlayRequest(
                            itemId = meta.itemId,
                            episodeId = meta.episodeId,
                            quality = "auto",
                            maxHeight = maxHeight,
                            contentType = meta.contentType,
                        ),
                    )
                    require(plan.directPlayback != null) { "该播放源暂不支持直连下载" }
                    val stream = plan.streams.firstOrNull { it.label.equals(meta.quality, true) }
                        ?: playback.chooseStream(plan, maxHeight)
                        ?: throw IllegalStateException("没有可用的下载地址")
                    val nextMeta = meta.copy(quality = stream.label)
                    metaStore.put(nextMeta)
                    val fresh = DirectEntry(
                        nextMeta, state = Download.STATE_QUEUED,
                        total = direct.total,
                        updateAt = System.currentTimeMillis(),
                    )
                    syncDirectBytes(fresh)
                    synchronized(directEntries) {
                        if (directEntries[id] !== direct) throw IllegalStateException("下载任务已变更")
                        if (generationAtStart != downloadGeneration) throw IllegalStateException("下载任务已取消")
                        directEntries[id] = fresh
                        // Assign under the map lock so a concurrent remove(id)
                        // either sees this job and cancels it, or wins first and
                        // prevents the retry from starting at all.
                        fresh.job = scope.launch(Dispatchers.IO) {
                            directGate.withPermit { runDirectGuarded(fresh, plan, stream) }
                        }
                    }
                    persistDirectTask(fresh)
                    refresh(immediate = true)
                 }
                } finally {
                    directRetryPending.remove(id)
                }
                withContext(Dispatchers.Main.immediate) { onResult(result) }
            }
            return
        }
        val item = item(id) ?: return
        val tokenAtStart = downloadToken(id)
        scope.launch {
            val result = runCatching {
                val meta = item.meta
                val adapter = sources.active.value
                    ?.takeIf { it.record.id == meta.sourceId }
                    ?: throw IllegalStateException(
                        "请先切换到「${meta.sourceId}」内容源再重试下载",
                    )
                val maxHeight = qualityHeight(meta.quality)
                val plan = adapter.play(
                    PlayRequest(
                        itemId = meta.itemId,
                        episodeId = meta.episodeId,
                        quality = "auto",
                        maxHeight = maxHeight,
                        contentType = meta.contentType,
                    ),
                )
                require(plan.directPlayback == null) { "该播放源暂不支持下载" }
                val stream = plan.streams.firstOrNull { it.label.equals(meta.quality, true) }
                    ?: playback.chooseStream(plan, maxHeight)
                    ?: throw IllegalStateException("没有可用的下载地址")
                if (generationAtStart != downloadGeneration || downloadToken(id) != tokenAtStart ||
                    metaStore.get(id) == null
                ) {
                    throw IllegalStateException("下载任务已取消")
                }
                val nextMeta = meta.copy(id = id, quality = stream.label)
                withContext(Dispatchers.Main.immediate) {
                    if (generationAtStart != downloadGeneration || downloadToken(id) != tokenAtStart ||
                        metaStore.get(id) == null
                    ) {
                        throw IllegalStateException("下载任务已取消")
                    }
                    DownloadService.sendRemoveDownload(
                        appContext,
                        OfflineDownloadService::class.java,
                        id,
                        false,
                    )
                }
                if (generationAtStart != downloadGeneration || downloadToken(id) != tokenAtStart) {
                    throw IllegalStateException("下载任务已取消")
                }
                queuedIds.remove(id)
                val request = prepare(nextMeta, stream)
                // prepare() can take seconds for HLS; a delete during that
                // window must win over this retry.
                if (generationAtStart != downloadGeneration || downloadToken(id) != tokenAtStart ||
                    metaStore.get(id) == null
                ) {
                    throw IllegalStateException("下载任务已取消")
                }
                metaStore.put(nextMeta)
                queuedIds.add(id)
                withContext(Dispatchers.Main.immediate) {
                    if (generationAtStart != downloadGeneration || downloadToken(id) != tokenAtStart ||
                        metaStore.get(id) == null
                    ) {
                        queuedIds.remove(id)
                        metaStore.remove(id)
                        throw IllegalStateException("下载任务已取消")
                    }
                    DownloadService.sendAddDownload(
                        appContext,
                        OfflineDownloadService::class.java,
                        request,
                        true,
                    )
                }
                pausedDownloads.remove(id)
                pausedPrefs.edit().remove(PAUSED_PREFIX + id).apply()
                refresh()
            }
            if (result.isFailure && downloadToken(id) == tokenAtStart && generationAtStart == downloadGeneration) {
                // A failed retry may have removed the request from Media3's index
                // already. Keep a failed row so the task can be retried or deleted
                // instead of vanishing while its metadata still exists.
                val meta = metaStore.get(id) ?: item.meta
                val failed = Download(
                    item.download.request,
                    Download.STATE_FAILED,
                    item.download.startTimeMs,
                    System.currentTimeMillis(),
                    item.download.contentLength,
                    Download.STOP_REASON_NONE,
                    Download.FAILURE_REASON_UNKNOWN,
                    DownloadProgress().apply {
                        bytesDownloaded = item.bytes
                        percentDownloaded = item.download.percentDownloaded
                    },
                )
                synchronized(pausedDownloads) {
                    val existing = pausedDownloads[id]
                    if (existing == null || existing.download.state == Download.STATE_STOPPED) {
                        pausedDownloads[id] = PausedDownload(failed, meta)
                    }
                }
                pausedPrefs.edit()
                    .putString(
                        PAUSED_PREFIX + id,
                        encodePausedRequest(
                            item.download.request,
                            item.bytes,
                            item.download.contentLength,
                            item.download.percentDownloaded,
                        ),
                    )
                    .apply()
                refresh(immediate = true)
            }
            withContext(Dispatchers.Main.immediate) { onResult(result) }
        }
    }

    private fun qualityHeight(quality: String): Int {
        val value = Regex("(\\d{3,4})").find(quality)?.groupValues?.get(1)?.toIntOrNull()
        return value?.takeIf { it in 144..2160 } ?: downloadMaxHeight()
    }

    fun remove(id: String) {
        // A running whole-series enqueue must not re-add an episode the user
        // just deleted before its turn came.
        val removedMeta = metaStore.get(id) ?: directEntries[id]?.meta ?: item(id)?.meta
        if (removedMeta != null && removedMeta.sourceId.isNotEmpty() &&
            removedMeta.itemId.isNotEmpty() && removedMeta.episodeId.isNotEmpty()
        ) {
            seriesRemoved.add("${removedMeta.sourceId}|${removedMeta.itemId}|${removedMeta.episodeId}")
        }
        bumpDownloadToken(id)
        val direct = directEntries.remove(id)
        if (direct != null) {
            direct.job?.cancel()
            direct.job = null
            directPrefs.edit().remove(id).apply()
            directTasks.edit().remove(id).apply()
            metaStore.remove(id)
            deleteDirectFiles(id, direct.path)
            refresh(immediate = true)
            return
        }
        queuedIds.remove(id)
        pausedDownloads.remove(id)
        pausedPrefs.edit().remove(PAUSED_PREFIX + id).apply()
        directTasks.edit().remove(id).apply()
        metaStore.remove(id)
        DownloadService.sendRemoveDownload(
            appContext,
            OfflineDownloadService::class.java,
            id,
            true,
        )
        refresh(immediate = true)
    }

    fun removeAll() {
        downloadGeneration++
        seriesRemoved.clear()
        val jobs = synchronized(seriesJobs) {
            seriesJobs.values.toList().also { seriesJobs.clear() }
        }
        jobs.forEach { it.cancel() }
        synchronized(directEntries) {
            directEntries.values.forEach { it.job?.cancel() }
            directEntries.clear()
        }
        directPrefs.edit().clear().apply()
        directTasks.edit().clear().apply()
        runCatching { directDir.deleteRecursively() }
        queuedIds.clear()
        pausedDownloads.clear()
        pausedPrefs.edit().clear().apply()
        metaStore.clear()
        DownloadService.sendRemoveAllDownloads(
            appContext,
            OfflineDownloadService::class.java,
            true,
        )
        refresh(immediate = true)
    }

    fun pauseAll() {
        synchronized(directEntries) {
            directEntries.values.filter { it.state == Download.STATE_QUEUED || it.state == Download.STATE_DOWNLOADING }
                .forEach { entry ->
                    entry.job?.cancel()
                    entry.job = null
                    entry.state = Download.STATE_STOPPED
                    entry.updateAt = System.currentTimeMillis()
                    syncDirectBytes(entry)
                    persistDirectTask(entry)
                }
        }
        refresh()
        DownloadService.sendPauseDownloads(
            appContext,
            OfflineDownloadService::class.java,
            false,
        )
        refresh()
    }

    fun resumeAll() {
        applyRequirements()
        DownloadService.sendResumeDownloads(
            appContext,
            OfflineDownloadService::class.java,
            true,
        )
        // Per-task paused requests were removed from the Media3 index, so the
        // global resume intent cannot see them. Re-resolve them explicitly.
        val pausedKeys = synchronized(pausedDownloads) { pausedDownloads.keys.toList() }
        val stoppedDirect = synchronized(directEntries) {
            directEntries.values.filter { it.state == Download.STATE_STOPPED }.map { it.meta.id }
        }
        pausedKeys.forEach { retry(it) }
        stoppedDirect.forEach { retry(it) }
        refresh()
    }

    private fun refresh(immediate: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = scope.launch(Dispatchers.IO) {
            if (!immediate) delay(180)
            if (!manager.isInitialized) return@launch
            val rows = runCatching { readDownloads() }.getOrElse {
                Log.w(TAG, "cannot read download index", it)
                emptyList()
            }
            val directRows = synchronized(directEntries) { directEntries.values.map { directItem(it) } }
            if (directRows.none { it.isActive } && directHostRunning) {
                directHostRunning = false
                DirectDownloadService.stop(appContext)
            }
            val cacheBytes = runCatching { cache.cacheSpace() }.getOrDefault(0L) +
                synchronized(directEntries) { directEntries.values.filter { it.state == Download.STATE_COMPLETED }.sumOf { it.bytes } }
            val activeIds = (rows.map { it.id } + directRows.map { it.id }).toHashSet()
            val pausedRows = synchronized(pausedDownloads) {
                pausedDownloads.values
                    .filter { it.download.request.id !in activeIds }
                    .map { OfflineItem(it.download, it.meta) }
            }
            val sorted = (rows + pausedRows + directRows).distinctBy { it.id }.sortedWith(
                compareBy<OfflineItem> { stateRank(it.download.state) }
                    .thenByDescending { it.download.updateTimeMs }
                    .thenBy { it.meta.episodeIndex },
            )
            val managerPaused = runCatching { manager.downloadsPaused }.getOrDefault(false)
            _state.value = OfflineState(
                items = sorted,
                ready = true,
                paused = managerPaused || (sorted.any { it.isStopped } && sorted.none { it.isActive }),
                cacheBytes = cacheBytes,
            )
        }
    }

    private fun directFile(id: String): File {
        val safe = id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return File(directDir, "$safe-${Integer.toHexString(id.hashCode())}.mp4")
    }

    private fun deleteDirectFiles(id: String, path: String) {
        if (path.isNotBlank()) runCatching { File(path).delete() }
        val target = directFile(id)
        runCatching { target.delete() }
        runCatching { File(target.parentFile, target.name + ".part").delete() }
    }

    private fun directItem(entry: DirectEntry): OfflineItem {
        val path = entry.path.takeIf { it.isNotBlank() }
        val uri = if (path != null) Uri.fromFile(File(path))
        else Uri.parse("https://direct.invalid/${Uri.encode(entry.meta.id)}")
        val request = DownloadRequest.Builder(entry.meta.id, uri)
            .setMimeType("video/mp4")
            .setCustomCacheKey(entry.meta.id)
            .build()
        val progress = DownloadProgress().apply {
            bytesDownloaded = entry.bytes
            percentDownloaded = if (entry.total > 0L) {
                (entry.bytes.toFloat() / entry.total.toFloat() * 100f).coerceIn(0f, 100f)
            } else 0f
        }
        val download = Download(
            request, entry.state,
            if (entry.meta.createdAt > 0) entry.meta.createdAt else entry.updateAt,
            entry.updateAt, entry.total,
            Download.STOP_REASON_NONE,
            if (entry.state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE,
            progress,
        )
        return OfflineItem(download, entry.meta)
    }

    private fun directPart(id: String): File {
        val target = directFile(id)
        return File(target.parentFile, target.name + ".part")
    }

    private fun partLength(id: String): Long = directPart(id).let { if (it.isFile) it.length() else 0L }

    private fun syncDirectBytes(entry: DirectEntry) {
        val bytes = partLength(entry.meta.id)
        synchronized(entry) {
            entry.bytes = bytes
        }
    }

    private fun persistDirectTask(entry: DirectEntry) {
        val bytes = maxOf(entry.bytes, partLength(entry.meta.id))
        directTasks.edit().putString(
            entry.meta.id,
            "${entry.state}|${entry.total}|${entry.updateAt}|$bytes",
        ).apply()
    }

    private fun restoreDirect() {
        val saved = directPrefs.all
        for ((id, value) in saved) {
            val path = value as? String ?: continue
            val meta = metaStore.get(id)
            if (meta == null || !File(path).isFile) {
                directPrefs.edit().remove(id).apply()
                if (meta != null) metaStore.remove(id)
                continue
            }
            directEntries[id] = DirectEntry(
                meta = meta,
                path = path,
                state = Download.STATE_COMPLETED,
                bytes = File(path).length(),
                total = File(path).length(),
            )
            directTasks.edit().remove(id).apply()
        }
        val tasks = directTasks.all
        for ((id, value) in tasks) {
            if (directEntries.containsKey(id)) {
                directTasks.edit().remove(id).apply()
                continue
            }
            val meta = metaStore.get(id)
            if (meta == null) {
                directTasks.edit().remove(id).apply()
                continue
            }
            val target = directFile(id)
            if (target.isFile && target.length() > 0L) {
                directPrefs.edit().putString(id, target.absolutePath).apply()
                directTasks.edit().remove(id).apply()
                directEntries[id] = DirectEntry(
                    meta = meta, path = target.absolutePath,
                    state = Download.STATE_COMPLETED,
                    bytes = target.length(), total = target.length(),
                )
                continue
            }
            val raw = value as? String ?: ""
            val parts = raw.split('|')
            val savedState = parts.getOrNull(0)?.toIntOrNull() ?: Download.STATE_STOPPED
            val savedTotal = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            val savedAt = parts.getOrNull(2)?.toLongOrNull() ?: System.currentTimeMillis()
            val bytes = partLength(id)
            val state = if (savedState == Download.STATE_FAILED) Download.STATE_FAILED else Download.STATE_STOPPED
            directEntries[id] = DirectEntry(
                meta = meta,
                state = state,
                bytes = bytes,
                total = savedTotal.coerceAtLeast(0L),
                updateAt = savedAt,
            )
        }
    }

    /** Serialize attempts for one id so a cancelled job can never share `.part` with a retry. */
    private suspend fun runDirectGuarded(entry: DirectEntry, plan: MediaPlan, stream: Stream) {
        val lock = directLocks.computeIfAbsent(entry.meta.id) { Mutex() }
        lock.withLock { runDirectDownload(entry, plan, stream) }
    }

    @SuppressLint("ApplySharedPref")
    private suspend fun runDirectDownload(entry: DirectEntry, plan: MediaPlan, stream: Stream) {
        val target = directFile(entry.meta.id)
        val part = File(target.parentFile, target.name + ".part")
        var source: DataSource? = null
        try {
            coroutineContext.ensureActive()
            if (synchronized(directEntries) { directEntries[entry.meta.id] } !== entry) return
            directDir.mkdirs()
            val media = DirectMedia(plan, stream, entry.meta.id, directMediaHttpClient())
            val dataSource = media.dataSource()
            source = dataSource
            var savedTotal = entry.total
            var total = if (dataSource is CencMediaDataSource) {
                dataSource.contentLength().coerceAtLeast(0L)
            } else 0L
            var pos = if (part.isFile) part.length() else 0L
            if (pos > MAX_DIRECT_DOWNLOAD_BYTES) {
                runCatching { part.delete() }
                pos = 0L
            }
            var resetOnce = false
            fun resetPartial() {
                runCatching { part.delete() }
                pos = 0L
                savedTotal = 0L
            }
            if (pos > 0L && total > 0L && (pos > total || (savedTotal > 0L && savedTotal != total))) {
                resetPartial()
                resetOnce = true
            }
            synchronized(entry) {
                entry.state = Download.STATE_DOWNLOADING
                entry.bytes = pos
                if (total > 0L) entry.total = total
                entry.updateAt = System.currentTimeMillis()
            }
            persistDirectTask(entry)
            refresh(immediate = true)
            if (total <= 0L || pos < total) {
                val buffer = ByteArray(64 * 1024)
                var lastReport = 0L
                var lastPersist = 0L
                var restarted = false
                while (total <= 0L || pos < total) {
                    coroutineContext.ensureActive()
                    val spec = DataSpec.Builder()
                        .setUri(Uri.parse(stream.url))
                        .setPosition(pos)
                        .build()
                    val opened = try {
                        dataSource.open(spec)
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        val rangeFailure = e is DirectMediaRejected ||
                            (e is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException &&
                                e.responseCode == 416)
                        if (!resetOnce && pos > 0L && rangeFailure) {
                            resetOnce = true
                            runCatching { dataSource.close() }
                            resetPartial()
                            restarted = true
                            continue
                        }
                        throw e
                    }
                    try {
                        val knownTotal = when (dataSource) {
                            is CencMediaDataSource -> dataSource.contentLength().coerceAtLeast(0L)
                            is DirectMediaDataSource -> dataSource.contentLength().coerceAtLeast(0L)
                            else -> 0L
                        }
                        if (knownTotal > 0L) {
                            if (knownTotal > MAX_DIRECT_DOWNLOAD_BYTES) {
                                throw IOException("下载文件过大")
                            }
                            total = knownTotal
                            if (!restarted &&
                                (pos > total || (savedTotal > 0L && savedTotal != total))
                            ) {
                                restarted = true
                                runCatching { dataSource.close() }
                                resetPartial()
                                continue
                            }
                            synchronized(entry) { entry.total = total }
                            persistDirectTask(entry)
                        } else if (total <= 0L && opened > 0L) {
                            total = pos + opened
                            if (total > MAX_DIRECT_DOWNLOAD_BYTES) throw IOException("下载文件过大")
                            synchronized(entry) { entry.total = total }
                            persistDirectTask(entry)
                        }
                        FileOutputStream(part, pos > 0L).use { out ->
                            var slice = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                if (total > 0L && pos >= total) break
                                val read = dataSource.read(buffer, 0, buffer.size)
                                if (read < 0) break
                                if (read == 0) continue
                                // A blocking read can finish after pause/remove
                                // cancels us; never append stale bytes to the part.
                                coroutineContext.ensureActive()
                                if (synchronized(directEntries) { directEntries[entry.meta.id] } !== entry) {
                                    throw CancellationException("download removed")
                                }
                                out.write(buffer, 0, read)
                                pos += read
                                if (pos > MAX_DIRECT_DOWNLOAD_BYTES) {
                                    throw IOException("下载文件过大")
                                }
                                slice += read
                                val now = System.currentTimeMillis()
                                synchronized(entry) {
                                    entry.bytes = pos
                                    entry.total = maxOf(total, pos)
                                    entry.updateAt = now
                                }
                                if (now - lastReport >= 300L) {
                                    lastReport = now
                                    refresh()
                                }
                                if (now - lastPersist >= 5_000L) {
                                    lastPersist = now
                                    persistDirectTask(entry)
                                }
                            }
                            out.flush()
                            runCatching { out.fd.sync() }
                            if (slice <= 0L) {
                                if (total <= 0L && dataSource !is CencMediaDataSource) {
                                    total = pos
                                    synchronized(entry) { entry.total = total }
                                    persistDirectTask(entry)
                                    break
                                }
                                if (total > 0L && pos < total) {
                                    throw IOException("下载不完整：$pos/$total 字节")
                                }
                                break
                            }
                        }
                    } finally {
                        runCatching { dataSource.close() }
                    }
                    if (total <= 0L && dataSource !is CencMediaDataSource) break
                    if (total > 0L && pos >= total) break
                }
            }
            if (total > 0L && pos < total) {
                throw IOException("下载不完整：$pos/$total 字节")
            }
            coroutineContext.ensureActive()
            // remove() may race with the final byte. Holding the entries map
            // lock through rename + prefs commit makes remove() either win
            // before this block (we delete the part) or wait and then delete
            // the completed file/index together — never leave a resurrected
            // path in SharedPreferences after deletion.
            val kept = synchronized(directEntries) {
                if (directEntries[entry.meta.id] !== entry) {
                    false
                } else {
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    synchronized(entry) {
                        entry.path = target.absolutePath
                        entry.total = maxOf(total, pos)
                        entry.bytes = entry.total
                        entry.state = Download.STATE_COMPLETED
                        entry.updateAt = System.currentTimeMillis()
                    }
                    // Persist the completed path before clearing the in-progress
                    // task marker; commit on this IO thread so a process death
                    // between the two writes restores a completed item.
                    directPrefs.edit().putString(entry.meta.id, target.absolutePath).commit()
                    directTasks.edit().remove(entry.meta.id).commit()
                    true
                }
            }
            if (!kept) {
                runCatching { part.delete() }
                return
            }
            refresh(immediate = true)
        } catch (e: CancellationException) {
            val current = directEntries[entry.meta.id]
            if (current == null) {
                runCatching { part.delete() }
            } else if (current === entry) {
                synchronized(entry) {
                    entry.state = Download.STATE_STOPPED
                    entry.bytes = partLength(entry.meta.id)
                    entry.updateAt = System.currentTimeMillis()
                }
                persistDirectTask(entry)
                refresh(immediate = true)
            }
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "direct download ${entry.meta.id} failed", e)
            val current = directEntries[entry.meta.id]
            if (current == null) {
                runCatching { part.delete() }
            } else if (current === entry) {
                synchronized(entry) {
                    entry.state = Download.STATE_FAILED
                    entry.bytes = partLength(entry.meta.id)
                    entry.updateAt = System.currentTimeMillis()
                }
                persistDirectTask(entry)
                refresh(immediate = true)
            }
        } finally {
            runCatching { source?.close() }
            runCatching { directEntries[entry.meta.id]?.let { if (it === entry) it.job = null } }
        }
    }

    private fun restorePaused() {
        val stale = ArrayList<String>()
        pausedPrefs.all.forEach { (key, value) ->
            if (value !is String) {
                if (key.startsWith(PAUSED_PREFIX)) stale += key
                return@forEach
            }
            if (!key.startsWith(PAUSED_PREFIX)) return@forEach
            val id = key.removePrefix(PAUSED_PREFIX)
            val seed = decodePausedRequest(value)
            if (seed == null) {
                stale += key
                return@forEach
            }
            val meta = metaStore.get(id)
            if (meta == null) {
                stale += key
                return@forEach
            }
            val paused = Download(
                seed.request,
                Download.STATE_STOPPED,
                0,
                System.currentTimeMillis(),
                seed.total,
                Download.STOP_REASON_NONE,
                Download.FAILURE_REASON_NONE,
                DownloadProgress().apply {
                    bytesDownloaded = seed.bytes
                    percentDownloaded = seed.percent
                },
            )
            pausedDownloads[id] = PausedDownload(paused, meta)
        }
        if (stale.isNotEmpty()) {
            pausedPrefs.edit().apply { stale.forEach { remove(it) } }.apply()
        }
    }

    private data class PausedSeed(
        val request: DownloadRequest,
        val bytes: Long,
        val total: Long,
        val percent: Float,
    )

    private fun encodePausedRequest(request: DownloadRequest, bytes: Long, total: Long, percent: Float): String =
        "${requestToBase64(request)}|${bytes.coerceAtLeast(0L)}|${total.coerceAtLeast(0L)}|$percent"

    private fun decodePausedRequest(raw: String): PausedSeed? {
        val parts = raw.split('|', limit = 4)
        val request = requestFromBase64(parts[0]) ?: return null
        val bytes = parts.getOrNull(1)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val total = parts.getOrNull(2)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val percent = parts.getOrNull(3)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 0f
        return PausedSeed(request, bytes, total, percent)
    }

    private fun requestToBase64(request: DownloadRequest): String {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeParcelable(request, 0)
            Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP)
        } finally {
            parcel.recycle()
        }
    }

    private fun requestFromBase64(value: String): DownloadRequest? {
        val bytes = runCatching { Base64.decode(value, Base64.NO_WRAP) }.getOrNull() ?: return null
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            @Suppress("DEPRECATION")
            parcel.readParcelable<DownloadRequest>(DownloadRequest::class.java.classLoader)
        } catch (error: Throwable) {
            Log.w(TAG, "cannot restore paused download", error)
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun readDownloads(): List<OfflineItem> {
        val out = ArrayList<OfflineItem>()
        // No state filter: the index returns every request, including queued,
        // completed and failed ones. State filtering is done in the UI.
        manager.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) {
                val download = cursor.download
                val meta = metaStore.get(download.request.id)
                    ?: OfflineMeta.fromRequest(download.request.id, download.request.uri.toString())
                out.add(OfflineItem(download, meta))
            }
        }
        return out
    }

    private fun stateRank(state: Int): Int = when (state) {
        Download.STATE_DOWNLOADING -> 0
        Download.STATE_QUEUED -> 1
        Download.STATE_RESTARTING -> 2
        Download.STATE_STOPPED -> 3
        Download.STATE_COMPLETED -> 4
        Download.STATE_FAILED -> 5
        else -> 6
    }

    companion object {
        private const val TAG = "FPOffline"
        private const val PAUSED_PREFIX = "req_"
        private const val MAX_DIRECT_DOWNLOAD_BYTES = 4L * 1024 * 1024 * 1024
    }
}