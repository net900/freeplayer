package cn.freeplayer.mini.core.player

import android.os.SystemClock
import java.util.Locale

/** Playback surfaces, not sources or media identifiers. */
enum class PlaybackSurface { PLAYER, FEED }

enum class PlaybackDecoderMode { HARDWARE, SOFTWARE }

/** The last visible attempt on one surface. Times are capped elapsed durations, never timestamps. */
@ConsistentCopyVisibility
data class PlaybackDiagnosticSnapshot internal constructor(
    val surface: PlaybackSurface,
    val prewarmed: Boolean,
    val preparedMs: Long?,
    val firstFrameMs: Long?,
    val rebufferCount: Int,
    val rebufferMs: Long,
    val droppedFrames: Int,
    val fallbackCount: Int,
    val retryCount: Int,
    val codecIdentifier: String?,
    val decoderMode: PlaybackDecoderMode?,
    val width: Int?,
    val height: Int?,
    val bufferedAheadMs: Long?,
    val supportedChoices: Int?,
    val lastError: PlaybackHealth?,
    val lastStall: PlaybackHealth?,
)

/**
 * An app-process, in-memory snapshot only. There is no event history, I/O or export path.
 * The newest visible attempt replaces the whole prior snapshot for that surface.
 */
object PlaybackDiagnostics {
    private val store = PlaybackDiagnosticStore(SystemClock::elapsedRealtime)

    fun track(surface: PlaybackSurface): PlaybackTracker = store.track(surface)
    fun snapshot(): List<PlaybackDiagnosticSnapshot> = store.snapshot()

    /** For owners that cache the initialized decoder before a warm promotion. */
    fun sanitizeCodecIdentifier(codecName: String?): String? = allowedCodec(codecName)?.identifier
}

/**
 * Bind a tracker to a player. Start on visible playback or warm promotion, not speculative preload.
 * Call [end] on replacement/release. Callbacks outside an attempt are ignored; the owner also must
 * guard stale callbacks when the same player/tracker is reused for a new attempt.
 */
interface PlaybackTracker {
    fun begin(prepared: Boolean = false)
    fun onPrepared()
    fun onFirstFrame()

    /** True only when expected, visible playback is buffering; repeating the same state is safe. */
    fun onBuffering(buffering: Boolean)

    /** The sole string input is matched against an exact decoder allowlist before storage. */
    fun onDecoderInitialized(codecName: String?, software: Boolean? = null)

    /** A callback's delta, not the lifetime counter. */
    fun onDroppedFrames(count: Int)
    fun onError(kind: PlaybackHealth)
    fun onFallback()
    fun onRetry()

    /** Numeric only. Position advancement is relative to the previous tick (null if indeterminate). */
    fun onSample(
        width: Int = 0,
        height: Int = 0,
        bufferedAheadMs: Long = 0L,
        supportedChoices: Int = 0,
        playbackExpected: Boolean = false,
        positionAdvanced: Boolean? = null,
        framesAdvanced: Boolean? = null,
    )

    fun end()
}

internal class PlaybackDiagnosticStore(private val elapsedMs: () -> Long) {
    private val lock = Any()
    private val latest = arrayOfNulls<Attempt>(PlaybackSurface.entries.size)

    fun track(surface: PlaybackSurface): PlaybackTracker = Tracker(surface)

    fun snapshot(): List<PlaybackDiagnosticSnapshot> = synchronized(lock) {
        val now = elapsedMs()
        latest.mapNotNull { it?.snapshot(now) }
    }

