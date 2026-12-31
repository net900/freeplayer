@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.util.EventLogger
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.Stream
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * One shared Media3 player factory. Players are always created on the main
 * thread; decoding is hardware-accelerated when the device supports the codec.
 *
 * Ordinary playback is deliberately **memory-only** and network-direct:
 * ExoPlayer's load control and the three-player feed pool hold the current/next
 * episodes in RAM, and no disk cache is involved. Offline downloads use a
 * separate CacheDataSource only from DownloadsActivity. Keeping the two paths
 * apart means an incomplete/corrupt download span can never stall or flash
 * normal online playback (see Media3 issues #1755 and #1801).
 */
class PlaybackEnvironment(private val context: Context) {

    private val initLock = Any()
    private var dataSourceFactoryRef: DataSource.Factory? = null
    private val codecLock = Any()
    private val directMediaCalls by lazy(::directMediaHttpClient)
    private val mediaCdnDns by lazy { MediaCdnDns() }

    @Volatile
    private var cachedCodecs: Set<String>? = null

    private fun dataSourceFactory(): DataSource.Factory {
        dataSourceFactoryRef?.let { return it }
        synchronized(initLock) {
            dataSourceFactoryRef?.let { return it }
            val http = DefaultHttpDataSource.Factory()
                .setUserAgent(USER_AGENT)
                .setConnectTimeoutMs(12_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
            val factory = DefaultDataSource.Factory(context, http)
            dataSourceFactoryRef = factory
            return factory
        }
    }

    fun newPlayer(
        feedPreview: Boolean = false,
        softwareDecoder: Boolean = false,
        handleAudioFocus: Boolean = true,
    ): ExoPlayer {
        // HLS and progressive MP4 are both detected from the URL by Media3.
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory())
        val loadControl = if (feedPreview) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(6_000, 30_000, 800, 1_500)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(12_000, 120_000, 1_000, 2_500)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        }
        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
                .build()
        }
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            // Seeks land on a sync frame instead of decoding from the exact
            // requested frame. Together-room drift correction and episode
            // skips then do not flush the decoder for a whole GOP.
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setRenderersFactory(
                if (softwareDecoder) SoftwareRenderersFactory(context)
                else DefaultRenderersFactory(context),
            )
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                handleAudioFocus,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                // Keep decoding/audio alive when the screen turns off while the
                // background playback foreground service is running.
                setWakeMode(C.WAKE_MODE_NETWORK)
                if (BuildConfig.DEBUG) addAnalyticsListener(EventLogger())
            }
    }

    fun supportsHevc(): Boolean = supportsMime("video/hevc")

    fun supportsVvc(): Boolean =
        supportsMime("video/vvc") || supportsMime("video/h266") || supportsMime("video/vvc1")

    fun isCodecSupported(codec: String): Boolean {
        val c = codec.lowercase()
        if (c.isBlank()) return true
        return when {
            c.contains("vvc") || c.contains("h266") || c.contains("bytevc2") || c.contains("bvc2") -> supportsVvc()
            c.contains("hevc") || c.contains("h265") -> supportsHevc()
            c.contains("avc") || c.contains("h264") -> supportsMime("video/avc")
            c.contains("av1") -> supportsMime("video/av01")
            c.contains("vp9") || c.contains("vp09") -> supportsMime("video/x-vnd.on2.vp9")
            c.contains("mpeg4") -> supportsMime("video/mp4v-es")
            else -> true
        }
    }

    /** Highest decodable stream, preferring the quality budget; VVC previews fall back to HEVC. */
    fun chooseStream(
        plan: MediaPlan,
        maxHeight: Int,
        excludedHeights: Set<Int> = emptySet(),
        excludedUrls: Set<String> = emptySet(),
    ): Stream? {
        val usable = plan.streams.filter {
            it.url.isNotEmpty() && it.height !in excludedHeights && it.url !in excludedUrls
        }
        if (usable.isEmpty()) return null
        val within = if (maxHeight > 0) usable.filter { it.height == 0 || it.height <= maxHeight } else usable
        val heightKey = { stream: Stream -> if (stream.height == 0) Int.MAX_VALUE else stream.height }
        within.filter { isCodecSupported(it.codec) }.maxByOrNull(heightKey)?.let { return it }
        // Do not fall back to a codec this device cannot decode (e.g. a VVC
        // preview at 720p) when a higher decodable stream exists (HEVC 1080p).
        usable.filter { isCodecSupported(it.codec) }.maxByOrNull(heightKey)?.let { return it }
        return within.maxByOrNull(heightKey) ?: usable.maxByOrNull(heightKey)
    }

    fun supportsMime(mime: String): Boolean {
        cachedCodecs?.let { return it.contains(mime) }
        return synchronized(codecLock) {
            cachedCodecs?.let { return@synchronized it.contains(mime) }
            val types = HashSet<String>()
            runCatching {
                val list = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (info.isEncoder) continue
                    types.addAll(info.supportedTypes)
                }
            }
            cachedCodecs = types
            types.contains(mime)
        }
    }

    /** Drop resolver and edge caches after Wi-Fi/cellular handover. */
    fun onNetworkChanged() {
        mediaCdnDns.clear()
        OkHttpMediaDataSource.clearSession()
    }

    /**
     * Keep every online bind (including standby and decoder replacement) on
     * the plan's transport. [containerOverride] is the one-shot container
     * fallback used when a source mislabels HLS as MP4 (or vice versa).
     */
    internal fun setOnlineMedia(
        player: ExoPlayer, plan: MediaPlan, stream: Stream, tag: String, startMs: Long? = null,
        containerOverride: String? = null,
    ) {
        if (plan.directPlayback != null) {
            val source = DirectMedia(plan, stream, tag, directMediaCalls, mediaCdnDns).mediaSource(containerOverride)
            if (startMs == null) player.setMediaSource(source) else player.setMediaSource(source, startMs)
        } else {
            val item = mediaItem(plan, stream, tag, containerOverride)
            val factory = OkHttpMediaDataSource.Factory(mediaCdnDns, plan.mediaHeaders)
            val source = DefaultMediaSourceFactory(factory).createMediaSource(item)
            if (startMs == null) player.setMediaSource(source) else player.setMediaSource(source, startMs)
        }
    }

    private fun mediaItem(plan: MediaPlan, stream: Stream, tag: String, containerOverride: String? = null): MediaItem {
        val mime = when (containerOverride) {
            "hls" -> MimeTypes.APPLICATION_M3U8
            "mp4" -> MimeTypes.VIDEO_MP4
            else -> stream.mimeType.takeIf { it.isNotEmpty() }
        }
        val builder = MediaItem.Builder()
            .setUri(stream.url)
            .setMediaId(tag)
            .setMimeType(mime)
        val subtitles = sidecarSubtitles(plan, stream)
        if (subtitles.isNotEmpty()) builder.setSubtitleConfigurations(subtitles)
        return builder.build()
    }

    /**
     * Sidecar SRT/VTT/ASS tracks are an optional protocol extension: sources
     * that publish `subtitles` in `plan.extra` or `stream.extra`, or a single
     * `subtitle_url`, get native track selection with no separate UI.
     */
    private fun sidecarSubtitles(plan: MediaPlan, stream: Stream): List<MediaItem.SubtitleConfiguration> {
        val out = mutableListOf<MediaItem.SubtitleConfiguration>()
        listOf(stream.extra, plan.extra).forEach { extra ->
            if (extra == null) return@forEach
            val array = extra.optJSONArray("subtitles")
                ?: extra.optJSONObject("subtitles")?.optJSONArray("items")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    subtitleConfig(obj)?.let(out::add)
                }
            }
            val single = extra.optString("subtitle_url").ifEmpty { extra.optString("subtitle") }
            if (single.isNotBlank()) {
                subtitleConfig(org.json.JSONObject().put("url", single))?.let(out::add)
            }
        }
        return out.distinctBy { it.uri.toString() }
    }

    private fun subtitleConfig(json: org.json.JSONObject): MediaItem.SubtitleConfiguration? {
        val url = json.optString("url").ifEmpty { json.optString("src") }.trim()
        if (url.isEmpty()) return null
        val mime = json.optString("mime_type").ifEmpty { json.optString("mime") }
            .ifEmpty { subtitleMime(url) }
        val builder = MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setMimeType(mime)
        json.optString("label").ifEmpty { json.optString("name") }
            .takeIf { it.isNotEmpty() }?.let(builder::setLabel)
        json.optString("language").ifEmpty { json.optString("lang") }
            .takeIf { it.isNotEmpty() }?.let(builder::setLanguage)
        if (json.optBoolean("default")) builder.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        return builder.build()
    }

    private fun subtitleMime(url: String): String = when {
        url.substringBefore('?').endsWith(".ass", true) ||
            url.substringBefore('?').endsWith(".ssa", true) -> "text/x-ssa"
        url.substringBefore('?').endsWith(".vtt", true) -> "text/vtt"
        else -> "application/x-subrip"
    }

    companion object {
        const val USER_AGENT = "FreePlayerMini/1.0 (Android)"
    }
}

