import Foundation
import CoreFoundation

/// Host-owned, in-memory registration. No source-store path, downloaded
/// package, saved credentials, or manifest-provided origins are consulted.
struct LocalJsV2Pilot {
    let record: SourceRecord
    let script: String
    let origins: Set<LocalJsV2Origin>
    let transport: LocalJsV2Transport

    init(id: String, name: String, trustedScript: String, origins: Set<LocalJsV2Origin>,
         transport: LocalJsV2Transport = .https) throws {
        guard id.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil,
              !name.isEmpty, name.utf8.count <= 256, !origins.isEmpty, !trustedScript.isEmpty,
              trustedScript.utf8.count <= LocalJsV2Runtime.maxScriptBytes else {
            throw SourceError("V2 试点配置无效", kind: .js)
        }
        self.record = SourceRecord(id: id, name: name, kind: .localJs)
        self.script = trustedScript
        self.origins = origins
        self.transport = transport
    }
}

/// Host-owned local shelves the V2 catalog cannot read from JavaScript.
final class V2LocalLibrary {
    let followItems: (String) async -> [Item]
    let reservationItems: (String) async -> [Item]

    init(followItems: @escaping (String) async -> [Item],
         reservationItems: @escaping (String) async -> [Item]) {
        self.followItems = followItems
        self.reservationItems = reservationItems
    }
}

/// Production SourceProtocol V2 adapter. The script only describes HTTP steps
/// and parses response text; Swift owns networking, caches, auth, device state,
/// request policy and media decryption metadata.
final class LocalJsV2Source: SourceAdapter {
    private static let pilotCatalog: Set<String> = [Cap.search, Cap.detail, Cap.episodes,
                                                    Cap.category, Cap.categoryMeta]
    private static let v2Capabilities: Set<String> = [
        Cap.uiPage, Cap.search, Cap.detail, Cap.episodes, Cap.play,
        Cap.feed, Cap.hero, Cap.suggest, Cap.rank, Cap.rankMeta, Cap.new,
        Cap.category, Cap.categoryMeta, Cap.calendar, Cap.album, Cap.related,
        Cap.relatedWorks, Cap.comments, Cap.commentsReply, Cap.danmaku,
        Cap.hotSearch, Cap.searchFilter, Cap.person, Cap.personWorks, Cap.stats,
        Cap.auth, Cap.like, Cap.favorite, Cap.follow, Cap.reservation, "reserve",
        Cap.history, Cap.progress, Cap.share, Cap.commentsLike, Cap.commentsDelete,
        Cap.danmakuSend, Cap.emoticons, Cap.report, Cap.uploadPicture, Cap.download,
        Cap.emojis,
        // Alias / operation spellings accepted by the Windows host and by
        // older scripts; Cap.normalize collapses them to canonical features.
        "favorites", "likes", "follows", "reservations", "subscribe",
        "comment_add", "comment_reply", "comment_delete", "comment_like",
        "report_comment", "reserve_delete", "account",
    ]

    private struct Limits {
        let totalSeconds: TimeInterval = 90
        let maxRequests = 24
        let requestBytes = 4 * 1024 * 1024
        let responseBytes = 24 * 1024 * 1024
    }

    private struct CachedDetail {
        var item: Item
        var at: TimeInterval
    }

    private struct CachedEpisodes {
        var page: EpisodePage
        var at: TimeInterval
    }

    private struct CachedFeed {
        var page: ItemPage
        var at: TimeInterval
    }

    private struct FollowCursorState {
        var follow: String
        var reserve: String
        var followDone: Bool
        var reserveDone: Bool
    }

    private let pilot: LocalJsV2Pilot?
    private let fixtureOrigin: LocalJsV2Origin?
    private let probeMode: Bool
    private let script: String
    private let http: HTTPClient
    private let authStore = V2AuthStateStore.shared
    private let localLibrary: V2LocalLibrary?
    private let onRecordChanged: (SourceRecord) -> Void
    private let limits = Limits()
    private let transport = V2HTTPTransport()
    private let lock = NSLock()
    private let cacheLock = NSLock()
    private var policy: V2HttpPolicy
    private var mediaHeaders: [String: String] = [:]
    private var echDomains: Set<String> = []
    private var echFallback = true
    private var fixtureTransport: LocalJsV2Transport?
    private var engine: V2ScriptEngine?
    private var engineTask: Task<V2ScriptEngine, Error>?
    private var closed = false
    private var cachedDevice: JSONObject?
    private var cachedDeviceText = ""
    private var storedRaw: JSONObject?
    private var emojiCache: [String: String]?
    private var detailCache: [String: CachedDetail] = [:]
    private var episodeCache: [String: CachedEpisodes] = [:]
    private var feedCache: [String: CachedFeed] = [:]

    private(set) var record: SourceRecord
    private(set) var manifest: SourceManifest?
    private(set) var capabilities: Set<String> = []
    private(set) var declaredCapabilities: Set<String> = []
    private(set) var uiManifest: UIManifest = .empty
    private(set) var account: AccountUser = .guest

    func adoptVerifiedAccount(_ user: AccountUser) {
        if user.loggedIn { account = user }
    }

    var sourceId: String { manifest?.id.isEmpty == false ? manifest!.id : record.id }

    // MARK: - init

    init(record: SourceRecord, script: String, http: HTTPClient,
         localLibrary: V2LocalLibrary? = nil, probe: Bool = false,
         onRecordChanged: @escaping (SourceRecord) -> Void) {
        self.pilot = nil
        self.fixtureOrigin = nil
        self.probeMode = probe
        self.record = record
        self.script = script
        self.http = http
        self.localLibrary = localLibrary
        self.onRecordChanged = onRecordChanged
        self.policy = V2HttpPolicy(allowAllFallback: true)
    }

    private init(policy: V2HttpPolicy, pilot: LocalJsV2Pilot?, script: String,
                 record: SourceRecord, fixtureOrigin: LocalJsV2Origin?) {
        self.pilot = pilot
        self.fixtureOrigin = fixtureOrigin
        self.probeMode = false
        self.record = record
        self.script = script
        self.http = HTTPClient()
        self.localLibrary = nil
        self.onRecordChanged = { _ in }
        self.policy = policy
    }

    convenience init(pilot: LocalJsV2Pilot) {
        let origins = Set(pilot.origins.map { "https://\($0.host):\($0.port)" })
        let built = (try? V2HttpPolicy(allowedOrigins: origins, allowAll: false))
            ?? V2HttpPolicy(allowAllFallback: true)
        self.init(policy: built, pilot: pilot, script: pilot.script,
                  record: pilot.record, fixtureOrigin: nil)
    }

    /// Offline fixture mode used by the host boundary checks.
    static func directFixture(trustedScript: String, replay: LocalJsV2Transport) throws -> LocalJsV2Source {
        let origin = try LocalJsV2Origin("https://direct-fixture.invalid")
        let pilot = try LocalJsV2Pilot(id: "direct-v2-pilot", name: "直连播放 V2 样板",
                                       trustedScript: trustedScript, origins: [origin], transport: replay)
        let policy = try V2HttpPolicy(allowedOrigins: ["https://direct-fixture.invalid"], allowAll: false)
        let source = LocalJsV2Source(policy: policy, pilot: pilot, script: trustedScript,
                                     record: pilot.record, fixtureOrigin: origin)
        source.fixtureTransport = replay
        return source
    }

    // MARK: - load

    func load() async throws {
        try checkOpen()
        if let restored = restoreCachedManifest() {
            try applyManifest(restored, persist: false)
            setupAuth()
            return
        }
        let engine = try await engineInstance()
        let deadline = DispatchTime.now() + .seconds(pilot == nil ? 60 : 8)
        let raw = try await engine.manifest(deadline: deadline)
        try applyManifest(raw, persist: pilot == nil)
        setupAuth()
    }

    private func setupAuth() {
        if let user = authStore.user(sourceId: sourceId) {
            account = user
        } else {
            account = .guest
        }
        cachedDevice = authStore.device(sourceId: sourceId)
        cachedDeviceText = jsonStringify(cachedDevice ?? [:]) ?? ""
    }

    private static let manifestCacheVersion = 3

    private func restoreCachedManifest() -> JSONObject? {
        guard pilot == nil, !record.manifestJson.isEmpty,
              let raw = parseJSONObject(record.manifestJson),
              raw.str("protocol") == "2",
              raw.int("_host_manifest_cache") == Self.manifestCacheVersion else { return nil }
        // Bind the cached manifest to the exact script bytes currently on
        // disk. After a source script update the old cache (for example one
        // missing auth metadata) must never shadow the new manifest.
        let scriptSha = fpSHA256(Data(script.utf8)).lowercased()
        guard raw.str("_host_manifest_sha256").lowercased() == scriptSha else { return nil }
        return raw
    }

