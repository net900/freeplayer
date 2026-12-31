@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.Stream
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The CDN expects the Hongguo client shape, not the app's own User-Agent. */
internal const val MEDIA_USER_AGENT = "com.phoenix.read/74532 (Linux; U; Android 10; zh_CN; MI 8 SE; Build/QKQ1.190828.002;tt-ok/3.12.13.20)"

/** Host-owned framing headers; a manifest's media_headers cannot override them. */
private val FIXED_MEDIA_HEADERS = setOf(
    "host", "connection", "content-length", "accept-encoding", "range",
    "transfer-encoding", "expect",
)

/** Applies manifest-declared media headers, then keeps Range/encoding under host control. */
internal fun Request.Builder.applyMediaHeaders(mediaHeaders: Map<String, String>): Request.Builder = apply {
    header("User-Agent", MEDIA_USER_AGENT)
    header("Accept-Encoding", "identity")
    for ((name, value) in mediaHeaders) {
        if (name.lowercase(Locale.ROOT) in FIXED_MEDIA_HEADERS) continue
        if (value.length > 2048 || value.any { it < ' ' || it == '\u007f' }) continue
        header(name, value)
    }
}

/** A progressive source bound to one validated plan/stream. No generic URI or header input. */
internal class DirectMedia(
    private val plan: MediaPlan, private val stream: Stream, mediaId: String,
    private val calls: Call.Factory, private val now: () -> Long = System::currentTimeMillis,
) {
    private val validUntil = requireNotNull(plan.directPlayback).expiresAtMs
    init { require(plan.streams.any { it === stream }) }

    val item: MediaItem = MediaItem.Builder().setMediaId(mediaId).setUri(stream.url).setMimeType(stream.mimeType).build()

    /**
     * [containerOverride] is a one-shot retry after Media3 reported an
     * unrecognized container: "hls" forces HLS, "mp4" forces progressive MP4.
     * Without an override, a URL ending in .m3u8 is treated as HLS even if a
     * source manifest mislabeled it mp4.
     */
    fun mediaSource(containerOverride: String? = null): MediaSource {
        val declaredHls = stream.container.equals("hls", true) ||
            stream.mimeType.equals("application/vnd.apple.mpegurl", true)
        val urlLooksHls = stream.url.substringBefore('?').substringBefore('#')
            .endsWith(".m3u8", ignoreCase = true)
        val hls = when (containerOverride) {
            "hls" -> true
            "mp4" -> false
            else -> declaredHls || urlLooksHls
        }
        val item = MediaItem.Builder()
            .setMediaId(item.mediaId)
            .setUri(stream.url)
            .setMimeType(if (hls) "application/vnd.apple.mpegurl" else "video/mp4")
            .build()
        if (hls && (stream.decryption?.required != true && !plan.decryption.required)) {
            val headers = HashMap<String, String>()
            headers["Accept-Encoding"] = "identity"
            for ((name, value) in plan.mediaHeaders) {
                if (name.lowercase(Locale.ROOT) in FIXED_MEDIA_HEADERS) continue
                if (value.length > 2048 || value.any { it < ' ' || it == '' }) continue
                headers[name] = value
            }
            val manifestUserAgent = plan.mediaHeaders.entries
                .firstOrNull { it.key.equals("User-Agent", true) }?.value
            val factory = DefaultHttpDataSource.Factory()
                .setUserAgent(manifestUserAgent ?: MEDIA_USER_AGENT)
                .setDefaultRequestProperties(headers)
                .setConnectTimeoutMs(12_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(false)
            return HlsMediaSource.Factory(factory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(item)
        }
        return ProgressiveMediaSource.Factory(
            ::dataSource, ExtractorsFactory { arrayOf(Mp4Extractor(), FragmentedMp4Extractor()) },
        ).setDrmSessionManagerProvider { DrmSessionManager.DRM_UNSUPPORTED }
            .setLoadErrorHandlingPolicy(DirectLoadPolicy)
            .createMediaSource(item)
    }

    fun dataSource(): androidx.media3.datasource.DataSource {
        val decryption = stream.decryption ?: plan.decryption
        if (decryption.required) {
            if (decryption.algorithm != "cenc-aes-ctr" ||
                !Regex("^[0-9a-fA-F]{32}$").matches(decryption.keyHex)) {
                throw DirectMediaRejected("V2 media CENC key is invalid")
            }
            return CencMediaDataSource(stream.url, validUntil, calls, now, decryption.keyHex, plan.mediaHeaders)
        }
        if (!decryption.algorithm.equals("none", true) || decryption.location == "client") {
            throw DirectMediaRejected("V2 media protection is unsupported")
        }
        return DirectMediaDataSource(stream.url, validUntil, calls, now, plan.mediaHeaders)
    }

    private object DirectLoadPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val e = info.exception
            if (e is DirectMediaRejected || e is DirectMediaExpired ||
                e is HttpDataSource.InvalidResponseCodeException && e.responseCode in 300..499 &&
                e.responseCode != 408 && e.responseCode != 429) return C.TIME_UNSET
            return super.getRetryDelayMsFor(info)
        }
    }
}

