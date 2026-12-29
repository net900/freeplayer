package cn.freeplayer.mini.core.source

import android.content.Context
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.net.BodyTooLargeException
import cn.freeplayer.mini.core.net.readBytesBounded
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
    val adult: Boolean = false,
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
    private val scope: CoroutineScope,
    localJsV2Plugins: Map<String, LocalJsV2Plugin> = emptyMap(),
    private val onSourceRemoved: (String) -> Unit = {},
) {
    private val localJsV2Plugins = localJsV2Plugins.toMap()
    private val packageClient by lazy {
        http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    private val _sources = MutableStateFlow<List<SourceRecord>>(emptyList())
    val sources: StateFlow<List<SourceRecord>> = _sources.asStateFlow()

    private val _visibleSources = MutableStateFlow<List<SourceRecord>>(emptyList())
    /** Installed sources the current hidden-mode setting allows the UI to show and use. */
    val visibleSources: StateFlow<List<SourceRecord>> = _visibleSources.asStateFlow()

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

    var needsStartupChoice: Boolean = false
        private set
    private var pendingId: String? = null // guarded by selectMutex

    suspend fun init() {
        StartupTrace.markOnce("source_init_start")
        try {
            migrateLegacyBuiltins()
            refreshList()
            val prefs = settings.settings.value
            val target = startupSource(
                prefs.activeSourceId, prefs.sourceChosen, _sources.value, prefs.hiddenAdvancedMode,
            )
            needsStartupChoice = target == null
            _initialized.value = true
            if (target != null) {
                selectInternal(target, persist = true, chosen = false, expectedGeneration = 0)
            } else {
                StartupTrace.markOnce("source_choice_needed")
            }
        } finally {
            _initialized.value = true
            StartupTrace.markOnce("source_init_end")
        }
    }

    /**
     * Remove the retired Hongguo local-gateway core and bundled legacy rows.
     * Local JS sources must come from the official cloud download; an old
     * built-in row is kept only when it already points at a valid cached file.
     * A removed active gateway choice is cleared so first launch asks again.
     */
    private suspend fun migrateLegacyBuiltins() {
        val records = store.all()
        val prefs = settings.settings.value
        var removedActive = false
        for (record in records) {
            when {
                record.isLegacyLocalGatewayRecord() -> {
                    store.delete(record.id)
                    if (record.isLocalJs) runCatching { removeOwnedScript(record) }
                    if (prefs.activeSourceId == record.id) removedActive = true
                }
                record.builtin -> {
                    val file = record.jsPath.takeIf { it.isNotBlank() }?.let(::File)
                    val keepChosen = record.enabled && file?.isFile == true &&
                        prefs.sourceChosen && prefs.activeSourceId == record.id
                    if (keepChosen) {
                        store.upsert(record.copy(builtin = false))
                    } else {
                        store.delete(record.id)
                        if (record.isLocalJs) runCatching { removeOwnedScript(record) }
                        if (prefs.activeSourceId == record.id) removedActive = true
                    }
                }
            }
        }
        if (removedActive) settings.clearChosenSource()
        runCatching { File(context.filesDir, "gateway").deleteRecursively() }
    }

    suspend fun select(id: String, persist: Boolean = true, chosen: Boolean = false) {
        initialized.first { it }
        selectInternal(id, persist, chosen)
    }

    private suspend fun selectInternal(
        id: String, persist: Boolean, chosen: Boolean,
        expectedGeneration: Int? = null,
    ) = withContext(Dispatchers.IO) {
        val selection = selectMutex.withLock {
            if (expectedGeneration != null && expectedGeneration != generation) return@withContext
            val record = store.find(id) ?: return@withContext
            if (!record.enabled || record.isLegacyLocalGatewayRecord()) return@withContext
            if (!record.isVisibleWhen(settings.settings.value.hiddenAdvancedMode)) return@withContext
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
            // Persist the validated JS manifest/UI snapshot before publishing
            // the adapter so the next cold start can skip Rhino compilation
            // until the first operation.
            val manifestCache = (candidate as? LocalJsV2Source)?.manifestCacheJson()
                ?: (candidate as? LocalJsSource)?.metaCacheJson()
            manifestCache?.let { cache ->
                if (cache != record.manifestJson) {
                    runCatching {
                        store.updateManifest(record.id, cache, record.name, record.packageVersion)
                    }
                }
            }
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
                StartupTrace.markOnce("source_ready")
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                selectMutex.withLock {
                    if (generation == myGeneration) {
                        pendingId = null
                        _activeRecord.value = previous?.record ?: record
                        _status.value = if (previous == null) SourceStatus.Idle else SourceStatus.Ready
                        if (_loginEpoch.value == loginEpoch) _account.value = previousAccount
                        if (chosen) {
                            // A cancelled explicit switch (Activity closed / back)
                            // must not persist an adapter that never became ready.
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

    /** Generic V2 plugin for any user-installed script without a host entry. */
    private fun newGenericV2Plugin(): LocalJsV2Plugin = LocalJsV2Plugin(
        loadScript = { throw SourceException("V2 源脚本需从本地文件读取") },
        allowedOrigins = emptySet(),
        allowedHeaders = emptySet(),
        transport = OkHttpLocalJsV2Transport(
            http,
            java.io.File(context.filesDir, "ech_cookies.json"),
            EchChallengeVerifier { client, host, path ->
                EchChallengeGate.verify(context, client, host, path)
            },
        ),
        allowAll = false,
    )

    private fun pluginForV2Script(script: String): LocalJsV2Plugin? {
        if (!script.contains("__FP_SOURCE_V2")) return null
        if (isHongguoV2Script(script)) {
            return localJsV2Plugins["hongguo-v2"] ?: localJsV2Plugins.values.firstOrNull() ?: newGenericV2Plugin()
        }
        return v2PluginForScript(script, localJsV2Plugins)?.second ?: newGenericV2Plugin()
    }

    private suspend fun createAdapter(record: SourceRecord, ownerGeneration: Int): SourceAdapter? {
        return when (record.kind) {
            SourceKind.GATEWAY -> throw SourceException("旧版本地核心已停用，请使用本地 JS 源")
            SourceKind.PROTOCOL -> ProtocolSource(
                record = record,
                http = http,
                clientId = settings.settings.value.clientId,
                onRecordChanged = { updated -> persistUpdated(updated, ownerGeneration) },
            )
            SourceKind.LOCAL_JS -> {
                val knownV2 = localJsV2Plugins[record.id]
                if (knownV2 != null && LocalJsV2Source.recordHasManifestCache(record)) {
                    // Cached cold start: the adapter only stats the private
                    // script file in init(); the deferred read happens when an
                    // operation actually compiles JS.
                    LocalJsV2Source(record, knownV2, loadScript = { loadScript(record) })
                } else {
                    val script = loadScript(record)
                    val plugin = knownV2 ?: pluginForV2Script(script)
                    if (plugin != null) {
                        LocalJsV2Source(record, plugin, loadScript = { script })
                    } else {
                        LocalJsSource(
                            record, script, http,
                            preloadedMeta = LocalJsSource.decodeMetaCache(record),
                        ) { updated -> persistUpdated(updated, ownerGeneration) }
                    }
                }
            }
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
        val records = store.all().filterNot { it.isLegacyLocalGatewayRecord() }
        _builtins.value = records.filter { it.builtin }
        val enabled = records.filter { it.enabled }
        _sources.value = enabled
        val allowAdult = settings.settings.value.hiddenAdvancedMode
        _visibleSources.value = enabled.filter { it.isVisibleWhen(allowAdult) }
    }

    /**
     * Apply a hidden-mode change: keep 18+ sources installed, hide or reveal
     * them, and leave an 18+ active source when the mode turns off.
     */
    suspend fun syncAdultVisibility() {
        refreshList()
        val allowAdult = settings.settings.value.hiddenAdvancedMode
        val active = _activeRecord.value
        if (active != null && !active.isVisibleWhen(allowAdult)) {
            selectMutex.withLock {
                ++generation
                invalidateLogin()
                pendingId = null
                closeActive()
                _account.value = AccountUser.GUEST
                _activeRecord.value = null
                _status.value = SourceStatus.Idle
            }
            val fallback = startupSource(
                settings.settings.value.activeSourceId,
                chosen = true,
                records = _sources.value,
                hiddenAdvancedMode = allowAdult,
            )
            if (fallback != null) {
                settings.setChosenSource(fallback)
                needsStartupChoice = false
                selectInternal(fallback, persist = true, chosen = false)
            } else {
                settings.clearChosenSource()
                needsStartupChoice = true
            }
        } else if (_visibleSources.value.isEmpty()) {
            needsStartupChoice = _active.value == null
        }
    }

    suspend fun addProtocol(url: String): Result<SourceRecord> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim().trimEnd('/')
            if (trimmed.isEmpty()) throw SourceException("地址不能为空")
            val client = ProtocolClient(trimmed, settings.settings.value.clientId, http)
            val manifests = client.sources()
            val manifest = manifests.firstOrNull() ?: throw SourceException("该地址没有返回 SourceProtocol 源")
            if (manifest.adult && !settings.settings.value.hiddenAdvancedMode) {
                throw SourceException("该源标记为 18+，需先开启高级模式")
            }
            val all = store.all().filter { it.enabled && !it.isLegacyLocalGatewayRecord() }
            val sameUrl = all.firstOrNull { it.baseUrl.trim().trimEnd('/') == trimmed }
            val existingRecord = sameUrl ?: all.firstOrNull { it.id == manifest.id }
            val recordId = existingRecord?.id ?: manifest.id
            val record = (existingRecord ?: SourceRecord(
                id = recordId,
                name = manifest.name.ifEmpty { manifest.id },
                kind = SourceKind.PROTOCOL,
                baseUrl = trimmed,
                builtin = false,
                order = (_sources.value.maxOfOrNull { it.order } ?: 1) + 1,
            )).copy(
                name = manifest.name.ifEmpty { manifest.id },
                kind = SourceKind.PROTOCOL,
                baseUrl = trimmed,
                packageVersion = manifest.version,
                manifestJson = manifest.raw?.toString().orEmpty(),
            )
            store.upsert(record)
            refreshList()
            record
        }
    }

    suspend fun addLocalJs(script: String, packageUrl: String = ""): Result<SourceRecord> =
        withContext(Dispatchers.IO) {
            runCatching {
                installLocalScript(
                    sourceName = "",
                    script = script,
                    packageUrl = packageUrl,
                    packageSha256 = sha256(script.toByteArray()),
                    packageVersion = "",
                )
            }
        }

    /** Downloads a remote single-file JS source URL and installs it as a local V2 source. */
    suspend fun addJsUrl(url: String): Result<SourceRecord> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) throw SourceException("地址不能为空")
            val bytes = download(trimmed)
            if (bytes.isEmpty()) throw SourceException("源脚本为空")
            if (bytes.size > 2 * 1024 * 1024) throw SourceException("源脚本超过 2 MB")
            val announced = fetchSidecarSha(trimmed)
                ?: throw SourceException("远程 JS 源需要提供 .sha256 校验文件")
            if (!scriptSha256Matches(bytes, announced)) {
                throw SourceException("源脚本 SHA-256 校验失败")
            }
            val script = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
            installLocalScript(
                sourceName = "",
                script = script,
                packageUrl = trimmed,
                packageSha256 = sha256(bytes),
                packageVersion = "",
            )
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
                store.delete(id)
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
                val allowAdult = settings.settings.value.hiddenAdvancedMode
                val fallback = _sources.value.let { remaining ->
                    remaining.firstOrNull {
                        it.isVisibleWhen(allowAdult) &&
                            (it.id == retained?.record?.id || it.id == prefs.activeSourceId)
                    } ?: remaining.firstOrNull { it.isVisibleWhen(allowAdult) }
                }
                if (prefs.activeSourceId == id) settings.setChosenSource(retained?.record?.id ?: fallback?.id.orEmpty())
                val cleanup = runCatching {
                    if (record.isLocalJs) removeOwnedScript(record)
                }
                runCatching { onSourceRemoved(record.id) }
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
                when (source.kind) {
                    "local-js" -> {
                        if (source.adult && !settings.settings.value.hiddenAdvancedMode) {
                            throw SourceException("该源标记为 18+，需先开启高级模式")
                        }
                        if (source.packageUrl.isEmpty()) throw SourceException("推荐源没有下载地址")
                        val bytes = download(source.packageUrl)
                        if (bytes.isEmpty() || bytes.size > 2 * 1024 * 1024) throw SourceException("JS 源过大")
                        // Verify against the script's own .sha256 sidecar, not
                        // the recommendation API's package_sha256 field (which
                        // can lag behind an in-place script update).
                        val sidecar = fetchSidecarSha(source.packageUrl)
                        if (sidecar != null && !scriptSha256Matches(bytes, sidecar)) {
                            throw SourceException("源包 SHA-256 与校验文件不匹配")
                        }
                        val actual = sha256(bytes)
                        installLocalScript(
                            sourceName = source.name,
                            script = String(bytes, Charsets.UTF_8).removePrefix("﻿"),
                            packageUrl = source.packageUrl,
                            packageSha256 = actual,
                            packageVersion = source.packageVersion,
                            updateOnly = updateOnly,
                            catalogAdult = source.adult,
                        )
                    }
                    "gateway" -> throw SourceException("旧版本地核心已停用，请安装本地 JS 源")
                    "online" -> {
                        if (source.adult && !settings.settings.value.hiddenAdvancedMode) {
                            throw SourceException("该源标记为 18+，需先开启高级模式")
                        }
                        if (source.url.isEmpty()) throw SourceException("推荐源没有地址")
                        addProtocol(source.url).getOrThrow()
                    }
                    else -> throw SourceException("未知的源类型 ${source.kind}")
                }
            }
        }

    private suspend fun installLocalScript(
        sourceName: String,
        script: String,
        packageUrl: String,
        packageSha256: String,
        packageVersion: String,
        updateOnly: SourceRecord? = null,
        catalogAdult: Boolean = false,
    ): SourceRecord {
        if (script.isEmpty() || script.toByteArray(Charsets.UTF_8).size > 2 * 1024 * 1024) {
            throw SourceException("JS 源过大")
        }
        val scriptSha = packageSha256.ifBlank { sha256(script.toByteArray()) }
        val probeRecord = SourceRecord(id = "probe", name = sourceName, kind = SourceKind.LOCAL_JS)
        val metaId: String
        val metaName: String
        val metaVersion: String
        var cachedManifest = ""
        if (isHongguoV2Script(script)) {
            val plugin = localJsV2Plugins["hongguo-v2"] ?: localJsV2Plugins.values.firstOrNull()
                ?: throw SourceException("该 V2 源不可用")
            val v2ProbeRecord = probeRecord.copy(id = "hongguo-v2", packageSha256 = scriptSha)
            val probe = LocalJsV2Source(v2ProbeRecord, plugin, loadScript = { script })
            try {
                probe.init().getOrThrow()
                val manifest = probe.manifest ?: throw SourceException("JS 缺少清单")
                metaId = manifest.id.ifBlank { "hongguo-v2" }
                metaName = manifest.name.ifBlank { sourceName.ifBlank { metaId } }
                metaVersion = manifest.version
                if (!probe.capabilities.containsAll(LocalJsV2Source.HONGGUO_V2_REQUIRED_CAPABILITIES) ||
                    !probe.uiManifest.homeTabs.map { it.channel }.containsAll(listOf("", "live", "comic"))
                ) throw SourceException("红果 V2 缺少现有功能")
                cachedManifest = probe.manifestCacheJson(scriptSha).orEmpty()
            } finally {
                probe.close()
            }
        } else if (script.contains("__FP_SOURCE_V2")) {
            val resolved = v2PluginForScript(script, localJsV2Plugins)
            val pluginId = resolved?.first
                ?: Regex("SOURCE_ID\\s*=\\s*['\"]([A-Za-z0-9._-]+)['\"]").find(script)?.groupValues?.get(1)
                ?: Regex("""manifest\s*:\s*\{[\s\S]{0,400}?\bid\s*:\s*[\x27\x22]([A-Za-z0-9._-]+)[\x27\x22]""")
                    .find(script)?.groupValues?.get(1)
                ?: "probe"
            val plugin = resolved?.second ?: newGenericV2Plugin()
            val v2ProbeRecord = probeRecord.copy(id = pluginId, packageSha256 = scriptSha)
            val probe = LocalJsV2Source(v2ProbeRecord, plugin, loadScript = { script })
            try {
                probe.init().getOrThrow()
                val manifest = probe.manifest ?: throw SourceException("JS 缺少清单")
                metaId = manifest.id.ifBlank { pluginId }
                metaName = manifest.name.ifBlank { sourceName.ifBlank { metaId } }
                metaVersion = manifest.version
                cachedManifest = probe.manifestCacheJson(scriptSha).orEmpty()
            } finally {
                probe.close()
            }
        } else {
            val v1ProbeRecord = probeRecord.copy(packageSha256 = scriptSha)
            val probe = LocalJsSource(v1ProbeRecord, script, http) {}
            try {
                val manifest = probe.manifest ?: throw SourceException("JS 缺少清单")
                metaId = manifest.id.takeIf { it.isNotBlank() } ?: throw SourceException("JS 缺少 id")
                metaName = sourceName.ifBlank { manifest.name.ifBlank { metaId } }
                metaVersion = manifest.version
                cachedManifest = probe.metaCacheJson(scriptSha).orEmpty()
            } finally {
                probe.close()
            }
        }
        val markedAdult = catalogAdult || manifestJsonMarksAdult(cachedManifest)
        if (markedAdult && !settings.settings.value.hiddenAdvancedMode) {
            throw SourceException("该源标记为 18+，需先开启高级模式")
        }
        cachedManifest = stampAdultManifest(cachedManifest, markedAdult)
        return selectMutex.withLock {
            val packageKey = packageUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/')
            val existing = if (updateOnly != null) {
                store.find(updateOnly.id)?.takeIf { it.enabled && it == updateOnly }
                    ?: throw SourceException("该源已被卸载或更新")
            } else {
                val all = store.all().filter { it.enabled && it.kind == SourceKind.LOCAL_JS }
                val samePackage = packageKey.takeIf { it.isNotEmpty() }?.let { wanted ->
                    all.firstOrNull {
                        it.packageUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/')
                            .equals(wanted, ignoreCase = true)
                    }
                }
                samePackage
            }
            if (existing == null) {
                val duplicate = store.find(metaId)?.takeIf { it.enabled && it.kind == SourceKind.LOCAL_JS }
                // Same id with different bytes is a new version, not a duplicate:
                // importing an updated JS file must not silently select the old one.
                if (duplicate != null &&
                    duplicate.packageSha256.equals(scriptSha, ignoreCase = true) &&
                    (duplicate.packageUrl == packageUrl || duplicate.packageUrl.isBlank() || packageUrl.isBlank())
                ) {
                    return@withLock duplicate
                }
            }
            val recordId = existing?.id ?: uniqueSourceId(metaId)
            val file = writeOwnedScript(script)
            val record = (existing ?: SourceRecord(
                id = recordId,
                name = metaName,
                kind = SourceKind.LOCAL_JS,
                order = (_sources.value.maxOfOrNull { it.order } ?: 1) + 1,
            )).copy(
                name = metaName.ifBlank { sourceName.ifBlank { metaId } },
                jsPath = file.absolutePath,
                packageUrl = packageUrl,
                packageSha256 = scriptSha,
                packageVersion = metaVersion.ifBlank { packageVersion },
                manifestJson = stampAdultManifest(
                    cachedManifest.ifEmpty { existing?.manifestJson.orEmpty() },
                    markedAdult || existing?.isAdultSource() == true,
                ),
            )
            store.upsert(record)
            if (existing != null) runCatching { removeOwnedScript(existing) }
            refreshList()
            record
        }
    }

    /**
     * SHA-256 of the actually installed script file, or null when the owned
     * file is missing/unreadable. A missing file must not be confused with the
     * last installed digest: update checks need to re-download and restore it.
     */
    private fun currentScriptBytes(record: SourceRecord): ByteArray? {
        val file = ownedSourceScript(File(context.filesDir, "sources"), record.jsPath)
        if (file?.isFile != true) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    private fun currentScriptSha(record: SourceRecord): String? =
        currentScriptBytes(record)?.let(::sha256)

    private data class ValidatedScript(val version: String, val cacheJson: String)

    private suspend fun validateLocalScript(record: SourceRecord, script: String): ValidatedScript {
        // A validation probe must always execute the new script; never let the
        // previously cached manifest short-circuit a script update check.
        val probeRecord = record.copy(manifestJson = "", packageSha256 = sha256(script.toByteArray()))
        if (isHongguoV2Script(script)) {
            val plugin = localJsV2Plugins[record.id] ?: localJsV2Plugins["hongguo-v2"]
                ?: localJsV2Plugins.values.firstOrNull() ?: throw SourceException("红果 V2 不可用")
            val probe = LocalJsV2Source(probeRecord, plugin, loadScript = { script })
            try {
                probe.init().getOrThrow()
                val version = probe.manifest?.version.orEmpty()
                if (!probe.capabilities.containsAll(LocalJsV2Source.HONGGUO_V2_REQUIRED_CAPABILITIES) ||
                    !probe.uiManifest.homeTabs.map { it.channel }.containsAll(listOf("", "live", "comic"))
                ) throw SourceException("红果 V2 更新缺少现有功能，保留当前版本")
                return ValidatedScript(version, probe.manifestCacheJson(probeRecord.packageSha256).orEmpty())
            } finally {
                probe.close()
            }
        } else if (script.contains("__FP_SOURCE_V2")) {
            // Generic V2 updates must use an isolated generic plugin. Falling
            // back to the shared Hongguo plugin would fail ECH validation and
            // could overwrite the Hongguo plugin's HTTP policy with this
            // script's manifest policy.
            val plugin = localJsV2Plugins[record.id]
                ?: v2PluginForScript(script, localJsV2Plugins)?.second
                ?: newGenericV2Plugin()
            val probe = LocalJsV2Source(probeRecord, plugin, loadScript = { script })
            try {
                probe.init().getOrThrow()
                return ValidatedScript(
                    probe.manifest?.version.orEmpty(),
                    probe.manifestCacheJson(probeRecord.packageSha256).orEmpty(),
                )
            } finally {
                probe.close()
            }
        }
        val probe = LocalJsSource(probeRecord, script, http) {}
        try {
            val manifest = probe.manifest ?: throw SourceException("JS 缺少清单")
            return ValidatedScript(manifest.version, probe.metaCacheJson(probeRecord.packageSha256).orEmpty())
        } finally {
            probe.close()
        }
    }

    private suspend fun replaceLocalScript(
        recordId: String,
        script: String,
        sha: String,
        packageUrl: String,
        version: String,
        manifestCache: String,
    ): SourceRecord = selectMutex.withLock {
        val existing = store.find(recordId)?.takeIf { it.enabled }
            ?: throw SourceException("该源已被卸载")
        val file = writeOwnedScript(script)
        val updated = existing.copy(
            jsPath = file.absolutePath,
            packageUrl = existing.packageUrl.ifBlank { packageUrl },
            packageSha256 = sha,
            packageVersion = version.ifBlank { existing.packageVersion },
            manifestJson = stampAdultManifest(
                manifestCache.ifEmpty { existing.manifestJson },
                existing.isAdultSource() || manifestJsonMarksAdult(manifestCache),
            ),
        )
        store.upsert(updated)
        runCatching { removeOwnedScript(existing) }
        refreshList()
        if (_activeRecord.value?.id == recordId) _activeRecord.value = updated
        updated
    }

    /**
     * Downloads, validates and atomically replaces one installed local JS source.
     * The tiny `<script>.sha256` sidecar is checked first so an unchanged source
     * costs one small request instead of re-downloading the whole script; old
     * servers without a sidecar fall back to downloading and hashing the script.
     */
    suspend fun updateLocalJsSource(record: SourceRecord): Boolean = withContext(Dispatchers.IO) {
        if (record.kind != SourceKind.LOCAL_JS) throw SourceException("只有本地 JS 源支持脚本更新")
        if (record.packageUrl.isBlank()) throw SourceException("此源没有脚本地址，无法在线更新")
        val currentBytes = currentScriptBytes(record)
        val announcedSha = fetchSidecarSha(record.packageUrl)
        if (announcedSha != null && currentBytes != null && scriptSha256Matches(currentBytes, announcedSha)) {
            return@withContext false
        }
        val bytes = download(record.packageUrl)
        if (bytes.isEmpty() || bytes.size > 2 * 1024 * 1024) throw SourceException("JS 源过大")
        val sha = sha256(bytes)
        if (announcedSha != null && !scriptSha256Matches(bytes, announcedSha)) {
            throw SourceException("源脚本 SHA-256 与校验文件不一致")
        }
        if (currentBytes != null && scriptBytesEquivalent(bytes, currentBytes)) return@withContext false
        val script = String(bytes, Charsets.UTF_8)
        val validated = validateLocalScript(record, script)
        val keptAdult = record.isAdultSource() || manifestJsonMarksAdult(validated.cacheJson)
        if (keptAdult && !settings.settings.value.hiddenAdvancedMode && !record.isAdultSource()) {
            throw SourceException("该源标记为 18+，需先开启高级模式")
        }
        replaceLocalScript(
            record.id, script, sha, record.packageUrl, validated.version,
            stampAdultManifest(validated.cacheJson, keptAdult),
        )
        true
    }

    /**
     * Background pass for installed local JS sources. Startup already uses the
     * cached local file; this silently compares the cloud copy and replaces the
     * core only when its SHA-256 differs and the new script validates. The
     * active source is re-selected only when playback is not running; otherwise
     * the new file takes effect on the next launch or manual reload.
     */
    suspend fun syncInstalledLocalSources(): List<String> = withContext(Dispatchers.IO) {
        val records = store.all().filter {
            it.enabled && it.kind == SourceKind.LOCAL_JS && it.packageUrl.isNotBlank()
        }
        val updated = ArrayList<String>()
        for (record in records) {
            try {
                if (updateLocalJsSource(record)) updated.add(record.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the cached script when the update check is offline or invalid.
            }
        }
        if (updated.isNotEmpty()) {
            val activeId = _activeRecord.value?.id
            if (activeId != null && activeId in updated &&
                cn.freeplayer.mini.core.player.PlaybackBridge.player?.isPlaying != true
            ) {
                runCatching { reloadActive() }
            }
        }
        updated
    }

    private suspend fun uniqueSourceId(candidate: String): String =
        if (store.find(candidate) == null) candidate else "${candidate}_${java.util.UUID.randomUUID()}"

    private var recommendedCache: List<RecommendedSource> = emptyList()
    private var recommendedAtMs: Long = 0L
    private val recommendedMutex = Mutex()
    @Volatile private var recommendedDiskLoaded = false
    private val recommendedFile: File get() = File(context.filesDir, "recommended_sources.json")

    /** Memory or on-disk snapshot; safe to show while a stale-while-revalidate fetch runs. */
    suspend fun cachedRecommended(): List<RecommendedSource>? = withContext(Dispatchers.IO) {
        if (recommendedCache.isNotEmpty()) return@withContext recommendedCache
        loadRecommendedDisk().takeIf { it.isNotEmpty() }
    }

    private fun loadRecommendedDisk(): List<RecommendedSource> {
        if (recommendedDiskLoaded) return recommendedCache
        recommendedDiskLoaded = true
        val payload = runCatching {
            val file = recommendedFile
            if (!file.isFile || file.length() > 512 * 1024) return@runCatching null
            JSONObject(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return emptyList()
        val savedAt = payload.optLong("saved_at", 0L)
        val array = payload.optJSONArray("sources") ?: return emptyList()
        val out = parseRecommended(array)
        if (out.isNotEmpty()) {
            recommendedCache = out
            recommendedAtMs = savedAt
        }
        return out
    }

    private fun saveRecommendedDisk(list: List<RecommendedSource>, savedAt: Long) {
        runCatching {
            val array = org.json.JSONArray()
            list.forEach { source ->
                array.put(JSONObject().apply {
                    put("id", source.id)
                    put("kind", source.kind)
                    put("name", source.name)
                    put("url", source.url)
                    put("package_url", source.packageUrl)
                    put("package_sha256", source.packageSha256)
                    put("package_version", source.packageVersion)
                    put("summary", source.summary)
                    put("description", source.description)
                    if (source.adult) put("adult", true)
                })
            }
            val payload = JSONObject().put("saved_at", savedAt).put("sources", array)
            val file = recommendedFile
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(payload.toString(), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(payload.toString(), Charsets.UTF_8)
                temp.delete()
            }
            recommendedDiskLoaded = true
        }
    }

    internal fun parseRecommended(array: org.json.JSONArray): List<RecommendedSource> {
        val out = ArrayList<RecommendedSource>()
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            // The retired full Hongguo local-core recommendation must not
            // appear as a dead install button in the official catalog.
            if (row.optString("kind") == "gateway") continue
            out.add(
                RecommendedSource(
                    id = row.optString("id"),
                    kind = row.optString("kind"),
                    name = displaySourceName(row.optString("name")),
                    url = row.optString("url"),
                    packageUrl = row.optString("package_url"),
                    packageSha256 = row.optString("package_sha256"),
                    packageVersion = row.optString("package_version"),
                    summary = row.optString("summary"),
                    description = row.optString("description"),
                    adult = catalogMarksAdult(row),
                )
            )
        }
        return out
    }

    fun visibleRecommended(list: List<RecommendedSource>): List<RecommendedSource> =
        list.visibleRecommendations(settings.settings.value.hiddenAdvancedMode)

    suspend fun fetchRecommended(force: Boolean = false): Result<List<RecommendedSource>> = withContext(Dispatchers.IO) {
        recommendedMutex.withLock {
            val now = System.currentTimeMillis()
            if (!force) {
                if (recommendedCache.isEmpty()) loadRecommendedDisk()
                if (recommendedCache.isNotEmpty() && now - recommendedAtMs in 0..12 * 60 * 60 * 1000L) {
                    return@withLock Result.success(recommendedCache)
                }
            }
            runCatching {
                val request = Request.Builder()
                    .url(BuildConfig.RECOMMENDED_SOURCES_URL)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                packageClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw SourceException("HTTP ${response.code}")
                    val body = response.body ?: throw SourceException("推荐源为空")
                    val bytes = try {
                        body.readBytesBounded(2L * 1024 * 1024)
                    } catch (_: BodyTooLargeException) {
                        throw SourceException("推荐源数据过大")
                    }
                    val text = String(bytes, Charsets.UTF_8)
                    if (text.length > 512 * 1024) throw SourceException("推荐源数据过大")
                    val root = JSONObject(text)
                    val array = root.optJSONArray("sources") ?: root.optJSONObject("data")?.optJSONArray("sources")
                        ?: throw SourceException("推荐源格式不正确")
                    parseRecommended(array)
                }
            }.onSuccess {
                recommendedCache = it
                recommendedAtMs = now
                saveRecommendedDisk(it, now)
            }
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
        val currentBytes = currentScriptBytes(record)
        val announcedSha = fetchSidecarSha(record.packageUrl)
        if (announcedSha != null) {
            return@withContext currentBytes == null || !scriptSha256Matches(currentBytes, announcedSha)
        }
        runCatching {
            val bytes = download(record.packageUrl)
            currentBytes == null || !scriptBytesEquivalent(bytes, currentBytes)
        }.getOrDefault(false)
    }

    /** `<script>.sha256` beside the script; query/fragment, if any, are preserved. */
    private fun sidecarUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val cut = trimmed.indexOfFirst { it == '?' || it == '#' }
            .let { if (it < 0) trimmed.length else it }
        if (cut == 0) return null
        return trimmed.substring(0, cut) + ".sha256" + trimmed.substring(cut)
    }

    /** Reads a sha256sum-style or bare-hex sidecar. Returns null when absent/invalid. */
    private fun fetchSidecarSha(url: String): String? {
        val sidecar = sidecarUrl(url) ?: return null
        val parsed = sidecar.toHttpUrlOrNull() ?: return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (!BuildConfig.DEBUG && (parsed.scheme != "https" || parsed.port != 443)) return null
        return try {
            val request = Request.Builder().url(parsed).header("Accept", "text/plain, */*").get().build()
            packageClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                val bytes = body.readBytesBounded(8L * 1024)
                parseSha256Sidecar(String(bytes, Charsets.UTF_8))
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun loadScript(record: SourceRecord): String = withContext(Dispatchers.IO) {
        record.jsPath.takeIf { it.isNotEmpty() }?.let { path ->
            val file = File(path)
            if (file.isFile) return@withContext file.readText()
        }
        if (record.jsAsset.isNotEmpty()) {
            runCatching {
                return@withContext context.assets.open(record.jsAsset).bufferedReader().use { it.readText() }
            }
        }
        throw SourceException("本地 JS 源文件缺失，请在内容源重新下载")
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
        val parsed = url.trim().toHttpUrlOrNull()
            ?: throw SourceException("源地址无效")
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw SourceException("源地址无效")
        }
        if (!BuildConfig.DEBUG && parsed.scheme != "https") {
            throw SourceException("源地址必须使用 HTTPS")
        }
        if (!BuildConfig.DEBUG && parsed.port != 443) {
            throw SourceException("源地址端口不受信任")
        }
        val request = Request.Builder().url(parsed).header("Accept", "application/octet-stream").get().build()
        packageClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw SourceException("HTTP ${response.code}")
            val body = response.body ?: throw SourceException("下载为空")
            return try {
                body.readBytesBounded(4L * 1024 * 1024)
            } catch (_: BodyTooLargeException) {
                throw SourceException("源包过大")
            }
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
        private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")
    }
}

/**
 * Recommended entries for the V2 single-file source must enable the built-in
 * `hongguo-v2` record. The script declares `__FP_SOURCE_V2`, not the legacy
 * `__FP_SOURCE`; importing it through LocalJsSource only produces a Rhino
 * "ReferenceError: __FP_SOURCE is not defined" and would bypass the host's
 * origin/header policy.
 */
/** Accept a bare 64-hex digest or the first digest in `sha256sum` style output. */
internal fun parseSha256Sidecar(text: String): String? =
    SHA256_SIDECAR.find(text)?.value?.lowercase()

private val SHA256_SIDECAR = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])")
private val SHA256_HEX_FULL = Regex("[0-9a-fA-F]{64}")

/**
 * Sidecars are hashes of the Git blob (LF), while static hosts may serve the
 * same script with CRLF line endings. Accept either the deployed bytes or the
 * LF-normalized form so content verification cannot fail on line endings alone.
 */
internal fun scriptSha256Matches(bytes: ByteArray, expected: String): Boolean {
    val wanted = expected.trim()
    if (!SHA256_HEX_FULL.matches(wanted)) return false
    if (sha256HexBytes(bytes).equals(wanted, ignoreCase = true)) return true
    if (sha256HexBytes(lfNormalizedBytes(bytes)).equals(wanted, ignoreCase = true)) return true
    return sha256HexBytes(crlfNormalizedBytes(bytes)).equals(wanted, ignoreCase = true)
}

internal fun scriptBytesEquivalent(left: ByteArray, right: ByteArray): Boolean =
    left.contentEquals(right) ||
        sha256HexBytes(lfNormalizedBytes(left)) == sha256HexBytes(lfNormalizedBytes(right))

private fun crlfNormalizedBytes(bytes: ByteArray): ByteArray {
    val out = java.io.ByteArrayOutputStream(bytes.size + 16)
    for (index in bytes.indices) {
        if (bytes[index] == '\n'.code.toByte() && (index == 0 || bytes[index - 1] != '\r'.code.toByte())) {
            out.write('\r'.code)
        }
        out.write(bytes[index].toInt() and 0xff)
    }
    return out.toByteArray()
}

private fun lfNormalizedBytes(bytes: ByteArray): ByteArray {
    if (bytes.none { it == '\r'.code.toByte() }) return bytes
    val out = java.io.ByteArrayOutputStream(bytes.size)
    var index = 0
    while (index < bytes.size) {
        if (bytes[index] == '\r'.code.toByte() && index + 1 < bytes.size && bytes[index + 1] == '\n'.code.toByte()) {
            out.write('\n'.code)
            index += 2
        } else {
            out.write(bytes[index].toInt() and 0xff)
            index++
        }
    }
    return out.toByteArray()
}

private fun sha256HexBytes(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        (it.toInt() and 0xff).toString(16).padStart(2, '0')
    }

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

internal fun isHongguoV2Script(script: String): Boolean =
    script.contains("__FP_SOURCE_V2") && script.contains("hongguo-v2")

/**
 * Resolve a host-owned V2 plugin for a local script by its manifest source id
 * (falls back to the plugin id marker). The script can never invent a plugin
 * or expand a plugin's origins/headers.
 */
internal fun v2PluginForScript(
    script: String,
    plugins: Map<String, LocalJsV2Plugin>,
): Pair<String, LocalJsV2Plugin>? {
    if (!script.contains("__FP_SOURCE_V2")) return null
    val declared = Regex("SOURCE_ID\\s*=\\s*['\"]([A-Za-z0-9._-]+)['\"]").find(script)
        ?.groupValues?.get(1)
    if (declared != null) plugins[declared]?.let { return declared to it }
    for ((id, plugin) in plugins) if (script.contains(id)) return id to plugin
    return null
}

/** Restore the explicitly chosen installed source; never invent a default source. */
internal fun startupSource(
    id: String,
    chosen: Boolean,
    records: List<SourceRecord>,
    hiddenAdvancedMode: Boolean = false,
): String? {
    if (!chosen) return null
    val installed = records.filter {
        it.isVisibleWhen(hiddenAdvancedMode) && !it.builtin && !it.isLegacyLocalGatewayRecord()
    }
    val saved = installed.firstOrNull { it.id == id }
    if (saved != null) return saved.id
    return installed.firstOrNull()?.id
}

/** A record path is untrusted; only previously imported direct child scripts may be deleted. */
internal fun ownedSourceScript(dir: File, path: String): File? = runCatching {
    if (path.isBlank() || dir.canonicalFile != dir.absoluteFile) return null
    val file = File(path)
    file.takeIf { it.parentFile == dir.absoluteFile && it.extension == "js" && it.canonicalFile == it.absoluteFile }
}.getOrNull()