    private func applyManifest(_ raw: JSONObject, persist: Bool) throws {
        guard let id = raw["id"] as? String, let name = raw["name"] as? String,
              raw["protocol"] as? String == "2",
              let capRows = raw["capabilities"] as? [Any],
              !id.isEmpty, id.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil,
              !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              name.utf8.count <= 256, !capRows.isEmpty else {
            throw Self.invalidManifest
        }
        let rawCaps = capRows.compactMap { $0 as? String }
        guard rawCaps.count == capRows.count,
              rawCaps.allSatisfy({ cap in
                  cap.utf8.count <= 64
                      && (Self.v2Capabilities.contains(cap) || !Cap.normalize([cap]).isEmpty)
              }),
              Set(rawCaps).count == rawCaps.count else {
            throw Self.invalidManifest
        }
        if pilot != nil {
            guard record.id == id else { throw Self.invalidManifest }
        } else if !probeMode && record.id != id && !record.id.hasPrefix(id + "_") {
            throw Self.invalidManifest
        }
        let normalized = Cap.normalize(rawCaps)
        declaredCapabilities = normalized

        if let policyJSON = raw.obj("policy") {
            policy = try V2HttpPolicy.fromManifest(policyJSON)
            mediaHeaders = policy.mediaHeaders
        }
        // A manifest's image-decryption rules may name dedicated artwork CDNs.
        // Those hosts are declared by the source itself and join its media
        // allowlist without needing a duplicated media_domains entry.
        if let imageRows = raw.obj("images")?.arr("decrypt") {
            for row in objects(from: imageRows) {
                for rawHost in row.strList("hosts") {
                    let host = rawHost.trimmingCharacters(in: CharacterSet(charactersIn: ". ")).lowercased()
                    guard !host.isEmpty, host.count <= 253, host.contains("."),
                          host.range(of: #"\A[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+\z"#,
                                     options: .regularExpression) != nil,
                          !HostPolicy.isPrivate(host) else { continue }
                    policy.mediaDomains.insert(host)
                }
            }
        }
        if let ech = raw.obj("ech"), ech.bool("enabled") {
            echDomains = try V2HttpPolicy.echDomains(raw, policy: policy)
            if let fallback = ech["fallback"] {
                guard let flag = fallback as? Bool else {
                    throw SourceError("Invalid V2 manifest ech fallback", kind: .parse)
                }
                echFallback = flag
            } else {
                echFallback = true
            }
        } else {
            echDomains = []
            echFallback = true
        }
        if pilot == nil && !probeMode && !echDomains.isEmpty {
            V2EchClient.shared.prewarm(hosts: echDomains)
        }
        if probeMode {
            try SourceImageDecryptPolicy.validate(images: raw.obj("images"))
        } else {
            try SourceImageDecryptPolicy.shared.configure(images: raw.obj("images"))
        }

        var parsedUI = raw.obj("ui").map(UIManifest.from) ?? .empty
        if parsedUI.defaultPage.isEmpty {
            parsedUI.defaultPage = normalized.contains(Cap.feed) ? PageType.homeFeed : PageType.listCategory
        }
        if normalized.contains(Cap.feed) {
            let sanitizedTabs = parsedUI.homeTabs.filter { tab in
                !tab.requiresAuth && tab.categoryTag.isEmpty && !tab.title.isEmpty
                    && tab.title.count <= 32 && tab.channel.count <= 64
            }.prefix(8)
            parsedUI.homeTabs = Array(sanitizedTabs)
            if parsedUI.homeTabs.isEmpty {
                parsedUI.homeTabs = [HomeTab(key: "all", title: "推荐", channel: "",
                                             requiresAuth: false, categoryTag: "")]
            }
        } else {
            parsedUI.homeTabs = []
        }
        let sanitizedNavigation: [NavGroup] = parsedUI.navigation.prefix(12).compactMap { group in
            let items = group.items.filter { item in
                !item.title.isEmpty && item.title.count <= 32 && !item.page.isEmpty
                    && item.page.count <= 64 && item.params.count <= 12
                    && item.params.allSatisfy { !$0.key.isEmpty && $0.key.count <= 64 && $0.value.count <= 1024 }
            }.prefix(16).map { item in
                NavItem(title: item.title, icon: String(item.icon.prefix(32)), page: item.page,
                        params: item.params, actions: [])
            }
            return items.isEmpty ? nil : NavGroup(title: String(group.title.prefix(32)),
                                                  icon: String(group.icon.prefix(32)), items: Array(items))
        }
        parsedUI.navigation = Array(sanitizedNavigation)
        uiManifest = parsedUI

        let visible: Set<String>
        if pilot != nil {
            visible = normalized.intersection(Self.pilotCatalog)
        } else {
            visible = normalized.intersection(Cap.iosSupported)
        }
        capabilities = visible

        let shortDrama = raw.bool("short_drama") || raw.obj("extra")?.bool("short_drama") == true
        var stored = raw
        stored["ui"] = uiManifest.rawJSON()
        stored["_host_manifest_cache"] = Self.manifestCacheVersion
        stored["_host_manifest_sha256"] = fpSHA256(Data(script.utf8)).lowercased()
        if shortDrama { stored["short_drama"] = true }
        storedRaw = stored
        var manifest = SourceManifest.from(stored)
        manifest.capabilities = visible
        if pilot != nil {
            manifest = SourceManifest(
                id: id, name: name, version: raw.str("version"), protocolVersion: "2",
                description: raw.str("description"), icon: raw.str("icon"),
                capabilities: visible, auth: nil, endpoints: [:], theme: nil, raw: stored
            )
        }
        self.manifest = manifest

        var updated = record
        updated.name = name.isEmpty ? record.name : name
        updated.packageVersion = raw.str("version")
        if persist || probeMode {
            updated.manifestJson = jsonStringify(stored) ?? record.manifestJson
        }
        let changed = updated != record
        record = updated
        if changed && pilot == nil { onRecordChanged(updated) }
    }

    private func manifestCacheJson() -> String? {
        storedRaw.flatMap { jsonStringify($0) }
    }

    private static var invalidManifest: SourceError {
        SourceError("V2 manifest 无效或与宿主注册不符", kind: .parse)
    }

    private static var invalidResult: SourceError { SourceError("V2 结果结构无效", kind: .parse) }

    // MARK: - engine

    private func engineInstance() async throws -> V2ScriptEngine {
        lock.lock()
        if closed {
            lock.unlock()
            throw SourceError("本地源已停用，请切换源后重试", kind: .js)
        }
        if let engine {
            lock.unlock()
            return engine
        }
        let task: Task<V2ScriptEngine, Error>
        if let existing = engineTask {
            task = existing
        } else {
            let script = self.script
            let label = record.id
            let created = Task.detached(priority: .userInitiated) {
                try V2ScriptEngine(script: script, label: label)
            }
            engineTask = created
            task = created
        }
        lock.unlock()
        do {
            let fresh = try await task.value
            lock.lock()
            let isClosed = closed
            if !isClosed, engine == nil { engine = fresh }
            engineTask = nil
            let current = engine ?? fresh
            lock.unlock()
            if isClosed {
                fresh.close()
                throw SourceError("本地源已停用，请切换源后重试", kind: .js)
            }
            return current
        } catch {
            lock.lock()
            engineTask = nil
            lock.unlock()
            throw error
        }
    }

    func close() {
        lock.lock()
        closed = true
        let current = engine
        let pending = engineTask
        engine = nil
        engineTask = nil
        lock.unlock()
        pending?.cancel()
        current?.close()
        cacheLock.lock()
        detailCache.removeAll()
        episodeCache.removeAll()
        feedCache.removeAll()
        cacheLock.unlock()
    }

    private func checkOpen() throws {
        try Task.checkCancellation()
        lock.lock()
        let isClosed = closed
        lock.unlock()
        if isClosed { throw CancellationError() }
    }

