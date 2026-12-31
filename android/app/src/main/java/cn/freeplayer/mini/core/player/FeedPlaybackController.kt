@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.net.NetworkState
import cn.freeplayer.mini.core.player.isContainerParseError
import cn.freeplayer.mini.core.player.isIpBoundForbidden
import cn.freeplayer.mini.core.player.isIpBoundMediaUrl
import cn.freeplayer.mini.core.player.isHlsContainer
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.storage.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Prepares current + two players (current + one on low-RAM devices). Resolves
 * bounded additional plans without allocating decoders. A prepared player is
 * not proof that a frame has rendered on the currently bound output.
 */
class FeedPlaybackController(
    private val context: Context,
    private val environment: PlaybackEnvironment,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val adapterProvider: () -> SourceAdapter?,
    private val listener: Listener,
) {
    interface Listener {
        fun onSlotState(position: Int, state: SlotState, message: String = "")
        fun onPlayingChanged(position: Int, playing: Boolean)
        fun onPositionChanged(position: Int, positionMs: Long, durationMs: Long, bufferedMs: Long)
        fun onFirstFrameChanged(position: Int, view: PlayerView, rendered: Boolean) = Unit
        fun onInitialPlanSettled() = Unit
    }

    enum class SlotState { IDLE, RESOLVING, BUFFERING, READY, PAUSED, ERROR }

    /** Identity guards callbacks across swipes, manual retries and source changes. */
    private class Attempt(val adapter: SourceAdapter, val key: String) {
        val budget = PlaybackRefreshBudget()
        var pending = false
        var error = ""
        var retryable = false
        var resumeMs = 0L
        var containerOverride: String? = null
    }

    private class Slot(
        val position: Int,
        val player: ExoPlayer,
        val cached: FeedPlan,
        mediaId: String,
        val frame: FeedFirstFrame<PlayerView> = FeedFirstFrame(mediaId),
        var decoderName: String? = null,
        var supportedVideoTracks: Int = -1,
        var ready: Boolean = false,
        var active: Boolean = false,
        val playIntent: FeedPlayIntent = FeedPlayIntent(active),
        var bufferingSince: Long = 0L,
        var lastRenderedCount: Int = -1,
        var lastRenderedAt: Long = 0L,
        var frozenRetries: Int = 0,
    )

    private val slots = LinkedHashMap<Int, Slot>()
    private val attempts = HashMap<Int, Attempt>()
    private class BoundView(val item: Item, val view: PlayerView)
    private val views = HashMap<Int, BoundView>()
    private val lookAhead = FeedLookAhead(context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true)
    private val tracker = PlaybackDiagnostics.track(PlaybackSurface.FEED)
    private var trackedPosition: Int? = null
    private var mediaSequence = 0L
    private val planCache = FeedPlanCache(scope)
    private var planSource: SourceAdapter? = null
    private var items: List<Item> = emptyList()
    private var current = 0
    private var selectionStarted = false
    private var firstPlanPending = false
    private var scrollSuspended = false
    private var settling: Slot? = null
    private var released = false
    private var ticker: Job? = null
    private var windowShift: Job? = null
    /** Data-saver mode: current card waits for an explicit tap. */
    private var manualPaused = false
    private var manualRequested = false
    private var unmeteredCheckedAt: Long? = null
    private var unmeteredValue = true

    private fun feedVolume(): Float =
        if (adapterProvider()?.uiManifest?.display?.previewMuted == true) 0f else 1f

    fun setItems(newItems: List<Item>, currentPosition: Int = 0, startPlayback: Boolean = true) {
        val source = adapterProvider()
        val sourceChanged = planSource !== source
        if (sourceChanged) {
            planSource = source
            planCache.clear()
        }
        val previous = items
        val samePrefix = !sourceChanged && newItems.size >= previous.size && previous.indices.all {
            previous[it].sameFeedCard(newItems[it])
        }
        items = newItems
        if (samePrefix) {
            if (startPlayback && items.isNotEmpty()) {
                if (!selectionStarted) onSelected(currentPosition.coerceIn(items.indices))
                else if (newItems.size > previous.size && !manualPaused) fillPreloadWindow(current)
            }
            return
        }
        releaseSlots()
        // A holder can bind before or after this update. Keep its registration;
        // only attach when its card ID still matches the slot's current item.
        current = currentPosition.coerceAtLeast(0)
        if (startPlayback && items.isNotEmpty()) onSelected(current.coerceIn(items.indices))
    }

    fun onSelected(position: Int) {
        if (released || position !in items.indices) return
        val changed = !selectionStarted || position != current
        if (changed) firstPlanPending = !selectionStarted && position == 0 && !dataSaverActive()
        if (settling?.position == position) settling = null else cancelSettling()
        if (changed) scrollSuspended = false // A committed target is not a provisional scroll candidate.
        current = position
        if (dataSaverActive()) {
            if (!changed && manualPaused) return
            // An explicit tap is required before starting any work for this card.
            releaseSlots()
            selectionStarted = true
            manualPaused = true
            manualRequested = false
            listener.onSlotState(position, SlotState.PAUSED)
            return
        }
        selectionStarted = true
        if (changed) {
            manualPaused = false
            manualRequested = false
            val warm = slots[position]?.takeIf { it.cached.reusable() }
            beginTracking(position, warm)
        }
        slots.values.forEach { slot ->
            if (slot.position != position && slot.active) {
                slot.active = false
                slot.playIntent.requested = false
                slot.bufferingSince = 0L
                applyPlayIntent(slot)
                slot.player.volume = 0f
            }
        }
        windowShift?.cancel()
        val warm = slots[position]?.takeIf { it.frame.rendered && it.ready && it.cached.reusable() }
        if (changed && warm != null && attempts[position]?.error.isNullOrEmpty()) {
            // Hand off audio and motion on the existing output first. Releasing an
            // old decoder can block Main; leave the first few frames clear of it.
            ensureSlot(position)
            windowShift = scope.launch {
                delay(64)
                if (released || !selectionStarted || current != position) return@launch
                trimWindow(position)
                fillPreloadWindow(position)
            }
        } else {
            trimWindow(position)
            ensureSlot(position)
            fillPreloadWindow(position)
        }
        startTicker()
    }

    private fun trimWindow(position: Int) {
        val preload = canPreload()
        attempts.keys.retainAll(position..position + lookAhead.plans(preload))
        releaseSlotsExcept(position..position + lookAhead.decoders(preload))
        planCache.cancelPending(attempts.values.mapTo(HashSet()) { it.key })
    }

    val awaitingFirstPlan: Boolean get() = firstPlanPending

    private fun settleFirstPlan(position: Int) {
        if (!firstPlanPending || position != current) return
        firstPlanPending = false
        StartupTrace.markOnce("first_plan_settled", "position=$position")
        fillPreloadWindow(position)
        listener.onInitialPlanSettled()
    }

    private fun fillPreloadWindow(position: Int) {
        if (firstPlanPending) return
        for (pos in position + 1..position + lookAhead.plans(canPreload())) ensureSlot(pos)
    }

    fun registerView(position: Int, item: Item, view: PlayerView) {
        val previous = views.put(position, BoundView(item, view))
        if (previous != null && previous.view !== view) {
            slots[position]?.takeIf { it.frame.view === previous.view }?.let(::detach)
        }
        if (items.getOrNull(position)?.sameFeedCard(item) != true) return
        val attempt = attempts[position]
        if (attempt != null && attempt.error.isNotEmpty()) {
            if (position == current && !attempt.pending) {
                listener.onSlotState(position, SlotState.ERROR, attempt.error)
            } else {
                listener.onSlotState(position, SlotState.RESOLVING)
            }
            return
        }
        val slot = slots[position]
        if (slot != null) {
            attach(slot, view)
            publishSlot(slot)
        } else if (dataSaverActive()) {
            if (position == current) {
                listener.onSlotState(
                    position,
                    if (manualRequested) SlotState.RESOLVING else SlotState.PAUSED,
                )
            }
        } else if (selectionStarted && position in current..current + lookAhead.decoders(canPreload())) {
            listener.onSlotState(position, SlotState.RESOLVING)
        }
    }

    fun unregisterView(position: Int, view: PlayerView) {
        if (views[position]?.view === view) views.remove(position)
        slots[position]?.takeIf { it.frame.view === view }?.let(::detach)
    }

    fun isPlaying(): Boolean = slots[current]?.player?.isPlaying == true

    /** Only animate a verified warm output in the final stretch of a snap.
     * No new preparation, network work, audio or selection side effects here. */
    fun startSettling(position: Int) {
        if (!scrollSuspended || settling != null || position == current || !canPreload()) return
        val slot = slots[position] ?: return
        if (slot.active || !slot.frame.rendered || slot.frame.view?.player !== slot.player ||
            slot.player.playbackState != Player.STATE_READY || !slot.cached.reusable()) return
        settling = slot
        slot.player.volume = 0f
        slot.player.playWhenReady = true
    }

    fun cancelSettling() {
        val slot = settling ?: return
        settling = null
        slot.player.playWhenReady = false
    }

    /** A swipe can silence the old card without overriding the user's play/pause choice. */
    fun setScrollSuspended(suspended: Boolean) {
        if (!suspended) cancelSettling()
        if (scrollSuspended == suspended) return
        scrollSuspended = suspended
        val slot = slots[current]
        if (slot != null) {
            slot.bufferingSince = 0L
            slot.lastRenderedAt = SystemClock.elapsedRealtime()
            applyPlayIntent(slot)
        }
        if (!suspended && selectionStarted) {
            attempts[current]?.takeIf { it.error.isNotEmpty() && !it.pending }?.let {
                if (slot?.playIntent?.requested == false) listener.onSlotState(current, SlotState.ERROR, it.error)
                else recoverOrReport(current, it)
            }
        }
    }

    private fun applyPlayIntent(slot: Slot) {
        slot.player.playWhenReady = slot.playIntent.shouldPlay(slot.active, scrollSuspended)
    }

    fun togglePlayPause() {
        if (scrollSuspended) return
        val slot = slots[current]
        if (slot == null) {
            if (selectionStarted && dataSaverActive() && !manualRequested) {
                // Explicit tap is the user opting into spending data for this
                // one card; we still avoid preloading its neighbours.
                manualRequested = true
                beginTracking(current, warm = null)
                listener.onSlotState(current, SlotState.RESOLVING)
                ensureSlot(current)
                startTicker()
            }
            return
        }
        if (slot.playIntent.requested) {
            // Toggle intent, not isPlaying: buffering reports isPlaying=false.
            slot.playIntent.requested = false
            applyPlayIntent(slot)
            listener.onPlayingChanged(current, false)
        } else if (slot.ready) {
            if (slot.player.playbackState == Player.STATE_ENDED) {
                slot.player.seekTo(0)
            }
            slot.player.volume = feedVolume()
            slot.playIntent.requested = true
            applyPlayIntent(slot)
            listener.onPlayingChanged(current, true)
        }
    }

    fun pause() {
        slots[current]?.let {
            it.playIntent.requested = false
            applyPlayIntent(it)
        }
        listener.onPlayingChanged(current, false)
        ticker?.cancel()
    }

    /** Applies the locked 2x feed speed to the current pool and future slots. */
    fun setSpeedLocked(locked: Boolean) {
        FeedSpeedLock.locked = locked
        slots.values.forEach { it.player.setPlaybackSpeed(FeedSpeedLock.speed(settings.settings.value.defaultSpeed)) }
    }

    /** Only a deliberate tap starts a new attempt (and a fresh retry budget). */
    fun retry(position: Int) {
        if (released || scrollSuspended || position != current || position !in items.indices) return
        if (!selectionStarted) return
        if (dataSaverActive()) manualRequested = true
        if (trackedPosition != position) beginTracking(position, warm = null)
        tracker.onRetry()
        val resume = slots[position]?.player?.currentPosition?.takeIf { it > 0L }
            ?: attempts[position]?.resumeMs
            ?: 0L
        attempts.remove(position)?.let { planCache.refresh(it.key) }
        slots.remove(position)?.let(::releaseSlot)
        ensureSlot(position, resumeMs = resume)
        startTicker()
    }

    fun seekTo(position: Int, ms: Long) {
        slots[position]?.player?.seekTo(ms)
    }

    fun currentPlayer(): ExoPlayer? = slots[current]?.player

    fun episodeIdAt(position: Int): String = slots[position]?.cached?.episodeId.orEmpty()

    /** Free decoders when the feed tab is hidden; the controller stays usable. */
    fun releaseSlots() {
        windowShift?.cancel()
        ticker?.cancel()
        selectionStarted = false
        firstPlanPending = false
        endTracking()
        attempts.clear()
        planCache.cancelPending()
        releaseSlotsExcept(IntRange.EMPTY)
    }

    /**
     * Signed media URLs can be bound to the requesting IP. When the default
     * network changes, drop every cached/prepared plan and re-resolve the
     * current card from its last position instead of reusing dead URLs.
     */
    fun onNetworkChanged() {
        if (released) return
        unmeteredCheckedAt = null
        environment.onNetworkChanged()
        planCache.clear()
        if (!selectionStarted || items.isEmpty()) return
        val position = slots[current]?.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        windowShift?.cancel()
        cancelSettling()
        endTracking()
        attempts.clear()
        releaseSlotsExcept(IntRange.EMPTY)
        if (dataSaverActive()) {
            manualPaused = true
            manualRequested = false
            selectionStarted = true
            listener.onPlayingChanged(current, false)
            listener.onSlotState(current, SlotState.PAUSED)
            return
        }
        if (current !in items.indices) return
        manualPaused = false
        beginTracking(current, null)
        ensureSlot(current, resumeMs = position)
        fillPreloadWindow(current)
        startTicker()
    }

    fun release() {
        released = true
        releaseSlots()
        views.values.forEach { it.view.player = null }
        views.clear()
        planCache.clear()
        planSource = null
        items = emptyList()
    }

    // ---------------------------------------------------------------- internals

    private fun canPreload(): Boolean {
        val prefs = settings.settings.value
        return prefs.preload && !dataSaverActive() &&
            (!prefs.wifiOnlyPreload || unmeteredNow())
    }

    /** The 500ms ticker must not hit ConnectivityManager twice per tick. */
    private fun unmeteredNow(): Boolean {
        val now = System.currentTimeMillis()
        val checkedAt = unmeteredCheckedAt
        if (checkedAt != null && now - checkedAt in 0 until NETWORK_CHECK_MS) return unmeteredValue
        unmeteredCheckedAt = now
        unmeteredValue = runCatching { NetworkState.isUnmetered(context) }.getOrDefault(false)
        return unmeteredValue
    }

    private fun valid(position: Int, attempt: Attempt): Boolean {
        if (released || !selectionStarted || attempts[position] !== attempt || adapterProvider() !== attempt.adapter) return false
        return if (position == current) manualRequested || !dataSaverActive()
        else position in current + 1..current + lookAhead.plans(canPreload())
    }

    private fun ensureSlot(position: Int, resumeMs: Long = 0L) {
        val item = items.getOrNull(position) ?: return
        val adapter = adapterProvider() ?: run {
            if (position == current) listener.onSlotState(position, SlotState.ERROR, "内容源未就绪")
            return
        }
        val height = feedMaxHeight()
        val key = "${adapter.record.id}|${item.id}|${item.extraString("vid")}|$height"
        val previous = attempts[position]
        val attempt = if (previous != null && previous.adapter === adapter && previous.key == key) previous else {
            slots.remove(position)?.let(::releaseSlot)
            Attempt(adapter, key).apply {
                if (resumeMs > 0L) this.resumeMs = resumeMs
            }.also { attempts[position] = it }
        }
        if (attempt.pending) return
        if (attempt.error.isNotEmpty()) {
            if (position == current && !scrollSuspended) recoverOrReport(position, attempt)
            return
        }
        slots[position]?.let { slot ->
            if (position != current) return
            if (!slot.active && !slot.cached.reusable()) {
                // A prepared player may be older than the cached plan's signed URL.
                planCache.invalidate(key, slot.cached)
                slots.remove(position)
                releaseSlot(slot)
            } else {
                if (!slot.active) {
                    slot.active = true
                    publishSlot(slot)
                    if (trackedPosition == position && !slot.ready) {
                        tracker.onBuffering(slot.player.playbackState == Player.STATE_BUFFERING)
                    }
                    slot.player.volume = feedVolume()
                    slot.playIntent.requested = true
                    applyPlayIntent(slot)
                }
                return
            }
        }
        attempt.pending = true
        if (position <= current + lookAhead.decoders(canPreload())) listener.onSlotState(position, SlotState.RESOLVING)
        scope.launch {
            if (!valid(position, attempt)) {
                attempt.pending = false
                return@launch
            }
            val cached = try {
                planCache.resolve(key) { loadPlan(adapter, item, height) }
            } catch (e: CancellationException) {
                attempt.pending = false
                throw e
            } catch (e: Exception) {
                attempt.pending = false
                if (valid(position, attempt)) {
                    val message = (e as? SourceException)?.message ?: "无法获取播放地址"
                    fail(position, attempt, message, e.isRetryablePlaybackFailure())
                }
                return@launch
            }
            attempt.pending = false
            if (!valid(position, attempt) || position > current + lookAhead.decoders(canPreload())) return@launch
            if (cached.expired()) {
                fail(position, attempt, "视频地址已过期", retryable = true)
                return@launch
            }
            // A plan may complete during the handoff grace period. Leave it
            // cached for fillPreloadWindow rather than opening a fourth decoder.
            if (position != current && slots.size >= 1 + lookAhead.decoders(canPreload())) return@launch
            prepare(position, attempt, cached)
            if (valid(position, attempt)) settleFirstPlan(position)
        }
    }

    private fun prepare(position: Int, attempt: Attempt, cached: FeedPlan) {
        val player = environment.newPlayer(feedPreview = true)
        player.setPlaybackSpeed(FeedSpeedLock.speed(settings.settings.value.defaultSpeed))
        val cap = feedMaxHeight().takeIf { it > 0 } ?: 720
        val preferredHeight = maxOf(cap, cached.stream.height)
        if (preferredHeight > 0) player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, preferredHeight).build()
        val mediaId = "feed:${++mediaSequence}"
        val slot = Slot(position, player, cached, mediaId, active = position == current)
        slots[position] = slot
        fun live() = slots[position] === slot && attempt.error.isEmpty() && valid(position, attempt)
        val window = Timeline.Window()
        fun mediaIdAt(event: AnalyticsListener.EventTime): String? =
            if (event.windowIndex in 0 until event.timeline.windowCount) {
                event.timeline.getWindow(event.windowIndex, window).mediaItem.mediaId
            } else null
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                // Analytics includes the reading media period but can also report frames to
                // obsolete or placeholder surfaces. The Player callback below only immediately
                // follows this event when the reported output is ExoPlayer's current output.
                slot.frame.onAnalyticsFrame(if (live()) mediaIdAt(eventTime) else null, renderTimeMs)
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
            ) {
                if (!live() || mediaIdAt(eventTime) != mediaId) return
                slot.decoderName = PlaybackDiagnostics.sanitizeCodecIdentifier(decoderName)
                if (trackedPosition == position) tracker.onDecoderInitialized(slot.decoderName)
            }

            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (live() && trackedPosition == position && mediaIdAt(eventTime) == mediaId) tracker.onDroppedFrames(droppedFrames)
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!live()) return
                if (trackedPosition == position) tracker.onBuffering(player.playWhenReady && playbackState == Player.STATE_BUFFERING)
                if (playbackState == Player.STATE_BUFFERING) {
                    listener.onSlotState(position, SlotState.BUFFERING)
                }
                if (playbackState == Player.STATE_READY) {
                    slot.ready = true
                    slot.lastRenderedCount = player.videoDecoderCounters?.renderedOutputBufferCount ?: -1
                    slot.lastRenderedAt = SystemClock.elapsedRealtime()
                    if (trackedPosition == position) tracker.onPrepared()
                    listener.onSlotState(position, SlotState.READY)
                }
            }

            override fun onRenderedFirstFrame() {
                val bound = views[position]?.takeIf { items.getOrNull(position)?.sameFeedCard(it.item) == true }?.view
                if (!live() || bound?.player !== player || !slot.frame.confirmOnOutput(bound, player.currentMediaItem?.mediaId)) return
                publishFirstFrame(slot)
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (!live()) return
                slot.supportedVideoTracks = tracks.groups.sumOf { group ->
                    if (group.type == C.TRACK_TYPE_VIDEO) (0 until group.length).count { group.isTrackSupported(it) } else 0
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (position == current && live()) listener.onPlayingChanged(position, isPlaying)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!live()) return
                if (error.isContainerParseError() && attempt.containerOverride == null) {
                    attempt.containerOverride = if (slot.cached.stream.isHlsContainer()) "mp4" else "hls"
                    attempt.budget.allowExtraAttempt()
                }
                if (error.isIpBoundForbidden() || isIpBoundMediaUrl(slot.cached.stream.url)) {
                    attempt.budget.allowExtraAttempt()
                }
                // Any playback error re-resolves a fresh plan once; never keep
                // using the signed stream that just failed.
                fail(position, attempt, error.friendlyMessage(), retryable = true, error.errorCode)
            }
        })
        views[position]?.takeIf { items.getOrNull(position)?.sameFeedCard(it.item) == true }?.let { attach(slot, it.view) }
        player.volume = if (slot.active) feedVolume() else 0f
        applyPlayIntent(slot)
        environment.setOnlineMedia(
            player, cached.plan, cached.stream, mediaId, attempt.resumeMs.takeIf { it > 0L },
            containerOverride = attempt.containerOverride,
        )
        attempt.resumeMs = 0L
        player.prepare()
    }

    private fun fail(
        position: Int, attempt: Attempt, message: String, retryable: Boolean,
        errorCode: Int = PlaybackException.ERROR_CODE_UNSPECIFIED,
    ) {
        attempt.error = message.ifBlank { "无法获取播放地址" }
        attempt.retryable = retryable
        if (trackedPosition == position) tracker.onError(PlaybackHealth.classify(errorCode))
        slots[position]?.let { slot ->
            if (slot.active && slot.ready) attempt.resumeMs = slot.player.currentPosition
            slot.ready = false
            detach(slot)
            planCache.refresh(attempt.key)
        }
        // Never retry speculative work. Promotion handles this failure once,
        // and repeated page append/selection callbacks cannot restart it.
        if (position == current && !scrollSuspended) recoverOrReport(position, attempt)
    }

    private fun recoverOrReport(position: Int, attempt: Attempt) {
        if (!attempt.retryable || !attempt.budget.tryAcquire()) {
            listener.onSlotState(position, SlotState.ERROR, attempt.error)
            settleFirstPlan(position)
            return
        }
        attempt.pending = true
        if (trackedPosition == position) tracker.onRetry()
        listener.onSlotState(position, SlotState.RESOLVING)
        scope.launch {
            delay(250)
            while (scrollSuspended && position == current && valid(position, attempt)) delay(100)
            attempt.pending = false
            if (position != current || !valid(position, attempt)) return@launch
            slots.remove(position)?.let(::releaseSlot)
            attempt.error = ""
            ensureSlot(position)
        }
    }

    private fun feedMaxHeight(): Int = settings.settings.value.defaultQuality
        .toIntOrNull()?.takeIf { it > 0 } ?: 720

    private suspend fun loadPlan(adapter: SourceAdapter, item: Item, maxHeight: Int): FeedPlan {
        val episodeId = feedEpisodeId(adapter, item)
        val request = PlayRequest(
            itemId = item.id, episodeId = episodeId, quality = "auto",
            maxHeight = maxHeight, preview = true, skipWarm = false,
            contentType = item.extraString("content_type"),
        )
        val plan = adapter.play(request)
        val stream = environment.chooseStream(plan, maxHeight)
            ?: throw SourceException("源没有返回可播放清晰度")
        // Hardware decoding only: unsupported codecs are reported by the
        // player instead of requesting an FFmpeg/transcode fallback.
        return FeedPlan(plan, stream, episodeId)
    }

    private fun beginTracking(position: Int, warm: Slot?) {
        endTracking()
        trackedPosition = position
        tracker.begin(prepared = warm?.player?.playbackState == Player.STATE_READY)
        warm?.decoderName?.let { tracker.onDecoderInitialized(it) }
    }

    private fun endTracking() {
        if (trackedPosition == null) return
        trackedPosition = null
        tracker.end()
    }

    private fun publishSlot(slot: Slot) {
        val state = if (slot.ready && slot.player.playbackState != Player.STATE_BUFFERING) SlotState.READY else SlotState.BUFFERING
        listener.onSlotState(slot.position, state)
        publishFirstFrame(slot)
    }

    private fun publishFirstFrame(slot: Slot) {
        val view = slot.frame.view ?: return
        if (!slot.frame.rendered || views[slot.position]?.view !== view || view.player !== slot.player) return
        if (slot.position == 0) StartupTrace.markOnce("first_frame", "position=0")
        listener.onFirstFrameChanged(slot.position, view, rendered = true)
        if (trackedPosition == slot.position) tracker.onFirstFrame()
    }

    private fun attach(slot: Slot, view: PlayerView) {
        if (slot.frame.view === view && view.player === slot.player) return
        detach(slot)
        slot.frame.bind(view, SystemClock.elapsedRealtime())
        listener.onFirstFrameChanged(slot.position, view, rendered = false)
        view.player = slot.player
    }

    private fun detach(slot: Slot) {
        if (settling === slot) cancelSettling()
        val view = slot.frame.view ?: return
        slot.frame.unbind()
        if (view.player === slot.player) view.player = null
        listener.onFirstFrameChanged(slot.position, view, rendered = false)
    }

    private fun releaseSlotsExcept(keep: IntRange) {
        val iterator = slots.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in keep) {
                iterator.remove()
                releaseSlot(entry.value)
            }
        }
    }

    private fun releaseSlot(slot: Slot) {
        detach(slot)
        runCatching { slot.player.release() }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch(Dispatchers.Main) {
            while (!released) {
                if (!manualPaused && dataSaverActive()) {
                    // Wi-Fi -> mobile while a card was autoplaying: stop the
                    // stream and drop look-ahead buffers instead of quietly
                    // burning mobile data.
                    manualPaused = true
                    manualRequested = false
                    releaseSlots()
                    selectionStarted = true // Keep this settled card available for a manual tap.
                    listener.onPlayingChanged(current, false)
                    listener.onSlotState(current, SlotState.PAUSED)
                    return@launch
                }
                if (!canPreload() && attempts.keys.any { it != current }) trimWindow(current)
                val slot = slots[current]
                if (slot != null) {
                    val player = slot.player
                    val positionMs = player.currentPosition.coerceAtLeast(0)
                    val bufferedMs = player.bufferedPosition.coerceAtLeast(0)
                    listener.onPositionChanged(current, positionMs, player.duration.coerceAtLeast(0), bufferedMs)
                    if (trackedPosition == current) {
                        val expected = player.playWhenReady && player.playbackState in Player.STATE_BUFFERING..Player.STATE_READY
                        val size = player.videoSize
                        tracker.onBuffering(expected && player.playbackState == Player.STATE_BUFFERING)
                        tracker.onSample(
                            width = size.width, height = size.height,
                            bufferedAheadMs = (bufferedMs - positionMs).coerceAtLeast(0),
                            supportedChoices = slot.supportedVideoTracks, playbackExpected = expected,
                        )
                    }
                    val attempt = attempts[current]
                    if (!scrollSuspended && attempt != null && attempt.error.isEmpty() && valid(current, attempt)) {
                        if (slot.player.playbackState == Player.STATE_BUFFERING) {
                            // Covers initial buffering, promoted previews and rebuffering after READY.
                            val now = SystemClock.elapsedRealtime()
                            if (slot.bufferingSince == 0L) slot.bufferingSince = now
                            if (now - slot.bufferingSince >= 15_000L) {
                                fail(current, attempt, "视频长时间无法加载，点按重试", retryable = true)
                                slot.player.stop()
                            }
                        } else {
                            slot.bufferingSince = 0L
                            watchFrozenFrame(slot, attempt)
                        }
                    }
                }
                kotlinx.coroutines.delay(500)
            }
        }
    }

    /**
     * Feed cards can enter READY but stop producing frames while the audio
     * clock keeps running (common on TV hardware decoders). Rebind the
     * TextureView once, then surface an error instead of showing one frame
     * forever.
     */
    private fun watchFrozenFrame(slot: Slot, attempt: Attempt) {
        val player = slot.player
        if (!slot.ready || !player.playWhenReady ||
            player.playbackState != Player.STATE_READY
        ) {
            slot.lastRenderedAt = SystemClock.elapsedRealtime()
            return
        }
        if (slot.frame.view == null) return
        val mime = player.videoFormat?.sampleMimeType
        if (mime == null || !mime.startsWith("video/")) return
        val now = SystemClock.elapsedRealtime()
        val count = player.videoDecoderCounters?.renderedOutputBufferCount ?: return
        if (slot.lastRenderedCount < 0 || count != slot.lastRenderedCount) {
            slot.lastRenderedCount = count
            slot.lastRenderedAt = now
            return
        }
        if (now - slot.lastRenderedAt < 8_000L) return
        slot.lastRenderedAt = now
        if (slot.frozenRetries == 0) {
            slot.frozenRetries++
            val registration = views[slot.position] ?: return
            if (trackedPosition == slot.position) tracker.onFallback()
            detach(slot)
            scope.launch {
                delay(150)
                if (slots[slot.position] === slot && valid(slot.position, attempt) && attempt.error.isEmpty() &&
                    views[slot.position] === registration && slot.frame.view == null
                ) attach(slot, registration.view)
            }
        } else {
            player.playWhenReady = false
            fail(slot.position, attempt, context.getString(cn.freeplayer.mini.R.string.player_frozen), false)
        }
    }

    private fun dataSaverActive(): Boolean {
        val prefs = settings.settings.value
        return prefs.dataSaver || (!prefs.dataSaverUserSet && !unmeteredNow())
    }
}

