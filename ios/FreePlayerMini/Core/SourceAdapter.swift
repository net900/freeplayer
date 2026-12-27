import Foundation

/// The only data surface the UI sees. Every implementation overrides the
/// features it declares; the defaults fail with a typed "unsupported" error so
/// a missing endpoint can never masquerade as an empty list.
protocol SourceAdapter: AnyObject {
    var record: SourceRecord { get }
    var manifest: SourceManifest? { get }
    var capabilities: Set<String> { get }
    var account: AccountUser { get }
    var uiManifest: UIManifest { get }

    func load() async throws
    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage
    func suggest(q: String) async throws -> SuggestResult
    func hotSearch() async throws -> HotSearchResult
    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage
    func searchFiltered(q: String, cursor: String, limit: Int, filter: String) async throws -> ItemPage
    func person(userId: String) async throws -> PersonProfile
    func personWorks(userId: String, cursor: String, limit: Int) async throws -> ItemPage
    func detail(id: String) async throws -> Item
    func episodes(id: String, cursor: String) async throws -> EpisodePage
    func play(request: PlayRequest) async throws -> MediaPlan
    func rank(type: String, sub: String, panel: String, time: String, filter: String,
              cursor: String, limit: Int) async throws -> ItemPage
    func rankMeta(type: String, sub: String) async throws -> RankMeta
    func newItems(gender: String, cursor: String, limit: Int) async throws -> ItemPage
    func category(params: [String: String], cursor: String, limit: Int) async throws -> ItemPage
    func categoryMeta(tag: String) async throws -> [FilterGroup]
    func categoryMeta(tag: String, params: [String: String]) async throws -> [FilterGroup]
    func calendar(date: String, cursor: String) async throws -> CalendarResult
    func stats(ids: [String], vid: String) async throws -> [String: ItemStats]
    func album(itemId: String, albumId: String) async throws -> ItemPage
    func related(itemId: String) async throws -> ItemPage
    func relatedWorks(item: Item) async throws -> RelatedWorks?
    func uiPage(args: JSONObject) async throws -> JSONObject
    func hero() async throws -> [Item]
    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int) async throws -> DanmakuPage
    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int, cursor: String) async throws -> DanmakuPage
    func sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int) async throws -> String
    func comments(itemId: String, episodeId: String, kind: String, cursor: String, limit: Int) async throws -> CommentPage
    func replies(itemId: String, commentId: String, episodeId: String, kind: String,
                 cursor: String, limit: Int) async throws -> CommentPage
    func addComment(itemId: String, episodeId: String, kind: String, text: String, offsetSec: Int) async throws -> String
    func replyComment(itemId: String, commentId: String, episodeId: String, kind: String, text: String) async throws -> String
    func deleteComment(commentId: String, kind: String) async throws
    func likeComment(commentId: String, liked: Bool, kind: String, itemId: String, episodeId: String) async throws
    func emoticons() async throws -> [Emoticon]
    func emojis() async throws -> [String: String]
    func reportComment(commentId: String, kind: String, reasonId: String, reason: String) async throws
    func uploadCommentPicture(filename: String, base64: String) async throws -> String
    func shareLink(itemId: String, episodeId: String) async throws -> String
    func saveProgress(itemId: String, episodeId: String, episodeIndex: Int,
                      positionSec: Int64, durationSec: Int64) async
    func prefetchFeed(channel: String) async
    func setLike(itemId: String, liked: Bool, episodeId: String) async throws
    func setFavorite(itemId: String, favorite: Bool) async throws
    func setFollow(itemId: String, followed: Bool) async throws
    func setReservation(itemId: String, reserve: Bool) async throws
    func deleteReservations(itemIds: [String], online: Bool) async throws
    func favorites(cursor: String, limit: Int) async throws -> ItemPage
    func history(cursor: String, limit: Int) async throws -> ItemPage
    func likes(cursor: String, limit: Int) async throws -> ItemPage
    func follows(cursor: String, limit: Int) async throws -> ItemPage
    func reservations(cursor: String, limit: Int) async throws -> ItemPage
    func reservationsByState(online: Bool, cursor: String, limit: Int) async throws -> ItemPage
    func loginQr() async throws -> LoginQr
    func loginQrStatus(token: String) async throws -> LoginStatus
    func accountInfo() async throws -> AccountUser
    func logout() async throws
    func login(method: String, fields: [String: String]) async throws -> AccountUser
    var supportsBrowserSms: Bool { get }
    func createBrowserSmsSession() async throws -> BrowserSmsSession
    func browserSmsStatus(sessionId: String) async throws -> BrowserSmsStatus
    func browserSmsAccount() async throws -> AccountUser
    func close()
}

extension SourceAdapter {
    func supports(_ capability: String) -> Bool {
        SourceManifest.matches(capability: capability, in: capabilities)
    }
    func supportsAny(_ list: [String]) -> Bool { list.contains { supports($0) } }

    var usesLocalVideoLikes: Bool { supports(Cap.play) && !supports(Cap.like) }
    var videoLikeNeedsLogin: Bool { supports(Cap.like) && supports(Cap.auth) }

