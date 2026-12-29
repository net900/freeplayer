package cn.freeplayer.mini.core.source

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

internal object EchChallengeGate {
    internal class Pending(
        val host: String,
        val path: String,
        val client: EchClient,
        val result: CompletableDeferred<Boolean>,
    )

    @Volatile
    private var pending: Pending? = null

    suspend fun verify(
        context: Context,
        client: EchClient,
        host: String,
        path: String,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        synchronized(this) {
            if (pending != null) return false
            pending = Pending(host, path, client, deferred)
        }
        val intent = Intent(context, EchVerifyActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            finish(deferred, false)
            return false
        }
        val ok = withTimeoutOrNull(185_000L) { deferred.await() } ?: false
        if (pending?.result === deferred) pending = null
        return ok
    }

    internal fun current(): Pending? = pending

    internal fun finish(deferred: CompletableDeferred<Boolean>, ok: Boolean) {
        synchronized(this) {
            if (pending?.result === deferred) pending = null
        }
        if (!deferred.isCompleted) deferred.complete(ok)
    }
}

@SuppressLint("SetJavaScriptEnabled", "WebViewClientOnReceivedSslError")
class EchVerifyActivity : ComponentActivity() {
    private var webView: WebView? = null
    private var proxy: EchVerifyProxy? = null
    private var deferred: CompletableDeferred<Boolean>? = null
    private var gateHost: String? = null
    private var gateClient: EchClient? = null
    private var decided = false
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            val gate = EchChallengeGate.current() ?: run { finishWith(false); return }
            if (proxy?.verified == true || (proxy?.sawNonChallenge == true && gate.client.hasClearance(gate.host))) {
                finishWith(true)
                return
            }
            if (proxy?.stopped == true) {
                finishWith(false)
                return
            }
            handler.postDelayed(this, 350L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gate = EchChallengeGate.current()
        if (gate == null) {
            finish()
            return
        }
        deferred = gate.result
        gateHost = gate.host
        gateClient = gate.client
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finishWith(false)
            }
        })
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val web = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = ECH_BROWSER_UA
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
        }
        CookieManager.getInstance().setAcceptCookie(true)
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler, error: SslError?) {
                val cert = error?.certificate
                val bytes = cert?.let { sslCertificateBytes(it) }
                if (bytes != null && bytes.contentEquals(ECH_CERT_DER)) {
                    handler.proceed()
                } else {
                    handler.cancel()
                }
            }
        }
        root.addView(web)
        val hint = TextView(this).apply {
            text = "如出现 Cloudflare 人机验证，请在页面中手动完成"
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(0xB0000000.toInt())
            setPadding(18, 14, 18, 14)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            )
        }
        root.addView(hint)
        setContentView(root)
        webView = web
        val proxy = EchVerifyProxy(gate.client, gate.host) { handler.post { finishWith(true) } }
        this.proxy = proxy
        val port = runCatching { proxy.start() }.getOrNull()
        if (port == null) {
            finishWith(false)
            return
        }
        val applyProxy = {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().setProxyOverride(
                    ProxyConfig.Builder()
                        .addProxyRule("127.0.0.1:$port")
                        .addDirect()
                        .build(),
                    { it.run() },
                    {
                        web.post {
                            clearStaleClearance(gate.host)
                            web.loadUrl("https://${gate.host}${gate.path}")
                        }
                    },
                )
            } else {
                clearStaleClearance(gate.host)
                web.loadUrl("https://${gate.host}${gate.path}")
            }
        }
        applyProxy()
        handler.postDelayed(poll, 500L)
    }

    private fun sslCertificateBytes(cert: android.net.http.SslCertificate): ByteArray? {
        return try {
            val state = android.net.http.SslCertificate.saveState(cert)
            state.getByteArray("x509-certificate")
        } catch (_: Exception) {
            null
        }
    }

    private fun finishWith(ok: Boolean) {
        if (decided) return
        decided = true
        handler.removeCallbacks(poll)
        if (ok) {
            val host = gateHost
            val header = host?.let { CookieManager.getInstance().getCookie("https://$it/") }
            if (host != null && !header.isNullOrBlank()) gateClient?.importCookieHeader(host, header)
        }
        deferred?.let { EchChallengeGate.finish(it, ok) }
        finish()
    }

    /** The rejected ticket must not be replayed by the WebView; fresh ones stay untouched. */
    private fun clearStaleClearance(host: String) {
        val manager = CookieManager.getInstance()
        val url = "https://$host/"
        manager.setCookie(url, "cf_clearance=; Max-Age=0; Path=/; Secure")
        var domain = host
        while (domain.contains('.')) {
            manager.setCookie(url, "cf_clearance=; Max-Age=0; Path=/; Secure; Domain=$domain")
            manager.setCookie(url, "cf_clearance=; Max-Age=0; Path=/; Secure; Domain=.$domain")
            domain = domain.substringAfter('.', "")
        }
        manager.flush()
    }

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride({ it.run() }, {})
            }
        }
        webView?.let { web ->
            runCatching {
                web.stopLoading()
                web.loadUrl("about:blank")
                web.removeAllViews()
                web.destroy()
            }
        }
        proxy?.stop()
        webView = null
        proxy = null
        if (!decided) {
            deferred?.let { EchChallengeGate.finish(it, false) }
        }
        super.onDestroy()
    }
}

