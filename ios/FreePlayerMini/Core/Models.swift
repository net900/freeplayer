import Foundation

/// Capability tokens shared with the Android client. The manifest is the only
/// source of truth: anything outside this vocabulary is ignored and logged.
enum Cap {
    static let feed = "feed"
    static let search = "search"
    static let aggregateSearch = "aggregate_search"
    static let detail = "detail"
    static let episodes = "episodes"
    static let play = "play"
    static let rank = "rank"
    static let rankMeta = "rank_meta"
    static let new = "new"
    static let category = "category"
    static let categoryMeta = "category_meta"
    static let calendar = "calendar"
    static let suggest = "suggest"
    static let hotSearch = "hot_search"
    static let searchFilter = "search_filter"
    static let person = "person"
    static let personWorks = "person_works"
    static let stats = "stats"
    static let hero = "hero"
    static let relatedWorks = "related_works"
    static let danmaku = "danmaku"
    static let danmakuSend = "danmaku_send"
    static let comments = "comments"
    static let commentsReply = "comments_reply"
    static let commentsLike = "comments_like"
    static let commentsDelete = "comments_delete"
    static let like = "like"
    static let favorite = "favorite"
    static let follow = "follow"
    static let reservation = "reservation"
    static let reserve = "reserve"
    static let subscribe = "subscribe"
    static let share = "share"
    static let report = "report"
    static let uploadPicture = "upload_picture"
    static let emojis = "emojis"
    static let auth = "auth"
    static let download = "download"
    static let multiSeason = "multi_season"
    static let quality = "quality"
    static let subtitle = "subtitle"
    static let subtitles = "subtitles"
    static let album = "album"
    static let related = "related"
    static let decryptor = "decryptor"
    static let uiManifest = "ui_manifest"
    static let uiPage = "ui_page"
    static let emoticons = "emoticons"
    static let progress = "progress"
    static let history = "history"
    static let favorites = "favorites"
    static let likes = "likes"
    static let follows = "follows"
    static let calendarPage = "calendar"

    /// Capabilities this iOS build can actually render. Anything else is
    /// deliberately invisible even if a manifest declares it, so the UI can
    /// never show a dead button.
    static let iosSupported: Set<String> = [
        feed, search, aggregateSearch, detail, episodes, play, rank, rankMeta, new,
        category, categoryMeta, calendar, suggest, hotSearch, searchFilter, person,
        personWorks, stats, hero, danmaku, danmakuSend, comments, commentsReply,
        commentsLike, commentsDelete, like, favorite, follow, reservation, reserve,
        subscribe, auth, uiManifest, uiPage, emoticons, emojis, history, favorites,
        likes, follows, progress, quality, album, related, relatedWorks, share,
        report, uploadPicture, download,
    ]

    static let vocabulary: Set<String> = [
        feed, search, detail, episodes, play, rank, new, category, calendar,
        uiManifest, uiPage, hero, suggest, hotSearch, searchFilter, person,
        personWorks, stats, auth, danmaku, comments, like, emojis,
        favorite, follow, reservation, reserve, favorites, history, likes, follows,
        progress, download, share, report, uploadPicture,
        subtitles, multiSeason, album, related, relatedWorks, decryptor,
        aggregateSearch, rankMeta, categoryMeta, danmakuSend, commentsReply,
        commentsLike, commentsDelete, subscribe, quality, subtitle, emoticons,
    ]

    /// Mirrors Android's `Cap.normalize`: aliases are collapsed at the source
    /// boundary so a supported feature is never hidden by an older spelling.
    static func normalize(_ raw: [String]) -> Set<String> {
        var out = Set<String>()
        for token in raw {
            let value = token.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if value.isEmpty { continue }
            switch value {
            case "likes", "like": out.insert(like)
            case "favorites", "favourite", "favourites", "favorite": out.insert(favorite)
            case "follows", "follow", "subscribe", "subscription": out.insert(follow)
            case "reservations", "reservation", "reserve": out.insert(reservation)
            case "ui", "ui_manifest": out.insert(uiManifest)
            case "subtitles", "subtitle": out.insert(subtitle)
            case "comment", "comments", "comment_add", "comments_add": out.insert(comments)
            case "comment_reply", "comments_reply": out.insert(commentsReply)
            case "comment_like", "comments_like": out.insert(commentsLike)
            case "comment_delete", "comments_delete": out.insert(commentsDelete)
            case "reserve_delete", "reservation_delete": out.insert(reservation)
            case "account": out.insert(auth)
            case "danmaku", "danmu", "barrage": out.insert(danmaku)
            case "danmaku_send", "danmu_send": out.insert(danmakuSend)
            case "emoticon", "emoticons": out.insert(emoticons)
            case "emoji", "emojis": out.insert(emojis)
            case "report", "report_comment": out.insert(report)
            case "upload_picture", "upload": out.insert(uploadPicture)
            case "share", "sharing": out.insert(share)
            case "downloads", "download": out.insert(download)
            case "login", "auth": out.insert(auth)
            case "related_works", "relatedworks": out.insert(relatedWorks)
            case "hot_search", "hotsearch": out.insert(hotSearch)
            case "search_filter", "searchfilter": out.insert(searchFilter)
            case "person_works", "personworks": out.insert(personWorks)
            case "ui_page", "uipage": out.insert(uiPage)
            default:
                if vocabulary.contains(value) || iosSupported.contains(value) { out.insert(value) }
            }
        }
        return out
    }
}

enum PageType {
    static let homeFeed = "home.feed"
    static let search = "search"
    static let listRank = "list.rank"
    static let listNew = "list.new"
    static let listCategory = "list.category"
    static let listCalendar = "list.calendar"
    static let detail = "detail"
    static let player = "player"
    static let libraryHistory = "library.history"
    static let libraryFavorites = "library.favorites"
    static let libraryLikes = "library.likes"
    static let libraryFollow = "library.follow"
    static let libraryReservations = "library.reservations"
    static let libraryDownloads = "library.downloads"
    static let v2Page = "page"

    static let all: [String] = [
        homeFeed, search, listRank, listNew, listCategory, listCalendar, detail,
        libraryHistory, libraryFavorites, libraryLikes, libraryFollow,
        libraryReservations, libraryDownloads, player,
    ]

    /// Pages this iOS build can actually route to. Downloads and the native
    /// player are intentionally absent so manifests cannot create dead entries.
    static let iosSupported: [String] = [
        homeFeed, search, listRank, listNew, listCategory, listCalendar, detail,
        libraryHistory, libraryFavorites, libraryLikes, libraryFollow,
        libraryReservations, libraryDownloads, v2Page,
    ]

    static func requiredCapability(for page: String) -> String? {
        switch page {
        case homeFeed: return Cap.feed
        case search: return Cap.search
        case listRank: return Cap.rank
        case listNew: return Cap.new
        case listCategory: return Cap.category
        case listCalendar: return Cap.calendar
        case detail: return Cap.detail
        case libraryHistory: return Cap.history
        case libraryFavorites: return Cap.favorite
        case libraryLikes: return Cap.like
        case libraryFollow: return Cap.follow
        case libraryReservations: return Cap.reservation
        case libraryDownloads: return Cap.download
        case player: return Cap.play
        case v2Page: return Cap.uiPage
        default: return nil
        }
    }
}

enum SourceKind: String, CaseIterable, Hashable {
    case gateway = "GATEWAY"
    case protocolSource = "PROTOCOL"
    case localJs = "LOCAL_JS"

    var isGateway: Bool { self == .gateway }
    var isLocalJs: Bool { self == .localJs }
    var label: String {
        switch self {
        case .gateway: return "网关"
        case .protocolSource: return "SourceProtocol"
        case .localJs: return "本地 JS"
        }
    }
}

struct SourceRecord: Identifiable, Hashable {
    var id: String
    var name: String
    var kind: SourceKind
    var baseUrl: String = ""
    var jsAsset: String = ""
    var jsPath: String = ""
    var packageUrl: String = ""
    var packageSha256: String = ""
    var packageVersion: String = ""
    var builtin: Bool = false
    var enabled: Bool = true
    var order: Int = 0
    var manifestJson: String = ""
    var credentialJson: String = ""

    var isGateway: Bool { kind == .gateway }
    var isLocalJs: Bool { kind == .localJs }
    var needsRemoteGateway: Bool { kind == .gateway && baseUrl.trimmingCharacters(in: .whitespaces).isEmpty }
    var isAdultSource: Bool { manifestJsonMarksAdult(manifestJson) }

    static let clientIdHeader = "X-Client-Id"
}

struct SourceTheme {
    var seed: String
    var mode: String

    static func from(_ json: JSONObject) -> SourceTheme {
        SourceTheme(seed: json.str("seed"), mode: json.str("mode", "auto"))
    }
}

struct AuthInfo {
    var required: Bool
    var methods: [String]
    var login: LoginFlow?
    var credentialHeader: String
    var credentialPrefix: String

    var methodsOrDefault: [String] {
        if !methods.isEmpty { return methods }
        if login?.fields.isEmpty == false || login?.method.isEmpty == false { return ["custom"] }
        return ["qrcode"]
    }
}

struct LoginFlow {
    var title: String
    var description: String
    var method: String
    var submitLabel: String
    var fields: [LoginField]
    var successFields: [String]

    static func from(_ json: JSONObject) -> LoginFlow {
        LoginFlow(
            title: json.str("title"),
            description: json.str("description"),
            method: json.str("method"),
            submitLabel: json.str("submit_label"),
            fields: objects(from: json.arr("fields")).map(LoginField.from),
            successFields: json.strList("success_fields")
        )
    }
}

struct LoginField: Identifiable {
    var id: String { key }
    var key: String
    var label: String
    var type: String
    var required: Bool
    var placeholder: String