/** One main-thread budget per playback intent, shared across re-resolution and player replacement. */
internal class PlaybackRefreshBudget {
    private var attempts = 0
    private var limit = 1

    /** IP-bound CDN URLs may need one more fresh plan if the first lands on the same bound vendor. */
    fun allowExtraAttempt() {
        if (limit < 2) limit = 2
    }

    fun remaining(): Int = (limit - attempts).coerceAtLeast(0)

    fun tryAcquire(): Boolean {
        if (attempts >= limit) return false
        attempts++
        return true
    }

    /**
     * A watchdog passes no error; signed media URLs may refresh once after
     * expiry or after the default network changed (IP-bound URLs).
     */
    fun tryAcquireForMedia(stream: Stream?, error: PlaybackException? = null, force: Boolean = false): Boolean {
        if (stream == null && !force) return false
        if (!force && error != null && !error.isRetryablePlaybackFailure() &&
            !error.hasExpiredMediaSignature() && !error.isIpBoundForbidden()) return false
        return tryAcquire()
    }
}

private fun Throwable.causes() = generateSequence(this) { it.cause }.take(16)

private fun Throwable.httpResponse(): HttpDataSource.InvalidResponseCodeException? =
    causes().filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()

private fun Throwable.httpStatus(): Int? = httpResponse()?.responseCode