private const val NETWORK_CHECK_MS = 2_000L

private fun Item.sameFeedCard(other: Item): Boolean = id == other.id && extraString("vid") == other.extraString("vid")

internal class FeedPlayIntent(var requested: Boolean) {
    fun shouldPlay(active: Boolean, scrollSuspended: Boolean): Boolean = active && requested && !scrollSuspended
}

internal class FeedLookAhead(private val lowRam: Boolean) {
    fun decoders(preload: Boolean): Int = if (!preload) 0 else if (lowRam) 1 else 2
    fun plans(preload: Boolean): Int = decoders(preload) * 2
}

/** Evidence for one player/media item and one attachment, independent of playback state. */
internal class FeedFirstFrame<V : Any>(private val mediaId: String) {
    var view: V? = null
        private set
    var rendered = false
        private set
    private var attachedAt = 0L
    private var candidate = false

    fun bind(view: V, elapsedMs: Long) {
        this.view = view
        attachedAt = elapsedMs
        candidate = false
        rendered = false
    }

    fun unbind() {
        view = null
        candidate = false
        rendered = false
    }

    fun onAnalyticsFrame(eventMediaId: String?, renderTimeMs: Long) {
        candidate = view != null && eventMediaId == mediaId && renderTimeMs >= attachedAt
    }

    fun confirmOnOutput(boundView: V?, currentMediaId: String?): Boolean {
        val matches = candidate && boundView != null && boundView === view && currentMediaId == mediaId
        candidate = false
        if (rendered || !matches) return false
        rendered = true
        return true
    }
}

internal suspend fun feedEpisodeId(adapter: SourceAdapter, item: Item): String {
    item.extraString("vid").takeIf { it.isNotBlank() }?.let { return it }
    if (!adapter.supports(Cap.EPISODES)) return ""
    return withTimeoutOrNull(12_000) {
        try {
            adapter.episodes(item.id).episodes.firstOrNull { it.id.isNotBlank() }?.id.orEmpty()
        } catch (e: SourceException) {
            // Never replace an authorization failure with an item-only request.
            val missing = e.kind == SourceException.Kind.HTTP && (e.code == 404 || e.code == 405)
            if (e.kind != SourceException.Kind.UNSUPPORTED && !missing) throw e
            ""
        }
    }.orEmpty()
}

/** Feed-wide 2x lock, shared by recycled cards and all pooled players. */
object FeedSpeedLock {
    @Volatile
    var locked: Boolean = false

    fun speed(defaultSpeed: Float = 1f): Float = if (locked) 2f else defaultSpeed
}