    func saveVideoLike(_ liked: Bool, item: Item, ref: EpisodeReference, index: Int = 0,
                       library: LibraryStore) async throws {
        guard !item.id.isEmpty, item.id == ref.itemId else { throw SourceError.unsupported("like") }
        if supports(Cap.like) {
            try await setLike(itemId: ref.itemId, liked: liked, episodeId: ref.episodeId)
        } else if usesLocalVideoLikes {
            try await library.setLocalVideoLike(sourceId: record.id, item: item, episodeId: ref.episodeId,
                                                index: index, liked: liked)
        } else { throw SourceError.unsupported("like") }
    }

    var isHongguoV2Package: Bool {
        guard record.isLocalJs else { return false }
        if record.id == "hongguo-v2" || record.id.hasPrefix("hongguo-v2_") { return true }
        let raw = record.packageUrl
            .split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let package = raw.trimmingCharacters(in: CharacterSet(charactersIn: "/")).lowercased()
        return package.hasSuffix("/hongguo-v2.js")
    }
    var isHongguoGatewaySource: Bool {
        record.isGateway && (record.id == "hongguo" || record.id.hasPrefix("hongguo_")
            || manifest?.id == "hongguo")
    }
    var isHongguoV2Source: Bool {
        isHongguoV2Package || (record.isLocalJs && manifest?.id == "hongguo-v2")
    }
    var isHongguoSource: Bool { isHongguoV2Source || isHongguoGatewaySource }
    var isJiguangPackage: Bool {
        guard record.isLocalJs else { return false }
        if record.id == "jiguang" || record.id.hasPrefix("jiguang_") { return true }
        let raw = record.packageUrl
            .split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let package = raw.trimmingCharacters(in: CharacterSet(charactersIn: "/")).lowercased()
        return package.hasSuffix("/jiguang.js")
    }