    static func from(_ json: JSONObject) -> LoginField {
        LoginField(
            key: json.str("key"),
            label: json.str("label"),
            type: json.str("type", "text").isEmpty ? "text" : json.str("type", "text"),
            required: json.bool("required"),
            placeholder: json.str("placeholder")
        )
    }
}

struct SourceManifest {
    var id: String
    var name: String
    var version: String
    var protocolVersion: String
    var description: String
    var icon: String
    var capabilities: Set<String>
    var auth: AuthInfo?
    var endpoints: [String: String]
    var theme: SourceTheme?
    var raw: JSONObject?
    var adult: Bool = false

    func supports(_ cap: String) -> Bool {
        Self.matches(capability: cap, in: capabilities)
    }

    func supportsAny(_ caps: [String]) -> Bool {
        caps.contains { supports($0) }
    }

    static func matches(capability: String, in caps: Set<String>) -> Bool {
        if caps.contains(capability) { return true }
        if capability == Cap.favorite {
            return caps.contains(Cap.favorites) || caps.contains("favourite")
                || caps.contains("favourites")
        }
        if capability == Cap.like { return caps.contains(Cap.likes) }
        if capability == Cap.likes { return caps.contains(Cap.like) }
        if capability == Cap.favorites { return caps.contains(Cap.favorite) }
        if capability == Cap.subtitle { return caps.contains(Cap.subtitles) || caps.contains(Cap.subtitle) }
        if capability == Cap.subtitles { return caps.contains(Cap.subtitle) || caps.contains(Cap.subtitles) }
        if capability == Cap.follow {
            return caps.contains(Cap.follows) || caps.contains(Cap.subscribe)
        }
        if capability == Cap.reservation || capability == Cap.subscribe {
            return caps.contains(Cap.reservation) || caps.contains(Cap.subscribe)
                || caps.contains("reserve") || caps.contains("reservations")
        }
        if capability == Cap.uiManifest { return caps.contains("ui") }
        if capability == Cap.history {
            return caps.contains(Cap.history) || caps.contains(Cap.progress)
        }
        if capability == Cap.reserve || capability == Cap.reservation || capability == Cap.subscribe {
            return caps.contains(Cap.reserve) || caps.contains(Cap.reservation)
                || caps.contains(Cap.subscribe) || caps.contains("reservations")
        }
        if capability == Cap.uiPage { return caps.contains(Cap.uiPage) }
        if capability == Cap.report { return caps.contains(Cap.report) || caps.contains("report_comment") }
        if capability == Cap.uploadPicture { return caps.contains(Cap.uploadPicture) || caps.contains("upload") }
        if capability == Cap.share { return caps.contains(Cap.share) || caps.contains("sharing") }
        if capability == Cap.relatedWorks { return caps.contains(Cap.relatedWorks) }
        return false
    }

    static func from(_ json: JSONObject) -> SourceManifest {
        let auth = json.obj("auth").map(AuthInfo.from)
        let theme = json.obj("brand")?.obj("theme").map(SourceTheme.from)
            ?? json.obj("theme").map(SourceTheme.from)
        var caps = Cap.normalize(json.strList("capabilities"))
        if json.strList("capabilities").contains("ui") { caps.insert(Cap.uiManifest) }
        caps = caps.intersection(Cap.vocabulary.union([Cap.reserve, Cap.follows, "reservations",
                                                       Cap.subtitle, Cap.uploadPicture]))
        return SourceManifest(
            id: json.str("id"),
            name: json.str("name"),
            version: json.str("version"),
            protocolVersion: json.str("protocol"),
            description: json.str("description"),
            icon: json.str("icon"),
            capabilities: caps,
            auth: auth,
            endpoints: json.stringMap("endpoints"),
            theme: theme,
            raw: json,
            adult: jsonMarksAdult(json) || jsonMarksAdult(json.obj("meta"))
                || jsonMarksAdult(json.obj("manifest"))
        )
    }

    static func fallback(id: String, name: String, capabilities: Set<String>) -> SourceManifest {
        SourceManifest(
            id: id, name: name, version: "", protocolVersion: "1", description: "",
            icon: "", capabilities: capabilities, auth: nil, endpoints: [:],
            theme: nil, raw: nil, adult: false
        )
    }
}

extension AuthInfo {
    static func from(_ json: JSONObject) -> AuthInfo {
        AuthInfo(
            required: json.bool("required"),
            methods: json.strList("methods"),
            login: json.obj("login").map(LoginFlow.from),
            credentialHeader: json.str("credential_header"),
            credentialPrefix: json.str("credential_prefix")
        )
    }
}

struct BadgeStyle: Hashable {
    var bg: String
    var fg: String

    static func from(_ json: JSONObject) -> BadgeStyle? {
        let bg = json.str("bg").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !bg.isEmpty else { return nil }
        return BadgeStyle(bg: bg, fg: json.str("fg", "#ffffff"))
    }
}

struct UiDisplay {
    var coverAspect: String = ""
    var paging: String = ""
    var hoverPreview: Bool = false
    var previewMuted: Bool = false
    var showBadges: Bool = true
    var showDuration: Bool = false
    var badgeStyles: [String: BadgeStyle] = [:]

    func landscape() -> Bool {
        coverAspect == "landscape" || coverAspect == "horizontal" || coverAspect == "16:9"
    }

    func pagesByDefault() -> Bool {
        paging != "load_more" && paging != "lazy"
    }

    static func from(_ json: JSONObject) -> UiDisplay {
        var styles: [String: BadgeStyle] = [:]
        if let map = json.obj("badge_styles") {
            for (key, value) in map {
                guard let row = value as? JSONObject, let style = BadgeStyle.from(row) else { continue }
                styles[key] = style
            }
        }
        let paging = json.str("paging").isEmpty ? json.str("pagination") : json.str("paging")
        return UiDisplay(
            coverAspect: json.str("cover_aspect").lowercased(),
            paging: paging.lowercased(),
            hoverPreview: json.bool("hover_preview"),
            previewMuted: json.bool("preview_muted"),
            showBadges: json["show_badges"] == nil ? true : json.bool("show_badges", true),
            showDuration: json.bool("show_duration"),
            badgeStyles: styles
        )
    }

    var rawJSON: JSONObject {
        var out: JSONObject = [
            "cover_aspect": coverAspect,
            "paging": paging,
            "hover_preview": hoverPreview,
            "preview_muted": previewMuted,
            "show_badges": showBadges,
            "show_duration": showDuration,
        ]
        if !badgeStyles.isEmpty {
            var styles: JSONObject = [:]
            for (key, style) in badgeStyles {
                styles[key] = ["bg": style.bg, "fg": style.fg]
            }
            out["badge_styles"] = styles
        }
        return out
    }
}

struct UIManifest {
    var navigation: [NavGroup]
    var homeTabs: [HomeTab]
    var defaultPage: String
    var labels: [String: String]
    var newGenderTabs: Bool
    var display: UiDisplay

    static let empty = UIManifest(
        navigation: [], homeTabs: [], defaultPage: "home.feed", labels: [:],
        newGenderTabs: true, display: UiDisplay()
    )

    static func from(_ json: JSONObject) -> UIManifest {
        UIManifest(
            navigation: objects(from: json.arr("navigation")).map(NavGroup.from),
            homeTabs: objects(from: json.arr("home_tabs")).map(HomeTab.from),
            defaultPage: json.str("default_page"),
            labels: json.stringMap("labels"),
            newGenderTabs: json["new_gender_tabs"] == nil ? true : json.bool("new_gender_tabs", true),
            display: json.obj("display").map(UiDisplay.from) ?? UiDisplay()
        )
    }

    func label(_ key: String, _ fallback: String) -> String {
        let value = labels[key] ?? ""
        return value.isEmpty ? fallback : value
    }

    func rawJSON() -> JSONObject {
        var nav: [JSONObject] = []
        for group in navigation {
            var items: [JSONObject] = []
            for item in group.items {
                items.append([
                    "title": item.title, "icon": item.icon, "page": item.page,
                    "params": item.params,
                ])
            }
            nav.append(["title": group.title, "icon": group.icon, "items": items])
        }
        var tabs: [JSONObject] = []
        for tab in homeTabs {
            tabs.append([
                "key": tab.key, "title": tab.title, "channel": tab.channel,
                "requires_auth": tab.requiresAuth, "category_tag": tab.categoryTag,
            ])
        }
        return [
            "navigation": nav, "home_tabs": tabs, "default_page": defaultPage,
            "labels": labels, "new_gender_tabs": newGenderTabs, "display": display.rawJSON,
        ]
    }

    /// Navigation entries that point at pages this build understands and whose
    /// required capability exists on the adapter. Unknown or unsupported pages
    /// are dropped instead of rendered dead.
    func usableNavigation(capabilities: Set<String>) -> [NavItem] {
        usableNavigationGroups(capabilities: capabilities).flatMap(\.items)
    }

    func usableNavigationGroups(capabilities: Set<String>) -> [NavGroup] {
        navigation.compactMap { group in
            let items = group.items.filter { navItemSupported($0, capabilities: capabilities) }
            return items.isEmpty ? nil : NavGroup(title: group.title, icon: group.icon, items: items)
        }
    }

