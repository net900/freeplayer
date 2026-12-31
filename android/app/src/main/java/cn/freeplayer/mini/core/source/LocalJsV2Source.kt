package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.CalendarResult
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.CommentPage
import cn.freeplayer.mini.core.model.DanmakuPage
import cn.freeplayer.mini.core.model.Emoticon
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.EpisodePage
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.HotSearchResult
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.ItemStats
import cn.freeplayer.mini.core.model.LoginQr
import cn.freeplayer.mini.core.model.LoginStatus
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.NavGroup
import cn.freeplayer.mini.core.model.NavItem
import cn.freeplayer.mini.core.model.PersonProfile
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.RelatedWorks
import cn.freeplayer.mini.core.model.SmsLoginSession
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.SuggestResult
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.UIManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * A host-owned opt-in: the cloud loader and every network/media permission are
 * supplied by the host, never by the downloaded script. The loader is called
 * once per adapter selection so an online update takes effect on the next
 * source load.
 */
class LocalJsV2Plugin(
    internal val loadScript: suspend () -> String,
    allowedOrigins: Set<String>,
    allowedHeaders: Set<String> = setOf("accept", "content-type"),
    mediaDomains: Set<String> = emptySet(),
    requestDomains: Set<String> = emptySet(),
    internal val transport: LocalJsV2Transport,
    internal val auth: HongguoV2Auth? = null,
    internal val localLibrary: V2LocalLibrary? = null,
    /** Host-fixed media headers applied when playing HLS streams. */
    mediaHeaders: Map<String, String> = emptyMap(),
    allowAll: Boolean = false,
) {
    /** Offline fixture tests keep the original three-argument shape. */
    constructor(script: String, allowedOrigins: Set<String>, transport: LocalJsV2Transport) :
        this({ script }, allowedOrigins, setOf("accept", "content-type"), emptySet(), emptySet(), transport)

    internal val hostPolicy = LocalJsV2HttpPolicy(allowedOrigins, allowedHeaders, mediaDomains, requestDomains, allowAll)
    @Volatile
    internal var policy = hostPolicy
    @Volatile
    internal var mediaHeaders: Map<String, String> = mediaHeaders
}

internal data class LocalJsV2Limits(
    val totalMillis: Long = 90_000,
    val jsMillis: Long = 60_000,
    val jsInstructions: Int = 500_000_000,
    val maxRequests: Int = 24,
    val requestBytes: Int = 4 * 1024 * 1024,
    val responseBytes: Int = 24 * 1024 * 1024,
    val stepChars: Int = 16 * 1024 * 1024,
    val scriptBytes: Int = 2 * 1024 * 1024,
)

internal suspend fun createLocalJsAdapter(
    record: SourceRecord,
    v2: LocalJsV2Plugin?,
    http: OkHttpClient,
    loadLegacy: suspend () -> String,
    onRecordChanged: (SourceRecord) -> Unit,
): SourceAdapter = if (v2 != null) {
    LocalJsV2Source(record, v2)
} else {
    LocalJsSource(record, loadLegacy(), http, onRecordChanged = onRecordChanged)
}

