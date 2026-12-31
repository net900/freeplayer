import Foundation
import JavaScriptCore

/// One-shot thread-safe completion gate: whichever of the JS thread and the
/// watchdog claims it first owns the continuation.
final class FpOnce {
    private let lock = NSLock()
    private var claimed = false

    var isClaimed: Bool {
        lock.lock()
        defer { lock.unlock() }
        return claimed
    }

    func claim() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if claimed { return false }
        claimed = true
        return true
    }
}

struct JsRequest {
    var url: String
    var method: String
    var body: String?
    var headers: [String: String]

    static let missing = JsRequest(url: "", method: "GET", body: nil, headers: [:])

    static func from(_ json: JSONObject) -> JsRequest {
        let rawMethod = json.str("method", "GET").uppercased()
        var body: String?
        if let text = json["body"] as? String {
            body = text
        } else if let object = json["body"] as? JSONObject {
            body = jsonStringify(object)
        } else if let array = json["body"] as? [Any] {
            body = jsonStringify(array)
        }
        var headers: [String: String] = [:]
        if let source = json.obj("headers") {
            for (key, value) in source where !(value is NSNull) {
                headers[key] = jsonString(value)
            }
        }
        return JsRequest(
            url: json.str("url"),
            method: rawMethod.isEmpty ? "GET" : rawMethod,
            body: body,
            headers: headers
        )
    }
}

struct JsMeta {
    struct Flags {
        var headers: Bool
        var rankMeta: Bool
        var hero: Bool
        var suggest: Bool
        var categoryMeta: Bool
    }

    var api: Int
    var id: String
    var name: String
    var version: String
    var description: String
    var upstream: String
    var directMedia: Bool
    var capabilities: [String]
    var hosts: [String]
    var brand: JSONObject?
    var ui: JSONObject?
    var auth: JSONObject?
    var flags: Flags
    var adult: Bool = false

    /// Script metadata is untrusted input: ids become SQLite keys and queue
    /// labels, hosts become the HTTP allowlist and upstream becomes a base URL.
    func isValid() -> Bool {
        let idPattern = "^[A-Za-z0-9._-]{1,64}$"
        guard api == 1, id.range(of: idPattern, options: .regularExpression) != nil,
              !name.isEmpty, name.utf8.count <= 256,
              upstream.utf8.count <= 2048,
              upstream.unicodeScalars.allSatisfy({ $0.value > 0x20 && $0.value < 0x7f }),
              let url = URL(string: upstream), let scheme = url.scheme?.lowercased(),
              scheme == "https" || scheme == "http", let host = url.host, !host.isEmpty,
              url.user == nil, url.password == nil, url.fragment == nil, url.query == nil,
              hosts.count <= 32,
              hosts.allSatisfy({ host in
                  host.utf8.count <= 253 &&
                      host.range(of: #"\A[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\z"#,
                                  options: .regularExpression) != nil
              }) else { return false }
        return true
    }

    static func from(_ json: JSONObject) -> JsMeta {
        let flags = json.obj("flags") ?? [:]
        return JsMeta(
            api: json.int("api"),
            id: json.str("id"),
            name: json.str("name"),
            version: json.str("version"),
            description: json.str("description"),
            upstream: json.str("upstream"),
            directMedia: json.bool("direct_media"),
            capabilities: json.strList("capabilities"),
            hosts: json.strList("hosts"),
            brand: json.obj("brand"),
            ui: json.obj("ui"),
            auth: json.obj("auth"),
            flags: Flags(
                headers: flags.bool("headers"),
                rankMeta: flags.bool("rankMeta"),
                hero: flags.bool("hero"),
                suggest: flags.bool("suggest"),
                categoryMeta: flags.bool("categoryMeta")
            ),
            adult: jsonMarksAdult(json) || jsonMarksAdult(json.obj("meta"))
                || jsonMarksAdult(json.obj("manifest"))
        )
    }

    /// Compact manifest snapshot persisted in `manifest_json` so later cold
    /// starts can describe the source without compiling its script.
    var rawJSON: JSONObject {
        var out: JSONObject = [
            "api": api,
            "id": id,
            "name": name,
            "version": version,
            "description": description,
            "upstream": upstream,
            "direct_media": directMedia,
            "adult": adult,
            "capabilities": capabilities,
            "hosts": hosts,
            "protocol": "1",
            "local_js_meta": 1,
            "flags": [
                "headers": flags.headers,
                "rankMeta": flags.rankMeta,
                "hero": flags.hero,
                "suggest": flags.suggest,
                "categoryMeta": flags.categoryMeta,
            ],
        ]
        if let brand { out["brand"] = brand }
        if let ui { out["ui"] = ui }
        if let auth { out["auth"] = auth }
        return out
    }
}

/// Sandboxed JavaScriptCore runtime. No JSExport, no host objects, no network
/// bridge: the script can only see ECMAScript built-ins and `__FP_SOURCE`.
/// Every evaluation is serialized on its own queue; a 3 s watchdog abandons the
/// runtime because the public JSC API cannot interrupt execution.
final class JsRuntime {
    static let maxResultBytes = 12 * 1024 * 1024
    let meta: JsMeta

    private let queue: DispatchQueue
    private let state: JsState
    private let watchQueue: DispatchQueue
    private let brokenLock = NSLock()
    private var broken = false

    private final class JsState {
        let vm: JSVirtualMachine
        let ctx: JSContext
        let sourceURL: URL?
        let meta: JsMeta

