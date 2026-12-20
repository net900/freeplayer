package cn.freeplayer.mini.core.source

import android.content.Context
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.net.ProtocolClient
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

sealed class SourceStatus {
    data object Idle : SourceStatus()
    data object Loading : SourceStatus()
    data object Ready : SourceStatus()
    data class Error(val message: String, val unsupported: Boolean = false) : SourceStatus()
}

/** A gateway/local script whose remote copy differs from the installed copy. */
data class SourceUpdate(val record: SourceRecord, val sha256: String)

data class RecommendedSource(
    val id: String,
    val kind: String,
    val name: String,
    val url: String,
    val packageUrl: String,
    val packageSha256: String,
    val packageVersion: String,
    val summary: String,
    val description: String,
)

/**
 * Owns the installed source list and the one active adapter. All UI reads the
 * active adapter's capabilities and UI manifest from here; switching a source
 * is the only way the rest of the app changes content.
 */
class SourceRegistry(
    private val context: Context,
    private val http: OkHttpClient,
    private val store: SourceStore,
    private val settings: SettingsStore,
    private val gateway: GatewayManager,
    private val scope: CoroutineScope,
    localJsV2Plugins: Map<String, LocalJsV2Plugin> = emptyMap(),
    private val onSourceRemoved: (String) -> Unit = {},
) {
    private val localJsV2Plugins = localJsV2Plugins.toMap()
    private val _sources = MutableStateFlow<List<SourceRecord>>(emptyList())
    val sources: StateFlow<List<SourceRecord>> = _sources.asStateFlow()

    private val _active = MutableStateFlow<SourceAdapter?>(null)
    val active: StateFlow<SourceAdapter?> = _active.asStateFlow()

    private val _activeRecord = MutableStateFlow<SourceRecord?>(null)
    val activeRecord: StateFlow<SourceRecord?> = _activeRecord.asStateFlow()

    private val _status = MutableStateFlow<SourceStatus>(SourceStatus.Idle)
    val status: StateFlow<SourceStatus> = _status.asStateFlow()

    /** Last switch failure, even when the previous working adapter was kept. */
    private val _switchError = MutableStateFlow<String?>(null)
    val switchError: StateFlow<String?> = _switchError.asStateFlow()

    private val _account = MutableStateFlow(AccountUser.GUEST)
    val account: StateFlow<AccountUser> = _account.asStateFlow()

    // A login screen belongs to one selection and one account lifetime.
    private val _loginEpoch = MutableStateFlow(0)
    val loginEpoch: StateFlow<Int> = _loginEpoch.asStateFlow()

    val gatewayState: StateFlow<GatewayState> = gateway.state

    private val selectMutex = Mutex()

    /**
     * Select generation, read from adapter callbacks that can run on any IO
     * thread. Persist operations take the same mutex before writing so a slow
     * upsert from the previous adapter cannot land after a newer select.
     */
    @Volatile
    private var generation = 0

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _builtins = MutableStateFlow<List<SourceRecord>>(emptyList())
    val builtins: StateFlow<List<SourceRecord>> = _builtins.asStateFlow()

    private val _pendingSourceUpdates = MutableStateFlow<List<SourceUpdate>>(emptyList())
    val pendingSourceUpdates: StateFlow<List<SourceUpdate>> = _pendingSourceUpdates.asStateFlow()
    private val pendingUpdateBytes = HashMap<String, ByteArray>()

    var needsStartupChoice: Boolean = false
        private set
    private var pendingId: String? = null // guarded by selectMutex

    suspend fun init() {
        try {
            store.seedBuiltins()
            refreshList()
            if (_builtins.value.any { it.isGateway && !it.enabled }) {
                // Resume cleanup if the previous process died after persisting removal.
                runCatching { gateway.removeInstalled() }
            }
            val prefs = settings.settings.value
            val target = startupSource(prefs.activeSourceId, prefs.sourceChosen, _sources.value)
            needsStartupChoice = target == null
            _initialized.value = true
            if (target != null) {
                selectInternal(target, persist = true, chosen = false,
                    startupGateway = prefs.sourceChosen && prefs.activeSourceId == target, expectedGeneration = 0)
                // Session-only fallback; don't supersede a later selection or an uninstall.
                if (target == "hongguo" && _status.value is SourceStatus.Error &&
                    _sources.value.any { it.builtin && it.id == "hongguo-v2" && it.isLocalJs } &&
                    "hongguo-v2" in localJsV2Plugins
                ) {
                    selectInternal("hongguo-v2", persist = false, chosen = false, expectedGeneration = 1)
                }
            }
        } finally {
            _initialized.value = true
        }
    }

    suspend fun select(id: String, persist: Boolean = true, chosen: Boolean = false) {
        initialized.first { it }
        selectInternal(id, persist, chosen)
    }

    private suspend fun selectInternal(
        id: String, persist: Boolean, chosen: Boolean, startupGateway: Boolean = false,
        expectedGeneration: Int? = null,
    ) = withContext(Dispatchers.IO) {
        val selection = selectMutex.withLock {
            if (expectedGeneration != null && expectedGeneration != generation) return@withContext
            var record = store.find(id) ?: return@withContext
            if (!record.enabled) {
                if (!chosen || !record.builtin) return@withContext
                // A canceled previous removal may still have files to clean. Do not reuse them.
                if (record.isGateway) gateway.removeInstalled()
                store.setInstalled(id, true)
                record = record.copy(enabled = true)
                refreshList()
            }
            if (record.isGateway) {
                if (chosen || startupGateway) gateway.authorize()
                else if (!gateway.isAuthorized()) return@withContext
            }
            val priorSettings = settings.settings.value
            val priorNeedsChoice = needsStartupChoice
            // Record only explicit user picks before any fallible network work.
            if (chosen) {
                settings.setChosenSource(id)
                needsStartupChoice = false
            }
            invalidateLogin()
            val previous = _active.value
            val previousAccount = _account.value
            val loginEpoch = _loginEpoch.value
            pendingId = id
            if (previous == null) _activeRecord.value = record
            _status.value = SourceStatus.Loading
            _switchError.value = null
            _account.value = AccountUser.GUEST
            Selection(
                record, ++generation, previous, previousAccount, loginEpoch,
                priorSettings.activeSourceId, priorSettings.sourceChosen, priorNeedsChoice,
            )
        }
        val record = selection.record
        val myGeneration = selection.generation
        val previous = selection.previous
        val previousAccount = selection.previousAccount
        val loginEpoch = selection.loginEpoch
        var adapter: SourceAdapter? = null
        try {
            val candidate = createAdapter(record, myGeneration)
                ?: throw SourceException("当前设备不支持红果本地核心（需 arm64-v8a 或 armeabi-v7a）",
                    kind = SourceException.Kind.UNSUPPORTED)
            adapter = candidate
            candidate.init().getOrThrow()
            // ProtocolSource.init already resolved /auth/me. Avoid a second blocking request.
            val account = candidate.account
            selectMutex.withLock {
                if (generation != myGeneration) return@withLock
                val current = store.find(id)?.takeIf { it.enabled } ?: return@withLock
                runCatching { previous?.close() }
                _active.value = candidate
                adapter = null // now owned by the registry
                _activeRecord.value = current
                _status.value = SourceStatus.Ready
                _switchError.value = null
                _account.value = account
                pendingId = null
                if (persist && !chosen) settings.update { it.copy(activeSourceId = id) }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                selectMutex.withLock {
                    if (generation == myGeneration) {
                        pendingId = null
                        _activeRecord.value = previous?.record ?: record
                        _status.value = if (previous == null) SourceStatus.Idle else SourceStatus.Ready
                        if (_loginEpoch.value == loginEpoch) _account.value = previousAccount
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            selectMutex.withLock {
                if (generation == myGeneration) {
                    pendingId = null
                    _switchError.value = friendly(e)
                    if (previous != null) {
                        // Keep the previously working source alive instead of
                        // dropping the user into an empty/error shell.
                        _active.value = previous
                        _activeRecord.value = previous.record
                        if (_loginEpoch.value == loginEpoch) _account.value = previousAccount
                        _status.value = SourceStatus.Ready
                    } else {
                        _active.value = null
                        _activeRecord.value = record
                        _account.value = AccountUser.GUEST
                        _status.value = SourceStatus.Error(friendly(e), unsupported = isUnsupported(e))
                    }
                    if (chosen) {
                        settings.update {
                            it.copy(
                                activeSourceId = selection.previousSourceId,
                                sourceChosen = selection.previousSourceChosen,
                            )
                        }
                        needsStartupChoice = selection.previousNeedsChoice
                    }
                }
            }
        } finally {
            runCatching { adapter?.close() }
        }
    }

    private data class Selection(
        val record: SourceRecord,
        val generation: Int,
        val previous: SourceAdapter?,
        val previousAccount: AccountUser,
        val loginEpoch: Int,
        val previousSourceId: String,
        val previousSourceChosen: Boolean,
        val previousNeedsChoice: Boolean,
    )

    private suspend fun createAdapter(record: SourceRecord, ownerGeneration: Int): SourceAdapter? {
        return when (record.kind) {
            SourceKind.GATEWAY -> {
                if (!gateway.isSupported()) return null
                val base = gateway.ensure().getOrElse { throw it }
                ProtocolSource(
                    record = record.copy(baseUrl = base),
                    http = http,
                    clientId = settings.settings.value.clientId,
                    onRecordChanged = { updated -> persistUpdated(updated, ownerGeneration) },
                )
            }
            SourceKind.PROTOCOL -> ProtocolSource(
                record = record,
                http = http,
                clientId = settings.settings.value.clientId,
                onRecordChanged = { updated -> persistUpdated(updated, ownerGeneration) },
            )
            SourceKind.LOCAL_JS -> createLocalJsAdapter(
                record = record,
                v2 = localJsV2Plugins[record.id],
                http = http,
                loadLegacy = { loadScript(record) },
                onRecordChanged = { updated -> persistUpdated(updated, ownerGeneration) },
            )
        }
    }

    private fun closeActive() {
        runCatching { _active.value?.close() }
        _active.value = null
    }

    suspend fun reloadActive() {
        val id = _activeRecord.value?.id ?: return
        select(id, persist = false)
    }

    fun isCurrentLogin(source: SourceAdapter, epoch: Int): Boolean =
        _active.value === source && _loginEpoch.value == epoch && _status.value == SourceStatus.Ready

    suspend fun refreshAccount() {
        val adapter = _active.value ?: return
        val epoch = _loginEpoch.value
        val user = try {
            adapter.accountInfo()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AccountUser.GUEST
        }
        if (isCurrentLogin(adapter, epoch)) _account.value = user
    }

    fun publishBrowserLogin(source: SourceAdapter, epoch: Int, user: AccountUser): Boolean {
        if (!isCurrentLogin(source, epoch) || !user.loggedIn) return false
        source.acceptBrowserSmsAccount(user)
        _account.value = user
        return true
    }

    private fun invalidateLogin() {
        while (true) {
            val epoch = _loginEpoch.value
            if (_loginEpoch.compareAndSet(epoch, epoch + 1)) return
        }
    }

    fun onLoggedOut() {
        invalidateLogin()
        _account.value = AccountUser.GUEST
    }

    suspend fun refreshList() {
        val records = store.all()
        _builtins.value = records.filter { it.builtin }
        _sources.value = records.filter { it.enabled }
    }

    suspend fun addProtocol(url: String): Result<SourceRecord> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim().trimEnd('/')
            if (trimmed.isEmpty()) throw SourceException("地址不能为空")
            val client = ProtocolClient(trimmed, settings.settings.value.clientId, http)
            val manifests = client.sources()
            val manifest = manifests.firstOrNull() ?: throw SourceException("该地址没有返回 SourceProtocol 源")
            val existing = store.find(manifest.id) != null
            val recordId = if (existing) "${manifest.id}_${System.currentTimeMillis() % 10000}" else manifest.id
            val record = SourceRecord(
                id = recordId,
                name = manifest.name.ifEmpty { manifest.id },
                kind = SourceKind.PROTOCOL,
                baseUrl = trimmed,
                builtin = false,
                order = (_sources.value.maxOfOrNull { it.order } ?: 1) + 1,
                manifestJson = manifest.raw?.toString().orEmpty(),
                packageVersion = manifest.version,
            )
            store.upsert(record)
            refreshList()
            record
        }
    }

    suspend fun addLocalJs(script: String, packageUrl: String = ""): Result<SourceRecord> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (script.length > 2 * 1024 * 1024) throw SourceException("JS 源过大")
                // V2 is not a legacy __FP_SOURCE script. Enabling it through the
                // host-bound built-in record keeps the origin/header policy and
                // avoids the Rhino "ReferenceError: __FP_SOURCE is not defined".
                if (isHongguoV2Script(script)) {
                    return@runCatching store.find("hongguo-v2")
                        ?: throw SourceException("内置红果 V2 源不存在，请重启应用")
                }
                val tempRecord = SourceRecord(
                    id = "temp_${System.currentTimeMillis()}",
                    name = "临时源",
                    kind = SourceKind.LOCAL_JS,
                )
                val probe = LocalJsSource(tempRecord, script, http) {}
                val meta = probe.manifest
                val metaId = meta?.id?.takeIf { it.isNotEmpty() } ?: throw SourceException("JS 缺少 id")
                probe.close()
                val existing = store.find(metaId) != null
                val recordId = if (existing) "${metaId}_${System.currentTimeMillis() % 10000}" else metaId
                val file = writeOwnedScript(script)
                val record = SourceRecord(
                    id = recordId,
                    name = meta.name.ifEmpty { metaId },
                    kind = SourceKind.LOCAL_JS,
                    jsPath = file.absolutePath,
                    packageUrl = packageUrl,
                    packageSha256 = sha256(script.toByteArray()),
                    packageVersion = meta.version,
                    builtin = false,
                    order = (_sources.value.maxOfOrNull { it.order } ?: 1) + 1,
                )
                store.upsert(record)
                refreshList()
                record
            }
        }

    suspend fun deleteSource(id: String): Result<Unit> = withContext(Dispatchers.IO + NonCancellable) {
        val result = runCatching {
            initialized.first { it }
            selectMutex.withLock {
                val record = store.find(id) ?: throw SourceException("源不存在")
                val prior = _active.value
                val selected = prior?.record?.id == id || _activeRecord.value?.id == id || pendingId == id
                val retained = prior?.takeIf { selected && it.record.id != id }
                val prefs = settings.settings.value
                // Commit the tombstone before file cleanup or changing the last selection.
                if (record.isGateway) gateway.revoke()
                if (record.builtin) store.setInstalled(id, false) else store.delete(id)
                if (selected) {
                    ++generation
                    invalidateLogin()
                    pendingId = null
                    _account.value = AccountUser.GUEST
                    if (retained == null) closeActive()
                    _activeRecord.value = retained?.record
                    _status.value = if (retained == null) SourceStatus.Idle else SourceStatus.Ready
                }
                refreshList()
                val fallback = _sources.value.filterNot { it.isGateway }.let { remaining ->
                    remaining.firstOrNull { it.id == retained?.record?.id || it.id == prefs.activeSourceId }
                        ?: remaining.firstOrNull { it.id == "jiguang" } ?: remaining.firstOrNull()
                }
                if (prefs.activeSourceId == id) settings.setChosenSource(retained?.record?.id ?: fallback?.id.orEmpty())
                val cleanup = runCatching {
                    if (record.isGateway) gateway.removeInstalled()
                    if (record.isLocalJs) removeOwnedScript(record)
                }
                runCatching { onSourceRemoved(record.id) }
                if (record.builtin && record.isLocalJs && cleanup.isSuccess) {
                    val cleared = if (record.id == "jiguang") {
                        record.copy(enabled = false, jsPath = "",
                            packageUrl = SourceStore.JIGUANG_URL, packageSha256 = SourceStore.JIGUANG_SHA,
                            packageVersion = SourceStore.JIGUANG_VERSION)
                    } else {
                        record.copy(enabled = false, jsPath = "", credentialJson = "")
                    }
                    store.upsert(cleared)
                    if (record.isGateway) runCatching { store.updateCredential(id, "") }
                    refreshList()
                }
                Removal(cleanup, fallback?.id?.takeIf { selected && retained == null }, retained != null, generation)
            }
        }
        result.fold(onSuccess = { removal ->
            // Do not make uninstall wait for a fallback's network initialization.
            removal.fallback?.let { target -> scope.launch {
                selectInternal(target, persist = false, chosen = false, expectedGeneration = removal.generation)
            } }
            if (removal.refreshAccount) scope.launch { refreshAccount() }
            removal.cleanup
        }, onFailure = { Result.failure(it) })
    }

    private data class Removal(
        val cleanup: Result<Unit>, val fallback: String?, val refreshAccount: Boolean, val generation: Int,
    )

    private suspend fun removeOwnedScript(record: SourceRecord) {
        if (record.jsPath.isEmpty()) return
        val dir = File(context.filesDir, "sources")
        val file = ownedSourceScript(dir, record.jsPath) ?: return
        if (store.all().any { it.id != record.id && ownedSourceScript(dir, it.jsPath) == file }) return
        check(!file.exists() || (file.isFile && file.delete())) { "无法删除本地源脚本" }
    }

    private fun writeOwnedScript(script: String): File {
        val dir = File(context.filesDir, "sources")
        check(dir.canonicalFile == File(context.filesDir.canonicalFile, "sources")) { "本地源目录无效" }
        dir.mkdirs()
        return File.createTempFile("source-", ".js", dir).apply { writeText(script) }
    }

    suspend fun installRecommended(source: RecommendedSource, updateOnly: SourceRecord? = null): Result<SourceRecord> =
        withContext(Dispatchers.IO) {
            runCatching {
                val builtinId = builtinRecommendedId(source)
                if (builtinId != null && updateOnly == null) {
                    return@runCatching store.find(builtinId) ?: throw SourceException("源不存在")
                }
                when (source.kind) {
                    "local-js" -> {
                        if (source.packageUrl.isEmpty()) throw SourceException("推荐源没有下载地址")
                        val bytes = download(source.packageUrl)
                        val actual = sha256(bytes)
                        if (source.packageSha256.isNotEmpty() && !actual.equals(source.packageSha256, ignoreCase = true)) {
                            throw SourceException("源包 SHA-256 校验失败")
                        }
                        val script = String(bytes, Charsets.UTF_8)
                        if (isHongguoV2Script(script) || updateOnly?.id == "hongguo-v2") {
                            val target = updateOnly ?: store.find("hongguo-v2")
                                ?: throw SourceException("红果 V2 源不存在")
                            validateLocalScript(target, script)
                            return@runCatching replaceLocalScript(target.id, script, actual, source.packageUrl)
                        }
                        val probeRecord = SourceRecord(id = "probe", name = source.name, kind = SourceKind.LOCAL_JS)
                        val probe = LocalJsSource(probeRecord, script, http) {}
                        val meta = try { probe.manifest } finally { probe.close() }
                            ?: throw SourceException("JS 缺少清单")
                        val metaId = meta.id.takeIf { it.isNotBlank() } ?: throw SourceException("JS 缺少 id")
                        selectMutex.withLock {
                            val existing = if (updateOnly != null) {
                                store.find(updateOnly.id)?.takeIf { it.enabled && it == updateOnly }
                                    ?: throw SourceException("该源已被卸载或更新")
                            } else null
                            val candidate = source.id.ifBlank { metaId }
                            val recordId = existing?.id ?: uniqueSourceId(candidate)
                            val file = writeOwnedScript(script)
                            val record = (existing ?: SourceRecord(
                                id = recordId,
                                name = source.name,
                                kind = SourceKind.LOCAL_JS,
                                order = (_sources.value.maxOfOrNull { it.order } ?: 1) + 1,
                            )).copy(
                                name = source.name.ifBlank { meta.name.ifBlank { metaId } },
                                jsPath = file.absolutePath,
                                packageUrl = source.packageUrl,
                                packageSha256 = actual,
                                packageVersion = source.packageVersion.ifBlank { meta.version },
                            )
                            store.upsert(record)
                            if (existing != null) runCatching { removeOwnedScript(existing) }
                            refreshList()
                            record
                        }
                    }
                    "online" -> {
                        if (source.url.isEmpty()) throw SourceException("推荐源没有地址")
                        addProtocol(source.url).getOrThrow()
                    }
                    else -> throw SourceException("未知的源类型 ${source.kind}")
                }
            }
        }

    private fun currentScriptSha(record: SourceRecord): String {
        val file = ownedSourceScript(File(context.filesDir, "sources"), record.jsPath)
        if (file?.isFile == true) {
            runCatching { return sha256(file.readBytes()) }
        }
        return record.packageSha256.lowercase()
    }

    private suspend fun validateLocalScript(record: SourceRecord, script: String) {
        if (isHongguoV2Script(script)) {
            val plugin = localJsV2Plugins[record.id] ?: localJsV2Plugins["hongguo-v2"]
                ?: throw SourceException("红果 V2 不可用")
            val probe = LocalJsV2Source(record, plugin, loadScript = { script })
            try {
                probe.init().getOrThrow()
                if (!probe.capabilities.containsAll(LocalJsV2Source.V2_CAPABILITIES) ||
                    !probe.uiManifest.homeTabs.map { it.channel }.containsAll(listOf("", "live", "comic"))
                ) throw SourceException("红果 V2 更新缺少现有功能，保留当前版本")
            } finally {
                probe.close()
            }
        } else if (script.contains("__FP_SOURCE_V2")) {
            val plugin = localJsV2Plugins[record.id] ?: throw SourceException("该 V2 源不可用")
            val probe = LocalJsV2Source(record, plugin, loadScript = { script })
            try {
                probe.init().getOrThrow()
            } finally {
                probe.close()
            }
        } else {
            val probe = LocalJsSource(record, script, http) {}
            try {
                probe.manifest ?: throw SourceException("JS 缺少清单")
            } finally {
                probe.close()
            }
        }
    }

    private suspend fun replaceLocalScript(
        recordId: String,
        script: String,
        sha: String,
        packageUrl: String,
    ): SourceRecord = selectMutex.withLock {
        val existing = store.find(recordId)?.takeIf { it.enabled }
            ?: throw SourceException("该源已被卸载")
        val file = writeOwnedScript(script)
        val updated = existing.copy(
            jsPath = file.absolutePath,
            packageUrl = existing.packageUrl.ifBlank { packageUrl },
            packageSha256 = sha,
        )
        store.upsert(updated)
        runCatching { removeOwnedScript(existing) }
        refreshList()
        updated
    }

    /** Downloads, validates and replaces one installed local JS gateway. */
    suspend fun updateLocalJsSource(record: SourceRecord): Boolean = withContext(Dispatchers.IO) {
        if (record.kind != SourceKind.LOCAL_JS) throw SourceException("只有本地 JS 源支持脚本更新")
        if (record.packageUrl.isBlank()) throw SourceException("此源没有脚本地址，无法在线更新")
        val bytes = download(record.packageUrl)
        val sha = sha256(bytes)
        if (sha.equals(currentScriptSha(record), true)) return@withContext false
        val script = String(bytes, Charsets.UTF_8)
        validateLocalScript(record, script)
        replaceLocalScript(record.id, script, sha, record.packageUrl)
        true
    }

    /**
     * Startup background pass for every installed local-JS gateway: compares
     * the deployed script with the installed copy and exposes pending updates
     * for the UI to confirm before replacing and reloading anything.
     */
    suspend fun checkInstalledSourceUpdates(): List<SourceUpdate> = withContext(Dispatchers.IO) {
        val records = store.all().filter {
            it.enabled && it.kind == SourceKind.LOCAL_JS && it.packageUrl.isNotBlank()
        }
        val found = ArrayList<SourceUpdate>()
        val bytesById = HashMap<String, ByteArray>()
        for (record in records) {
            val bytes = runCatching { download(record.packageUrl) }.getOrNull() ?: continue
            val script = String(bytes, Charsets.UTF_8)
            if (!isHongguoV2Script(script) && !script.contains("__FP_SOURCE")) continue
            val sha = sha256(bytes)
            val current = currentScriptSha(record)
            if (current.isNotBlank() && sha.equals(current, true)) continue
            if (current.isBlank()) continue
            found.add(SourceUpdate(record, sha))
            bytesById[record.id] = bytes
        }
        synchronized(pendingUpdateBytes) {
            pendingUpdateBytes.clear()
            pendingUpdateBytes.putAll(bytesById)
        }
        _pendingSourceUpdates.value = found
        found
    }

    /** Applies confirmed gateway updates and reloads the active gateway. */
    suspend fun applyPendingSourceUpdates(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val updates = _pendingSourceUpdates.value
            if (updates.isEmpty()) return@runCatching 0
            val appliedIds = HashSet<String>()
            var applied = 0
            for (update in updates) {
                val bytes = synchronized(pendingUpdateBytes) { pendingUpdateBytes[update.record.id] }
                    ?: continue
                val script = String(bytes, Charsets.UTF_8)
                validateLocalScript(update.record, script)
                replaceLocalScript(update.record.id, script, update.sha256, update.record.packageUrl)
                appliedIds.add(update.record.id)
                applied++
            }
            _pendingSourceUpdates.value = emptyList()
            synchronized(pendingUpdateBytes) { pendingUpdateBytes.clear() }
            val activeId = _activeRecord.value?.id
            if (activeId != null && activeId in appliedIds) {
                select(activeId, persist = false)
            }
            applied
        }
    }

    private suspend fun uniqueSourceId(candidate: String): String =
        if (store.find(candidate) == null) candidate else "${candidate}_${java.util.UUID.randomUUID()}"

    private var recommendedCache: List<RecommendedSource> = emptyList()
    private var recommendedAtMs: Long = 0L

    suspend fun fetchRecommended(force: Boolean = false): Result<List<RecommendedSource>> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && recommendedCache.isNotEmpty() && now - recommendedAtMs < 12 * 60 * 60 * 1000L) {
            return@withContext Result.success(recommendedCache)
        }
        runCatching {
            val request = Request.Builder()
                .url(BuildConfig.RECOMMENDED_SOURCES_URL)
                .header("Accept", "application/json")
                .get()
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw SourceException("HTTP ${response.code}")
                val text = response.body?.string().orEmpty()
                val root = JSONObject(text)
                val array = root.optJSONArray("sources") ?: root.optJSONObject("data")?.optJSONArray("sources")
                    ?: throw SourceException("推荐源格式不正确")
                val out = ArrayList<RecommendedSource>()
                for (i in 0 until array.length()) {
                    val row = array.optJSONObject(i) ?: continue
                    out.add(
                        RecommendedSource(
                            id = row.optString("id"),
                            kind = row.optString("kind"),
                            name = row.optString("name"),
                            url = row.optString("url"),
                            packageUrl = row.optString("package_url"),
                            packageSha256 = row.optString("package_sha256"),
                            packageVersion = row.optString("package_version"),
                            summary = row.optString("summary"),
                            description = row.optString("description"),
                        )
                    )
                }
                out
            }
        }.onSuccess {
            recommendedCache = it
            recommendedAtMs = now
        }
    }

    /**
     * Explicit source-manifest refresh for the active protocol source. Startup
     * uses the cached manifest; this is the only path that hits /v1/sources
     * again, and only when the user taps "check update".
     */
    suspend fun refreshManifest(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        val adapter = _active.value?.takeIf { it.record.id == id }
            ?: return@withContext Result.failure(
                SourceException("请先切换到该源后再检测更新"),
            )
        when (adapter) {
            is ProtocolSource -> adapter.refreshManifest()
            else -> Result.success(Unit)
        }
    }

    suspend fun checkJsUpdate(record: SourceRecord): Boolean = withContext(Dispatchers.IO) {
        if (record.kind != SourceKind.LOCAL_JS || record.packageUrl.isEmpty()) return@withContext false
        runCatching {
            val bytes = download(record.packageUrl)
            val hash = sha256(bytes)
            !hash.equals(currentScriptSha(record), true)
        }.getOrDefault(false)
    }

    private suspend fun loadScript(record: SourceRecord): String = withContext(Dispatchers.IO) {
        record.jsPath.takeIf { it.isNotEmpty() }?.let { path ->
            val file = File(path)
            if (file.exists()) return@withContext file.readText()
        }
        if (record.jsAsset.isNotEmpty()) {
            return@withContext context.assets.open(record.jsAsset).bufferedReader().use { it.readText() }
        }
        throw SourceException("本地 JS 源文件缺失")
    }

    private fun persistUpdated(updated: SourceRecord, ownerGeneration: Int) {
        scope.launch(Dispatchers.IO) {
            // Taking selectMutex serializes this write with the ++generation in
            // select(): once a newer select has started, this stale adapter can
            // no longer overwrite that source's record.
            selectMutex.withLock {
                if (ownerGeneration != generation) return@withLock
                store.upsert(updated)
                refreshList()
                if (_active.value?.record?.id == updated.id) {
                    _activeRecord.value = updated
                }
            }
        }
    }

    private fun friendly(error: Throwable): String = when (error) {
        is SourceException -> error.message
        else -> error.message ?: "内容源初始化失败"
    }

    private fun isUnsupported(error: Throwable): Boolean =
        error is SourceException && error.kind == SourceException.Kind.UNSUPPORTED

    private fun download(url: String): ByteArray {
        val request = Request.Builder().url(url).header("Accept", "application/octet-stream").get().build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw SourceException("HTTP ${response.code}")
            val body = response.body ?: throw SourceException("下载为空")
            if (body.contentLength() > 4L * 1024 * 1024) throw SourceException("源包过大")
            return body.bytes()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }

    fun supports(cap: String): Boolean = _active.value?.capabilities?.contains(cap) == true
    fun supportsAny(vararg caps: String): Boolean = _active.value?.supportsAny(*caps) == true

    companion object {
        val KEY_CAPS = listOf(Cap.DANMAKU, Cap.COMMENTS, Cap.LIKE, Cap.FAVORITE, Cap.FOLLOW, Cap.RESERVE, Cap.AUTH)
    }
}

