package cn.freeplayer.mini.feature.login

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed class QrContent {
    data class Remote(val url: String) : QrContent()
    data class Local(val bitmap: Bitmap) : QrContent()
}

/**
 * Resolves LoginQr.image without guessing on the main thread:
 * http(s) URL -> Coil in the activity; data URI / raw base64 -> bitmap;
 * anything else (or an unusable image) -> a QR generated from the token.
 */
internal object QrRenderer {

    suspend fun resolve(
        image: String,
        token: String,
        sizePx: Int,
        invalidMessage: String,
    ): QrContent = withContext(Dispatchers.Default) {
        val trimmed = image.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return@withContext QrContent.Remote(trimmed)
        }
        val bytes = decodeBase64(trimmed)
        if (bytes != null) {
            val bitmap = decodeBitmap(bytes, sizePx)
            if (bitmap != null) return@withContext QrContent.Local(bitmap)
        }
        if (token.isBlank()) throw IllegalArgumentException(invalidMessage)
        QrContent.Local(generate(token, sizePx))
    }

    private fun decodeBase64(raw: String): ByteArray? {
        if (raw.isEmpty()) return null
        val payload = if (raw.startsWith("data:", ignoreCase = true)) {
            raw.substringAfter(',', "")
        } else {
            raw
        }
        if (payload.length < 16) return null
        return runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
    }

    private fun decodeBitmap(bytes: ByteArray, sizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val target = sizePx.coerceIn(256, 2048)
        while (bounds.outWidth / sample > target * 2 || bounds.outHeight / sample > target * 2) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
    }

    private fun generate(token: String, sizePx: Int): Bitmap {
        val size = sizePx.coerceIn(256, 1024)
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        )
        val matrix = QRCodeWriter().encode(token, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val offset = y * size
            for (x in 0 until size) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, size, 0, 0, size, size)
        }
    }
}