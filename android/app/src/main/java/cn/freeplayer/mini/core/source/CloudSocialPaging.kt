package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import kotlinx.coroutines.CancellationException

/**
 * Walk every page of a cloud shelf (bounded) instead of concluding "not found"
 * from the first page. Errors are propagated so callers keep "unknown" rather
 * than writing a false negative.
 */
private suspend fun SourceAdapter.anyAcrossPages(
    maxPages: Int,
    limit: Int,
    fetch: suspend (String, Int) -> ItemPage,
    match: (Item) -> Boolean,
): Boolean {
    var cursor = ""
    val seenCursors = HashSet<String>()
    repeat(maxPages) {
        val page = fetch(cursor, limit)
        if (page.items.any(match)) return true
        val next = page.next.trim()
        if (next.isEmpty() || !seenCursors.add(next)) return false
        cursor = next
    }
    return false
}

internal suspend fun SourceAdapter.likedAcrossPages(
    itemId: String,
    vid: String = "",
    limit: Int = 100,
    maxPages: Int = 50,
): Boolean {
    if (!supports(Cap.LIKE)) return false
    return anyAcrossPages(maxPages, limit, { cursor, size -> likes(cursor, size) }) { entry ->
        entry.id == itemId && (vid.isBlank() ||
            entry.extraString("vid").ifBlank { entry.extraString("episode_id") } == vid)
    }
}

internal suspend fun SourceAdapter.followedAcrossPages(
    itemId: String,
    limit: Int = 100,
    maxPages: Int = 50,
): Boolean {
    if (!supports(Cap.FOLLOW)) return false
    return anyAcrossPages(maxPages, limit, { cursor, size -> follows(cursor, size) }) { it.id == itemId }
}

internal suspend fun SourceAdapter.reservedAcrossPages(
    itemId: String,
    limit: Int = 100,
    maxPages: Int = 50,
): Boolean {
    if (!supports(Cap.RESERVE)) return false
    return anyAcrossPages(maxPages, limit, { cursor, size -> reservations(cursor, size) }) { it.id == itemId }
}

internal suspend fun SourceAdapter.favoriteIdsAcrossPages(
    limit: Int = 100,
    maxPages: Int = 50,
): Set<String> {
    val ids = LinkedHashSet<String>()
    if (!supports(Cap.FAVORITE)) return ids
    var cursor = ""
    val seenCursors = HashSet<String>()
    var pages = 0
    while (pages < maxPages) {
        val page = try {
            favorites(cursor, limit)
        } catch (e: CancellationException) {
            throw e
        }
        pages++
        page.items.forEach { if (it.id.isNotBlank()) ids += it.id }
        val next = page.next.trim()
        if (next.isEmpty() || !seenCursors.add(next)) break
        cursor = next
    }
    return ids
}
