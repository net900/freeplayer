@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import cn.freeplayer.mini.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Optional software decoder, downloaded only when a stream actually needs it.
 * The .so lives in app-private storage and is verified by size + SHA-256
 * before [FfmpegLibrary.loadExternal] is allowed to map it.
 *
 * Manifest endpoint:
 * {"files":{"arm64-v8a":{"url":"...","sha256":"...","size":2722080}, ...}}
 */
class DecoderManager(
    private val context: Context,
    private val http: OkHttpClient,
) {
    private val abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
    private val root = File(context.filesDir, "decoder")

    val installedFile: File?
        get() = File(root, "$abi/libffmpegJNI.so").takeIf { it.isFile && it.length() > 0 }

    fun isReady(): Boolean = FfmpegLibrary.isAvailable()

    /** Load an already-downloaded decoder; false when absent or rejected by the linker. */
    fun loadInstalled(): Boolean {
        if (FfmpegLibrary.isAvailable()) return true
        val file = installedFile ?: return false
        return runCatching { FfmpegLibrary.loadExternal(file) }
            .onFailure { Log.w(TAG, "Cannot load downloaded decoder", it) }
            .isSuccess
    }

    /** Download + verify the decoder for the current ABI. Caller loads it afterwards. */
    suspend fun download(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val manifest = fetchManifest()
            val files = manifest.optJSONObject("files")
                ?: throw IllegalStateException("软解组件清单缺少 files")
            val entry = files.optJSONObject(abi)
                ?: throw IllegalStateException("没有 $abi 的软解组件")
            val url = entry.optString("url")
            val expectedHash = entry.optString("sha256").lowercase()
            val expectedSize = entry.optLong("size", 0L)
            if (url.isEmpty() || expectedHash.isEmpty() || expectedSize <= 0L) {
                throw IllegalStateException("软解组件清单字段不完整")
            }
            if (expectedSize > MAX_DECODER_BYTES) throw IllegalStateException("软解组件过大")

            val dir = File(root, abi).apply { mkdirs() }
            val part = File(dir, "libffmpegJNI.so.part")
            val target = File(dir, "libffmpegJNI.so")
            part.delete()
            http.newCall(
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/octet-stream")
                    .get()
                    .build(),
            ).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("下载失败 HTTP ${response.code}")
                val body = response.body ?: throw IllegalStateException("下载内容为空")
                if (body.contentLength() > MAX_DECODER_BYTES) throw IllegalStateException("软解组件过大")
                part.outputStream().use { output -> body.byteStream().copyTo(output) }
            }
            val bytes = part.readBytes()
            if (bytes.size.toLong() != expectedSize) {
                part.delete()
                throw IllegalStateException("软解组件大小不符")
            }
            if (sha256(bytes) != expectedHash) {
                part.delete()
                throw IllegalStateException("软解组件校验失败")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            Unit
        }
    }

    fun clear() {
        runCatching { root.deleteRecursively() }
    }

    private fun fetchManifest(): JSONObject {
        val url = if (BuildConfig.DEBUG) {
            "http://10.0.2.2:8099/decoder/manifest.json"
        } else {
            BuildConfig.DECODER_MANIFEST_URL
        }
        if (url.isBlank()) throw IllegalStateException("软解组件地址未配置")
        http.newCall(Request.Builder().url(url).header("Accept", "application/json").get().build())
            .execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("软解组件清单 HTTP ${response.code}")
                val text = response.body?.string().orEmpty()
                return JSONObject(text)
            }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }

    private companion object {
        const val TAG = "DecoderManager"
        const val MAX_DECODER_BYTES = 32L * 1024 * 1024
    }
}