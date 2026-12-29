package cn.freeplayer.mini.core.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Source capability names. A source declares the subset it supports in its
 * manifest; the UI must hide everything outside that set.
 */
object Cap {
    const val FEED = "feed"
    const val SEARCH = "search"
    const val AGGREGATE_SEARCH = "aggregate_search"
    const val DETAIL = "detail"
    const val EPISODES = "episodes"
    const val PLAY = "play"
    const val RANK = "rank"
    const val RANK_META = "rank_meta"
    const val NEW = "new"
    const val CATEGORY = "category"
    const val CATEGORY_META = "category_meta"
    const val CALENDAR = "calendar"
    const val SUGGEST = "suggest"
    const val HOT_SEARCH = "hot_search"
    const val SEARCH_FILTER = "search_filter"
    const val PERSON = "person"
    const val PERSON_WORKS = "person_works"
    const val STATS = "stats"
    const val HERO = "hero"
    const val DANMAKU = "danmaku"
    const val DANMAKU_SEND = "danmaku_send"
    const val COMMENTS = "comments"
    const val COMMENTS_REPLY = "comments_reply"
    const val COMMENTS_LIKE = "comments_like"
    const val COMMENTS_DELETE = "comments_delete"
    const val LIKE = "like"

    /** A device-only shelf for playable feeds without a remote like route. */
    fun localFeedLikes(caps: Set<String>) = LIKE !in caps && FEED in caps && PLAY in caps
    const val FAVORITE = "favorite"
    const val FOLLOW = "follow"
    const val RESERVE = "reserve"
    const val AUTH = "auth"
    const val DOWNLOAD = "download"
    const val MULTI_SEASON = "multi_season"
    const val QUALITY = "quality"
    const val SUBTITLE = "subtitle"
    const val HISTORY = "history"
    const val PROGRESS = "progress"
    const val RELATED = "related"
    const val RELATED_WORKS = "related_works"
    const val ALBUM = "album"
    const val UI_MANIFEST = "ui_manifest"
    const val UI_PAGE = "ui_page"
    const val EMOTICONS = "emoticons"
    const val EMOJIS = "emojis"
    const val SHARE = "share"
    const val REPORT = "report"
    const val UPLOAD_PICTURE = "upload_picture"

    /** Some deployments use `reservation`; treat both names as the same feature. */
    const val RESERVATION_ALIAS = "reservation"

    /**
     * Hongguo/FreePlayer2 gateway manifests advertise plural or extension
     * names (`likes`, `favorites`, `subscribe`, `ui`, `subtitles`) while the UI
     * checks canonical singular tokens. Normalise aliases at the source
     * boundary so a supported feature is not accidentally hidden.
     */
    fun normalize(raw: Collection<String>): Set<String> {
        val out = LinkedHashSet<String>(raw.size + 8)
        raw.forEach { token ->
            when (val value = token.trim().lowercase()) {
                "" -> Unit
                "likes", "like" -> out.add(LIKE)
                "favorites", "favourite", "favourites", "favorite" -> out.add(FAVORITE)
                "follows", "follow", "subscribe", "subscription" -> out.add(FOLLOW)
                "reservations", "reservation", "reserve" -> out.add(RESERVE)
                "ui", "ui_manifest" -> out.add(UI_MANIFEST)
                "subtitles", "subtitle" -> out.add(SUBTITLE)
                "comment", "comments" -> out.add(COMMENTS)
                "comment_reply", "comments_reply" -> out.add(COMMENTS_REPLY)
                "comment_like", "comments_like" -> out.add(COMMENTS_LIKE)
                "comment_delete", "comments_delete" -> out.add(COMMENTS_DELETE)
                "danmaku", "danmu", "barrage" -> out.add(DANMAKU)
                "danmaku_send", "danmu_send" -> out.add(DANMAKU_SEND)
                "emoticon", "emoticons" -> out.add(EMOTICONS)
                "emoji", "emojis" -> out.add(EMOJIS)
                "report", "report_comment" -> out.add(REPORT)
                "upload_picture", "upload" -> out.add(UPLOAD_PICTURE)
                "share", "sharing" -> out.add(SHARE)
                "downloads", "download" -> out.add(DOWNLOAD)
                "login", "auth" -> out.add(AUTH)
                else -> out.add(value)
            }
        }
        return out
    }
}

object PageTypes {
    const val HOME_FEED = "home.feed"
    const val SEARCH = "search"
    const val LIST_RANK = "list.rank"
    const val LIST_NEW = "list.new"
    const val LIST_CATEGORY = "list.category"
    const val LIST_CALENDAR = "list.calendar"
    const val LIBRARY_HISTORY = "library.history"
    const val LIBRARY_FAVORITES = "library.favorites"
    const val LIBRARY_LIKES = "library.likes"
    const val LIBRARY_FOLLOW = "library.follow"
    const val LIBRARY_RESERVATIONS = "library.reservations"
    const val LIBRARY_DOWNLOADS = "library.downloads"
}

enum class SourceKind { GATEWAY, PROTOCOL, LOCAL_JS }

data class SourceRecord(
    val id: String,
    val name: String,
    val kind: SourceKind,
    val baseUrl: String = "",
    val jsAsset: String = "",
    val jsPath: String = "",
    val packageUrl: String = "",
    val packageSha256: String = "",
    val packageVersion: String = "",
    val builtin: Boolean = false,
    val enabled: Boolean = true,
    val order: Int = 0,
    val manifestJson: String = "",
    val credentialJson: String = "",
) {
    val isGateway: Boolean get() = kind == SourceKind.GATEWAY
    val isLocalJs: Boolean get() = kind == SourceKind.LOCAL_JS
}

