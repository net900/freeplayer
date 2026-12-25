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
    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage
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
    func hero() async throws -> [Item]
    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int) async throws -> DanmakuPage
    func sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int) async throws -> String
    func comments(itemId: String, episodeId: String, kind: String, cursor: String, limit: Int) async throws -> CommentPage
    func replies(itemId: String, commentId: String, episodeId: String, kind: String,
                 cursor: String, limit: Int) async throws -> CommentPage
    func addComment(itemId: String, episodeId: String, kind: String, text: String, offsetSec: Int) async throws -> String
    func replyComment(itemId: String, commentId: String, episodeId: String, kind: String, text: String) async throws -> String
    func deleteComment(commentId: String, kind: String) async throws
    func likeComment(commentId: String, liked: Bool, kind: String, itemId: String, episodeId: String) async throws
    func emoticons() async throws -> [Emoticon]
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
    func supports(_ capability: String) -> Bool { capabilities.has(capability) }
    func supportsAny(_ list: [String]) -> Bool { capabilities.hasAny(list) }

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

    /// Hongguo feed rotates quickly; never show yesterday's snapshot before fresh rows.
    var isHongguoFeedSource: Bool {
        let id = record.id
        if id == "hongguo" || id == "hongguo-v2" || id.hasPrefix("hongguo-v2_") { return true }
        let package = record.packageUrl.lowercased()
        return package.hasSuffix("/hongguo-v2.js") || package.contains("/hongguo-v2.js?")
    }
    var usesHongguoCloudCollections: Bool { record.builtin && record.isGateway && record.id == "hongguo" }
    var supportsHongguoCloudCollections: Bool {
        usesHongguoCloudCollections && supports(Cap.auth) && supports(Cap.favorites)
    }

    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        throw SourceError.unsupported("feed")
    }

    func suggest(q: String) async throws -> SuggestResult { throw SourceError.unsupported("suggest") }
    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage {
        throw SourceError.unsupported("search")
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
    func hero() async throws -> [Item] { throw SourceError.unsupported("hero") }
    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int) async throws -> DanmakuPage {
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