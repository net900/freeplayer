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

final class LocalJsV2Source: SourceAdapter {
    private static let catalog: Set<String> = [Cap.search, Cap.detail, Cap.episodes,
                                               Cap.category, Cap.categoryMeta]
    private static let timeoutSeconds = 8
    private static let maxRequests = 4

    private let pilot: LocalJsV2Pilot
    private let fixtureOrigin: LocalJsV2Origin?
    private let lock = NSLock()
    private var loaded: (manifest: SourceManifest, declared: Set<String>)?
    private var closed = false

    var record: SourceRecord { pilot.record }
    var manifest: SourceManifest? { locked { loaded?.manifest } }
    var capabilities: Set<String> { manifest?.capabilities ?? [] }
    let uiManifest = UIManifest.empty
    let account = AccountUser.guest

    convenience init(pilot: LocalJsV2Pilot) { self.init(pilot: pilot, fixtureOrigin: nil) }

    private init(pilot: LocalJsV2Pilot, fixtureOrigin: LocalJsV2Origin?) {
        self.pilot = pilot
        self.fixtureOrigin = fixtureOrigin
    }

    /// The transport supplied here must replay fixtures without networking.
    /// The only plan this mode can produce is for the reserved synthetic origin.
    static func directFixture(trustedScript: String, replay: LocalJsV2Transport) throws -> LocalJsV2Source {
        let origin = try LocalJsV2Origin("https://direct-fixture.invalid")
        let pilot = try LocalJsV2Pilot(id: "direct-v2-pilot", name: "直连播放 V2 样板",
                                       trustedScript: trustedScript, origins: [origin], transport: replay)
        return Self(pilot: pilot, fixtureOrigin: origin)
    }

    func load() async throws {
        try checkOpen()
        let raw = try await LocalJsV2Runtime.shared.evaluate(pilot.script, action: "manifest",
                                                            by: .now() + .seconds(Self.timeoutSeconds))
        guard raw["id"] as? String == record.id, raw["protocol"] as? String == "2",
              let name = raw["name"] as? String, !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              name.utf8.count <= 256, let caps = raw["capabilities"] as? [String], caps.count <= 32,
              caps.allSatisfy({ !$0.isEmpty && $0.utf8.count <= 64 }) else {
            throw SourceError("V2 manifest 无效或与宿主注册不符", kind: .parse)
        }
        let declared = Set(caps)
        let visible = declared.intersection(Self.catalog)
        guard !visible.isEmpty || (fixtureOrigin != nil && declared.contains(Cap.play)) else {
            throw SourceError.unsupported("V2 pilot capabilities")
        }
        // Never feed plugin-provided auth, endpoints, icons, or other UI metadata
        // into legacy model readers that might trigger additional network I/O.
        let manifest = SourceManifest.from(["id": record.id, "name": name, "protocol": "2",
                                            "capabilities": visible.sorted()])
        try locked {
            guard !closed else { throw CancellationError() }
            loaded = (manifest, declared)
        }
    }

    func search(q: String, cursor: String, limit: Int, tabType: Int) async throws -> ItemPage {
        guard q.utf8.count <= 512, cursor.utf8.count <= 1024, (1...100).contains(limit) else {
            throw SourceError("V2 搜索参数无效", code: 400)
        }
        let data = try await run(Cap.search, args: ["q": q, "cursor": cursor, "limit": limit])
        let items = try Self.rows(data, limit: 500).map(item)
        return ItemPage(items: items, next: try Self.nextCursor(data, after: cursor),
                        total: Self.integer(data["total"]).flatMap(Int.init(exactly:)) ?? 0)
    }

    func detail(id: String) async throws -> Item {
        try Self.validateID(id)
        let data = try await run(Cap.detail, args: ["item_id": id])
        let result = try item(data)
        guard result.id == id else { throw Self.invalidResult }
        return result
    }

