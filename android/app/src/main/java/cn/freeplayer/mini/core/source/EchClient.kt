package cn.freeplayer.mini.core.source

import android.util.Base64
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.TlsVersion
import org.conscrypt.Conscrypt
import org.conscrypt.EchRejectedException
import org.json.JSONObject
import javax.net.ssl.SSLException
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * DoH + ECH direct HTTPS client for V2 sources that declare `manifest.ech`.
 * The client only reaches the declared hostnames: the ECH config list comes
 * from AliDNS's HTTPS record for cloudflare-ech.com, target addresses come
 * from DNSPod DoH (plus curated Cloudflare Anycast fallbacks), and Conscrypt
 * performs TLS 1.3 with a fail-closed ECH handshake (no plaintext SNI retry).
 */
internal class EchClient(cookieFile: java.io.File? = null) {
    internal class ProxyResponse(
        val status: Int,
        val headers: List<Pair<String, String>>,
        val body: ByteArray,
    )

    private val configLock = Mutex()
    private val cookieLock = Any()
    private val cookieFile: java.io.File? = cookieFile
    private val cookies = HashMap<String, LinkedHashMap<String, String>>()

    @Volatile
    private var echConfig: ByteArray? = null

    @Volatile
    private var echConfigAt = 0L

    private data class Resolved(val at: Long, val addresses: List<InetAddress>)

    private val resolutions = ConcurrentHashMap<String, Resolved>()

    init {
        loadCookies()
    }

    private val dohClient: OkHttpClient by lazy { buildDohClient() }
    private val echHttpClient: OkHttpClient by lazy { buildEchClient() }

    fun httpClient(): OkHttpClient = echHttpClient

    /** Fetch the ECH config if needed and resolve [host] through DoH before OkHttp connects. */
    suspend fun ensure(host: String) {
        ensureConfig(refresh = false)
        resolve(host)
    }

    /**
     * Refresh the ECH config after a handshake rejection. Android's Conscrypt
     * build exposes only EchRejectedException (no retry-config accessor), so
     * the host re-fetches the config list from DoH and retries once.
     */
    suspend fun handleFailure(error: Throwable): Boolean {
        var rejected = false
        var current: Throwable? = error
        while (current != null) {
            if (current is EchRejectedException || current is SSLException) {
                rejected = true
                break
            }
            current = current.cause
        }
        if (!rejected) return false
        return runCatching {
            ensureConfig(refresh = true)
            true
        }.getOrDefault(false)
    }

    private fun setConfig(bytes: ByteArray) {
        echConfig = bytes
        echConfigAt = System.currentTimeMillis()
    }

    private suspend fun ensureConfig(refresh: Boolean): ByteArray = configLock.withLock {
        val now = System.currentTimeMillis()
        val cached = echConfig
        if (!refresh && cached != null && now - echConfigAt in 0..CONFIG_TTL_MS) {
            return@withLock cached
        }
        val fetched = withContext(Dispatchers.IO) {
            runCatching { fetchConfigBlocking() }.getOrNull()
        }
        if (fetched != null) {
            setConfig(fetched)
            return@withLock fetched
        }
        if (cached != null && now - echConfigAt in 0..STALE_LIMIT_MS) {
            return@withLock cached
        }
        throw SourceException("ECH 配置获取失败", kind = SourceException.Kind.NETWORK)
    }

