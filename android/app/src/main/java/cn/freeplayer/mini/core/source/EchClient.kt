package cn.freeplayer.mini.core.source

import do_.linux.lindo.ech.NativeEchBridge
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * ECH transport for V2 sources that opt in via `manifest.ech`.
 * HTTPS, DoH, TLS-ECH, the sticky edge and the HTTP/2 connection pool are all
 * handled by LinDo's native-ech gateway (liblindo_ech.so); this class starts
 * the local gateway, trusts the generated CA, and keeps the per-host cookie
 * jar shared with the manual verification WebView.
 */
internal class EchClient(cookieFile: File? = null) {
    internal class ProxyResponse(
        val status: Int,
        val headers: List<Pair<String, String>>,
        val body: ByteArray,
    )

    private val cookieLock = Any()
    private val cookieFile: File? = cookieFile
    private val cookies = HashMap<String, LinkedHashMap<String, String>>()

    init {
        loadCookies()
    }

    private val echHttpClient: OkHttpClient by lazy { buildGatewayClient() }

    fun httpClient(): OkHttpClient = echHttpClient

    suspend fun ensure(host: String) {
        ensureHost(host)
    }

    /** The native gateway refreshes/rotates its ECH config and edge by itself. */
    suspend fun handleFailure(host: String, error: Throwable): Boolean = false

    private fun ensureHost(host: String) {
        startGateway()
        NativeEchBridge.nativeAddMitmHost(host.trim().trimEnd('.').lowercase())
    }

    private fun startGateway() {
        if (gatewayPort > 0) return
        synchronized(gatewayLock) {
            if (gatewayPort > 0) return
            check(NativeEchBridge.loaded) { "native ECH unavailable: ${NativeEchBridge.loadError}" }
            val payload = JSONObject(NativeEchBridge.nativeGenerateCaJson())
            val cert = payload.optString("certPem")
            val key = payload.optString("keyPem")
            check(cert.isNotEmpty() && key.isNotEmpty()) { "native ECH CA generation failed" }
            val port = NativeEchBridge.nativeStartGatewayWithMode(
                cert, key, 0L, false, NativeEchBridge.ROUTE_MODE_ECH_DIRECT, "", 0,
            )
            check(port > 0) { "native ECH gateway failed to start" }
            caPem = cert
            gatewayPort = port
        }
    }