class SourceManifest(
    val id: String,
    val name: String,
    val version: String,
    val protocol: String,
    val description: String,
    val icon: String,
    val capabilities: Set<String>,
    val auth: AuthInfo?,
    val endpoints: Map<String, String>,
    val theme: SourceTheme?,
    val raw: JSONObject?,
    val adult: Boolean = false,
) {
    fun supports(cap: String): Boolean = capabilities.contains(cap)
    fun supportsAny(vararg caps: String): Boolean = caps.any(capabilities::contains)

    companion object {
        fun from(json: JSONObject): SourceManifest {
            val auth = json.obj("auth")?.let(AuthInfo::from)
            val theme = json.obj("brand")?.obj("theme")?.let(SourceTheme::from)
                ?: json.obj("theme")?.let(SourceTheme::from)
            return SourceManifest(
                id = json.str("id"),
                name = json.str("name"),
                version = json.str("version"),
                protocol = json.str("protocol"),
                description = json.str("description"),
                icon = json.str("icon"),
                capabilities = Cap.normalize(json.strList("capabilities")),
                auth = auth,
                endpoints = json.stringMap("endpoints"),
                theme = theme,
                raw = json,
                adult = json.has("adult") && !json.isNull("adult") && json.opt("adult") == true,
            )
        }

        fun fallback(id: String, name: String, capabilities: Set<String>): SourceManifest =
            SourceManifest(id, name, "", "1", "", "", capabilities, null, emptyMap(), null, null)
    }
}

class SourceTheme(val seed: String, val mode: String) {
    companion object {
        fun from(json: JSONObject) = SourceTheme(
            seed = json.str("seed"),
            mode = json.str("mode", "auto").ifEmpty { "auto" },
        )
    }
}

class AuthInfo(
    val required: Boolean,
    val methods: List<String>,
    val login: LoginFlow?,
    val credentialHeader: String,
    val credentialPrefix: String,
) {
    val methodsOrDefault: List<String>
        get() = methods.ifEmpty {
            if (login?.fields?.isNotEmpty() == true || login?.method?.isNotEmpty() == true) listOf("custom")
            else listOf("qrcode")
        }

    companion object {
        fun from(json: JSONObject) = AuthInfo(
            required = json.bool("required"),
            methods = json.strList("methods"),
            login = json.obj("login")?.let(LoginFlow::from),
            credentialHeader = json.str("credential_header"),
            credentialPrefix = json.str("credential_prefix"),
        )
    }
}

class LoginFlow(
    val title: String,
    val description: String,
    val method: String,
    val submitLabel: String,
    val fields: List<LoginField>,
    val successFields: List<String>,
) {
    companion object {
        fun from(json: JSONObject) = LoginFlow(
            title = json.str("title"),
            description = json.str("description"),
            method = json.str("method"),
            submitLabel = json.str("submit_label"),
            fields = json.arr("fields")?.objects()?.map(LoginField::from).orEmpty(),
            successFields = json.strList("success_fields"),
        )
    }
}

class LoginField(
    val key: String,
    val label: String,
    val type: String,
    val required: Boolean,
    val placeholder: String,
) {
    companion object {
        fun from(json: JSONObject) = LoginField(
            key = json.str("key"),
            label = json.str("label"),
            type = json.str("type", "text").ifEmpty { "text" },
            required = json.bool("required"),
            placeholder = json.str("placeholder"),
        )
    }
}

class UIManifest(
    val navigation: List<NavGroup>,
    val homeTabs: List<HomeTab>,
    val defaultPage: String,
    val labels: Map<String, String>,
    val newGenderTabs: Boolean,
    val display: UiDisplay = UiDisplay(),
) {
    companion object {
        val EMPTY = UIManifest(emptyList(), emptyList(), "", emptyMap(), true)

        fun from(json: JSONObject) = UIManifest(
            navigation = json.arr("navigation")?.objects()?.map(NavGroup::from).orEmpty(),
            homeTabs = json.arr("home_tabs")?.objects()?.map(HomeTab::from).orEmpty(),
            defaultPage = json.str("default_page"),
            labels = json.stringMap("labels"),
            newGenderTabs = if (json.has("new_gender_tabs")) json.bool("new_gender_tabs") else true,
            display = json.obj("display")?.let(UiDisplay::from) ?: UiDisplay(),
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("navigation", JSONArray().apply {
            navigation.forEach { group ->
                put(JSONObject().apply {
                    put("title", group.title)
                    put("icon", group.icon)
                    put("items", JSONArray().apply {
                        group.items.forEach { item ->
                            put(JSONObject().apply {
                                put("title", item.title)
                                put("icon", item.icon)
                                put("page", item.page)
                                put("params", JSONObject().apply {
                                    item.params.forEach { (key, value) -> put(key, value) }
                                })
                            })
                        }
                    })
                })
            }
        })
        put("home_tabs", JSONArray().apply {
            homeTabs.forEach { tab ->
                put(JSONObject().apply {
                    put("key", tab.key)
                    put("title", tab.title)
                    put("channel", tab.channel)
                    put("requires_auth", tab.requiresAuth)
                    put("category_tag", tab.categoryTag)
                })
            }
        })
        put("default_page", defaultPage)
        put("labels", JSONObject().apply { labels.forEach { (key, value) -> put(key, value) } })
        put("new_gender_tabs", newGenderTabs)
        put("display", display.toJson())
    }
}

class BadgeStyle(val bg: String, val fg: String) {
    companion object {
        fun from(json: JSONObject) = BadgeStyle(json.optString("bg"), json.optString("fg", "#ffffff"))
    }
}

class UiDisplay(
    val coverAspect: String = "",
    val paging: String = "",
    val hoverPreview: Boolean = false,
    val previewMuted: Boolean = false,
    val showBadges: Boolean = true,
    val showDuration: Boolean = false,
    val badgeStyles: Map<String, BadgeStyle> = emptyMap(),
) {
    fun landscape(): Boolean =
        coverAspect == "landscape" || coverAspect == "horizontal" || coverAspect == "16:9"

    fun pagesByDefault(): Boolean = paging != "load_more" && paging != "lazy"

    fun toJson(): JSONObject = JSONObject().apply {
        put("cover_aspect", coverAspect)
        put("paging", paging)
        put("hover_preview", hoverPreview)
        put("preview_muted", previewMuted)
        put("show_badges", showBadges)
        put("show_duration", showDuration)
        put("badge_styles", JSONObject().apply {
            badgeStyles.forEach { (name, style) ->
                put(name, JSONObject().put("bg", style.bg).put("fg", style.fg))
            }
        })
    }

    companion object {
        fun from(json: JSONObject): UiDisplay {
            val styles = LinkedHashMap<String, BadgeStyle>()
            json.obj("badge_styles")?.let { map ->
                val keys = map.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val style = map.optJSONObject(key) ?: continue
                    val bg = style.optString("bg")
                    if (bg.isNotBlank()) {
                        styles[key] = BadgeStyle(bg, style.optString("fg", "#ffffff"))
                    }
                }
            }
            return UiDisplay(
                coverAspect = json.str("cover_aspect").lowercase(),
                paging = json.str("paging").ifBlank { json.str("pagination") }.lowercase(),
                hoverPreview = json.bool("hover_preview"),
                previewMuted = json.bool("preview_muted"),
                showBadges = if (json.has("show_badges")) json.bool("show_badges") else true,
                showDuration = json.bool("show_duration"),
                badgeStyles = styles,
            )
        }
    }
}