internal class EchVerifyProxy(
    private val client: EchClient,
    private val targetHost: String,
    private val onVerified: () -> Unit,
) {
    @Volatile var verified = false
    @Volatile var sawNonChallenge = false
    @Volatile var stopped = false
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null

    fun start(): Int {
        val socket = ServerSocket(0, 40, InetAddress.getByName("127.0.0.1"))
        server = socket
        val port = socket.localPort
        acceptThread = Thread {
            while (!stopped) {
                val stream = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                Thread { handle(stream) }.start()
            }
        }.apply { isDaemon = true; name = "ech-verify-proxy"; start() }
        return port
    }

    fun stop() {
        stopped = true
        runCatching { server?.close() }
        runCatching { acceptThread?.interrupt() }
    }

    private fun handle(stream: Socket) {
        try {
            stream.soTimeout = 20_000
            val head = readUntilHeaderEnd(stream.getInputStream()) ?: return
            val text = String(head, Charsets.ISO_8859_1)
            val requestLine = text.substringBefore("\r\n")
            val parts = requestLine.split(' ')
            if (parts.size < 2 || !parts[0].equals("CONNECT", true)) {
                stream.getOutputStream().write(
                    "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1),
                )
                return
            }
            val authority = parts[1]
            val host = authority.substringBeforeLast(':').trim('[', ']')
            val port = authority.substringAfterLast(':', "443").toIntOrNull() ?: 443
            val lowerHost = host.lowercase()
            val target = targetHost.lowercase()
            if (lowerHost == target || lowerHost.endsWith(".$target")) {
                mitm(stream, host)
            } else {
                tunnel(stream, host, port)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { stream.close() }
        }
    }

    private fun tunnel(client: Socket, host: String, port: Int) {
        val remote = Socket()
        remote.connect(java.net.InetSocketAddress(host, port), 6_000)
        client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        client.getOutputStream().flush()
        val forward = Thread {
            runCatching { client.getInputStream().copyTo(remote.getOutputStream()) }
            runCatching { remote.shutdownOutput() }
        }.apply { isDaemon = true; start() }
        runCatching {
            val buffer = ByteArray(16 * 1024)
            val input = remote.getInputStream()
            val output = client.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        }
        runCatching { remote.close() }
        forward.interrupt()
    }

    private fun mitm(stream: Socket, host: String) {
        stream.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        stream.getOutputStream().flush()
        val ssl = verifyServerContext().socketFactory.createSocket(stream, "localhost", 443, true) as SSLSocket
        ssl.useClientMode = false
        ssl.enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2")
        ssl.soTimeout = 25_000
        ssl.startHandshake()
        val parsed = readHttpRequest(ssl.getInputStream()) ?: return
        val headers = ArrayList<Pair<String, String>>()
        for ((name, value) in parsed.headers) {
            val lower = name.lowercase()
            if (lower in setOf("proxy-connection", "connection", "content-length", "accept-encoding", "host")) continue
            headers.add(name to value)
        }
        val url = "https://$host${parsed.path}"
        val response = client.proxyFetch(parsed.method, url, headers, parsed.body)
        if (response == null) {
            ssl.getOutputStream().write(
                "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.ISO_8859_1),
            )
            ssl.getOutputStream().flush()
            return
        }
        val challenge = EchClient.isChallengeStatus(response.status, response.headers, response.body)
        if (!challenge && client.hasClearance(host)) {
            sawNonChallenge = true
            verified = true
            onVerified()
        } else if (!challenge && response.status in 200..399 && client.hasClearance(host)) {
            sawNonChallenge = true
        }
        val out = StringBuilder()
        out.append("HTTP/1.1 ${response.status} ${statusReason(response.status)}\r\n")
        for ((name, value) in response.headers) {
            val lower = name.lowercase()
            if (lower in setOf("connection", "transfer-encoding", "content-length", "content-encoding", "keep-alive")) continue
            out.append(name).append(": ").append(value).append("\r\n")
        }
        out.append("Content-Length: ${response.body.size}\r\nConnection: close\r\n\r\n")
        val output = ssl.getOutputStream()
        output.write(out.toString().toByteArray(Charsets.ISO_8859_1))
        output.write(response.body)
        output.flush()
        runCatching { ssl.close() }
    }

    private class ParsedRequest(
        val method: String,
        val path: String,
        val headers: List<Pair<String, String>>,
        val body: ByteArray?,
    )

    private fun readUntilHeaderEnd(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (out.size() < 64 * 1024) {
            val read = input.read(buffer)
            if (read <= 0) return null
            out.write(buffer, 0, read)
            val bytes = out.toByteArray()
            if (indexOfHeaderEnd(bytes) >= 0) return bytes
        }
        return null
    }

    private fun indexOfHeaderEnd(bytes: ByteArray): Int {
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
                bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()) return i
        }
        return -1
    }

    private fun readHttpRequest(input: InputStream): ParsedRequest? {
        val raw = readUntilHeaderEnd(input) ?: return null
        val headEnd = indexOfHeaderEnd(raw)
        val head = String(raw, 0, headEnd, Charsets.ISO_8859_1)
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull() ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val headers = ArrayList<Pair<String, String>>()
        var contentLength = 0
        for (line in lines.drop(1)) {
            val index = line.indexOf(':')
            if (index <= 0) continue
            val name = line.substring(0, index).trim()
            val value = line.substring(index + 1).trim()
            headers.add(name to value)
            if (name.equals("content-length", true)) contentLength = value.toIntOrNull() ?: 0
        }
        var body = raw.copyOfRange(headEnd + 4, raw.size)
        if (contentLength > 0) {
            val out = ByteArrayOutputStream()
            out.write(body)
            val buffer = ByteArray(4096)
            while (out.size() < contentLength) {
                val read = input.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
            body = out.toByteArray().copyOfRange(0, minOf(contentLength, out.size()))
        }
        return ParsedRequest(
            method = parts[0],
            path = parts[1],
            headers = headers,
            body = if (contentLength > 0) body else null,
        )
    }

    private fun statusReason(status: Int): String = when (status) {
        200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 301 -> "Moved Permanently"
        302 -> "Found"; 303 -> "See Other"; 304 -> "Not Modified"; 307 -> "Temporary Redirect"
        308 -> "Permanent Redirect"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        403 -> "Forbidden"; 404 -> "Not Found"; 429 -> "Too Many Requests"
        500 -> "Internal Server Error"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"
        else -> "OK"
    }

    private fun verifyServerContext(): SSLContext {
        val certBytes = ECH_CERT_DER
        val keyBytes = Base64.decode(ECH_KEY_DER_B64, Base64.DEFAULT)
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("ech", privateKey, CharArray(0), arrayOf(certificate))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, CharArray(0))
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    }
}