    private fun buildGatewayClient(): OkHttpClient {
        startGateway()
        val trust = gatewayTrustManager()
        val context = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trust), SecureRandom())
        }
        return OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", gatewayPort)))
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .sslSocketFactory(context.socketFactory, trust)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun gatewayTrustManager(): X509TrustManager {
        val pem = caPem ?: error("native ECH CA unavailable")
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII)))
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("lindo-ech-ca", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(store)
        }
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun loadCookies() {
        val file = cookieFile ?: return
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        runCatching {
            val root = JSONObject(text)
            synchronized(cookieLock) {
                cookies.clear()
                val hosts = root.keys()
                while (hosts.hasNext()) {
                    val host = hosts.next()
                    val obj = root.optJSONObject(host) ?: continue
                    val entry = LinkedHashMap<String, String>()
                    val names = obj.keys()
                    while (names.hasNext()) {
                        val name = names.next()
                        entry[name] = obj.optString(name)
                    }
                    if (entry.isNotEmpty()) cookies[host] = entry
                }
            }
        }
    }

    private fun saveCookies() {
        val file = cookieFile ?: return
        val root = JSONObject()
        synchronized(cookieLock) {
            for ((host, entry) in cookies) {
                val obj = JSONObject()
                for ((name, value) in entry) obj.put(name, value)
                root.put(host, obj)
            }
        }
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(root.toString(), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    fun cookieHeaderFor(host: String): String? {
        val key = host.lowercase().trimEnd('.')
        synchronized(cookieLock) {
            val entry = cookies[key] ?: return null
            if (entry.isEmpty()) return null
            return entry.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
    }

    fun captureResponseCookies(host: String, headers: okhttp3.Headers) {
        val key = host.lowercase().trimEnd('.')
        var changed = false
        synchronized(cookieLock) {
            val entry = cookies.getOrPut(key) { LinkedHashMap() }
            for (index in 0 until headers.size) {
                if (!headers.name(index).equals("Set-Cookie", ignoreCase = true)) continue
                val first = headers.value(index).substringBefore(';').trim()
                val split = first.indexOf('=')
                if (split <= 0) continue
                val name = first.substring(0, split).trim()
                val value = first.substring(split + 1).trim()
                if (name.isEmpty() || name.contains(' ')) continue
                if (value.isEmpty()) entry.remove(name) else entry[name] = value
                changed = true
            }
            if (entry.isEmpty()) cookies.remove(key)
        }
        if (changed) saveCookies()
    }

    fun clearCloudflareCookies(host: String) {
        val key = host.lowercase().trimEnd('.')
        synchronized(cookieLock) {
            cookies[key]?.entries?.removeIf {
                it.key.equals("cf_clearance", true) || it.key.equals("__cf_bm", true) ||
                    it.key.equals("_cfuvid", true) || it.key.startsWith("cf_chl_", true)
            }
            if (cookies[key]?.isEmpty() == true) cookies.remove(key)
        }
        saveCookies()
    }

    fun hasClearance(host: String): Boolean {
        val key = host.lowercase().trimEnd('.')
        synchronized(cookieLock) {
            return cookies[key]?.keys?.any { it.equals("cf_clearance", true) } == true
        }
    }

    /** Absorbs cookies minted inside the verification WebView (JS document.cookie included). */
    fun importCookieHeader(host: String, header: String?) {
        if (header.isNullOrBlank()) return
        val key = host.lowercase().trimEnd('.')
        var changed = false
        synchronized(cookieLock) {
            val entry = cookies.getOrPut(key) { LinkedHashMap() }
            for (part in header.split(';')) {
                val first = part.trim()
                val split = first.indexOf('=')
                if (split <= 0) continue
                val name = first.substring(0, split).trim()
                val value = first.substring(split + 1).trim()
                if (name.isEmpty() || name.contains(' ') || value.isEmpty()) continue
                entry[name] = value
                changed = true
            }
            if (entry.isEmpty()) cookies.remove(key)
        }
        if (changed) saveCookies()
    }

    /** Synchronous proxy request used by the local verification WebView proxy. */
    fun proxyFetch(
        method: String,
        url: String,
        headers: List<Pair<String, String>>,
        body: ByteArray?,
    ): ProxyResponse? {
        return runCatching {
            val parsed = url.toHttpUrlOrNull() ?: return null
            val host = parsed.host
            ensureHost(host)
            val builder = Request.Builder().url(url)
            val mergedCookies = LinkedHashMap<String, String>()
            cookieHeaderFor(host)?.split(';')?.forEach { pair ->
                val split = pair.indexOf('=')
                if (split > 0) mergedCookies[pair.substring(0, split).trim()] = pair.substring(split + 1).trim()
            }
            for ((name, value) in headers) {
                val lower = name.lowercase()
                if (lower == "host" || lower == "connection" || lower == "content-length" ||
                    lower == "accept-encoding") continue
                if (lower == "cookie") {
                    // The WebView sees cookies written by page JS that never arrived
                    // through Set-Cookie; let those override the jar's copy.
                    for (part in value.split(';')) {
                        val first = part.trim()
                        val split = first.indexOf('=')
                        if (split > 0) {
                            mergedCookies[first.substring(0, split).trim()] = first.substring(split + 1).trim()
                        }
                    }
                    continue
                }
                builder.header(name, value)
            }
            if (mergedCookies.isNotEmpty()) {
                builder.header("Cookie", mergedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            if (method.equals("POST", true)) {
                builder.post((body ?: ByteArray(0)).toRequestBody("application/octet-stream".toMediaTypeOrNull()))
            } else {
                builder.get()
            }
            echHttpClient.newCall(builder.build()).execute().use { res ->
                val pairs = ArrayList<Pair<String, String>>()
                val h = res.headers
                for (i in 0 until h.size) pairs.add(h.name(i) to h.value(i))
                captureResponseCookies(host, h)
                val bytes = res.body?.bytes() ?: ByteArray(0)
                ProxyResponse(res.code, pairs, bytes)
            }
        }.getOrNull()
    }

    companion object {
        @Volatile private var gatewayPort = 0
        @Volatile private var caPem: String? = null
        private val gatewayLock = Any()

        // A host whose ECH path failed but whose direct HTTPS path works is
        // remembered briefly so every page step does not pay the same ECH
        // timeout again. The ECH path is retried after the TTL.
        private const val DIRECT_ROUTE_TTL_MS = 10 * 60_000L
        private val directRoutes = java.util.concurrent.ConcurrentHashMap<String, Long>()

        private fun routeKey(host: String): String = host.trim().trimEnd('.').lowercase()

        fun preferDirect(host: String, now: Long = System.currentTimeMillis()) {
            directRoutes[routeKey(host)] = now + DIRECT_ROUTE_TTL_MS
            if (directRoutes.size > 64) {
                directRoutes.entries.removeIf { it.value <= now }
            }
        }

        fun preferEch(host: String) {
            val key = routeKey(host)
            if (key.isEmpty()) return
            directRoutes.keys.removeIf { it == key || it.endsWith(".$key") }
        }

        fun shouldPreferDirect(host: String, now: Long = System.currentTimeMillis()): Boolean {
            val key = routeKey(host)
            if (key.isEmpty()) return false
            var matched = false
            val expired = ArrayList<String>()
            for ((route, until) in directRoutes) {
                if (key != route && !key.endsWith(".$route")) continue
                if (until > now) {
                    matched = true
                } else {
                    expired.add(route)
                }
            }
            for (route in expired) directRoutes.remove(route)
            return matched
        }

        fun clearRouteCache() {
            directRoutes.clear()
        }

        /**
         * native-ech answers a failed local MITM fetch with a plain-text 502
         * ("doh ...", "tcp connect: ...", "tls ...", ...), unlike an origin
         * 502. Matching the gateway's own error shape lets the host fall back
         * to direct HTTPS instead of handing "502 <debug text>" to the script.
         */
        internal fun isGatewayFailure(status: Int, body: ByteArray): Boolean {
            if (status != 502 || body.isEmpty() || body.size > 4096) return false
            val text = String(body, Charsets.UTF_8).trim().lowercase()
            if (text.isEmpty()) return false
            return GATEWAY_FAILURE_PREFIXES.any { text.startsWith(it) } ||
                text.contains("dns_nxdomain") || text.contains("ech_rejected") ||
                text.contains("retry_configs")
        }

        private val GATEWAY_FAILURE_PREFIXES = listOf(
            "doh ", "doh_", "dns ", "tcp ", "ssl ", "tls ", "local tls", "upstream",
            "connect ", "dial ", "handshake", "ech ", "http/2", "non-200 doh",
            "no usable", "rcode",
        )

        fun isChallengeStatus(status: Int, headers: List<Pair<String, String>>, body: ByteArray): Boolean {
            if (headers.any { (name, value) ->
                    name.equals("cf-mitigated", true) && value.equals("challenge", true)
                }) return true
            if (status !in listOf(403, 429, 503)) return false
            val text = String(body, Charsets.UTF_8).lowercase()
            return text.contains("just a moment") ||
                text.contains("attention required! | cloudflare") ||
                text.contains("challenges.cloudflare.com") ||
                text.contains("cdn-cgi/challenge-platform") ||
                text.contains("__cf_chl") ||
                text.contains("cf-challenge")
        }
    }
}