class NavGroup(val title: String, val icon: String, val items: List<NavItem>) {
    companion object {
        fun from(json: JSONObject) = NavGroup(
            title = json.str("title"),
            icon = json.str("icon"),
            items = json.arr("items")?.objects()?.map(NavItem::from).orEmpty(),
        )
    }
}

class NavItem(
    val title: String,
    val icon: String,
    val page: String,
    val params: Map<String, String>,
    val actions: List<NavAction>,
) {
    companion object {
        fun from(json: JSONObject) = NavItem(
            title = json.str("title"),
            icon = json.str("icon"),
            page = json.str("page"),
            params = json.stringMap("params"),
            actions = json.arr("actions")?.objects()?.map(NavAction::from).orEmpty(),
        )
    }
}

class NavAction(val id: String, val title: String, val icon: String, val type: String, val method: String) {
    companion object {
        fun from(json: JSONObject) = NavAction(
            id = json.str("id"), title = json.str("title"), icon = json.str("icon"),
            type = json.str("type"), method = json.str("method"),
        )
    }
}

class HomeTab(
    val key: String,
    val title: String,
    val channel: String,
    val requiresAuth: Boolean,
    val categoryTag: String,
) {
    companion object {
        fun from(json: JSONObject) = HomeTab(
            key = json.str("key"),
            title = json.str("title"),
            channel = json.str("channel"),
            requiresAuth = json.bool("requires_auth"),
            categoryTag = json.str("category_tag"),
        )
    }
}

class Item(
    val id: String,
    val title: String,
    val cover: String,
    val description: String,
    val type: String,
    val updatedAt: String,
    val episodeCount: Int,
    val badges: List<String>,
    val tags: List<String>,
    val extra: JSONObject?,
) {
    fun extraString(key: String): String = extra?.str(key).orEmpty()
    fun extraInt(key: String): Int = extra?.int(key) ?: 0
    fun extraLong(key: String): Long = extra?.long(key) ?: 0L
    fun extraBool(key: String): Boolean = extra?.bool(key) ?: false
    fun backdrop(): String = extraString("backdrop").ifEmpty { cover }
    fun durationSec(): Int = extraInt("duration_sec").let { if (it > 0) it else (extraInt("duration_ms") / 1000) }
    fun previewUrl(): String = extraString("preview").ifEmpty {
        val vid = extraString("vid").ifEmpty { id }
        if (vid.isNotBlank()) "https://d.surrit.com/$vid/preview.mp4" else ""
    }

    /** Compact hand-off for DetailActivity; keeps feed-only ids such as vid. */
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("cover", cover)
        put("description", description)
        put("type", type)
        put("updated_at", updatedAt)
        put("episode_count", episodeCount)
        put("badges", org.json.JSONArray(badges))
        put("tags", org.json.JSONArray(tags))
        extra?.let { put("extra", it) }
    }

    val displaySubtitle: String
        get() = when {
            updatedAt.isNotEmpty() -> updatedAt
            episodeCount > 0 -> "全 $episodeCount 集"
            tags.isNotEmpty() -> tags.joinToString(" · ")
            else -> ""
        }

    companion object {
        fun from(json: JSONObject): Item {
            val extra = json.obj("extra")
            return Item(
                id = json.str("id").ifEmpty { json.str("item_id") },
                title = json.str("title"),
                cover = json.str("cover"),
                description = json.str("description"),
                type = json.str("type"),
                updatedAt = json.str("updated_at"),
                episodeCount = json.int("episode_count").takeIf { it > 0 }
                    ?: (extra?.int("episode_cnt") ?: 0),
                badges = json.strList("badges"),
                tags = json.strList("tags"),
                extra = extra,
            )
        }

        fun minimal(id: String, title: String, cover: String = "") =
            Item(id, title, cover, "", "", "", 0, emptyList(), emptyList(), null)
    }
}