    // MARK: - content operations

    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        let key = channel.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if key == "follow" || key == "关注" || key == "following" || key == "track" {
            if account.loggedIn && supports(Cap.follow) {
                let state = decodeFollowCursor(cursor)
                var fCursor = state.follow
                var rCursor = state.reserve
                var fDone = state.followDone
                var rDone = state.reserveDone || !supports(Cap.reservation)
                var followPage: ItemPage?
                var reservePage: ItemPage?
                var followError: Error?
                var reserveError: Error?
                let pageSize = max(1, limit)
                if !fDone {
                    do {
                        let page = try await follows(cursor: fCursor, limit: pageSize)
                        followPage = page
                        if page.next.isEmpty || page.next == fCursor { fDone = true } else { fCursor = page.next }
                    } catch is CancellationError {
                        throw CancellationError()
                    } catch {
                        followError = error
                    }
                }
                if !rDone {
                    do {
                        let page = try await reservationsByState(online: false, cursor: rCursor, limit: pageSize)
                        reservePage = page
                        if page.next.isEmpty || page.next == rCursor { rDone = true } else { rCursor = page.next }
                    } catch is CancellationError {
                        throw CancellationError()
                    } catch {
                        reserveError = error
                    }
                }
                var seen = Set<String>()
                let rows = ((followPage?.items ?? []) + (reservePage?.items ?? []))
                    .filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
                if rows.isEmpty, let error = followError ?? reserveError { throw error }
                let next = (fDone && rDone) ? "" : encodeFollowCursor(follow: fCursor, reserve: rCursor,
                                                                      followDone: fDone, reserveDone: rDone)
                let total = max((followPage?.total ?? 0) + (reservePage?.total ?? 0), rows.count)
                return ItemPage(items: rows, next: next, total: total)
            }
            guard let localLibrary else { return .empty }
            let followed = await localLibrary.followItems(record.id)
            let reserved = await localLibrary.reservationItems(record.id)
            var seen = Set<String>()
            let rows = (followed + reserved).filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
            return ItemPage(items: rows, next: "", total: rows.count)
        }
        let cacheKey = "\(key)|\(cursor.trimmingCharacters(in: .whitespaces))|\(limit)"
        if !refresh, let cached = cachedFeed(cacheKey) { return cached }
        let page = try await fetchFeed(channel: channel, cursor: cursor, limit: limit, refresh: refresh)
        rememberFeed(cacheKey, page)
        return page
    }

    private func fetchFeed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        try await operate(Cap.feed, args: [
            "channel": channel, "cursor": cursor, "limit": limit, "refresh": refresh,
        ]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func prefetchFeed(channel: String) async {
        guard supports(Cap.feed), !closed else { return }
        let key = channel.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if ["follow", "关注", "following", "track"].contains(key) { return }
        _ = try? await feed(channel: channel, cursor: "", limit: 12, refresh: false)
    }

    func hero() async throws -> [Item] {
        guard supports(Cap.hero) else { return [] }
        return try await operate(Cap.hero, args: [:]) { data in
            guard let rows = data["items"] as? [Any] else {
                throw SourceError("V2 hero requires an items array", kind: .parse)
            }
            return try objects(from: rows).map { try self.decodeItem($0) }
        }
    }

    func suggest(q: String) async throws -> SuggestResult {
        SuggestResult.from(try await operate(Cap.suggest, args: ["q": q]) { $0 })
    }

    func hotSearch() async throws -> HotSearchResult {
        HotSearchResult.from(try await operate(Cap.hotSearch, args: [:]) { $0 })
    }

    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage {
        try await operate(Cap.search, args: ["q": q, "cursor": cursor, "limit": limit]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func searchFiltered(q: String, cursor: String, limit: Int, filter: String) async throws -> ItemPage {
        if filter.isEmpty { return try await search(q: q, cursor: cursor, limit: limit, tabType: 0) }
        return try await operateAs(Cap.searchFilter, operation: "search", args: [
            "q": q, "cursor": cursor, "limit": limit, "filter": filter,
        ]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func person(userId: String) async throws -> PersonProfile {
        PersonProfile.from(try await operate(Cap.person, args: ["user_id": userId]) { $0 })
    }

    func personWorks(userId: String, cursor: String, limit: Int) async throws -> ItemPage {
        try await operate(Cap.personWorks, args: [
            "user_id": userId, "cursor": cursor, "limit": limit,
        ]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func detail(id: String) async throws -> Item {
        if let cached = cachedDetail(id) { return cached }
        let value = try await operate(Cap.detail, args: ["item_id": id]) { data in
            try self.decodeItem(data)
        }
        cacheDetail(id, value)
        return value
    }

    func episodes(id: String, cursor: String) async throws -> EpisodePage {
        let cacheKey = "\(id)|\(cursor)"
        if let cached = cachedEpisodes(cacheKey) { return cached }
        let page = try await operate(Cap.episodes, args: ["item_id": id, "cursor": cursor]) { data in
            // V2 page operations return their rows under `items` (matching the
            // Android host and all shipped scripts); accept `episodes` too for
            // older manifests.
            guard let rows = (data["items"] as? [Any]) ?? (data["episodes"] as? [Any]) else {
                throw SourceError("V2 episodes requires an items array", kind: .parse)
            }
            var episodes: [Episode] = []
            for row in objects(from: rows) {
                var entry = row
                let fieldId = entry.str("id").isEmpty ? entry.str("episode_id") : entry.str("id")
                guard !fieldId.isEmpty else { continue }
                entry["id"] = fieldId
                episodes.append(Episode.from(entry))
            }
            return EpisodePage(episodes: episodes, next: try Self.nextCursor(data, after: cursor))
        }
        cacheEpisodes(cacheKey, page)
        return page
    }

    func play(request: PlayRequest) async throws -> MediaPlan {
        if request.transcode {
            throw SourceError("V2 does not support transcoding", code: 501, kind: .unsupported)
        }
        guard !request.itemId.isEmpty, !request.episodeId.isEmpty, request.maxHeight >= 0 else {
            throw SourceError("Invalid V2 play arguments", kind: .parse)
        }
        if pilot != nil && fixtureOrigin != nil {
            throw SourceError.unsupported(Cap.play)
        }
        guard supports(Cap.play) else { throw SourceError.unsupported(Cap.play) }
        var args: JSONObject = [
            "item_id": request.itemId, "episode_id": request.episodeId,
            "quality": request.quality, "max_height": request.maxHeight,
            "prewarm": request.prewarm, "skip_warm": request.skipWarm, "preview": request.preview,
        ]
        if !request.contentType.isEmpty { args["content_type"] = request.contentType }
        var captured: [String: String] = [:]
        let data = try await runOperation("play", args: args, authOverride: nil, onRequest: { req in
            for (name, value) in req.headers {
                let canonical: String
                switch name.lowercased() {
                // API `Accept: application/json` headers must never leak onto
                // media/CDN requests: besides being wrong for HLS/MP4, any
                // non-empty media header switches AVPlayer to the Swift
                // resource-loader proxy and slows every segment down. Only
                // origin/referer/UA hints are safe to carry when the manifest
                // did not declare explicit media_headers.
                case "user-agent": canonical = "User-Agent"
                case "referer": canonical = "Referer"
                case "origin": canonical = "Origin"
                default: continue
                }
                if !value.isEmpty, value.count <= 2048,
                   value.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value <= 0x7e }) {
                    captured[canonical] = value
                }
            }
        })
        return try Self.decodeDirectPlay(
            data, sourceId: sourceId, recordId: record.id, request: request, policy: policy,
            mediaHeaders: mediaHeaders.isEmpty ? captured : mediaHeaders
        )
    }

    /// Only used by the offline direct-fixture host checks.
    func resolveDirectFixturePlan(_ request: PlayRequest, now: Date? = nil) async throws -> MediaPlan {
        guard let origin = fixtureOrigin, !request.transcode else {
            throw SourceError.unsupported(Cap.play)
        }
        try Self.validateID(request.itemId)
        try Self.validateID(request.episodeId)
        guard request.quality.utf8.count <= 64, (0...4320).contains(request.maxHeight) else {
            throw SourceError("V2 播放参数无效", code: 400)
        }
        let data = try await run(Cap.play, args: [
            "item_id": request.itemId, "episode_id": request.episodeId, "quality": request.quality,
            "max_height": request.maxHeight, "prewarm": request.prewarm,
            "skip_warm": request.skipWarm, "preview": request.preview,
        ])
        return try Self.makeFixturePlan(data, request: request, sourceID: record.id,
                                        origin: origin, now: now ?? Date())
    }

    func rank(type: String, sub: String, panel: String, time: String, filter: String,
              cursor: String, limit: Int) async throws -> ItemPage {
        try await operate(Cap.rank, args: [
            "type": type, "sub": sub, "panel": panel, "time": time,
            "filter": filter, "cursor": cursor, "limit": limit,
        ]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func rankMeta(type: String, sub: String) async throws -> RankMeta {
        RankMeta.from(try await operate(Cap.rankMeta, args: ["type": type, "sub": sub]) { $0 })
    }

    func newItems(gender: String, cursor: String, limit: Int) async throws -> ItemPage {
        try await operate(Cap.new, args: ["gender": gender, "cursor": cursor, "limit": limit]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func category(params: [String: String], cursor: String, limit: Int) async throws -> ItemPage {
        try await operate(Cap.category, args: [
            "params": params, "tag": params["tag"] ?? "", "cursor": cursor, "limit": limit,
        ]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func categoryMeta(tag: String) async throws -> [FilterGroup] {
        try await categoryMeta(tag: tag, params: [:])
    }

    func categoryMeta(tag: String, params: [String: String]) async throws -> [FilterGroup] {
        try await operate(Cap.categoryMeta, args: ["tag": tag, "params": params]) { data in
            guard let rows = data["groups"] as? [Any] else {
                throw SourceError("V2 category meta requires groups", kind: .parse)
            }
            return objects(from: rows).map(FilterGroup.from)
        }
    }

    func calendar(date: String, cursor: String) async throws -> CalendarResult {
        CalendarResult.from(try await operate(Cap.calendar, args: ["date": date, "cursor": cursor]) { $0 })
    }

    func album(itemId: String, albumId: String) async throws -> ItemPage {
        try await operate(Cap.album, args: ["item_id": itemId, "album_id": albumId]) { data in
            try Self.itemPage(data, cursor: "", convert: self.decodeItem)
        }
    }

    func related(itemId: String) async throws -> ItemPage {
        try await operate(Cap.related, args: ["item_id": itemId]) { data in
            try Self.itemPage(data, cursor: "", convert: self.decodeItem)
        }
    }

    func relatedWorks(item: Item) async throws -> RelatedWorks? {
        guard supports(Cap.relatedWorks) else { return nil }
        var args: JSONObject = [
            "item_id": item.id, "title": item.title, "cover": item.cover,
            "description": item.description, "episode_count": item.episodeCount,
            "tags": item.tags,
        ]
        if let extra = item.extra {
            args["extra"] = extra
        }
        return try await operate(Cap.relatedWorks, args: args) { data in
            RelatedWorks.from(data)
        }
    }

    func stats(ids: [String], vid: String) async throws -> [String: ItemStats] {
        guard !ids.isEmpty else { return [:] }
        let data = try await operate(Cap.stats, args: [
            "ids": Array(ids.prefix(4)), "vid": vid,
        ]) { $0 }
        guard let stats = data.obj("stats") else { return [:] }
        var out: [String: ItemStats] = [:]
        for (key, value) in stats {
            if let row = value as? JSONObject, let parsed = ItemStats.from(row) { out[key] = parsed }
        }
        return out
    }

    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int) async throws -> DanmakuPage {
        try await danmaku(itemId: itemId, episodeId: episodeId, durationSec: durationSec,
                          offsetSec: offsetSec, cursor: "")
    }

    func danmaku(itemId: String, episodeId: String, durationSec: Int, offsetSec: Int,
                 cursor: String) async throws -> DanmakuPage {
        DanmakuPage.from(try await operate(Cap.danmaku, args: [
            "item_id": itemId, "episode_id": episodeId,
            "duration_sec": durationSec, "offset_sec": offsetSec, "cursor": cursor,
        ]) { $0 })
    }

    func comments(itemId: String, episodeId: String, kind: String, cursor: String, limit: Int) async throws -> CommentPage {
        CommentPage.from(try await operate(Cap.comments, args: [
            "item_id": itemId, "episode_id": episodeId, "kind": kind,
            "cursor": cursor, "limit": limit,
        ]) { $0 })
    }

    func replies(itemId: String, commentId: String, episodeId: String, kind: String,
                 cursor: String, limit: Int) async throws -> CommentPage {
        CommentPage.from(try await operate(Cap.commentsReply, args: [
            "item_id": itemId, "episode_id": episodeId, "kind": kind,
            "comment_id": commentId, "cursor": cursor, "limit": limit,
        ]) { $0 })
    }

    func addComment(itemId: String, episodeId: String, kind: String, text: String, offsetSec: Int) async throws -> String {
        try await operateAs(Cap.comments, operation: "comment_add", args: [
            "item_id": itemId, "episode_id": episodeId, "kind": kind,
            "text": text, "offset_sec": offsetSec,
        ]) { $0.str("id") }
    }

    func replyComment(itemId: String, commentId: String, episodeId: String, kind: String, text: String) async throws -> String {
        try await operateAs(Cap.commentsReply, operation: "comment_reply", args: [
            "item_id": itemId, "episode_id": episodeId, "comment_id": commentId,
            "kind": kind, "text": text,
        ]) { $0.str("id") }
    }

    func deleteComment(commentId: String, kind: String) async throws {
        _ = try await operateAs(Cap.commentsDelete, operation: "comment_delete", args: [
            "comment_id": commentId, "kind": kind,
        ]) { _ in Void() }
    }

    func likeComment(commentId: String, liked: Bool, kind: String, itemId: String, episodeId: String) async throws {
        _ = try await operateAs(Cap.commentsLike, operation: "comment_like", args: [
            "comment_id": commentId, "liked": liked, "kind": kind,
            "item_id": itemId, "episode_id": episodeId,
        ]) { _ in Void() }
    }

    func emoticons() async throws -> [Emoticon] {
        try await operateAs(Cap.emoticons, operation: "emoticons", args: [
            "search_type": 2, "count": 50, "offset": 0,
        ]) { data in
            guard let rows = data["items"] as? [Any] else { return [] }
            return objects(from: rows).map(Emoticon.from)
        }
    }

    func emojis() async throws -> [String: String] {
        cacheLock.lock()
        let cached = emojiCache
        cacheLock.unlock()
        if let cached { return cached }
        let data = try await operateAs(Cap.emojis, operation: "emojis", args: [:]) { $0 }
        var out: [String: String] = [:]
        if let map = data.obj("map") {
            for (key, value) in map {
                guard out.count < 512, key.count >= 3, key.count <= 16,
                      key.hasPrefix("["), key.hasSuffix("]"),
                      let url = value as? String else { continue }
                let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.hasPrefix("https://") { out[key] = trimmed }
            }
        }
        if !out.isEmpty {
            cacheLock.lock()
            emojiCache = out
            cacheLock.unlock()
        }
        return out
    }

    func reportComment(commentId: String, kind: String, reasonId: String, reason: String) async throws {
        _ = try await operateAs(Cap.report, operation: "report_comment", args: [
            "comment_id": commentId, "kind": kind, "reason_id": reasonId, "reason": reason,
        ]) { _ in Void() }
    }

    func uploadCommentPicture(filename: String, base64: String) async throws -> String {
        try await operateAs(Cap.uploadPicture, operation: "upload_picture", args: [
            "filename": filename, "data_base64": base64,
        ]) { $0.str("url") }
    }

    func shareLink(itemId: String, episodeId: String) async throws -> String {
        let data = try await operateAs(Cap.share, operation: "share", args: [
            "item_id": itemId, "episode_id": episodeId,
        ]) { $0 }
        let link = data.str("link").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !link.isEmpty else { throw SourceError("V2 share response is missing link", kind: .parse) }
        return link
    }

    func saveProgress(itemId: String, episodeId: String, episodeIndex: Int,
                      positionSec: Int64, durationSec: Int64) async {
        guard account.loggedIn, !itemId.isEmpty, !episodeId.isEmpty, supports(Cap.progress) else { return }
        _ = try? await operate(Cap.progress, args: [
            "item_id": itemId, "episode_id": episodeId,
            "episode_index": max(0, episodeIndex), "position_sec": max(0, positionSec),
            "duration_sec": max(0, durationSec),
        ]) { _ in Void() }
    }

    func uiPage(args: JSONObject) async throws -> JSONObject {
        try await operate(Cap.uiPage, args: args) { $0 }
    }

    // MARK: - library writes / account

    func setLike(itemId: String, liked: Bool, episodeId: String) async throws {
        var args: JSONObject = ["item_id": itemId, "liked": liked]
        if !episodeId.isEmpty { args["episode_id"] = episodeId }
        _ = try await operate(Cap.like, args: args) { _ in Void() }
        clearCaches()
    }

    func setFavorite(itemId: String, favorite: Bool) async throws {
        _ = try await operate(Cap.favorite, args: ["item_id": itemId, "favorite": favorite]) { _ in Void() }
        clearCaches()
    }

    func setFollow(itemId: String, followed: Bool) async throws {
        _ = try await operate(Cap.follow, args: ["item_id": itemId, "followed": followed]) { _ in Void() }
        clearCaches()
    }

    func setReservation(itemId: String, reserve: Bool) async throws {
        _ = try await operateAs(Cap.reservation, operation: "reserve", args: [
            "item_id": itemId, "reserve": reserve,
        ]) { _ in Void() }
        clearCaches()
    }

    func deleteReservations(itemIds: [String], online: Bool) async throws {
        _ = try await operateAs(Cap.reservation, operation: "reserve_delete", args: [
            "item_ids": itemIds, "online": online,
        ]) { _ in Void() }
        clearCaches()
    }

    func favorites(cursor: String, limit: Int) async throws -> ItemPage {
        try await operateAs(Cap.favorite, operation: "favorites", args: [
            "cursor": cursor, "limit": limit,
        ]) { data in try Self.itemPage(data, cursor: cursor, convert: self.decodeItem) }
    }

    func history(cursor: String, limit: Int) async throws -> ItemPage {
        try await operate(Cap.history, args: ["cursor": cursor, "limit": limit]) { data in
            try Self.itemPage(data, cursor: cursor, convert: self.decodeItem)
        }
    }

    func likes(cursor: String, limit: Int) async throws -> ItemPage {
        try await operateAs(Cap.like, operation: "likes", args: [
            "cursor": cursor, "limit": limit,
        ]) { data in try Self.itemPage(data, cursor: cursor, convert: self.decodeItem) }
    }

    func follows(cursor: String, limit: Int) async throws -> ItemPage {
        try await operateAs(Cap.follow, operation: "follows", args: [
            "cursor": cursor, "limit": limit,
        ]) { data in try Self.itemPage(data, cursor: cursor, convert: self.decodeItem) }
    }

    func reservations(cursor: String, limit: Int) async throws -> ItemPage {
        if cursor.hasPrefix("o:") {
            let inner = String(cursor.dropFirst(2))
            let page = try await operateAs(Cap.reservation, operation: "reservations", args: [
                "cursor": inner, "limit": limit, "online": true,
            ]) { data in try Self.itemPage(data, cursor: inner, convert: self.decodeItem) }
            return ItemPage(items: page.items, next: page.next.isEmpty ? "" : "o:" + page.next, total: page.total)
        }
        let first = try await operateAs(Cap.reservation, operation: "reservations", args: [
            "cursor": cursor, "limit": limit,
        ]) { data in try Self.itemPage(data, cursor: cursor, convert: self.decodeItem) }
        guard first.next.hasPrefix("o:") else { return first }
        let onlineCursor = String(first.next.dropFirst(2))
        let online = try await operateAs(Cap.reservation, operation: "reservations", args: [
            "cursor": onlineCursor, "limit": limit, "online": true,
        ]) { data in try Self.itemPage(data, cursor: onlineCursor, convert: self.decodeItem) }
        var seen = Set<String>()
        return ItemPage(
            items: (first.items + online.items).filter { seen.insert($0.id).inserted },
            next: online.next.isEmpty ? "" : "o:" + online.next,
            total: first.total + online.total
        )
    }

    func reservationsByState(online: Bool, cursor: String, limit: Int) async throws -> ItemPage {
        try await operateAs(Cap.reservation, operation: "reservations", args: [
            "cursor": cursor, "limit": limit, "online": online,
        ]) { data in try Self.itemPage(data, cursor: cursor, convert: self.decodeItem) }
    }

    func sendDanmaku(itemId: String, episodeId: String, text: String, offsetSec: Int) async throws -> String {
        try await operateAs(Cap.danmakuSend, operation: "danmaku_send", args: [
            "item_id": itemId, "episode_id": episodeId, "text": text, "offset_sec": offsetSec,
        ]) { $0.str("id") }
    }

    func loginQr() async throws -> LoginQr {
        try await authOperate("auth_qr_create", args: [:]) { LoginQr.from($0) }
    }

    func loginQrStatus(token: String) async throws -> LoginStatus {
        let data = try await authOperate("auth_qr_poll", args: ["token": token]) { $0 }
        let status = data.str("status")
        let description = data.str("description")
        if status == "confirmed", let auth = data.obj("auth") {
            do {
                let user = try await finishLoginAuth(auth, hint: data.obj("user"))
                return LoginStatus(status: "confirmed",
                                   description: description.isEmpty ? "登录成功" : description,
                                   loggedIn: true, user: user)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                return LoginStatus(status: "failed",
                                   description: (error as? SourceError)?.message ?? "登录失败",
                                   loggedIn: false, user: nil)
            }
        }
        return LoginStatus(status: status, description: description, loggedIn: false, user: nil)
    }

    func accountInfo() async throws -> AccountUser {
        guard supports(Cap.auth) else { return account }
        guard let saved = authStore.auth(sourceId: sourceId) else {
            account = .guest
            return .guest
        }
        do {
            let user = try await verifyAuth(saved)
            if user.loggedIn {
                authStore.saveUser(sourceId: sourceId, user: user)
                account = user
                return user
            }
            authStore.clearAuth(sourceId: sourceId)
            authStore.clearUser(sourceId: sourceId)
            account = .guest
            return .guest
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            return account
        }
    }

    func logout() async throws {
        authStore.clearAuth(sourceId: sourceId)
        authStore.clearUser(sourceId: sourceId)
        if !echDomains.isEmpty { V2EchClient.shared.clearCookies(hosts: echDomains) }
        account = .guest
        clearCaches()
    }

    var supportsBrowserSms: Bool {
        guard supports(Cap.auth) else { return false }
        let methods = manifest?.auth?.methods ?? []
        if methods.isEmpty { return true }
        return methods.contains { method in
            let value = method.lowercased()
            return value == "browser" || value == "browser_sms" || value == "sms_browser"
                || value == "sms" || value == "sms_login" || value == "mobile" || value == "sms_code"
        }
    }

    func createBrowserSmsSession() async throws -> BrowserSmsSession {
        try await authOperate("auth_browser_create", args: [:]) { try BrowserSmsSession($0) }
    }

    func browserSmsStatus(sessionId: String) async throws -> BrowserSmsStatus {
        let data = try await authOperate("auth_browser_poll", args: ["session_id": sessionId]) { $0 }
        let status = data.str("status")
        let description = data.str("description")
        if status == "confirmed", let auth = data.obj("auth") {
            do {
                let user = try await finishLoginAuth(auth, hint: data.obj("user"))
                let payload: JSONObject = [
                    "status": "confirmed", "description": description.isEmpty ? "登录成功" : description,
                    "logged_in": true,
                    "user": ["logged_in": true, "user_id": user.userId,
                             "user_name": user.userName, "avatar": user.avatar],
                ]
                return BrowserSmsStatus(payload)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                return BrowserSmsStatus([
                    "status": "failed", "description": (error as? SourceError)?.message ?? "登录失败",
                    "logged_in": false,
                ])
            }
        }
        var payload: JSONObject = ["status": status, "description": description, "logged_in": false]
        if let user = data.obj("user") {
            payload["user"] = ["user_id": user.str("user_id"),
                               "user_name": user.str("user_name"), "avatar": user.str("avatar")]
        }
        return BrowserSmsStatus(payload)
    }

    func browserSmsAccount() async throws -> AccountUser {
        try await accountInfo()
    }

    func login(method: String, fields: [String: String]) async throws -> AccountUser {
        let data = try await authOperate("login", args: ["method": method, "fields": fields]) { $0 }
        if let auth = data.obj("auth") {
            return try await finishLoginAuth(auth, hint: data.obj("user"))
        }
        return AccountUser.from(data)
    }

    private func authOperate<T>(_ operation: String, args: JSONObject,
                                decode: (JSONObject) throws -> T) async throws -> T {
        guard supports(Cap.auth) else { throw SourceError.unsupported("auth") }
        let data = try await runOperation(operation, args: args, authOverride: nil, onRequest: nil)
        return try decode(data)
    }

    private func verifyAuth(_ auth: JSONObject) async throws -> AccountUser {
        let data = try await runOperation("account", args: [:], authOverride: auth, onRequest: nil)
        return AccountUser.from(data)
    }

    private func finishLoginAuth(_ auth: JSONObject, hint: JSONObject?) async throws -> AccountUser {
        var explicitInvalid = false
        var lastError: String?
        for attempt in 0..<3 {
            do {
                let user = try await verifyAuth(auth)
                if user.loggedIn {
                    authStore.saveAuth(sourceId: sourceId, value: auth)
                    authStore.saveUser(sourceId: sourceId, user: user)
                    account = user
                    clearCaches()
                    return user
                }
                explicitInvalid = true
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = (error as? SourceError)?.message ?? error.localizedDescription
            }
            if attempt < 2 {
                try? await Task.sleep(nanoseconds: UInt64(350 * (attempt + 1)) * 1_000_000)
            }
        }
        if explicitInvalid {
            throw SourceError("登录态未通过校验，请重试", kind: .business)
        }
        if !auth.str("cookie").isEmpty || !auth.str("token").isEmpty {
            let hintUser = hint.map { AccountUser.from($0) }
            let saved: AccountUser
            if let hintUser, hintUser.loggedIn {
                saved = hintUser
            } else {
                saved = AccountUser(loggedIn: true, userId: auth.str("user_id"),
                                    userName: auth.str("user_name"), avatar: auth.str("avatar"))
            }
            authStore.saveAuth(sourceId: sourceId, value: auth)
            authStore.saveUser(sourceId: sourceId, user: saved)
            account = saved
            clearCaches()
            return saved
        }
        throw SourceError(lastError ?? "登录失败", kind: .business)
    }

    // MARK: - operation engine

    private func operate<T>(_ operation: String, args: JSONObject,
                            decode: (JSONObject) throws -> T) async throws -> T {
        try await operateAs(operation, operation: operation, args: args, decode: decode)
    }

    private func operateAs<T>(_ capability: String, operation: String, args: JSONObject,
                              decode: (JSONObject) throws -> T) async throws -> T {
        if capability == Cap.play && fixtureOrigin != nil && declaredCapabilities.contains(Cap.play) {
            // internal fixture play
        } else {
            guard supports(capability) else {
                throw SourceError("V2 operation is unavailable: \(operation)", kind: .unsupported)
            }
        }
        let data = try await runOperation(operation, args: args, authOverride: nil, onRequest: nil)
        return try decode(data)
    }

    private func runOperation(_ operation: String, args: JSONObject,
                              authOverride: JSONObject?,
                              onRequest: ((V2HTTPRequest) -> Void)?) async throws -> JSONObject {
        try checkOpen()
        let engine = try await engineInstance()
        let isPilot = pilot != nil
        let total: TimeInterval = isPilot ? 8 : (echDomains.isEmpty ? limits.totalSeconds : max(limits.totalSeconds, 300))
        let deadline = DispatchTime.now() + .seconds(Int(total))
        var startArgs = args
        if !isPilot {
            cacheLock.lock()
            let device = cachedDevice
            let deviceText = cachedDeviceText
            cacheLock.unlock()
            if let device, !deviceText.isEmpty {
                startArgs["__device"] = device
            }
            if operation != "play" {
                let isAuthOp = operation.hasPrefix("auth_") || operation == "login"
                if let authOverride {
                    if !authOverride.isEmpty { startArgs["__auth"] = authOverride }
                } else if !isAuthOp, let saved = authStore.auth(sourceId: sourceId), !saved.isEmpty {
                    startArgs["__auth"] = saved
                }
                startArgs["__parallel"] = true
                if operation == "danmaku" { startArgs["__danmaku_cursor"] = true }
                if operation == "feed" || operation == "hero" { startArgs["__feed_fast"] = true }
            }
        }
        var step = try await engine.start(operation, args: startArgs, deadline: deadline)
        rememberDevice(step)
        var requests = 0
        var requestBytes = limits.requestBytes
        var responseBytes = limits.responseBytes
        let maxRequests = isPilot ? 4 : limits.maxRequests

        while true {
            try checkOpen()
            let now = DispatchTime.now()
            guard now < deadline else {
                throw SourceError("V2 operation deadline exceeded", kind: .timeout)
            }
            switch step["type"] as? String {
            case "result":
                guard let data = step["data"] as? JSONObject else {
                    throw SourceError("V2 result must contain a data object", kind: .parse)
                }
                return data
            case "error":
                throw Self.scriptError(step)
            case "http":
                guard requests + 1 <= maxRequests else {
                    throw SourceError("V2 request count budget exceeded", kind: .http)
                }
                guard let rawRequest = step["request"] as? JSONObject,
                      let state = step["state"] as? JSONObject else {
                    throw SourceError("V2 step is missing HTTP request", kind: .parse)
                }
                let (validated, used) = try policy.validate(rawRequest, remainingBytes: requestBytes)
                requestBytes -= used
                requests += 1
                let request = withEch(validated)
                onRequest?(request)
                let remaining = Self.remainingSeconds(deadline)
                guard remaining > 0 else {
                    throw SourceError("V2 operation deadline exceeded", kind: .timeout)
                }
                let response = try await executeRequest(request, remaining: remaining,
                                                        maxResponseBytes: responseBytes)
                let bodyBytes = response.bodyBase64.map { ($0.utf8.count * 3) / 4 } ?? response.body.utf8.count
                guard bodyBytes <= responseBytes else {
                    throw SourceError("V2 response byte budget exceeded", kind: .parse)
                }
                responseBytes -= bodyBytes
                step = try await engine.resume(state, response: response, deadline: deadline)
                rememberDevice(step)
            case "parallel":
                guard let rawRequests = step["requests"] as? [Any],
                      let state = step["state"] as? JSONObject else {
                    throw SourceError("V2 parallel step is missing requests", kind: .parse)
                }
                let count = rawRequests.count
                guard (1...8).contains(count) else {
                    throw SourceError("V2 parallel request count is out of range", kind: .parse)
                }
                guard requests + count <= maxRequests else {
                    throw SourceError("V2 request count budget exceeded", kind: .parse)
                }
                requests += count
                var prepared: [V2HTTPRequest] = []
                for raw in rawRequests {
                    guard let object = raw as? JSONObject else {
                        throw SourceError("V2 parallel step has an invalid request", kind: .parse)
                    }
                    let (validated, used) = try policy.validate(object, remainingBytes: requestBytes)
                    requestBytes -= used
                    let request = withEch(validated)
                    onRequest?(request)
                    prepared.append(request)
                }
                let remaining = Self.remainingSeconds(deadline)
                guard remaining > 0 else {
                    throw SourceError("V2 operation deadline exceeded", kind: .timeout)
                }
                let perResponse = max(1, responseBytes / count)
                let deadlineEpoch = Date().addingTimeInterval(remaining)
                let responses: [V2HTTPResponse] = await withTaskGroup(of: (Int, V2HTTPResponse).self) { group in
                    for (index, request) in prepared.enumerated() {
                        group.addTask {
                            do {
                                let response = try await self.executeRequest(
                                    request, remaining: remaining, maxResponseBytes: perResponse
                                )
                                return (index, response)
                            } catch {
                                if Date() >= deadlineEpoch {
                                    return (index, V2HTTPResponse(status: -1, body: ""))
                                }
                                return (index, V2HTTPResponse(status: 0, body: ""))
                            }
                        }
                    }
                    var collected = [V2HTTPResponse?](repeating: nil, count: prepared.count)
                    for await (index, response) in group {
                        if index >= 0 && index < collected.count { collected[index] = response }
                    }
                    return collected.map { $0 ?? V2HTTPResponse(status: 0, body: "") }
                }
                if responses.contains(where: { $0.status == -1 }) {
                    throw SourceError("V2 operation deadline exceeded", kind: .timeout)
                }
                var consumed = 0
                for response in responses {
                    let bodyBytes = response.bodyBase64.map { ($0.utf8.count * 3) / 4 } ?? response.body.utf8.count
                    guard bodyBytes <= perResponse, consumed + bodyBytes <= responseBytes else {
                        throw SourceError("V2 response byte budget exceeded", kind: .parse)
                    }
                    consumed += bodyBytes
                }
                responseBytes -= consumed
                step = try await engine.resumeParallel(state, responses: responses, deadline: deadline)
                rememberDevice(step)
            default:
                throw SourceError("Unknown V2 step type", kind: .parse)
            }
        }
    }

    private func withEch(_ request: V2HTTPRequest) -> V2HTTPRequest {
        guard !echDomains.isEmpty, let host = request.url.host?.lowercased() else { return request }
        let enabled = echDomains.contains { domain in
            host == domain || host.hasSuffix("." + domain)
        }
        guard enabled else { return request }
        var copy = request
        copy.ech = true
        copy.echFallback = echFallback
        return copy
    }

    private func executeRequest(_ request: V2HTTPRequest, remaining: TimeInterval,
                                maxResponseBytes: Int) async throws -> V2HTTPResponse {
        if fixtureTransport != nil || pilot != nil {
            let originSet: Set<LocalJsV2Origin>
            let sender: LocalJsV2Transport
            if let fixtureOrigin, let fixtureTransport {
                originSet = [fixtureOrigin]
                sender = fixtureTransport
            } else if let pilot {
                originSet = pilot.origins
                sender = pilot.transport
            } else {
                throw SourceError("V2 fixture transport is missing", kind: .parse)
            }
            let bodyText = request.body.flatMap { String(data: $0, encoding: .utf8) }
            var object: JSONObject = [
                "method": request.method, "url": request.url.absoluteString,
                "headers": request.headers,
            ]
            if let bodyText { object["body"] = bodyText }
            let oldRequest = try LocalJsV2HTTPRequest(object, origins: originSet)
            let response = try await sender.send(oldRequest, min(remaining, 4))
            try response.validate()
            try Self.requireV2ResponseStatus(response.status)
            return V2HTTPResponse(status: response.status, body: response.body)
        }
        let response = try await transport.send(request, timeout: remaining,
                                                maxResponseBytes: maxResponseBytes)
        if request.followRedirects {
            try Self.requireV2ResponseStatus(response.status)
        } else if !(100...599).contains(response.status) {
            throw SourceError("Invalid V2 HTTP status", kind: .parse)
        }
        return response
    }

    private func run(_ operation: String, args: JSONObject) async throws -> JSONObject {
        try await runOperation(operation, args: args, authOverride: nil, onRequest: nil)
    }

    private func rememberDevice(_ step: JSONObject) {
        guard let device = step.obj("state")?.obj("d"),
              let id = device["DeviceID"] as? String,
              let install = device["InstallID"] as? String,
              !id.isEmpty, !install.isEmpty, id != "0", install != "0" else { return }
        let keys = [
            "DeviceID", "InstallID", "DeviceToken", "KlinkEGDI", "TTReq", "CDID", "OpenUDID",
            "ClientUDID", "OAID", "ReqID", "Channel", "DeviceBrand", "DeviceModel", "DeviceType",
            "OSVersion", "OSAPI", "Resolution", "DisplayRes", "DPI", "Build", "StoreRegion", "StoreRegionSrc",
        ]
        var next: JSONObject = [:]
        for key in keys {
            if let value = device[key], !(value is NSNull) {
                next[key] = fpClamped(jsonString(value), 2048)
            }
        }
        let nextText = jsonStringify(next) ?? ""
        cacheLock.lock()
        let changed = cachedDeviceText != nextText
        cachedDevice = next
        cachedDeviceText = nextText
        cacheLock.unlock()
        if changed { authStore.saveDevice(sourceId: sourceId, value: next) }
    }

    private static func remainingSeconds(_ deadline: DispatchTime) -> TimeInterval {
        let now = DispatchTime.now().uptimeNanoseconds
        let target = deadline.uptimeNanoseconds
        guard target > now else { return 0 }
        return Double(target - now) / 1_000_000_000
    }

    private static func scriptError(_ step: JSONObject) -> SourceError {
        let rawCode = (step["code"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let rawMessage = (step["message"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let code = rawCode.isEmpty ? "error" : String(rawCode.prefix(64))
        let message = rawMessage.isEmpty
            ? "源操作失败" + (code == "error" ? "" : "（\(code)）")
            : String(rawMessage.prefix(512))
        let kind: SourceErrorKind = code == "unsupported" ? .unsupported : .business
        var numeric = 0
        switch code {
        case "unauthorized", "auth": numeric = 401
        case "bad_request": numeric = 400
        case "not_found": numeric = 404
        case "unsupported": numeric = 501
        default: numeric = 0
        }
        return SourceError(message, code: numeric, kind: kind)
    }

    private static func requireV2ResponseStatus(_ status: Int) throws {
        if (300...399).contains(status) {
            throw SourceError("V2 redirects are forbidden", kind: .http)
        }
        guard (100...599).contains(status) else {
            throw SourceError("Invalid V2 HTTP status", kind: .parse)
        }
    }

    // MARK: - result decoding

    private func decodeItem(_ row: JSONObject) throws -> Item {
        if pilot != nil {
            return try Self.pilotItem(row, sourceId: record.id)
        }
        let id = row.str("id").isEmpty ? row.str("item_id") : row.str("id")
        guard !id.isEmpty else { throw SourceError("Missing V2 catalog ID", kind: .parse) }
        var value = row
        value["id"] = id
        return Item.from(value)
    }

    private static func pilotItem(_ row: JSONObject, sourceId: String) throws -> Item {
        let id = (row["id"] ?? row["item_id"]) as? String ?? ""
        guard !id.isEmpty, id.utf8.count <= 512,
              let title = row["title"] as? String, !title.isEmpty,
              row["source"] == nil || row["source"] as? String == sourceId else {
            throw invalidResult
        }
        let count = integer(row["episode_count"]).flatMap(Int.init(exactly:)) ?? 0
        return Item(id: id, title: title, cover: "", description: row["description"] as? String ?? "",
                    type: row["type"] as? String ?? "", updatedAt: "",
                    episodeCount: min(1_000_000, max(0, count)), badges: [], tags: [], extra: nil)
    }

    private static func itemPage(_ data: JSONObject, cursor: String,
                                 convert: (JSONObject) throws -> Item) throws -> ItemPage {
        guard let rows = data["items"] as? [Any] else {
            throw SourceError("V2 page requires an items array", kind: .parse)
        }
        let items = try objects(from: rows).map(convert)
        return ItemPage(items: Array(items.prefix(500)),
                        next: try nextCursor(data, after: cursor),
                        total: data.int("total"))
    }

    private static func rows(_ data: JSONObject, limit: Int) throws -> [JSONObject] {
        guard let rows = data["items"] as? [JSONObject], rows.count <= limit else { throw invalidResult }
        return rows
    }

    private static func nextCursor(_ data: JSONObject, after cursor: String) throws -> String {
        let more: Bool
        if let flag = boolean(data["has_more"]) {
            more = flag
        } else if let number = integer(data["has_more"]) {
            more = number != 0
        } else {
            // Missing has_more: let a valid next_cursor decide below instead
            // of failing or truncating legacy pages.
            more = true
        }
        if !more { return "" }
        guard let next = (data["next_cursor"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines),
              !next.isEmpty, next.utf8.count <= 1024 else {
            return ""
        }
        // Some upstreams repeat the same continuation token at the end of a
        // list; stop pagination instead of failing the whole page.
        return next == cursor ? "" : next
    }

    private static func identifier(_ row: JSONObject, alias: String) throws -> String {
        let id = (row["id"] ?? row[alias]) as? String ?? ""
        guard !id.isEmpty, id.utf8.count <= 512,
              row[alias] == nil || row[alias] as? String == id else { throw invalidResult }
        return id
    }

    private static func validateID(_ id: String) throws {
        guard !id.isEmpty, id.utf8.count <= 512 else { throw SourceError("V2 标识符无效", code: 400) }
    }

    private static func boolean(_ value: Any?) -> Bool? {
        guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return nil }
        return number.boolValue
    }

    private static func integer(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return Int64(number.stringValue) ?? Int64(exactly: number.doubleValue)
    }

    private static func exactInteger(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        let double = number.doubleValue
        let integer = number.int64Value
        guard double.isFinite, abs(double) <= 9_007_199_254_740_991,
              Double(integer) == double else { return nil }
        return integer
    }

    private static func decodeV2Decryption(_ json: JSONObject?) throws -> DecryptionSpec {
        guard let json else {
            throw SourceError("V2 requires an explicit decryption plan", code: 501, kind: .unsupported)
        }
        let fields = Set(json.keys)
        let clearFields: Set<String> = ["location", "scheme", "required"]
        if fields == clearFields, boolean(json["required"]) == false,
           json.str("location") == "none", json.str("scheme") == "none" {
            return DecryptionSpec(required: false, algorithm: "none", location: "none",
                                  handler: "", keyHex: "", ivSize: 0, params: [:])
        }
        let clientFields: Set<String> = ["location", "scheme", "algorithm", "required",
                                         "key_hex", "iv_size", "kid_hex"]
        if fields.isSubset(of: clientFields),
           boolean(json["required"]) == true,
           json.str("location") == "client", json.str("scheme") == "cenc-ctr",
           json.str("algorithm") == "cenc-aes-ctr", exactInteger(json["iv_size"]) == 8 {
            let key = json.str("key_hex")
            guard key.range(of: #"\A[0-9a-fA-F]{32}\z"#, options: .regularExpression) != nil else {
                throw SourceError("V2 CENC key is invalid", code: 501, kind: .unsupported)
            }
            let kid = json.str("kid_hex")
            if !kid.isEmpty, kid.range(of: #"\A[0-9a-fA-F]{32}\z"#, options: .regularExpression) == nil {
                throw SourceError("V2 CENC KID is invalid", code: 501, kind: .unsupported)
            }
            return DecryptionSpec(
                required: true, algorithm: "cenc-aes-ctr", location: "client", handler: "",
                keyHex: key.lowercased(), ivSize: 8,
                params: kid.isEmpty ? [:] : ["kid_hex": kid.lowercased()]
            )
        }
        throw SourceError("V2 protected or delegated playback is not supported", code: 501, kind: .unsupported)
    }

    private static func decodeDirectPlay(_ data: JSONObject, sourceId: String, recordId: String,
                                         request: PlayRequest, policy: V2HttpPolicy,
                                         mediaHeaders: [String: String],
                                         now: Date = Date()) throws -> MediaPlan {
        guard data.str("source") == sourceId || data.str("source") == recordId,
              data.str("item_id") == request.itemId,
              data.str("episode_id") == request.episodeId else {
            throw SourceError("V2 play result identity mismatch", kind: .parse)
        }
        let planFields: Set<String> = [
            "source", "item_id", "episode_id", "expires_at", "streams", "decryption",
            "headers", "next_episode_id", "duration_ms", "extra", "rebuild",
        ]
        if let headers = data["headers"] as? JSONObject, !headers.isEmpty {
            throw SourceError("V2 media request headers are not supported", code: 501, kind: .unsupported)
        }
        guard Set(data.keys).isSubset(of: planFields) else {
            throw SourceError("V2 plan contains unsupported media fields", code: 501, kind: .unsupported)
        }
        let planDecryption = try decodeV2Decryption(data["decryption"] as? JSONObject)
        guard let expiry = exactInteger(data["expires_at"]), (1...253_402_300_799).contains(expiry),
              Double(expiry) > now.timeIntervalSince1970 else {
            throw SourceError("V2 plan requires integer Unix seconds in expires_at", kind: .parse)
        }
        guard let rows = data["streams"] as? [Any], !rows.isEmpty else {
            throw SourceError("V2 plan has no direct stream", code: 501, kind: .unsupported)
        }
        let streamRows = objects(from: rows)
        guard streamRows.count == rows.count, let first = streamRows.first else {
            throw SourceError("V2 plan has no direct stream", code: 501, kind: .unsupported)
        }
        let isHLS = first.str("protocol") == "hls" || first.str("container") == "hls"
            || first.str("mime_type") == "application/vnd.apple.mpegurl"
        if isHLS && planDecryption.required {
            throw SourceError("V2 HLS playback requires clear media", code: 501, kind: .unsupported)
        }
        let streamFields: Set<String> = [
            "id", "protocol", "container", "codec", "mime_type", "url",
            "quality", "width", "height", "headers", "decryption", "extra", "rebuild",
        ]
        let planRebuild = data.str("rebuild").trimmingCharacters(in: .whitespacesAndNewlines)
        let allowedCodecs: Set<String> = isHLS ? ["h264", "hevc"] : ["h264", "hevc", "bytevc2"]
        var seen = Set<String>()
        var streams: [Stream] = []
        for row in streamRows {
            if let headers = row["headers"] as? JSONObject, !headers.isEmpty {
                throw SourceError("V2 media request headers are not supported", code: 501, kind: .unsupported)
            }
            guard Set(row.keys).isSubset(of: streamFields) else {
                throw SourceError("V2 plan contains unsupported media fields", code: 501, kind: .unsupported)
            }
            if isHLS {
                guard row.str("protocol") == "hls", row.str("container") == "hls",
                      row.str("mime_type") == "application/vnd.apple.mpegurl" else {
                    throw SourceError("V2 playback requires all streams to share one container",
                                      code: 501, kind: .unsupported)
                }
            } else {
                guard row.str("protocol") == "http", row.str("container") == "mp4",
                      row.str("mime_type") == "video/mp4" else {
                    throw SourceError("V2 only supports direct MP4 or HLS streams",
                                      code: 501, kind: .unsupported)
                }
            }
            let codec = row.str("codec").lowercased()
            guard allowedCodecs.contains(codec) else {
                throw SourceError("V2 stream codec is not supported", code: 501, kind: .unsupported)
            }
            let id = row.str("id")
            guard !id.isEmpty, seen.insert(id).inserted else {
                throw SourceError("Duplicate V2 stream ID", kind: .parse)
            }
            let quality = row.str("quality")
            guard !quality.isEmpty else { throw SourceError("Missing V2 media quality", kind: .parse) }
            guard let width = exactInteger(row["width"]).flatMap(Int.init(exactly:)), (1...7680).contains(width),
                  let height = exactInteger(row["height"]).flatMap(Int.init(exactly:)), (1...4320).contains(height) else {
                throw SourceError("Invalid V2 media dimensions", kind: .parse)
            }
            let rawURL = row.str("url")
            guard !rawURL.isEmpty else { throw SourceError("Missing V2 media url", kind: .parse) }
            let url = try policy.directMediaURL(rawURL)
            let streamDecryption: DecryptionSpec?
            if row["decryption"] != nil {
                streamDecryption = try decodeV2Decryption(row["decryption"] as? JSONObject)
            } else if isHLS {
                streamDecryption = DecryptionSpec(required: false, algorithm: "none", location: "none",
                                                  handler: "", keyHex: "", ivSize: 0, params: [:])
            } else {
                streamDecryption = nil
            }
            if isHLS, streamDecryption?.required == true {
                throw SourceError("V2 HLS playback requires clear media", code: 501, kind: .unsupported)
            }
            var extra = row.obj("extra") ?? [:]
            let streamRebuild = row.str("rebuild").trimmingCharacters(in: .whitespacesAndNewlines)
            if !streamRebuild.isEmpty, extra["rebuild"] == nil { extra["rebuild"] = streamRebuild }
            if !planRebuild.isEmpty, extra["rebuild"] == nil { extra["rebuild"] = planRebuild }
            streams.append(Stream(
                id: id, quality: quality, height: height, width: width, bandwidth: 0,
                codec: codec, container: isHLS ? "hls" : "mp4", url: url.absoluteString,
                mimeType: isHLS ? "application/vnd.apple.mpegurl" : "video/mp4",
                extra: extra.isEmpty ? nil : extra, decryption: streamDecryption
            ))
        }
        let next: String
        if let value = data["next_episode_id"], !(value is NSNull) {
            guard let text = value as? String else {
                throw SourceError("Invalid V2 next_episode_id", kind: .parse)
            }
            next = text
        } else {
            next = ""
        }
        let duration: Int64
        if let value = data["duration_ms"], !(value is NSNull) {
            guard let parsed = exactInteger(value), parsed >= 0 else {
                throw SourceError("Invalid V2 duration_ms", kind: .parse)
            }
            duration = parsed
        } else {
            duration = 0
        }
        let extra = data["extra"] as? JSONObject
        return MediaPlan(
            itemId: request.itemId, episodeId: request.episodeId, streams: streams,
            decryption: planDecryption, expiresAt: String(expiry), nextEpisodeId: next,
            downgraded: false, durationMs: duration, extra: extra,
            thumbs: ThumbStrip.from(extra?.obj("thumbs")), mediaHeaders: mediaHeaders
        )
    }

    private static func makeFixturePlan(_ data: JSONObject, request: PlayRequest, sourceID: String,
                                        origin: LocalJsV2Origin, now: Date) throws -> MediaPlan {
        guard Set(data.keys).isSubset(of: ["source", "item_id", "episode_id", "expires_at", "streams",
                                          "decryption", "next_episode_id", "downgraded", "duration_ms"]),
              data["source"] as? String == sourceID, data["item_id"] as? String == request.itemId,
              data["episode_id"] as? String == request.episodeId,
              let expiry = integer(data["expires_at"]), (1...253_402_300_799).contains(expiry),
              Double(expiry) > now.timeIntervalSince1970,
              let rows = data["streams"] as? [JSONObject], !rows.isEmpty, rows.count <= 8,
              let decryption = data["decryption"] as? JSONObject else { throw invalidResult }
        guard Set(decryption.keys) == ["required", "location", "scheme"],
              boolean(decryption["required"]) == false,
              decryption["location"] as? String == "none",
              decryption["scheme"] as? String == "none" else {
            throw SourceError.unsupported("V2 protected playback")
        }
        var seen = Set<String>()
        let streams = try rows.map { row -> Stream in
            guard Set(row.keys).isSubset(of: ["id", "protocol", "container", "codec", "mime_type", "url",
                                             "quality", "width", "height", "bandwidth"]),
                  let id = row["id"] as? String, !id.isEmpty, id.utf8.count <= 128,
                  seen.insert(id).inserted,
                  let quality = row["quality"] as? String, !quality.isEmpty, quality.utf8.count <= 64,
                  row["protocol"] as? String == "http", row["container"] as? String == "mp4",
                  row["codec"] as? String == "h264", row["mime_type"] as? String == "video/mp4",
                  let raw = row["url"] as? String, let url = origin.allows(raw),
                  url.pathExtension.lowercased() == "mp4", url.query == nil,
                  let height = integer(row["height"]).flatMap(Int.init(exactly:)), (1...4320).contains(height),
                  let width = integer(row["width"]).flatMap(Int.init(exactly:)), (1...7680).contains(width) else {
                throw invalidResult
            }
            let bandwidth = integer(row["bandwidth"]).flatMap(Int.init(exactly:)) ?? 0
            guard bandwidth >= 0 else { throw invalidResult }
            return Stream(id: id, quality: quality, height: height, width: width, bandwidth: bandwidth,
                          codec: "h264", container: "mp4", url: url.absoluteString,
                          mimeType: "video/mp4", extra: nil)
        }
        let duration = integer(data["duration_ms"]) ?? 0
        guard duration >= 0 else { throw invalidResult }
        let nextEpisode: String
        if let value = data["next_episode_id"], !(value is NSNull) {
            guard let text = value as? String, text.utf8.count <= 512 else { throw invalidResult }
            nextEpisode = text
        } else {
            nextEpisode = ""
        }
        return MediaPlan(itemId: request.itemId, episodeId: request.episodeId, streams: streams,
                         decryption: DecryptionSpec(required: false, algorithm: "none", location: "none",
                                                    handler: "", keyHex: "", ivSize: 0, params: [:]),
                         expiresAt: String(expiry), nextEpisodeId: nextEpisode,
                         downgraded: boolean(data["downgraded"]) ?? false, durationMs: duration, extra: nil)
    }

    // MARK: - caches

    private func cachedDetail(_ id: String) -> Item? {
        let now = Date().timeIntervalSince1970
        cacheLock.lock()
        defer { cacheLock.unlock() }
        guard let cached = detailCache[id], now - cached.at < 300 else { return nil }
        return cached.item
    }

    private func cacheDetail(_ id: String, _ item: Item) {
        cacheLock.lock()
        detailCache[id] = CachedDetail(item: item, at: Date().timeIntervalSince1970)
        if detailCache.count > 16, let oldest = detailCache.min(by: { $0.value.at < $1.value.at })?.key {
            detailCache.removeValue(forKey: oldest)
        }
        cacheLock.unlock()
    }

    private func cachedEpisodes(_ key: String) -> EpisodePage? {
        let now = Date().timeIntervalSince1970
        cacheLock.lock()
        defer { cacheLock.unlock() }
        guard let cached = episodeCache[key], now - cached.at < 300 else { return nil }
        return cached.page
    }

    private func cacheEpisodes(_ key: String, _ page: EpisodePage) {
        cacheLock.lock()
        episodeCache[key] = CachedEpisodes(page: page, at: Date().timeIntervalSince1970)
        if episodeCache.count > 16, let oldest = episodeCache.min(by: { $0.value.at < $1.value.at })?.key {
            episodeCache.removeValue(forKey: oldest)
        }
        cacheLock.unlock()
    }

    private func cachedFeed(_ key: String) -> ItemPage? {
        let now = Date().timeIntervalSince1970
        cacheLock.lock()
        defer { cacheLock.unlock() }
        guard let cached = feedCache[key], now - cached.at < 60 else { return nil }
        return cached.page
    }

    private func rememberFeed(_ key: String, _ page: ItemPage) {
        cacheLock.lock()
        feedCache[key] = CachedFeed(page: page, at: Date().timeIntervalSince1970)
        if feedCache.count > 16, let oldest = feedCache.min(by: { $0.value.at < $1.value.at })?.key {
            feedCache.removeValue(forKey: oldest)
        }
        cacheLock.unlock()
    }

    private func clearCaches() {
        cacheLock.lock()
        detailCache.removeAll()
        episodeCache.removeAll()
        feedCache.removeAll()
        emojiCache = nil
        cacheLock.unlock()
    }

    // MARK: - follow cursor

    private func decodeFollowCursor(_ cursor: String) -> FollowCursorState {
        guard cursor.hasPrefix("fg:") else {
            return FollowCursorState(follow: "", reserve: "", followDone: false, reserveDone: false)
        }
        let encoded = String(cursor.dropFirst(3))
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let padded = encoded + String(repeating: "=", count: (4 - encoded.count % 4) % 4)
        guard let data = Data(base64Encoded: padded),
              let json = parseJSONObject(data) else {
            return FollowCursorState(follow: "", reserve: "", followDone: false, reserveDone: false)
        }
        return FollowCursorState(
            follow: json.str("f"), reserve: json.str("r"),
            followDone: json.bool("fd"), reserveDone: json.bool("rd")
        )
    }

    private func encodeFollowCursor(follow: String, reserve: String,
                                    followDone: Bool, reserveDone: Bool) -> String {
        let json: JSONObject = [
            "f": follow, "r": reserve, "fd": followDone, "rd": reserveDone,
        ]
        guard let data = jsonStringify(json)?.data(using: .utf8) else { return "" }
        let encoded = data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        return "fg:" + encoded
    }
}

private extension V2HttpPolicy {
    init(allowAllFallback: Bool) {
        self.allowedOrigins = []
        self.allowedHeaders = V2HttpPolicy.defaultHeaders
        self.mediaDomains = []
        self.requestDomains = []
        self.allowAll = allowAllFallback
        self.mediaHeaders = [:]
    }

    init(allowAll: Bool) throws {
        try self.init(allowedOrigins: [], allowedHeaders: V2HttpPolicy.defaultHeaders,
                      mediaDomains: [], requestDomains: [], allowAll: allowAll)
    }
}
