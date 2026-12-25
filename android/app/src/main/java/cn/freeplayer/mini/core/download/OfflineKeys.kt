package cn.freeplayer.mini.core.download

import cn.freeplayer.mini.core.model.Stream

/**
 * Stable identity for a downloaded episode. The same key is used for the
 * Media3 download ID, the custom cache key and the key written into playback
 * MediaItems, so a completed download is found offline without re-resolving
 * the source. Quality is part of the key: downloading the same episode at a
 * different resolution is a separate (and deliberately replaceable) object.
 */
object OfflineKeys {

    fun key(sourceId: String, itemId: String, episodeId: String, stream: Stream): String =
        "${sourceId}|${itemId}|${episodeId}|${qualityToken(stream)}"

    fun key(tag: String, stream: Stream): String = "${tag}|${qualityToken(stream)}"

    fun qualityToken(stream: Stream): String {
        val base = when {
            stream.height > 0 -> "${stream.height}P"
            stream.id.isNotEmpty() -> stream.id
            stream.quality.isNotEmpty() -> stream.quality
            else -> "auto"
        }
        // Preserve legacy keys for H.264/unknown streams so existing downloads
        // remain playable, but keep HEVC/VVC renditions at the same height apart.
        val codec = stream.codec.trim().lowercase()
        val variant = when {
            codec.isEmpty() || codec.startsWith("avc") || codec.startsWith("h264") ||
                codec.startsWith("h.264") || codec == "video/avc" -> ""
            else -> codec.filter { it.isLetterOrDigit() }.take(12)
        }
        return if (variant.isEmpty()) base else "$base-$variant"
    }
}