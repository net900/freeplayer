package cn.freeplayer.mini.core.source

import android.util.Base64
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.net.FilteredDns
import cn.freeplayer.mini.core.net.PrivateNetworks
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The adapter validates requests before calling this trusted, cancellation-aware host hook. */
fun interface LocalJsV2Transport {
    suspend fun execute(request: LocalJsV2Request, timeoutNanos: Long, maxResponseBytes: Int): LocalJsV2Response

    /** Whether this host transport can carry `manifest.ech` requests. */
    fun supportsEch(): Boolean = false
}

data class LocalJsV2Request internal constructor(
    val method: String,
    val url: HttpUrl,
    val headers: Map<String, String>,
    val body: ByteArray?,
    /** Set by the adapter only for hosts opted in by `manifest.ech`. */
    val ech: Boolean = false,
    /** Manifest `ech.fallback` (default true): allow direct HTTPS if ECH fails. */
    val echFallback: Boolean = true,
)

data class LocalJsV2Response(
    val status: Int,
    val body: String,
    val location: String? = null,
    /** Base64 of the raw response bytes when the payload is binary (e.g. application/octet-stream). */
    val bodyBase64: String? = null,
    /** Lower-cased response headers exposed to source scripts (cookie/PoW gates). */
    val headers: Map<String, String> = emptyMap(),
)

/** Mirrors the iOS host: lower-case names, combine repeats (newline for Set-Cookie), cap size. */
private fun responseHeaders(response: Response): Map<String, String> {
    val out = linkedMapOf<String, String>()
    for (name in response.headers.names()) {
        val key = name.lowercase(Locale.ROOT)
        if (key.isEmpty()) continue
        for (value in response.headers.values(name)) {
            if (value.isEmpty() || value.length > 32_768) continue
            val existing = out[key]
            if (existing != null) {
                val sep = if (key == "set-cookie") "\n" else ", "
                if (existing.length + sep.length + value.length <= 32_768) {
                    out[key] = existing + sep + value
                }
            } else {
                out[key] = value
            }
        }
    }
    return out
}

internal fun LocalJsV2Response.responseBytes(): Int {
    val encoded = bodyBase64
    if (encoded != null) return (encoded.length * 3) / 4
    var bytes = 0
    var i = 0
    val text = body
    while (i < text.length) {
        val c = text[i]
        when {
            c.code < 0x80 -> bytes += 1
            c.code < 0x800 -> bytes += 2
            c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> { bytes += 4; i++ }
            else -> bytes += 3
        }
        i++
    }
    return bytes
}

internal fun interface EchChallengeVerifier {
    suspend fun verify(client: EchClient, host: String, path: String): Boolean
}