class ItemPage(val items: List<Item>, val next: String, val total: Int) {
    val hasMore: Boolean get() = next.isNotEmpty()
    companion object {
        val EMPTY = ItemPage(emptyList(), "", 0)
        fun from(json: JSONObject) = ItemPage(
            items = (
                json.arr("items")
                    ?: json.arr("seasons")
                    ?: json.arr("list")
                )?.objects()?.map(Item::from).orEmpty(),
            next = json.str("next"),
            total = json.int("total"),
        )
    }
}

class Episode(
    val id: String,
    val index: Int,
    val title: String,
    val durationSec: Int,
    val extra: JSONObject?,
) {
    val displayTitle: String
        get() = when {
            title.isEmpty() -> if (index > 0) "第 $index 集" else "正片"
            title.all { it.isDigit() } && index > 0 -> "第 $index 集"
            else -> title
        }

    companion object {
        fun from(json: JSONObject) = Episode(
            id = json.str("id"),
            index = json.int("index"),
            title = json.str("title"),
            durationSec = json.int("duration_sec"),
            extra = json.obj("extra"),
        )
    }
}

class EpisodePage(val episodes: List<Episode>, val next: String) {
    val hasMore: Boolean get() = next.isNotEmpty()
    companion object {
        fun from(json: JSONObject) = EpisodePage(
            episodes = json.arr("episodes")?.objects()?.map(Episode::from).orEmpty(),
            next = json.str("next"),
        )
    }
}

data class PlayRequest(
    val itemId: String,
    val episodeId: String,
    val quality: String = "auto",
    val maxHeight: Int = 0,
    val prewarm: Boolean = false,
    val transcode: Boolean = false,
    val skipWarm: Boolean = false,
    val preview: Boolean = false,
    val contentType: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("item_id", itemId)
        put("episode_id", episodeId)
        if (quality.isNotEmpty()) put("quality", quality)
        if (maxHeight > 0) put("prefer", JSONObject().put("max_height", maxHeight))
        if (prewarm) put("prewarm", true)
        if (transcode) put("transcode", true)
        if (skipWarm) put("skip_warm", true)
        if (preview) put("preview", true)
        if (contentType.isNotBlank()) put("content_type", contentType)
    }
}

/**
 * One source-declared skip range. `type` is opening/middle/ending; times are
 * milliseconds. `endMs < 0` means "until the end" (valid only for ending),
 * matching FongMi/CatVod's `skips` protocol.
 */
class SkipSegment(
    val type: String,
    val startMs: Long,
    val endMs: Long,
) {
    val isOpening: Boolean get() = type == "opening"
    val isMiddle: Boolean get() = type == "middle"
    val isEnding: Boolean get() = type == "ending"
    val isToEnd: Boolean get() = endMs < 0

    fun isValid(): Boolean {
        if (startMs < 0) return false
        if (!isOpening && !isMiddle && !isEnding) return false
        return if (isToEnd) isEnding && startMs > 0 else endMs > startMs
    }

    fun contains(positionMs: Long): Boolean =
        isValid() && positionMs >= startMs && (isToEnd || positionMs < endMs)

    companion object {
        private fun normalizeType(value: String): String = when (value.lowercase()) {
            "intro", "opening", "head" -> "opening"
            "outro", "ending", "credits", "tail" -> "ending"
            "middle", "recap", "ad", "advert" -> "middle"
            else -> value.lowercase()
        }

        fun from(json: JSONObject): SkipSegment? {
            val type = normalizeType(json.str("type"))
            val start = when {
                json.has("start_ms") && !json.isNull("start_ms") -> json.long("start_ms")
                json.has("start") && !json.isNull("start") -> json.long("start")
                else -> -1L
            }
            val end = when {
                json.has("end_ms") && !json.isNull("end_ms") -> json.long("end_ms")
                json.has("end") && !json.isNull("end") -> json.long("end")
                else -> -1L
            }
            return SkipSegment(type, start, end).takeIf { it.isValid() }
        }

        /**
         * Accepts the common source shapes: `skips`/`skip_segments` arrays,
         * plus `intro`/`outro`/`opening`/`ending` objects for simpler sources.
         */
        fun listFrom(json: JSONObject): List<SkipSegment> {
            val out = ArrayList<SkipSegment>(4)
            val arrays = listOf("skips", "skip_segments", "skipSegments")
            for (key in arrays) {
                val array = json.arr(key) ?: continue
                array.objects().forEach { item ->
                    from(item)?.let(out::add)
                }
            }
            for ((key, type) in listOf(
                "intro" to "opening",
                "opening" to "opening",
                "outro" to "ending",
                "ending" to "ending",
            )) {
                val obj = json.obj(key) ?: continue
                from(JSONObject(obj.toString()).put("type", type))?.let(out::add)
            }
            return out.distinctBy { "${it.type}:${it.startMs}:${it.endMs}" }
        }
    }
}

/** Host-validated, credential-free V2 playback; never populated by the legacy JSON decoder. */
class DirectPlayback internal constructor(val sourceId: String, val expiresAtMs: Long)