    private func navItemSupported(_ item: NavItem, capabilities: Set<String>) -> Bool {
        let page = item.page
        if page == "page" || page == "list" {
            guard capabilities.contains(Cap.uiPage) else { return false }
            if item.page == "search" || item.params["page"] == "search" { return capabilities.has(Cap.search) }
            return item.params["href"] != nil || item.params["page"] != nil
        }
        if !PageType.iosSupported.contains(page) && !["home", "list.category", "list.rank", "list.new", "list.search", "list.calendar"].contains(page) {
            return false
        }
        if page == PageType.libraryFollow || page == "library.follows" {
            return capabilities.has(Cap.follow)
        }
        if page == PageType.libraryReservations {
            return capabilities.has(Cap.reservation)
        }
        if page == PageType.homeFeed || page == "home" { return capabilities.has(Cap.feed) }
        if page == PageType.listCategory { return capabilities.has(Cap.category) }
        if page == PageType.listRank { return capabilities.has(Cap.rank) }
        if page == PageType.listNew { return capabilities.has(Cap.new) }
        if page == PageType.listCalendar { return capabilities.has(Cap.calendar) }
        if page == "list.search" || page == PageType.search { return capabilities.has(Cap.search) }
        guard let required = PageType.requiredCapability(for: page) else { return true }
        return SourceManifest.matches(capability: required, in: capabilities)
    }
}

struct NavGroup {
    var title: String
    var icon: String
    var items: [NavItem]

    static func from(_ json: JSONObject) -> NavGroup {
        NavGroup(title: json.str("title"), icon: json.str("icon"), items: objects(from: json.arr("items")).map(NavItem.from))
    }
}

struct NavItem: Hashable {
    var title: String
    var icon: String
    var page: String
    var params: [String: String]
    var actions: [NavAction]

    static func from(_ json: JSONObject) -> NavItem {
        NavItem(
            title: json.str("title"), icon: json.str("icon"), page: json.str("page"),
            params: json.stringMap("params"),
            actions: objects(from: json.arr("actions")).map(NavAction.from)
        )
    }
}

struct NavAction: Hashable {
    var id: String
    var title: String
    var icon: String
    var type: String
    var method: String

    static func from(_ json: JSONObject) -> NavAction {
        NavAction(
            id: json.str("id"), title: json.str("title"), icon: json.str("icon"),
            type: json.str("type"), method: json.str("method")
        )
    }
}

struct HomeTab: Identifiable, Hashable {
    var id: String { key + "|" + channel + "|" + categoryTag }
    var key: String
    var title: String
    var channel: String
    var requiresAuth: Bool
    var categoryTag: String

    static func from(_ json: JSONObject) -> HomeTab {
        HomeTab(
            key: json.str("key"), title: json.str("title").trimmingCharacters(in: .whitespacesAndNewlines),
            channel: json.str("channel").trimmingCharacters(in: .whitespacesAndNewlines),
            requiresAuth: json.bool("requires_auth"),
            categoryTag: json.str("category_tag").trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }
}

struct Item: Identifiable {
    var id: String
    var title: String
    var cover: String
    var description: String
    var type: String
    var updatedAt: String
    var episodeCount: Int
    var badges: [String]
    var tags: [String]
    var extra: JSONObject?

    func extraString(_ key: String) -> String {
        guard let extra else { return "" }
        return extra.str(key)
    }

    func extraInt(_ key: String) -> Int {
        guard let extra else { return 0 }
        return extra.int(key)
    }

    func extraBool(_ key: String) -> Bool {
        guard let extra else { return false }
        return extra.bool(key)
    }

    var backdrop: String {
        let value = extraString("backdrop")
        return value.isEmpty ? cover : value
    }

    var albumId: String { extraString("album_id").trimmingCharacters(in: .whitespacesAndNewlines) }

    // SourceProtocol uses the work ID for collection writes, but Item.extra.vid
    // can carry the returned video ID for playback of a particular collection row.
    var collectionVideoId: String { extraString("vid").trimmingCharacters(in: .whitespacesAndNewlines) }

    var detailMetadata: [String] {
        let candidates = [extraString("year"), extraString("area"), extraString("genre")]
        var seen = Set<String>()
        return candidates.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    var scoreText: String {
        let value = extra?.dbl("score") ?? 0
        return value > 0 ? String(format: "%.1f", value) : ""
    }

    var durationSec: Int {
        let seconds = extraInt("duration_sec")
        return seconds > 0 ? seconds : extraInt("duration_ms") / 1000
    }

    var previewURL: String {
        let explicit = extraString("preview").trimmingCharacters(in: .whitespacesAndNewlines)
        if !explicit.isEmpty { return explicit }
        let vid = extraString("vid")
        let key = vid.isEmpty ? id : vid
        return key.isEmpty ? "" : "https://d.surrit.com/\(key)/preview.mp4"
    }

    var metaFields: [MetaFieldRow] {
        objects(from: extra?.arr("meta_fields")).compactMap(MetaFieldRow.from)
    }

    var relatedGroups: [RelatedGroup] {
        objects(from: extra?.arr("related_groups")).compactMap(RelatedGroup.from)
    }

    var displaySubtitle: String {
        if !updatedAt.isEmpty { return updatedAt }
        if episodeCount > 0 { return "全 \(episodeCount) 集" }
        if !tags.isEmpty { return tags.joined(separator: " · ") }
        return ""
    }

    static func from(_ json: JSONObject) -> Item {
        var extra = json.obj("extra") ?? [:]
        for key in ["backdrop", "album_id", "year", "area", "genre", "score", "status", "liked",
                    "favorited", "followed", "reserved", "play_count", "like_count", "comment_count",
                    "follow_count", "favorite_count", "episode_cover", "vid", "episode_index",
                    "episode_id"] where extra[key] == nil {
            extra[key] = json[key]
        }
        let count = json.int("episode_count") > 0
            ? json.int("episode_count")
            : extra.int("episode_cnt", json.int("episode_cnt"))
        var id = json.str("id")
        if id.isEmpty { id = json.str("item_id") }
        let synopsis = ["description", "intro", "summary", "desc"]
            .flatMap { [json.str($0), extra.str($0)] }
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty } ?? ""
        return Item(
            id: id,
            title: json.str("title"),
            cover: json.str("cover"),
            description: synopsis,
            type: json.str("type"),
            updatedAt: json.str("updated_at"),
            episodeCount: count,
            badges: json.strList("badges"),
            tags: json.strList("tags"),
            extra: extra.isEmpty ? nil : extra
        )
    }

    static func minimal(id: String, title: String, cover: String = "") -> Item {
        Item(id: id, title: title, cover: cover, description: "", type: "",
             updatedAt: "", episodeCount: 0, badges: [], tags: [], extra: nil)
    }
}

struct ItemPage {
    var items: [Item]
    var next: String
    var total: Int

    var hasMore: Bool { !next.isEmpty }
    static let empty = ItemPage(items: [], next: "", total: 0)

    func otherWorks(excluding currentId: String) -> [Item] {
        var seen: Set<String> = [currentId]
        return items.filter {
            !$0.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && seen.insert($0.id).inserted
        }
    }

    static func from(_ json: JSONObject) -> ItemPage {
        ItemPage(
            items: objects(from: json.arr("items")).prefix(500).map(Item.from),
            next: json.str("next"),
            total: json.int("total")
        )
    }
}

struct Episode: Identifiable {
    var id: String
    var index: Int
    var title: String
    var durationSec: Int
    var extra: JSONObject?

    var displayTitle: String {
        if !title.isEmpty { return title }
        return index > 0 ? "第 \(index) 集" : "正片"
    }

    func extraString(_ key: String) -> String {
        guard let extra else { return "" }
        return extra.str(key)
    }

    func extraInt(_ key: String) -> Int {
        guard let extra else { return 0 }
        return extra.int(key)
    }

    static func from(_ json: JSONObject) -> Episode {
        Episode(
            id: json.str("id"), index: json.int("index"), title: json.str("title"),
            durationSec: json.int("duration_sec"), extra: json.obj("extra")
        )
    }

    /// Sources may return episodes newest-first; selection, auto-next and the
    /// episode grid must follow episode numbers. Stable for equal indexes
    /// (including index 0) so sources without numbering keep wire order.
    static func ordered(_ episodes: [Episode]) -> [Episode] {
        episodes.enumerated().sorted { lhs, rhs in
            if lhs.element.index != rhs.element.index { return lhs.element.index < rhs.element.index }
            return lhs.offset < rhs.offset
        }.map(\.element)
    }

    /// Resolves the next episode without relying on wire order. A plan-provided
    /// id is trusted only when it is a real episode after `currentId`, or when
    /// the current id is not in the list yet, so a stale plan cannot send
    /// playback backwards.
    static func next(in episodes: [Episode], currentId: String, currentIndex: Int,
                     planNextId: String) -> Episode? {
        let ordered = ordered(episodes)
        let currentPos = ordered.firstIndex { $0.id == currentId }
        if !planNextId.isEmpty && planNextId != currentId {
            if let planPos = ordered.firstIndex(where: { $0.id == planNextId }),
               currentPos == nil || planPos > currentPos! {
                return ordered[planPos]
            }
            if !ordered.contains(where: { $0.id == planNextId }),
               currentPos == nil || currentPos == ordered.count - 1 {
                return Episode(id: planNextId, index: max(currentIndex + 1, 1),
                               title: "", durationSec: 0, extra: nil)
            }
        }
        if let currentPos, currentPos + 1 < ordered.count {
            return ordered[currentPos + 1]
        }
        if currentIndex > 0 {
            return ordered.first { $0.index > currentIndex }
        }
        return nil
    }

    static func previous(in episodes: [Episode], currentId: String, currentIndex: Int) -> Episode? {
        let ordered = ordered(episodes)
        if let currentPos = ordered.firstIndex(where: { $0.id == currentId }), currentPos > 0 {
            return ordered[currentPos - 1]
        }
        if currentIndex > 1 {
            return ordered.last { $0.index > 0 && $0.index < currentIndex }
        }
        return nil
    }
}

struct EpisodePage {
    var episodes: [Episode]
    var next: String