    private inner class Tracker(private val surface: PlaybackSurface) : PlaybackTracker {
        private var attempt: Attempt? = null

        private inline fun update(block: (Attempt) -> Unit): Unit = synchronized(lock) {
            val current = attempt
            if (current != null && latest[surface.ordinal] === current) block(current)
        }

        override fun begin(prepared: Boolean) {
            synchronized(lock) {
                val next = Attempt(surface, elapsedMs(), prepared)
                if (prepared) next.preparedMs = 0L
                attempt = next
                latest[surface.ordinal] = next
            }
        }

        override fun onPrepared() = update {
            val now = elapsedMs()
            if (it.preparedMs == null) it.preparedMs = duration(it.started, now)
            it.finishBuffering(now)
        }

        override fun onFirstFrame() = update {
            if (it.firstFrameMs == null) it.firstFrameMs = duration(it.started, elapsedMs())
        }

        override fun onBuffering(buffering: Boolean) = update {
            if (!buffering) {
                if (it.bufferingSince != null) it.finishBuffering(elapsedMs())
            } else if (it.bufferingSince == null) {
                val now = elapsedMs()
                it.bufferingSince = now
                it.freezeSince = null
                if (it.firstFrameMs != null) {
                    it.rebufferSince = now
                    it.rebufferCount = add(it.rebufferCount, 1)
                }
            }
        }

        override fun onDecoderInitialized(codecName: String?, software: Boolean?) {
            // Reject first, then keep only the canonical constant from the allowlist, never the input.
            val codec = allowedCodec(codecName)
            update {
                it.codecIdentifier = codec?.identifier
                it.decoderMode = when (software) {
                    true -> PlaybackDecoderMode.SOFTWARE
                    false -> PlaybackDecoderMode.HARDWARE
                    null -> codec?.mode
                }
            }
        }

        override fun onDroppedFrames(count: Int) = update {
            it.droppedFrames = add(it.droppedFrames, count, MAX_DROPPED_FRAMES)
        }

        override fun onError(kind: PlaybackHealth) = update {
            it.lastError = when (kind) {
                PlaybackHealth.NETWORK, PlaybackHealth.DECODER, PlaybackHealth.OTHER -> kind
                else -> PlaybackHealth.OTHER
            }
            it.finishBuffering(elapsedMs())
        }

        override fun onFallback() = update { it.fallbackCount = add(it.fallbackCount, 1) }
        override fun onRetry() = update { it.retryCount = add(it.retryCount, 1) }

        override fun onSample(
            width: Int,
            height: Int,
            bufferedAheadMs: Long,
            supportedChoices: Int,
            playbackExpected: Boolean,
            positionAdvanced: Boolean?,
            framesAdvanced: Boolean?,
        ) = update {
            if (width > 0 && height > 0) {
                it.width = width.coerceAtMost(MAX_DIMENSION)
                it.height = height.coerceAtMost(MAX_DIMENSION)
            }
            val ahead = bufferedAheadMs.coerceIn(0L, MAX_DURATION_MS)
            it.bufferedAheadMs = ahead.takeIf { bufferedAheadMs >= 0L }
            it.supportedChoices = supportedChoices.takeIf { count -> count >= 0 }?.coerceAtMost(MAX_CHOICES)
            val now = elapsedMs()
            val bufferingSince = it.bufferingSince
            if (playbackExpected && bufferingSince != null && bufferedAheadMs >= 0L &&
                duration(bufferingSince, now) >= PlaybackHealth.STALL_THRESHOLD_MS
            ) {
                when {
                    ahead <= PlaybackHealth.LOW_BUFFER_MS -> it.lastStall = PlaybackHealth.NETWORK_STALL
                    ahead >= PlaybackHealth.RENDERER_BUFFER_MS -> it.lastStall = PlaybackHealth.BUFFERED_STALL
                }
            }
            val freezeCandidate = playbackExpected && it.firstFrameMs != null && bufferingSince == null &&
                (positionAdvanced == false || (positionAdvanced == true && framesAdvanced == false)) &&
                ahead >= PlaybackHealth.ADEQUATE_BUFFER_MS
            if (freezeCandidate) {
                val since = it.freezeSince ?: now.also { instant -> it.freezeSince = instant }
                if (duration(since, now) >= PlaybackHealth.STALL_THRESHOLD_MS) it.lastStall = PlaybackHealth.POSSIBLE_FREEZE
            } else {
                it.freezeSince = null
            }
        }

        override fun end() {
            synchronized(lock) {
                update { it.finishBuffering(elapsedMs()) }
                attempt = null
            }
        }
    }