    func episodes(id: String, cursor: String) async throws -> EpisodePage {
        try Self.validateID(id)
        guard cursor.utf8.count <= 1024 else { throw SourceError("V2 分集参数无效", code: 400) }
        let data = try await run(Cap.episodes, args: ["item_id": id, "cursor": cursor])
        guard data["item_id"] as? String == id else { throw Self.invalidResult }
        let episodes = try Self.rows(data, limit: 5000).map { row -> Episode in
            let id = try Self.identifier(row, alias: "episode_id")
            guard let index = Self.integer(row["index"]).flatMap(Int.init(exactly:)), index >= 0 else {
                throw Self.invalidResult
            }
            let seconds = Self.integer(row["duration_sec"]) ?? (Self.integer(row["duration_ms"]) ?? 0) / 1000
            guard let duration = Int(exactly: seconds), duration >= 0 else { throw Self.invalidResult }
            return Episode(id: id, index: index, title: row["title"] as? String ?? "",
                           durationSec: duration, extra: nil)
        }
        return EpisodePage(episodes: episodes, next: try Self.nextCursor(data, after: cursor))
    }

    // Category selectors are passed as a free-form map so new server rows
    // (content_type/update_status/category_dim_art_style/...) need no host
    // release. Legacy scripts still receive params/tag/cursor/limit.
    func category(params: [String: String], cursor: String, limit: Int) async throws -> ItemPage {
        guard cursor.utf8.count <= 16_384, (1...100).contains(limit) else {
            throw SourceError("V2 分类参数无效", code: 400)
        }
        let data = try await run(Cap.category, args: [
            "params": params, "tag": params["tag"] ?? "", "cursor": cursor, "limit": limit,
        ])
        let items = try Self.rows(data, limit: 500).map(item)
        return ItemPage(items: items, next: try Self.nextCursor(data, after: cursor),
                        total: Self.integer(data["total"]).flatMap(Int.init(exactly:)) ?? 0)
    }

    func categoryMeta(tag: String) async throws -> [FilterGroup] {
        try await categoryMeta(tag: tag, params: tag.isEmpty ? [:] : ["tag": tag, "type": tag])
    }

    func categoryMeta(tag: String, params: [String: String]) async throws -> [FilterGroup] {
        var args: JSONObject = ["tag": tag, "params": params]
        for (key, value) in params where !value.isEmpty { args[key] = value }
        args["tag"] = tag
        let data = try await run(Cap.categoryMeta, args: args)
        return objects(from: data.arr("groups")).prefix(64).map(FilterGroup.from)
    }

    // Do not implement SourceAdapter.play: AVPlayer performs its own network
    // I/O and does not enforce our URLSession redirect and credential policy.
    // This is only a typed, offline validation path; the player never sees it.
    func resolveDirectFixturePlan(_ request: PlayRequest, now: Date? = nil) async throws -> MediaPlan {
        guard let origin = fixtureOrigin, !request.transcode else { throw SourceError.unsupported(Cap.play) }
        try Self.validateID(request.itemId)
        try Self.validateID(request.episodeId)
        guard request.quality.utf8.count <= 64, (0...4320).contains(request.maxHeight) else {
            throw SourceError("V2 播放参数无效", code: 400)
        }
        let data = try await run(Cap.play, args: [
            "item_id": request.itemId, "episode_id": request.episodeId, "quality": request.quality,
            "max_height": request.maxHeight, "prewarm": request.prewarm,
            "skip_warm": request.skipWarm, "preview": request.preview
        ])
        return try Self.makeFixturePlan(data, request: request, sourceID: record.id,
                                        origin: origin, now: now ?? Date())
    }

    func close() {
        locked { closed = true; loaded = nil }
    }

    private func checkOpen() throws {
        try Task.checkCancellation()
        if locked({ closed }) { throw CancellationError() }
    }