    var hasMore: Bool { !next.isEmpty }
    static let empty = EpisodePage(episodes: [], next: "")

    static func from(_ json: JSONObject) -> EpisodePage {
        EpisodePage(episodes: objects(from: json.arr("episodes")).prefix(5000).map(Episode.from),
                    next: json.str("next"))
    }
}

struct PlayRequest {
    var itemId: String
    var episodeId: String
    var quality: String = "auto"
    var maxHeight: Int = 0
    var prewarm: Bool = false
    var transcode: Bool = false
    var skipWarm: Bool = false
    var preview: Bool = false
    var contentType: String = ""

    func json() -> JSONObject {
        var body: JSONObject = ["item_id": itemId, "episode_id": episodeId]
        if !quality.isEmpty { body["quality"] = quality }
        if maxHeight > 0 { body["prefer"] = ["max_height": maxHeight] }
        if prewarm { body["prewarm"] = true }
        if transcode { body["transcode"] = true }
        if skipWarm { body["skip_warm"] = true }
        if preview { body["preview"] = true }
        if !contentType.isEmpty { body["content_type"] = contentType }
        return body
    }
}

struct Stream: Identifiable {
    var id: String
    var quality: String
    var height: Int
    var width: Int
    var bandwidth: Int
    var codec: String
    var container: String
    var url: String
    var mimeType: String
    var extra: JSONObject?
    var decryption: DecryptionSpec? = nil

    /// Quality comparisons use the conventional 16:9-equivalent height:
    /// portrait renditions (1080x1920) stay 1080, while widescreen movie
    /// encodings such as 1920x800 are still classified as 1080P instead of
    /// surfacing an odd 800P label.
    var effectiveHeight: Int {
        if width > 0 && height > 0 { return Self.canonicalHeight(width: width, height: height) }
        return Self.snappedHeight(max(0, height))
    }

    /// Snap odd container dimensions to the standard quality tiers used by
    /// players and users (2160/1440/1080/720/480/360).
    static func snappedHeight(_ height: Int) -> Int {
        guard height > 0 else { return 0 }
        if height >= 4000 { return 4320 }
        if height >= 2000 { return 2160 }
        if height >= 1300 { return 1440 }
        if height >= 1000 { return 1080 }
        if height >= 700 { return 720 }
        if height >= 480 { return 480 }
        if height >= 360 { return 360 }
        return height
    }

    /// Convert real dimensions to a standard height label. Using the long
    /// side projected onto 16:9 keeps 1920x800 (2.4:1 film) at 1080P while
    /// 1280x800 stays in the 720P tier.
    static func canonicalHeight(width: Int, height: Int) -> Int {
        guard width > 0, height > 0 else { return 0 }
        let short = min(width, height)
        let long = max(width, height)
        let projected = Int((Double(long) * 9.0 / 16.0).rounded())
        return snappedHeight(max(short, projected))
    }

    /// Common source names mapped to standard tiers so "高清/超清" do not
    /// fall back to a low rendition or an odd dimension label.
    static func namedHeight(_ raw: String) -> Int? {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !name.isEmpty else { return nil }
        if name.contains("8k") || name.contains("4320") { return 4320 }
        if name.contains("4k") || name.contains("uhd") || name.contains("2160") { return 2160 }
        if name.contains("2k") || name.contains("1440") { return 1440 }
        if name.contains("蓝光") || name.contains("超清") || name.contains("原画")
            || name.contains("fhd") || name.contains("1080") { return 1080 }
        if name.contains("高清") || name == "hd" || name.contains("720") { return 720 }
        if name.contains("标清") || name == "sd" || name.contains("480") { return 480 }
        if name.contains("流畅") || name.contains("360") { return 360 }
        return nil
    }

    /// Effective height for quality matching: real dimensions win, then an
    /// explicit dimension label (1080p / 1920x1080), then common tier names.
    var qualityHeight: Int {
        if width > 0, height > 0 {
            let h = Self.canonicalHeight(width: width, height: height)
            if h > 0 { return h }
        }
        let name = quality.trimmingCharacters(in: .whitespacesAndNewlines)
        if let normalized = Self.resolutionLabel(name),
           let h = Int(normalized.filter(\.isNumber)), h > 0 {
            return h
        }
        if let named = Self.namedHeight(name) { return named }
        return Self.snappedHeight(max(0, height))
    }

    var displayQuality: String {
        if width > 0, height > 0 {
            let height = Self.canonicalHeight(width: width, height: height)
            if height > 0 { return "\(height)P" }
        }
        let name = quality.trimmingCharacters(in: .whitespacesAndNewlines)
        if let normalized = Self.resolutionLabel(name) { return normalized }
        if let named = Self.namedHeight(name) { return "\(named)P" }
        if !name.isEmpty, name.lowercased() != "auto" { return name }
        let h = effectiveHeight
        return h > 0 ? "\(h)P" : ""
    }

    var preferenceQuality: String? {
        let h = qualityHeight
        return h > 0 ? "\(h)p" : nil
    }

    var label: String {
        let name = quality.trimmingCharacters(in: .whitespacesAndNewlines)
        if !name.isEmpty {
            if let normalized = Self.resolutionLabel(name) { return normalized }
            return name
        }
        let h = effectiveHeight
        if h > 0 { return "\(h)P" }
        return "播放线路"
    }

    /// Turn dimension-style quality strings (`1920x1080`, `1080p`, `1080`) into
    /// a compact height label like `1080P`; arbitrary source names stay as-is.
    static func resolutionLabel(_ raw: String) -> String? {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return nil }
        if text.range(of: #"^\d{3,4}\s*[xX×]\s*\d{3,4}$"#, options: .regularExpression) != nil {
            let numbers = text.split(whereSeparator: { !$0.isNumber }).compactMap { Int($0) }
            if numbers.count == 2 {
                let height = Self.canonicalHeight(width: numbers[0], height: numbers[1])
                if height > 0 { return "\(height)P" }
            }
        }
        if text.range(of: #"^\d{3,4}[pP]?$"#, options: .regularExpression) != nil {
            let digits = text.filter(\.isNumber)
            if let value = Int(digits), value > 0 { return "\(Self.snappedHeight(value))P" }
        }
        return nil
    }

    func extraString(_ key: String) -> String {
        guard let extra else { return "" }
        return extra.str(key)
    }

    func extraBool(_ key: String) -> Bool {
        guard let extra else { return false }
        return extra.bool(key)
    }

    static func from(_ json: JSONObject) -> Stream {
        var extra = json.obj("extra")
        extra?.removeValue(forKey: "need_login")
        extra?.removeValue(forKey: "needLogin")
        return Stream(
            id: json.str("id"), quality: json.str("quality"), height: json.int("height"),
            width: json.int("width"), bandwidth: json.int("bandwidth"),
            codec: json.str("codec"), container: json.str("container"),
            url: json.str("url"), mimeType: json.str("mime_type"), extra: extra,
            decryption: json.obj("decryption").map(DecryptionSpec.from)
        )
    }
}

struct DecryptionSpec {
    var required: Bool
    var algorithm: String
    var location: String
    var handler: String
    var keyHex: String
    var ivSize: Int
    var params: [String: String]

    static let none = DecryptionSpec(required: false, algorithm: "none", location: "server",
                                     handler: "", keyHex: "", ivSize: 0, params: [:])

    static func from(_ json: JSONObject) -> DecryptionSpec {
        let algorithm = json.str("algorithm", "none")
        let location = json.str("location", "server")
        return DecryptionSpec(
            required: json.bool("required"),
            algorithm: algorithm.isEmpty ? "none" : algorithm,
            location: location.isEmpty ? "server" : location,
            handler: json.str("handler"), keyHex: json.str("key_hex"),
            ivSize: json.int("iv_size"), params: json.stringMap("params")
        )
    }
}

struct MediaPlan {
    var itemId: String
    var episodeId: String
    var streams: [Stream]
    var decryption: DecryptionSpec
    var expiresAt: String
    var nextEpisodeId: String
    var downgraded: Bool
    var durationMs: Int64
    var extra: JSONObject?
    var thumbs: ThumbStrip? = nil
    var mediaHeaders: [String: String] = [:]

    var bestStream: Stream? { streams.first }

    func pickStream(maxHeight: Int, preferCodec: String = "") -> Stream? {
        guard !streams.isEmpty else { return nil }
        var pool = maxHeight > 0 ? streams.filter { $0.qualityHeight == 0 || $0.qualityHeight <= maxHeight } : streams
        if pool.isEmpty { pool = streams }
        if !preferCodec.isEmpty {
            if let match = pool.filter({ $0.codec.lowercased().contains(preferCodec.lowercased()) }).max(by: { $0.qualityHeight < $1.qualityHeight }) {
                return match
            }
        }
        return pool.max(by: { $0.qualityHeight < $1.qualityHeight }) ?? streams.first
    }

    static func from(_ json: JSONObject) -> MediaPlan {
        let extra = json.obj("extra")
        return MediaPlan(
            itemId: json.str("item_id"), episodeId: json.str("episode_id"),
            streams: objects(from: json.arr("streams")).map(Stream.from),
            decryption: json.obj("decryption").map(DecryptionSpec.from) ?? .none,
            expiresAt: json.str("expires_at"),
            nextEpisodeId: json.str("next_episode_id"),
            downgraded: json.bool("downgraded"),
            durationMs: json.long("duration_ms"),
            extra: extra,
            thumbs: ThumbStrip.from(extra?.obj("thumbs")),
            mediaHeaders: [:]
        )
    }
}

struct ThumbStrip {
    var url: String
    var urls: [String]
    var cols: Int
    var rows: Int
    var count: Int
    var tileWidth: Int
    var tileHeight: Int
    var intervalSec: Double