// An HTTP 403 alone never proves expiry. Only recognize a specific provider error code,
// not URL query parameters, a generic AccessDenied body, or a free-form message.
private val xmlMediaErrorCode = Regex("""<Code>\s*([A-Za-z]+)\s*</Code>""")
private val expiredMediaCodes = setOf("ExpiredToken", "RequestExpired", "SignatureExpired")

private fun PlaybackException.hasExpiredMediaSignature(): Boolean {
    if (errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
        causes().any { it is CancellationException || it is SecurityException || it is SourceException }) return false
    val response = httpResponse() ?: return false
    if (response.responseCode != 400 && response.responseCode != 403) return false
    val body = response.responseBody
    if (body.size !in 1..8192) return false
    val text = body.decodeToString().trimStart()
    val code = if (text.startsWith("{")) {
        val json = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return false
        listOf("code", "Code").mapNotNull { json.opt(it) as? String }.distinct().singleOrNull()
    } else if (text.startsWith("<Error>") || text.startsWith("<?xml")) {
        xmlMediaErrorCode.findAll(text).singleOrNull()?.groupValues?.get(1)
    } else null
    return code?.let { it in expiredMediaCodes } == true
}

/** The CDN rejected a `whip=`-bound URL because its egress IP differs from the play API's. */
internal fun PlaybackException.isIpBoundForbidden(): Boolean {
    if (errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return false
    val response = httpResponse() ?: return false
    if (response.responseCode != 403) return false
    val body = response.responseBody
    if (body.isEmpty() || body.size > 8192) return false
    val text = body.decodeToString().lowercase()
    return text.contains("source ip is forbidden") || text.contains("ip is forbidden")
}

internal fun Stream.isHlsContainer(): Boolean =
    container.equals("hls", true) ||
        mimeType.equals("application/vnd.apple.mpegurl", true) ||
        url.substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true)