    private fun fetchConfigBlocking(): ByteArray {
        val request = Request.Builder()
            .url("https://dns.alidns.com/resolve?name=cloudflare-ech.com&type=HTTPS")
            .header("Accept", "application/dns-json")
            .build()
        dohClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("DoH HTTP ${response.code}")
            val body = response.body?.string() ?: throw IOException("empty DoH body")
            val answer = JSONObject(body).optJSONArray("Answer") ?: throw IOException("no DoH answer")
            for (index in 0 until answer.length()) {
                val item = answer.optJSONObject(index) ?: continue
                if (item.optInt("type") != 65) continue
                val data = item.optString("data")
                val marker = data.indexOf("ech=\"")
                if (marker < 0) continue
                val rest = data.substring(marker + 5)
                val quote = rest.indexOf('"')
                if (quote <= 0) continue
                val raw = Base64.decode(rest.substring(0, quote), Base64.DEFAULT)
                if (raw.size >= 4) {
                    val a = raw[0].toInt() and 0xff
                    val b = raw[1].toInt() and 0xff
                    val c = raw[2].toInt() and 0xff
                    val d = raw[3].toInt() and 0xff
                    if ((a == 0xfe && b == 0x0d) || (c == 0xfe && d == 0x0d)) return raw
                }
            }
        }
        throw IOException("ECH parameter missing from DoH answer")
    }

    private suspend fun resolve(host: String): List<InetAddress> {
        val key = host.lowercase().trimEnd('.')
        val now = System.currentTimeMillis()
        val cached = resolutions[key]
        if (cached != null && now - cached.at in 0..CONFIG_TTL_MS) return cached.addresses
        val found = withContext(Dispatchers.IO) {
            runCatching { fetchAddressesBlocking(key) }.getOrNull().orEmpty()
        }
        val out = LinkedHashSet<InetAddress>()
        out.addAll(found)
        out.addAll(FALLBACK_ECH_IPS)
        val list = out.toList()
        resolutions[key] = Resolved(System.currentTimeMillis(), list)
        return list
    }

    private fun fetchAddressesBlocking(host: String): List<InetAddress> {
        val request = Request.Builder()
            .url("https://doh.pub/dns-query?name=$host&type=A")
            .header("Accept", "application/dns-json")
            .build()
        dohClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("DoH HTTP ${response.code}")
            val body = response.body?.string() ?: throw IOException("empty DoH body")
            val answer = JSONObject(body).optJSONArray("Answer") ?: return emptyList()
            val out = ArrayList<InetAddress>()
            for (index in 0 until answer.length()) {
                val item = answer.optJSONObject(index) ?: continue
                if (item.optInt("type") != 1) continue
                val octets = parseIpv4(item.optString("data")) ?: continue
                if (!isPublicIpv4(octets)) continue
                out.add(InetAddress.getByAddress(octets))
            }
            return out
        }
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
            val temp = java.io.File(file.parentFile, file.name + ".tmp")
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
            val builder = Request.Builder().url(url)
            for ((name, value) in headers) {
                val lower = name.lowercase()
                if (lower == "host" || lower == "connection" || lower == "content-length" ||
                    lower == "accept-encoding" || lower == "cookie") continue
                builder.header(name, value)
            }
            cookieHeaderFor(host)?.let { builder.header("Cookie", it) }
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

    private fun buildDohClient(): OkHttpClient {
        val fixed = mapOf(
            "dns.alidns.com" to listOf(ipv4(223, 5, 5, 5), ipv4(223, 6, 6, 6)),
            "doh.pub" to listOf(ipv4(1, 12, 12, 12), ipv4(120, 53, 53, 53)),
        )
        return OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .dns(FixedDns(fixed))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private fun buildEchClient(): OkHttpClient {
        val provider = Conscrypt.newProvider()
        val trustFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustFactory.init(null as KeyStore?)
        val base = trustFactory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: Conscrypt.getDefaultX509TrustManager()
        val trust = EchTrustManager(base)
        val context = SSLContext.getInstance("TLS", provider)
        context.init(null, arrayOf(trust), SecureRandom())
        val factory = EchSslSocketFactory(context.socketFactory) { echConfig }
        val tls13 = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3)
            .build()
        return OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .dns(EchDohDns())
            .sslSocketFactory(factory, trust)
            .connectionSpecs(listOf(tls13))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private inner class EchDohDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val key = hostname.lowercase().trimEnd('.')
            resolutions[key]?.let { return it.addresses }
            val found = runCatching { fetchAddressesBlocking(key) }.getOrNull().orEmpty()
            val out = LinkedHashSet<InetAddress>()
            out.addAll(found)
            out.addAll(FALLBACK_ECH_IPS)
            val list = out.toList()
            if (list.isEmpty()) throw java.net.UnknownHostException(hostname)
            resolutions[key] = Resolved(System.currentTimeMillis(), list)
            return list
        }
    }

    private class FixedDns(private val map: Map<String, List<InetAddress>>) : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            map[hostname.lowercase().trimEnd('.')] ?: Dns.SYSTEM.lookup(hostname)
    }

    private class EchSslSocketFactory(
        private val inner: SSLSocketFactory,
        private val config: () -> ByteArray?,
    ) : SSLSocketFactory() {
        private fun prepare(socket: Socket, host: String?): Socket {
            val ssl = socket as? SSLSocket ?: throw IOException("ECH requires an SSL socket")
            val list = config() ?: throw IOException("ECH config unavailable")
            Conscrypt.setEchConfigList(ssl, list)
            if (!host.isNullOrEmpty() && Conscrypt.isConscrypt(ssl)) {
                Conscrypt.setHostname(ssl, host)
            }
            return ssl
        }

        override fun getDefaultCipherSuites(): Array<String> = inner.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = inner.supportedCipherSuites
        override fun createSocket(): Socket = prepare(inner.createSocket(), null)
        override fun createSocket(host: String, port: Int): Socket =
            prepare(inner.createSocket(host, port), host)
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            prepare(inner.createSocket(host, port, localHost, localPort), host)
        override fun createSocket(host: InetAddress, port: Int): Socket =
            prepare(inner.createSocket(host, port), null)
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            prepare(inner.createSocket(address, port, localAddress, localPort), null)
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            prepare(inner.createSocket(s, host, port, autoClose), host)
    }

    companion object {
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

        private const val CONFIG_TTL_MS = 300_000L
        const val STALE_LIMIT_MS = 24 * 3600_000L

        val FALLBACK_ECH_IPS: List<InetAddress> = listOf(
            ipv4(172, 66, 166, 61),
            ipv4(104, 20, 16, 234),
            ipv4(104, 18, 10, 118),
            ipv4(172, 67, 150, 25),
            ipv4(104, 18, 32, 47),
            ipv4(104, 18, 11, 118),
        )

        fun ipv4(a: Int, b: Int, c: Int, d: Int): InetAddress =
            InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

        fun parseIpv4(raw: String): ByteArray? {
            val parts = raw.trim().split('.')
            if (parts.size != 4) return null
            val out = ByteArray(4)
            for (i in 0 until 4) {
                val value = parts[i].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
                out[i] = value.toByte()
            }
            return out
        }

        fun isPublicIpv4(octets: ByteArray): Boolean {
            val a = octets[0].toInt() and 0xff
            val b = octets[1].toInt() and 0xff
            if (a == 0 || a == 10 || a == 127 || a >= 224) return false
            if (a == 100 && b in 64..127) return false
            if (a == 169 && b == 254) return false
            if (a == 172 && b in 16..31) return false
            if (a == 192 && (b == 0 || b == 2 || b == 88 || b == 168)) return false
            if (a == 198 && (b == 18 || b == 19 || b == 51)) return false
            if (a == 203 && b == 0) return false
            return true
        }
    }
}