/** Separate from source HTTP, Media3's redirect-following legacy transport, and all cookie jars. */
internal fun directMediaHttpClient() = OkHttpClient.Builder()
    .proxy(Proxy.NO_PROXY)
    .cookieJar(CookieJar.NO_COOKIES)
    .authenticator(Authenticator.NONE)
    .proxyAuthenticator(Authenticator.NONE)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .dns(object : Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            // Reserved fixture names never reach system DNS; tests inject calls instead.
            if (hostname.trimEnd('.').endsWith(".invalid")) throw UnknownHostException("V2 fixture media is offline")
            return Dns.SYSTEM.lookup(hostname).also { addresses ->
                if (addresses.any {
                    it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress ||
                        it.isSiteLocalAddress || it.isMulticastAddress ||
                        (it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc)
                }) throw UnknownHostException("V2 media resolved to a local address")
            }
        }
    })
    // OkHttp can follow a 503 Retry-After: 0 even when connection retries are disabled.
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
    }
    .build()

internal class DirectMediaExpired : IOException("V2 media plan has expired")
internal class DirectMediaRejected(message: String) : IOException(message)

/** CDNs label MP4 bodies inconsistently (or omit the type); HTML/JSON error pages stay rejected. */
internal fun mediaContentTypeAllowed(type: String?): Boolean {
    if (type.isNullOrEmpty()) return true
    // Authorized CDN edges label MP4 bodies inconsistently. Only reject obvious
    // HTML/JSON error pages; the MP4 extractor validates the actual bytes.
    return !type.startsWith("text/") && !type.contains("json") && !type.contains("html")
}

internal fun sensitiveDataSpecHeaders(headers: Map<String, String>): Boolean =
    headers.keys.any {
        val key = it.lowercase()
        key == "cookie" || key == "authorization" || key == "proxy-authorization"
    }