    private class Attempt(val surface: PlaybackSurface, val started: Long, val prewarmed: Boolean) {
        var preparedMs: Long? = null
        var firstFrameMs: Long? = null
        var bufferingSince: Long? = null
        var rebufferSince: Long? = null
        var freezeSince: Long? = null
        var rebufferCount = 0
        var rebufferMs = 0L
        var droppedFrames = 0
        var fallbackCount = 0
        var retryCount = 0
        var codecIdentifier: String? = null
        var decoderMode: PlaybackDecoderMode? = null
        var width: Int? = null
        var height: Int? = null
        var bufferedAheadMs: Long? = null
        var supportedChoices: Int? = null
        var lastError: PlaybackHealth? = null
        var lastStall: PlaybackHealth? = null

        fun finishBuffering(now: Long) {
            rebufferMs = totalBuffering(now)
            bufferingSince = null
            rebufferSince = null
            freezeSince = null
        }

        private fun totalBuffering(now: Long): Long =
            (rebufferMs + (rebufferSince?.let { duration(it, now) } ?: 0L)).coerceAtMost(MAX_DURATION_MS)

        fun snapshot(now: Long) = PlaybackDiagnosticSnapshot(
            surface, prewarmed, preparedMs, firstFrameMs, rebufferCount, totalBuffering(now), droppedFrames,
            fallbackCount, retryCount, codecIdentifier, decoderMode, width, height, bufferedAheadMs,
            supportedChoices, lastError, lastStall,
        )
    }

    private companion object {
        const val MAX_DURATION_MS = 600_000L
        const val MAX_COUNT = 999
        const val MAX_DROPPED_FRAMES = 99_999
        const val MAX_DIMENSION = 16_384
        const val MAX_CHOICES = 99

        fun duration(start: Long, end: Long): Long = (end - start).coerceIn(0L, MAX_DURATION_MS)

        fun add(current: Int, delta: Int, max: Int = MAX_COUNT): Int =
            current + delta.coerceIn(0, max - current)
    }
}

private data class AllowedCodec(val identifier: String, val mode: PlaybackDecoderMode?)

// Only these complete identifiers may escape into the diagnostics data. Prefix matches are not safe.
private val allowedCodecs = listOf(
    AllowedCodec("c2.android.avc.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("c2.android.hevc.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("c2.android.av1.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("c2.android.av1-dav1d.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("c2.android.vp9.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("omx.google.h264.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("omx.google.hevc.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("omx.google.vp9.decoder", PlaybackDecoderMode.SOFTWARE),
    AllowedCodec("c2.qti.avc.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.qti.hevc.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.qti.av1.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.qti.vp9.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.qcom.video.decoder.avc", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.qcom.video.decoder.hevc", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.qcom.video.decoder.vp9", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.exynos.avc.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.exynos.hevc.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.exynos.avc.dec", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.exynos.hevc.dec", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.mtk.avc.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("c2.mtk.hevc.decoder", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.mtk.video.decoder.avc", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.mtk.video.decoder.hevc", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.amlogic.avc.decoder.awesome", PlaybackDecoderMode.HARDWARE),
    AllowedCodec("omx.amlogic.hevc.decoder.awesome", PlaybackDecoderMode.HARDWARE),
).associateBy { it.identifier }

private fun allowedCodec(name: String?): AllowedCodec? {
    if (name == null || name.length !in 1..64 || name.any {
            it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it != '.' && it != '-' && it != '_'
        }
    ) return null
    return allowedCodecs[name.lowercase(Locale.ROOT)]
}