/** Progress-bar preview sprite sheet (`extra.thumbs`). May span several sheets. */
class ThumbStrip(
    val url: String,
    val cols: Int,
    val rows: Int,
    val count: Int,
    val tileWidth: Int,
    val tileHeight: Int,
    val intervalSec: Double,
    val urls: List<String> = if (url.isNotEmpty()) listOf(url) else emptyList(),
) {
    val sheetUrls: List<String> get() = urls.ifEmpty { if (url.isNotEmpty()) listOf(url) else emptyList() }

    /** Global thumbnail index for a target time; `count` is the total across sheets. */
    fun indexAt(targetMs: Long, durationMs: Long): Int {
        val sec = targetMs / 1000.0
        val raw = if (intervalSec > 0.0) kotlin.math.floor(sec / intervalSec).toInt()
        else kotlin.math.floor(targetMs.toDouble() / durationMs.coerceAtLeast(1L) * count).toInt()
        return raw.coerceIn(0, count.coerceAtLeast(1) - 1)
    }

    companion object {
        fun from(json: JSONObject?): ThumbStrip? {
            if (json == null) return null
            val urls = ArrayList<String>()
            json.optJSONArray("urls")?.let { array ->
                for (i in 0 until array.length()) {
                    val value = (array.opt(i) as? String)?.trim().orEmpty()
                    if (value.isNotEmpty() && urls.size < 512) urls.add(value)
                }
            }
            var url = json.str("url").trim()
            if (url.isEmpty()) url = urls.firstOrNull().orEmpty()
            if (urls.isEmpty() && url.isNotEmpty()) urls.add(url)
            if (url.isEmpty()) return null
            val cols = json.int("cols").takeIf { it > 0 } ?: 10
            val rows = json.int("rows").takeIf { it > 0 } ?: 1
            val tileW = json.int("tile_width").takeIf { it > 0 } ?: 240
            val tileH = json.int("tile_height").takeIf { it > 0 } ?: 136
            if (cols > 64 || rows > 64 || tileW > 4096 || tileH > 4096) return null
            val perSheet = (cols * rows).coerceAtLeast(1)
            val maxCount = perSheet * urls.size.coerceAtLeast(1)
            val requested = json.int("count")
            val count = when {
                requested in 1..maxCount -> requested
                requested > maxCount -> maxCount
                else -> perSheet
            }
            val interval = json.dbl("interval_sec").takeIf { it >= 0.0 } ?: 0.0
            return ThumbStrip(url, cols, rows, count, tileW, tileH, interval, urls)
        }
    }
}

class MediaPlan(
    val itemId: String,
    val episodeId: String,
    val streams: List<Stream>,
    val decryption: DecryptionSpec,
    val expiresAt: String,
    val nextEpisodeId: String,
    val downgraded: Boolean,
    val durationMs: Long,
    val extra: JSONObject?,
    /**
     * Source-declared intro/recap/outro ranges (FongMi/CatVod `skips` shape).
     * The client decides whether to skip, so the feature stays opt-in.
     */
    val skipSegments: List<SkipSegment> = emptyList(),
    val directPlayback: DirectPlayback? = null,
    val thumbs: ThumbStrip? = ThumbStrip.from(extra?.obj("thumbs")),
    /** Host-filtered media headers for HLS/progressive requests. */
    val mediaHeaders: Map<String, String> = emptyMap(),
) {
    val bestStream: Stream? get() = streams.firstOrNull()

    /**
     * Expiry of signed media URLs. Accepts epoch seconds/milliseconds and the
     * common ISO-8601 forms; returns 0 when the source does not publish one.
     */
    fun expiryEpochMs(): Long {
        directPlayback?.let { return it.expiresAtMs }
        val raw = expiresAt.trim()
        if (raw.isEmpty()) return 0L
        raw.toLongOrNull()?.let { value ->
            return when {
                value <= 0L -> 0L
                // Epoch milliseconds (current values are ~1.7e12).
                value > 100_000_000_000L -> value
                // Epoch seconds (after 2001).
                value > 1_000_000_000L -> value * 1000L
                // A small number is a TTL in seconds, not a 1970 timestamp.
                else -> System.currentTimeMillis() + value * 1000L
            }
        }
        val zonedPatterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
        val utc = java.text.SimpleDateFormat("", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        for (pattern in zonedPatterns) {
            utc.applyPattern(pattern)
            runCatching { utc.parse(raw) }.getOrNull()?.let { return it.time }
        }
        // Gateway timestamps without a zone are local wall-clock time, not UTC.
        val localPatterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy/MM/dd HH:mm:ss",
        )
        val local = java.text.SimpleDateFormat("", Locale.US)
        for (pattern in localPatterns) {
            local.applyPattern(pattern)
            runCatching { local.parse(raw) }.getOrNull()?.let { return it.time }
        }
        return 0L
    }

    fun isExpired(nowMs: Long = System.currentTimeMillis(), skewMs: Long = 20_000L): Boolean {
        val expiry = expiryEpochMs()
        return expiry > 0L && nowMs + skewMs >= expiry
    }

    /** The stream to use for a requested max height; prefers decodable codecs. */
    fun pickStream(maxHeight: Int, preferCodec: String = ""): Stream? {
        if (streams.isEmpty()) return null
        val filtered = if (maxHeight > 0) streams.filter { it.height == 0 || it.height <= maxHeight } else streams
        val pool = filtered.ifEmpty { streams }
        if (preferCodec.isNotEmpty()) {
            val preferred = pool.filter { stream ->
                val codec = stream.codec.lowercase()
                if (preferCodec.equals("avc", true)) {
                    codec.contains("avc") || codec.contains("h264")
                } else {
                    codec.contains(preferCodec, true)
                }
            }
            preferred.maxByOrNull { it.height }?.let { return it }
        }
        return pool.maxByOrNull { if (it.height == 0) Int.MAX_VALUE else it.height }
            ?: streams.firstOrNull()
    }

    companion object {
        fun from(json: JSONObject): MediaPlan {
            val extra = json.obj("extra")
            return MediaPlan(
                itemId = json.str("item_id"),
                episodeId = json.str("episode_id"),
                streams = json.arr("streams")?.objects()?.map(Stream::from).orEmpty(),
                decryption = json.obj("decryption")?.let(DecryptionSpec::from) ?: DecryptionSpec.NONE,
                expiresAt = json.str("expires_at"),
                nextEpisodeId = json.str("next_episode_id"),
                downgraded = json.bool("downgraded"),
                durationMs = json.long("duration_ms"),
                extra = extra,
                skipSegments = SkipSegment.listFrom(json),
                thumbs = ThumbStrip.from(extra?.obj("thumbs")),
            )
        }
    }
}