    /// Hongguo feed rotates quickly; never show yesterday's snapshot before fresh rows.
    var isHongguoFeedSource: Bool {
        let id = record.id
        if id == "hongguo" || id == "hongguo-v2" || id.hasPrefix("hongguo-v2_") { return true }
        if manifest?.id == "hongguo-v2" { return true }
        let package = record.packageUrl.lowercased()
        return package.hasSuffix("/hongguo-v2.js") || package.contains("/hongguo-v2.js?")
    }
    /// Hongguo account collections live in the cloud even when the source does
    /// not advertise every optional write route.
    var usesHongguoCloudCollections: Bool { isHongguoSource }
    /// Sources with a real account and series favorites keep the cloud shelf as
    /// the source of truth; local SQLite remains an offline write cache.
    var usesCloudCollections: Bool {
        supports(Cap.auth) && supports(Cap.favorite)
            && (usesHongguoCloudCollections || record.isLocalJs)
    }
    var supportsHongguoCloudCollections: Bool {
        usesHongguoCloudCollections && supports(Cap.auth) && supports(Cap.favorite)
    }
    var supportsCloudCollections: Bool { usesCloudCollections && supports(Cap.auth) && supports(Cap.favorite) }

    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        throw SourceError.unsupported("feed")
    }

    func suggest(q: String) async throws -> SuggestResult { throw SourceError.unsupported("suggest") }
    func hotSearch() async throws -> HotSearchResult { throw SourceError.unsupported("hot_search") }
    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage {
        throw SourceError.unsupported("search")
    }
    func searchFiltered(q: String, cursor: String, limit: Int, filter: String) async throws -> ItemPage {
        if filter.isEmpty { return try await search(q: q, cursor: cursor, limit: limit, tabType: 0) }
        throw SourceError.unsupported("search_filter")
    }
    func person(userId: String) async throws -> PersonProfile { throw SourceError.unsupported("person") }
    func personWorks(userId: String, cursor: String, limit: Int) async throws -> ItemPage {
        throw SourceError.unsupported("person_works")
    }
    func detail(id: String) async throws -> Item { throw SourceError.unsupported("detail") }
    func episodes(id: String, cursor: String) async throws -> EpisodePage { throw SourceError.unsupported("episodes") }
    func play(request: PlayRequest) async throws -> MediaPlan { throw SourceError.unsupported("play") }
    func rank(type: String, sub: String, panel: String, time: String, filter: String,
              cursor: String, limit: Int) async throws -> ItemPage { throw SourceError.unsupported("rank") }
    func rankMeta(type: String, sub: String) async throws -> RankMeta { throw SourceError.unsupported("rank") }
    func newItems(gender: String, cursor: String, limit: Int) async throws -> ItemPage {
        throw SourceError.unsupported("new")
    }
    func category(params: [String: String], cursor: String, limit: Int) async throws -> ItemPage {
        throw SourceError.unsupported("category")
    }
    func categoryMeta(tag: String) async throws -> [FilterGroup] { throw SourceError.unsupported("category") }
    func categoryMeta(tag: String, params: [String: String]) async throws -> [FilterGroup] {
        // Older adapters only implement the tag-only selector; keep them
        // working and ignore extra params unless they opt in.
        try await categoryMeta(tag: tag)
    }
    func calendar(date: String, cursor: String) async throws -> CalendarResult { throw SourceError.unsupported("calendar") }
    func stats(ids: [String], vid: String) async throws -> [String: ItemStats] {
        throw SourceError.unsupported("stats")
    }
    func album(itemId: String, albumId: String) async throws -> ItemPage { throw SourceError.unsupported("album") }
    func related(itemId: String) async throws -> ItemPage { throw SourceError.unsupported("related") }
    func relatedWorks(item: Item) async throws -> RelatedWorks? { nil }
    func uiPage(args: JSONObject) async throws -> JSONObject { throw SourceError.unsupported("ui_page") }
    func hero() async throws -> [Item] { throw SourceError.unsupported("hero") }
    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int) async throws -> DanmakuPage {
        throw SourceError.unsupported("danmaku")
    }
    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int,
                 cursor: String) async throws -> DanmakuPage {
        if cursor.isEmpty { return try await danmaku(itemId: itemId, episodeId: episodeId,
                                                    durationSec: durationSec, offsetSec: offsetSec) }
        throw SourceError.unsupported("danmaku")
    }
    func sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int) async throws -> String {
        throw SourceError.unsupported("danmaku")
    }
    func comments(itemId: String, episodeId: String, kind: String, cursor: String, limit: Int) async throws -> CommentPage {
        throw SourceError.unsupported("comments")
    }
    func replies(itemId: String, commentId: String, episodeId: String, kind: String,
                 cursor: String, limit: Int) async throws -> CommentPage { throw SourceError.unsupported("comments") }
    func addComment(itemId: String, episodeId: String, kind: String, text: String, offsetSec: Int) async throws -> String {
        throw SourceError.unsupported("comments")
    }
    func replyComment(itemId: String, commentId: String, episodeId: String, kind: String, text: String) async throws -> String {
        throw SourceError.unsupported("comments")
    }
    func deleteComment(commentId: String, kind: String) async throws { throw SourceError.unsupported("comments") }
    func likeComment(commentId: String, liked: Bool, kind: String, itemId: String, episodeId: String) async throws {
        throw SourceError.unsupported("comments")
    }
    func emoticons() async throws -> [Emoticon] { throw SourceError.unsupported("comments") }
    func emojis() async throws -> [String: String] { [:] }
    func reportComment(commentId: String, kind: String, reasonId: String, reason: String) async throws {
        throw SourceError.unsupported("report")
    }
    func uploadCommentPicture(filename: String, base64: String) async throws -> String {
        throw SourceError.unsupported("upload_picture")
    }
    func shareLink(itemId: String, episodeId: String) async throws -> String {
        throw SourceError.unsupported("share")
    }
    func saveProgress(itemId: String, episodeId: String, episodeIndex: Int,
                      positionSec: Int64, durationSec: Int64) async {}
    func prefetchFeed(channel: String) async {}
    func setLike(itemId: String, liked: Bool, episodeId: String) async throws { throw SourceError.unsupported("like") }
    func setFavorite(itemId: String, favorite: Bool) async throws { throw SourceError.unsupported("favorite") }
    func setFollow(itemId: String, followed: Bool) async throws { throw SourceError.unsupported("follow") }
    func setReservation(itemId: String, reserve: Bool) async throws { throw SourceError.unsupported("reservation") }
    func deleteReservations(itemIds: [String], online: Bool) async throws {
        throw SourceError.unsupported("reservation")
    }
    func favorites(cursor: String, limit: Int) async throws -> ItemPage { throw SourceError.unsupported("favorite") }
    func history(cursor: String, limit: Int) async throws -> ItemPage { throw SourceError.unsupported("auth") }
    func likes(cursor: String, limit: Int) async throws -> ItemPage { throw SourceError.unsupported("like") }
    func follows(cursor: String, limit: Int) async throws -> ItemPage { throw SourceError.unsupported("follow") }
    func reservations(cursor: String, limit: Int) async throws -> ItemPage {
        throw SourceError.unsupported("reservation")
    }
    func reservationsByState(online: Bool, cursor: String, limit: Int) async throws -> ItemPage {
        let page = try await reservations(cursor: cursor, limit: limit)
        return ItemPage(items: page.items.filter { $0.extraBool("is_online") == online },
                        next: page.next, total: page.total)
    }
    func loginQr() async throws -> LoginQr { throw SourceError.unsupported("auth") }
    func loginQrStatus(token: String) async throws -> LoginStatus { throw SourceError.unsupported("auth") }
    func accountInfo() async throws -> AccountUser { account }
    func logout() async throws { throw SourceError.unsupported("auth") }
    func login(method: String, fields: [String: String]) async throws -> AccountUser {
        throw SourceError.unsupported("auth")
    }
    var supportsBrowserSms: Bool { false }
    func createBrowserSmsSession() async throws -> BrowserSmsSession { throw SourceError.unsupported("浏览器短信登录") }
    func browserSmsStatus(sessionId: String) async throws -> BrowserSmsStatus { throw SourceError.unsupported("浏览器短信登录") }
    func browserSmsAccount() async throws -> AccountUser { throw SourceError.unsupported("浏览器短信登录") }
    func close() {}
}