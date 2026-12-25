import Foundation

/// SourceProtocol v1 over HTTP. Used by a configured Hongguo remote gateway and
/// every user-added gateway URL. The manifest decides what the UI may render.
final class ProtocolSource: SourceAdapter {
    private(set) var record: SourceRecord
    private(set) var manifest: SourceManifest?
    private(set) var capabilities: Set<String> = []
    private(set) var uiManifest: UIManifest = .empty
    private(set) var account: AccountUser = .guest

    private let http: HTTPClient
    private let clientId: String
    private let onRecordChanged: (SourceRecord) -> Void
    private var client: ProtocolClient?

    init(record: SourceRecord, http: HTTPClient, clientId: String,
         onRecordChanged: @escaping (SourceRecord) -> Void) {
        self.record = record
        self.http = http
        self.clientId = clientId
        self.onRecordChanged = onRecordChanged
        if let raw = record.manifestJson.isEmpty ? nil : parseJSONObject(record.manifestJson) {
            let parsed = effectiveManifest(SourceManifest.from(raw))
            manifest = parsed
            capabilities = parsed.capabilities
            uiManifest = Self.fallbackUI(parsed, raw: raw)
        }
    }

    var sourceId: String { manifest?.id.isEmpty == false ? manifest!.id : record.id }

    func load() async throws {
        guard !record.baseUrl.trimmingCharacters(in: .whitespaces).isEmpty else {
            throw SourceError("需要远程网关", kind: .gateway)
        }
        let stored = CredentialStore.load(sourceId: record.id)
        let header = stored?.header ?? manifest?.auth?.credentialHeader ?? ""
        let prefix = stored?.prefix ?? manifest?.auth?.credentialPrefix ?? ""
        let client = try makeClient(credential: stored?.token ?? "", header: header, prefix: prefix)
        self.client = client

        // Startup must not rediscover the manifest when the source record already
        // carries it; mirror Android and only fill a missing UI tab list.
        if let cached = manifest {
            let needsUI = cached.raw?.obj("ui")?.arr("home_tabs") == nil
                && (supports(Cap.uiManifest) || cached.endpoints["ui"]?.isEmpty == false)
            if needsUI {
                let response = try? await client.ui(sourceId: sourceId, pages: Self.clientPages)
                try Task.checkCancellation()
                let remote = response?.obj("ui") ?? response ?? [:]
                let cachedUI = cached.raw?.obj("ui")
                var effective = cachedUI ?? [:]
                effective.merge(remote) { _, new in new }
                if effective["home_tabs"] == nil {
                    effective["home_tabs"] = cached.raw?["home_tabs"] ?? cachedUI?["home_tabs"]
                }
                if !effective.isEmpty {
                    var refreshed = cached
                    if var raw = refreshed.raw {
                        raw["ui"] = effective
                        refreshed.raw = raw
                    }
                    manifest = refreshed
                    capabilities = refreshed.capabilities
                    uiManifest = Self.fallbackUI(refreshed, raw: refreshed.raw)
                    var updated = record
                    updated.name = refreshed.name.isEmpty ? record.name : refreshed.name
                    updated.packageVersion = refreshed.version
                    updated.manifestJson = refreshed.raw.flatMap { jsonStringify($0) } ?? ""
                    let changed = updated != record
                    record = updated
                    if changed { onRecordChanged(updated) }
                }
            }
            if capabilities.has(Cap.auth) {
                account = (try? await accountInfo()) ?? account
            }
            return
        }

        let manifests = try await client.sources()
        let chosen = manifests.first(where: { $0.id == record.id })
            ?? manifests.first(where: { $0.name == record.name })
            ?? manifests.first
            ?? manifest
        guard var chosen else {
            throw SourceError("源没有返回 manifest", kind: .business)
        }
        chosen = effectiveManifest(chosen)
        let cachedUI = manifest?.id == chosen.id ? manifest?.raw?.obj("ui") : nil
        manifest = chosen
        capabilities = chosen.capabilities
        // Re-create the client with manifest route templates and credential.
        let reloaded = try makeClient(credential: stored?.token ?? "", header: header, prefix: prefix)
        self.client = reloaded

        let response = try? await reloaded.ui(sourceId: chosen.id, pages: Self.clientPages)
        try Task.checkCancellation()
        let remote = response?.obj("ui") ?? response ?? [:]
        var effective = chosen.raw?.obj("ui") ?? (remote.isEmpty ? cachedUI : nil) ?? [:]
        effective.merge(remote) { _, new in new }
        // A missing field may be a partial refresh; an explicit [] retires old channels.
        if effective["home_tabs"] == nil {
            effective["home_tabs"] = chosen.raw?["home_tabs"] ?? cachedUI?["home_tabs"]
        }
        if !effective.isEmpty { chosen.raw?["ui"] = effective }
        manifest = chosen
        uiManifest = Self.fallbackUI(chosen, raw: chosen.raw)

        if capabilities.has(Cap.auth) {
            account = (try? await accountInfo()) ?? account
        }

        var updated = record
        updated.name = chosen.name.isEmpty ? record.name : chosen.name
        updated.packageVersion = chosen.version
        updated.manifestJson = chosen.raw.flatMap { jsonStringify($0) } ?? ""
        let changed = updated != record
        record = updated
        if changed { onRecordChanged(updated) }
    }