    private func run(_ operation: String, args: JSONObject) async throws -> JSONObject {
        try checkOpen()
        let allowed = locked {
            loaded?.manifest.capabilities.contains(operation) == true ||
                (operation == Cap.play && fixtureOrigin != nil && loaded?.declared.contains(operation) == true)
        }
        guard allowed else { throw SourceError.unsupported(operation) }
        let deadline = DispatchTime.now() + .seconds(Self.timeoutSeconds)
        let runtime = LocalJsV2Runtime.shared
        var step = try await runtime.evaluate(pilot.script, action: "start",
                                              input: ["operation": operation, "args": args], by: deadline)
        var count = 0
        while true {
            try checkOpen()
            let now = DispatchTime.now()
            guard now < deadline else { throw SourceError("V2 调用超时", kind: .timeout) }
            switch step["type"] as? String {
            case "result":
                guard let data = step["data"] as? JSONObject else { throw Self.invalidResult }
                return data
            case "error":
                guard let code = step["code"] as? String, let message = step["message"] as? String,
                      !code.isEmpty, code.utf8.count <= 64, !message.isEmpty,
                      message.utf8.count <= 512 else { throw Self.invalidResult }
                let status = ["bad_request": 400, "not_found": 404, "unsupported": 501][code] ?? 0
                throw SourceError(message, code: status, kind: code == "unsupported" ? .unsupported : .business)
            case "http":
                guard count < Self.maxRequests else { throw SourceError("V2 HTTP 请求次数超限", kind: .http) }
                guard let request = step["request"] as? JSONObject, let state = step["state"] as? JSONObject else {
                    throw Self.invalidResult
                }
                let outgoing = try LocalJsV2HTTPRequest(request, origins: pilot.origins)
                try checkOpen()
                let sendingAt = DispatchTime.now()
                guard sendingAt < deadline else { throw SourceError("V2 调用超时", kind: .timeout) }
                count += 1
                let remaining = Double(deadline.uptimeNanoseconds - sendingAt.uptimeNanoseconds) / 1_000_000_000
                let response = try await pilot.transport.send(outgoing, min(remaining, 4))
                try checkOpen()
                try response.validate()
                let reply: JSONObject = ["status": response.status, "body": response.body]
                step = try await runtime.evaluate(pilot.script, action: "resume",
                                                  input: ["state": state, "response": reply], by: deadline)
            default:
                throw Self.invalidResult
            }
        }
    }

    private func item(_ row: JSONObject) throws -> Item {
        let id = try Self.identifier(row, alias: "item_id")
        guard let title = row["title"] as? String, !title.isEmpty,
              row["source"] == nil || row["source"] as? String == record.id else { throw Self.invalidResult }
        // Existing image loaders are not scoped to this pilot's transport. Drop
        // network artwork and arbitrary extra fields rather than bypass policy.
        let count = Self.integer(row["episode_count"]).flatMap(Int.init(exactly:)) ?? 0
        return Item(id: id, title: title, cover: "", description: row["description"] as? String ?? "",
                    type: row["type"] as? String ?? "", updatedAt: "",
                    episodeCount: min(1_000_000, max(0, count)), badges: [], tags: [], extra: nil)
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
        guard Set(decryption.keys) == ["required", "location", "scheme"], boolean(decryption["required"]) == false,
              decryption["location"] as? String == "none", decryption["scheme"] as? String == "none" else {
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
                          codec: "h264", container: "mp4", url: url.absoluteString, mimeType: "video/mp4", extra: nil)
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

    private static var invalidResult: SourceError { SourceError("V2 结果结构无效", kind: .parse) }

    private static func rows(_ data: JSONObject, limit: Int) throws -> [JSONObject] {
        guard let rows = data["items"] as? [JSONObject], rows.count <= limit else { throw invalidResult }
        return rows
    }

    private static func nextCursor(_ data: JSONObject, after cursor: String) throws -> String {
        guard let more = boolean(data["has_more"]) else { throw invalidResult }
        if !more { return "" }
        guard let next = data["next_cursor"] as? String, !next.isEmpty, next.utf8.count <= 1024,
              next != cursor else { throw invalidResult }
        return next
    }

    private static func identifier(_ row: JSONObject, alias: String) throws -> String {
        guard let id = (row["id"] ?? row[alias]) as? String, !id.isEmpty, id.utf8.count <= 512,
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

    private func locked<T>(_ body: () throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try body()
    }
}