    var sheetUrls: [String] { urls.isEmpty ? (url.isEmpty ? [] : [url]) : urls }
    var perSheet: Int { max(1, cols * rows) }

    func indexAt(targetMs: Int64, durationMs: Int64) -> Int {
        let raw: Int
        if intervalSec > 0 {
            raw = Int(floor(Double(targetMs) / 1000.0 / intervalSec))
        } else {
            raw = Int(floor(Double(targetMs) / Double(max(1, durationMs)) * Double(max(1, count))))
        }
        return min(max(0, raw), max(1, count) - 1)
    }

    static func from(_ json: JSONObject?) -> ThumbStrip? {
        guard let json else { return nil }
        var urls: [String] = []
        for item in json.strList("urls") where !item.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if urls.count < 512 { urls.append(item.trimmingCharacters(in: .whitespacesAndNewlines)) }
        }
        var url = json.str("url").trimmingCharacters(in: .whitespacesAndNewlines)
        if url.isEmpty { url = urls.first ?? "" }
        if urls.isEmpty, !url.isEmpty { urls.append(url) }
        guard !url.isEmpty else { return nil }
        let cols = json.int("cols") > 0 ? json.int("cols") : 10
        let rows = json.int("rows") > 0 ? json.int("rows") : 1
        let tileW = json.int("tile_width") > 0 ? json.int("tile_width") : 240
        let tileH = json.int("tile_height") > 0 ? json.int("tile_height") : 136
        guard cols <= 64, rows <= 64, tileW <= 4096, tileH <= 4096 else { return nil }
        let perSheet = max(1, cols * rows)
        let maxCount = perSheet * max(1, urls.count)
        let requested = json.int("count")
        let count = requested > 0 ? min(requested, maxCount) : perSheet
        let interval = json["interval_sec"] == nil ? 0 : max(0, json.dbl("interval_sec"))
        return ThumbStrip(url: url, urls: urls, cols: cols, rows: rows, count: count,
                          tileWidth: tileW, tileHeight: tileH, intervalSec: interval)
    }
}

struct MetaFieldValue {
    var text: String
    var target: JSONObject?

    var id: String { text + "|" + (target.flatMap { jsonStringify($0) } ?? "") }

    static func from(_ json: JSONObject) -> MetaFieldValue? {
        let text = json.str("text").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return nil }
        return MetaFieldValue(text: text, target: json.obj("target"))
    }
}

struct MetaFieldRow: Identifiable {
    var label: String
    var values: [MetaFieldValue]

    var id: String { label + "|" + values.map(\.text).joined(separator: ",") }

    static func from(_ json: JSONObject) -> MetaFieldRow? {
        let label = json.str("label").trimmingCharacters(in: .whitespacesAndNewlines)
        let values = objects(from: json.arr("values")).compactMap(MetaFieldValue.from)
        guard !label.isEmpty, !values.isEmpty else { return nil }
        return MetaFieldRow(label: label, values: values)
    }
}

struct RelatedGroup: Identifiable {
    var title: String
    var items: [Item]

    var id: String { title + "|" + items.map(\.id).joined(separator: ",") }

    static func from(_ json: JSONObject) -> RelatedGroup? {
        let title = json.str("title").trimmingCharacters(in: .whitespacesAndNewlines)
        let items = objects(from: json.arr("items")).prefix(200).map(Item.from)
        guard !title.isEmpty, !items.isEmpty else { return nil }
        return RelatedGroup(title: title, items: Array(items))
    }
}

struct RelatedAdaptation {
    var item: Item
    var kind: String
    var label: String
    var current: Bool
}

struct RelatedWorks {
    var novel: JSONObject?
    var adaptations: [RelatedAdaptation]
    var comics: [Item]
    var recommends: [Item]

    static let empty = RelatedWorks(novel: nil, adaptations: [], comics: [], recommends: [])

    static func from(_ json: JSONObject) -> RelatedWorks {
        RelatedWorks(
            novel: json.obj("novel"),
            adaptations: objects(from: json.arr("adaptations")).compactMap { row in
                guard let item = row.obj("item").map(Item.from) else { return nil }
                return RelatedAdaptation(item: item, kind: row.str("kind"),
                                         label: row.str("label"), current: row.bool("current"))
            },
            comics: objects(from: json.arr("comics")).prefix(200).map(Item.from),
            recommends: objects(from: json.arr("recommends")).prefix(200).map(Item.from)
        )
    }
}

struct PersonProfile {
    var userId: String
    var name: String
    var avatar: String
    var description: String
    var tags: [String]
    var labels: [String]
    var followers: Int64
    var likes: Int64

    static func from(_ json: JSONObject) -> PersonProfile {
        PersonProfile(
            userId: json.str("user_id"), name: json.str("name"), avatar: json.str("avatar"),
            description: json.str("description"), tags: json.strList("tags"),
            labels: json.strList("labels"), followers: json.long("followers"),
            likes: json.long("likes")
        )
    }
}

struct HotSearchWord {
    var word: String
    var hot: String

    static func from(_ json: JSONObject) -> HotSearchWord? {
        let word = json.str("word").isEmpty ? json.str("text") : json.str("word")
        guard !word.isEmpty else { return nil }
        let hot = json.str("hot")
        return HotSearchWord(word: word, hot: hot.isEmpty ? json.str("score") : hot)
    }
}

struct HotSearchBoard: Identifiable {
    var id: String { name }
    var name: String
    var items: [HotSearchWord]
}

struct HotSearchResult {
    var guesses: [HotSearchWord]
    var boards: [HotSearchBoard]

    static let empty = HotSearchResult(guesses: [], boards: [])
    static func from(_ json: JSONObject) -> HotSearchResult {
        HotSearchResult(
            guesses: objects(from: json.arr("guesses")).compactMap(HotSearchWord.from),
            boards: objects(from: json.arr("boards")).compactMap { row in
                let items = objects(from: row.arr("items")).compactMap(HotSearchWord.from)
                guard !items.isEmpty else { return nil }
                return HotSearchBoard(name: row.str("name"), items: items)
            }
        )
    }
}

struct ItemStats {
    var episodeCount: Int
    var episodeIndex: Int
    var playCount: Int64
    var likeCount: Int64
    var commentCount: Int64
    var followCount: Int64
    var favoriteCount: Int64
    var seasonIndex: Int
    var multiSeason: Bool
    var status: Int
    var durationSec: Int
    var categories: [String]
    var liked: Bool
    var interactions = EpisodeInteractions()

    static func from(_ json: JSONObject) -> ItemStats? {
        if json["error"] != nil { return nil }
        return ItemStats(
            episodeCount: json.int("episode_cnt"),
            episodeIndex: json.int("episode_index"),
            playCount: json.long("play_count"),
            likeCount: json.long("like_count"),
            commentCount: json.long("comment_count"),
            followCount: json.long("follow_count"),
            favoriteCount: json.long("favorite_count"),
            seasonIndex: json.int("season_index"),
            multiSeason: json.bool("multi_season"),
            status: json.int("status"),
            durationSec: json.int("duration_sec"),
            categories: json.strList("categories"),
            liked: json.bool("liked"),
            interactions: EpisodeInteractions.from(json)
        )
    }
}

/// Missing counts stay absent; an explicit server zero is meaningful.
struct EpisodeInteractions {
    var likes: Int64?
    var comments: Int64?
    var favorites: Int64?
    var follows: Int64?
    var plays: Int64?
    var liked: Bool?

    static func from(_ json: JSONObject) -> Self {
        Self(likes: json.counter("like_count"), comments: json.counter("comment_count"),
             favorites: json.counter("favorite_count"), follows: json.counter("follow_count"),
             plays: json.counter("play_count"), liked: json.optionalBool("liked"))
    }

    func fillingMissing(from fallback: Self) -> Self {
        Self(likes: likes ?? fallback.likes, comments: comments ?? fallback.comments,
             favorites: favorites ?? fallback.favorites, follows: follows ?? fallback.follows,
             plays: plays ?? fallback.plays, liked: liked ?? fallback.liked)
    }

    mutating func applyLike(_ value: Bool) {
        // A write acknowledges membership only. Counts come from feed/stats responses.
        liked = value
    }
}

struct EpisodeReference: Identifiable, Hashable {
    let itemId: String
    let episodeId: String
    var id: Self { self }
}

struct CalendarResult {
    var dates: [String]
    var currentDate: String
    var defaultDate: String
    var targetDate: String
    var items: [Item]
    var next: String

    static let empty = CalendarResult(dates: [], currentDate: "", defaultDate: "",
                                      targetDate: "", items: [], next: "")

    static func from(_ json: JSONObject) -> CalendarResult {
        CalendarResult(
            dates: json.strList("dates"),
            currentDate: json.str("current_date"),
            defaultDate: json.str("default_date"),
            targetDate: json.str("target_date"),
            items: objects(from: json.arr("items")).map(Item.from),
            next: json.str("next")
        )
    }
}

struct SuggestResult {
    var words: [String]
    var items: [Item]

    static let empty = SuggestResult(words: [], items: [])
    static func from(_ json: JSONObject) -> SuggestResult {
        SuggestResult(words: Array(json.strList("words").prefix(64)),
                      items: objects(from: json.arr("items")).prefix(200).map(Item.from))
    }
}

struct DanmakuLine: Identifiable, Hashable {
    var id: String
    var time: Double
    var text: String
    var color: String
    var mode: String
    var likeCount: Int
    var liked: Bool
    var userName: String

    static func from(_ json: JSONObject) -> DanmakuLine {
        let rawColor = json.str("color", "#FFFFFF")
        return DanmakuLine(
            id: json.str("id"), time: json.dbl("t"), text: json.str("text"),
            color: rawColor.isEmpty ? "#FFFFFF" : rawColor,
            mode: json.str("mode", "scroll").isEmpty ? "scroll" : json.str("mode", "scroll"),
            likeCount: json.int("like_count"), liked: json.bool("liked"),
            userName: json.str("user_name")
        )
    }
}