internal class LocalJsV2HttpPolicy(
    allowedOrigins: Set<String>,
    allowedHeaders: Set<String> = DEFAULT_HEADERS,
    mediaDomains: Set<String> = emptySet(),
    requestDomains: Set<String> = emptySet(),
    private val allowAll: Boolean = false,
) {
    private val originUrls = allowedOrigins
    private val origins = allowedOrigins.mapTo(hashSetOf()) { origin ->
        val url = parseHttps(origin) ?: throw IllegalArgumentException("Invalid V2 HTTPS origin")
        require(url.encodedPath == "/" && url.encodedQuery == null) { "Expected a V2 HTTPS origin without a path or query" }
        url.origin()
    }
    private val headers = allowedHeaders.mapTo(hashSetOf()) { it.lowercase(Locale.ROOT) }
    private val mediaDomainNames = mediaDomains
    private val requestDomainNames = requestDomains
    private val mediaSuffixes = mediaDomains.mapNotNull {
        it.trim().lowercase(Locale.ROOT).trimStart('.').takeIf { value -> value.isNotEmpty() }
    }
    private val requestSuffixes = requestDomains.mapNotNull {
        it.trim().lowercase(Locale.ROOT).trimStart('.').takeIf { value -> value.isNotEmpty() }
    }

    private val unrestrictedHost: Boolean
        get() = !allowAll && origins.isEmpty() && requestSuffixes.isEmpty() && mediaSuffixes.isEmpty()

    /** Keep only the script grants that the host policy already allows. Never keep allowAll. */
    fun intersect(script: LocalJsV2HttpPolicy): LocalJsV2HttpPolicy {
        if (allowAll || unrestrictedHost) return script.withoutAllowAll()
        val nextOrigins = script.originUrls.filter { origin ->
            val url = parseHttps(origin) ?: return@filter false
            url.origin() in origins || hostIn(url, requestSuffixes)
        }.toSet()
        val nextHeaders = script.headers.filter { it in headers || it in DEFAULT_HEADERS }.toSet()
        val nextMedia = script.mediaSuffixes.filter { suffix ->
            mediaSuffixes.any { suffix == it || suffix.endsWith(".$it") } ||
                origins.any { it.first == suffix || it.first.endsWith(".$suffix") }
        }.toSet()
        val nextRequest = script.requestSuffixes.filter { suffix ->
            requestSuffixes.any { suffix == it || suffix.endsWith(".$it") } ||
                origins.any { it.first == suffix || it.first.endsWith(".$suffix") }
        }.toSet()
        return LocalJsV2HttpPolicy(nextOrigins, nextHeaders, nextMedia, nextRequest, allowAll = false)
    }

    fun withoutAllowAll(): LocalJsV2HttpPolicy =
        if (!allowAll) this else LocalJsV2HttpPolicy(originUrls, headers, mediaDomainNames, requestDomainNames, allowAll = false)

    fun validate(json: JSONObject, remainingBytes: Int): Pair<LocalJsV2Request, Int> {
        val method = json.opt("method") as? String ?: invalidV2("Missing V2 HTTP method")
        if (method != "GET" && method != "POST") denied("Only GET and POST are allowed for V2")
        val rawUrl = json.opt("url") as? String ?: invalidV2("Missing V2 HTTP URL")
        if (rawUrl.length > remainingBytes) requestTooLarge()
        val url = parseHttps(rawUrl) ?: denied("V2 requires an HTTPS URL without credentials or fragments")
        if (!allowAll && url.origin() !in origins && !hostIn(url, requestSuffixes)) {
            denied("V2 URL origin is not allowed for this plugin")
        }
        var bytes = method.length + url.toString().length
        val headers = linkedMapOf<String, String>()
        if (json.has("headers")) {
            val requested = json.optJSONObject("headers") ?: invalidV2("Invalid V2 HTTP headers")
            val keys = requested.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val key = name.lowercase(Locale.ROOT)
                if ((!allowAll && key !in this.headers) || key in headers) denied("Disallowed or duplicate V2 HTTP header")
                val value = requested.opt(name) as? String ?: invalidV2("V2 HTTP header must be text")
                if (value.any { it !in ' '..'~' }) denied("Invalid V2 HTTP header value")
                bytes += key.length + value.length
                headers[key] = value
            }
        }
        val textBody = if (json.has("body")) {
            json.opt("body") as? String ?: invalidV2("V2 HTTP body must be text")
        } else null
        val encodedBody = if (json.has("body_base64")) {
            json.opt("body_base64") as? String ?: invalidV2("V2 HTTP base64 body must be text")
        } else null
        if (textBody != null && encodedBody != null) invalidV2("V2 HTTP body must use one encoding")
        if (method == "GET" && (textBody != null || encodedBody != null)) denied("V2 GET may not include a body")
        val body = when {
            encodedBody != null -> try {
                android.util.Base64.decode(encodedBody, android.util.Base64.DEFAULT)
            } catch (_: IllegalArgumentException) {
                invalidV2("V2 HTTP base64 body is invalid")
            }
            textBody != null -> textBody.toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (bytes > remainingBytes || (body?.size ?: 0) > remainingBytes - bytes) requestTooLarge()
        bytes += body?.size ?: 0
        if (bytes > remainingBytes) requestTooLarge()
        return LocalJsV2Request(method, url, headers.toMap(), body) to bytes
    }

    /** Manifest ECH domains must already be granted by this host policy. */
    fun hostAllowed(domain: String): Boolean {
        if (allowAll) return true
        val wanted = domain.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (wanted.isEmpty()) return false
        if (origins.any { it.first == wanted }) return true
        return (mediaSuffixes + requestSuffixes).any { wanted == it || wanted.endsWith(".$it") }
    }

    fun directMediaUrl(raw: String): HttpUrl {
        val url = parseHttps(raw)?.takeIf { candidate ->
            allowAll || candidate.origin() in origins || mediaSuffixes.any { suffix ->
                val host = candidate.host.lowercase(Locale.ROOT).trimEnd('.')
                host == suffix || host.endsWith(".$suffix")
            }
        } ?: unsupportedV2Play("V2 media requires an allowlisted HTTPS origin")
        // The first direct slice is DNS hosts only, never literal addresses or local names.
        val host = url.host.trimEnd('.')
        if ('.' !in host || ':' in host || host.all { it.isDigit() || it == '.' } ||
            host.endsWith(".localhost") || host.endsWith(".local")) {
            unsupportedV2Play("V2 media requires a non-local hostname")
        }
        return url
    }

    private fun hostIn(url: HttpUrl, suffixes: List<String>): Boolean {
        val host = url.host.lowercase(Locale.ROOT).trimEnd('.')
        return suffixes.any { host == it || host.endsWith(".$it") }
    }

    private fun parseHttps(raw: String): HttpUrl? {
        if (!raw.startsWith("https://") || raw.any { it <= ' ' || it == '\u007f' || it == '\\' || it == '#' }) return null
        val authority = raw.substringAfter("://").substringBefore('/').substringBefore('?')
        if (authority.isEmpty() || '@' in authority) return null
        return raw.toHttpUrlOrNull()?.takeIf { it.isHttps && it.fragment == null }
    }

    private fun HttpUrl.origin(): Pair<String, Int> = host to port

    private fun denied(message: String): Nothing = throw SourceException(message, kind = SourceException.Kind.HTTP)
    private fun requestTooLarge(): Nothing = invalidV2("V2 request byte budget exceeded")

    data class ParsedManifestPolicy(
        val policy: LocalJsV2HttpPolicy,
        val mediaHeaders: Map<String, String>,
    )

    companion object {
        private val DEFAULT_HEADERS = setOf("accept", "content-type")
        private val HEADER_NAME = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,128}$")

        /** Builds a scoped policy from a manifest's optional `policy` object. */
        fun fromManifest(json: JSONObject): ParsedManifestPolicy {
            fun strings(key: String, max: Int): List<String> {
                val array = json.optJSONArray(key) ?: return emptyList()
                if (array.length() > max) invalidV2("V2 manifest policy.$key has too many entries")
                val out = ArrayList<String>(array.length())
                for (index in 0 until array.length()) {
                    val text = (array.opt(index) as? String)?.trim().orEmpty()
                    if (text.isEmpty() || text.length > 512) invalidV2("V2 manifest policy.$key entry is invalid")
                    out.add(text)
                }
                return out
            }
            val origins = strings("origins", 32).toMutableSet()
            origins.addAll(strings("media_origins", 32))
            val headers = DEFAULT_HEADERS + strings("headers", 64)
            val mediaDomains = strings("media_domains", 32) + strings("request_domains", 32)
            val metadataDomains = strings("metadata_domains", 32)
            val policy = try {
                LocalJsV2HttpPolicy(
                    allowedOrigins = origins,
                    allowedHeaders = headers,
                    mediaDomains = mediaDomains.toSet(),
                    requestDomains = (strings("request_domains", 32) + metadataDomains).toSet(),
                )
            } catch (e: IllegalArgumentException) {
                invalidV2(e.message ?: "Invalid V2 manifest policy")
            }
            val mediaHeaders = LinkedHashMap<String, String>()
            json.optJSONObject("media_headers")?.let { map ->
                if (map.length() > 16) invalidV2("V2 manifest policy.media_headers has too many entries")
                val keys = map.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    if (!HEADER_NAME.matches(name)) invalidV2("V2 manifest media_headers name is invalid")
                    val value = map.opt(name) as? String ?: invalidV2("V2 manifest media_headers value must be text")
                    if (value.length > 2048 || value.any { it < ' ' || it == '\u007f' }) {
                        invalidV2("V2 manifest media_headers value is invalid")
                    }
                    mediaHeaders[name] = value
                }
            }
            return ParsedManifestPolicy(policy, mediaHeaders)
        }
    }
}