internal const val ECH_BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private const val ECH_CERT_DER_B64 =
    "MIIDJDCCAgygAwIBAgIUbb3LEycF+WIXIWMl+gkhyk+r2CUwDQYJKoZIhvcNAQELBQAwFjEUMBIGA1UEAwwLdGhpc2F2Mi5jb20wHhcNMjYxMjI1MTU0NTQ1WhcNNDYxMjIwMTU0NTQ1WjAWMRQwEgYDVQQDDAt0aGlzYXYyLmNvbTCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAN33QDJ2HS/QBWCW1ctpwAHwsfvHSss7oI97zt6MegsjQcWqUuuUUQhfpYDccpt0rr5K+8jkD9YmnFcQWzl+UKaEeJegFeB5KqjRiRhvzQ9JOFBETTAQZ1WUQ+oo/4luXETEp8dQzdHig++zbAkxPqO4Okrm1pf/UwUzryQmFSZVZ6TV5XZL6i+GuvOqLbq0yM+fUA4deeWH6AXWeD4WgyDVQIBrKfEzrt/lt8XRxe2rMaY0ILwm6QoTmNipgjh9xlHfTAvjOy81wjZgaar5dkOGSmlsLmEtty4JNDTb6Iftp/LS9IQ72GqsgBsNGi+t0r6eVzdSA15gkhYwYl0gYZECAwEAAaNqMGgwHQYDVR0OBBYEFE7yx5wqznWhUuPyL6V2NCur8OVYMA8GA1UdEwEB/wQFMAMBAf8wNgYDVR0RBC8wLYILdGhpc2F2Mi5jb22CDSoudGhpc2F2Mi5jb22CCWxvY2FsaG9zdIcEfwAAATANBgkqhkiG9w0BAQsFAAOCAQEAJi+LoKdpv7YYQ39pmePgOZba+AOifVrXbMgwtGC24OWr6X2JuarABX2QtQqQcpw+pOdZrNocf/A/xKVwM961h04am1EtTxha3qDz6vYH6+IeSK4Z6UauJdGTgZy9Mnt2fH03fE+9X6OnTHpndeKi8xuvXRaYVJBEKz4UVtulyJDAyiFzvENMkEkzEA30+Dmxby7vh/xr+ms2KNX5Aj6g01/6LdIhF7cOJEzrNYWZox5Eu1Mhm0sKd34fRDJwYV02UhwMQNsxaywFIGISv2RSXzgRGBooL+DX6hK8WNefv1VBs05u0RRlN4VBm7+hjffvwHKPFUioE8zYoLZ6nXOTuw=="