    private func makeClient(credential: String, header: String, prefix: String) throws -> ProtocolClient {
        try ProtocolClient(
            baseUrl: record.baseUrl,
            clientId: clientId,
            http: http,
            routes: manifest?.endpoints ?? [:],
            credentialHeader: header,
            credentialPrefix: prefix,
            credentialToken: credential
        )
    }

    private var sourceVars: [String: String] { ["source_id": sourceId] }
    private var isBuiltinHongguo: Bool { record.builtin && record.isGateway && record.id == "hongguo" }

    private func effectiveManifest(_ manifest: SourceManifest) -> SourceManifest {
        guard isBuiltinHongguo, manifest.id == "hongguo" else { return manifest }
        var manifest = manifest
        // Older cores omit these known base routes. Optional routes must be declared or have an explicit endpoint.
        manifest.capabilities.formUnion([Cap.feed, Cap.detail, Cap.episodes, Cap.play])
        let routeCapabilities: [String: String] = [
            "ui": Cap.uiManifest, "search": Cap.search, "rank": Cap.rank, "rank_meta": Cap.rankMeta,
            "new": Cap.new, "category": Cap.category, "category_meta": Cap.categoryMeta, "calendar": Cap.calendar,
            "stats": Cap.stats, "album": Cap.album, "related": Cap.related, "plan": Cap.related,
            "like": Cap.like, "likes": Cap.likes, "favorite": Cap.favorite, "favorites": Cap.favorites,
            "comments": Cap.comments, "comments_reply": Cap.commentsReply, "comments_like": Cap.commentsLike,
            "comments_delete": Cap.commentsDelete, "auth_qrcode": Cap.auth, "auth_login": Cap.auth,
            "auth_sms_status": Cap.auth, "follow": Cap.follow, "subscribe": Cap.subscribe,
        ]
        for (route, cap) in routeCapabilities where manifest.endpoints[route]?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false {
            manifest.capabilities.insert(cap)
        }
        if manifest.auth != nil { manifest.capabilities.insert(Cap.auth) }
        return manifest
    }

