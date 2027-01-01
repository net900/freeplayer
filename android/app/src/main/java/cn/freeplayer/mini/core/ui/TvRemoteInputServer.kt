package cn.freeplayer.mini.core.ui

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Short-lived LAN HTTP receiver for phone-to-TV text input. The TV shows a QR
 * code for a token-scoped URL; the phone browser posts one text value and the
 * server closes immediately. No external server or internet route is needed.
 */
internal class TvRemoteInputServer(
    private val label: String,
    private val multiline: Boolean,
    private val maxLength: Int,
    private val onText: (String) -> Unit,
) : Closeable {
    private data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private val token = randomToken()
    private val delivered = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    /** Token-scoped page URL, or null when the TV has no usable LAN address. */
    var url: String? = null
        private set

    fun start(): Boolean {
        if (socket != null) return url != null
        val ip = lanAddress() ?: return false
        return try {
            val server = ServerSocket(0)
            socket = server
            url = "http://$ip:${server.localPort}/i/$token"
            thread = Thread({ acceptLoop(server) }, "fp-tv-input").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (!closed.get()) {
            val client = try {
                server.accept()
            } catch (_: Exception) {
                if (closed.get()) return else continue
            }
            Thread({ handle(client) }, "fp-tv-input-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { conn ->
            runCatching {
                conn.soTimeout = 8_000
                val raw = conn.getInputStream()
                val requestLine = readHeaderLine(raw) ?: return@runCatching
                val parts = requestLine.split(' ')
                if (parts.size < 2) return@runCatching
                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readHeaderLine(raw) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 4_000_000) ?: 0
                val bytes = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = raw.read(bytes, read, length - read)
                    if (n <= 0) break
                    read += n
                }
                val body = if (read > 0) String(bytes, 0, read, Charsets.UTF_8) else ""
                val request = Request(parts[0].uppercase(), parts[1].substringBefore('?'), headers, body)
                val out = conn.getOutputStream()
                when {
                    request.method == "GET" && request.path == "/i/$token" -> {
                        writeHtml(out, 200, page())
                    }
                    request.method == "POST" && request.path == "/i/$token" -> {
                        val value = parseSubmittedText(request.body, maxLength)
                        if (value == null) {
                            writeHtml(out, 400, messagePage("内容为空或格式不正确", false))
                        } else if (delivered.compareAndSet(false, true)) {
                            onText(value)
                            writeHtml(out, 200, messagePage("已发送到电视，可以关闭此页面", true))
                            out.flush()
                            close()
                        } else {
                            writeHtml(out, 409, messagePage("已发送过，请重新扫码", false))
                        }
                    }
                    else -> writeHtml(out, 404, messagePage("链接已失效，请在电视上重新打开二维码", false))
                }
                out.flush()
            }
        }
    }


    /** Reads one CRLF-terminated header line without buffering request body bytes. */
    private fun readHeaderLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream(64)
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toString("UTF-8")
            if (b == 10) break
            if (b != 13) buffer.write(b)
            if (buffer.size() > 16 * 1024) return null
        }
        return buffer.toString("UTF-8")
    }

    private fun page(): String {
        val title = escapeHtml("用手机输入 · $label")
        val hint = escapeHtml(if (multiline) "在手机浏览器中输入或粘贴内容，然后发送到电视。" else "在手机浏览器中输入或粘贴内容，然后发送到电视。")
        val field = if (multiline) {
            """<textarea name="text" maxlength="$maxLength" autofocus required autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="在这里输入或粘贴…"></textarea>"""
        } else {
            """<input name="text" maxlength="$maxLength" autofocus required autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="在这里输入…">"""
        }
        return """<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>$title</title><style>
:root{color-scheme:dark}*{box-sizing:border-box}
body{margin:0;background:#0d0f14;color:#f5f5f7;font:16px/1.55 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}
main{max-width:560px;margin:0 auto;padding:28px 20px 44px}
h1{font-size:24px;margin:0 0 8px}p{color:#a9b2be;margin:0 0 16px}
input,textarea,button{width:100%;border:0;border-radius:16px;padding:15px 16px;font:inherit;color:#f5f5f7}
input,textarea{background:#1b222e;outline:2px solid transparent;margin-bottom:14px}
input:focus,textarea:focus{outline-color:#f5f5f7}
textarea{min-height:150px;resize:vertical}
button{background:#f5f5f7;color:#0d0f14;font-weight:700;cursor:pointer}
.note{font-size:13px;color:#7f8a9c;margin-top:18px}
</style></head><body><main><h1>$title</h1><p>$hint</p>
<form method="post" accept-charset="UTF-8">$field<button type="submit">发送到电视</button></form>
<p class="note">仅同一 Wi-Fi 局域网可访问；提交一次后二维码自动失效。</p></main></body></html>"""
    }

    private fun messagePage(message: String, ok: Boolean): String =
        """<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${
            escapeHtml(message)
        }</title><style>body{margin:0;background:#0d0f14;color:#f5f5f7;font:18px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;padding:40px 24px}main{max-width:520px;margin:12vh auto}p{color:#a9b2be}</style></head><body><main><h1>${
            if (ok) "✓" else "!"
        } ${escapeHtml(message)}</h1><p>Free Player TV</p></main></body></html>"""

    private fun writeHtml(out: OutputStream, status: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            409 -> "Conflict"
            else -> "Error"
        }
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { socket?.close() }
        socket = null
        thread?.interrupt()
        thread = null
    }

    companion object {
        private fun randomToken(): String {
            val bytes = ByteArray(12)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        internal fun parseSubmittedText(body: String, maxLength: Int): String? {
            for (pair in body.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val key = if (eq >= 0) pair.substring(0, eq) else pair
                if (key != "text") continue
                val raw = if (eq >= 0) pair.substring(eq + 1) else ""
                val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
                val value = decoded.take(maxLength.coerceAtLeast(1))
                return value.ifBlank { null }
            }
            return null
        }

        private fun escapeHtml(value: String): String = value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

        private fun lanAddress(): String? {
            val candidates = ArrayList<Pair<Int, String>>()
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                for (iface in interfaces.toList()) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    val score = when {
                        name.startsWith("wlan") || name.startsWith("wi-fi") || name.startsWith("wifi") -> 0
                        name.startsWith("eth") || name.startsWith("en") -> 1
                        else -> 2
                    }
                    for (address in iface.inetAddresses.toList()) {
                        val v4 = address as? Inet4Address ?: continue
                        if (v4.isLoopbackAddress || v4.isLinkLocalAddress) continue
                        val host = v4.hostAddress ?: continue
                        if (v4.isSiteLocalAddress) candidates.add(score to host)
                        else if (candidates.isEmpty()) candidates.add(score + 5 to host)
                    }
                }
            }
            return candidates.minByOrNull { it.first }?.second
            // URLEncoder is referenced to keep the import list stable for the page encoder helper.
        }

        internal fun encodeValue(value: String): String = URLEncoder.encode(value, "UTF-8")
    }
}