/** Media3 drives range reads and seeks; only the host's fixed GET headers are ever put on the wire. */
internal class DirectMediaDataSource(
    private val url: String, private val validUntil: Long, private val calls: Call.Factory, private val now: () -> Long,
    private val mediaHeaders: Map<String, String> = emptyMap(),
) : BaseDataSource(true) {
    private var response: Response? = null
    private var input: InputStream? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var totalLength = -1L
    private var requestedEnd = -1L
    private var nextRange = -1L
    private var segmentRemaining = -1L
    private var started = false
    private var currentSpec: DataSpec? = null

    /** Full plaintext/media byte length when the origin advertised a total. */
    fun contentLength(): Long = totalLength

    override fun open(dataSpec: DataSpec): Long {
        if (now() >= validUntil) throw DirectMediaExpired()
        if (dataSpec.uri.toString() != url || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET ||
            dataSpec.httpBody != null || sensitiveDataSpecHeaders(dataSpec.httpRequestHeaders)) {
            throw DirectMediaRejected("V2 media load is outside the validated GET")
        }
        transferInitializing(dataSpec)
        currentSpec = dataSpec
        closeResponse()
        val range = HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)
        val wire = Request.Builder().url(url).get().applyMediaHeaders(mediaHeaders).apply {
            if (range != null) header("Range", range)
        }.build()
        val opened = calls.newCall(wire).execute()
        try {
            if (opened.request.url != wire.url) throw DirectMediaRejected("V2 media redirects are forbidden")
            if (opened.code != 200 && opened.code != 206) {
                throw HttpDataSource.InvalidResponseCodeException(
                    opened.code, opened.message, null, opened.headers.toMultimap(), dataSpec, ByteArray(0),
                )
            }
            val encoding = opened.header("Content-Encoding")
            if (encoding != null && !encoding.equals("identity", true)) throw DirectMediaRejected("V2 media must be uncompressed")
            val type = opened.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            if (!mediaContentTypeAllowed(type)) {
                throw DirectMediaRejected("V2 media is not an MP4 response")
            }
            val body = opened.body ?: throw DirectMediaRejected("V2 media response has no body")
            var skip = 0L
            val size: Long
            var rangeEnd = -1L
            var total = -1L
            val bounds = CONTENT_RANGE.find(opened.header("Content-Range").orEmpty().trim())
            if (bounds != null) {
                // Some proxies return 200 with a valid Content-Range for a
                // partial body, so trust the header whenever it is present.
                val start = bounds.groupValues[1].toLongOrNull()
                val end = bounds.groupValues[2].toLongOrNull()
                val totalRaw = bounds.groupValues[3].toLongOrNull()
                if (start == null || end == null || end < start || end == Long.MAX_VALUE ||
                    dataSpec.position < start || dataSpec.position > end) {
                    throw DirectMediaRejected("V2 media range does not match the request")
                }
                if (totalRaw != null && totalRaw > 0 && end >= totalRaw) {
                    throw DirectMediaRejected("V2 media range exceeds its declared size")
                }
                total = if (totalRaw != null && totalRaw > 0) totalRaw else -1L
                rangeEnd = end
                skip = dataSpec.position - start
                size = end - dataSpec.position + 1
            } else if (opened.code == 206) {
                // Missing/unparseable Content-Range: assume the origin honored
                // the requested Range start and size the body from its stream.
                val length = body.contentLength()
                if (length <= 0L) throw IOException("V2 media returned an empty range")
                size = length
                rangeEnd = dataSpec.position + size - 1
            } else {
                val length = body.contentLength()
                total = if (length >= 0) length else -1L
                if (dataSpec.position > 0L) {
                    // A 200 response is the full file; skip to the requested offset.
                    skip = dataSpec.position
                    size = if (length >= 0) (length - skip).coerceAtLeast(0) else C.LENGTH_UNSET.toLong()
                } else {
                    size = length
                }
                if (length >= 0) rangeEnd = length - 1
            }
            totalLength = total
            val logicalSize = if (bounds != null && total > 0) {
                (total - dataSpec.position).coerceAtLeast(0)
            } else {
                size
            }
            val limited = body.contentLength()
            remaining = when {
                dataSpec.length != C.LENGTH_UNSET.toLong() ->
                    if (logicalSize >= 0L) minOf(dataSpec.length, logicalSize) else dataSpec.length
                logicalSize >= 0L -> logicalSize
                limited >= 0L -> limited
                else -> C.LENGTH_UNSET.toLong()
            }
            requestedEnd = if (remaining >= 0L) dataSpec.position + remaining - 1 else -1L
            segmentRemaining = if (rangeEnd >= dataSpec.position) rangeEnd - dataSpec.position + 1 else -1L
            nextRange = if (rangeEnd >= dataSpec.position && requestedEnd > rangeEnd) rangeEnd + 1 else -1L
            val stream = body.byteStream()
            if (skip > 0L) skipFully(stream, skip)
            input = stream
            response = opened
            transferStarted(dataSpec)
            started = true
            return remaining
        } catch (e: Exception) {
            opened.close()
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        while (true) {
            if (segmentRemaining == 0L) {
                if (remaining > 0L && nextRange >= 0L && (requestedEnd < 0L || nextRange <= requestedEnd)) {
                    val start = nextRange
                    closeResponse()
                    input = openContinuation(start)
                    continue
                }
                if (remaining > 0L) throw EOFException("Incomplete V2 media response")
                return C.RESULT_END_OF_INPUT
            }
            val stream = input ?: throw EOFException("Incomplete V2 media response")
            val limit = if (remaining < 0L) length else minOf(length.toLong(), remaining).toInt()
            val readLimit = if (segmentRemaining > 0L) minOf(limit.toLong(), segmentRemaining).toInt() else limit
            val read = if (readLimit > 0) stream.read(buffer, offset, readLimit) else 0
            if (read >= 0) {
                if (remaining >= 0L) remaining -= read
                if (segmentRemaining > 0L) segmentRemaining -= read
                bytesTransferred(read)
                return read
            }
            if (remaining > 0L) throw EOFException("Incomplete V2 media response")
            return C.RESULT_END_OF_INPUT
        }
    }

    private fun openContinuation(start: Long): InputStream {
        if (now() >= validUntil) throw DirectMediaExpired()
        if (start <= 0L || (requestedEnd >= 0L && start > requestedEnd)) {
            throw DirectMediaRejected("V2 media range is outside the requested span")
        }
        val end = if (requestedEnd >= start) requestedEnd else -1L
        val range = if (end >= 0L) "bytes=$start-$end" else "bytes=$start-"
        val wire = Request.Builder().url(url).get().applyMediaHeaders(mediaHeaders)
            .header("Range", range).build()
        val opened = calls.newCall(wire).execute()
        try {
            if (opened.request.url != wire.url) throw DirectMediaRejected("V2 media redirects are forbidden")
            if (opened.code != 200 && opened.code != 206) {
                throw HttpDataSource.InvalidResponseCodeException(
                    opened.code, opened.message, null, opened.headers.toMultimap(),
                    currentSpec ?: DataSpec(Uri.parse(url)), ByteArray(0),
                )
            }
            val encoding = opened.header("Content-Encoding")
            if (encoding != null && !encoding.equals("identity", true)) throw DirectMediaRejected("V2 media must be uncompressed")
            val type = opened.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            if (!mediaContentTypeAllowed(type)) throw DirectMediaRejected("V2 media is not an MP4 response")
            val body = opened.body ?: throw DirectMediaRejected("V2 media response has no body")
            var skip = 0L
            var rangeEnd = -1L
            val bounds = CONTENT_RANGE.find(opened.header("Content-Range").orEmpty().trim())
            if (bounds != null) {
                val bStart = bounds.groupValues[1].toLongOrNull()
                val bEnd = bounds.groupValues[2].toLongOrNull()
                val bTotal = bounds.groupValues[3].toLongOrNull()
                if (bStart == null || bEnd == null || bEnd < bStart || bEnd == Long.MAX_VALUE ||
                    start !in bStart..bEnd) {
                    throw DirectMediaRejected("V2 media range does not match the request")
                }
                if (bTotal != null && bTotal > 0) {
                    if (bEnd >= bTotal) throw DirectMediaRejected("V2 media range exceeds its declared size")
                    if (totalLength > 0L && bTotal != totalLength) {
                        throw DirectMediaRejected("V2 media range changed total size")
                    }
                    totalLength = bTotal
                }
                rangeEnd = bEnd
                skip = start - bStart
            } else if (opened.code == 206) {
                val length = body.contentLength()
                if (length <= 0L) throw IOException("V2 media returned an empty range")
                rangeEnd = start + length - 1
                if (totalLength > 0L && rangeEnd >= totalLength) {
                    throw DirectMediaRejected("V2 media range exceeds its declared size")
                }
            } else {
                val length = body.contentLength()
                skip = start
                if (length >= 0L) {
                    if (totalLength > 0L && length != totalLength) {
                        throw DirectMediaRejected("V2 media range changed total size")
                    }
                    totalLength = length
                    rangeEnd = length - 1
                }
            }
            segmentRemaining = if (rangeEnd >= start) rangeEnd - start + 1 else -1L
            nextRange = if (rangeEnd >= start && requestedEnd > rangeEnd) rangeEnd + 1 else -1L
            val stream = body.byteStream()
            if (skip > 0L) skipFully(stream, skip)
            response = opened
            return stream
        } catch (e: Exception) {
            opened.close()
            throw e
        }
    }

    override fun getUri(): Uri? = response?.let { Uri.parse(url) }
    override fun getResponseHeaders(): Map<String, List<String>> = response?.headers?.toMultimap().orEmpty()
    override fun close() {
        closeResponse()
        if (started) {
            started = false
            transferEnded()
        }
    }

    private fun closeResponse() {
        val opened = response
        response = null
        input = null
        segmentRemaining = -1L
        if (opened != null) runCatching { opened.close() }
    }

    private fun skipFully(stream: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = stream.skip(left)
            if (skipped > 0) {
                left -= skipped
            } else if (stream.read() >= 0) {
                left--
            } else {
                throw DirectMediaRejected("V2 media origin did not honor Range")
            }
        }
    }

    private companion object {
        val CONTENT_RANGE = Regex("(?i)bytes\\s+([0-9]+)\\s*-\\s*([0-9]+)\\s*/\\s*([0-9]+|\\*)")
    }
}
