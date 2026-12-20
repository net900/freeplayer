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
import cn.freeplayer.mini.core.model.PersonProfile
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.RelatedWorks
import cn.freeplayer.mini.core.model.SmsLoginSession
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.SuggestResult
import cn.freeplayer.mini.core.model.UIManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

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
) {
    /** Offline fixture tests keep the original three-argument shape. */
    constructor(script: String, allowedOrigins: Set<String>, transport: LocalJsV2Transport) :
        this({ script }, allowedOrigins, setOf("accept", "content-type"), emptySet(), emptySet(), transport)

    internal val policy = LocalJsV2HttpPolicy(allowedOrigins, allowedHeaders, mediaDomains, requestDomains)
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
    LocalJsSource(record, loadLegacy(), http, onRecordChanged)
}

internal class LocalJsV2Source(
    record: SourceRecord,
    private val plugin: LocalJsV2Plugin,
    private val limits: LocalJsV2Limits = LocalJsV2Limits(),
    private val loadScript: suspend () -> String = plugin.loadScript,
) : SourceAdapter {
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
    @Volatile
    private var cachedDevice: JSONObject? = null
    @Volatile
    private var compiledScript: LocalJsV2Compiled? = null
    private val deviceRegisterMutex = kotlinx.coroutines.sync.Mutex()
    private val cacheLock = Any()
    private val detailCache = LinkedHashMap<String, Pair<Long, Item>>()
    private val episodeCache = LinkedHashMap<String, Pair<Long, EpisodePage>>()
    private val feedCache = LinkedHashMap<String, Pair<Long, ItemPage>>()
    private val firstFeedLock = Any()
    private var firstFeedPending: CompletableDeferred<ItemPage>? = null
    override val capabilities: Set<String> get() = manifest?.capabilities.orEmpty()

    override suspend fun init(): Result<Unit> = try {
        val text = loadScript()
        if (text.length > limits.scriptBytes || text.toByteArray(Charsets.UTF_8).size > limits.scriptBytes) {
            invalidV2("V2 script byte budget exceeded")
        }
        script = text
        val (compiled, manifestJson) = bounded { runtime, _, _ ->
            runtime.compileScript(text, readManifest = true)
        }
        compiledScript = compiled
        manifest = readManifest(checkNotNull(manifestJson) { "Missing V2 manifest" })
        if (cachedDevice == null) cachedDevice = authRuntime?.device()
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
                val pageSize = limit.coerceAtLeast(1)
                if (!fDone) {
                    val page = try {
                        follows(fCursor, pageSize)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (page != null) {
                        followPage = page
                        if (page.next.isBlank() || page.next == fCursor) fDone = true
                        else fCursor = page.next
                    } else {
                        fDone = true
                    }
                }
                if (!rDone) {
                    val page = try {
                        reservationsByState(false, rCursor, pageSize)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (page != null) {
                        reservePage = page
                        if (page.next.isBlank() || page.next == rCursor) rDone = true
                        else rCursor = page.next
                    } else {
                        rDone = true
                    }
                }
                val rows = ((followPage?.items.orEmpty()) + (reservePage?.items.orEmpty()))
                    .filter { it.id.isNotBlank() }.distinctBy { it.id }
                val next = if (fDone && rDone) "" else encodeFollowCursor(fCursor, rCursor, fDone, rDone)
                val total = maxOf((followPage?.total ?: 0) + (reservePage?.total ?: 0), rows.size)
                return ItemPage(rows, next, total)
            }
            val local = plugin.localLibrary ?: return ItemPage(emptyList(), "", 0)
            val rows = (local.followItems(record.id) + local.reservationItems(record.id))
                .filter { it.id.isNotBlank() }.distinctBy { it.id }
            return ItemPage(rows, "", rows.size)
        }
        if (record.id == "hongguo-v2" && channel.isEmpty() && cursor.isEmpty()) {
            return firstRecommendFeed(limit, refresh)
        }
        val cacheKey = "${channel.trim().lowercase()}|$limit"
        val now = System.currentTimeMillis()
        if (record.id == "hongguo-v2" && cursor.isEmpty() && !refresh) {
            synchronized(cacheLock) {
                feedCache[cacheKey]?.takeIf { now - it.first in 0..FEED_CACHE_MS }?.let { return it.second }
            }
        }
        val loaded = fetchFeed(channel, cursor, limit, refresh)
        if (record.id == "hongguo-v2" && cursor.isEmpty()) {
            synchronized(cacheLock) {
                feedCache[cacheKey] = now to loaded
                trimCache(feedCache)
            }
        }
        return loaded
    }

    private suspend fun fetchFeed(channel: String, cursor: String, limit: Int, refresh: Boolean): ItemPage =
        operate(
            Cap.FEED,
            JSONObject().put("channel", channel).put("cursor", cursor).put("limit", limit).put("refresh", refresh),
        ) { data -> ItemPage(items(data, ::item), next(data, cursor), data.optInt("total")) }

    /** Hero and the first feed page are the same upstream recommendation payload. */
    private suspend fun firstRecommendFeed(limit: Int, refresh: Boolean): ItemPage {
        val cacheKey = "|$limit"
        if (!refresh) {
            val now = System.currentTimeMillis()
            synchronized(cacheLock) {
                feedCache[cacheKey]?.takeIf { now - it.first in 0..FEED_CACHE_MS }?.let { return it.second }
            }
        }
        val gate = synchronized(firstFeedLock) {
            val pending = firstFeedPending
            if (!refresh && pending != null && !pending.isCompleted) pending to false
            else CompletableDeferred<ItemPage>().also { firstFeedPending = it } to true
        }
        val deferred = gate.first
        if (!gate.second) return deferred.await()
        return try {
            val loaded = fetchFeed("", "", limit, refresh)
            synchronized(cacheLock) {
                feedCache[cacheKey] = System.currentTimeMillis() to loaded
                trimCache(feedCache)
            }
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
        if (record.id == "hongguo-v2") return firstRecommendFeed(10, false).items.take(10)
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

    override suspend fun categoryMeta(tag: String): List<FilterGroup> = operate(
        Cap.CATEGORY_META, JSONObject().put("tag", tag),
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

    override suspend fun danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int): DanmakuPage = operate(
        Cap.DANMAKU,
        JSONObject().put("item_id", itemId).put("episode_id", episodeId)
            .put("duration_sec", durationSec).put("offset_sec", offsetSec),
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
        return operate(Cap.PLAY, args) { decodeDirectPlay(it, record.id, request, plugin.policy) }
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
    ): JSONObject {
        if (args.toString().length > limits.requestBytes) invalidV2("V2 arguments exceed the input limit")
        val startArgs = JSONObject(args.toString())
        cachedDevice?.let { startArgs.put("__device", JSONObject(it.toString())) }
        if (operation != "play") {
            val authJson = authOverride ?: authRuntime?.session()?.let {
                JSONObject().put("cookie", it.cookie).put("token", it.token)
                    .put("user_id", it.userId)
            }
            if (authJson != null && (authJson.optString("cookie").isNotEmpty() || authJson.optString("token").isNotEmpty())) {
                startArgs.put("__auth", JSONObject(authJson.toString()))
            }
        }
        if (startArgs.toString().length > limits.requestBytes) invalidV2("V2 arguments exceed the input limit")
        var step = runtime.start(operation, startArgs)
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
                    val (request, bytes) = plugin.policy.validate(rawRequest, requestBytes)
                    requestBytes -= bytes
                    val response = plugin.transport.execute(request, remaining(deadline), responseBytes)
                    job.ensureActive()
                    remaining(deadline)
                    requireV2ResponseStatus(response.status)
                    if (response.body.length > responseBytes) invalidV2("V2 response byte budget exceeded")
                    responseBytes -= response.body.toByteArray(Charsets.UTF_8).size
                    if (responseBytes < 0) invalidV2("V2 response byte budget exceeded")
                    step = runtime.resume(state, response)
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
        val changed = cachedDevice?.toString() != next.toString()
        cachedDevice = next
        if (changed) authRuntime?.saveDevice(next)
    }

    private suspend fun <T : Any> bounded(block: suspend (LocalJsV2Runtime, Job, Long) -> T): T {
        val deadline = System.nanoTime() + limits.totalMillis * 1_000_000L
        return withTimeoutOrNull(limits.totalMillis) {
            withContext(Dispatchers.Default) {
                val job = checkNotNull(coroutineContext[Job])
                block(LocalJsV2Runtime(limits, job, deadline, compiledScript), job, deadline).also { remaining(deadline) }
            }
        } ?: throw deadlineExceeded()
    }

    private fun remaining(deadline: Long): Long = (deadline - System.nanoTime()).also {
        if (it <= 0L) throw deadlineExceeded()
    }

    private fun deadlineExceeded() = SourceException("V2 operation deadline exceeded", kind = SourceException.Kind.TIMEOUT)

    private fun readManifest(json: JSONObject): SourceManifest {
        val id = json.opt("id") as? String ?: invalidV2("Missing V2 manifest id")
        val name = json.opt("name") as? String ?: invalidV2("Missing V2 manifest name")
        val caps = json.optJSONArray("capabilities") ?: invalidV2("Missing V2 manifest capabilities")
        val capabilities = (0 until caps.length()).map { caps.opt(it) as? String }
        if (json.opt("protocol") != "2" || id != record.id || !SOURCE_ID.matches(id) ||
            name.isBlank() || name.length > 256 || capabilities.isEmpty() ||
            capabilities.any { it !in V2_CAPABILITIES } || capabilities.toSet().size != capabilities.size
        ) invalidV2("Invalid V2 manifest or source ID")
        // Only feed routes are part of the V2 UI contract. No account or navigation overrides.
        if (Cap.FEED in capabilities) {
            val tabs = json.optJSONObject("ui")?.let { UIManifest.from(it).homeTabs }.orEmpty()
            uiManifest = UIManifest(emptyList(), tabs.filter {
                !it.requiresAuth && it.categoryTag.isBlank() && it.channel.length <= 64 && it.title.length in 1..32
            }.take(8), "", emptyMap(), true)
        }
        return SourceManifest.from(JSONObject().put("id", id).put("name", name).put("protocol", "2").put("capabilities", caps))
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

    companion object {
        private const val DETAIL_CACHE_MS = 5 * 60 * 1000L
        private const val FEED_CACHE_MS = 60 * 1000L
        private const val CACHE_ENTRIES = 16
        private val SOURCE_ID = Regex("[A-Za-z0-9._-]{1,64}")
        val V2_CAPABILITIES = setOf(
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
    }
}