struct DanmakuPage {
    var items: [DanmakuLine]
    var next: String
    var hasMore: Bool
    var source: String
    var notice: String

    static let empty = DanmakuPage(items: [], next: "", hasMore: false, source: "", notice: "")
    static func from(_ json: JSONObject) -> DanmakuPage {
        DanmakuPage(
            items: objects(from: json.arr("items")).prefix(5000).map(DanmakuLine.from),
            next: json.str("next"), hasMore: json.bool("has_more"),
            source: json.str("source"), notice: json.str("notice")
        )
    }
}

struct FilterOption: Identifiable, Hashable {
    var id: String
    var label: String
    var parent: String

    static func from(_ json: JSONObject) -> FilterOption {
        let id = json.str("id").isEmpty ? json.str("selector_item_id") : json.str("id")
        var label = json.str("label").isEmpty ? json.str("show_name") : json.str("label")
        if label.isEmpty { label = id }
        var parent = json.str("parent")
        if parent.isEmpty { parent = json.str("parent_id") }
        return FilterOption(id: id, label: label, parent: parent)
    }
}

struct FilterGroup: Identifiable, Hashable {
    var key: String
    var title: String
    var multi: Bool
    var dependsOn: String
    var options: [FilterOption]

    var id: String { key }

    static func from(_ json: JSONObject) -> FilterGroup {
        let key = json.str("key").isEmpty ? json.str("type") : json.str("key")
        var title = json.str("title").isEmpty ? json.str("row_name") : json.str("title")
        if title.isEmpty { title = key }
        let legacyMulti = ["category_dim_theme", "category_dim_role", "category_dim_epoch"].contains(key)
        let explicitMulti = json.bool("multi")
            || json.int("selection_type") == 2
            || json.int("select_type") == 2
            || json.int("multi_select") == 1
        var dependsOn = json.str("depends_on")
        if dependsOn.isEmpty { dependsOn = json.str("dependsOn") }
        if dependsOn.isEmpty { dependsOn = json.strList("depends_on").first ?? "" }
        return FilterGroup(
            key: key, title: title, multi: explicitMulti || legacyMulti,
            dependsOn: dependsOn,
            options: objects(from: json.arr("options")).map(FilterOption.from)
        )
    }
}

extension FilterGroup {
    /// Options visible for the current parent selection. Empty ids represent
    /// the server's "全部" row and stay visible so tapping it clears the group.
    func visibleOptions(in selection: [String: Set<String>]) -> [FilterOption] {
        guard !dependsOn.isEmpty else { return options }
        let parents = selection[dependsOn] ?? []
        return options.filter { $0.id.isEmpty || $0.parent.isEmpty || parents.contains($0.parent) }
    }

    /// Selected ids in server option order (then any unexpected extras sorted).
    func selectedValues(in selection: [String: Set<String>]) -> [String] {
        let selected = selection[key] ?? []
        guard !selected.isEmpty else { return [] }
        var out: [String] = []
        var seen = Set<String>()
        for option in options where !option.id.isEmpty && selected.contains(option.id) {
            guard seen.insert(option.id).inserted else { continue }
            out.append(option.id)
        }
        for id in selected.sorted() where !id.isEmpty {
            guard seen.insert(id).inserted else { continue }
            out.append(id)
        }
        return out
    }
}

/// Builds category/category_meta query params from arbitrary selector rows.
/// Known legacy aliases stay present so older gateways and JS sources keep
/// working while new row keys (content_type, update_status, art style, ...)
/// pass through untouched.
enum CategoryFilterQuery {
    static let metaTriggerKeys: Set<String> = ["genre", "content_type"]

    private static let keyAliases: [String: [String]] = [
        "category_dim_theme": ["theme", "area"],
        "category_dim_role": ["role"],
        "category_dim_epoch": ["epoch", "year"],
        "online_time": ["online"],
    ]
    private static let canonicalKeys: [String: String] = [
        "theme": "category_dim_theme", "area": "category_dim_theme",
        "role": "category_dim_role", "epoch": "category_dim_epoch", "year": "category_dim_epoch",
        "online": "online_time",
    ]

    static func params(groups: [FilterGroup], selection: [String: Set<String>], tag: String) -> [String: String] {
        var out: [String: String] = [:]
        if !tag.isEmpty { out["tag"] = tag }
        for group in groups {
            let values = group.selectedValues(in: selection)
            guard !values.isEmpty else { continue }
            let joined = values.joined(separator: ",")
            out[group.key] = joined
            for alias in keyAliases[group.key] ?? [] where out[alias] == nil {
                out[alias] = joined
            }
            if let canonical = canonicalKeys[group.key], out[canonical] == nil {
                out[canonical] = joined
            }
        }
        return out
    }

    static func metaParams(groups: [FilterGroup], selection: [String: Set<String>], tag: String) -> [String: String] {
        var out = params(groups: groups, selection: selection, tag: tag)
        if !tag.isEmpty {
            out["tag"] = tag
            out["type"] = tag
        }
        let genre = joinedValue(of: "genre", groups: groups, selection: selection)
        let contentType = joinedValue(of: "content_type", groups: groups, selection: selection)
        if !genre.isEmpty { out["genre"] = genre }
        if !contentType.isEmpty { out["content_type"] = contentType }
        out["scene"] = shortFilterScene(genre: genre, contentType: contentType, tag: tag)
        return out
    }

    static func joinedValue(of key: String, groups: [FilterGroup], selection: [String: Set<String>]) -> String {
        if let group = groups.first(where: { $0.key == key }) {
            return group.selectedValues(in: selection).joined(separator: ",")
        }
        let values = (selection[key] ?? []).filter { !$0.isEmpty }.sorted()
        return values.joined(separator: ",")
    }

    /// Mirrors the short-filter scene vocabulary derived from the
    /// currently selected genre/content_type (or the page tag fallback).
    static func shortFilterScene(genre: String, contentType: String, tag: String) -> String {
        for raw in [contentType, genre, tag] {
            let value = raw.split(separator: ",").first.map {
                String($0).trimmingCharacters(in: .whitespacesAndNewlines)
            } ?? ""
            switch value {
            case "comic_series", "ai_series": return value
            case "漫剧": return "comic_series"
            case "AI剧", "ai剧": return "ai_series"
            default: continue
            }
        }
        return "default"
    }

    /// Drops selections whose group disappeared or whose option is no longer
    /// present (and enforces depends_on parent visibility).
    static func reconcile(groups: [FilterGroup], selection: [String: Set<String>]) -> [String: Set<String>] {
        var next: [String: Set<String>] = [:]
        let parentKeys = Set(groups.map(\.key))
        for group in groups {
            guard let selected = selection[group.key] else { continue }
            let valid = Set(group.options.map(\.id).filter { !$0.isEmpty })
            let kept = selected.intersection(valid)
            if !kept.isEmpty { next[group.key] = kept }
        }
        var changed = true
        var rounds = 0
        while changed, rounds <= groups.count {
            changed = false
            rounds += 1
            for group in groups where !group.dependsOn.isEmpty {
                guard let selected = next[group.key] else { continue }
                let parents = next[group.dependsOn] ?? []
                let allowed = Set(group.visibleOptions(in: next).filter { !$0.id.isEmpty }.map(\.id))
                var kept = selected.intersection(allowed)
                if !parentKeys.contains(group.dependsOn) {
                    // Missing parent group: keep the option only if it has no parent.
                    let roots = Set(group.options.filter { $0.id.isEmpty || $0.parent.isEmpty }.map(\.id).filter { !$0.isEmpty })
                    kept = selected.intersection(roots)
                } else if parents.isEmpty {
                    // No parent selected: only unparented options remain valid.
                    kept = selected.intersection(Set(group.options.filter { $0.parent.isEmpty && !$0.id.isEmpty }.map(\.id)))
                }
                if kept != selected {
                    changed = true
                    if kept.isEmpty { next.removeValue(forKey: group.key) } else { next[group.key] = kept }
                }
            }
        }
        return next
    }
}

struct RankMeta {
    var groups: [FilterGroup]
    var defaults: [String: String]

    static let empty = RankMeta(groups: [], defaults: [:])
    static func from(_ json: JSONObject) -> RankMeta {
        RankMeta(groups: objects(from: json.arr("groups")).map(FilterGroup.from),
                 defaults: json.stringMap("defaults"))
    }
}

struct CommentImage: Identifiable, Hashable {
    var url: String
    var thumbURL: String
    var width: Int
    var height: Int

    var id: String { url }

    static func from(_ json: JSONObject) -> CommentImage? {
        let url = json.str("url").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !url.isEmpty else { return nil }
        let thumb = json.str("thumb_url").trimmingCharacters(in: .whitespacesAndNewlines)
        return CommentImage(url: url, thumbURL: thumb.isEmpty ? url : thumb,
                            width: json.int("width"), height: json.int("height"))
    }
}

struct Comment: Identifiable, Hashable {
    var id: String
    var text: String
    var userName: String
    var avatar: String
    var createdAt: Int64
    var likeCount: Int64
    var replyCount: Int64
    var liked: Bool
    var isMine: Bool
    var images: [CommentImage] = []
    var score: String = ""
    var replyTo: String = ""
    var isReply: Bool = false

    func copy(liked: Bool? = nil, likeCount: Int64? = nil) -> Comment {
        var next = self
        if let liked { next.liked = liked }
        if let likeCount { next.likeCount = likeCount }
        return next
    }