    // MARK: - content

    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        var data = try await requireClient().feed(
            sourceId: sourceId, channel: channel, cursor: cursor, limit: limit, refresh: refresh
        )
        if isBuiltinHongguo {
            let rows = data.arr("items") ?? data.arr("seasons") ?? data.arr("list")
            data["items"] = objects(from: rows).map { Self.normalizeHongguoItem($0) }
        }
        return ItemPage.from(data)
    }

    // Legacy remote gateways can supply a preview episode at the top level.
    // Normalize the wire data, without inferring UI capabilities from it.
    private static func normalizeHongguoItem(_ row: JSONObject) -> JSONObject {
        var item = row
        var extra = row.obj("extra") ?? [:]
        if extra.str("vid").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if let id = [row.str("vid"), row.str("episode_id")]
                .map({ $0.trimmingCharacters(in: .whitespacesAndNewlines) }).first(where: { !$0.isEmpty }) {
                extra["vid"] = id
            }
        }
        if row.int("episode_count") <= 0, extra.int("episode_cnt") <= 0, row.int("episode_cnt") > 0 {
            item["episode_count"] = row.int("episode_cnt")
        }
        if extra.int("episode_index") <= 0, row.int("episode_index") > 0 {
            extra["episode_index"] = row.int("episode_index")
        }
        if !extra.isEmpty { item["extra"] = extra }
        return item
    }

    func album(itemId: String, albumId: String) async throws -> ItemPage {
        guard supports(Cap.album) else { throw SourceError.unsupported("album") }
        let data = try await requireClient().album(sourceId: sourceId, itemId: itemId, albumId: albumId)
        return ItemPage.from(data)
    }

    func related(itemId: String) async throws -> ItemPage {
        guard supports(Cap.related) else { throw SourceError.unsupported("related") }
        let data = try await requireClient().related(sourceId: sourceId, itemId: itemId,
                                                     useHongguoPlan: isBuiltinHongguo)
        return ItemPage.from(data)
    }

    func hero() async throws -> [Item] {
        guard supports(Cap.hero) else { return [] }
        return ItemPage.from(try await requireClient().hero(sourceId: sourceId)).items
    }

    func suggest(q: String) async throws -> SuggestResult {
        SuggestResult.from(try await requireClient().suggest(sourceId: sourceId, q: q))
    }

    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().search(
            sourceId: sourceId, q: q, cursor: cursor, limit: limit, tabType: tabType
        ))
    }

    func detail(id: String) async throws -> Item {
        let row = try await requireClient().detail(sourceId: sourceId, itemId: id)
        return Item.from(isBuiltinHongguo ? Self.normalizeHongguoItem(row) : row)
    }

    func episodes(id: String, cursor: String) async throws -> EpisodePage {
        var data = try await requireClient().episodes(sourceId: sourceId, itemId: id, cursor: cursor)
        if isBuiltinHongguo {
            data["episodes"] = data.objects("episodes").map { row -> JSONObject in
                var episode = row
                let vid = row.str("vid").trimmingCharacters(in: .whitespacesAndNewlines)
                if row.str("id").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                   let id = [row.str("episode_id").trimmingCharacters(in: .whitespacesAndNewlines), vid]
                       .first(where: { !$0.isEmpty }) {
                    episode["id"] = id
                }
                if !vid.isEmpty {
                    var extra = row.obj("extra") ?? [:]
                    if extra.str("vid").isEmpty { extra["vid"] = vid }
                    episode["extra"] = extra
                }
                return episode
            }
        }
        return EpisodePage.from(data)
    }

    func play(request: PlayRequest) async throws -> MediaPlan {
        let data = try await requireClient().play(sourceId: sourceId, request: request.json())
        try data.checkPlaybackAccess()
        return MediaPlan.from(data)
    }

    func rank(type: String, sub: String, panel: String, time: String, filter: String,
              cursor: String, limit: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().rank(
            sourceId: sourceId, type: type, sub: sub, panel: panel, time: time,
            filter: filter, cursor: cursor, limit: limit
        ))
    }

    func rankMeta(type: String, sub: String) async throws -> RankMeta {
        RankMeta.from(try await requireClient().rankMeta(sourceId: sourceId, type: type, sub: sub))
    }

    func newItems(gender: String, cursor: String, limit: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().newItems(
            sourceId: sourceId, gender: gender, cursor: cursor, limit: limit
        ))
    }

    func category(params: [String: String], cursor: String, limit: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().category(
            sourceId: sourceId, params: params, cursor: cursor, limit: limit
        ))
    }

    func categoryMeta(tag: String) async throws -> [FilterGroup] {
        try await categoryMeta(tag: tag, params: [:])
    }

    func categoryMeta(tag: String, params: [String: String]) async throws -> [FilterGroup] {
        let data = try await requireClient().categoryMeta(sourceId: sourceId, tag: tag, params: params)
        return objects(from: data.arr("groups")).map(FilterGroup.from)
    }

    func calendar(date: String, cursor: String) async throws -> CalendarResult {
        CalendarResult.from(try await requireClient().calendar(sourceId: sourceId, date: date, cursor: cursor))
    }

    func stats(ids: [String], vid: String) async throws -> [String: ItemStats] {
        guard !ids.isEmpty else { return [:] }
        let data = try await requireClient().stats(sourceId: sourceId, ids: ids, vid: vid)
        guard let stats = data.obj("stats") else { return [:] }
        var out: [String: ItemStats] = [:]
        for (key, value) in stats {
            guard let row = value as? JSONObject, let parsed = ItemStats.from(row) else { continue }
            out[key] = parsed
        }
        return out
    }

    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int) async throws -> DanmakuPage {
        DanmakuPage.from(try await requireClient().danmaku(
            sourceId: sourceId, itemId: itemId, episodeId: episodeId,
            durationSec: durationSec, offsetSec: offsetSec
        ))
    }

    func sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int) async throws -> String {
        let data = try await requireClient().sendDanmaku(
            sourceId: sourceId, itemId: itemId, episodeId: episodeId, text: text, offsetSec: offsetSec
        )
        return data.str("id")
    }

    func comments(itemId: String, episodeId: String, kind: String, cursor: String, limit: Int) async throws -> CommentPage {
        CommentPage.from(try await requireClient().comments(
            sourceId: sourceId, itemId: itemId, episodeId: episodeId, kind: kind,
            cursor: cursor, limit: limit
        ))
    }

    func replies(itemId: String, commentId: String, episodeId: String, kind: String,
                 cursor: String, limit: Int) async throws -> CommentPage {
        CommentPage.from(try await requireClient().replies(
            sourceId: sourceId, itemId: itemId, episodeId: episodeId, kind: kind,
            commentId: commentId, cursor: cursor, limit: limit
        ))
    }

    func addComment(itemId: String, episodeId: String, kind: String, text: String, offsetSec: Int) async throws -> String {
        let data = try await requireClient().addComment(
            sourceId: sourceId, itemId: itemId, episodeId: episodeId,
            kind: kind, text: text, offsetSec: offsetSec
        )
        return data.str("id")
    }

    func replyComment(itemId: String, commentId: String, episodeId: String, kind: String, text: String) async throws -> String {
        let data = try await requireClient().replyComment(
            sourceId: sourceId, itemId: itemId, episodeId: episodeId, kind: kind,
            commentId: commentId, text: text
        )
        return data.str("id")
    }

    func deleteComment(commentId: String, kind: String) async throws {
        _ = try await requireClient().deleteComment(sourceId: sourceId, commentId: commentId, kind: kind)
    }

    func likeComment(commentId: String, liked: Bool, kind: String, itemId: String, episodeId: String) async throws {
        _ = try await requireClient().likeComment(
            sourceId: sourceId, commentId: commentId, kind: kind, liked: liked,
            itemId: itemId, episodeId: episodeId
        )
    }

    func emoticons() async throws -> [Emoticon] {
        let data = try await requireClient().emoticons(sourceId: sourceId)
        return objects(from: data.arr("info_list")).map(Emoticon.from)
    }

    func prefetchFeed(channel: String) async {
        _ = try? await requireClient().prefetchFeed(sourceId: sourceId, channel: channel)
    }

    func setLike(itemId: String, liked: Bool, episodeId: String) async throws {
        _ = try await requireClient().setLike(sourceId: sourceId, itemId: itemId, liked: liked, episodeId: episodeId)
    }

    func setFavorite(itemId: String, favorite: Bool) async throws {
        _ = try await requireClient().setFavorite(sourceId: sourceId, itemId: itemId, favorite: favorite)
    }

    func setFollow(itemId: String, followed: Bool) async throws {
        _ = try await requireClient().setFollow(sourceId: sourceId, itemId: itemId, followed: followed)
    }

    func setReservation(itemId: String, reserve: Bool) async throws {
        _ = try await requireClient().setReservation(sourceId: sourceId, itemId: itemId, reserve: reserve)
    }

    func deleteReservations(itemIds: [String], online: Bool) async throws {
        _ = try await requireClient().deleteReservations(sourceId: sourceId, itemIds: itemIds, online: online)
    }

    func favorites(cursor: String, limit: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().favorites(sourceId: sourceId, cursor: cursor, limit: limit))
    }

    func history(cursor: String, limit: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().history(sourceId: sourceId, cursor: cursor, limit: limit))
    }

    func likes(cursor: String, limit: Int) async throws -> ItemPage {
        var data = try await requireClient().likes(sourceId: sourceId, cursor: cursor, limit: limit)
        if isBuiltinHongguo { data["items"] = data.objects("items").map(Self.normalizeHongguoItem) }
        return ItemPage.from(data)
    }

    func follows(cursor: String, limit: Int) async throws -> ItemPage {
        ItemPage.from(try await requireClient().follows(sourceId: sourceId, cursor: cursor, limit: limit))
    }

    func reservations(cursor: String, limit: Int) async throws -> ItemPage {
        let data = try await requireClient().reservations(sourceId: sourceId, cursor: cursor, limit: limit)
        if data.arr("items") != nil { return ItemPage.from(data) }
        guard let rows = data.arr("reservations") else { return .empty }
        let items: [Item] = objects(from: rows).compactMap { row in
            if let item = row.obj("item") ?? row.obj("series") { return Item.from(item) }
            if !row.str("item_id").isEmpty || !row.str("id").isEmpty { return Item.from(row) }
            return nil
        }
        return ItemPage(items: items, next: data.str("next"), total: data.int("total"))
    }

    // MARK: - account

    func loginQr() async throws -> LoginQr {
        LoginQr.from(try await requireClient().loginQr(sourceId: sourceId))
    }

    func loginQrStatus(token: String) async throws -> LoginStatus {
        let status = LoginStatus.from(try await requireClient().loginQrStatus(sourceId: sourceId, token: token))
        if status.loggedIn {
            if let user = status.user {
                account = user
            } else {
                account = (try? await accountInfo()) ?? account
            }
            persistCookieCredentialIfNeeded()
        }
        return status
    }

    func accountInfo() async throws -> AccountUser {
        let user = AccountUser.from(try await requireClient().account(sourceId: sourceId))
        account = user
        return user
    }

    func logout() async throws {
        // Local logout must succeed even when the gateway is unreachable.
        _ = try? await requireClient().logout(sourceId: sourceId)
        client?.clearSession()
        account = .guest
        CredentialStore.delete(sourceId: record.id)
        record.credentialJson = ""
        onRecordChanged(record)
    }

    func login(method: String, fields: [String: String]) async throws -> AccountUser {
        let data = try await requireClient().login(sourceId: sourceId, method: method, fields: fields)
        let token = data.str("token").isEmpty ? data.str("access_token") : data.str("token")
        if !token.isEmpty {
            let header = manifest?.auth?.credentialHeader ?? "Authorization"
            let prefix = manifest?.auth?.credentialPrefix ?? "Bearer "
            saveCredential(token: token, header: header, prefix: prefix)
        } else {
            persistCookieCredentialIfNeeded()
        }
        let user = (try? await accountInfo()) ?? AccountUser(
            loggedIn: true, userId: "", userName: fields["mobile"] ?? fields["username"] ?? "", avatar: ""
        )
        account = user
        return account
    }

    var supportsBrowserSms: Bool {
        guard supports(Cap.auth), let manifest else { return false }
        if manifest.auth?.methodsOrDefault.contains(where: BrowserSmsSession.isSmsMethod) == true { return true }
        return manifest.endpoints["auth_sms_status"]?.isEmpty == false
    }

    func createBrowserSmsSession() async throws -> BrowserSmsSession {
        guard supportsBrowserSms else { throw SourceError.unsupported("浏览器短信登录") }
        let payload = try await requireClient().createBrowserSmsSession(sourceId: sourceId)
        return try BrowserSmsSession(payload)
    }

    func browserSmsStatus(sessionId: String) async throws -> BrowserSmsStatus {
        let payload = try await requireClient().browserSmsStatus(sourceId: sourceId, sessionId: sessionId)
        guard payload.str("session_id", sessionId) == sessionId else {
            throw SourceError("网关返回了不同的登录会话", kind: .parse)
        }
        return BrowserSmsStatus(payload)
    }

    func browserSmsAccount() async throws -> AccountUser {
        let payload = try await requireClient().browserSmsAccount(sourceId: sourceId)
        try Task.checkCancellation()
        let verified = AccountUser.from(payload)
        if verified.loggedIn { account = verified }
        return verified
    }

    func close() {
        client = nil
    }

    // MARK: - credentials

    private func saveCredential(token: String, header: String, prefix: String) {
        CredentialStore.save(sourceId: record.id,
                             credential: SourceCredential(token: token, header: header, prefix: prefix))
        client?.setCredential(header: header, prefix: prefix, value: token)
        if let object = jsonStringify(["header": header, "prefix": prefix]) {
            record.credentialJson = object
            onRecordChanged(record)
        }
    }

    private func persistCookieCredentialIfNeeded() {
        guard let cookie = client?.cookieHeaderForBase(), !cookie.isEmpty else { return }
        let existing = CredentialStore.load(sourceId: record.id)
        if existing?.token.isEmpty == false { return }
        saveCredential(token: cookie, header: "Cookie", prefix: "")
    }

    private func requireClient() throws -> ProtocolClient {
        guard let client else {
            throw SourceError("内容源尚未就绪，请重试", kind: .network)
        }
        return client
    }

    private static func fallbackUI(_ manifest: SourceManifest, raw: JSONObject?) -> UIManifest {
        if let ui = raw?.obj("ui") ?? raw {
            var parsed = UIManifest.from(ui)
            if parsed.defaultPage.isEmpty {
                parsed.defaultPage = manifest.capabilities.has(Cap.feed) ? PageType.homeFeed : PageType.listCategory
            }
            if parsed.homeTabs.isEmpty, manifest.capabilities.has(Cap.feed) {
                parsed.homeTabs = [HomeTab(key: "all", title: "推荐", channel: "",
                                           requiresAuth: false, categoryTag: "")]
            }
            return parsed
        }
        var ui = UIManifest.empty
        ui.defaultPage = manifest.capabilities.has(Cap.feed) ? PageType.homeFeed : PageType.listCategory
        if manifest.capabilities.has(Cap.feed) {
            ui.homeTabs = [HomeTab(key: "all", title: "推荐", channel: "",
                                   requiresAuth: false, categoryTag: "")]
        }
        return ui
    }

    static let clientPages: [String] = PageType.all
}