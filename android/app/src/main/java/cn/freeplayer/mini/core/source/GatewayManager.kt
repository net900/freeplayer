package cn.freeplayer.mini.core.source

import android.content.Context
import android.os.Build
import android.util.Log
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed class GatewayState {
    data object Idle : GatewayState()
    data object Unsupported : GatewayState()
    data object Checking : GatewayState()
    data class Downloading(val received: Long, val total: Long, val version: String) : GatewayState()
    data object Installing : GatewayState()
    data object Starting : GatewayState()
    data class Ready(val baseUrl: String, val version: String) : GatewayState()
    data class Failed(val message: String) : GatewayState()
}

/**
 * Android-only Hongguo gateway lifecycle, following docs/android-gateway-download.md:
 * manifest -> sha256+size verified download -> chmod 700 -> matching system linker
 * (linker64 for arm64, linker for armeabi-v7a) -> port file -> /v1/meta. Every
 * failure falls back to the previously installed binary.
 */
class GatewayManager(
    private val context: Context,
    http: OkHttpClient,
    private val clientId: String,
    private val manifestEndpoint: String = BuildConfig.GATEWAY_MANIFEST_URL,
    private val scope: CoroutineScope,
    private val onCoreUpdated: (() -> Unit)? = null,
) {
    private val http = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val _state = MutableStateFlow<GatewayState>(GatewayState.Idle)
    val state: StateFlow<GatewayState> = _state.asStateFlow()
    private val mutex = Mutex()
    private val dir = File(context.filesDir, "gateway")
    private val currentFile = File(dir, "current.json")
    private val addrFile = File(dir, "gateway.addr")
    private val pidFile = File(dir, "gateway.pid")
    private val runningFile = File(dir, "running.json")
    private val logFile = File(dir, "gateway.log")

    /**
     * The app itself has no native libraries, so the process primary ABI is
     * what matters. The publisher serves both a real arm64 PIE and a real
     * armeabi-v7a PIE; each must be launched by its matching linker. An x86
     * emulator/device has no gateway artifact.
     */
    private val target: GatewayTarget?
        get() = gatewayTarget(
            primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            hasLinker64 = File("/system/bin/linker64").exists(),
            hasLinker = File("/system/bin/linker").exists(),
        )

    private val permissionLock = Any()
    @Volatile private var permission: Long? = null
    private var nextPermission = 0L
    private var inFlight: Call? = null
    private var child: Process? = null // accessed under mutex
    private var lastUpdateCheckMs: Long = 0L // accessed under mutex

    internal fun isAuthorized(): Boolean = permission != null

    internal fun authorize() = synchronized(permissionLock) {
        if (permission == null) permission = ++nextPermission
    }

    internal fun revoke() = synchronized(permissionLock) {
        permission = null
        inFlight?.cancel()
    }

    private fun requirePermission(token: Long) {
        if (permission != token) throw CancellationException("Hongguo core access revoked")
    }

    private suspend fun <T> gatewayCall(
        token: Long,
        request: Request,
        client: OkHttpClient = http,
        consume: (Response) -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        val call = client.newCall(request)
        synchronized(permissionLock) {
            requirePermission(token)
            inFlight = call
        }
        try {
            return call.execute().use(consume)
        } finally {
            synchronized(permissionLock) {
                if (inFlight === call) inFlight = null
            }
        }
    }

    fun isSupported(): Boolean = target != null

    fun currentVersion(): String = installed()?.version.orEmpty()

    suspend fun ensure(): Result<String> {
        val token = permission ?: return Result.failure(SourceException("请先在内容源中选择红果短剧"))
        return withContext(Dispatchers.IO) { mutex.withLock { ensureLocked(token) } }
    }

    private suspend fun ensureLocked(token: Long): Result<String> = run {
        requirePermission(token)
        val currentReady = state.value as? GatewayState.Ready
        if (currentReady != null && metaAlive(token, currentReady.baseUrl)) {
            // A child process reused from a previous app session used to skip
            // the update check entirely. Check at most once per process/6 h.
            installed()?.let { scheduleUpdateCheck(it, token) }
            return@run Result.success(currentReady.baseUrl)
        }
        if (currentReady != null) {
            // The child died or its port was reclaimed; restart below.
            _state.value = GatewayState.Idle
        }
        if (!isSupported()) {
            _state.value = GatewayState.Unsupported
            return@run Result.failure(
                SourceException("当前设备不支持红果本地核心（需 arm64-v8a 或 armeabi-v7a）", kind = SourceException.Kind.GATEWAY)
            )
        }
        check(ownsDirectory()) { "红果核心目录无效" }
        dir.mkdirs()
        val installed = installed()
        // A gateway child started by a previous app process may still be
        // serving. Reusing it avoids a 5-10 s cold start on every launch.
        val reusable = reusableAddress(token)
        if (reusable != null) {
            _state.value = GatewayState.Ready(reusable, installed?.version ?: "cached")
            installed?.let { scheduleUpdateCheck(it, token) }
            return@run Result.success(reusable)
        }
        killStale()
        var fastLaunchFailed = false
        if (installed != null) {
            val started = launch(installed, token)
            if (started != null) {
                _state.value = GatewayState.Ready(started, installed.version)
                scheduleUpdateCheck(installed, token)
                return@run Result.success(started)
            }
            fastLaunchFailed = true
        }
        _state.value = GatewayState.Checking
        val manifest = runCatching { checkManifest(token) }.getOrNull()
        requirePermission(token)
        if (manifest == null) {
            val message = "无法获取红果核心，请检查网络后重试"
            _state.value = GatewayState.Failed(message)
            return@run Result.failure(
                SourceException(message, kind = SourceException.Kind.GATEWAY)
            )
        }
        val binary = if (installed != null && installed.sha256 == manifest.sha256) {
            installed
        } else {
            runCatching { download(manifest, installed, token = token) }.getOrElse {
                if (it is CancellationException) throw it
                installed
            }
        }
        if (binary == null) {
            val message = "无法获取红果核心，请检查网络后重试"
            _state.value = GatewayState.Failed(message)
            return@run Result.failure(
                SourceException(message, kind = SourceException.Kind.GATEWAY)
            )
        }
        if (fastLaunchFailed && binary.sha256 == installed?.sha256) {
            val log = tailLog()
            val message = if (log.isBlank()) "红果核心启动超时" else "红果核心启动失败：$log"
            _state.value = GatewayState.Failed(message)
            return@run Result.failure(
                SourceException(message, kind = SourceException.Kind.GATEWAY)
            )
        }
        val started = launch(binary, token)
        if (started != null) {
            _state.value = GatewayState.Ready(started, binary.version)
            scheduleUpdateCheck(binary, token)
            return@run Result.success(started)
        }
        // Fall back to an older installed binary if the fresh one did not start.
        if (installed != null && installed.path != binary.path) {
            val fallback = launch(installed, token)
            if (fallback != null) {
                _state.value = GatewayState.Ready(fallback, installed.version)
                return@run Result.success(fallback)
            }
        }
        val log = tailLog()
        val message = if (log.isBlank()) "红果核心启动超时" else "红果核心启动失败：$log"
        _state.value = GatewayState.Failed(message)
        return@run Result.failure(
            SourceException(message, kind = SourceException.Kind.GATEWAY)
        )
    }

    private suspend fun reusableAddress(token: Long): String? {
        val parsed = runCatching { JSONObject(addrFile.readText()) }.getOrNull() ?: return null
        val addr = parsed.optString("addr").orEmpty()
        if (!LOOPBACK_ADDRESS.matches(addr)) return null
        val base = "http://$addr"
        if (!metaAlive(token, base)) return null
        val installed = installed() ?: return null
        val runningSha = runCatching {
            JSONObject(runningFile.readText()).optString("sha256")
        }.getOrDefault("")
        if (runningSha.isNotEmpty() && runningSha != installed.sha256) return null
        return base
    }

    /**
     * Refresh the binary quietly after playback is already usable. The new
     * file is picked up on the next cold start; the running child is untouched.
     */
    private fun scheduleUpdateCheck(current: Installed, token: Long, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastUpdateCheckMs < 6 * 60 * 60 * 1000L) return
        lastUpdateCheckMs = now
        scope.launch(Dispatchers.IO) {
            if (!force) delay(3_000)
            try {
                mutex.withLock {
                    requirePermission(token)
                    val latest = installed() ?: return@withLock
                    if (latest.sha256 != current.sha256) return@withLock
                    val manifest = checkManifest(token) ?: return@withLock
                    if (manifest.sha256 == latest.sha256) return@withLock
                    download(manifest, latest, reportState = false, token = token)
                    synchronized(permissionLock) {
                        requirePermission(token)
                        if (cn.freeplayer.mini.core.player.PlaybackBridge.player?.isPlaying != true) {
                            onCoreUpdated?.invoke()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("FPGateway", "core update check failed", e)
            }
        }
    }

    suspend fun checkForUpdate(): Boolean = withContext(Dispatchers.IO) {
        val token = permission ?: return@withContext false
        mutex.withLock {
            if (permission != token) return@withLock false
            val current = installed() ?: return@withLock false
            scheduleUpdateCheck(current, token, force = true)
            true
        }
    }

    suspend fun retry(): Result<String> = ensure()

    internal suspend fun removeInstalled() = withContext(Dispatchers.IO) {
        revoke()
        mutex.withLock {
            lastUpdateCheckMs = 0L
            _state.value = GatewayState.Idle
            if (!dir.exists()) return@withLock
            check(ownsDirectory()) { "红果核心目录无效" }
            killStale()
            val files = checkNotNull(dir.listFiles()) { "无法读取红果核心目录" }
            files.filter { isGatewayCacheArtifact(it.name) }.forEach { file ->
                // Unlink only known directly owned artifacts, never traverse -data-dir.
                check(!file.isDirectory && (file.delete() || !file.exists())) {
                    "无法删除红果核心缓存 ${file.name}"
                }
            }
        }
    }

    // ---------------------------------------------------------------- manifest

    private suspend fun checkManifest(token: Long): Manifest? = withContext(Dispatchers.IO) {
        val platform = target?.platform
            ?: throw SourceException("当前 ABI 没有红果核心产物", kind = SourceException.Kind.GATEWAY)
        val url = manifestEndpoint.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("platform", platform)
            ?.build()
            ?: throw SourceException("清单地址无效", kind = SourceException.Kind.GATEWAY)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        try {
            gatewayCall(token, request) { response ->
                if (!response.isSuccessful) {
                    throw SourceException("HTTP ${response.code}", kind = SourceException.Kind.GATEWAY)
                }
                val body = response.body ?: throw SourceException("清单为空", kind = SourceException.Kind.GATEWAY)
                val length = body.contentLength()
                if (length > 64 * 1024) throw SourceException("清单过大", kind = SourceException.Kind.GATEWAY)
                val text = body.string()
                val root = JSONObject(text)
                val data = if (root.optInt("code", 0) != 0) {
                    throw SourceException(root.optString("message", "清单错误"), kind = SourceException.Kind.GATEWAY)
                } else {
                    root.optJSONObject("data") ?: root
                }
                val sha = data.optString("sha256").lowercase()
                val size = data.optLong("size", 0)
                val fileUrl = data.optString("url")
                if (!SHA256.matches(sha) || size <= 0 || fileUrl.isEmpty()) {
                    throw SourceException("清单字段不完整", kind = SourceException.Kind.GATEWAY)
                }
                Manifest(
                    version = data.optString("version", "unknown"),
                    // The official manifest still advertises HTTP. Both ABI artifacts
                    // are available on the publisher's HTTPS endpoint with the same digest.
                    url = fileUrl.replaceFirst("http://free-hg.8a5.cn/", "https://free-hg.8a5.cn/"),
                    mirror = data.optString("mirror"),
                    sha256 = sha,
                    size = size,
                )
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: IOException) {
            throw SourceException(e.message ?: "清单请求失败", kind = SourceException.Kind.GATEWAY, cause = e)
        }
    }

    // ---------------------------------------------------------------- download

    private suspend fun download(
        manifest: Manifest,
        previous: Installed?,
        reportState: Boolean = true,
        token: Long,
    ): Installed? = withContext(Dispatchers.IO) {
            requirePermission(token)
            val name = "gateway-${manifest.sha256.take(12)}"
            val target = File(dir, name)
            val part = File(dir, "$name.part")
            if (part.exists()) part.delete()
            if (reportState) _state.value = GatewayState.Downloading(0, manifest.size, manifest.version)
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            var lastReport = 0L
            val sources = listOfNotNull(manifest.url, manifest.mirror.takeIf { it.isNotEmpty() })
            var lastError: String? = null
            for ((index, sourceUrl) in sources.withIndex()) {
                received = 0
                digest.reset()
                part.delete()
                try {
                    val request = Request.Builder()
                        .url(sourceUrl)
                        .header("Accept", "application/octet-stream")
                        .get()
                        .build()
                    gatewayCall(token, request) { response ->
                        if (!response.isSuccessful) {
                            throw SourceException("HTTP ${response.code}", kind = SourceException.Kind.GATEWAY)
                        }
                        val body = response.body ?: throw SourceException("下载为空", kind = SourceException.Kind.GATEWAY)
                        val expected = body.contentLength()
                        if (expected > 0 && expected != manifest.size) {
                            throw SourceException("下载长度与清单不一致", kind = SourceException.Kind.GATEWAY)
                        }
                        FileOutputStream(part).use { output ->
                            body.byteStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    requirePermission(token)
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    digest.update(buffer, 0, read)
                                    received += read
                                    if (received > manifest.size) {
                                        throw SourceException("下载长度超过清单", kind = SourceException.Kind.GATEWAY)
                                    }
                                    val now = System.currentTimeMillis()
                                    if (now - lastReport > 200) {
                                        lastReport = now
                                        if (reportState) {
                                            _state.value = GatewayState.Downloading(received, manifest.size, manifest.version)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (received != manifest.size) {
                        throw SourceException("下载长度不一致", kind = SourceException.Kind.GATEWAY)
                    }
                    val actual = digest.digest().joinToString("") { byte ->
                        (byte.toInt() and 0xff).toString(16).padStart(2, '0')
                    }
                    if (actual != manifest.sha256) {
                        throw SourceException("SHA-256 校验失败", kind = SourceException.Kind.GATEWAY)
                    }
                    currentCoroutineContext().ensureActive()
                    requirePermission(token)
                    if (reportState) _state.value = GatewayState.Installing
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        throw SourceException("无法写入核心文件", kind = SourceException.Kind.GATEWAY)
                    }
                    chmod(target)
                    if (reportState) {
                        _state.value = GatewayState.Downloading(manifest.size, manifest.size, manifest.version)
                    }
                    val descriptor = JSONObject().apply {
                        put("version", manifest.version)
                        put("sha256", manifest.sha256)
                        put("size", manifest.size)
                        put("file", target.name)
                    }
                    currentFile.writeText(descriptor.toString())
                    deleteOldBinaries(keep = setOfNotNull(target.name, previous?.path?.name))
                    return@withContext Installed(manifest.version, manifest.sha256, manifest.size, target)
                } catch (e: Exception) {
                    lastError = e.message ?: "下载失败"
                    part.delete()
                    currentCoroutineContext().ensureActive()
                    requirePermission(token)
                    if (index == sources.lastIndex) {
                        throw SourceException(lastError ?: "下载失败", kind = SourceException.Kind.GATEWAY, cause = e)
                    }
                }
            }
            throw SourceException(lastError ?: "下载失败", kind = SourceException.Kind.GATEWAY)
        }

    private fun chmod(file: File) {
        file.setExecutable(true, true)
    }

    private fun deleteOldBinaries(keep: Set<String>) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            val name = file.name
            if (name in keep || name == "gateway.addr" || name == "gateway.log" || name == "gateway.pid" || name == "current.json") {
                continue
            }
            if (name.startsWith("gateway-")) runCatching { file.delete() }
        }
    }

    // ---------------------------------------------------------------- launch

    private suspend fun launch(binary: Installed, token: Long): String? = withContext(Dispatchers.IO) {
        requirePermission(token)
        _state.value = GatewayState.Starting
        runCatching { addrFile.delete() }
        runCatching { pidFile.delete() }
        rotateLog()
        val linker = target?.linker
        if (linker == null) {
            appendLog("no supported linker for gateway")
            return@withContext null
        }
        val process = try {
            val started = ProcessBuilder(
                linker,
                binary.path.absolutePath,
                "-data-dir", dir.absolutePath,
                "-addr", "127.0.0.1:0",
                "-port-file", addrFile.absolutePath,
            ).directory(dir)
                .redirectErrorStream(true)
                .start()
            // Open before releasing the gateway mutex: an unscheduled log thread
            // must not recreate the log after uninstall has already unlinked it.
            val output = runCatching { FileOutputStream(logFile, true) }.getOrNull()
            Thread {
                runCatching {
                    started.inputStream.use { input ->
                        if (output != null) output.use { input.copyTo(it) }
                        else input.copyTo(discardOutput)
                    }
                }
            }.apply { isDaemon = true; name = "fp-gateway-log" }.start()
            started
        } catch (e: Exception) {
            appendLog("launch failed: ${e.message}")
            return@withContext null
        }
        child = process
        var running = false
        try {
        val deadline = System.currentTimeMillis() + 60_000
        var address: String? = null
        var gatewayPid = 0
        while (System.currentTimeMillis() < deadline) {
            requirePermission(token)
            if (addrFile.exists()) {
                val parsed = runCatching { JSONObject(addrFile.readText()) }.getOrNull()
                val addr = parsed?.optString("addr").orEmpty()
                if (LOOPBACK_ADDRESS.matches(addr)) {
                    address = addr
                    gatewayPid = parsed?.optInt("pid", 0) ?: 0
                    break
                }
            }
            if (!processAlive(process)) {
                appendLog("gateway exited")
                return@withContext null
            }
            delay(100)
        }
        if (address == null) {
            appendLog("port file timeout")
            runCatching { process.destroy() }
            return@withContext null
        }
        runCatching {
            pidFile.writeText(JSONObject().put("pid", gatewayPid).put("addr", address).toString())
        }
        val base = "http://$address"
        val ready = pollMeta(token, base)
        if (!ready) {
            appendLog("meta check failed at $base")
            runCatching { process.destroy() }
            return@withContext null
        }
        runCatching {
            runningFile.writeText(
                JSONObject().put("sha256", binary.sha256).put("version", binary.version).toString()
            )
        }
        requirePermission(token)
        running = true
        base
        } finally {
            if (!running) terminateChild(process)
        }
    }

    private fun processAlive(process: Process): Boolean = try {
        process.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    private suspend fun metaAlive(token: Long, base: String): Boolean = try {
        gatewayCall(
            token,
            Request.Builder().url("$base/v1/meta").header("X-Client-Id", "bootstrap").get().build(),
            http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build(),
        ) { it.isSuccessful }
    } catch (_: IOException) {
        requirePermission(token)
        false
    }

    private suspend fun pollMeta(token: Long, base: String): Boolean {
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            if (metaAlive(token, base)) return true
            delay(200)
        }
        return false
    }

    // ---------------------------------------------------------------- state helpers

    private fun installed(): Installed? {
        if (!ownsDirectory() || !currentFile.exists()) return null
        val json = runCatching { JSONObject(currentFile.readText()) }.getOrNull() ?: return null
        val name = json.optString("file")
        val size = json.optLong("size")
        val sha = json.optString("sha256")
        val file = File(dir, name)
        if (!BINARY_NAME.matches(name) || !SHA256.matches(sha) ||
            runCatching { file.canonicalFile != file.absoluteFile }.getOrDefault(true) ||
            !file.isFile || file.length() != size) return null
        return Installed(json.optString("version", "unknown"), sha, size, file)
    }

    private fun ownsDirectory(): Boolean = runCatching {
        dir.canonicalFile == File(context.filesDir.canonicalFile, "gateway")
    }.getOrDefault(false)

    private fun terminateChild(process: Process) {
        runCatching { process.destroy() }
        if (Build.VERSION.SDK_INT >= 26 && processAlive(process)) runCatching { process.destroyForcibly() }
    }

    private fun killStale() {
        child?.let(::terminateChild)
        child = null
        val pid = sequenceOf(pidFile, addrFile).mapNotNull { file ->
            runCatching { JSONObject(file.readText()).optInt("pid", 0).takeIf { it > 0 } }.getOrNull()
        }.firstOrNull()
        // A persisted PID may have been recycled; only signal our gateway command.
        fun ownsPid(id: Int): Boolean = runCatching {
            File("/proc/$id/cmdline").readText().split('\u0000').any { arg ->
                val file = File(arg)
                file.parentFile == dir.absoluteFile && BINARY_NAME.matches(file.name)
            }
        }.getOrDefault(false)
        if (pid != null && ownsPid(pid)) {
            runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGTERM) }
            Thread.sleep(150)
            if (ownsPid(pid)) runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) }
        }
        runCatching { pidFile.delete() }
        runCatching { addrFile.delete() }
        runCatching { runningFile.delete() }
    }

    private fun rotateLog() {
        runCatching {
            if (logFile.exists() && logFile.length() > 2 * 1024 * 1024) {
                val old = File(dir, "gateway.log.1")
                if (old.exists()) old.delete()
                logFile.renameTo(old)
            }
        }
    }

    private fun appendLog(line: String) {
        runCatching { logFile.appendText(line + "\n") }
    }

    private fun tailLog(): String = runCatching {
        if (!logFile.exists()) ""
        else logFile.readLines().takeLast(6).joinToString(" | ").take(300)
    }.getOrDefault("")

    internal companion object {
        private val BINARY_NAME = Regex("gateway-[a-f0-9]{12}")
        private val SHA256 = Regex("[a-f0-9]{64}")
        private val LOOPBACK_ADDRESS = Regex("""127\.0\.0\.1:[0-9]{1,5}""")
        private val discardOutput = object : java.io.OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        }
        private val artifactNames = setOf("current.json", "running.json", "gateway.addr", "gateway.addr.tmp",
            "gateway.pid", "gateway.log", "gateway.log.1")

        internal fun isGatewayCacheArtifact(name: String): Boolean =
            name in artifactNames || BINARY_NAME.matches(name.removeSuffix(".part"))
    }

    data class Manifest(val version: String, val url: String, val mirror: String, val sha256: String, val size: Long)
    data class Installed(val version: String, val sha256: String, val size: Long, val path: File)
}