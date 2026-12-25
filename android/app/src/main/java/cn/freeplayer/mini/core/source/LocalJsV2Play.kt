package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.DecryptionSpec
import cn.freeplayer.mini.core.model.DirectPlayback
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.Stream
import org.json.JSONObject

internal fun decodeDirectPlay(
    data: JSONObject, sourceId: String, request: PlayRequest, policy: LocalJsV2HttpPolicy,
    nowMs: Long = System.currentTimeMillis(),
    mediaHeaders: Map<String, String> = emptyMap(),
): MediaPlan {
    if (data.opt("source") != sourceId || data.opt("item_id") != request.itemId ||
        data.opt("episode_id") != request.episodeId) invalidV2("V2 play result identity mismatch")
    data.requireDirectFields(PLAN_FIELDS)
    val decryption = decodeV2Decryption(data.optJSONObject("decryption"))
    val expiry = data.exactInteger("expires_at")?.takeIf { it in 1..253_402_300_799L }
        ?: invalidV2("V2 plan requires integer Unix seconds in expires_at")
    val expiryMs = expiry * 1_000L
    if (expiryMs <= nowMs) unsupportedV2Play("V2 media plan has expired")
    val entries = data.optJSONArray("streams") ?: invalidV2("V2 plan requires a streams array")
    if (entries.length() == 0) unsupportedV2Play("V2 plan has no direct stream")
    val first = entries.optJSONObject(0) ?: invalidV2("Invalid V2 stream")
    val isHls = first.opt("protocol") == "hls" || first.opt("container") == "hls" ||
        first.opt("mime_type") == "application/vnd.apple.mpegurl"
    if (isHls && decryption.required) unsupportedV2Play("V2 HLS playback requires clear media")
    val seen = hashSetOf<String>()
    val streams = List(entries.length()) { i ->
        val stream = entries.optJSONObject(i) ?: invalidV2("Invalid V2 stream")
        stream.requireDirectFields(STREAM_FIELDS)
        if (isHls) {
            if (stream.opt("protocol") != "hls" || stream.opt("container") != "hls" ||
                stream.opt("mime_type") != "application/vnd.apple.mpegurl") {
                unsupportedV2Play("V2 playback requires all streams to share one container")
            }
            val codec = stream.requiredText("codec").lowercase()
            if (codec !in V2_HLS_CODECS) unsupportedV2Play("V2 HLS codec is not supported")
            val id = stream.requiredText("id")
            if (!seen.add(id)) invalidV2("Duplicate V2 stream ID")
            val streamDecryption = if (stream.has("decryption")) {
                decodeV2Decryption(stream.optJSONObject("decryption"))
            } else CLEAR
            if (streamDecryption.required) unsupportedV2Play("V2 HLS playback requires clear media")
            Stream(
                id = id, quality = stream.requiredText("quality"),
                height = stream.dimension("height"), width = stream.dimension("width"), bandwidth = 0,
                codec = codec, container = "hls", mimeType = "application/vnd.apple.mpegurl",
                url = policy.directMediaUrl(stream.requiredText("url")).toString(), extra = null,
                decryption = streamDecryption,
            )
        } else {
            if (stream.opt("protocol") != "http" || stream.opt("container") != "mp4" ||
                stream.opt("mime_type") != "video/mp4") {
                unsupportedV2Play("V2 only supports direct MP4 or HLS streams")
            }
            val codec = stream.requiredText("codec").lowercase()
            if (codec !in V2_CODECS) unsupportedV2Play("V2 stream codec is not supported")
            val id = stream.requiredText("id")
            if (!seen.add(id)) invalidV2("Duplicate V2 stream ID")
            val streamDecryption = if (stream.has("decryption")) {
                decodeV2Decryption(stream.optJSONObject("decryption"))
            } else null
            Stream(
                id = id, quality = stream.requiredText("quality"),
                height = stream.dimension("height"), width = stream.dimension("width"), bandwidth = 0,
                codec = codec, container = "mp4", mimeType = "video/mp4",
                url = policy.directMediaUrl(stream.requiredText("url")).toString(), extra = null,
                decryption = streamDecryption,
            )
        }
    }
    val next = if (data.has("next_episode_id")) data.opt("next_episode_id") as? String
        ?: invalidV2("Invalid V2 next_episode_id") else ""
    val duration = if (data.has("duration_ms")) data.exactInteger("duration_ms")?.takeIf { it >= 0L }
        ?: invalidV2("Invalid V2 duration_ms") else 0L
    val extra = data.optJSONObject("extra")
    return MediaPlan(
        itemId = request.itemId, episodeId = request.episodeId, streams = streams,
        decryption = decryption, expiresAt = expiry.toString(), nextEpisodeId = next, downgraded = false, durationMs = duration,
        extra = extra, directPlayback = DirectPlayback(sourceId, expiryMs),
        thumbs = cn.freeplayer.mini.core.model.ThumbStrip.from(extra?.optJSONObject("thumbs")),
        mediaHeaders = mediaHeaders,
    )
}