internal fun isIpBoundMediaUrl(url: String): Boolean =
    runCatching { url.toHttpUrlOrNull()?.queryParameter("whip")?.isNotEmpty() == true }.getOrDefault(false)

internal fun PlaybackException.isContainerParseError(): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    -> true
    else -> false
}

/** Source-level auth outcomes, distinct from a CDN URL failure. */
internal fun SourceException.playAccessStatus(): Int? = when (kind) {
    SourceException.Kind.HTTP -> code.takeIf { it == 401 || it == 403 }
    SourceException.Kind.BUSINESS -> when (code) {
        401, 40100 -> 401
        403, 40300 -> 403
        else -> null
    }
    else -> null
}

private fun Int.isTemporaryHttpStatus() = this == 408 || this == 429 || this in 500..599

/** A missing CDN object can be replaced with a fresh URL; a missing /play endpoint cannot. */
internal fun Throwable.isRetryablePlaybackFailure(): Boolean {
    if (causes().any { it is CancellationException || it is SecurityException }) return false
    val source = causes().filterIsInstance<SourceException>().firstOrNull()
    if (source != null) return when (source.kind) {
        SourceException.Kind.NETWORK, SourceException.Kind.TIMEOUT -> true
        SourceException.Kind.HTTP -> source.code.isTemporaryHttpStatus()
        else -> false // In particular, a business code is NOT an HTTP status.
    }
    if (this !is PlaybackException) return false
    if (causes().any { it is DirectMediaExpired }) return true
    if (causes().any { it is DirectMediaRejected || it is javax.net.ssl.SSLException }) return false
    val status = httpStatus()
    return when (errorCode) {
        // A custom DataSource can surface a socket failure as generic I/O. Use the
        // existing single refresh budget, never retry an arbitrary media read error.
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> status == null && causes().any {
            it is java.net.SocketTimeoutException || it is java.net.SocketException ||
                it is java.net.UnknownHostException
        }
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> status != null &&
            (status.isTemporaryHttpStatus() || status == 404 || status == 410 || status == 416)
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> status == null || status.isTemporaryHttpStatus()
        else -> false
    }
}

/** Map Media3 playback errors to a concise, user-facing message. */
fun PlaybackException.friendlyMessage(): String = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    -> when {
        causes().any { it is DirectMediaExpired } -> "播放地址已过期，请重试"
        causes().any { it is DirectMediaRejected } -> "视频地址或响应不符合播放要求"
        causes().any { it is javax.net.ssl.SSLException } -> "视频服务器安全连接失败"
        causes().any { it is java.net.UnknownHostException } -> "无法解析视频服务器域名"
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            causes().any { it is java.net.SocketTimeoutException } -> "视频加载超时，请重试"
        causes().any { it is java.net.SocketException } -> "视频服务器连接中断，请重试"
        errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> "视频数据读取失败，请重试"
        else -> "无法连接视频服务器，请重试"
    }
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
        val status = httpStatus()
        when {
            hasExpiredMediaSignature() -> "视频地址签名已过期（HTTP $status）"
            isIpBoundForbidden() -> "当前网络与视频地址不匹配，已重新获取"
            status == 401 || status == 403 -> "视频访问受限（HTTP $status）"
            status == 404 || status == 410 -> "视频地址已失效（HTTP $status）"
            status == null -> "视频地址返回异常"
            else -> "视频地址返回异常（HTTP $status）"
        }
    }
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> "视频地址未返回媒体内容"
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    -> "当前设备无法解码此视频"
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "没有读取权限"
    else -> errorCodeName.ifEmpty { "播放失败" }
}