        init(script: String, label: String) throws {
            guard let vm = JSVirtualMachine(),
                  let ctx = JSContext(virtualMachine: vm) else {
                throw SourceError("无法创建 JS 运行时", kind: .js)
            }
            self.vm = vm
            self.ctx = ctx
            let url = URL(string: "fp://source/\(label).js")
            self.sourceURL = url
            ctx.exception = nil
            _ = ctx.evaluateScript(script + "\n;void 0;", withSourceURL: url)
            if let exception = ctx.exception {
                ctx.exception = nil
                throw SourceError("JS 源加载失败：\(Self.errorText(exception))", kind: .js)
            }
            let projection = """
            (function () {
              var s = __FP_SOURCE;
              if (!s || typeof s !== 'object') return null;
              return JSON.stringify({
                api: s.api || 0,
                id: s.id || '',
                name: s.name || '',
                version: s.version || '',
                description: s.description || '',
                upstream: s.upstream || '',
                direct_media: !!s.direct_media,
                adult: s.adult === true,
                capabilities: s.capabilities || [],
                hosts: s.hosts || [],
                brand: s.brand || null,
                ui: s.ui || null,
                auth: s.auth || null,
                flags: {
                  headers: typeof s.headers === 'function',
                  rankMeta: typeof s.rankMeta === 'function',
                  hero: !!(s.urls && typeof s.urls.hero === 'function' && typeof s.parseHero === 'function'),
                  suggest: !!(s.urls && typeof s.urls.suggest === 'function' && typeof s.parseSuggest === 'function'),
                  categoryMeta: !!(s.urls && typeof s.urls.categoryMeta === 'function' && typeof s.parseCategoryMeta === 'function')
                }
              });
            })()
            """
            guard let raw = try Self.evaluate(ctx: ctx, script: projection,
                                              sourceURL: url, globals: [:]),
                  let json = parseJSONObject(raw) else {
                throw SourceError("脚本没有声明 __FP_SOURCE", kind: .js)
            }
            let meta = JsMeta.from(json)
            guard meta.api == 1 else {
                throw SourceError("不支持的 JS 源 API 版本 \(meta.api)", kind: .js)
            }
            guard meta.isValid() else {
                throw SourceError("脚本缺少合法的 id、name 或 upstream", kind: .js)
            }
            self.meta = meta
        }

        private static func errorText(_ exception: JSValue?) -> String {
            fpClamped(exception?.toString() ?? "未知错误", 512)
        }

        func evaluate(_ script: String, globals: [String: Any]) throws -> String? {
            ctx.exception = nil
            for (key, value) in globals {
                ctx.setObject(value, forKeyedSubscript: key as NSString)
            }
            guard let value = ctx.evaluateScript(script, withSourceURL: sourceURL) else {
                return nil
            }
            if let exception = ctx.exception {
                ctx.exception = nil
                throw SourceError("JS 执行失败：\(Self.errorText(exception))", kind: .js)
            }
            if value.isUndefined || value.isNull { return nil }
            guard let text = value.toString() else { return nil }
            if text == "null" || text == "undefined" { return nil }
            guard text.utf8.count <= JsRuntime.maxResultBytes else {
                throw SourceError("JS 结果过大", kind: .parse)
            }
            return text
        }

        private static func evaluate(ctx: JSContext, script: String, sourceURL: URL?,
                                     globals: [String: Any]) throws -> String? {
            ctx.exception = nil
            for (key, value) in globals {
                ctx.setObject(value, forKeyedSubscript: key as NSString)
            }
            guard let value = ctx.evaluateScript(script, withSourceURL: sourceURL) else { return nil }
            if let exception = ctx.exception {
                ctx.exception = nil
                throw SourceError("JS 执行失败：\(Self.errorText(exception))", kind: .js)
            }
            if value.isUndefined || value.isNull { return nil }
            guard let text = value.toString() else { return nil }
            if text == "null" || text == "undefined" { return nil }
            guard text.utf8.count <= JsRuntime.maxResultBytes else {
                throw SourceError("JS 结果过大", kind: .parse)
            }
            return text
        }
    }

    init(script: String, label: String) throws {
        guard script.utf8.count <= 2 * 1024 * 1024 else {
            throw SourceError("JS 源过大（上限 2 MB）", kind: .js)
        }
        let queue = DispatchQueue(label: "fp.js.\(label).\(UUID().uuidString)", qos: .userInitiated)
        var state: JsState?
        var failure: Error?
        queue.sync {
            do {
                // Creating the JSContext on the same serial queue that will own
                // all evaluations keeps JavaScriptCore's thread affinity.
                state = try JsState(script: script, label: label)
            } catch {
                failure = error
            }
        }
        self.queue = queue
        if let failure { throw failure }
        guard let state else { throw SourceError("JS 运行时初始化失败", kind: .js) }
        self.state = state
        self.meta = state.meta
        self.watchQueue = DispatchQueue(label: "fp.js.watch.\(label)", qos: .userInitiated)
    }

    var isBroken: Bool {
        brokenLock.lock()
        defer { brokenLock.unlock() }
        return broken
    }

    func invalidate() {
        brokenLock.lock()
        broken = true
        brokenLock.unlock()
    }

    func call(_ script: String, globals: [String: Any]) async throws -> String? {
        if isBroken { throw SourceError("本地源已停用，请切换源后重试", kind: .js) }
        return try await withCheckedThrowingContinuation { continuation in
            let once = FpOnce()
            let watchdog = DispatchWorkItem {
                if once.claim() {
                    self.brokenLock.lock()
                    self.broken = true
                    self.brokenLock.unlock()
                    continuation.resume(throwing: SourceError("本地源执行超时", kind: .timeout))
                }
            }
            watchQueue.asyncAfter(deadline: .now() + 3.0, execute: watchdog)
            queue.async {
                guard !once.isClaimed else { return }
                do {
                    let value = try self.state.evaluate(script, globals: globals)
                    if once.claim() {
                        watchdog.cancel()
                        continuation.resume(returning: value)
                    }
                } catch {
                    if once.claim() {
                        watchdog.cancel()
                        continuation.resume(throwing: error)
                    }
                }
            }
        }
    }

    func url(action: String, ctxJson: String) async throws -> JsRequest {
        let script = """
        (function () {
          var emit = function (value) {
            var text = JSON.stringify(value);
            if (text == null || text === undefined) return null;
            if (text.length > \(JsRuntime.maxResultBytes)) throw new Error('output too large');
            return text;
          };
          var s = __FP_SOURCE;
          if (!s || !s.urls) return null;
          var f = s.urls[__fp_action];
          if (typeof f !== 'function') return null;
          var r = f(JSON.parse(__fp_ctx));
          if (r == null) return null;
          if (typeof r === 'string') return emit({ url: r });
          return emit(r);
        })()
        """
        guard let raw = try await call(script, globals: [
            "__fp_ctx": ctxJson, "__fp_action": action,
        ]), let json = parseJSONObject(raw) else {
            return .missing
        }
        return JsRequest.from(json)
    }