private val PLAN_FIELDS = setOf(
    "source", "item_id", "episode_id", "expires_at", "streams", "decryption", "headers", "next_episode_id", "duration_ms", "extra",
)
private val STREAM_FIELDS = setOf("id", "protocol", "container", "codec", "mime_type", "url", "quality", "width", "height", "headers", "decryption")
private val CLEAR_FIELDS = setOf("location", "scheme", "required")
private val CLIENT_FIELDS = setOf("location", "scheme", "algorithm", "required", "key_hex", "iv_size", "kid_hex")
private val V2_CODECS = setOf("h264", "hevc", "bytevc2")
private val V2_HLS_CODECS = setOf("h264", "hevc")
private val CLEAR = DecryptionSpec(false, "none", "none", "", "", 0, emptyMap())
private val KEY_RE = Regex("^[0-9a-fA-F]{32}$")

/**
 * V2 accepts two explicit media protections: no protection, or a client-side
 * CENC-AES-CTR key. Anything delegated to a server/proxy is rejected because
 * V2 has no local gateway.
 */
private fun decodeV2Decryption(json: JSONObject?): DecryptionSpec {
    if (json == null) unsupportedV2Play("V2 requires an explicit decryption plan")
    val fields = json.keys().asSequence().toSet()
    if (fields == CLEAR_FIELDS && json.opt("required") == false &&
        json.opt("location") == "none" && json.opt("scheme") == "none") {
        return CLEAR
    }
    if (fields.all { it in CLIENT_FIELDS } && json.opt("required") == true &&
        json.opt("location") == "client" && json.opt("scheme") == "cenc-ctr" &&
        json.opt("algorithm") == "cenc-aes-ctr" && json.exactInteger("iv_size") == 8L) {
        val key = (json.opt("key_hex") as? String).orEmpty()
        if (!KEY_RE.matches(key)) unsupportedV2Play("V2 CENC key is invalid")
        val kid = (json.opt("kid_hex") as? String).orEmpty()
        if (kid.isNotEmpty() && !KEY_RE.matches(kid)) unsupportedV2Play("V2 CENC KID is invalid")
        val params = if (kid.isEmpty()) emptyMap() else mapOf("kid_hex" to kid.lowercase())
        return DecryptionSpec(true, "cenc-aes-ctr", "client", "", key.lowercase(), 8, params)
    }
    unsupportedV2Play("V2 protected or delegated playback is not supported")
}

private fun JSONObject.requireDirectFields(fields: Set<String>) {
    if (has("headers") && optJSONObject("headers")?.length() != 0) {
        unsupportedV2Play("V2 media request headers are not supported")
    }
    if (keys().asSequence().any { it !in fields }) unsupportedV2Play("V2 plan contains unsupported media fields")
}

private fun JSONObject.requiredText(key: String): String =
    (opt(key) as? String)?.takeIf { it.isNotBlank() } ?: invalidV2("Missing V2 media $key")

private fun JSONObject.exactInteger(key: String): Long? = (opt(key) as? Number)?.toDouble()?.let {
    val integer = it.toLong()
    integer.takeIf { _ -> it == integer.toDouble() && it in -9_007_199_254_740_991.0..9_007_199_254_740_991.0 }
}

private fun JSONObject.dimension(key: String): Int =
    exactInteger(key)?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: invalidV2("Invalid V2 media $key")

internal fun unsupportedV2Play(message: String): Nothing = throw SourceException(
    message, kind = SourceException.Kind.UNSUPPORTED, protocolCode = "unsupported",
)
