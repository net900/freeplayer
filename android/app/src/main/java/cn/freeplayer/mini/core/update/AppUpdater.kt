package cn.freeplayer.mini.core.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.core.net.readTextBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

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
    // Full APK downloads must outlive the short metadata-check timeout: a
    // 10+ MB package on a slower mirror can take minutes, not 30 seconds.
    private val downloadClient by lazy {
        http.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.MINUTES)
            .build()
    }
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private val downloadMutex = Mutex()
    private val checkMutex = Mutex()
    @Volatile private var lastCheckedAt: Long = 0L

    suspend fun check(): UpdateState = withContext(Dispatchers.IO) {
        checkMutex.withLock {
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
        lastCheckedAt = System.currentTimeMillis()
        _state.value = result
        result
        }
    }

    /**
     * Periodic/foreground background check. Returns null when a result was
     * already obtained within [maxAgeMs] or no check has run yet.
     */
    suspend fun checkIfStale(maxAgeMs: Long = DEFAULT_CHECK_INTERVAL_MS): UpdateState? {
        if (_state.value is UpdateState.Idle) return null
        val age = System.currentTimeMillis() - lastCheckedAt
        if (lastCheckedAt > 0L && age in 0 until maxAgeMs) return null
        return check()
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
        val tvEdition = BuildConfig.TV_EDITION
        val expectedName = apkAssetName()
        for (i in 0 until (assets?.length() ?: 0)) {
            val asset = assets?.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (name.equals(expectedName, ignoreCase = true)) {
                chosen = asset
                break
            }
            // Never fall back to the other edition's package: the TV and phone
            // APKs have different applicationIds and cannot update each other.
            if (!tvEdition && chosen == null && name.endsWith(".apk", ignoreCase = true) &&
                !name.equals(TV_APK_NAME, ignoreCase = true)
            ) {
                chosen = asset
            }
        }
        if (tvEdition && chosen == null) throw IOException("更新清单缺少 TV 安装包")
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
                url = apkMirrorUrl(),
                sha256 = sha,
                size = size,
                changelog = changelog,
                force = false,
                mirrorUrl = apkDirectUrl(),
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
                url = apkMirrorUrl(),
                sha256 = sha,
                size = 0,
                changelog = "",
                force = false,
                mirrorUrl = apkDirectUrl(),
            )
        )
    }

    private fun fetchShaFile(): String? {
        val name = if (BuildConfig.TV_EDITION) TV_SHA_NAME else APK_SHA_NAME
        return fetchAny(
            listOf(
                BuildConfig.RELEASE_MIRROR_BASE + name,
                BuildConfig.RELEASE_DIRECT_BASE + name,
            ),
            "text/plain, */*",
        )?.let(::extractSha)?.takeIf { it.length == 64 }
    }

    private fun apkAssetName(): String = if (BuildConfig.TV_EDITION) TV_APK_NAME else APK_NAME
    private fun apkMirrorUrl(): String = BuildConfig.RELEASE_MIRROR_BASE + apkAssetName()
    private fun apkDirectUrl(): String = BuildConfig.RELEASE_DIRECT_BASE + apkAssetName()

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
            return body.readTextBounded(1024L * 1024L)
        }
    }

    /** Build all supported GitHub mirrors for an asset URL. */
    private fun downloadCandidates(urls: List<String>): List<String> {
        val distinct = urls.filter { it.isNotBlank() }.distinct()
        val direct = distinct.firstOrNull { it.startsWith("https://github.com/") } ?: return distinct
        return listOf(
            "https://wget.la/$direct",
            "https://v4.gh-proxy.org/$direct",
            "https://gh-proxy.org/$direct",
            direct,
        ).distinct()
    }

    private suspend fun probeDownloadSpeed(client: OkHttpClient, url: String): Pair<Double, String>? =
        withContext(Dispatchers.IO) {
            val probeBytes = 256 * 1024
            val started = System.nanoTime()
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-${probeBytes - 1}")
                .header("Accept-Encoding", "identity")
                .header("User-Agent", "FreePlayer/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            var call: okhttp3.Call? = null
            try {
                call = client.newCall(request)
                call.execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val body = response.body ?: return@withContext null
                    var received = 0
                    var zipMagicChecked = false
                    val buffer = ByteArray(32 * 1024)
                    body.byteStream().use { input ->
                        while (received < probeBytes) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            if (!zipMagicChecked && read >= 2) {
                                zipMagicChecked = true
                                // Mirrors sometimes answer 200 with an HTML error
                                // page; only real APK/ZIP bytes may win the race.
                                if (buffer[0] != 0x50.toByte() || buffer[1] != 0x4b.toByte()) {
                                    return@withContext null
                                }
                            }
                            received += read
                        }
                    }
                    if (received < 32 * 1024) return@withContext null
                    val elapsedMs = ((System.nanoTime() - started) / 1_000_000.0).coerceAtLeast(1.0)
                    (received * 1000.0 / elapsedMs) to url
                }
            } catch (e: CancellationException) {
                runCatching { call?.cancel() }
                throw e
            } catch (_: Exception) {
                runCatching { call?.cancel() }
                null
            }
        }

    /** Race mirrors with a small Range request and put the fastest first. */
    private suspend fun rankDownloadUrls(urls: List<String>): List<String> {
        val candidates = downloadCandidates(urls)
        val probeClient = http.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .build()
        val scored = coroutineScope {
            candidates.map { url ->
                async { probeDownloadSpeed(probeClient, url) }
            }.awaitAll()
        }.filterNotNull().sortedByDescending { it.first }.map { it.second }
        return (scored + candidates.filter { it !in scored }).distinct()
    }

    suspend fun download(info: UpdateInfo): UpdateState = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val safeName = "fp-${info.version.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk"
            val target = File(dir, safeName)
            // One part file per download invocation. It is kept across mirror
            // retries so switching mirrors resumes from the downloaded prefix
            // instead of restarting from 0% forever.
            val part = File(dir, "$safeName.${UUID.randomUUID().toString().take(8)}.part")
            if (info.size > MAX_APK_BYTES) throw IOException("安装包过大")
            // A verified APK left by a previous install attempt is reused
            // instead of downloading the same package again.
            if (target.isFile && target.length() > 0 &&
                (info.size <= 0 || target.length() == info.size)
            ) {
                val reuse = runCatching { verifyDownloaded(target, info) }.isSuccess
                if (reuse) {
                    val ready = UpdateState.Ready(target, info)
                    _state.value = ready
                    return@withLock ready
                }
            }
            _state.value = UpdateState.Downloading(0, info.size)
            try {
                val urls = rankDownloadUrls(listOf(info.url, info.mirrorUrl))
                var lastError: Exception? = null
                for (url in urls) {
                    ensureActive()
                    val result = runCatching {
                        withTimeout(ATTEMPT_TIMEOUT_MS) { downloadAttempt(url, part, info) }
                    }
                    if (result.isSuccess) {
                        ensureActive()
                        verifyDownloaded(part, info)
                        if (target.exists()) target.delete()
                        if (!part.renameTo(target)) {
                            part.copyTo(target, overwrite = true)
                            part.delete()
                        }
                        val ready = UpdateState.Ready(target, info)
                        _state.value = ready
                        return@withLock ready
                    }
                    val err = result.exceptionOrNull()
                    when (err) {
                        is TimeoutCancellationException -> {
                            lastError = IOException("下载超时，切换镜像继续")
                        }
                        is CancellationException -> {
                            part.delete()
                            throw err
                        }
                        else -> {
                            lastError = err as? Exception ?: IOException(err?.message ?: "下载失败")
                            val message = lastError?.message.orEmpty()
                            if (message.contains("校验") || message.contains("签名") ||
                                message.contains("超出") || message.contains("长度") ||
                                message.contains("续传文件无效")
                            ) {
                                part.delete()
                            }
                        }
                    }
                }
                throw lastError ?: IOException("下载失败")
            } catch (e: CancellationException) {
                part.delete()
                if (_state.value is UpdateState.Downloading) _state.value = UpdateState.Available(info)
                throw e
            } catch (e: Exception) {
                part.delete()
                val failed = UpdateState.Failed(e.message ?: "下载失败")
                _state.value = failed
                failed
            }
        }
    }

    /** Downloads one mirror into `part`, appending from its current length. */
    private suspend fun downloadAttempt(url: String, part: File, info: UpdateInfo) {
        var existing = if (part.isFile) part.length().coerceAtLeast(0L) else 0L
        val expectedTotal = if (info.size > 0) info.size else 0L
        if (expectedTotal > 0 && existing >= expectedTotal) return
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/octet-stream")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "FreePlayer/${BuildConfig.VERSION_NAME}")
            .apply { if (existing > 0) header("Range", "bytes=$existing-") }
            .get()
            .build()
        val call = downloadClient.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) runCatching { call.cancel() }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val body = response.body ?: throw IOException("下载为空")
                val append = existing > 0 && response.code == 206
                if (!append) existing = 0L
                val bodyLength = body.contentLength()
                val total = when {
                    expectedTotal > 0 -> expectedTotal
                    append && bodyLength >= 0 -> existing + bodyLength
                    bodyLength >= 0 -> bodyLength
                    else -> 0L
                }
                if (total > MAX_APK_BYTES) throw IOException("安装包过大")
                if (total > 0) _state.value = UpdateState.Downloading(existing, total)
                val digest = MessageDigest.getInstance("SHA-256")
                if (append && existing > 0) {
                    FileInputStream(part).use { input ->
                        val buf = ByteArray(64 * 1024)
                        var left = existing
                        while (left > 0) {
                            val read = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (read <= 0) break
                            digest.update(buf, 0, read)
                            left -= read
                        }
                        if (left != 0L) {
                            existing = 0L
                            throw IOException("续传文件无效")
                        }
                    }
                }
                var received = existing
                FileOutputStream(part, append).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var last = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            if (total > 0 && received + read > total) {
                                throw IOException("安装包长度超出预期")
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            received += read
                            if (received > MAX_APK_BYTES) throw IOException("安装包过大")
                            val now = System.currentTimeMillis()
                            if (now - last > 200) {
                                last = now
                                _state.value = UpdateState.Downloading(received, total)
                            }
                        }
                    }
                }
                if (total > 0 && received != total) {
                    throw IOException("下载不完整 $received/$total")
                }
                val actual = digest.digest().joinToString("") {
                    (it.toInt() and 0xff).toString(16).padStart(2, '0')
                }
                if (!actual.equals(info.sha256, ignoreCase = true)) {
                    throw IOException("安装包校验失败")
                }
            }
        } finally {
            runCatching { cancelHandle?.dispose() }
        }
    }

    private fun verifyDownloaded(file: File, info: UpdateInfo) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        if (!actual.equals(info.sha256, ignoreCase = true)) {
            file.delete()
            throw IOException("安装包校验失败")
        }
        if (!verifyApkSignature(file)) {
            file.delete()
            throw IOException("安装包签名或包名不匹配")
        }
    }

    fun install(file: File): Boolean = runCatching {
        val canonical = file.canonicalFile
        val updatesDir = File(context.cacheDir, "updates").canonicalFile
        if (!canonical.isFile || canonical.parentFile != updatesDir || !canonical.name.endsWith(".apk")) {
            return@runCatching false
        }
        if (!verifyApkSignature(canonical)) return@runCatching false
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", canonical)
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

    /** Installed updates must carry the same package id and signing certificate as this app. */
    private fun verifyApkSignature(file: File): Boolean = runCatching {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: return@runCatching false
        if (archive.packageName != context.packageName) return@runCatching false
        val current = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        val incoming = if (Build.VERSION.SDK_INT >= 28) {
            archive.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            archive.signatures
        }
        val installedDigests = current.orEmpty().map { sha256(it.toByteArray()) }.toSet()
        val archiveDigests = incoming.orEmpty().map { sha256(it.toByteArray()) }.toSet()
        installedDigests.isNotEmpty() && archiveDigests.isNotEmpty() && archiveDigests.all { it in installedDigests }
    }.getOrDefault(false)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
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
        const val DEFAULT_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private const val APK_NAME = "FreePlayer-Android.apk"
        internal const val TV_APK_NAME = "FreePlayer-Android-TV.apk"
        private const val APK_SHA_NAME = "apk-sha256.txt"
        private const val ATTEMPT_TIMEOUT_MS = 5L * 60L * 1000L
        private const val TV_SHA_NAME = "tv-apk-sha256.txt"
    }
}

private const val MAX_APK_BYTES = 512L * 1024 * 1024
