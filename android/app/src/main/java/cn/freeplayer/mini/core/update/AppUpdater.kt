package cn.freeplayer.mini.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import cn.freeplayer.mini.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val version: String,
    val versionCode: Int,
    val url: String,
    val sha256: String,
    val size: Long,
    val changelog: String,
    val force: Boolean,
    val mirrorUrl: String = "",
)

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data object UpToDate : UpdateState()
    data class Available(val info: UpdateInfo) : UpdateState()
    data class Downloading(val received: Long, val total: Long) : UpdateState()
    data class Ready(val file: File, val info: UpdateInfo) : UpdateState()
    data class Failed(val message: String) : UpdateState()
}

class AppUpdater(
    private val context: Context,
    http: OkHttpClient,
    private val endpoint: String = BuildConfig.APP_UPDATE_URL,
) {
    private val http = http.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    suspend fun check(): UpdateState = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        val result = runCatching {
            var lastError: String? = null
            val apiEndpoints = listOf(endpoint, BuildConfig.GITHUB_API_DIRECT)
                .filter { it.isNotBlank() }
                .distinct()
            for (url in apiEndpoints) {
                val text = runCatching { fetchText(url, "application/vnd.github+json, application/json") }
                    .getOrElse {
                        lastError = it.message ?: "检查更新失败"
                        continue
                    }
                val root = runCatching { JSONObject(text) }.getOrElse {
                    lastError = "更新信息格式错误"
                    continue
                }
                val parsed = runCatching { parseGithubRelease(root) }.getOrElse {
                    lastError = it.message ?: "更新信息格式错误"
                    continue
                }
                if (parsed != null) return@runCatching parsed
            }
            checkVersionFile(lastError) ?: throw IOException(lastError ?: "检查更新失败")
        }.getOrElse { UpdateState.Failed(it.message ?: "检查更新失败") }
        _state.value = result
        result
    }

    private fun parseGithubRelease(root: JSONObject): UpdateState? {
        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val version = normalizeVersion(tag)
        if (version.isEmpty()) return null
        if (compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return UpdateState.UpToDate
        var size = 0L
        var sha = ""
        val assets = root.optJSONArray("assets")
        var chosen: JSONObject? = null
        for (i in 0 until (assets?.length() ?: 0)) {
            val asset = assets?.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (name.equals(APK_NAME, ignoreCase = true)) {
                chosen = asset
                break
            }
            if (chosen == null && name.endsWith(".apk", ignoreCase = true)) chosen = asset
        }
        if (chosen != null) {
            size = chosen.optLong("size", 0L)
            sha = chosen.optString("digest").lowercase()
                .removePrefix("sha256:")
                .trim()
        }
        if (sha.length != 64) {
            sha = fetchShaFile().orEmpty()
        }
        if (sha.length != 64) throw IOException("更新清单缺少安装包 sha256")
        val changelog = root.optString("body").trim().take(2000)
        return UpdateState.Available(
            UpdateInfo(
                version = version,
                versionCode = 0,
                url = APK_MIRROR,
                sha256 = sha,
                size = size,
                changelog = changelog,
                force = false,
                mirrorUrl = APK_DIRECT,
            )
        )
    }

    private fun checkVersionFile(previousError: String?): UpdateState? {
        val text = fetchAny(
            listOf(
                BuildConfig.RELEASE_MIRROR_BASE + "version.txt",
                BuildConfig.RELEASE_DIRECT_BASE + "version.txt",
            ),
            "text/plain, */*",
        ) ?: return null
        val version = normalizeVersion(text.trim().split(Regex("\\s+")).firstOrNull().orEmpty())
        if (version.isEmpty() || !version.firstOrNull()?.isDigit().let { it == true }) return null
        if (compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return UpdateState.UpToDate
        val sha = extractSha(fetchShaFile().orEmpty())
        if (sha.length != 64) throw IOException(previousError ?: "更新校验信息缺失")
        return UpdateState.Available(
            UpdateInfo(
                version = version,
                versionCode = 0,
                url = APK_MIRROR,
                sha256 = sha,
                size = 0,
                changelog = "",
                force = false,
                mirrorUrl = APK_DIRECT,
            )
        )
    }

    private fun fetchShaFile(): String? =
        fetchAny(
            listOf(
                BuildConfig.RELEASE_MIRROR_BASE + "apk-sha256.txt",
                BuildConfig.RELEASE_DIRECT_BASE + "apk-sha256.txt",
            ),
            "text/plain, */*",
        )?.let(::extractSha)?.takeIf { it.length == 64 }

    private fun fetchAny(urls: List<String>, accept: String): String? {
        for (url in urls) {
            val text = runCatching { fetchText(url, accept) }.getOrNull() ?: continue
            if (text.isNotBlank()) return text
        }
        return null
    }

    private fun fetchText(url: String, accept: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", "FreePlayer/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("空响应")
            if (body.contentLength() > 1024L * 1024L) throw IOException("响应过大")
            return body.string()
        }
    }

    suspend fun download(info: UpdateInfo): UpdateState = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeName = "fp-${info.version.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk"
        val target = File(dir, safeName)
        val part = File(dir, "$safeName.part")
        part.delete()
        _state.value = UpdateState.Downloading(0, info.size)
        try {
            val urls = listOf(info.url, info.mirrorUrl).filter { it.isNotBlank() }.distinct()
            var lastError: Exception? = null
            for (url in urls) {
                part.delete()
                val digest = MessageDigest.getInstance("SHA-256")
                var received = 0L
                _state.value = UpdateState.Downloading(0, info.size)
                try {
                    val request = Request.Builder()
                        .url(url)
                        .header("Accept", "application/octet-stream")
                        .header("User-Agent", "FreePlayer/${BuildConfig.VERSION_NAME}")
                        .get()
                        .build()
                    http.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val body = response.body ?: throw IOException("下载为空")
                        val expected = if (info.size > 0) info.size else body.contentLength()
                        if (expected > 0) _state.value = UpdateState.Downloading(0, expected)
                        FileOutputStream(part).use { output ->
                            body.byteStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                var last = 0L
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    digest.update(buffer, 0, read)
                                    received += read
                                    val now = System.currentTimeMillis()
                                    if (now - last > 200) {
                                        last = now
                                        _state.value = UpdateState.Downloading(received, expected.coerceAtLeast(0))
                                    }
                                }
                            }
                        }
                        if (expected > 0 && received != expected) throw IOException("安装包长度不一致")
                    }
                    val actual = digest.digest().joinToString("") {
                        (it.toInt() and 0xff).toString(16).padStart(2, '0')
                    }
                    if (!actual.equals(info.sha256, ignoreCase = true)) throw IOException("安装包校验失败")
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) throw IOException("无法保存安装包")
                    val ready = UpdateState.Ready(target, info)
                    _state.value = ready
                    return@withContext ready
                } catch (e: Exception) {
                    lastError = e
                    part.delete()
                }
            }
            throw lastError ?: IOException("下载失败")
        } catch (e: Exception) {
            part.delete()
            val failed = UpdateState.Failed(e.message ?: "下载失败")
            _state.value = failed
            failed
        }
    }

    fun install(file: File): Boolean = runCatching {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun clear() {
        _state.value = UpdateState.Idle
    }

    private fun extractSha(text: String): String {
        val lower = text.lowercase()
        var run = StringBuilder()
        for (ch in lower) {
            if (ch.isDigit() || ch in 'a'..'f') {
                run.append(ch)
                if (run.length == 64) return run.toString()
            } else {
                run = StringBuilder()
            }
        }
        return ""
    }

    private fun normalizeVersion(raw: String): String = raw.trim().trimStart('v', 'V').trim()

    private fun compareVersions(a: String, b: String): Int {
        fun parts(v: String): List<Int> = normalizeVersion(v).split('.', '-', '_').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        val left = parts(a)
        val right = parts(b)
        for (i in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return l - r
        }
        return 0
    }

    companion object {
        private const val APK_NAME = "FreePlayer-Android.apk"
        private const val APK_MIRROR =
            "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk"
        private const val APK_DIRECT =
            "https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk"
    }
}
