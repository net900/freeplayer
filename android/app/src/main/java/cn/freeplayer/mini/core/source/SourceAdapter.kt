package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.CalendarResult
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.CommentPage
import cn.freeplayer.mini.core.model.DanmakuPage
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
import cn.freeplayer.mini.core.model.RelatedWorks
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.SmsLoginSession
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.SuggestResult
import cn.freeplayer.mini.core.model.UIManifest

/**
 * The only surface the UI sees. Implementations override the features they
 * declare in [capabilities]; everything else returns a typed "unsupported"
 * error so a missing endpoint can never look like an empty list.
 */
interface SourceAdapter {
    val record: SourceRecord
    val manifest: SourceManifest?
    val capabilities: Set<String>
    val account: AccountUser
    val uiManifest: UIManifest

    suspend fun init(): Result<Unit>
    suspend fun feed(channel: String, cursor: String, limit: Int, refresh: Boolean): ItemPage =
        unsupported("feed")
    suspend fun hero(): List<Item> = unsupported("hero")
    suspend fun suggest(q: String): SuggestResult = unsupported("suggest")
    suspend fun hotSearch(): HotSearchResult = unsupported("hot_search")
    suspend fun search(q: String, cursor: String, limit: Int): ItemPage = unsupported("search")
    suspend fun searchFiltered(q: String, cursor: String, limit: Int, filter: String): ItemPage =
        if (filter.isBlank()) search(q, cursor, limit) else unsupported("search_filter")
    suspend fun person(userId: String): PersonProfile = unsupported("person")
    suspend fun personWorks(userId: String, cursor: String = "", limit: Int = 20): ItemPage =
        unsupported("person_works")
    suspend fun detail(id: String): Item = unsupported("detail")
    suspend fun uiPage(args: org.json.JSONObject): org.json.JSONObject = unsupported("ui_page")
    suspend fun episodes(id: String, cursor: String = ""): EpisodePage = unsupported("episodes")
    suspend fun album(id: String): ItemPage = unsupported("album")
    suspend fun album(id: String, albumId: String): ItemPage = album(id)
    suspend fun related(id: String): ItemPage = unsupported("related")
    suspend fun relatedWorks(item: Item): RelatedWorks? = null
    suspend fun seriesAlbumHint(id: String): String =
        if (supports(Cap.DETAIL)) detail(id).extraString("album_id") else ""
    /** Eligibility to fetch a hidden work shelf, not permission to show an empty entry. */
    fun canLoadWorkShelf(capability: String): Boolean = supports(capability)
    suspend fun play(request: PlayRequest): MediaPlan = unsupported("play")
    suspend fun rank(
        type: String = "",
        sub: String = "",
        panel: String = "",
        time: String = "",
        filter: String = "",
        cursor: String = "",
        limit: Int = 20,
    ): ItemPage = unsupported("rank")
    suspend fun rankMeta(type: String = "", sub: String = ""): RankMeta = unsupported("rank")
    suspend fun confirmRankAvailability(): Boolean = supports(Cap.RANK)
    suspend fun newItems(gender: String = "2", cursor: String = "", limit: Int = 20): ItemPage =
        unsupported("new")
    suspend fun category(params: Map<String, String>, cursor: String = "", limit: Int = 20): ItemPage =
        unsupported("category")
    suspend fun categoryMeta(tag: String = "", params: Map<String, String> = emptyMap()): List<FilterGroup> =
        unsupported("category")
    suspend fun calendar(date: String = "", cursor: String = ""): CalendarResult = unsupported("calendar")
    suspend fun stats(ids: List<String>, vid: String = ""): Map<String, ItemStats> = unsupported("stats")
    suspend fun danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int): DanmakuPage =
        unsupported("danmaku")
    /** Continuation overload; legacy adapters fall back to a full first page. */
    suspend fun danmaku(
        itemId: String, episodeId: String, durationSec: Int, offsetSec: Int, cursor: String,
    ): DanmakuPage = if (cursor.isEmpty()) danmaku(itemId, episodeId, durationSec, offsetSec) else unsupported("danmaku")
    suspend fun sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int): String =
        unsupported("danmaku")
    suspend fun comments(
        itemId: String,
        episodeId: String = "",
        kind: String = "comment",
        cursor: String = "",
        limit: Int = 20,
    ): CommentPage = unsupported("comments")
    suspend fun replies(
        itemId: String,
        commentId: String,
        episodeId: String = "",
        kind: String = "comment",
        cursor: String = "",
        limit: Int = 20,
    ): CommentPage = unsupported("comments")
    suspend fun addComment(
        itemId: String,
        episodeId: String = "",
        kind: String = "comment",
        text: String,
        offsetSec: Int = 0,
    ): String = unsupported("comments")
    suspend fun replyComment(
        itemId: String,
        commentId: String,
        episodeId: String = "",
        kind: String = "comment",
        text: String,
    ): String = unsupported("comments")
    suspend fun deleteComment(commentId: String, kind: String = "comment"): Unit = unsupported("comments")
    suspend fun likeComment(commentId: String, liked: Boolean, kind: String = "comment", itemId: String = "", episodeId: String = ""): Unit =
        unsupported("comments")
    suspend fun emoticons(): List<cn.freeplayer.mini.core.model.Emoticon> = unsupported("comments")
    suspend fun prefetchFeed(channel: String = "", cursor: String = "", limit: Int = 20) {}
    suspend fun setLike(itemId: String, liked: Boolean, episodeId: String = ""): Unit = unsupported("like")
    suspend fun setFavorite(itemId: String, favorite: Boolean): Unit = unsupported("favorite")
    suspend fun setFollow(itemId: String, followed: Boolean): Unit = unsupported("follow")
    suspend fun setReservation(itemId: String, reserve: Boolean): Unit = unsupported("reserve")
    suspend fun deleteReservations(itemIds: List<String>, online: Boolean = false): Unit = unsupported("reserve")
    suspend fun favorites(cursor: String = "", limit: Int = 20): ItemPage = unsupported("favorite")
    suspend fun history(cursor: String = "", limit: Int = 20): ItemPage = unsupported("auth")
    suspend fun likes(cursor: String = "", limit: Int = 20): ItemPage = unsupported("like")
    suspend fun follows(cursor: String = "", limit: Int = 20): ItemPage = unsupported("follow")
    suspend fun reservations(cursor: String = "", limit: Int = 20): ItemPage = unsupported("reserve")
    suspend fun reservationsByState(online: Boolean, cursor: String = "", limit: Int = 20): ItemPage {
        val page = reservations(cursor, limit)
        return ItemPage(
            items = page.items.filter { it.extra?.optBoolean("is_online", false) == online },
            next = page.next,
            total = page.total,
        )
    }
    suspend fun shareLink(itemId: String, episodeId: String = ""): String = unsupported("share")
    suspend fun reportComment(
        commentId: String,
        kind: String = "comment",
        reasonId: String = "1",
        reason: String = "违规内容",
    ): Unit = unsupported("report")
    suspend fun uploadCommentPicture(filename: String, base64: String): String = unsupported("upload_picture")
    suspend fun emojis(): Map<String, String> = emptyMap()
    /** Mirror playback progress to the account when the source has cloud history. */
    suspend fun saveProgress(itemId: String, episodeId: String, episodeIndex: Int, positionSec: Long, durationSec: Long): Unit = Unit
    suspend fun loginQr(): LoginQr = unsupported("auth")
    suspend fun loginQrStatus(token: String): LoginStatus = unsupported("auth")
    suspend fun accountInfo(): AccountUser = account
    suspend fun logout(): Unit = unsupported("auth")
    suspend fun login(method: String, fields: Map<String, String>): AccountUser = unsupported("auth")
    val loginMethods: List<String> get() = manifest?.auth?.methodsOrDefault.orEmpty()
    val supportsNativeSms: Boolean get() = false
    suspend fun sendSmsCode(mobile: String): String = unsupported("auth")
    suspend fun smsCodeLogin(mobile: String, code: String): AccountUser = unsupported("auth")
    val supportsBrowserSms: Boolean get() = false
    suspend fun createSmsLogin(): SmsLoginSession = unsupported("auth")
    suspend fun smsLoginStatus(sessionId: String): LoginStatus = unsupported("auth")
    suspend fun browserSmsAccount(): AccountUser = unsupported("auth")
    fun acceptBrowserSmsAccount(user: AccountUser) {}
    fun supports(capability: String): Boolean = capabilities.contains(capability)
    fun supportsAny(vararg capability: String): Boolean = capability.any(capabilities::contains)
    fun close() {}
}

/** Shelves contain independent works, never synthetic episodes or a link to the current work. */
internal fun ItemPage.otherWorks(currentId: String): List<Item> = items
    .filter { it.id.isNotBlank() && it.id != currentId && it.title.isNotBlank() }
    .distinctBy { it.id }

internal fun unsupported(feature: String): Nothing =
    throw SourceException(message = "当前源不支持 $feature", kind = SourceException.Kind.UNSUPPORTED)