    func headers(ctxJson: String) async throws -> [String: String] {
        let script = """
        (function () {
          var emit = function (value) {
            var text = JSON.stringify(value);
            if (text == null || text === undefined) return null;
            if (text.length > \(JsRuntime.maxResultBytes)) throw new Error('output too large');
            return text;
          };
          var s = __FP_SOURCE;
          if (!s) return '{}';
          if (typeof s.headers === 'function') {
            var h = s.headers(JSON.parse(__fp_ctx));
            return emit(h == null ? {} : h);
          }
          if (s.headers && typeof s.headers === 'object') return emit(s.headers);
          return '{}';
        })()
        """
        guard let raw = try await call(script, globals: ["__fp_ctx": ctxJson]),
              let json = parseJSONObject(raw) else { return [:] }
        var out: [String: String] = [:]
        for (key, value) in json where !(value is NSNull) {
            if !key.isEmpty { out[key] = jsonString(value) }
        }
        return out
    }

    func rankMeta(ctxJson: String) async throws -> String? {
        let script = """
        (function () {
          var emit = function (value) {
            var text = JSON.stringify(value);
            if (text == null || text === undefined) return null;
            if (text.length > \(JsRuntime.maxResultBytes)) throw new Error('output too large');
            return text;
          };
          var s = __FP_SOURCE;
          var f = s && s.rankMeta;
          if (typeof f !== 'function') return null;
          return emit(f(JSON.parse(__fp_ctx)) || null);
        })()
        """
        return try await call(script, globals: ["__fp_ctx": ctxJson])
    }

    func parse(function: String, text: String, ctxJson: String) async throws -> String? {
        let script = """
        (function () {
          var emit = function (value) {
            var wire = JSON.stringify(value);
            if (wire == null || wire === undefined) return null;
            if (wire.length > \(JsRuntime.maxResultBytes)) throw new Error('output too large');
            return wire;
          };
          var s = __FP_SOURCE;
          var f = s && s[__fp_func];
          if (typeof f !== 'function') return null;
          var r = f(__fp_body, JSON.parse(__fp_ctx));
          if (r === undefined) return null;
          return emit(r);
        })()
        """
        return try await call(script, globals: [
            "__fp_body": text, "__fp_ctx": ctxJson, "__fp_func": function,
        ])
    }

    static func make(script: String, label: String) async throws -> JsRuntime {
        try await withCheckedThrowingContinuation { continuation in
            let once = FpOnce()
            let timeout = DispatchWorkItem {
                if once.claim() {
                    continuation.resume(throwing: SourceError("本地源初始化超时", kind: .timeout))
                }
            }
            DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + 5.0, execute: timeout)
            DispatchQueue.global(qos: .userInitiated).async {
                guard !once.isClaimed else { return }
                do {
                    let runtime = try JsRuntime(script: script, label: label)
                    if once.claim() {
                        timeout.cancel()
                        continuation.resume(returning: runtime)
                    }
                } catch {
                    if once.claim() {
                        timeout.cancel()
                        continuation.resume(throwing: error)
                    }
                }
            }
        }
    }
}

/// `__FP_SOURCE` adapter. The script only builds URLs, signs headers and parses
/// response text; networking, caching and threading stay in Swift.
final class LocalJsSource: SourceAdapter {
    private(set) var record: SourceRecord
    private(set) var manifest: SourceManifest?
    private(set) var capabilities: Set<String> = []
    private(set) var uiManifest: UIManifest = .empty
    private(set) var account: AccountUser = .guest

    func adoptVerifiedAccount(_ user: AccountUser) {
        if user.loggedIn { account = user }
    }

    private let script: String
    private let http: HTTPClient
    private let onRecordChanged: (SourceRecord) -> Void
    private let runtimeLock = NSLock()
    private var runtime: JsRuntime?
    private var runtimeTask: Task<JsRuntime, Error>?
    private var closed = false
    private var meta: JsMeta?
    private var upstream: String = ""
    private var upstreamHost: String = ""
    private var cookieStore = CookieStore()
    private var disabled = false
    private var timeoutCount = 0

    private let cacheLock = NSLock()
    private var detailCache: [String: CachedDetail] = [:]
    private var detailOrder: [String] = []
    private var inflight: [String: Task<CachedDetail, Error>] = [:]

    private struct CachedDetail {
        var item: Item
        var episodes: [Episode]
        var at: TimeInterval
    }

    init(record: SourceRecord, script: String, http: HTTPClient,
         onRecordChanged: @escaping (SourceRecord) -> Void) {
        self.record = record
        self.script = script
        self.http = http
        self.onRecordChanged = onRecordChanged
    }

    func load() async throws {
        if meta != nil { return }
        // Reuse the persisted manifest snapshot; only the first run (or an
        // updated script) needs to compile JavaScriptCore.
        if let cached = cachedMeta() {
            apply(meta: cached, persistManifest: false)
            return
        }
        let runtime = try await runtimeInstance()
        apply(meta: runtime.meta, persistManifest: true)
    }

    private func cachedMeta() -> JsMeta? {
        guard !record.manifestJson.isEmpty,
              let raw = parseJSONObject(record.manifestJson),
              raw.int("local_js_meta") == 1 else { return nil }
        let meta = JsMeta.from(raw)
        return meta.isValid() ? meta : nil
    }