    static func from(_ json: JSONObject) -> Comment {
        Comment(
            id: json.str("id"), text: json.str("text"), userName: json.str("user_name"),
            avatar: json.str("avatar"), createdAt: json.long("created_at"),
            likeCount: json.long("like_count"), replyCount: json.long("reply_count"),
            liked: json.bool("liked"), isMine: json.bool("is_mine"),
            images: objects(from: json.arr("images")).compactMap(CommentImage.from),
            score: json.str("score"), replyTo: json.str("reply_to"),
            isReply: json.bool("is_reply")
        )
    }
}

struct CommentPage {
    var items: [Comment]
    var total: Int
    var next: String
    var hasMore: Bool
    var source: String
    var score: String = ""
    var scoreCount: Int64 = 0

    static let empty = CommentPage(items: [], total: 0, next: "", hasMore: false, source: "")
    static func from(_ json: JSONObject) -> CommentPage {
        CommentPage(
            items: objects(from: json.arr("items")).prefix(500).map(Comment.from),
            total: json.int("total"), next: json.str("next"),
            hasMore: json.bool("has_more"), source: json.str("source"),
            score: json.str("score"), scoreCount: json.long("score_count")
        )
    }
}

struct LoginQr {
    var token: String
    var image: String
    var expireAt: Int64
    var copywriting: String

    static func from(_ json: JSONObject) -> LoginQr {
        LoginQr(token: json.str("token"), image: json.str("image"),
                expireAt: json.long("expire_at"), copywriting: fpClamped(json.str("copywriting"), 512))
    }
}

struct BrowserSmsSession {
    let id: String
    let loginURL: URL
    let deadline: Date

    init(_ json: JSONObject, now: Date = Date()) throws {
        let id = json.str("session_id").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !id.isEmpty, id.utf8.count <= 512,
              let url = Self.safeLoginURL(json.str("login_url")) else {
            throw SourceError("网关未提供有效的浏览器登录会话，请更新网关。", kind: .parse)
        }
        self.id = id
        loginURL = url
        let expiry = json.long("expire_at")
        if expiry > 0 {
            let remaining = Self.expiryDate(expiry).timeIntervalSince(now)
            deadline = now.addingTimeInterval(min(15 * 60, max(0, remaining)))
        } else {
            deadline = now.addingTimeInterval(300)
        }
    }

    /// Only open a public HTTPS page on the default port. Gateways must not be
    /// able to hand the system browser loopback/private hosts, userinfo, custom
    /// ports, control characters or backslash-escaped authorities.
    static func safeLoginURL(_ raw: String) -> URL? {
        guard !raw.isEmpty, raw.utf8.count <= 2048,
              raw.utf8.allSatisfy({ (33...126).contains($0) && $0 != 92 }),
              let url = URL(string: raw), url.scheme?.lowercased() == "https",
              url.user == nil, url.password == nil, let host = url.host, !host.isEmpty,
              (url.port ?? 443) == 443 else { return nil }
        let lower = host.lowercased()
        guard lower.contains("."), let suffix = lower.split(separator: ".").last, !suffix.isEmpty,
              suffix.contains(where: { $0.isLetter }), !HostPolicy.isPrivate(lower) else { return nil }
        return url
    }

    static func isSmsMethod(_ method: String) -> Bool {
        let value = method.lowercased()
        return value.contains("sms") || value == "phone"
    }

    static func expiryDate(_ epoch: Int64) -> Date {
        Date(timeIntervalSince1970: epoch > 100_000_000_000 ? Double(epoch) / 1000 : Double(epoch))
    }
}

struct BrowserSmsStatus {
    let status: String
    let description: String
    let loggedIn: Bool
    let user: AccountUser?

    init(_ json: JSONObject) {
        let state = json.str("status").lowercased()
        status = state
        description = fpClamped(json.str("description"), 512)
        let confirmed = json.bool("logged_in") || state == "confirmed"
        var parsedUser = confirmed ? json.obj("user").map(AccountUser.from) : nil
        if confirmed, let value = parsedUser, !value.loggedIn,
           !value.userId.isEmpty || !value.userName.isEmpty {
            var promoted = value
            promoted.loggedIn = true
            parsedUser = promoted
        }
        loggedIn = confirmed
        user = confirmed ? parsedUser : nil
    }
}

struct AccountUser: Hashable {
    var loggedIn: Bool
    var userId: String
    var userName: String
    var avatar: String

    static let guest = AccountUser(loggedIn: false, userId: "", userName: "", avatar: "")
    var displayName: String { userName.isEmpty ? userId : userName }

    static func from(_ json: JSONObject) -> AccountUser {
        AccountUser(
            loggedIn: json.bool("logged_in"), userId: json.str("user_id"),
            userName: json.str("user_name"), avatar: json.str("avatar")
        )
    }
}

struct LoginStatus {
    var status: String
    var description: String
    var loggedIn: Bool
    var user: AccountUser?

    var confirmed: Bool { status == "confirmed" }
    var expired: Bool { status == "expired" }

    static func from(_ json: JSONObject) -> LoginStatus {
        LoginStatus(
            status: json.str("status"), description: fpClamped(json.str("description"), 512),
            loggedIn: json.bool("logged_in"),
            user: json.obj("user").map(AccountUser.from)
        )
    }
}

struct Emoticon: Identifiable, Hashable {
    var id: String
    var name: String
    var url: String

    static func from(_ json: JSONObject) -> Emoticon {
        Emoticon(
            id: json.str("id").isEmpty ? json.str("emoticon_id") : json.str("id"),
            name: json.str("name").isEmpty ? json.str("emoticon_name") : json.str("name"),
            url: json.str("url").isEmpty ? json.str("emoticon_url") : json.str("url")
        )
    }
}

struct LibraryEntry: Identifiable, Hashable {
    var sourceId: String
    var itemId: String
    var title: String
    var cover: String
    var episodeId: String = ""
    var episodeIndex: Int = 0
    var positionMs: Int64 = 0
    var durationMs: Int64 = 0
    var updatedAt: Int64 = 0
    var episodeCount: Int = 0
    var reserveDate: String = ""
    /// Cloud reservation status: true when the reserved title is already online.
    var online: Bool = false
    /// Cloud-provided series-level finished flag when present; local per-episode
    /// done rows remain the source of truth for episode watched state.
    var done: Bool = false

    var id: String { sourceId + "|" + itemId }
    var episodeReference: EpisodeReference { EpisodeReference(itemId: itemId, episodeId: episodeId) }
    var progress: Double {
        durationMs <= 0 ? 0 : min(1, max(0, Double(positionMs) / Double(durationMs)))
    }

    func toItem() -> Item {
        Item.minimal(id: itemId, title: title, cover: cover)
    }

    /// Maps a cloud history item row (extra carries progress fields; some
    /// gateways use seconds variants) into the local library entry shape.
    static func fromCloudHistory(_ item: Item, sourceId: String) -> LibraryEntry {
        let extra = item.extra ?? [:]
        func firstString(_ keys: [String]) -> String {
            for key in keys {
                let value = extra.str(key).trimmingCharacters(in: .whitespacesAndNewlines)
                if !value.isEmpty { return value }
            }
            return ""
        }
        let episodeId = firstString(["episode_id", "last_episode_id", "vid"])
        let episodeIndex: Int
        if extra.int("episode_index") > 0 {
            episodeIndex = extra.int("episode_index")
        } else if extra.int("last_episode") > 0 {
            episodeIndex = extra.int("last_episode")
        } else {
            episodeIndex = max(0, extra.int("vid_index"))
        }
        let rawPosition: Int64
        if extra.long("position_ms") > 0 {
            rawPosition = extra.long("position_ms")
        } else if extra.long("progress_ms") > 0 {
            rawPosition = extra.long("progress_ms")
        } else if extra.long("position_sec") > 0 {
            rawPosition = fpMillis(Double(extra.long("position_sec")))
        } else {
            rawPosition = fpMillis(Double(extra.long("progress_sec")))
        }
        let rawDuration = extra.long("duration_ms") > 0
            ? extra.long("duration_ms") : fpMillis(Double(extra.long("duration_sec")))
        var rawUpdated: Int64 = 0
        for key in ["updated_at", "update_time", "read_timestamp_ms"] where extra.long(key) > 0 {
            rawUpdated = extra.long(key)
            break
        }
        let finished = extra.optionalBool("finished") ?? extra.bool("done")
        return LibraryEntry(
            sourceId: sourceId, itemId: item.id, title: item.title, cover: item.cover,
            episodeId: episodeId, episodeIndex: episodeIndex,
            positionMs: max(Int64(0), rawPosition), durationMs: max(Int64(0), rawDuration),
            updatedAt: rawUpdated > 0 ? fpEpochMilliseconds(rawUpdated) : 0,
            episodeCount: item.episodeCount, done: finished
        )
    }
}

/// Per-episode playback state. `done` is sticky: once an episode reaches the
/// end (or within five seconds of it) replaying it never drops the watched
/// mark, so filters/statistics stay stable across rewatches.
struct EpisodeProgress: Identifiable, Hashable {
    static let doneRemainingMs: Int64 = 5_000

    var sourceId: String
    var itemId: String
    var episodeId: String
    var episodeIndex: Int
    var positionMs: Int64
    var durationMs: Int64
    var done: Bool
    var updatedAt: Int64

    var id: String { sourceId + "|" + itemId + "|" + episodeId }
    var progress: Double {
        durationMs <= 0 ? 0 : min(1, max(0, Double(positionMs) / Double(durationMs)))
    }
    var resumePositionMs: Int64 {
        guard positionMs >= 5_000, progress < 0.98 else { return 0 }
        return positionMs
    }

    static func isDone(positionMs: Int64, durationMs: Int64, ended: Bool) -> Bool {
        if ended { return true }
        guard durationMs > 0, positionMs > 0 else { return false }
        return durationMs - positionMs <= doneRemainingMs
    }