private val resolutionPairPattern = Regex("""^\s*(\d{3,4})\s*[xX×]\s*(\d{3,4})\s*$""")
private val resolutionSinglePattern = Regex("""^\s*(\d{3,4})\s*[pP]?\s*$""")

/** Returns a height-style label for dimension strings such as 1920x1080 or 1080p. */
internal fun qualityResolutionLabel(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    resolutionPairPattern.matchEntire(text)?.let { match ->
        val width = match.groupValues[1].toIntOrNull() ?: return null
        val height = match.groupValues[2].toIntOrNull() ?: return null
        return "${minOf(width, height)}P"
    }
    resolutionSinglePattern.matchEntire(text)?.let { match ->
        return "${match.groupValues[1]}P"
    }
    return null
}

internal fun isDimensionResolutionLabel(raw: String): Boolean =
    resolutionPairPattern.matches(raw.trim())

class Stream(
    val id: String,
    val quality: String,
    val height: Int,
    val width: Int,
    val bandwidth: Int,
    val codec: String,
    val container: String,
    val url: String,
    val mimeType: String,
    val extra: JSONObject?,
    val decryption: DecryptionSpec? = null,
) {
    val effectiveHeight: Int
        get() = if (width > 0 && height > 0) minOf(width, height) else height

    val label: String
        get() = when {
            quality.isNotEmpty() -> quality
            effectiveHeight >= 2160 -> "2160P"
            effectiveHeight >= 1080 -> "1080P"
            effectiveHeight >= 720 -> "720P"
            effectiveHeight >= 480 -> "480P"
            effectiveHeight > 0 -> "${effectiveHeight}P"
            else -> "自动"
        }

    /** Resolution shown in the player UI: `1920x1080` / `1080p` -> `1080P`. */
    val displayLabel: String
        get() = qualityResolutionLabel(quality)
            ?: quality.trim().takeIf { it.isNotEmpty() }
            ?: effectiveHeight.takeIf { it > 0 }?.let { "${it}P" }
            ?: "自动"

    companion object {
        fun from(json: JSONObject) = Stream(
            id = json.str("id"),
            quality = json.str("quality"),
            height = json.int("height"),
            width = json.int("width"),
            bandwidth = json.int("bandwidth"),
            codec = json.str("codec"),
            container = json.str("container"),
            url = json.str("url"),
            mimeType = json.str("mime_type"),
            extra = json.obj("extra"),
            decryption = json.obj("decryption")?.let(DecryptionSpec::from),
        )
    }
}

class DecryptionSpec(
    val required: Boolean,
    val algorithm: String,
    val location: String,
    val handler: String,
    val keyHex: String,
    val ivSize: Int,
    val params: Map<String, String>,
) {
    companion object {
        val NONE = DecryptionSpec(false, "none", "server", "", "", 0, emptyMap())
        fun from(json: JSONObject) = DecryptionSpec(
            required = json.bool("required"),
            algorithm = json.str("algorithm", "none").ifEmpty { "none" },
            location = json.str("location", "server").ifEmpty { "server" },
            handler = json.str("handler"),
            keyHex = json.str("key_hex"),
            ivSize = json.int("iv_size"),
            params = json.stringMap("params"),
        )
    }
}

class ItemStats(
    val episodeCount: Int,
    val episodeIndex: Int,
    val playCount: Long,
    val likeCount: Long,
    val commentCount: Long,
    val followCount: Long,
    val favoriteCount: Long,
    val seasonIndex: Int,
    val multiSeason: Boolean,
    val status: Int,
    val durationSec: Int,
    val categories: List<String>,
    val liked: Boolean,
    val likeCountOrNull: Long? = likeCount,
    val favoriteCountOrNull: Long? = favoriteCount,
    val commentCountOrNull: Long? = commentCount,
    val likedOrNull: Boolean? = liked,
) {
    companion object {
        fun from(json: JSONObject): ItemStats? {
            if (json.has("error") && !json.isNull("error")) return null
            fun count(key: String) = json.opt(key)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }
            val like = count("like_count")
            val favorite = count("favorite_count")
            val comment = count("comment_count")
            val likedValue = when (json.opt("liked")?.toString()?.lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
            return ItemStats(
                episodeCount = json.int("episode_cnt"),
                episodeIndex = json.int("episode_index"),
                playCount = json.long("play_count"),
                likeCount = like ?: 0,
                commentCount = comment ?: 0,
                followCount = json.long("follow_count"),
                favoriteCount = favorite ?: 0,
                seasonIndex = json.int("season_index"),
                multiSeason = json.bool("multi_season"),
                status = json.int("status"),
                durationSec = json.int("duration_sec"),
                categories = json.strList("categories"),
                liked = likedValue ?: false,
                likeCountOrNull = like,
                favoriteCountOrNull = favorite,
                commentCountOrNull = comment,
                likedOrNull = likedValue,
            )
        }
    }
}