/**
 * Recommended entries for the V2 single-file source must enable the built-in
 * `hongguo-v2` record. The script declares `__FP_SOURCE_V2`, not the legacy
 * `__FP_SOURCE`; importing it through LocalJsSource only produces a Rhino
 * "ReferenceError: __FP_SOURCE is not defined" and would bypass the host's
 * origin/header policy.
 */
internal fun isHongguoV2Recommendation(source: RecommendedSource): Boolean {
    if (source.kind.isNotBlank() && source.kind != "local-js") return false
    val packageUrl = source.packageUrl.trim()
    if (packageUrl.isNotEmpty()) {
        val bare = packageUrl.substringBefore('?').substringBefore('#').trimEnd('/')
        if (bare.equals(SourceStore.HONGGUO_V2_URL, ignoreCase = true) ||
            bare.endsWith("/hongguo-v2.js", ignoreCase = true)
        ) return true
    }
    return source.id in setOf("hongguo-v2", "src_hongguo_v2", "src_hongguov2")
}

/** Built-in record that a recommended entry should enable, if any. */
internal fun builtinRecommendedId(source: RecommendedSource): String? = when {
    isHongguoV2Recommendation(source) -> "hongguo-v2"
    source.id in setOf("src_hongguo", "hongguo") ||
        source.url.toHttpUrlOrNull()?.host == "free-hg.8a5.cn" -> "hongguo"
    source.id in setOf("src_jiguang", "jiguang") ||
        source.packageUrl.substringBefore('?').substringBefore('#').trimEnd('/')
            .endsWith("/jiguang.js", ignoreCase = true) -> "jiguang"
    else -> null
}