    static func isDone(position: Double, duration: Double, ended: Bool) -> Bool {
        isDone(positionMs: fpMillis(max(0, position)), durationMs: fpMillis(max(0, duration)), ended: ended)
    }
}

/// Pure cross-device history merge rules (Round 11 / #1026 #1473 #1156 #843):
/// 1. remote not newer than local -> keep local;
/// 2. same episode -> keep the farther position (unless local newer partial
///    rewatch vs remote finished, already handled by rule 1);
/// 3. remote finished must not overwrite newer local partial rewatch;
/// 4. a lower episode index never regresses the series' latest episode;
/// 5. a newer remote farther position / later episode still advances.
enum HistoryMerge {
    static func isFinished(positionMs: Int64, durationMs: Int64) -> Bool {
        durationMs > 0 && positionMs > 0 && durationMs - positionMs <= EpisodeProgress.doneRemainingMs
    }

    static func isPartialRewatch(_ entry: LibraryEntry) -> Bool {
        let progress = entry.progress
        return entry.positionMs > 0 && progress > 0 && progress < 0.98
    }

    static func merge(local: LibraryEntry, remote: LibraryEntry) -> LibraryEntry {
        var incoming = remote
        if incoming.title.isEmpty { incoming.title = local.title }
        if incoming.cover.isEmpty { incoming.cover = local.cover }
        if incoming.episodeId.isEmpty { incoming.episodeId = local.episodeId }
        if incoming.episodeIndex == 0 { incoming.episodeIndex = local.episodeIndex }
        if incoming.episodeCount == 0 { incoming.episodeCount = local.episodeCount }
        // 1. Older/equal remote rows never replace local state.
        guard incoming.updatedAt > local.updatedAt else { return local }
        // 4. Never move the latest episode backwards because of a timestamp.
        if local.episodeIndex > 0, incoming.episodeIndex > 0,
           incoming.episodeIndex < local.episodeIndex {
            return local
        }
        let sameEpisode: Bool
        if !local.episodeId.isEmpty, !incoming.episodeId.isEmpty {
            sameEpisode = local.episodeId == incoming.episodeId
                || (local.episodeIndex > 0 && local.episodeIndex == incoming.episodeIndex)
        } else {
            sameEpisode = local.episodeIndex == incoming.episodeIndex
        }
        if sameEpisode {
            let remoteFinished = isFinished(positionMs: incoming.positionMs, durationMs: incoming.durationMs)
                || incoming.done
            // 3. Protect an active local rewatch from a remote finished row.
            if remoteFinished && isPartialRewatch(local),
               local.updatedAt >= incoming.updatedAt {
                return local
            }
            if incoming.positionMs < local.positionMs {
                // 2. Keep the farther position on the same episode.
                incoming.positionMs = local.positionMs
                if incoming.durationMs == 0 { incoming.durationMs = local.durationMs }
            } else if incoming.durationMs == 0 {
                incoming.durationMs = local.durationMs
            }
            // Same-episode completion is sticky across devices/rewatches.
            incoming.done = incoming.done || local.done
            if incoming.episodeIndex == 0 { incoming.episodeIndex = local.episodeIndex }
            return incoming
        }
        // Different episodes: a newer later episode advances; a newer row with
        // an unknown index can still fill gaps only if local has no index.
        if local.episodeIndex > 0, incoming.episodeIndex == 0 { return local }
        return incoming
    }

    static func merge(_ items: [Item], into list: inout [LibraryEntry], sourceId: String,
                      now: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) {
        var indexById: [String: Int] = [:]
        for (index, entry) in list.enumerated() { indexById[entry.itemId] = index }
        for (offset, item) in items.enumerated() where !item.id.isEmpty {
            let remote = LibraryEntry.fromCloudHistory(item, sourceId: sourceId)
            if let index = indexById[item.id] {
                list[index] = merge(local: list[index], remote: remote)
            } else {
                var inserted = remote
                if inserted.updatedAt == 0 { inserted.updatedAt = now - Int64(offset) }
                list.append(inserted)
                indexById[item.id] = list.count - 1
            }
        }
        list.sort { $0.updatedAt > $1.updatedAt }
    }
}

/// Completion/filter heuristics that prefer real per-episode done rows over
/// legacy single-row progress and never inflate totals from bogus cloud counts.
enum HistoryCompletion {
    static let legacyThreshold = 0.98

    static func progressRow(for entry: LibraryEntry, in rows: [EpisodeProgress]) -> EpisodeProgress? {
        guard !rows.isEmpty else { return nil }
        if !entry.episodeId.isEmpty,
           let match = rows.first(where: { $0.episodeId == entry.episodeId }) { return match }
        return rows.max { ($0.updatedAt, $0.episodeIndex) < ($1.updatedAt, $1.episodeIndex) }
    }

    static func isFinished(entry: LibraryEntry, progress rows: [EpisodeProgress]) -> Bool {
        let count = entry.episodeCount
        if let latest = progressRow(for: entry, in: rows) {
            let matchesEntry: Bool
            if !entry.episodeId.isEmpty {
                matchesEntry = latest.episodeId == entry.episodeId
            } else {
                matchesEntry = entry.episodeIndex == 0 || latest.episodeIndex == entry.episodeIndex
            }
            if matchesEntry {
                if latest.done {
                    if count <= 0 { return entry.done }
                    return max(latest.episodeIndex, entry.episodeIndex) >= count
                }
                // Latest local episode is unfinished; only trust an explicit
                // cloud finished flag that points at the final episode.
                if entry.done { return count <= 0 || entry.episodeIndex >= count }
                return false
            }
            // Local rows point at another episode (e.g. older local progress
            // vs newer cloud history): only cloud/legacy evidence can finish it.
            if entry.done { return count <= 0 || entry.episodeIndex >= count }
            if count > 0, entry.progress >= legacyThreshold, entry.episodeIndex >= count {
                return true
            }
            return false
        }
        if entry.done { return true }
        guard entry.progress >= legacyThreshold else { return false }
        if count > 0 {
            let index = entry.episodeIndex > 0 ? entry.episodeIndex : (count == 1 ? 1 : 0)
            return index >= count
        }
        return false
    }

    /// Observed/real episode count used for the "已看完 X 部 · 共 Y 集"
    /// summary; clamps inflated cloud `episode_cnt` values to episodes we have
    /// actually seen in progress rows or the latest watched index.
    static func effectiveEpisodeCount(entry: LibraryEntry, progress rows: [EpisodeProgress]) -> Int {
        let rowMax = max(rows.map { max($0.episodeIndex, 0) }.max() ?? 0, rows.count)
        if entry.episodeCount > 0 {
            let observed = max(rowMax, max(entry.episodeIndex, 0))
            if observed > 0 { return min(entry.episodeCount, observed) }
            return min(entry.episodeCount, 1)
        }
        // No declared total: only report an observed count when progress rows
        // exist; otherwise the true episode count is unknown.
        return rowMax
    }
}

enum SourceErrorKind: Equatable {
    case network, timeout, http, business, parse, unsupported, js, gateway, cancelled
}

struct SourceError: LocalizedError {
    var message: String
    var code: Int
    var kind: SourceErrorKind

    init(_ message: String, code: Int = 0, kind: SourceErrorKind = .business) {
        self.message = message
        self.code = code
        self.kind = kind
    }

    var errorDescription: String? { message }

    static func unsupported(_ feature: String) -> SourceError {
        SourceError("当前源不支持 \(feature)", kind: .unsupported)
    }

    var isUnsupported: Bool { kind == .unsupported || code == 501 || code == 50100 }

    var needsLogin: Bool {
        code == 401 || code == 403 || code == 40100 || message.contains("登录") || message.contains("未授权")
    }

    var isPlaybackAccessDenied: Bool {
        code == 401 || code == 403 || code == 40100 || code == 40300
    }
}

/// Converts Swift errors passed through AVFoundation's resource loader to
/// NSErrors with a real localized message, and unwraps AVPlayerItem failures
/// so the player never shows "FreePlayerMini.SourceError error 1".
enum PlaybackErrorText {
    static func bridge(_ error: Error) -> NSError {
        if let source = error as? SourceError {
            return NSError(
                domain: "FreePlayerMini.Playback",
                code: source.code > 0 ? source.code : 1,
                userInfo: [NSLocalizedDescriptionKey: source.message]
            )
        }
        if let localized = error as? LocalizedError,
           let message = localized.errorDescription,
           !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            let base = error as NSError
            return NSError(domain: base.domain, code: base.code,
                           userInfo: [NSLocalizedDescriptionKey: message])
        }
        return error as NSError
    }

    static func message(_ error: Error?) -> String? {
        guard let error else { return nil }
        if let source = error as? SourceError, !source.message.isEmpty { return source.message }
        let ns = error as NSError
        if let underlying = ns.userInfo[NSUnderlyingErrorKey] as? Error,
           let nested = message(underlying) {
            return nested
        }
        let text = error.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !isGeneric(text) else { return nil }
        return text
    }

    private static func isGeneric(_ text: String) -> Bool {
        let lower = text.lowercased()
        return lower.contains("the operation couldn't be completed")
            || lower.contains("the operation couldn’t be completed")
            || text.contains("未能完成操作")
            || lower.contains("freeplayermini.sourceerror")
            || lower.contains("sourceerror error 1")
    }
}

/// Capability gating helpers shared by every screen.
extension Set where Element == String {
    func has(_ capability: String) -> Bool {
        SourceManifest.matches(capability: capability, in: self)
    }

    func hasAny(_ capabilities: [String]) -> Bool {
        capabilities.contains { has($0) }
    }
}