class CalendarResult(
    val dates: List<String>,
    val currentDate: String,
    val defaultDate: String,
    val targetDate: String,
    val items: List<Item>,
    val next: String,
) {
    companion object {
        fun from(json: JSONObject) = CalendarResult(
            dates = json.strList("dates"),
            currentDate = json.str("current_date"),
            defaultDate = json.str("default_date"),
            targetDate = json.str("target_date"),
            items = json.arr("items")?.objects()?.map(Item::from).orEmpty(),
            next = json.str("next"),
        )
    }
}

class SuggestResult(val words: List<String>, val items: List<Item>) {
    companion object {
        fun from(json: JSONObject) = SuggestResult(
            words = json.strList("words"),
            items = json.arr("items")?.objects()?.map(Item::from).orEmpty(),
        )
    }
}

class HotSearchWord(
    val word: String,
    val seriesId: String,
    val cover: String,
    val episodeCount: Int,
    val score: String,
) {
    companion object {
        fun from(json: JSONObject) = HotSearchWord(
            word = json.str("word"),
            seriesId = json.str("series_id"),
            cover = json.str("cover"),
            episodeCount = json.int("episode_count"),
            score = json.str("score"),
        )
    }
}

class HotSearchBoard(val name: String, val items: List<HotSearchWord>) {
    companion object {
        fun from(json: JSONObject) = HotSearchBoard(
            name = json.str("name"),
            items = json.arr("items")?.objects()?.map(HotSearchWord::from).orEmpty(),
        )
    }
}

class HotSearchResult(val guesses: List<HotSearchWord>, val boards: List<HotSearchBoard>) {
    companion object {
        fun from(json: JSONObject) = HotSearchResult(
            guesses = json.arr("guesses")?.objects()?.map(HotSearchWord::from).orEmpty(),
            boards = json.arr("boards")?.objects()?.map(HotSearchBoard::from).orEmpty(),
        )
    }
}

class PersonProfile(
    val userId: String,
    val name: String,
    val avatar: String,
    val description: String,
    val tags: List<String>,
    val labels: List<String>,
    val followers: Long,
    val likes: Long,
) {
    companion object {
        fun from(json: JSONObject) = PersonProfile(
            userId = json.str("user_id"),
            name = json.str("name"),
            avatar = json.str("avatar"),
            description = json.str("description"),
            tags = json.strList("tags"),
            labels = json.strList("labels"),
            followers = json.long("followers"),
            likes = json.long("likes"),
        )
    }
}

class DanmakuLine(
    val id: String,
    val time: Double,
    val text: String,
    val color: String,
    val mode: String,
    val likeCount: Int,
    val liked: Boolean,
    val userName: String,
) {
    companion object {
        fun from(json: JSONObject) = DanmakuLine(
            id = json.str("id"),
            time = json.dbl("t"),
            text = json.str("text"),
            color = json.str("color", "#FFFFFF").let { if (it == "#FFFFFF") it else it.ifEmpty { "#FFFFFF" } },
            mode = json.str("mode", "scroll").ifEmpty { "scroll" },
            likeCount = json.int("like_count"),
            liked = json.bool("liked"),
            userName = json.str("user_name"),
        )
    }
}

class FilterOption(val id: String, val label: String, val parent: String) {
    companion object {
        fun from(json: JSONObject) = FilterOption(json.str("id"), json.str("label"), json.str("parent"))
    }
}

class FilterGroup(
    val key: String,
    val title: String,
    val multi: Boolean,
    val dependsOn: String,
    val options: List<FilterOption>,
) {
    companion object {
        fun from(json: JSONObject) = FilterGroup(
            key = json.str("key"),
            title = json.str("title"),
            multi = json.bool("multi"),
            dependsOn = json.str("depends_on"),
            options = json.arr("options")?.objects()?.map(FilterOption::from).orEmpty(),
        )
    }
}

class RankMeta(val groups: List<FilterGroup>, val defaults: Map<String, String>) {
    companion object {
        fun from(json: JSONObject) = RankMeta(
            groups = json.arr("groups")?.objects()?.map(FilterGroup::from).orEmpty(),
            defaults = json.stringMap("defaults"),
        )
    }
}

data class CommentImage(
    val url: String,
    val thumbUrl: String = "",
    val width: Int = 0,
    val height: Int = 0,
) {
    companion object {
        fun from(json: JSONObject) = CommentImage(
            url = json.str("url"),
            thumbUrl = json.str("thumb_url"),
            width = json.int("width"),
            height = json.int("height"),
        )
    }
}

class Comment(
    val id: String,
    val text: String,
    val userName: String,
    val avatar: String,
    val createdAt: Long,
    val likeCount: Long,
    val replyCount: Long,
    val liked: Boolean,
    val isMine: Boolean,
    val replies: List<Comment> = emptyList(),
    val score: String = "",
    val replyTo: String = "",
    val isReply: Boolean = false,
    val images: List<CommentImage> = emptyList(),
) {
    fun copy(liked: Boolean = this.liked, likeCount: Long = this.likeCount): Comment =
        Comment(id, text, userName, avatar, createdAt, likeCount, replyCount, liked, isMine, replies, score, replyTo, isReply, images)

    companion object {
        fun from(json: JSONObject): Comment {
            val nested = (
                json.optJSONArray("replies")?.objects()
                    ?: json.optJSONObject("replies")?.optJSONArray("items")?.objects()
                ).orEmpty()
            return Comment(
                id = json.str("id"),
                text = json.str("text"),
                userName = json.str("user_name"),
                avatar = json.str("avatar"),
                createdAt = json.long("created_at"),
                likeCount = json.long("like_count"),
                replyCount = json.long("reply_count"),
                liked = json.bool("liked"),
                isMine = json.bool("is_mine"),
                replies = nested.map { from(it) },
                score = json.str("score"),
                replyTo = json.str("reply_to"),
                isReply = json.bool("is_reply"),
                images = json.arr("images")?.objects()?.map(CommentImage::from)
                    ?.filter { it.url.isNotBlank() || it.thumbUrl.isNotBlank() }.orEmpty(),
            )
        }
    }
}