internal class LocalJsV2Source(
    record: SourceRecord,
    private val plugin: LocalJsV2Plugin,
    private val limits: LocalJsV2Limits = LocalJsV2Limits(),
    private val loadScript: suspend () -> String = plugin.loadScript,
) : SourceAdapter {
    private val inputManifestJson: String = record.manifestJson
    override val record = record.copy(credentialJson = "", manifestJson = "")
    override var account = AccountUser.GUEST
        private set
    private val authRuntime: HongguoV2Auth? get() = plugin.auth
    override val loginMethods: List<String>
        get() = if (authRuntime != null) listOf("qrcode", "sms") else super.loginMethods
    override val supportsNativeSms: Boolean get() = false
    override val supportsBrowserSms: Boolean get() = authRuntime != null
    override var uiManifest = UIManifest.EMPTY
        private set
    @Volatile
    override var manifest: SourceManifest? = null
        private set
    @Volatile
    private var script: String? = null
    /** Hosts opted into the DoH + ECH transport by this source's manifest. */
    @Volatile
    private var echDomains: Set<String> = emptySet()
    @Volatile
    private var echFallback: Boolean = true
    @Volatile
    private var uiJsonText: String = ""
    @Volatile
    private var cachedDevice: JSONObject? = null
    @Volatile
    private var cachedDeviceText: String = ""
    @Volatile
    private var compiledScript: LocalJsV2Compiled? = null
    private val deviceRegisterMutex = kotlinx.coroutines.sync.Mutex()
    private val cacheLock = Any()
    private val detailCache = LinkedHashMap<String, Pair<Long, Item>>()
    private val episodeCache = LinkedHashMap<String, Pair<Long, EpisodePage>>()
    private val feedCache = LinkedHashMap<String, Pair<Long, ItemPage>>()
    private val firstFeedLock = Any()
    private var firstFeedPending: CompletableDeferred<ItemPage>? = null
    private val feedPageLock = Any()
    private val feedPagePending = HashMap<String, CompletableDeferred<ItemPage>>()
    private val compileMutex = kotlinx.coroutines.sync.Mutex()
    override val capabilities: Set<String> get() = manifest?.capabilities.orEmpty()

    override suspend fun init(): Result<Unit> = try {
        // Cold start can trust the manifest/UI snapshot written after the same
        // script SHA-256 was validated, and only stat the private script file
        // instead of reading/decoding up to 2 MB before the first frame.
        val cacheRoot = parseCacheRoot()
        val deferFileRead = cacheRoot != null && scriptFileLooksValid()
        if (!deferFileRead) {
            script = validateScriptText(loadScript())
        }
        if (cacheRoot != null && restoreManifestCache(cacheRoot)) {
            StartupTrace.markOnce("v2_manifest_cache_hit", "file_read=${if (deferFileRead) 0 else 1}")
        } else if (!adoptCachedCompiled()) {
            val text = script ?: validateScriptText(loadScript()).also { script = it }
            val startedAt = System.nanoTime()
            val (compiled, manifestJson) = bounded { runtime, _, _ ->
                runtime.compileScript(text, readManifest = true)
            }
            compiledScript = compiled
            manifest = readManifest(checkNotNull(manifestJson) { "Missing V2 manifest" })
            rememberCompiled(compiled, manifestJson)
            StartupTrace.markOnce("v2_init_compile", "ms=${(System.nanoTime() - startedAt) / 1_000_000}")
        }
        if (cachedDevice == null) {
            cachedDevice = authRuntime?.device()
            cachedDeviceText = cachedDevice?.toString().orEmpty()
        }
        authRuntime?.session()?.let { saved ->
            if (saved.userId.isNotBlank() || saved.userName.isNotBlank() || saved.cookie.isNotBlank() || saved.token.isNotBlank()) {
                account = AccountUser(true, saved.userId, saved.userName, saved.avatar)
            }
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: SourceException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(SourceException(e.message ?: "V2 source init failed", kind = SourceException.Kind.PARSE, cause = e))
    }

    /** Serialized manifest/UI snapshot for the validated script SHA-256. */
    internal fun manifestCacheJson(scriptSha: String = record.packageSha256): String? {
        if (scriptSha.isBlank()) return null
        val raw = manifest?.raw ?: return null
        return runCatching {
            val tabs = JSONArray()
            uiManifest.homeTabs.forEach { tab ->
                tabs.put(JSONObject().apply {
                    put("key", tab.key)
                    put("title", tab.title)
                    put("channel", tab.channel)
                    put("requires_auth", tab.requiresAuth)
                    put("category_tag", tab.categoryTag)
                })
            }
            JSONObject()
                .put("v2_cache", 1)
                .put("script_sha", scriptSha)
                .put("manifest", JSONObject(raw.toString()))
                .put("ui", uiManifest.toJson())
                .put("tabs", tabs)
                .toString()
        }.getOrNull()
    }

    private fun parseCacheRoot(): JSONObject? {
        if (inputManifestJson.isBlank() || record.packageSha256.isBlank()) return null
        return runCatching {
            val root = JSONObject(inputManifestJson)
            if (root.optInt("v2_cache") != 1) return@runCatching null
            if (!root.optString("script_sha").equals(record.packageSha256, ignoreCase = true)) return@runCatching null
            if (root.optJSONObject("manifest") == null) return@runCatching null
            root
        }.getOrNull()
    }

    private fun scriptFileLooksValid(): Boolean {
        val path = record.jsPath
        if (path.isNotBlank()) {
            val file = File(path)
            return file.isFile && file.length() in 1..limits.scriptBytes.toLong()
        }
        return false
    }

    private fun validateScriptText(text: String): String {
        if (text.isEmpty()) invalidV2("V2 script is empty")
        if (text.length > limits.scriptBytes || utf8Length(text) > limits.scriptBytes) {
            invalidV2("V2 script byte budget exceeded")
        }
        return text
    }

    private fun restoreManifestCache(root: JSONObject): Boolean = runCatching {
        val raw = root.optJSONObject("manifest") ?: return@runCatching false
        val ui = root.optJSONObject("ui")
            ?: JSONObject().put("home_tabs", root.optJSONArray("tabs") ?: JSONArray())
        val cached = readManifest(JSONObject(raw.toString()).put("ui", ui))
        if (cached.version.isNotBlank() && root.optString("script_sha").isNotBlank()) {
            manifest = cached
            // Compilation (and the first script file read) is deferred until an
            // operation actually needs JS state.
            true
        } else false
    }.getOrDefault(false)

    private suspend fun ensureCompiled() {
        if (compiledScript != null) return
        compileMutex.withLock {
            if (compiledScript != null) return
            if (adoptCachedCompiled()) return
            val text = script ?: validateScriptText(loadScript()).also { script = it }
            val startedAt = System.nanoTime()
            val (compiled, manifestJson) = bounded { runtime, _, _ ->
                runtime.compileScript(text, readManifest = true)
            }
            manifest = readManifest(checkNotNull(manifestJson) { "Missing V2 manifest" })
            compiledScript = compiled
            rememberCompiled(compiled, manifestJson)
            StartupTrace.markOnce("v2_compile", "ms=${(System.nanoTime() - startedAt) / 1_000_000}")
        }
    }

    /** Reuse a sandbox compiled earlier in this process by install/update validation. */
    private fun adoptCachedCompiled(): Boolean {
        val cacheKey = record.packageSha256.lowercase()
        if (cacheKey.isEmpty()) return false
        val cached = cachedCompiled(cacheKey) ?: return false
        manifest = readManifest(JSONObject(cached.manifestJson))
        compiledScript = cached.compiled
        StartupTrace.markOnce("v2_compiled_cache_hit")
        return true
    }

    private fun rememberCompiled(compiled: LocalJsV2Compiled, manifestJson: JSONObject?) {
        val cacheKey = record.packageSha256.lowercase()
        if (cacheKey.isEmpty() || manifestJson == null) return
        storeCompiled(cacheKey, compiled, manifestJson.toString())
    }

    override suspend fun feed(channel: String, cursor: String, limit: Int, refresh: Boolean): ItemPage {
        val key = channel.trim().lowercase()
        if (key == "follow" || key == "关注" || key == "following" || key == "track") {
            if (account.loggedIn && supports(Cap.FOLLOW)) {
                val state = decodeFollowCursor(cursor)
                var fCursor = state.follow
                var rCursor = state.reserve
                var fDone = state.followDone
                var rDone = state.reserveDone || !supports(Cap.RESERVE)
                var followPage: ItemPage? = null
                var reservePage: ItemPage? = null
                var followError: Exception? = null
                var reserveError: Exception? = null
                val pageSize = limit.coerceAtLeast(1)
                if (!fDone) {
                    try {
                        val page = follows(fCursor, pageSize)
                        followPage = page
                        if (page.next.isBlank() || page.next == fCursor) fDone = true
                        else fCursor = page.next
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Keep this shelf pending so the next page retries it
                        // instead of silently dropping followed content.
                        followError = e
                    }
                }
                if (!rDone) {
                    try {
                        val page = reservationsByState(false, rCursor, pageSize)
                        reservePage = page
                        if (page.next.isBlank() || page.next == rCursor) rDone = true
                        else rCursor = page.next
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reserveError = e
                    }
                }
                val rows = ((followPage?.items.orEmpty()) + (reservePage?.items.orEmpty()))
                    .filter { it.id.isNotBlank() }.distinctBy { it.id }
                if (rows.isEmpty()) {
                    (followError ?: reserveError)?.let { throw it }
                }
                val next = if (fDone && rDone) "" else encodeFollowCursor(fCursor, rCursor, fDone, rDone)
                val total = maxOf((followPage?.total ?: 0) + (reservePage?.total ?: 0), rows.size)
                return ItemPage(rows, next, total)
            }
            val local = plugin.localLibrary ?: return ItemPage(emptyList(), "", 0)
            val rows = (local.followItems(record.id) + local.reservationItems(record.id))
                .filter { it.id.isNotBlank() }.distinctBy { it.id }
            return ItemPage(rows, "", rows.size)
        }
        if (record.isHongguoV2Package() && channel.isEmpty() && cursor.isEmpty()) {
            return firstRecommendFeed(limit, refresh)
        }
        if (!record.isHongguoV2Package()) {
            return fetchFeed(channel, cursor, limit, refresh)
        }
        // MyDouyin-style ahead prefetch: page and cursor are both cached, and
        // concurrent load-more/prefetch for the same cursor share one JS call
        // (the V2 sandbox executes operations serially anyway).
        val cacheKey = feedCacheKey(channel, cursor, limit)
        if (!refresh) cachedFeed(cacheKey)?.let { return it }
        if (!refresh) {
            val gate = synchronized(feedPageLock) {
                val pending = feedPagePending[cacheKey]
                if (pending != null && !pending.isCompleted) pending to false
                else CompletableDeferred<ItemPage>().also { feedPagePending[cacheKey] = it } to true
            }
            val deferred = gate.first
            if (!gate.second) {
                return try {
                    deferred.await()
                } catch (e: CancellationException) {
                    // The prefetch owner may be cancelled on tab switch while
                    // load-more still wants this page; take over the fetch.
                    if (!currentCoroutineContext().isActive) throw e
                    return feed(channel, cursor, limit, refresh)
                }
            }
            return try {
                val loaded = fetchFeed(channel, cursor, limit, refresh)
                rememberFeed(cacheKey, loaded)
                deferred.complete(loaded)
                loaded
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
                throw e
            } finally {
                synchronized(feedPageLock) {
                    if (feedPagePending[cacheKey] === deferred) feedPagePending.remove(cacheKey)
                }
            }
        }
        return fetchFeed(channel, cursor, limit, refresh).also { rememberFeed(cacheKey, it) }
    }

    private fun feedCacheKey(channel: String, cursor: String, limit: Int): String =
        "${channel.trim().lowercase()}|${cursor.trim()}|$limit"

    private fun cachedFeed(key: String): ItemPage? {
        val now = System.currentTimeMillis()
        return synchronized(cacheLock) {
            feedCache[key]?.takeIf { now - it.first in 0..FEED_CACHE_MS }?.second
        }
    }

    private fun rememberFeed(key: String, page: ItemPage) {
        synchronized(cacheLock) {
            feedCache[key] = System.currentTimeMillis() to page
            trimCache(feedCache)
        }
    }

    override suspend fun prefetchFeed(channel: String, cursor: String, limit: Int) {
        if (!record.isHongguoV2Package() || !supports(Cap.FEED) || limit <= 0) return
        val channelKey = channel.trim().lowercase()
        if (channelKey == "follow" || channelKey == "关注" || channelKey == "following" || channelKey == "track") return
        // A miss is filled into feedCache; if FeedViewModel later asks for the
        // same cursor it awaits the in-flight operation instead of re-running JS.
        try {
            feed(channel, cursor, limit, refresh = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Speculative prefetch failures are retried by a foreground load.
        }
    }

    private suspend fun fetchFeed(channel: String, cursor: String, limit: Int, refresh: Boolean): ItemPage =
        operate(
            Cap.FEED,
            JSONObject().put("channel", channel).put("cursor", cursor).put("limit", limit).put("refresh", refresh),
        ) { data -> ItemPage(items(data, ::item), next(data, cursor), data.optInt("total")) }

    /** Hero and the first feed page are the same upstream recommendation payload. */
    private suspend fun firstRecommendFeed(limit: Int, refresh: Boolean): ItemPage {
        val cacheKey = feedCacheKey("", "", limit)
        if (!refresh) cachedFeed(cacheKey)?.let { return it }
        val gate = synchronized(firstFeedLock) {
            val pending = firstFeedPending
            if (!refresh && pending != null && !pending.isCompleted) pending to false
            else CompletableDeferred<ItemPage>().also { firstFeedPending = it } to true
        }
        val deferred = gate.first
        if (!gate.second) return deferred.await()
        return try {
            val loaded = fetchFeed("", "", limit, refresh)
            rememberFeed(cacheKey, loaded)
            deferred.complete(loaded)
            loaded
        } catch (e: Throwable) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            synchronized(firstFeedLock) {
                if (firstFeedPending === deferred) firstFeedPending = null
            }
        }
    }

    override suspend fun hero(): List<Item> {
        if (!supports(Cap.HERO)) return emptyList()
        // Same canonical first-page size as FeedViewModel.PAGE_SIZE so hero
        // and feed share one payload/cache entry instead of fetching 10 + 12.
        if (record.isHongguoV2Package()) return firstRecommendFeed(FEED_PAGE_SIZE, false).items.take(10)
        return operate(Cap.HERO, JSONObject()) { data ->
            val rows = data.optJSONArray("items") ?: invalidV2("V2 hero requires an items array")
            List(rows.length()) { item(rows.optJSONObject(it) ?: invalidV2("Invalid V2 hero entry")) }
        }
    }

    override suspend fun suggest(q: String): SuggestResult = operate(
        Cap.SUGGEST, JSONObject().put("q", q),
    ) { data -> SuggestResult.from(data) }

    override suspend fun hotSearch(): HotSearchResult = operate(Cap.HOT_SEARCH, JSONObject()) { data ->
        HotSearchResult.from(data)
    }

    override suspend fun searchFiltered(q: String, cursor: String, limit: Int, filter: String): ItemPage {
        if (filter.isBlank()) return search(q, cursor, limit)
        return operate(
            Cap.SEARCH_FILTER,
            JSONObject().put("q", q).put("cursor", cursor).put("limit", limit).put("filter", filter),
        ) { data ->
            ItemPage(items(data, ::item), next(data, cursor), data.optInt("total"))
        }
    }

    override suspend fun person(userId: String): PersonProfile = operate(
        Cap.PERSON, JSONObject().put("user_id", userId),
    ) { data -> PersonProfile.from(data) }

    override suspend fun personWorks(userId: String, cursor: String, limit: Int): ItemPage = operate(
        Cap.PERSON_WORKS,
        JSONObject().put("user_id", userId).put("cursor", cursor).put("limit", limit),
    ) { data -> ItemPage(items(data, ::item), next(data, cursor), data.optInt("total")) }

    override suspend fun rank(
        type: String, sub: String, panel: String, time: String, filter: String,
        cursor: String, limit: Int,
    ): ItemPage = operate(
        Cap.RANK,
        JSONObject().put("type", type).put("sub", sub).put("panel", panel).put("time", time)
            .put("filter", filter).put("cursor", cursor).put("limit", limit),
    ) { data -> ItemPage(items(data, ::item), next(data, cursor), data.optInt("total")) }

    override suspend fun rankMeta(type: String, sub: String): RankMeta = operate(
        Cap.RANK_META, JSONObject().put("type", type).put("sub", sub),
    ) { data -> RankMeta.from(data) }

    override suspend fun newItems(gender: String, cursor: String, limit: Int): ItemPage = operate(
        Cap.NEW, JSONObject().put("gender", gender).put("cursor", cursor).put("limit", limit),
    ) { data -> ItemPage(items(data, ::item), next(data, cursor), data.optInt("total")) }

    override suspend fun category(params: Map<String, String>, cursor: String, limit: Int): ItemPage = operate(
        Cap.CATEGORY,
        JSONObject().put("params", JSONObject(params as Map<*, *>))
            .put("tag", params["tag"].orEmpty()).put("cursor", cursor).put("limit", limit),
    ) { data -> ItemPage(items(data, ::item), next(data, cursor), data.optInt("total")) }

    override suspend fun categoryMeta(tag: String, params: Map<String, String>): List<FilterGroup> = operate(
        Cap.CATEGORY_META,
        JSONObject().put("tag", tag).put("params", JSONObject(params as Map<*, *>)),
    ) { data ->
        val rows = data.optJSONArray("groups") ?: invalidV2("V2 category meta requires groups")
        List(rows.length()) { FilterGroup.from(rows.optJSONObject(it) ?: invalidV2("Invalid V2 filter group")) }
    }

    override suspend fun calendar(date: String, cursor: String): CalendarResult = operate(
        Cap.CALENDAR, JSONObject().put("date", date).put("cursor", cursor),
    ) { data -> CalendarResult.from(data) }

    override suspend fun album(id: String, albumId: String): ItemPage = operate(
        Cap.ALBUM, JSONObject().put("item_id", id).put("album_id", albumId),
    ) { data -> ItemPage(items(data, ::item), next(data, cursor = ""), data.optInt("total")) }

    override suspend fun related(id: String): ItemPage = operate(
        Cap.RELATED, JSONObject().put("item_id", id),
    ) { data -> ItemPage(items(data, ::item), next(data, cursor = ""), data.optInt("total")) }

    override suspend fun relatedWorks(item: Item): RelatedWorks? {
        if (Cap.RELATED_WORKS !in capabilities) return null
        val args = JSONObject().put("item_id", item.id).put("title", item.title)
            .put("cover", item.cover).put("description", item.description)
            .put("episode_count", item.episodeCount)
        val tags = JSONArray()
        item.tags.forEach { tags.put(it) }
        args.put("tags", tags)
        item.extra?.let { extra ->
            extra.opt("content_type")?.let { if (it is Number) args.put("content_type", it.toInt()) }
            extra.optString("category").takeIf { it.isNotBlank() }?.let { args.put("category", it) }
            extra.optJSONObject("related_novel")?.let { args.put("related_novel", JSONObject(it.toString())) }
        }
        return operate(Cap.RELATED_WORKS, args) { data -> RelatedWorks.from(data) }
    }

    override suspend fun danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int): DanmakuPage =
        danmaku(itemId, episodeId, durationSec, offsetSec, "")

    override suspend fun danmaku(
        itemId: String, episodeId: String, durationSec: Int, offsetSec: Int, cursor: String,
    ): DanmakuPage = operate(
        Cap.DANMAKU,
        JSONObject().put("item_id", itemId).put("episode_id", episodeId)
            .put("duration_sec", durationSec).put("offset_sec", offsetSec)
            .put("cursor", cursor),
    ) { data -> DanmakuPage.from(data) }

    override suspend fun comments(
        itemId: String, episodeId: String, kind: String, cursor: String, limit: Int,
    ): CommentPage = operate(
        Cap.COMMENTS,
        JSONObject().put("item_id", itemId).put("episode_id", episodeId)
            .put("kind", kind).put("cursor", cursor).put("limit", limit),
    ) { data -> CommentPage.from(data) }

    override suspend fun replies(
        itemId: String, commentId: String, episodeId: String, kind: String, cursor: String, limit: Int,
    ): CommentPage = operate(
        Cap.COMMENTS_REPLY,
        JSONObject().put("item_id", itemId).put("episode_id", episodeId).put("kind", kind)
            .put("comment_id", commentId).put("cursor", cursor).put("limit", limit),
    ) { data -> CommentPage.from(data) }

    override suspend fun search(q: String, cursor: String, limit: Int): ItemPage = operate(
        Cap.SEARCH, JSONObject().put("q", q).put("cursor", cursor).put("limit", limit),
    ) { data ->
        ItemPage(items(data, ::item), next(data, cursor), data.optInt("total"))
    }

    override suspend fun detail(id: String): Item {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            detailCache[id]?.takeIf { now - it.first in 0..DETAIL_CACHE_MS }?.let { return it.second }
        }
        val loaded = operate(Cap.DETAIL, JSONObject().put("item_id", id), ::item)
        synchronized(cacheLock) {
            detailCache[id] = now to loaded
            trimCache(detailCache)
        }
        return loaded
    }

    override suspend fun episodes(id: String, cursor: String): EpisodePage {
        val key = "$id|$cursor"
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            episodeCache[key]?.takeIf { now - it.first in 0..DETAIL_CACHE_MS }?.let { return it.second }
        }
        val loaded = operate(
            Cap.EPISODES, JSONObject().put("item_id", id).put("cursor", cursor),
        ) { data ->
            EpisodePage(items(data) { episode ->
                episode.put("id", fieldId(episode, "episode_id"))
                Episode.from(episode)
            }, next(data, cursor))
        }
        synchronized(cacheLock) {
            episodeCache[key] = now to loaded
            trimCache(episodeCache)
        }
        return loaded
    }

    private fun <T> trimCache(cache: LinkedHashMap<String, Pair<Long, T>>) {
        while (cache.size > CACHE_ENTRIES) {
            val oldest = cache.entries.iterator()
            if (oldest.hasNext()) { oldest.next(); oldest.remove() } else break
        }
    }

    private fun decodeFollowCursor(cursor: String): FollowCursorState {
        if (!cursor.startsWith("fg:")) return FollowCursorState("", "", false, false)
        return runCatching {
            val bytes = android.util.Base64.decode(
                cursor.removePrefix("fg:"),
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP,
            )
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            FollowCursorState(
                follow = json.optString("f"),
                reserve = json.optString("r"),
                followDone = json.optBoolean("fd"),
                reserveDone = json.optBoolean("rd"),
            )
        }.getOrElse { FollowCursorState("", "", false, false) }
    }

    private fun encodeFollowCursor(
        follow: String,
        reserve: String,
        followDone: Boolean,
        reserveDone: Boolean,
    ): String {
        val json = JSONObject()
            .put("f", follow)
            .put("r", reserve)
            .put("fd", followDone)
            .put("rd", reserveDone)
            .toString()
        val bytes = android.util.Base64.encode(
            json.toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP,
        )
        return "fg:" + String(bytes, Charsets.US_ASCII)
    }

    private data class FollowCursorState(
        val follow: String,
        val reserve: String,
        val followDone: Boolean,
        val reserveDone: Boolean,
    )

    private fun v2Page(data: JSONObject, cursor: String): ItemPage =
        ItemPage(items(data, ::item), next(data, cursor), data.optInt("total"))

    override suspend fun stats(ids: List<String>, vid: String): Map<String, ItemStats> {
        if (ids.isEmpty()) return emptyMap()
        val input = JSONArray()
        ids.take(4).forEach { input.put(it) }
        val data = operate(Cap.STATS, JSONObject().put("ids", input).put("vid", vid)) { it }
        val stats = data.optJSONObject("stats") ?: return emptyMap()
        val out = LinkedHashMap<String, ItemStats>()
        val keys = stats.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            stats.optJSONObject(key)?.let { ItemStats.from(it) }?.let { out[key] = it }
        }
        return out
    }

    private fun clearCaches() {
        synchronized(cacheLock) {
            detailCache.clear()
            episodeCache.clear()
            feedCache.clear()
        }
        emojiCache = null
        synchronized(firstFeedLock) { firstFeedPending = null }
        synchronized(feedPageLock) { feedPagePending.clear() }
    }

    override suspend fun setLike(itemId: String, liked: Boolean, episodeId: String) {
        val args = JSONObject().put("item_id", itemId).put("liked", liked)
        if (episodeId.isNotBlank()) args.put("episode_id", episodeId)
        operate(Cap.LIKE, args) { }
        clearCaches()
    }

    override suspend fun setFavorite(itemId: String, favorite: Boolean) {
        operate(Cap.FAVORITE, JSONObject().put("item_id", itemId).put("favorite", favorite)) { }
        clearCaches()
    }

    override suspend fun setFollow(itemId: String, followed: Boolean) {
        operate(Cap.FOLLOW, JSONObject().put("item_id", itemId).put("followed", followed)) { }
        clearCaches()
    }

    override suspend fun setReservation(itemId: String, reserve: Boolean) {
        operate(Cap.RESERVE, JSONObject().put("item_id", itemId).put("reserve", reserve)) { }
        clearCaches()
    }

    override suspend fun deleteReservations(itemIds: List<String>, online: Boolean) {
        val arr = JSONArray()
        itemIds.forEach { arr.put(it) }
        operateAs(Cap.RESERVE, "reserve_delete", JSONObject().put("item_ids", arr).put("online", online)) { }
        clearCaches()
    }

    override suspend fun favorites(cursor: String, limit: Int): ItemPage =
        operateAs(Cap.FAVORITE, "favorites", JSONObject().put("cursor", cursor).put("limit", limit)) { v2Page(it, cursor) }

    override suspend fun history(cursor: String, limit: Int): ItemPage =
        operate(Cap.HISTORY, JSONObject().put("cursor", cursor).put("limit", limit)) { v2Page(it, cursor) }

    override suspend fun likes(cursor: String, limit: Int): ItemPage =
        operateAs(Cap.LIKE, "likes", JSONObject().put("cursor", cursor).put("limit", limit)) { v2Page(it, cursor) }

    override suspend fun follows(cursor: String, limit: Int): ItemPage =
        operateAs(Cap.FOLLOW, "follows", JSONObject().put("cursor", cursor).put("limit", limit)) { v2Page(it, cursor) }

    override suspend fun reservations(cursor: String, limit: Int): ItemPage {
        if (cursor.startsWith("o:")) {
            val inner = cursor.removePrefix("o:")
            val page = operateAs(
                Cap.RESERVE, "reservations",
                JSONObject().put("cursor", inner).put("limit", limit).put("online", true),
            ) { v2Page(it, inner) }
            return ItemPage(page.items, if (page.next.isBlank()) "" else "o:${page.next}", page.total)
        }
        val first = operateAs(
            Cap.RESERVE, "reservations",
            JSONObject().put("cursor", cursor).put("limit", limit),
        ) { v2Page(it, cursor) }
        if (!first.next.startsWith("o:")) return first
        val onlineCursor = first.next.removePrefix("o:")
        val online = operateAs(
            Cap.RESERVE, "reservations",
            JSONObject().put("cursor", onlineCursor).put("limit", limit).put("online", true),
        ) { v2Page(it, onlineCursor) }
        return ItemPage(
            items = (first.items + online.items).distinctBy { it.id },
            next = if (online.next.isBlank()) "" else "o:${online.next}",
            total = first.total + online.total,
        )
    }

    override suspend fun reservationsByState(online: Boolean, cursor: String, limit: Int): ItemPage =
        operateAs(
            Cap.RESERVE, "reservations",
            JSONObject().put("cursor", cursor).put("limit", limit).put("online", online),
        ) { v2Page(it, cursor) }

    override suspend fun sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int): String =
        operateAs(
            Cap.DANMAKU_SEND, "danmaku_send",
            JSONObject().put("item_id", itemId).put("episode_id", episodeId)
                .put("text", text).put("offset_sec", offsetSec),
        ) { data -> data.optString("id") }

    override suspend fun addComment(
        itemId: String, episodeId: String, kind: String, text: String, offsetSec: Int,
    ): String = operateAs(
        Cap.COMMENTS, "comment_add",
        JSONObject().put("item_id", itemId).put("episode_id", episodeId)
            .put("kind", kind).put("text", text).put("offset_sec", offsetSec),
    ) { data -> data.optString("id") }

    override suspend fun replyComment(
        itemId: String, commentId: String, episodeId: String, kind: String, text: String,
    ): String = operateAs(
        Cap.COMMENTS_REPLY, "comment_reply",
        JSONObject().put("item_id", itemId).put("episode_id", episodeId)
            .put("comment_id", commentId).put("kind", kind).put("text", text),
    ) { data -> data.optString("id") }

    override suspend fun deleteComment(commentId: String, kind: String) {
        operateAs(
            Cap.COMMENTS_DELETE, "comment_delete",
            JSONObject().put("comment_id", commentId).put("kind", kind),
        ) { }
    }

    override suspend fun likeComment(
        commentId: String, liked: Boolean, kind: String, itemId: String, episodeId: String,
    ) {
        operateAs(
            Cap.COMMENTS_LIKE, "comment_like",
            JSONObject().put("comment_id", commentId).put("liked", liked).put("kind", kind)
                .put("item_id", itemId).put("episode_id", episodeId),
        ) { }
    }

    override suspend fun emoticons(): List<Emoticon> = operateAs(
        Cap.EMOTICONS, "emoticons",
        JSONObject().put("search_type", 2).put("count", 50).put("offset", 0),
    ) { data -> items(data) { Emoticon.from(it) } }

    override suspend fun reportComment(commentId: String, kind: String, reasonId: String, reason: String) {
        operateAs(
            Cap.REPORT, "report_comment",
            JSONObject().put("comment_id", commentId).put("kind", kind)
                .put("reason_id", reasonId).put("reason", reason),
        ) { }
    }

    override suspend fun uploadCommentPicture(filename: String, base64: String): String =
        operateAs(
            Cap.UPLOAD_PICTURE, "upload_picture",
            JSONObject().put("filename", filename).put("data_base64", base64),
        ) { data -> data.optString("url") }

    private var emojiCache: Map<String, String>? = null

    override suspend fun emojis(): Map<String, String> {
        emojiCache?.let { return it }
        val data = operateAs(Cap.EMOJIS, "emojis", JSONObject()) { it }
        val out = LinkedHashMap<String, String>()
        val map = data.optJSONObject("map")
        if (map != null) {
            val keys = map.keys()
            while (keys.hasNext() && out.size < 512) {
                val key = keys.next()
                val url = map.optString(key).trim()
                if (key.length in 3..16 && key.startsWith("[") && key.endsWith("]") && url.startsWith("https://")) {
                    out[key] = url
                }
            }
        }
        if (out.isNotEmpty()) emojiCache = out
        return out
    }

    override suspend fun shareLink(itemId: String, episodeId: String): String =
        operate("share", JSONObject().put("item_id", itemId).put("episode_id", episodeId)) { data ->
            data.optString("link").trim().takeIf { it.isNotEmpty() } ?: invalidV2("V2 share response is missing link")
        }

    override suspend fun saveProgress(
        itemId: String,
        episodeId: String,
        episodeIndex: Int,
        positionSec: Long,
        durationSec: Long,
    ) {
        if (!account.loggedIn || itemId.isBlank() || episodeId.isBlank()) return
        operate(
            Cap.PROGRESS,
            JSONObject().put("item_id", itemId).put("episode_id", episodeId)
                .put("episode_index", episodeIndex.coerceAtLeast(0))
                .put("position_sec", positionSec.coerceAtLeast(0))
                .put("duration_sec", durationSec.coerceAtLeast(0)),
        ) { }
    }

    override suspend fun uiPage(args: JSONObject): JSONObject =
        operate("ui_page", args) { it }

    override suspend fun play(request: PlayRequest): MediaPlan {
        if (request.transcode) unsupportedV2Play("V2 does not support transcoding")
        if (request.itemId.isBlank() || request.episodeId.isBlank() || request.maxHeight < 0) {
            invalidV2("Invalid V2 play arguments")
        }
        val args = JSONObject()
            .put("item_id", request.itemId).put("episode_id", request.episodeId)
            .put("quality", request.quality).put("max_height", request.maxHeight)
            .put("prewarm", request.prewarm).put("skip_warm", request.skipWarm).put("preview", request.preview)
        if (request.contentType.isNotBlank()) args.put("content_type", request.contentType)
        if (Cap.PLAY !in capabilities) {
            throw SourceException("V2 operation is unavailable: play", kind = SourceException.Kind.UNSUPPORTED)
        }
        ensureCompiled()
        // Older scripts may predate manifest.policy. The play steps already send the
        // CDN-required headers for their playlist/media probes; reuse those safe
        // host-fixed headers when the manifest does not declare media_headers.
        val captured = LinkedHashMap<String, String>()
        val execute: suspend () -> MediaPlan = {
            bounded { runtime, job, deadline ->
                val data = runOperation(runtime, "play", args, job, deadline, onRequest = { req ->
                    mergeMediaHeaders(captured, req)
                })
                decodeDirectPlay(
                    data, record.id, request, plugin.policy,
                    mediaHeaders = plugin.mediaHeaders.ifEmpty { captured.toMap() },
                )
            }
        }
        return if (cachedDevice == null) deviceRegisterMutex.withLock { execute() } else execute()
    }

    private fun mergeMediaHeaders(into: MutableMap<String, String>, request: LocalJsV2Request) {
        for ((name, value) in request.headers) {
            val canonical = FALLBACK_MEDIA_HEADERS[name.lowercase(Locale.ROOT)] ?: continue
            if (value.isNotBlank() && value.length <= 2048 && value.all { it in ' '..'~' }) {
                into[canonical] = value
            }
        }
    }


    override fun acceptBrowserSmsAccount(user: AccountUser) {
        account = user
    }

    override suspend fun loginQr(): LoginQr = authRuntime?.createQr() ?: unsupported("auth")

    override suspend fun loginQrStatus(token: String): LoginStatus {
        val auth = authRuntime ?: unsupported("auth")
        val poll = auth.pollQr(token)
        val candidate = poll.candidate
        if (poll.status == "confirmed" && candidate != null) {
            return try {
                val user = finishLogin(candidate)
                LoginStatus("confirmed", "登录成功", true, user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoginStatus("failed", e.message ?: "登录失败", false, null)
            }
        }
        return LoginStatus(poll.status, poll.description, false, null)
    }

    override suspend fun accountInfo(): AccountUser {
        val auth = authRuntime ?: return account
        val saved = auth.session() ?: run { account = AccountUser.GUEST; return AccountUser.GUEST }
        return try {
            val user = verifyCandidate(V2AuthCandidate(saved.cookie, saved.token, saved.userId, saved.userName, saved.avatar))
            if (user.loggedIn) {
                auth.saveSession(V2AuthSession(saved.cookie, saved.token, user.userId, user.userName, user.avatar))
                account = user
                user
            } else {
                auth.clearSession()
                account = AccountUser.GUEST
                AccountUser.GUEST
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            account
        }
    }

    override suspend fun logout() {
        authRuntime?.clearSession()
        account = AccountUser.GUEST
        clearCaches()
    }

    override suspend fun sendSmsCode(mobile: String): String =
        authRuntime?.sendSmsCode(mobile) ?: unsupported("auth")

    override suspend fun smsCodeLogin(mobile: String, code: String): AccountUser {
        val auth = authRuntime ?: unsupported("auth")
        return finishLogin(auth.smsLogin(mobile, code))
    }

    override suspend fun createSmsLogin(): SmsLoginSession = authRuntime?.createBrowserSession() ?: unsupported("auth")

    override suspend fun smsLoginStatus(sessionId: String): LoginStatus {
        val auth = authRuntime ?: unsupported("auth")
        val poll = auth.pollBrowser(sessionId)
        if (poll.status == "confirmed" && poll.candidate != null) {
            return try {
                val user = finishLogin(poll.candidate)
                LoginStatus("confirmed", "登录成功", true, user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoginStatus("failed", e.message ?: "登录失败", false, null)
            }
        }
        val user = if (poll.userId.isNotBlank() || poll.userName.isNotBlank()) {
            AccountUser(true, poll.userId, poll.userName, poll.avatar)
        } else null
        return LoginStatus(poll.status, poll.description, false, user)
    }

    override suspend fun browserSmsAccount(): AccountUser = accountInfo()

    private suspend fun verifyCandidate(candidate: V2AuthCandidate): AccountUser {
        ensureCompiled()
        val authJson = JSONObject().put("cookie", candidate.cookie).put("token", candidate.token)
        val data = bounded { runtime, job, deadline ->
            runOperation(runtime, "account", JSONObject(), job, deadline, authOverride = authJson)
        }
        return AccountUser.from(data)
    }

    private suspend fun finishLogin(candidate: V2AuthCandidate): AccountUser {
        val runtime = authRuntime ?: unsupported("auth")
        var explicitInvalid = false
        var lastError: String? = null
        for (attempt in 0 until 3) {
            try {
                val user = verifyCandidate(candidate)
                if (user.loggedIn) {
                    runtime.saveSession(V2AuthSession(candidate.cookie, candidate.token, user.userId, user.userName, user.avatar))
                    account = user
                    clearCaches()
                    return user
                }
                explicitInvalid = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message
            }
            if (attempt < 2) delay(350L * (attempt + 1))
        }
        if (explicitInvalid) throw SourceException("登录态未通过校验，请重试", kind = SourceException.Kind.BUSINESS)
        if (candidate.cookie.isNotBlank() || candidate.token.isNotBlank()) {
            val saved = AccountUser(true, candidate.userId, candidate.userName, candidate.avatar)
            runtime.saveSession(V2AuthSession(candidate.cookie, candidate.token, saved.userId, saved.userName, saved.avatar))
            account = saved
            clearCaches()
            return saved
        }
        throw SourceException(lastError ?: "登录失败", kind = SourceException.Kind.BUSINESS)
    }

    private suspend fun <T : Any> operate(operation: String, args: JSONObject, decode: (JSONObject) -> T): T =
        operateAs(operation, operation, args, decode)

    private suspend fun <T : Any> operateAs(
        capability: String,
        operation: String,
        args: JSONObject,
        decode: (JSONObject) -> T,
    ): T {
        if (capability !in capabilities) {
            throw SourceException("V2 operation is unavailable: $operation", kind = SourceException.Kind.UNSUPPORTED)
        }
        ensureCompiled()
        val execute: suspend () -> T = {
            bounded { runtime, job, deadline ->
                val data = runOperation(runtime, operation, args, job, deadline)
                decode(data)
            }
        }
        return if (cachedDevice == null) deviceRegisterMutex.withLock { execute() } else execute()
    }

    private suspend fun runOperation(
        runtime: LocalJsV2Runtime, operation: String, args: JSONObject, job: Job, deadline: Long,
        authOverride: JSONObject? = null,
        onRequest: ((LocalJsV2Request) -> Unit)? = null,
    ): JSONObject {
        val argsJson = args.toString()
        if (utf8Length(argsJson) > limits.requestBytes) invalidV2("V2 arguments exceed the input limit")
        val startArgs = JSONObject(argsJson)
        val deviceText = cachedDeviceText
        if (deviceText.isNotEmpty()) startArgs.put("__device", JSONObject(deviceText))
        if (operation != "play") {
            val authJson = authOverride ?: authRuntime?.session()?.let {
                JSONObject().put("cookie", it.cookie).put("token", it.token)
                    .put("user_id", it.userId)
            }
            if (authJson != null && (authJson.optString("cookie").isNotEmpty() || authJson.optString("token").isNotEmpty())) {
                startArgs.put("__auth", JSONObject(authJson.toString()))
            }
            startArgs.put("__parallel", true)
            // Capability flags are scoped to operations that use them so small
            // operations keep compact arguments and strict byte budgets.
            if (operation == "danmaku") startArgs.put("__danmaku_cursor", true)
            if (operation == "feed" || operation == "hero") startArgs.put("__feed_fast", true)
        }
        val startJson = startArgs.toString()
        if (utf8Length(startJson) > limits.requestBytes) invalidV2("V2 arguments exceed the input limit")
        var step = runtime.start(operation, startJson)
        rememberDevice(step)
        var requests = 0
        var requestBytes = limits.requestBytes
        var responseBytes = limits.responseBytes
        while (true) {
            job.ensureActive()
            remaining(deadline)
            when (step.opt("type")) {
                "result" -> return step.optJSONObject("data") ?: invalidV2("V2 result must contain a data object")
                "error" -> throw scriptError(step)
                "http" -> {
                    if (++requests > limits.maxRequests) invalidV2("V2 request count budget exceeded")
                    val rawRequest = step.optJSONObject("request") ?: invalidV2("V2 step is missing HTTP request")
                    val state = step.optJSONObject("state") ?: invalidV2("V2 HTTP step requires an object state")
                    val (validated, bytes) = plugin.policy.validate(rawRequest, requestBytes)
                    requestBytes -= bytes
                    val request = withEch(validated)
                    onRequest?.invoke(request)
                    val response = plugin.transport.execute(request, remaining(deadline), responseBytes)
                    job.ensureActive()
                    remaining(deadline)
                    requireV2ResponseStatus(response.status)
                    val bodyBytes = utf8Length(response.body)
                    if (bodyBytes > responseBytes) invalidV2("V2 response byte budget exceeded")
                    responseBytes -= bodyBytes
                    step = runtime.resume(state, response)
                    rememberDevice(step)
                }
                "parallel" -> {
                    val rawRequests = step.optJSONArray("requests")
                        ?: invalidV2("V2 parallel step is missing requests")
                    val state = step.optJSONObject("state")
                        ?: invalidV2("V2 parallel step requires an object state")
                    val count = rawRequests.length()
                    if (count !in 1..8) invalidV2("V2 parallel request count is out of range")
                    if (requests + count > limits.maxRequests) invalidV2("V2 request count budget exceeded")
                    requests += count
                    val prepared = ArrayList<LocalJsV2Request>(count)
                    for (index in 0 until count) {
                        val rawRequest = rawRequests.optJSONObject(index)
                            ?: invalidV2("V2 parallel step has an invalid request")
                        val (validated, bytes) = plugin.policy.validate(rawRequest, requestBytes)
                        requestBytes -= bytes
                        val request = withEch(validated)
                        onRequest?.invoke(request)
                        prepared.add(request)
                    }
                    val timeoutNanos = remaining(deadline)
                    // Give every request a fair share of the remaining response
                    // budget so concurrent untrusted requests stay memory-bounded.
                    val perResponseCap = (responseBytes / count).coerceAtLeast(1)
                    val responses = coroutineScope {
                        prepared.map { request ->
                            async {
                                try {
                                    val response = plugin.transport.execute(request, timeoutNanos, perResponseCap)
                                    requireV2ResponseStatus(response.status)
                                    response
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: SourceException) {
                                    if (e.kind == SourceException.Kind.TIMEOUT && System.nanoTime() >= deadline) throw e
                                    LocalJsV2Response(0, "")
                                } catch (_: Exception) {
                                    LocalJsV2Response(0, "")
                                }
                            }
                        }.awaitAll()
                    }
                    job.ensureActive()
                    remaining(deadline)
                    var consumed = 0L
                    for (response in responses) {
                        val bodyBytes = utf8Length(response.body)
                        if (bodyBytes > perResponseCap || consumed + bodyBytes > responseBytes) {
                            invalidV2("V2 response byte budget exceeded")
                        }
                        consumed += bodyBytes
                    }
                    responseBytes -= consumed.toInt()
                    step = runtime.resumeParallel(state, responses)
                    rememberDevice(step)
                }
                else -> invalidV2("Unknown V2 step type")
            }
        }
    }

    private fun rememberDevice(step: JSONObject) {
        val d = step.optJSONObject("state")?.optJSONObject("d") ?: return
        val id = d.opt("DeviceID") as? String ?: return
        val iid = d.opt("InstallID") as? String ?: return
        if (id.isBlank() || iid.isBlank() || id == "0" || iid == "0") return
        val keys = arrayOf(
            "DeviceID", "InstallID", "DeviceToken", "KlinkEGDI", "TTReq", "CDID", "OpenUDID",
            "ClientUDID", "OAID", "ReqID", "Channel", "DeviceBrand", "DeviceModel", "DeviceType",
            "OSVersion", "OSAPI", "Resolution", "DisplayRes", "DPI", "Build", "StoreRegion", "StoreRegionSrc",
        )
        val next = JSONObject()
        for (key in keys) {
            val value = d.opt(key)
            if (value != null && value != JSONObject.NULL) next.put(key, value.toString().take(2048))
        }
        val nextText = next.toString()
        val changed = cachedDeviceText != nextText
        cachedDevice = next
        cachedDeviceText = nextText
        if (changed) authRuntime?.saveDevice(next)
    }

    /** UTF-8 byte length without allocating a copy for multi-MB payloads. */
    private fun utf8Length(text: String): Int {
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.code < 0x80 -> bytes += 1
                c.code < 0x800 -> bytes += 2
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    bytes += 4
                    i++
                }
                else -> bytes += 3
            }
            i++
        }
        return bytes
    }

    private suspend fun <T : Any> bounded(block: suspend (LocalJsV2Runtime, Job, Long) -> T): T {
        // ECH + manual Cloudflare verification can take minutes; keep the
        // existing bounded budget while the declared host is on ECH.
        val totalMillis = if (echDomains.isNotEmpty()) maxOf(limits.totalMillis, 210_000L) else limits.totalMillis
        val deadline = System.nanoTime() + totalMillis * 1_000_000L
        return withTimeoutOrNull(totalMillis) {
            withContext(Dispatchers.Default) {
                val job = checkNotNull(coroutineContext[Job])
                block(
                    LocalJsV2Runtime(limits, job, deadline, compiledScript, record.packageSha256),
                    job,
                    deadline,
                ).also { remaining(deadline) }
            }
        } ?: throw deadlineExceeded()
    }

    private fun remaining(deadline: Long): Long = (deadline - System.nanoTime()).also {
        if (it <= 0L) throw deadlineExceeded()
    }

    private fun deadlineExceeded() = SourceException("V2 operation deadline exceeded", kind = SourceException.Kind.TIMEOUT)

    private fun withEch(request: LocalJsV2Request): LocalJsV2Request {
        if (request.ech || echDomains.isEmpty()) return request
        val host = request.url.host.lowercase(Locale.ROOT).trimEnd('.')
        val enabled = echDomains.any { domain -> host == domain || host.endsWith(".$domain") }
        return if (enabled) request.copy(ech = true, echFallback = echFallback) else request
    }

    private fun readManifest(json: JSONObject): SourceManifest {
        val id = json.opt("id") as? String ?: invalidV2("Missing V2 manifest id")
        val name = json.opt("name") as? String ?: invalidV2("Missing V2 manifest name")
        val caps = json.optJSONArray("capabilities") ?: invalidV2("Missing V2 manifest capabilities")
        val capabilities = (0 until caps.length()).map { caps.opt(it) as? String }
        if (json.opt("protocol") != "2" ||
            !(record.id == id || record.id.startsWith("${id}_")) || !SOURCE_ID.matches(id) ||
            name.isBlank() || name.length > 256 || capabilities.isEmpty() ||
            capabilities.any { it !in V2_CAPABILITIES } || capabilities.toSet().size != capabilities.size
        ) invalidV2("Invalid V2 manifest or source ID")
        val policyJson = json.optJSONObject("policy")
        if (policyJson != null) {
            val parsedPolicy = LocalJsV2HttpPolicy.fromManifest(policyJson)
            plugin.policy = plugin.hostPolicy.intersect(parsedPolicy.policy)
            if (parsedPolicy.mediaHeaders.isNotEmpty()) plugin.mediaHeaders = parsedPolicy.mediaHeaders
        }
        val echJson = json.optJSONObject("ech")
        var declaredEch: Set<String> = emptySet()
        var declaredFallback = true
        if (echJson != null && echJson.optBoolean("enabled", false)) {
            val domains = echJson.optJSONArray("domains")
            if (domains == null || domains.length() !in 1..16) invalidV2("Invalid V2 manifest ech domains")
            val parsed = LinkedHashSet<String>()
            for (index in 0 until domains.length()) {
                val domain = (domains.opt(index) as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (!ECH_DOMAIN.matches(domain) || !plugin.policy.hostAllowed(domain)) {
                    invalidV2("Invalid V2 manifest ech domain")
                }
                parsed.add(domain)
            }
            declaredEch = parsed
            if (echJson.has("fallback")) {
                declaredFallback = echJson.opt("fallback") as? Boolean
                    ?: invalidV2("Invalid V2 manifest ech fallback")
            }
        }
        if (declaredEch.isNotEmpty() && !plugin.transport.supportsEch()) {
            invalidV2("V2 ECH transport is not configured for this plugin")
        }
        echDomains = declaredEch
        echFallback = declaredFallback
        val uiRoot = json.optJSONObject("ui")
        uiJsonText = uiRoot?.toString().orEmpty()
        if (uiRoot != null) {
            val parsed = UIManifest.from(uiRoot)
            val navigation = parsed.navigation.mapNotNull { group ->
                val items = group.items.filter { item ->
                    item.title.length in 1..32 && item.page.length in 1..64 &&
                        item.params.size <= 12 &&
                        item.params.all { (key, value) -> key.length <= 64 && value.length <= 1024 }
                }.map { item ->
                    NavItem(item.title, item.icon.take(32), item.page, item.params, emptyList())
                }.take(16)
                if (items.isEmpty()) null else NavGroup(group.title.take(32), group.icon.take(32), items)
            }.take(12)
            val tabs = if (Cap.FEED in capabilities) {
                parsed.homeTabs.filter {
                    !it.requiresAuth && it.categoryTag.isBlank() && it.channel.length <= 64 && it.title.length in 1..32
                }.take(8)
            } else emptyList()
            uiManifest = UIManifest(
                navigation = navigation,
                homeTabs = tabs,
                defaultPage = parsed.defaultPage.take(64),
                labels = parsed.labels.filterKeys { it.length <= 64 },
                newGenderTabs = parsed.newGenderTabs,
                display = parsed.display,
            )
        }
        val raw = JSONObject().put("id", id).put("name", name)
            .put("version", json.optString("version"))
            .put("protocol", "2").put("capabilities", caps)
        if (jsonMarksAdult(json)) raw.put("adult", true)
        if (echJson != null) raw.put("ech", echJson)
        if (policyJson != null) raw.put("policy", policyJson)
        val shortDrama = json.optBoolean("short_drama", false) ||
            json.optJSONObject("extra")?.optBoolean("short_drama", false) == true
        if (shortDrama) raw.put("short_drama", true)
        return SourceManifest.from(raw)
    }

    private fun scriptError(step: JSONObject): SourceException {
        val code = step.opt("code") as? String ?: invalidV2("V2 error requires a string code")
        val message = step.opt("message") as? String ?: invalidV2("V2 error requires a string message")
        if (code.isBlank() || code.length > 64 || message.length > 512) invalidV2("Invalid V2 error")
        val kind = if (code == "unsupported") SourceException.Kind.UNSUPPORTED else SourceException.Kind.BUSINESS
        val numeric = if (code == "unauthorized" || code == "auth") 401 else 0
        return SourceException(message, code = numeric, kind = kind, protocolCode = code)
    }

    private fun next(data: JSONObject, cursor: String): String {
        val hasMore = data.opt("has_more") as? Boolean ?: invalidV2("V2 page requires boolean has_more")
        if (!hasMore) return ""
        val next = data.opt("next_cursor") as? String ?: invalidV2("V2 page is missing next_cursor")
        if (next.isBlank()) invalidV2("V2 next_cursor must not be empty")
        return next.takeUnless { it == cursor }.orEmpty()
    }

    private fun <T> items(data: JSONObject, convert: (JSONObject) -> T): List<T> {
        val items: JSONArray = data.optJSONArray("items") ?: invalidV2("V2 page requires an items array")
        return List(items.length()) { convert(items.optJSONObject(it) ?: invalidV2("Invalid V2 catalog entry")) }
    }

    private fun item(data: JSONObject): Item = Item.from(data.put("id", fieldId(data, "item_id")))

    private fun fieldId(data: JSONObject, alias: String): String =
        ((data.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: (data.opt(alias) as? String))
            ?.takeIf { it.isNotBlank() } ?: invalidV2("Missing V2 catalog ID")

    private class CompiledCacheEntry(val compiled: LocalJsV2Compiled, val manifestJson: String)

    companion object {
        /** Safe request headers a legacy play step sent for its own media probes. */
        private val FALLBACK_MEDIA_HEADERS = mapOf(
            "user-agent" to "User-Agent",
            "accept" to "Accept",
            "accept-language" to "Accept-Language",
            "referer" to "Referer",
            "origin" to "Origin",
        )

        /** Cheap check used to defer reading the script file on cached cold starts. */
        internal fun recordHasManifestCache(record: SourceRecord): Boolean {
            if (record.manifestJson.isBlank() || record.packageSha256.isBlank()) return false
            return runCatching {
                val root = JSONObject(record.manifestJson)
                root.optInt("v2_cache") == 1 &&
                    root.optString("script_sha").equals(record.packageSha256, ignoreCase = true) &&
                    root.optJSONObject("manifest") != null
            }.getOrDefault(false)
        }

        private const val DETAIL_CACHE_MS = 5 * 60 * 1000L
        private const val FEED_CACHE_MS = 60 * 1000L
        private const val FEED_PAGE_SIZE = 12 // Keep in sync with FeedViewModel.PAGE_SIZE.
        private const val CACHE_ENTRIES = 16
        private const val COMPILED_CACHE_ENTRIES = 2
        private val compiledCacheLock = Any()
        private val compiledCache = object : LinkedHashMap<String, CompiledCacheEntry>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CompiledCacheEntry>?): Boolean =
                size > COMPILED_CACHE_ENTRIES
        }

        private fun cachedCompiled(scriptSha: String): CompiledCacheEntry? =
            synchronized(compiledCacheLock) { compiledCache[scriptSha] }

        private fun storeCompiled(scriptSha: String, compiled: LocalJsV2Compiled, manifestJson: String) {
            synchronized(compiledCacheLock) {
                compiledCache[scriptSha] = CompiledCacheEntry(compiled, manifestJson)
            }
        }

        /** Test hook: the install/update probe and active adapter share one compile per script SHA. */
        internal fun hasCompiledCache(scriptSha: String): Boolean =
            synchronized(compiledCacheLock) { compiledCache.containsKey(scriptSha.lowercase()) }

        private val SOURCE_ID = Regex("[A-Za-z0-9._-]{1,64}")
        private val ECH_DOMAIN = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+")
        val V2_CAPABILITIES = setOf(
            Cap.UI_PAGE,
            Cap.SEARCH, Cap.DETAIL, Cap.EPISODES, Cap.PLAY,
            Cap.FEED, Cap.HERO, Cap.SUGGEST, Cap.RANK, Cap.RANK_META, Cap.NEW,
            Cap.CATEGORY, Cap.CATEGORY_META, Cap.CALENDAR, Cap.ALBUM, Cap.RELATED,
            Cap.COMMENTS, Cap.COMMENTS_REPLY, Cap.DANMAKU,
            Cap.HOT_SEARCH, Cap.SEARCH_FILTER, Cap.PERSON, Cap.PERSON_WORKS,
            Cap.AUTH, Cap.RELATED_WORKS, Cap.LIKE, Cap.FAVORITE,
            Cap.FOLLOW, Cap.RESERVE, Cap.HISTORY, Cap.PROGRESS, Cap.SHARE,
            Cap.COMMENTS_LIKE, Cap.COMMENTS_DELETE, Cap.DANMAKU_SEND, Cap.EMOTICONS,
            Cap.REPORT, Cap.UPLOAD_PICTURE, Cap.DOWNLOAD, Cap.EMOJIS,
        )

        /** Capabilities the built-in Hongguo V2 flow expects; it uses native home pages, not ui_page. */
        val HONGGUO_V2_REQUIRED_CAPABILITIES = V2_CAPABILITIES - Cap.UI_PAGE
    }
}
