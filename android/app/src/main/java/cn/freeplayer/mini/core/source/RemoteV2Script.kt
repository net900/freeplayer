package cn.freeplayer.mini.core.source

import android.content.Context
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Loads the Hongguo V2 gateway script from the host-deployed URL. The app no
 * longer bundles red-fruit JavaScript: the first load downloads and caches it
 * under files/sources, and later launches reuse that cached copy until the
 * background gateway update check finds a newer script.
 */
class RemoteV2Script(
    private val context: Context,
    private val store: SourceStore,
    private val http: OkHttpClient,
) {
    suspend fun load(): String = withContext(Dispatchers.IO) {
        val record = store.find("hongguo-v2")
        if (record != null && record.jsPath.isNotBlank()) {
            val file = ownedSourceScript(File(context.filesDir, "sources"), record.jsPath)
            val bytes = runCatching {
                file?.takeIf { it.isFile && it.length() in 1..MAX_BYTES }?.readBytes()
            }.getOrNull()
            if (bytes != null && isHongguoV2Script(bytes.toString(Charsets.UTF_8))) {
                val sha = sha256(bytes)
                if (record.packageSha256.isBlank() || sha.equals(record.packageSha256, true)) {
                    return@withContext bytes.toString(Charsets.UTF_8)
                }
            }
        }
        val url = record?.packageUrl?.takeIf { it.isNotBlank() } ?: SourceStore.HONGGUO_V2_URL
        val bytes = download(url)
        val script = bytes.toString(Charsets.UTF_8)
        if (!isHongguoV2Script(script)) throw SourceException("红果 V2 脚本内容无效")
        val sha = sha256(bytes)
        val dir = File(context.filesDir, "sources")
        check(dir.canonicalFile == File(context.filesDir.canonicalFile, "sources")) { "本地源目录无效" }
        if (!dir.exists() && !dir.mkdirs()) throw SourceException("无法创建本地源目录")
        val file = File.createTempFile("source-", ".js", dir)
        file.writeBytes(bytes)
        val base = record ?: SourceRecord(
            id = "hongguo-v2",
            name = "红果 V2（免核心）",
            kind = SourceKind.LOCAL_JS,
            packageUrl = SourceStore.HONGGUO_V2_URL,
            builtin = false,
        )
        val updated = base.copy(
            jsPath = file.absolutePath,
            packageUrl = base.packageUrl.ifBlank { url },
            packageSha256 = sha,
        )
        store.upsert(updated)
        if (record != null && record.jsPath.isNotBlank() && record.jsPath != updated.jsPath) {
            ownedSourceScript(dir, record.jsPath)?.let { runCatching { it.delete() } }
        }
        script
    }

    private fun download(url: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/javascript, text/javascript, text/plain, */*")
            .get()
            .build()
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw SourceException("下载红果源失败：HTTP ${response.code}")
                val body = response.body ?: throw SourceException("下载红果源失败：空响应")
                val length = body.contentLength()
                if (length > MAX_BYTES) throw SourceException("红果源脚本超过 2 MB")
                val bytes = body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_BYTES) throw SourceException("红果源脚本超过 2 MB")
                return bytes
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: IOException) {
            throw SourceException("无法获取红果源，请检查网络后重试：${e.message.orEmpty()}", kind = SourceException.Kind.NETWORK)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_BYTES = 2 * 1024 * 1024
    }
}