class CommentPage(
    val items: List<Comment>,
    val total: Int,
    val next: String,
    val hasMore: Boolean,
    val source: String,
    val score: String = "",
    val scoreCount: Long = 0,
) {
    companion object {
        fun from(json: JSONObject) = CommentPage(
            items = json.arr("items")?.objects()?.map(Comment::from).orEmpty(),
            total = json.int("total"),
            next = json.str("next"),
            hasMore = json.bool("has_more"),
            source = json.str("source"),
            score = json.str("score"),
            scoreCount = json.long("score_count"),
        )
    }
}

class DanmakuPage(
    val items: List<DanmakuLine>,
    val next: String,
    val hasMore: Boolean,
    val source: String,
    val notice: String,
) {
    companion object {
        fun from(json: JSONObject) = DanmakuPage(
            items = json.arr("items")?.objects()?.map(DanmakuLine::from).orEmpty(),
            next = json.str("next"),
            hasMore = json.bool("has_more"),
            source = json.str("source"),
            notice = json.str("notice"),
        )
    }
}

class LoginQr(val token: String, val image: String, val expireAt: Long, val copywriting: String) {
    companion object {
        fun from(json: JSONObject) = LoginQr(
            token = json.str("token"),
            image = json.str("image"),
            expireAt = json.long("expire_at"),
            copywriting = json.str("copywriting"),
        )
    }
}

// This is a gateway session handle, not a client authentication credential.
class SmsLoginSession(val sessionId: String, val loginUrl: String, val status: String, val expireAt: Long) {
    companion object {
        fun from(json: JSONObject) = SmsLoginSession(
            sessionId = json.str("session_id"),
            loginUrl = json.str("login_url"),
            status = json.str("status"),
            expireAt = json.long("expire_at"),
        )
    }
}

internal fun isSmsLoginMethod(method: String): Boolean = method.lowercase() in setOf(
    "sms", "sms_login", "mobile", "sms_code", "browser_sms", "sms_browser",
)

class AccountUser(
    val loggedIn: Boolean,
    val userId: String,
    val userName: String,
    val avatar: String,
) {
    companion object {
        val GUEST = AccountUser(false, "", "", "")
        fun from(json: JSONObject) = AccountUser(
            loggedIn = json.bool("logged_in"),
            userId = json.str("user_id"),
            userName = json.str("user_name"),
            avatar = json.str("avatar"),
        )
    }
}

class LoginStatus(
    val status: String,
    val description: String,
    val loggedIn: Boolean,
    val user: AccountUser?,
) {
    val confirmed: Boolean get() = status == "confirmed"
    companion object {
        fun from(json: JSONObject) = LoginStatus(
            status = json.str("status"),
            description = json.str("description"),
            loggedIn = json.bool("logged_in"),
            user = json.obj("user")?.let(AccountUser::from),
        )
    }
}

class RelatedAdaptation(
    val item: Item,
    val kind: String,
    val label: String,
    val current: Boolean,
) {
    companion object {
        fun from(json: JSONObject): RelatedAdaptation? {
            val item = json.obj("item")?.let(Item::from) ?: return null
            return RelatedAdaptation(
                item = item,
                kind = json.str("kind"),
                label = json.str("label"),
                current = json.bool("current"),
            )
        }
    }
}

class RelatedWorks(
    val novel: JSONObject?,
    val adaptations: List<RelatedAdaptation>,
    val comics: List<Item>,
    val recommends: List<Item>,
) {
    companion object {
        val EMPTY = RelatedWorks(null, emptyList(), emptyList(), emptyList())
        fun from(json: JSONObject): RelatedWorks {
            return RelatedWorks(
                novel = json.obj("novel"),
                adaptations = json.arr("adaptations")?.objects()?.mapNotNull(RelatedAdaptation::from).orEmpty(),
                comics = json.arr("comics")?.objects()?.map(Item::from).orEmpty(),
                recommends = json.arr("recommends")?.objects()?.map(Item::from).orEmpty(),
            )
        }
    }
}

class Emoticon(val id: String, val name: String, val url: String) {
    companion object {
        fun from(json: JSONObject) = Emoticon(
            id = json.str("id").ifEmpty { json.str("emoticon_id") },
            name = json.str("name").ifEmpty { json.str("emoticon_name") },
            url = json.str("url").ifEmpty { json.str("emoticon_url") },
        )
    }
}

class HistoryEntry(
    val sourceId: String,
    val itemId: String,
    val title: String,
    val cover: String,
    val episodeId: String,
    val episodeIndex: Int,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
) {
    val progress: Float
        get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

class SourceException(
    override val message: String,
    val code: Int = 0,
    val kind: Kind = Kind.BUSINESS,
    cause: Throwable? = null,
    val protocolCode: String? = null,
) : Exception(message, cause) {
    enum class Kind { NETWORK, TIMEOUT, HTTP, BUSINESS, PARSE, UNSUPPORTED, JS, GATEWAY }
}