package cn.freeplayer.mini.core.net

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Decrypts the public HuangguoAI image protocol (AES-128-CBC / NoPadding).
 * Encrypted image hosts move periodically (efzstic.cn / bnghgs.cn / aluxvl.cn),
 * so decryption is attempted for any non-image response; plain images pass
 * through unchanged unless the decrypted data has a valid image header.
 */
internal class EncryptedImageInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = normalizeRequest(chain.request())
        val response = chain.proceed(request)
        if (!response.isSuccessful) return response
        val body = response.body ?: return response
        val original = body.bytes()
        val plain = if (imageMime(original) != null) null else decrypt(original)
        val bytes = plain ?: original
        val mime = imageMime(bytes) ?: body.contentType()?.toString() ?: "image/jpeg"
        return response.newBuilder()
            .body(bytes.toResponseBody(mime.toMediaTypeOrNull()))
            .header("Content-Type", mime)
            .removeHeader("Content-Length")
            .build()
    }

    /** Old signed image URLs expire; these hosts serve the same object without query. */
    private fun normalizeRequest(request: okhttp3.Request): okhttp3.Request {
        val host = request.url.host.lowercase(Locale.ROOT)
        if (!queryStrippableHost(host) || request.url.query == null) return request
        return request.newBuilder()
            .url(request.url.newBuilder().query(null).build())
            .build()
    }

    private fun queryStrippableHost(host: String): Boolean =
        host == "bnghgs.cn" || host.endsWith(".bnghgs.cn") ||
            host == "efzstic.cn" || host.endsWith(".efzstic.cn") ||
            host == "aluxvl.cn" || host.endsWith(".aluxvl.cn")

    private fun decrypt(bytes: ByteArray): ByteArray? {
        if (bytes.isEmpty() || bytes.size % 16 != 0) return null
        return try {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(KEY, "AES"),
                IvParameterSpec(IV),
            )
            val out = cipher.doFinal(bytes)
            if (imageMime(out) != null) out else null
        } catch (_: Exception) {
            null
        }
    }

    private fun imageMime(bytes: ByteArray): String? {
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) return "image/jpeg"
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        ) return "image/png"
        if (bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
        ) return "image/gif"
        if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return "image/webp"
        return null
    }

    companion object {
        private val KEY = "f5d965df75336270".toByteArray(Charsets.UTF_8)
        private val IV = "97b60394abc2fbe1".toByteArray(Charsets.UTF_8)
    }
}
