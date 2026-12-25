package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.CalendarResult
import cn.freeplayer.mini.core.model.CommentPage
import cn.freeplayer.mini.core.model.DanmakuPage
import cn.freeplayer.mini.core.model.Emoticon
import cn.freeplayer.mini.core.model.EpisodePage
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.ItemStats
import cn.freeplayer.mini.core.model.LoginQr
import cn.freeplayer.mini.core.model.LoginStatus
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.SmsLoginSession
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.SuggestResult
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.model.arr
import cn.freeplayer.mini.core.model.bool
import cn.freeplayer.mini.core.model.int
import cn.freeplayer.mini.core.model.isSmsLoginMethod
import cn.freeplayer.mini.core.model.obj
import cn.freeplayer.mini.core.model.objects
import cn.freeplayer.mini.core.model.str
import cn.freeplayer.mini.core.net.ProtocolClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject

/**
 * SourceProtocol v1 over HTTP. Used by the local Hongguo gateway and by any
 * user-added gateway URL. The manifest decides which features are visible.
 */
class ProtocolSource(
    record: SourceRecord,
    private val http: OkHttpClient,
    private val clientId: String,
    private val onRecordChanged: (SourceRecord) -> Unit,
) : SourceAdapter {

    override var record: SourceRecord = record
        private set

    override var manifest: SourceManifest? = record.manifestJson
        .takeIf { it.isNotBlank() }
        ?.let { runCatching { SourceManifest.from(JSONObject(it)) }.getOrNull() }
        private set

    private var client: ProtocolClient = createClient().also {
        it.setSourceId(manifest?.id ?: record.id)
    }
    private var ui: UIManifest = manifestUiFallback()

    override var account: AccountUser = AccountUser.GUEST
        private set

    private val builtinHongguo = record.isGateway && (record.id == "hongguo" || record.id.startsWith("hongguo_"))
    private val builtinHongguoAuth: Boolean get() = builtinHongguo && manifest?.id == "hongguo"
    private val rankProbe = Mutex()
    @Volatile private var rankEvidence = emptySet<String>()
    private var lastRankProbeAt = 0L

    override val loginMethods: List<String>
        get() = if (builtinHongguoAuth) listOf("qrcode", "sms") else super<SourceAdapter>.loginMethods

    override val supportsBrowserSms: Boolean
        get() = builtinHongguoAuth || (supports(Cap.AUTH) && loginMethods.any { method ->
            method.equals("browser_sms", true) || method.equals("sms_browser", true) ||
                (isSmsLoginMethod(method) && !manifest?.endpoints?.get("auth_sms_status").isNullOrBlank())
        })

    override val capabilities: Set<String>
        get() {
            val source = manifest ?: return emptySet()
            if (!builtinHongguo) return source.capabilities
            // Do not infer the rest of the legacy capability set from a partial list.
            val declared = source.capabilities.ifEmpty { LEGACY_HONGGUO_CAPABILITIES }
            val routes = HONGGUO_ROUTE_CAPABILITIES.filterKeys { !source.endpoints[it].isNullOrBlank() }.values
            val effective = declared + HONGGUO_BASELINE + routes + rankEvidence +
                (if (builtinHongguoAuth) setOf(Cap.AUTH) else emptySet())
            // The shipped 1.0.3 Hongguo core implements the standard /rank route
            // even in cached manifests that only declared the playback subset.
            return when {
                "rank" in source.endpoints && source.endpoints["rank"].isNullOrBlank() && !source.supports(Cap.RANK) ->
                    effective - Cap.RANK
                builtinHongguoAuth && (source.version == "1.0.3" || ui.navigation.any { group ->
                    group.items.any { it.page == "list.rank" }
                }) -> effective + Cap.RANK
                else -> effective
            }
        }

    override val uiManifest: UIManifest get() = ui

    val sourceId: String get() = manifest?.id?.ifEmpty { record.id } ?: record.id

    private fun createClient(): ProtocolClient {
        val cred = parseCredential(record.credentialJson)
        return ProtocolClient(
            baseUrl = record.baseUrl,
            clientId = clientId,
            http = http,
            routes = manifest?.endpoints.orEmpty(),
            credentialHeader = cred.header.ifEmpty { manifest?.auth?.credentialHeader.orEmpty() },
            credentialPrefix = cred.prefix.ifEmpty { manifest?.auth?.credentialPrefix.orEmpty() },
            credentialToken = cred.token,
        )
    }

    override suspend fun init(): Result<Unit> = runCatching {
        // Startup must not hit /v1/sources every time. The manifest is cached
        // in the source record; only a first install (or a deliberate refresh)
        // needs the network discovery call.
        val cached = manifest
        if (cached != null) {
            client = createClient()
            client.setSourceId(sourceId)
            // Older installs cached /sources but discarded the gateway's separate /ui response.
            // Repair just that missing part; do not rediscover sources on every startup.
            if (record.isGateway && supports(Cap.FEED) && cached.raw?.obj("ui")?.arr("home_tabs") == null &&
                (supports(Cap.UI_MANIFEST) || !cached.endpoints["ui"].isNullOrBlank())
            ) {
                if (fetchUi(cached)) persist(cached)
            }
            account = runCatching { accountInfo() }.getOrDefault(AccountUser.GUEST)
            return@runCatching
        }
        fetchManifest()
    }

    /** Explicit "check source update" path; also used when no cache exists. */
    suspend fun refreshManifest(): Result<Unit> = runCatching { fetchManifest() }

    private suspend fun fetchManifest() {
        val manifests = client.sources()
        val chosen = manifests.firstOrNull { it.id == record.id }
            ?: manifests.firstOrNull { it.name == record.name }
            ?: manifests.firstOrNull()
            ?: manifest
            ?: throw SourceException(message = "源没有返回 manifest")
        val previousUi = manifest?.takeIf { it.id == chosen.id }?.raw?.obj("ui")
        manifest = chosen
        rankEvidence = emptySet()
        lastRankProbeAt = 0L
        client = createClient()
        client.setSourceId(sourceId)
        fetchUi(chosen, previousUi)
        account = runCatching { accountInfo() }.getOrDefault(AccountUser.GUEST)
        persist(chosen)
    }

    private suspend fun fetchUi(source: SourceManifest, previous: JSONObject? = null): Boolean {
        val remote = try {
            client.ui(sourceId, CLIENT_PAGES).takeIf { it.length() > 0 }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val inline = source.raw?.obj("ui")
        // Store the negotiated UI alongside the source, not just in this adapter instance.
        // Explicit empty home_tabs removes channels; a failed refresh keeps the last good UI.
        val effective = inline ?: if (remote != null) JSONObject() else previous
        if (effective != null) {
            if (remote != null) remote.keys().forEach { key -> effective.put(key, remote.opt(key)) }
            if (!effective.has("home_tabs")) previous?.arr("home_tabs")?.let { effective.put("home_tabs", it) }
            source.raw?.put("ui", effective)
        }
        ui = manifestUiFallback()
        return remote != null
    }

    private fun persist(manifest: SourceManifest) {
        record = record.copy(
            name = manifest.name.ifEmpty { record.name },
            manifestJson = manifest.raw?.toString().orEmpty(),
            packageVersion = manifest.version.ifEmpty { record.packageVersion },
        )
        onRecordChanged(record)
    }

    private fun manifestUiFallback(): UIManifest {
        val raw = (manifest?.raw?.obj("ui")) ?: return UIManifest.EMPTY
        return UIManifest.from(raw)
    }

    override suspend fun feed(channel: String, cursor: String, limit: Int, refresh: Boolean): ItemPage =
        withContext(Dispatchers.IO) { feedItems(client.feed(sourceId, channel, cursor, limit, refresh)) }

    private fun feedItems(data: JSONObject): ItemPage {
        if (builtinHongguo) {
            val rows = data.arr("items") ?: data.arr("seasons") ?: data.arr("list")
            rows?.objects()?.forEach { item ->
                val extra = item.obj("extra")
                val vid = extra?.str("vid").orEmpty().ifBlank { item.str("vid") }
                    .ifBlank { item.str("episode_id") }
                if (vid.isNotBlank()) {
                    item.put("extra", (extra ?: JSONObject()).put("vid", vid))
                }
                if (item.int("episode_count") <= 0 && (extra?.int("episode_cnt") ?: 0) <= 0) {
                    item.int("episode_cnt").takeIf { it > 0 }?.let { item.put("episode_count", it) }
                }
            }
        }
        return ItemPage.from(data)
    }

    override suspend fun hero(): List<Item> {
        if (!supports(Cap.HERO)) return emptyList()
        return ItemPage.from(client.hero(sourceId)).items
    }

    override suspend fun suggest(q: String): SuggestResult = SuggestResult.from(client.suggest(sourceId, q))

    override suspend fun search(q: String, cursor: String, limit: Int): ItemPage =
        ItemPage.from(client.search(sourceId, q, cursor, limit))

    override suspend fun detail(id: String): Item = Item.from(client.detail(sourceId, id))

    override suspend fun episodes(id: String, cursor: String): EpisodePage = withContext(Dispatchers.IO) {
        val data = client.episodes(sourceId, id, cursor)
        if (builtinHongguo) {
            data.arr("episodes")?.objects()?.forEach { episode ->
                if (episode.str("id").isBlank()) {
                    episode.str("episode_id").ifBlank { episode.str("vid") }
                        .takeIf { it.isNotBlank() }?.let { episode.put("id", it) }
                }
            }
        }
        EpisodePage.from(data)
    }

    private fun workShelfRoutes(capability: String) =
        if (capability == Cap.ALBUM) listOf("album") else listOf("related", "plan")

    private fun SourceManifest.advertisesWorkShelf(capability: String): Boolean =
        supports(capability) || workShelfRoutes(capability).any { !endpoints[it].isNullOrBlank() }

    override fun canLoadWorkShelf(capability: String): Boolean {
        if (capability != Cap.ALBUM && capability != Cap.RELATED) return false
        val selected = manifest ?: return false
        if (!builtinHongguo) return supports(capability)
        if (!builtinHongguoAuth) return selected.supports(capability)
        val routes = workShelfRoutes(capability)
        // Respect an explicitly disabled route unless another route is advertised.
        if (routes.any { it in selected.endpoints } && routes.all { selected.endpoints[it].isNullOrBlank() }) return false
        return selected.advertisesWorkShelf(capability) || client.isLocalGateway
    }

    override suspend fun seriesAlbumHint(id: String): String {
        val selected = manifest ?: return ""
        if (builtinHongguoAuth && !selected.advertisesWorkShelf(Cap.ALBUM)) {
            if (!canLoadWorkShelf(Cap.ALBUM) || id.isBlank()) return ""
            return withContext(Dispatchers.IO) { Item.from(client.optionalSeriesDetail(sourceId, id)).extraString("album_id") }
        }
        return super<SourceAdapter>.seriesAlbumHint(id)
    }

    override suspend fun album(id: String): ItemPage = album(id, "")

    override suspend fun album(id: String, albumId: String): ItemPage = workShelf(Cap.ALBUM, id) { optional ->
        client.album(sourceId, id, albumId, optionalWorkShelf = optional)
    }

    override suspend fun related(id: String): ItemPage = workShelf(Cap.RELATED, id) { optional ->
        client.related(sourceId, id, hongguo = builtinHongguoAuth, optionalWorkShelf = optional)
    }

    private suspend fun workShelf(capability: String, id: String, fetch: suspend (Boolean) -> JSONObject): ItemPage =
        withContext(Dispatchers.IO) {
            if (id.isBlank() || !canLoadWorkShelf(capability)) return@withContext ItemPage.EMPTY
            val optional = builtinHongguoAuth && manifest?.advertisesWorkShelf(capability) != true
            try {
                feedItems(fetch(optional))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (optional) ItemPage.EMPTY else throw e
            }
        }

    override suspend fun play(request: PlayRequest): MediaPlan =
        MediaPlan.from(client.play(sourceId, request.toJson()))

    override suspend fun rank(
        type: String,
        sub: String,
        panel: String,
        time: String,
        filter: String,
        cursor: String,
        limit: Int,
    ): ItemPage {
        if (!supports(Cap.RANK)) unsupported(Cap.RANK)
        return withContext(Dispatchers.IO) { feedItems(client.rank(sourceId, type, sub, panel, time, filter, cursor, limit)) }
    }

    override suspend fun rankMeta(type: String, sub: String): RankMeta =
        RankMeta.from(client.rankMeta(sourceId, type, sub))

    override suspend fun confirmRankAvailability(): Boolean = rankProbe.withLock {
        val selected = manifest ?: return@withLock false
        val transport = client
        if (!builtinHongguoAuth || (supports(Cap.RANK) && supports(Cap.RANK_META))) {
            return@withLock supports(Cap.RANK)
        }
        fun mayProbe(route: String, cap: String) = !supports(cap) &&
            !(route in selected.endpoints && selected.endpoints[route].isNullOrBlank())
        val rankMissing = mayProbe("rank", Cap.RANK)
        val metaMissing = mayProbe("rank_meta", Cap.RANK_META)
        val now = System.nanoTime()
        if ((!rankMissing && !metaMissing) || (lastRankProbeAt != 0L && now - lastRankProbeAt < 30_000_000_000L)) {
            return@withLock supports(Cap.RANK)
        }
        val (rank, metadata) = coroutineScope {
            val rank = async { rankMissing && transport.probeRankRoute(selected.id, metadata = false) }
            val meta = async { metaMissing && transport.probeRankRoute(selected.id, metadata = true) }
            rank.await() to meta.await()
        }
        if (selected === manifest && transport === client) {
            lastRankProbeAt = now
            val rankAdvertised = !("rank" in selected.endpoints && selected.endpoints["rank"].isNullOrBlank())
            rankEvidence = rankEvidence + buildSet {
                // Metadata proves the board is advertised even if the default upstream board is empty.
                if (rank || (metadata && rankAdvertised)) add(Cap.RANK)
                if (metadata) add(Cap.RANK_META)
            }
        }
        supports(Cap.RANK)
    }

    override suspend fun newItems(gender: String, cursor: String, limit: Int): ItemPage =
        ItemPage.from(client.newItems(sourceId, gender, cursor, limit))

    override suspend fun category(params: Map<String, String>, cursor: String, limit: Int): ItemPage =
        withContext(Dispatchers.IO) { feedItems(client.category(sourceId, params, cursor, limit)) }

    override suspend fun categoryMeta(tag: String, params: Map<String, String>): List<FilterGroup> {
        val data = client.categoryMeta(sourceId, tag, params)
        return data.arr("groups")?.objects()?.map(FilterGroup::from).orEmpty()
    }

    override suspend fun calendar(date: String, cursor: String): CalendarResult =
        CalendarResult.from(client.calendar(sourceId, date, cursor))

    override suspend fun stats(ids: List<String>, vid: String): Map<String, ItemStats> {
        if (ids.isEmpty()) return emptyMap()
        val data = client.stats(sourceId, ids, vid)
        val stats = data.obj("stats") ?: return emptyMap()
        val out = LinkedHashMap<String, ItemStats>()
        val keys = stats.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            stats.obj(key)?.let { ItemStats.from(it) }?.let { out[key] = it }
        }
        return out
    }

    override suspend fun danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int): DanmakuPage =
        DanmakuPage.from(client.danmaku(sourceId, itemId, episodeId, durationSec, offsetSec))

    override suspend fun sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int): String =
        client.sendDanmaku(sourceId, itemId, episodeId, text, offsetSec).str("id")

    override suspend fun comments(
        itemId: String,
        episodeId: String,
        kind: String,
        cursor: String,
        limit: Int,
    ): CommentPage = CommentPage.from(client.comments(sourceId, itemId, episodeId, kind, cursor, limit))

    override suspend fun replies(
        itemId: String,
        commentId: String,
        episodeId: String,
        kind: String,
        cursor: String,
        limit: Int,
    ): CommentPage =
        CommentPage.from(client.replies(sourceId, itemId, episodeId, kind, commentId, cursor, limit))

    override suspend fun addComment(
        itemId: String,
        episodeId: String,
        kind: String,
        text: String,
        offsetSec: Int,
    ): String = client.addComment(sourceId, itemId, episodeId, kind, text, offsetSec).str("id")

    override suspend fun replyComment(
        itemId: String,
        commentId: String,
        episodeId: String,
        kind: String,
        text: String,
    ): String = client.replyComment(sourceId, itemId, episodeId, kind, commentId, text).str("id")

    override suspend fun deleteComment(commentId: String, kind: String) {
        client.deleteComment(sourceId, commentId, kind)
    }

    override suspend fun likeComment(
        commentId: String,
        liked: Boolean,
        kind: String,
        itemId: String,
        episodeId: String,
    ) {
        client.likeComment(sourceId, commentId, kind, liked, itemId, episodeId)
    }

    override suspend fun emoticons(): List<Emoticon> =
        client.emoticons(sourceId).arr("info_list")?.objects()?.map(Emoticon::from).orEmpty()

    override suspend fun setLike(itemId: String, liked: Boolean, episodeId: String) {
        client.setLike(sourceId, itemId, liked, episodeId)
    }

    override suspend fun setFavorite(itemId: String, favorite: Boolean) {
        client.setFavorite(sourceId, itemId, favorite)
    }

    override suspend fun setFollow(itemId: String, followed: Boolean) {
        client.setFollow(sourceId, itemId, followed)
    }

    override suspend fun setReservation(itemId: String, reserve: Boolean) {
        client.setReservation(sourceId, itemId, reserve)
    }

    override suspend fun deleteReservations(itemIds: List<String>, online: Boolean) {
        client.deleteReservations(sourceId, itemIds, online)
    }

    override suspend fun favorites(cursor: String, limit: Int): ItemPage =
        ItemPage.from(client.favorites(sourceId, cursor, limit))

    override suspend fun history(cursor: String, limit: Int): ItemPage =
        ItemPage.from(client.history(sourceId, cursor, limit))

    override suspend fun likes(cursor: String, limit: Int): ItemPage =
        ItemPage.from(client.likes(sourceId, cursor, limit))

    override suspend fun follows(cursor: String, limit: Int): ItemPage =
        ItemPage.from(client.follows(sourceId, cursor, limit))

    override suspend fun reservations(cursor: String, limit: Int): ItemPage {
        val data = client.reservations(sourceId, cursor, limit)
        if (data.arr("items") != null) return ItemPage.from(data)
        val rows = data.arr("reservations") ?: return ItemPage.EMPTY
        return ItemPage(
            items = rows.objects().mapNotNull { row ->
                val item = row.obj("item") ?: row.obj("series")
                if (item != null) Item.from(item)
                else if (row.str("item_id").isNotEmpty() || row.str("id").isNotEmpty()) Item.from(row)
                else null
            },
            next = data.str("next"),
            total = data.int("total"),
        )
    }

    override suspend fun loginQr(): LoginQr = LoginQr.from(client.loginQr(sourceId))

    override suspend fun loginQrStatus(token: String): LoginStatus {
        val status = LoginStatus.from(client.loginQrStatus(sourceId, token))
        if (status.loggedIn && status.user != null) {
            account = status.user
        }
        return status
    }

    override suspend fun accountInfo(): AccountUser {
        val user = AccountUser.from(client.account(sourceId))
        account = user
        return user
    }

    override suspend fun logout() {
        runCatching { client.logout(sourceId) }
        // Drop the live header immediately too; otherwise the active adapter
        // keeps sending the logged-out token until the source is reselected.
        client.setCredential("", "", "")
        account = AccountUser.GUEST
        persistCredential("")
    }

    override suspend fun login(method: String, fields: Map<String, String>): AccountUser {
        val data = client.login(sourceId, method, fields)
        val token = data.str("token").ifEmpty { data.str("access_token") }.ifEmpty {
            data.obj("data")?.str("token").orEmpty()
        }
        if (token.isNotEmpty()) {
            val header = manifest?.auth?.credentialHeader.orEmpty()
            val prefix = manifest?.auth?.credentialPrefix.orEmpty()
            persistCredential(JSONObject().put("token", token).put("header", header).put("prefix", prefix).toString())
            client.setCredential(header, prefix, token)
        }
        val user = runCatching { accountInfo() }.getOrElse {
            AccountUser.from(JSONObject().put("logged_in", true).put("user_name", fields["mobile"] ?: ""))
        }
        account = user
        return account
    }

    override suspend fun createSmsLogin(): SmsLoginSession {
        if (!supportsBrowserSms) unsupported("auth")
        return SmsLoginSession.from(client.createSmsLogin(sourceId))
    }

    override suspend fun smsLoginStatus(sessionId: String): LoginStatus {
        if (!supportsBrowserSms) unsupported("auth")
        return LoginStatus.from(client.smsLoginStatus(sourceId, sessionId))
    }

    override suspend fun browserSmsAccount(): AccountUser {
        if (!supportsBrowserSms) unsupported("auth")
        return AccountUser.from(client.browserSmsAccount(sourceId))
    }

    override fun acceptBrowserSmsAccount(user: AccountUser) {
        account = user
    }

    override suspend fun prefetchFeed(channel: String, cursor: String, limit: Int) {
        runCatching { client.prefetchFeed(sourceId, channel) }
    }

    private fun persistCredential(json: String) {
        record = record.copy(credentialJson = json)
        onRecordChanged(record)
    }

    private data class Credential(val token: String, val header: String, val prefix: String)

    private fun parseCredential(raw: String): Credential {
        if (raw.isBlank()) return Credential("", "", "")
        return runCatching {
            val json = JSONObject(raw)
            Credential(
                token = json.str("token"),
                header = json.str("header"),
                prefix = json.str("prefix"),
            )
        }.getOrDefault(Credential("", "", ""))
    }

    companion object {
        val CLIENT_PAGES = listOf(
            "home.feed", "search", "list.rank", "list.new", "list.category", "list.calendar",
            "library.history", "library.favorites", "library.likes", "library.follow",
            "library.reservations", "library.downloads", "player",
        )

        private val HONGGUO_BASELINE = setOf(Cap.FEED, Cap.DETAIL, Cap.EPISODES, Cap.PLAY, Cap.DOWNLOAD)

        private val HONGGUO_ROUTE_CAPABILITIES = mapOf(
            "ui" to Cap.UI_MANIFEST,
            "search" to Cap.SEARCH,
            "rank" to Cap.RANK,
            "rank_meta" to Cap.RANK_META,
            "new" to Cap.NEW,
            "category" to Cap.CATEGORY,
            "category_meta" to Cap.CATEGORY_META,
            "calendar" to Cap.CALENDAR,
            "stats" to Cap.STATS,
            "album" to Cap.ALBUM,
            "related" to Cap.RELATED,
            "plan" to Cap.RELATED,
            "like" to Cap.LIKE,
            "favorite" to Cap.FAVORITE,
            "comments" to Cap.COMMENTS,
            "comments_reply" to Cap.COMMENTS_REPLY,
            "comments_like" to Cap.COMMENTS_LIKE,
            "comments_delete" to Cap.COMMENTS_DELETE,
            "emoticons" to Cap.EMOTICONS,
        )

        private val LEGACY_HONGGUO_CAPABILITIES = HONGGUO_BASELINE + setOf(
            Cap.SEARCH, Cap.RANK, Cap.RANK_META, Cap.NEW, Cap.CATEGORY, Cap.CATEGORY_META,
            Cap.CALENDAR, Cap.SUGGEST, Cap.STATS, Cap.DANMAKU, Cap.DANMAKU_SEND,
            Cap.COMMENTS, Cap.COMMENTS_REPLY, Cap.COMMENTS_LIKE, Cap.COMMENTS_DELETE,
            Cap.LIKE, Cap.FAVORITE, Cap.FOLLOW, Cap.RESERVE, Cap.AUTH, Cap.QUALITY,
            Cap.SUBTITLE, Cap.UI_MANIFEST, Cap.EMOTICONS, Cap.HISTORY, Cap.PROGRESS,
            Cap.RELATED, Cap.ALBUM,
        )
    }
}