package cn.freeplayer.mini.core.net

import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Reads a response body with a hard decompressed byte ceiling. `contentLength()`
 * is only a hint (chunked/gzip responses often report -1), so callers must never
 * trust it as the sole guard before `bytes()`/`string()`.
 */
internal class BodyTooLargeException : IOException("响应过大")

internal fun ResponseBody.readBytesBounded(maxBytes: Long): ByteArray {
    if (maxBytes <= 0) throw BodyTooLargeException()
    val declared = contentLength()
    if (declared > maxBytes) throw BodyTooLargeException()
    val out = ByteArrayOutputStream(if (declared in 1..maxBytes) declared.toInt() else 16 * 1024)
    byteStream().use { input ->
        val chunk = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(chunk)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw BodyTooLargeException()
            out.write(chunk, 0, read)
        }
    }
    return out.toByteArray()
}

internal fun ResponseBody.readTextBounded(maxBytes: Long): String =
    String(readBytesBounded(maxBytes), Charsets.UTF_8)
