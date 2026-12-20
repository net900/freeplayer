package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

/** Hongguo favorites belong to the account even on a gateway without this capability. */
internal fun SourceAdapter.usesHongguoCloudFavorites(): Boolean =
    record.builtin && ((record.isGateway && record.id == "hongguo") ||
        (record.isLocalJs && record.id == "hongguo-v2"))

internal data class FavoriteEpisode(val vid: String, val index: Int)

internal fun Item.favoriteEpisode(): FavoriteEpisode? {
    fun field(key: String): String = when (val value = extra?.opt(key)) {
        is Number, is String -> value.toString().trim()
        else -> ""
    }
    val vid = field("vid").ifBlank { field("episode_id") }
    val index = field("vid_index").toIntOrNull()?.takeIf { it > 0 }
        ?: field("episode_index").toIntOrNull()?.coerceAtLeast(0) ?: 0
    return if (vid.isNotBlank() || index > 0) FavoriteEpisode(vid, index) else null
}

internal data class CloudFavoriteGroup(
    val item: Item,
    val hasShowFavorite: Boolean,
    val episodes: List<FavoriteEpisode>,
)

/** Item.id is the show; vid/index (when present) belongs to the returned episode. */
internal fun groupHongguoFavorites(rows: List<Item>): List<CloudFavoriteGroup> =
    rows.filter { it.id.isNotBlank() }.groupBy { it.id }.values.map { items ->
        val showRows = items.filter { it.favoriteEpisode() == null }
        val episodes = items.mapNotNull(Item::favoriteEpisode)
        val identified = episodes.filter { it.vid.isNotBlank() }.groupBy { it.vid }.values.map { matches ->
            matches.firstOrNull { it.index > 0 } ?: matches.first()
        }
        val knownIndices = identified.mapTo(mutableSetOf()) { it.index }
        val indexOnly = episodes.filter { it.vid.isBlank() && it.index !in knownIndices }.distinctBy { it.index }
        CloudFavoriteGroup(showRows.firstOrNull { it.title.isNotBlank() } ?: items.firstOrNull { it.title.isNotBlank() }
            ?: items.first(), showRows.isNotEmpty(),
            (identified + indexOnly).sortedBy { it.index.takeIf { index -> index > 0 } ?: Int.MAX_VALUE })
    }

/** Do not turn a failed list read (or a row for an episode) into a show favorite status. */
internal suspend fun SourceAdapter.hongguoShowFavorite(itemId: String): Boolean = withContext(Dispatchers.IO) {
    readHongguoFavoritePages { rows -> rows.any { it.id == itemId && it.favoriteEpisode() == null } }
}

internal suspend fun SourceAdapter.hongguoFavoriteGroups(): List<CloudFavoriteGroup> = withContext(Dispatchers.IO) {
    val rows = mutableListOf<Item>()
    readHongguoFavoritePages { rows.addAll(it); false }
    groupHongguoFavorites(rows)
}

private suspend fun SourceAdapter.readHongguoFavoritePages(stop: (List<Item>) -> Boolean): Boolean {
    var cursor = ""
    val visited = mutableSetOf<String>()
    do {
        currentCoroutineContext().ensureActive()
        val page = favorites(cursor, limit = 50)
        if (stop(page.items)) return true
        cursor = page.next
    } while (cursor.isNotBlank() && visited.add(cursor))
    return false
}

/** Resolve only an exact index, never another episode on an incomplete/missing list. */
internal suspend fun SourceAdapter.favoriteEpisodeVid(itemId: String, episode: FavoriteEpisode): String? {
    if (episode.vid.isNotBlank()) return episode.vid
    if (episode.index <= 0) return null
    var cursor = ""
    val visited = mutableSetOf<String>()
    do {
        currentCoroutineContext().ensureActive()
        val page = episodes(itemId, cursor)
        page.episodes.firstOrNull { it.index == episode.index && it.id.isNotBlank() }?.let { return it.id }
        cursor = page.next
    } while (cursor.isNotBlank() && visited.add(cursor))
    return null
}

internal fun Throwable.isFavoriteAuthError(): Boolean =
    this is SourceException && code in listOf(401, 40100, 403, 40300)
