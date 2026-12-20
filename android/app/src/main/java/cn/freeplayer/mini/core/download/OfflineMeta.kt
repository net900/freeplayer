package cn.freeplayer.mini.core.download

import org.json.JSONObject

/**
 * Display metadata for one offline episode. Media3's DownloadRequest carries
 * the media URI and cache key, not the series title/cover needed by the
 * downloads shelf, so the small record is persisted beside it (never in the
 * video cache itself).
 */
data class OfflineMeta(
    val id: String,
    val sourceId: String,
    val itemId: String,
    val episodeId: String,
    val episodeIndex: Int,
    val seriesTitle: String,
    val episodeTitle: String,
    val cover: String,
    val quality: String,
    val contentType: String = "",
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("source_id", sourceId)
        put("item_id", itemId)
        put("episode_id", episodeId)
        put("episode_index", episodeIndex)
        put("series_title", seriesTitle)
        put("episode_title", episodeTitle)
        put("cover", cover)
        put("quality", quality)
        if (contentType.isNotBlank()) put("content_type", contentType)
        put("created_at", createdAt)
    }.toString()

    val episodeLabel: String
        get() = episodeTitle.ifBlank {
            if (episodeIndex > 0) "第 $episodeIndex 集" else "正片"
        }

    companion object {
        fun fromJson(raw: String): OfflineMeta? = runCatching {
            val json = JSONObject(raw)
            val id = json.optString("id")
            if (id.isEmpty()) return@runCatching null
            OfflineMeta(
                id = id,
                sourceId = json.optString("source_id"),
                itemId = json.optString("item_id"),
                episodeId = json.optString("episode_id"),
                episodeIndex = json.optInt("episode_index"),
                seriesTitle = json.optString("series_title"),
                episodeTitle = json.optString("episode_title"),
                cover = json.optString("cover"),
                quality = json.optString("quality"),
                contentType = json.optString("content_type"),
                createdAt = json.optLong("created_at"),
            )
        }.getOrNull()

        /** Fallback when a request exists without metadata (older install). */
        fun fromRequest(id: String, uri: String): OfflineMeta {
            val name = uri.substringAfterLast('/').substringBefore('?').ifBlank { "已下载视频" }
            return OfflineMeta(
                id = id,
                sourceId = "",
                itemId = "",
                episodeId = "",
                episodeIndex = 0,
                seriesTitle = name,
                episodeTitle = "",
                cover = "",
                quality = "",
                createdAt = 0,
            )
        }
    }
}