    private func apply(meta: JsMeta, persistManifest: Bool) {
        self.meta = meta
        self.upstream = meta.upstream.hasSuffix("/")
            ? String(meta.upstream.dropLast())
            : meta.upstream
        self.upstreamHost = URL(string: upstream)?.host?.lowercased() ?? ""

        var caps = Set(meta.capabilities.map { $0.lowercased() })
        // A capability backed by `urls.*` + `parse*` is real; expose it
        // instead of hiding a working feature.
        if meta.flags.hero { caps.insert(Cap.hero) }
        if meta.flags.suggest { caps.insert(Cap.suggest) }
        if meta.flags.rankMeta { caps.insert(Cap.rankMeta) }
        if meta.flags.categoryMeta { caps.insert(Cap.categoryMeta) }
        caps = caps.intersection(Cap.vocabulary.union(["reserve", "follows", "reservations"]))
        capabilities = caps

        var ui = meta.ui.map(UIManifest.from) ?? .empty
        if ui.homeTabs.isEmpty, caps.has(Cap.feed) {
            ui.homeTabs = [HomeTab(key: "all", title: "推荐", channel: "", requiresAuth: false, categoryTag: "")]
        }
        if ui.defaultPage.isEmpty {
            ui.defaultPage = caps.has(Cap.feed) ? PageType.homeFeed : PageType.listCategory
        }
        uiManifest = ui

        let raw = meta.rawJSON
        let manifest = SourceManifest(
            id: meta.id,
            name: meta.name,
            version: meta.version,
            protocolVersion: "1",
            description: meta.description,
            icon: "",
            capabilities: caps,
            auth: meta.auth.map(AuthInfo.from),
            endpoints: [:],
            theme: meta.brand?.obj("theme").map(SourceTheme.from),
            raw: raw,
            adult: meta.adult
        )
        self.manifest = manifest

        var updated = record
        updated.name = meta.name.isEmpty ? record.name : meta.name
        updated.packageVersion = meta.version
        if persistManifest, let json = jsonStringify(raw) {
            updated.manifestJson = json
        }
        let changed = updated != record
        record = updated
        if changed { onRecordChanged(updated) }
    }

    private func runtimeInstance() async throws -> JsRuntime {
        runtimeLock.lock()
        if closed {
            runtimeLock.unlock()
            throw SourceError("本地源已停用，请切换源后重试", kind: .js)
        }
        if let runtime {
            runtimeLock.unlock()
            return runtime
        }
        let task: Task<JsRuntime, Error>
        if let existing = runtimeTask {
            task = existing
        } else {
            let created = Task { try await JsRuntime.make(script: self.script, label: self.record.id) }
            runtimeTask = created
            task = created
        }
        runtimeLock.unlock()
        do {
            let fresh = try await task.value
            runtimeLock.lock()
            let isClosed = closed
            if !isClosed, runtime == nil { runtime = fresh }
            runtimeTask = nil
            let current = runtime ?? fresh
            runtimeLock.unlock()
            if isClosed {
                fresh.invalidate()
                throw SourceError("本地源已停用，请切换源后重试", kind: .js)
            }
            return current
        } catch {
            runtimeLock.lock()
            runtimeTask = nil
            runtimeLock.unlock()
            throw error
        }
    }

