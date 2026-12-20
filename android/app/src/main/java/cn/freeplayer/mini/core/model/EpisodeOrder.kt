package cn.freeplayer.mini.core.model

/**
 * Episode lists arrive in whatever order a source likes (often newest first).
 * The player's next/previous gestures and auto-next must follow episode numbers,
 * not the wire order, otherwise the second swipe falls off the end of the list.
 *
 * [sorted] is a stable sort, so sources that leave every index at 0 keep their
 * original order.
 */
object EpisodeOrder {

    fun sorted(episodes: List<Episode>): List<Episode> = episodes.sortedBy { it.index }

    fun sortInPlace(episodes: MutableList<Episode>) {
        if (episodes.size < 2) return
        val ordered = sorted(episodes)
        episodes.clear()
        episodes.addAll(ordered)
    }

    /**
     * Resolves the next episode without relying on wire order. A plan-provided
     * id is trusted only when it is a real episode after [currentId] (or when
     * the current id is not in the list at all); this prevents a stale plan
     * from sending playback backwards.
     */
    fun next(
        episodes: List<Episode>,
        currentId: String,
        currentIndex: Int,
        planNextId: String,
    ): Episode? {
        val ordered = sorted(episodes)
        val currentPos = ordered.indexOfFirst { it.id == currentId }
        if (planNextId.isNotEmpty() && planNextId != currentId) {
            val planPos = ordered.indexOfFirst { it.id == planNextId }
            if (planPos >= 0 && (currentPos < 0 || planPos > currentPos)) {
                return ordered[planPos]
            }
            if (planPos < 0 && (currentPos < 0 || currentPos == ordered.lastIndex)) {
                // The source knows an episode id the current page has not
                // listed yet; keep the chain alive and reconcile on the next
                // page load.
                return Episode(planNextId, maxOf(currentIndex + 1, 1), "", 0, null)
            }
        }
        if (currentPos >= 0) {
            ordered.getOrNull(currentPos + 1)?.let { return it }
        }
        if (currentIndex > 0) {
            ordered.firstOrNull { it.index > currentIndex }?.let { return it }
        }
        return null
    }

    /** Previous episode in episode-number order; null at the head. */
    fun previous(episodes: List<Episode>, currentId: String, currentIndex: Int): Episode? {
        val ordered = sorted(episodes)
        val currentPos = ordered.indexOfFirst { it.id == currentId }
        if (currentPos > 0) return ordered[currentPos - 1]
        if (currentIndex > 1) {
            return ordered.lastOrNull { it.index in 1 until currentIndex }
        }
        return null
    }
}