internal fun isHongguoV2Script(script: String): Boolean =
    script.contains("__FP_SOURCE_V2") && script.contains("hongguo-v2")

/** A legacy ID can be a safe restore, but never authorizes a first gateway download. */
internal fun startupSource(id: String, chosen: Boolean, records: List<SourceRecord>): String? {
    val installed = records.filter { it.enabled }
    val saved = installed.firstOrNull { it.id == id }
    // The V2-only build persisted an implicit default without sourceChosen.
    // Re-offer the consent picker; never infer permission to download a core.
    if (!chosen && saved?.id == "hongguo-v2" && saved.builtin && installed.any { it.isGateway }) return null
    if (saved != null) return saved.id.takeIf { !saved.isGateway || chosen }
    if (!chosen) return null
    return installed.firstOrNull { it.id == "hongguo-v2" && !it.isGateway }?.id
        ?: installed.firstOrNull { it.id == "jiguang" && !it.isGateway }?.id
        ?: installed.firstOrNull { !it.isGateway }?.id
}

/** A record path is untrusted; only previously imported direct child scripts may be deleted. */
internal fun ownedSourceScript(dir: File, path: String): File? = runCatching {
    if (path.isBlank() || dir.canonicalFile != dir.absoluteFile) return null
    val file = File(path)
    file.takeIf { it.parentFile == dir.absoluteFile && it.extension == "js" && it.canonicalFile == it.absoluteFile }
}.getOrNull()
