package cn.freeplayer.mini.feature.player

import cn.freeplayer.mini.core.ui.Tokens

/** One request owns the standby slot until it is either consumed or cancelled.
 * Media3 can report READY repeatedly (including synchronously during a seek). */
internal class EpisodeHandoff {
    class Target(val id: String, val index: Int, val position: Long, val paused: Boolean, val quality: Boolean = false)

    var pending: Target? = null
        private set
    private var armedMedia: String? = null
    private var startedAt = 0L

    fun begin(target: Target, now: Long) {
        pending = target
        armedMedia = null
        startedAt = now
    }

    fun arm(target: Target, mediaId: String): Boolean {
        if (target !== pending) return false
        armedMedia = mediaId
        return true
    }

    fun consume(mediaId: String?): Target? {
        if (mediaId == null || mediaId != armedMedia) return null
        return cancel()
    }

    fun cancel(): Target? {
        val previous = pending
        pending = null
        armedMedia = null
        return previous
    }

    fun timedOut(now: Long): Boolean = pending != null && now - startedAt >= TIMEOUT_MS

    companion object {
        const val TIMEOUT_MS = 15_000L
        fun usableUntil(expiry: Long, now: Long) = expiry <= 0L || now + 20_000L < expiry
    }
}

/** Episode surface dissolve duration; zero under reduced motion so the cut is immediate. */
internal fun episodeCrossfadeMs(seamless: Boolean, motionEnabled: Boolean): Long = when {
    !motionEnabled -> 0L
    seamless -> Tokens.motionQuickMs
    else -> Tokens.motionCrossfadeMs
}