private val ECH_CERT_DER: ByteArray = Base64.decode(ECH_CERT_DER_B64, Base64.DEFAULT)

private const val ECH_KEY_DER_B64 =
    "MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQDd90Aydh0v0AVgltXLacAB8LH7x0rLO6CPe87ejHoLI0HFqlLrlFEIX6WA3HKbdK6+SvvI5A/WJpxXEFs5flCmhHiXoBXgeSqo0YkYb80PSThQRE0wEGdVlEPqKP+JblxExKfHUM3R4oPvs2wJMT6juDpK5taX/1MFM68kJhUmVWek1eV2S+ovhrrzqi26tMjPn1AOHXnlh+gF1ng+FoMg1UCAaynxM67f5bfF0cXtqzGmNCC8JukKE5jYqYI4fcZR30wL4zsvNcI2YGmq+XZDhkppbC5hLbcuCTQ02+iH7afy0vSEO9hqrIAbDRovrdK+nlc3UgNeYJIWMGJdIGGRAgMBAAECggEAAbVQTcsdqqNo1S9X/iCmWQV5kzDblSCUeeI3q3wMiOcor40h5fz+WiiFSS55JdPiL+X7FdbWfd0OdTeToifEFmH83Rre7Ds2fjXdnp3mp7xWJfz+lJT9vJl/Y88Ut2GtbVyPl3+6U8gQ4KCCf3gc7aziavbnliQhhw/YpFg0L7czIVLWAQTdmGgMLN6tZbZuXPe9nGZuM6K++QyY4fCWstrr+6/Eae5j53GGX36sLOHdmZDiHTaOJJR//tI6636i7gNizaJ9QetlX+EngXyYtrxRDg5gMX07bSWWhR1T0FwXe+GOQhludP5+EsaVaeLXz63iT0Fkh4YEUwoKkPo7+QKBgQDz6T+egyCDNKcFFGo8T8iRqPSEPx01QZZxxIDfBYv8YEPSWDqaFE43sVCmU4wAfZl4EzB+MrDqI6GzUSEBRHBensNkx1PUF7iCQWzcDwZqc6TbAyR3M1MwhPQzPYP3rJYBxtwjueHJDWK2qxHYi0QX4b+e8PTH8OSzqenSPiu2GQKBgQDo949CQ9/IChdv3vGktIraQXOfY6Geww7II7vHhE8SXAKicaictHRdEEqtUgT4nCSDfZQSJqeeha6zsGd0Fjh1hKJPLhQ/W62SjJHoAo0diO8OI8L9OjMjTccSgEWDw3i4RG8JTfeQo6yZhv7nT+at+OCAf96UGki+/UB7bapGOQKBgE3Y8zIvXdAinPAVHPcU68n5p9kRn8vgnBjBg/QqfAxX2S2odUO6GWDTGg+L+NIrRDE7xq1wlmCUcMafrS4PXuIEQA7JQ6scywnfwdPWg9C0CjjQnvHgkruYo6w7BQSms9XrV1WbvUGDIS92GCMKB/irV5JuC2JJM2VYZMVyjFb5AoGBAJrwwvu8bqH5bDsAGNCFLvAXpdF1DvGrIzKi6Wm5qmk4fpwRYaXPMrEOe8woB5xdJL+7Dna/9K0uldF2WmfPu38VVmm46Mh2rcsQ6J1YzQe+oddSm4WVZpttSCAa5aDLqYdMJFkY3LT61nlJWlD3SCGeq5lq8dqoXIeBoZg1iJCpAoGBAMiLVsAq1jN9kQApQ/CgCXnNVZz79XqVcVMTXbeZjl/ZUDWHO4IkHSPrcWGjW0Hz/Hc1lPNE7KV9y+abquW5kJUwzXRwn0+po/Ui9MASTZs86YJ4XwFQgYLi7sGgPtwmAydQxrPp20cylh8ibKFnBdvv8Liul7SjNDdGmWh4X2Kv"