/** Optional future transport. Explicit injection only; the Hongguo pilot never uses real HTTP. */
internal class OkHttpLocalJsV2Transport(
    shared: OkHttpClient,
    cookieFile: java.io.File? = null,
    private val verifier: EchChallengeVerifier? = null,
) : LocalJsV2Transport {
    private val ech = EchClient(cookieFile)
    // Do not inherit the shared client's interceptors, TLS/auth settings, proxy, cache or CookieJar.
    private val client = OkHttpClient.Builder()
        .dispatcher(shared.dispatcher)
        .connectionPool(shared.connectionPool)
        .proxy(Proxy.NO_PROXY)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .dns(FilteredDns { false })
        .addNetworkInterceptor { chain ->
            // OkHttp has status-based follow-ups independent of connection retry settings.
            val request = chain.request()
            val attempt = checkNotNull(request.tag(WireAttempt::class.java))
            if (attempt.sent) throw IOException("V2 HTTP follow-up forbidden")
            attempt.sent = true
            val response = chain.proceed(request)
            // Preserve 503 for the script rather than honoring a Retry-After: 0 follow-up.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }
        .build()

    override fun supportsEch(): Boolean = true

    override suspend fun execute(
        request: LocalJsV2Request, timeoutNanos: Long, maxResponseBytes: Int,
    ): LocalJsV2Response {
        var current = request
        var redirects = 0
        while (true) {
            val response = executeHop(current, timeoutNanos, maxResponseBytes)
            if (response.status !in REDIRECT_CODES) return response
            if (redirects >= 5) {
                throw SourceException("V2 HTTP too many redirects", kind = SourceException.Kind.HTTP)
            }
            val location = response.location?.trim().orEmpty()
            if (location.isEmpty()) {
                throw SourceException("V2 HTTP redirect location is missing", kind = SourceException.Kind.HTTP)
            }
            val next = current.url.resolve(location)
                ?: throw SourceException("V2 HTTP redirect location is invalid", kind = SourceException.Kind.HTTP)
            if (!next.isHttps || next.host != current.url.host || next.port != current.url.port) {
                throw SourceException("V2 HTTP cross-origin redirects are forbidden", kind = SourceException.Kind.HTTP)
            }
            val switchToGet = response.status == 303 ||
                ((response.status == 301 || response.status == 302) && current.method == "POST")
            val headers = if (switchToGet) current.headers.filterKeys { it != "content-type" } else current.headers
            current = current.copy(
                method = if (switchToGet) "GET" else current.method,
                url = next,
                headers = headers,
                body = if (switchToGet) null else current.body,
            )
            redirects += 1
        }
    }

    private suspend fun executeHop(
        request: LocalJsV2Request, timeoutNanos: Long, maxResponseBytes: Int,
    ): LocalJsV2Response {
        if (!request.ech) return executeOnce(client, request, timeoutNanos, maxResponseBytes)
        val deadline = System.nanoTime() + timeoutNanos.coerceAtLeast(0L)
        if (!request.echFallback) return executeEch(request, deadline, maxResponseBytes)
        fun remaining(): Long = (deadline - System.nanoTime()).coerceAtLeast(1L)
        val host = request.url.host
        // If ECH failed on this host recently and direct HTTPS worked, use the
        // working route first; retry ECH after the short TTL.
        if (EchClient.shouldPreferDirect(host)) {
            try {
                val direct = executeOnce(client, request, remaining(), maxResponseBytes)
                if (!isBlockedEchFallback(direct.status)) return direct
                EchClient.preferEch(host)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                EchClient.preferEch(host)
            }
        }
        val echError: Throwable? = try {
            val response = executeEch(request, deadline, maxResponseBytes)
            EchClient.preferEch(host)
            return response
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }
        // A cancelled/timed-out human verification is not an ECH transport
        // failure; surface it instead of silently downgrading to direct HTTPS.
        if (echError is SourceException && echError.message?.contains("安全验证") == true) throw echError
        // Manifest ECH is a preference, not a hard requirement: a blocked ECH
        // config / gateway failure falls back to ordinary HTTPS once and
        // remembers the working route for this host.
        return try {
            val response = executeOnce(client, request, remaining(), maxResponseBytes)
            if (!isBlockedEchFallback(response.status)) {
                EchClient.preferDirect(host)
                return response
            }
            // A direct 403/429/503 is usually a Cloudflare block/challenge, not
            // a working route: never cache it as the direct route, and retry
            // ECH once before surfacing the blocked page.
            try {
                val retry = executeEch(request, deadline, maxResponseBytes)
                EchClient.preferEch(host)
                return retry
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                response
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (directError: Throwable) {
            val primary = (echError as? SourceException) ?: (directError as? SourceException)
            throw primary ?: SourceException(
                "V2 ECH 与直连均不可用", kind = SourceException.Kind.NETWORK,
                cause = directError.takeIf { it !== echError },
            )
        }
    }

    private fun isBlockedEchFallback(status: Int): Boolean =
        status == 403 || status == 429 || status == 503

    private suspend fun executeEch(
        request: LocalJsV2Request, deadline: Long, maxResponseBytes: Int,
    ): LocalJsV2Response {
        var last: SourceException? = null
        for (attempt in 0..1) {
            val remaining = (deadline - System.nanoTime()).coerceAtLeast(1L)
            ech.ensure(request.url.host)
            try {
                val response = executeOnce(ech.httpClient(), request, remaining, maxResponseBytes)
                val bodyBytes = response.body.toByteArray(Charsets.UTF_8)
                if (EchClient.isGatewayFailure(response.status, bodyBytes)) {
                    throw SourceException("V2 ECH gateway upstream failed", kind = SourceException.Kind.NETWORK)
                }
                if (response.status in REDIRECT_CODES) return response
                if (attempt == 0 && EchClient.isChallengeStatus(response.status, emptyList(), bodyBytes)) {
                    ech.clearCloudflareCookies(request.url.host)
                    val verified = verifier?.verify(ech, request.url.host, request.url.encodedPath) ?: false
                    if (verified) continue
                    throw SourceException(
                        "需要人工安全验证，请完成验证后重试",
                        kind = SourceException.Kind.NETWORK,
                    )
                }
                return response
            } catch (e: SourceException) {
                last = e
                if (attempt == 0 && ech.handleFailure(request.url.host, e)) continue
                throw e
            }
        }
        throw last ?: SourceException("V2 ECH request failed", kind = SourceException.Kind.NETWORK)
    }

    private suspend fun executeOnce(
        client: OkHttpClient,
        request: LocalJsV2Request, timeoutNanos: Long, maxResponseBytes: Int,
    ): LocalJsV2Response = suspendCancellableCoroutine { continuation ->
        if (request.url.host.trimEnd('.').endsWith(".invalid")) {
            continuation.resumeWithException(SourceException("The V2 pilot requires fixture transport", kind = SourceException.Kind.HTTP))
            return@suspendCancellableCoroutine
        }
        if (PrivateNetworks.isPrivateHost(request.url.host)) {
            continuation.resumeWithException(SourceException("V2 HTTP private hosts are forbidden", kind = SourceException.Kind.HTTP))
            return@suspendCancellableCoroutine
        }
        val wire = Request.Builder().url(request.url).tag(WireAttempt::class.java, WireAttempt()).apply {
            request.headers.forEach { (key, value) ->
                // OkHttp only adds transparent gzip (and decompresses it) when the
                // caller did not set Accept-Encoding itself.
                if (key.lowercase(Locale.ROOT) !in TRANSPORT_HEADERS) header(key, value)
            }
            if (request.ech) {
                ech.cookieHeaderFor(request.url.host)?.let { header("Cookie", it) }
            }
            if (request.method == "POST") post((request.body ?: ByteArray(0)).toRequestBody()) else get()
        }.build()
        val call = client.newCall(wire)
        call.timeout().timeout(timeoutNanos, TimeUnit.NANOSECONDS)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isActive) return
                val error = when {
                    // OkHttp's per-attempt read/connect timeout is a
                    // SocketTimeoutException (an InterruptedIOException); it
                    // must not be reported as the whole request deadline.
                    e is SocketTimeoutException ->
                        SourceException("V2 HTTP 请求超时", kind = SourceException.Kind.TIMEOUT, cause = e)
                    e is InterruptedIOException ->
                        SourceException("V2 HTTP deadline exceeded", kind = SourceException.Kind.TIMEOUT, cause = e)
                    else ->
                        SourceException("V2 network request failed", kind = SourceException.Kind.NETWORK, cause = e)
                }
                continuation.resumeWithException(error)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (request.ech) ech.captureResponseCookies(request.url.host, it.headers)
                        val responseHeaders = responseHeaders(it)
                        if (it.code in REDIRECT_CODES) {
                            continuation.resume(LocalJsV2Response(it.code, "", it.header("Location"), headers = responseHeaders))
                            return
                        }
                        requireV2ResponseStatus(it.code)
                        val body = it.body
                        if (body == null) {
                            LocalJsV2Response(it.code, "", headers = responseHeaders)
                        } else {
                            val source = body.source()
                            if (body.contentLength() > maxResponseBytes || source.request(maxResponseBytes.toLong() + 1)) {
                                invalidV2("V2 response byte budget exceeded")
                            }
                            val bytes = source.readByteArray()
                            val contentType = body.contentType()?.toString()?.lowercase(Locale.ROOT).orEmpty()
                            val binary = contentType.startsWith("application/octet-stream")
                            val text = try {
                                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                            } catch (_: CharacterCodingException) {
                                null
                            }
                            if (text == null) {
                                LocalJsV2Response(it.code, "", bodyBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP), headers = responseHeaders)
                            } else {
                                LocalJsV2Response(
                                    it.code,
                                    text,
                                    bodyBase64 = if (binary) Base64.encodeToString(bytes, Base64.NO_WRAP) else null,
                                    headers = responseHeaders,
                                )
                            }
                        }
                    }
                    continuation.resume(result)
                } catch (e: IOException) {
                    onFailure(call, e)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }

    private class WireAttempt(var sent: Boolean = false)

    private companion object {
        val TRANSPORT_HEADERS = setOf("accept-encoding", "content-length", "host", "connection")
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

internal fun requireV2ResponseStatus(status: Int) {
    if (status in 300..399) throw SourceException("V2 redirects are forbidden", kind = SourceException.Kind.HTTP)
    if (status !in 100..599) invalidV2("Invalid V2 HTTP status")
}