    // MARK: - content

    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        var ctx = baseCtx(cursor: cursor, limit: limit)
        ctx["channel"] = channel
        ctx["refresh"] = refresh
        ctx["paged"] = !channel.isEmpty && channel != "home"
        let text = try await fetch("feed", ctx: ctx)
        return ItemPage.from(try await parseObject("parseList", text: text, ctx: ctx) ?? [:])
    }

    func suggest(q: String) async throws -> SuggestResult {
        var ctx = baseCtx(cursor: "", limit: 10)
        ctx["q"] = q
        let text = try await fetch("suggest", ctx: ctx)
        return SuggestResult.from(try await parseObject("parseSuggest", text: text, ctx: ctx) ?? [:])
    }

    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage {
        var ctx = baseCtx(cursor: cursor, limit: limit)
        ctx["q"] = q
        let text = try await fetch("search", ctx: ctx)
        return ItemPage.from(try await parseObject("parseList", text: text, ctx: ctx) ?? [:])
    }

    func detail(id: String) async throws -> Item {
        try await detailOf(id).item
    }

    func episodes(id: String, cursor: String) async throws -> EpisodePage {
        let cached = try await detailOf(id)
        return EpisodePage(episodes: cached.episodes, next: "")
    }

    func play(request: PlayRequest) async throws -> MediaPlan {
        var cached = cachePeek(request.itemId)
        if cached == nil || request.episodeId.isEmpty && cached?.episodes.isEmpty == true {
            do { cached = try await detailOf(request.itemId) }
            catch let error as SourceError where error.isPlaybackAccessDenied { throw error }
            catch { try Task.checkCancellation() }
        }
        var episodeId = request.episodeId
        var episode: Episode?
        if !episodeId.isEmpty {
            episode = cached?.episodes.first(where: { $0.id == episodeId })
        } else {
            episode = cached?.episodes.first
            episodeId = episode?.id ?? ""
        }
        let ids = playbackIds(episodeId: episodeId, itemId: request.itemId, episode: episode)
        var ctx: JSONObject = [
            "item_id": request.itemId, "id": request.itemId, "episode_id": episodeId,
            "sid": ids.sid, "nid": ids.nid, "line_name": ids.lineName,
            "quality": request.quality, "max_height": request.maxHeight,
            "preview": request.preview,
        ]
        if request.episodeId.isEmpty && episodeId.isEmpty { ctx["episode_id"] = "" }
        // Some CDNs bind a signed URL to the requesting IP (whip=). When the
        // play API returns such a URL but the media edge sees another egress
        // IP (Wi-Fi NAT / dual path), the CDN answers 403 "the source ip is
        // forbidden". Probe once; if rejected, ask the play API again because
        // it also returns non-IP-bound auth_key URLs.
        let allowProbe = request.skipWarm
        var playAttempts = 0
        var selectedRaw: JSONObject?
        var selectedStreams: [Stream] = []
        while true {
            let text = try await fetch("play", ctx: ctx)
            let upstream = parseJSONObject(text)
            try upstream?.checkPlaybackAccess()
            let upstreamData = upstream?.obj("data")
            try upstreamData?.checkPlaybackAccess()
            let upstreamRows: [JSONObject]? = record.id == "jiguang" || record.packageUrl.contains("/jiguang.js")
                ? upstreamData.map { Array($0.objects("list").prefix(128)) } : nil
            var upstreamByURL: [String: JSONObject] = [:]
            if let upstreamRows {
                for row in upstreamRows {
                    guard let key = Self.mediaKey(row.str("url")), upstreamByURL[key] == nil else { continue }
                    upstreamByURL[key] = row
                }
            }
            guard let raw = try await parseObject("parsePlay", text: text, ctx: ctx) else {
                throw SourceError("源没有返回播放地址", kind: .business)
            }
            try raw.checkPlaybackAccess()
            let parsed = raw.objects("streams")
            let entries = parsed.isEmpty ? [raw] : Array(parsed.prefix(64))
            func mediaURL(_ entry: JSONObject) -> String {
                let primary = entry.str("url")
                return (primary.isEmpty ? entry.str("play_url") : primary).trimmingCharacters(in: .whitespacesAndNewlines)
            }
            var seen = Set<String>()
            var parsedStreams: [Stream] = []
            for (index, entry) in entries.enumerated() {
                let url = mediaURL(entry)
                guard !url.isEmpty, Self.isSafeMediaURL(url), let key = Self.mediaKey(url) else { continue }
                let original = upstreamByURL[key]
                var name = entry.str("quality", entry.str("name"))
                if let originalName = original?.str("resolutionName"), !originalName.isEmpty {
                    name = originalName
                }
                var height = entry.int("height")
                if let originalHeight = original?.int("resolution"), originalHeight > 0 {
                    height = originalHeight
                } else if height <= 0, !name.isEmpty {
                    let label = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                    if label.hasSuffix("p") {
                        let digits = String(label.dropLast())
                        if (3...4).contains(digits.count) { height = Int(digits) ?? 0 }
                    } else if (3...4).contains(label.count), label.allSatisfy({ $0.isNumber }) {
                        height = Int(label) ?? 0
                    }
                }
                let width = entry.int("width") > 0 ? entry.int("width") : (original?.int("width") ?? 0)
                let bandwidth = entry.int("bandwidth") > 0 ? entry.int("bandwidth") : (original?.int("bandwidth") ?? 0)
                let codec = entry.str("codec").isEmpty ? (original?.str("codec") ?? "") : entry.str("codec")
                var container = entry.str("container").isEmpty ? (original?.str("container") ?? "") : entry.str("container")
                var mime = entry.str("mime_type").isEmpty ? (original?.str("mime_type") ?? "") : entry.str("mime_type")
                if Self.looksLikeHLS(url: url, container: container, mime: mime) {
                    container = container.isEmpty ? "hls" : container
                    if mime.isEmpty || !mime.lowercased().contains("mpegurl") {
                        mime = "application/vnd.apple.mpegurl"
                    }
                }
                var extra = entry.obj("extra") ?? [:]
                extra.removeValue(forKey: "need_login")
                extra.removeValue(forKey: "needLogin")
                if let original, original.bool("flag") { extra["flag"] = true }
                guard seen.insert(key).inserted else { continue }
                parsedStreams.append(Stream(
                    id: index.description, quality: name, height: height,
                    width: width, bandwidth: bandwidth,
                    codec: codec, container: container,
                    url: url, mimeType: mime, extra: extra.isEmpty ? nil : extra
                ))
            }
            guard !parsedStreams.isEmpty else {
                throw SourceError("源没有返回可用清晰度", kind: .business)
            }
            parsedStreams.sort { $0.effectiveHeight > $1.effectiveHeight }
            let unbound = parsedStreams.filter { !Self.isIpBoundURL($0.url) }
            let preferred = unbound.isEmpty ? parsedStreams : unbound
            selectedRaw = raw
            selectedStreams = preferred
            if !allowProbe || !unbound.isEmpty || playAttempts >= 2 { break }
            let probe = await probeIPBoundMedia(preferred[0].url)
            if probe != false { break }
            playAttempts += 1
        }
        guard let raw = selectedRaw else {
            throw SourceError("源没有返回播放地址", kind: .business)
        }
        let streams = selectedStreams
        var next = ""
        if let cached, let index = cached.episodes.firstIndex(where: { $0.id == episodeId }),
           index + 1 < cached.episodes.count {
            next = cached.episodes[index + 1].id
        }
        // V1 direct-media CDNs commonly enforce the upstream mobile client's
        // User-Agent (the same host-owned media UA used by V2 direct playback).
        // AVPlayer's AppleCoreMedia UA is rejected with HTTP 403 otherwise.
        let mediaHeaders: [String: String] = meta?.directMedia == true
            ? await mediaPlaybackHeaders(for: streams[0].url) : [:]
        return MediaPlan(
            itemId: request.itemId, episodeId: episodeId, streams: streams,
            decryption: .none, expiresAt: "", nextEpisodeId: next,
            downgraded: false, durationMs: raw.long("duration_ms"), extra: raw.obj("extra"),
            mediaHeaders: mediaHeaders
        )
    }

    func rank(type: String, sub: String, panel: String, time: String, filter: String,
              cursor: String, limit: Int) async throws -> ItemPage {
        var ctx = baseCtx(cursor: cursor, limit: limit)
        ctx["type"] = type.isEmpty ? sub : type
        ctx["sub"] = sub
        ctx["panel"] = panel
        ctx["time"] = time
        ctx["filter"] = filter
        let text = try await fetch("rank", ctx: ctx)
        return ItemPage.from(try await parseObject("parseRank", text: text, ctx: ctx) ?? [:])
    }

    func rankMeta(type: String, sub: String) async throws -> RankMeta {
        let ctx: JSONObject = ["type": type.isEmpty ? sub : type]
        guard meta != nil else { throw SourceError.unsupported("rankMeta") }
        let ctxJson = jsonStringify(ctx) ?? "{}"
        guard let raw = try await withRuntime({ try await $0.rankMeta(ctxJson: ctxJson) }),
              let json = parseJSONObject(raw) else {
            return .empty
        }
        return RankMeta.from(json)
    }

    func newItems(gender: String, cursor: String, limit: Int) async throws -> ItemPage {
        var ctx = baseCtx(cursor: cursor, limit: limit)
        ctx["gender"] = gender
        ctx["paged"] = false
        let text = try await fetch("new", ctx: ctx)
        return ItemPage.from(try await parseObject("parseList", text: text, ctx: ctx) ?? [:])
    }

    func category(params: [String: String], cursor: String, limit: Int) async throws -> ItemPage {
        var ctx = baseCtx(cursor: cursor, limit: limit)
        for (key, value) in params { ctx[key] = value }
        ctx["type"] = params["tag"]?.isEmpty == false ? params["tag"] : params["type"] ?? ""
        ctx["genre"] = params["genre"] ?? ""
        ctx["area"] = params["area"].flatMap { $0.isEmpty ? nil : $0 } ?? params["category_dim_theme"] ?? ""
        ctx["year"] = params["year"].flatMap { $0.isEmpty ? nil : $0 } ?? params["category_dim_epoch"] ?? ""
        ctx["role"] = params["role"].flatMap { $0.isEmpty ? nil : $0 } ?? params["category_dim_role"] ?? ""
        ctx["sort"] = params["sort"] ?? ""
        let text = try await fetch("category", ctx: ctx)
        return ItemPage.from(try await parseObject("parseList", text: text, ctx: ctx) ?? [:])
    }

    func categoryMeta(tag: String) async throws -> [FilterGroup] {
        try await categoryMeta(tag: tag, params: [:])
    }

    func categoryMeta(tag: String, params: [String: String]) async throws -> [FilterGroup] {
        var ctx: JSONObject = ["type": tag, "tag": tag]
        for (key, value) in params where !value.isEmpty { ctx[key] = value }
        if !tag.isEmpty {
            ctx["type"] = tag
            if ctx["tag"] == nil { ctx["tag"] = tag }
        }
        let text = try await fetch("categoryMeta", ctx: ctx)
        guard let raw = try await parseObject("parseCategoryMeta", text: text, ctx: ctx) else { return [] }
        return objects(from: raw.arr("groups")).map(FilterGroup.from)
    }

    func hero() async throws -> [Item] {
        let ctx: JSONObject = [:]
        let text = try await fetch("hero", ctx: ctx)
        try Task.checkCancellation()
        guard let raw = try await parseObject("parseHero", text: text, ctx: ctx) else { return [] }
        try Task.checkCancellation()
        return objects(from: raw.arr("items")).compactMap { row in
            var item = Item.from(row)
            // Match Android Item.bannerUrl(): prefer extra.backdrop and fall
            // back to the cover when a source's hero row omits a separate image.
            let path = item.backdrop.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !path.isEmpty, path.utf8.count <= 4096, let url = try? resolve(path),
                  Self.isSafeMediaURL(url.absoluteString) else { return nil }
            item.extra?["backdrop"] = url.absoluteString
            return item
        }
    }

    func prefetchFeed(channel: String) async {}

    func close() {
        runtimeLock.lock()
        closed = true
        let current = runtime
        let pending = runtimeTask
        runtime = nil
        runtimeTask = nil
        runtimeLock.unlock()
        pending?.cancel()
        current?.invalidate()
        cacheLock.lock()
        detailCache.removeAll()
        detailOrder.removeAll()
        cacheLock.unlock()
    }

    // MARK: - JS plumbing

    private func withRuntime<T>(_ work: (JsRuntime) async throws -> T) async throws -> T {
        runtimeLock.lock()
        let isDisabled = disabled
        runtimeLock.unlock()
        guard !isDisabled else {
            throw SourceError("本地源不可用，请重新导入", kind: .js)
        }
        let runtime = try await runtimeInstance()
        do {
            let value = try await work(runtime)
            runtimeLock.lock()
            timeoutCount = 0
            runtimeLock.unlock()
            return value
        } catch let error as SourceError where error.kind == .timeout {
            guard !Task.isCancelled else { throw CancellationError() }
            runtime.invalidate()
            runtimeLock.lock()
            timeoutCount += 1
            if self.runtime === runtime { self.runtime = nil }
            let disable = timeoutCount >= 2
            if disable { disabled = true }
            runtimeLock.unlock()
            if disable { throw SourceError("本地源连续超时，已停用", kind: .js) }
            let fresh = try await runtimeInstance()
            do {
                let value = try await work(fresh)
                runtimeLock.lock()
                timeoutCount = 0
                runtimeLock.unlock()
                return value
            } catch let retryError as SourceError where retryError.kind == .timeout {
                guard !Task.isCancelled else { throw CancellationError() }
                fresh.invalidate()
                runtimeLock.lock()
                timeoutCount += 1
                if self.runtime === fresh { self.runtime = nil }
                let disable = timeoutCount >= 2
                if disable { disabled = true }
                runtimeLock.unlock()
                if disable { throw SourceError("本地源连续超时，已停用", kind: .js) }
                throw retryError
            } catch {
                runtimeLock.lock()
                timeoutCount = 0
                runtimeLock.unlock()
                throw error
            }
        } catch {
            // A healthy runtime returning a business/parse error still breaks
            // any consecutive-timeout streak.
            runtimeLock.lock()
            timeoutCount = 0
            runtimeLock.unlock()
            throw error
        }
    }

    private func baseCtx(cursor: String, limit: Int) -> JSONObject {
        let page = Int(cursor) ?? 1
        return [
            "page": min(500, max(1, page)),
            "cursor": cursor,
            "limit": max(1, limit),
        ]
    }

    private static func isIpBoundURL(_ raw: String) -> Bool {
        guard let url = URL(string: raw),
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let items = components.queryItems else { return false }
        return items.contains { item in
            item.name.lowercased() == "whip" && !(item.value ?? "").isEmpty
        }
    }

    /// true = edge accepts the URL, false = rejected (4xx), nil = inconclusive.
    private func probeIPBoundMedia(_ raw: String) async -> Bool? {
        guard Self.isIpBoundURL(raw), let url = URL(string: raw), Self.isSafeMediaURL(raw) else {
            return true
        }
        var headers: [String: String] = [:]
        for (key, value) in MediaRequestPolicy.shared.headers(for: url) { headers[key] = value }
        let planHeaders = meta?.directMedia == true
            ? await mediaPlaybackHeaders(for: raw) : Self.directMediaHeaders
        for (key, value) in planHeaders { headers[key] = value }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.timeoutInterval = 4
        request.setValue("bytes=0-0", forHTTPHeaderField: "Range")
        for (key, value) in headers { request.setValue(value, forHTTPHeaderField: key) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 4
        configuration.timeoutIntervalForResource = 4
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        let session = URLSession(configuration: configuration)
        defer { session.finishTasksAndInvalidate() }
        do {
            let (_, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { return nil }
            if (200...399).contains(http.statusCode) { return true }
            if (400...499).contains(http.statusCode) { return false }
            return nil
        } catch {
            return nil
        }
    }

    /// Media headers from the script's `headers()` for the media URL (V1 direct media).
    private func mediaPlaybackHeaders(for mediaURL: String) async -> [String: String] {
        var out = Self.directMediaHeaders
        guard let ctxJson = jsonStringify(["url": mediaURL]) else { return out }
        let script = (try? await withRuntime({ try await $0.headers(ctxJson: ctxJson) })) ?? [:]
        for (key, value) in script {
            let lower = key.lowercased()
            guard lower == "user-agent" || lower == "referer" || lower == "origin" else { continue }
            guard HeaderPolicy.isValidName(key), HeaderPolicy.isValidValue(value), !value.isEmpty else { continue }
            out[key] = value
        }
        return out
    }

    private func fetch(_ action: String, ctx: JSONObject) async throws -> String {
        guard meta != nil else { throw SourceError("本地源尚未初始化", kind: .js) }
        let ctxJson = jsonStringify(ctx) ?? "{}"
        let spec = try await withRuntime { try await $0.url(action: action, ctxJson: ctxJson) }
        guard !spec.url.isEmpty else {
            throw SourceError("源没有配置 \(action) 地址", kind: .unsupported)
        }
        let method = spec.method.uppercased()
        guard method == "GET" || method == "POST" else {
            throw SourceError("本地源不支持的请求方法", kind: .js)
        }
        let bodyText: String?
        if method == "POST" {
            let body = spec.body ?? ""
            guard body.utf8.count <= 256 * 1024 else {
                throw SourceError("请求体过大", kind: .js)
            }
            bodyText = body
        } else {
            guard spec.body == nil || spec.body?.isEmpty == true else {
                throw SourceError("GET 请求不能包含请求体", kind: .js)
            }
            bodyText = nil
        }
        let url = try resolve(spec.url)
        try ensureAllowed(url)
        var headerCtx = ctx
        headerCtx["url"] = url.absoluteString
        headerCtx["name"] = manifest?.name ?? record.name
        headerCtx["method"] = method
        let headerJson = jsonStringify(headerCtx) ?? "{}"
        let scriptHeaders = (try? await withRuntime { try await $0.headers(ctxJson: headerJson) }) ?? [:]

        var headers: [String: String] = [
            "User-Agent": Self.defaultUserAgent,
            "Accept": "text/html,application/json,*/*",
            "Referer": upstream + "/",
        ]
        var headerCount = 0
        var headerBytes = 0
        for (key, value) in spec.headers.merging(scriptHeaders) { $1 } {
            guard HeaderPolicy.isValidName(key), HeaderPolicy.isValidValue(value),
                  !value.isEmpty, !Self.blockedHeaders.contains(key.lowercased()),
                  headerCount < 64, headerBytes + key.utf8.count + value.utf8.count <= 32 * 1024 else { continue }
            headerCount += 1
            headerBytes += key.utf8.count + value.utf8.count
            headers[key] = value
        }
        headers["Accept-Encoding"] = "identity"

        var request = URLRequest(url: url)
        request.httpMethod = method
        for (key, value) in headers { request.setValue(value, forHTTPHeaderField: key) }
        if method == "POST" {
            if request.value(forHTTPHeaderField: "Content-Type") == nil {
                request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            }
            request.httpBody = (bodyText ?? "").data(using: .utf8)
        }
        let (data, response) = try await http.send(
            request, timeout: 30, cookieStore: cookieStore,
            retries: method == "GET" ? 2 : 0
        )
        guard (200...299).contains(response.statusCode) else {
            throw SourceError("HTTP \(response.statusCode)", code: response.statusCode, kind: .http)
        }
        if data.count > HTTPClient.maxBodyBytes {
            throw SourceError("响应过大", kind: .parse)
        }
        if data.isEmpty { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    private func parseObject(_ function: String, text: String, ctx: JSONObject) async throws -> JSONObject? {
        let ctxJson = jsonStringify(ctx) ?? "{}"
        guard let raw = try await withRuntime({
            try await $0.parse(function: function, text: text, ctxJson: ctxJson)
        }) else {
            return nil
        }
        guard let object = parseJSONObject(raw) else {
            throw SourceError("JS 解析结果不是对象", kind: .parse)
        }
        return object
    }

    private func detailOf(_ id: String) async throws -> CachedDetail {
        if let cached = cachePeek(id, ttl: 300) { return cached }
        let task: Task<CachedDetail, Error> = cacheLock.fpWithLock {
            if let existing = inflight[id] { return existing }
            let task = Task { try await self.fetchDetail(id) }
            inflight[id] = task
            return task
        }
        do {
            let value = try await task.value
            cacheLock.lock()
            inflight.removeValue(forKey: id)
            cacheLock.unlock()
            cachePut(id, value)
            return value
        } catch {
            cacheLock.lock()
            inflight.removeValue(forKey: id)
            cacheLock.unlock()
            throw error
        }
    }

    private func fetchDetail(_ id: String) async throws -> CachedDetail {
        let ctx: JSONObject = ["id": id, "item_id": id]
        let text = try await fetch("detail", ctx: ctx)
        guard let raw = try await parseObject("parseDetail", text: text, ctx: ctx) else {
            throw SourceError("详情不存在", code: 40400, kind: .business)
        }
        let itemJson = raw.obj("item") ?? raw.obj("detail") ?? raw
        let item = Item.from(itemJson)
        let lines = objects(from: raw.arr("lines"))
        let line = lines.first(where: { !objects(from: $0.arr("episodes")).isEmpty })
        let sid = (line?.str("sid")).flatMap { $0.isEmpty ? nil : $0 } ?? "1"
        var episodes: [Episode] = []
        for (index, entry) in Array(objects(from: line?.arr("episodes")).prefix(5000)).enumerated() {
            let nid = entry.str("nid").isEmpty ? entry.str("id") : entry.str("nid")
            guard !nid.isEmpty else { continue }
            let idx = entry.int("index") > 0 ? entry.int("index") : index + 1
            var extra = entry.obj("extra") ?? [:]
            extra["sid"] = sid
            extra["nid"] = nid
            episodes.append(Episode(
                id: "\(id)-\(sid)-\(nid)",
                index: idx,
                title: entry.str("title").isEmpty ? "第\(idx)集" : entry.str("title"),
                durationSec: entry.int("duration_sec"),
                extra: extra
            ))
        }
        return CachedDetail(item: item, episodes: episodes, at: Date().timeIntervalSince1970)
    }

    private func cachePeek(_ id: String, ttl: TimeInterval? = nil) -> CachedDetail? {
        cacheLock.lock()
        defer { cacheLock.unlock() }
        guard let cached = detailCache[id] else { return nil }
        if let ttl, Date().timeIntervalSince1970 - cached.at > ttl {
            detailCache.removeValue(forKey: id)
            detailOrder.removeAll { $0 == id }
            return nil
        }
        return cached
    }

    private func cachePut(_ id: String, _ value: CachedDetail) {
        cacheLock.lock()
        defer { cacheLock.unlock() }
        detailCache[id] = value
        detailOrder.removeAll { $0 == id }
        detailOrder.append(id)
        while detailOrder.count > 24 {
            let oldest = detailOrder.removeFirst()
            detailCache.removeValue(forKey: oldest)
        }
    }

    private func playbackIds(episodeId: String, itemId: String, episode: Episode?) -> (sid: String, nid: String, lineName: String) {
        if let extra = episode?.extra {
            let sid = extra.str("sid")
            let nid = extra.str("nid")
            if !nid.isEmpty {
                return (sid.isEmpty ? "1" : sid, nid, extra.str("line_name"))
            }
        }
        let prefix = "\(itemId)-"
        if episodeId.hasPrefix(prefix) {
            let rest = String(episodeId.dropFirst(prefix.count))
            if let dash = rest.firstIndex(of: "-"), dash > rest.startIndex {
                let sid = String(rest[..<dash])
                let nid = String(rest[rest.index(after: dash)...])
                if !nid.isEmpty { return (sid, nid, "") }
            }
        }
        return ("1", episodeId, "")
    }

    private func resolve(_ path: String) throws -> URL {
        guard !path.isEmpty, path.utf8.count <= 8192,
              path.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value != 0x7f }) else {
            throw SourceError("源地址无效", kind: .js)
        }
        if let absolute = URL(string: path), let scheme = absolute.scheme?.lowercased(),
           scheme == "http" || scheme == "https" {
            return absolute
        }
        guard !upstream.isEmpty, let base = URL(string: upstream + "/"),
              let url = URL(string: path, relativeTo: base)?.absoluteURL,
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else {
            throw SourceError("无法解析源地址：\(fpClamped(path, 120))", kind: .js)
        }
        return url
    }

    private func ensureAllowed(_ url: URL) throws {
        guard let host = url.host?.lowercased(), !host.isEmpty else {
            throw SourceError("源地址缺少主机", kind: .js)
        }
        guard url.user == nil, url.password == nil, url.fragment == nil,
              url.absoluteString.utf8.count <= 8192 else {
            throw SourceError("源地址格式无效", kind: .js)
        }
        guard let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else {
            throw SourceError("源地址协议无效", kind: .js)
        }
        if HostPolicy.isPrivate(host) {
            throw SourceError("本地源不允许访问内网地址", kind: .js)
        }
        var allowed = Set([upstreamHost])
        if let meta { allowed.formUnion(meta.hosts.map { $0.lowercased() }) }
        guard allowed.contains(host) else {
            throw SourceError("脚本尝试访问未授权主机：\(fpClamped(host, 120))", kind: .js)
        }
        if let upstreamScheme = URL(string: upstream)?.scheme?.lowercased(),
           upstreamScheme == "https", scheme != "https" {
            throw SourceError("本地源不允许降级到明文 HTTP", kind: .js)
        }
    }

    private static func isSafeMediaURL(_ raw: String) -> Bool {
        guard raw.utf8.count <= 4096, let url = URL(string: raw),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty,
              url.user == nil, url.password == nil, !HostPolicy.isPrivate(host) else { return false }
        return true
    }

    /// Canonical URL key for matching a script's play entry with the raw
    /// upstream row. Fragments are never sent on the wire and are dropped.
    private static func mediaKey(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.utf8.count <= 4096,
              let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty, !HostPolicy.isPrivate(host) else { return nil }
        var components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        components?.fragment = nil
        components?.scheme = scheme
        if let rawHost = components?.host {
            components?.host = rawHost.lowercased()
        }
        if let port = components?.port,
           (scheme == "https" && port == 443) || (scheme == "http" && port == 80) {
            components?.port = nil
        }
        return components?.url?.absoluteString ?? url.absoluteString
    }

    private static func looksLikeHLS(url: String, container: String, mime: String) -> Bool {
        let rawMime = mime.lowercased()
        if rawMime.contains("mpegurl") || rawMime.contains("m3u8") { return true }
        if ["hls", "m3u8"].contains(container.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()) {
            return true
        }
        guard let components = URL(string: url) else { return false }
        return components.path.lowercased().hasSuffix(".m3u8")
    }

    /// Host-owned request header for V1 direct media. Mirrors the Android
    /// host's fixed media UA so both clients present the same client shape to
    /// CDNs; scripts cannot override it.
    private static let directMediaHeaders: [String: String] = [
        "User-Agent": "com.phoenix.read/74532 (Linux; U; Android 10; zh_CN; MI 8 SE; Build/QKQ1.190828.002;tt-ok/3.12.13.20)",
    ]

    private static let blockedHeaders: Set<String> = [
        "host", "connection", "content-length", "transfer-encoding", "upgrade",
        "keep-alive", "proxy-connection", "proxy-authenticate", "proxy-authorization",
        "te", "trailer",
    ]

    private static let defaultUserAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
}

private extension NSLock {
    func fpWithLock<T>(_ body: () throws -> T) rethrows -> T {
        lock()
        defer { unlock() }
        return try body()
    }
}
