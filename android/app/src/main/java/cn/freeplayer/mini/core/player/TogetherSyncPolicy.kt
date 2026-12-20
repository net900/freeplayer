package cn.freeplayer.mini.core.player

import kotlin.math.abs

/**
 * Guest-side drift policy for "watch together".
 *
 * A hard seek flushes the decoder and can visibly drop frames. The host sends
 * a state every second, so small network jitter must be ignored; only a large
 * drift after the player is READY is corrected, and not more often than once
 * per [MIN_SEEK_INTERVAL_MS]. This prevents the old loop where a buffering
 * guest was seeked every second and could never finish buffering.
 */
object TogetherSyncPolicy {
    const val LAN_TOLERANCE_MS = 4_000L
    const val RELAY_TOLERANCE_MS = 6_000L
    const val MIN_SEEK_INTERVAL_MS = 4_000L

    fun shouldSeek(
        ready: Boolean,
        switching: Boolean,
        driftMs: Long,
        viaRelay: Boolean,
        nowMs: Long,
        lastSeekAtMs: Long,
    ): Boolean {
        if (!ready || switching) return false
        val tolerance = if (viaRelay) RELAY_TOLERANCE_MS else LAN_TOLERANCE_MS
        if (abs(driftMs) <= tolerance) return false
        return nowMs - lastSeekAtMs >= MIN_SEEK_INTERVAL_MS
    }
}
