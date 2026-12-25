import Foundation
import Combine

enum SourceStatus: Equatable {
    case idle
    case loading
    case ready
    case needsRemoteGateway
    case error(String)

    var isLoading: Bool { self == .loading }
    var isReady: Bool { self == .ready }
    var message: String {
        switch self {
        case .error(let message): return message
        case .needsRemoteGateway: return "红果需要远程网关"
        case .loading: return "正在连接内容源…"
        case .ready: return "已连接"
        case .idle: return ""
        }
    }
}

/// Owns the installed source list and exactly one active adapter. All screens
/// read capabilities and UI metadata from the active adapter; switching a
/// source is the only way content changes.
@MainActor
final class SourceRegistry: ObservableObject {
    @Published private(set) var sources: [SourceRecord] = []
    @Published private(set) var active: (any SourceAdapter)?
    @Published private(set) var activeRecord: SourceRecord?
    @Published private(set) var status: SourceStatus = .idle
    @Published private(set) var account: AccountUser = .guest {
        didSet {
            if oldValue.loggedIn != account.loggedIn || oldValue.userId != account.userId {
                hongguoFavoriteChanges = [:]
                hongguoFavoriteRequests = [:]
            }
        }
    }
    @Published private(set) var hongguoFavoriteChanges: [String: Bool] = [:]
    @Published private(set) var hongguoFavoriteRequests: [String: UUID] = [:]

    private let store: SourceStore
    private let settings: SettingsStore
    private let library: LibraryStore
    private let http: HTTPClient
    private var generation = 0
    private var activeV2Pilot: LocalJsV2Pilot?

    init(store: SourceStore, settings: SettingsStore, library: LibraryStore, http: HTTPClient) {
        self.store = store
        self.settings = settings
        self.library = library
        self.http = http
    }

    var capabilities: Set<String> { active?.capabilities ?? [] }
    var sourceId: String { activeRecord?.id ?? "" }
    var isReady: Bool { active != nil && status == .ready }

    var activeManifest: SourceManifest? { active?.manifest }

    func supports(_ capability: String) -> Bool {
        capabilities.has(capability)
    }

    func supportsAny(_ list: [String]) -> Bool {
        capabilities.hasAny(list)
    }

    func recordState(_ record: SourceRecord) -> SourceStatus {
        if record.id == activeRecord?.id { return status }
        if record.needsRemoteGateway { return .needsRemoteGateway }
        return .idle
    }

    func start() async {
        do {
            try await store.seedBuiltins()
            await refreshList()
            let preferred = settings.settings.activeSourceId
            let enabled = sources.filter(\.enabled)
            let target = enabled.first(where: { $0.id == preferred })
                ?? enabled.first(where: { $0.id == "jiguang" })
                ?? enabled.first(where: { $0.id == "hongguo" && !$0.needsRemoteGateway })
                ?? enabled.first
            if let target {
                await select(target.id, persist: true)
            } else {
                status = .idle
            }
        } catch {
            status = .error(Self.friendly(error))
        }
    }

    func recordedBaseUrl(for id: String) async -> String {
        (try? await store.find(id))?.baseUrl ?? ""
    }

    func refreshList() async {
        do {
            sources = try await store.all()
            if activeV2Pilot == nil, let current = activeRecord,
               let fresh = sources.first(where: { $0.id == current.id }) {
                activeRecord = fresh
            }
        } catch {
            status = .error(Self.friendly(error))
        }
    }

    func select(_ id: String, persist: Bool = true) async {
        generation += 1
        let myGeneration = generation
        let found = try? await store.find(id)
        guard myGeneration == generation else { return }
        guard let record = found else {
            status = .error("内容源不存在")
            return
        }
        await activate(record, persist: persist, generation: myGeneration)
    }

    /// Explicit opt-in for trusted host-provided code. It is never seeded,
    /// written to SQLite, or reconstructed from an installed source record.
    func selectTrustedV2Pilot(_ pilot: LocalJsV2Pilot) async {
        generation += 1
        let myGeneration = generation
        do {
            let existing = try await store.find(pilot.record.id)
            guard myGeneration == generation else { return }
            guard existing == nil, pilot.record.id != "jiguang", pilot.record.id != "hongguo" else {
                status = .error("V2 试点 ID 与已安装源冲突")
                return
            }
            await activate(pilot.record, persist: false, generation: myGeneration, pilot: pilot)
        } catch {
            if myGeneration == generation { status = .error(Self.friendly(error)) }
        }
    }

    private func activate(_ record: SourceRecord, persist: Bool, generation myGeneration: Int,
                          pilot: LocalJsV2Pilot? = nil) async {
        closeActive()
        guard record.enabled else {
            active = nil
            activeRecord = record
            status = .error("该内容源已禁用")
            return
        }
        activeV2Pilot = pilot
        account = .guest
        activeRecord = record

        if record.kind == .gateway && record.needsRemoteGateway {
            active = nil
            status = .needsRemoteGateway
            return
        }

        status = .loading
        let adapter: any SourceAdapter
        do {
            if let pilot { adapter = LocalJsV2Source(pilot: pilot) }
            else { adapter = try await makeAdapter(record) }
        } catch {
            if myGeneration == generation {
                active = nil
                status = .error(Self.friendly(error))
            }
            return
        }
        do {
            try await adapter.load()
        } catch {
            adapter.close()
            if myGeneration == generation {
                active = nil
                status = .error(Self.friendly(error))
            }
            return
        }
        if myGeneration != generation {
            adapter.close()
            return
        }
        active = adapter
        account = adapter.account
        status = .ready
        if persist {
            settings.setActiveSource(record.id)
        }
        await refreshList()
        if myGeneration == generation, pilot == nil,
           let fresh = sources.first(where: { $0.id == record.id }) {
            activeRecord = fresh
        }
    }

    func reloadActive() async {
        if let pilot = activeV2Pilot {
            await selectTrustedV2Pilot(pilot)
        } else if let id = activeRecord?.id {
            await select(id, persist: false)
        }
    }

    func refreshAccount() async {
        guard let active, active.supports(Cap.auth) else {
            account = .guest
            return
        }
        let refreshed = try? await active.accountInfo()
        guard !Task.isCancelled, let current = self.active, current === active else { return }
        // Preserve the adapter's last known account on a transient /auth/me
        // failure instead of flashing the user as logged out.
        account = refreshed ?? active.account
    }

    /// Adopt an already-verified account carried by a login-status response.
    func acceptLoggedInUser(_ user: AccountUser) {
        guard let active, user.loggedIn else { return }
        account = user
        _ = active
    }

    /// A browser session is only a signal to query /auth/me on the same source.
    func reconcileBrowserSmsAccount(for source: any SourceAdapter) async throws -> Bool {
        guard let active, active === source, isReady else { return false }
        let verified = try await source.browserSmsAccount()
        try Task.checkCancellation()
        guard let current = self.active, current === source, isReady, verified.loggedIn else { return false }
        account = verified
        return true
    }

    func onLoggedOut() {
        account = .guest
    }

    func closeActive() {
        active?.close()
        active = nil
        activeV2Pilot = nil
        account = .guest
        hongguoFavoriteChanges = [:]
        hongguoFavoriteRequests = [:]
    }

    func isHongguoFavorite(_ item: Item) -> Bool {
        account.loggedIn && (hongguoFavoriteChanges[item.id] ?? item.extraBool("favorited"))
    }

    func setHongguoFavorite(source: any SourceAdapter, itemId: String, favorite: Bool) async throws -> Bool {
        try await updateHongguoFavorite(source: source, item: .minimal(id: itemId, title: ""), target: favorite) != nil
    }

    func toggleHongguoFavorite(source: any SourceAdapter, item: Item, toast: ToastCenter) async {
        do {
            if let target = try await updateHongguoFavorite(source: source, item: item, target: nil) {
                toast.show(target ? "已收藏" : "已取消收藏")
            }
        } catch {
            toast.show((error as? SourceError)?.message ?? "云端收藏更新失败，请重试")
        }
    }

    private func updateHongguoFavorite(source: any SourceAdapter, item: Item, target: Bool?) async throws -> Bool? {
        let id = item.id
        guard let active, active === source, source.supportsHongguoCloudCollections,
              account.loggedIn, !id.isEmpty, hongguoFavoriteRequests[id] == nil else { return nil }
        let requestID = UUID()
        hongguoFavoriteRequests[id] = requestID
        defer {
            if hongguoFavoriteRequests[id] == requestID { hongguoFavoriteRequests[id] = nil }
        }
        do {
            let favorite: Bool
            if let target { favorite = target }
            else if let saved = hongguoFavoriteChanges[id] ?? item.extra?.optionalBool("favorited") { favorite = !saved }
            else {
                // Older/partial items may omit the account flag. Consult the cloud,
                // never the preexisting SQLite row, before toggling an unknown state.
                var cursor = ""
                var seen = Set<String>()
                var found = false
                while seen.insert(cursor).inserted {
                    let page = try await source.favorites(cursor: cursor, limit: 50)
                    guard hongguoFavoriteRequests[id] == requestID, !Task.isCancelled else { return nil }
                    found = page.items.contains { $0.id == id }
                    if found || page.next.isEmpty { break }
                    cursor = page.next
                }
                favorite = !found
            }
            guard hongguoFavoriteRequests[id] == requestID, !Task.isCancelled else { return nil }
            try await source.setFavorite(itemId: id, favorite: favorite)
            guard hongguoFavoriteRequests[id] == requestID else { return nil }
            hongguoFavoriteChanges[id] = favorite
            return favorite
        } catch {
            guard hongguoFavoriteRequests[id] == requestID, !Task.isCancelled else { return nil }
            throw error
        }
    }

    // MARK: - adding sources

    func gatewayManifests(url: String) async throws -> [SourceManifest] {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw SourceError("地址不能为空") }
        guard trimmed.lowercased().hasPrefix("https://") else {
            throw SourceError("iOS 仅支持 HTTPS 远程网关")
        }
        let client = try ProtocolClient(baseUrl: trimmed, clientId: settings.settings.clientId, http: http)
        _ = try await client.meta()
        let manifests = try await client.sources()
        guard !manifests.isEmpty else {
            throw SourceError("该地址没有返回 SourceProtocol 源")
        }
        return manifests
    }

    func configureHongguo(url: String) async throws -> SourceManifest {
        let manifests = try await gatewayManifests(url: url)
        guard let manifest = manifests.first else {
            throw SourceError("该地址没有返回 SourceProtocol 源")
        }
        guard var record = try await store.find("hongguo") else {
            throw SourceError("内置源缺失，请重装应用")
        }
        record.baseUrl = url.trimmingCharacters(in: .whitespacesAndNewlines)
        record.name = manifest.name.isEmpty ? record.name : manifest.name
        record.packageVersion = manifest.version
        record.manifestJson = manifest.raw.flatMap { jsonStringify($0) } ?? ""
        try await store.upsert(record)
        await refreshList()
        return manifest
    }

    @discardableResult
    func addProtocol(url: String) async throws -> SourceRecord {
        let manifests = try await gatewayManifests(url: url)
        guard let manifest = manifests.first else {
            throw SourceError("该地址没有返回 SourceProtocol 源")
        }
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        let declaredId = manifest.id.trimmingCharacters(in: .whitespacesAndNewlines)
        let validId = declaredId.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#,
                                       options: .regularExpression) != nil
        let fallbackId = "gateway-\(fpSHA256(Data(trimmed.utf8)).prefix(12))"
        var recordId = validId ? declaredId : fallbackId
        let existing = try? await store.find(recordId)
        if existing != nil {
            recordId = "\(recordId)_\(Int(Date().timeIntervalSince1970) % 100000)"
        }
        let record = SourceRecord(
            id: recordId,
            name: manifest.name.isEmpty ? manifest.id : manifest.name,
            kind: .protocolSource,
            baseUrl: trimmed,
            packageVersion: manifest.version,
            builtin: false,
            order: (sources.map(\.order).max() ?? 1) + 1,
            manifestJson: manifest.raw.flatMap { jsonStringify($0) } ?? ""
        )
        try await store.upsert(record)
        await refreshList()
        return record
    }

    func probeLocalJs(script: String) async throws -> SourceManifest {
        guard script.utf8.count <= 2 * 1024 * 1024 else {
            throw SourceError("JS 源过大（上限 2 MB）")
        }
        let probe = LocalJsSource(
            record: SourceRecord(id: "probe", name: "预览", kind: .localJs),
            script: script, http: http, onRecordChanged: { _ in }
        )
        do {
            try await probe.load()
            guard let manifest = probe.manifest else {
                throw SourceError("脚本没有返回 manifest", kind: .js)
            }
            probe.close()
            return manifest
        } catch {
            probe.close()
            throw error
        }
    }

    @discardableResult
    func addLocalJs(script: String, packageUrl: String = "", replace: Bool = false) async throws -> SourceRecord {
        guard script.utf8.count <= 2 * 1024 * 1024 else {
            throw SourceError("JS 源过大（上限 2 MB）")
        }
        let manifest = try await probeLocalJs(script: script)
        let baseId = manifest.id.isEmpty
            ? "js-\(Int(Date().timeIntervalSince1970) % 100000)" : manifest.id
        if baseId == "jiguang" || baseId == "hongguo" {
            throw SourceError("源 id 与内置源冲突，请修改脚本 id", kind: .business)
        }
        let existing = try await store.find(baseId)
        if existing?.builtin == true {
            throw SourceError("内置源不能替换，可在源管理中禁用", kind: .business)
        }
        if existing != nil && !replace {
            throw SourceError("同 id 的源已安装")
        }
        let recordId = existing?.id ?? baseId
        guard recordId.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#,
                             options: .regularExpression) != nil else {
            throw SourceError("源 id 无效", kind: .js)
        }
        let directory = AppPaths.jsSourceDirectory
        let file = directory.appendingPathComponent("\(recordId).js")
        do {
            try Data(script.utf8).write(to: file, options: .atomic)
        } catch {
            throw SourceError("写入源文件失败：\(error.localizedDescription)")
        }
        let previous = existing
        let record = SourceRecord(
            id: recordId,
            name: manifest.name.isEmpty ? recordId : manifest.name,
            kind: .localJs,
            jsPath: file.path,
            packageUrl: packageUrl,
            packageSha256: fpSHA256(Data(script.utf8)),
            packageVersion: manifest.version,
            builtin: previous?.builtin ?? false,
            enabled: true,
            order: previous?.order ?? ((sources.map(\.order).max() ?? 1) + 1),
            manifestJson: manifest.raw.flatMap { jsonStringify($0) } ?? ""
        )
        do {
            try await store.upsert(record)
        } catch {
            if previous == nil { try? FileManager.default.removeItem(at: file) }
            throw error
        }
        await refreshList()
        return record
    }

    func deleteSource(_ id: String) async throws {
        guard let record = try await store.find(id) else {
            throw SourceError("源不存在")
        }
        guard !record.builtin else {
            throw SourceError("内置源不能删除，可在源管理中禁用")
        }
        if activeRecord?.id == id {
            closeActive()
            activeRecord = nil
        }
        if !record.jsPath.isEmpty {
            let target = URL(fileURLWithPath: record.jsPath).standardizedFileURL
            if Self.isInsideSourcesDirectory(target) {
                try? FileManager.default.removeItem(at: target)
            }
        } else if record.isLocalJs,
                  id.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil {
            let path = AppPaths.jsSourceDirectory.appendingPathComponent("\(id).js")
            try? FileManager.default.removeItem(at: path)
        }
        try await store.delete(id)
        try? await library.deleteSourceData(sourceId: id)
        CredentialStore.delete(sourceId: id)
        await refreshList()
        if activeRecord == nil {
            if let next = sources.first(where: { $0.enabled && !$0.needsRemoteGateway }) ?? sources.first(where: \.enabled) {
                await select(next.id, persist: true)
            } else {
                status = .idle
            }
        }
    }

    func setEnabled(_ id: String, enabled: Bool) async throws {
        guard let record = try await store.find(id) else { return }
        if !enabled {
            let enabledCount = sources.filter(\.enabled).count
            if record.enabled && enabledCount <= 1 {
                throw SourceError("至少保留一个启用的内容源")
            }
        }
        var updated = record
        updated.enabled = enabled
        try await store.upsert(updated)
        await refreshList()
        if !enabled && activeRecord?.id == id {
            closeActive()
            activeRecord = nil
            if let next = sources.first(where: { $0.enabled && !$0.needsRemoteGateway }) ?? sources.first(where: \.enabled) {
                await select(next.id, persist: true)
            } else {
                status = .idle
            }
        }
    }

    // MARK: - internals

    private func makeAdapter(_ record: SourceRecord) async throws -> any SourceAdapter {
        let onChange: (SourceRecord) -> Void = { [weak self] updated in
            Task { @MainActor in
                await self?.persistAdapterRecord(updated)
            }
        }
        switch record.kind {
        case .gateway, .protocolSource:
            guard !record.baseUrl.isEmpty else {
                throw SourceError("需要远程网关")
            }
            return ProtocolSource(
                record: record, http: http,
                clientId: settings.settings.clientId, onRecordChanged: onChange
            )
        case .localJs:
            guard let script = await loadScript(record) else {
                throw SourceError("本地 JS 源文件缺失")
            }
            return LocalJsSource(record: record, script: script, http: http, onRecordChanged: onChange)
        }
    }

    /// Local sources can be up to 2 MB; read them off the main thread so
    /// switching/starting a source does not stall the first frame.
    private func loadScript(_ record: SourceRecord) async -> String? {
        let jsPath = record.jsPath
        let jsAsset = record.jsAsset
        return await Task.detached(priority: .userInitiated) {
            if !jsPath.isEmpty {
                let target = URL(fileURLWithPath: jsPath).standardizedFileURL
                if Self.isInsideSourcesDirectory(target),
                   let values = try? target.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                   values.isRegularFile == true,
                   let size = values.fileSize, size > 0, size <= 2 * 1024 * 1024,
                   let text = try? String(contentsOf: target, encoding: .utf8),
                   text.utf8.count <= 2 * 1024 * 1024 {
                    return text
                }
            }
            if !jsAsset.isEmpty,
               jsAsset.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil {
                let name = (jsAsset as NSString).deletingPathExtension
                if let url = Bundle.main.url(forResource: name, withExtension: "js"),
                   let values = try? url.resourceValues(forKeys: [.fileSizeKey]),
                   let size = values.fileSize, size > 0, size <= 2 * 1024 * 1024,
                   let text = try? String(contentsOf: url, encoding: .utf8) {
                    return text
                }
                if let path = Bundle.main.path(forResource: jsAsset, ofType: nil),
                   let text = try? String(contentsOfFile: path, encoding: .utf8),
                   text.utf8.count <= 2 * 1024 * 1024 {
                    return text
                }
            }
            return nil
        }.value
    }

    /// Stored script paths must remain inside the app's private sources directory.
    private nonisolated static func isInsideSourcesDirectory(_ url: URL) -> Bool {
        let directory = AppPaths.jsSourceDirectory.standardizedFileURL.path
        return url.standardizedFileURL.path.hasPrefix(directory + "/")
    }

    private func persistAdapterRecord(_ updated: SourceRecord) async {
        do {
            try await store.upsert(updated)
            await refreshList()
            if activeRecord?.id == updated.id {
                activeRecord = updated
            }
        } catch {
            // Persistence failures must not break playback; the next refresh
            // will re-read the database.
        }
    }

    private static func friendly(_ error: Error) -> String {
        if let source = error as? SourceError { return source.message }
        return error.localizedDescription.isEmpty ? "内容源初始化失败" : error.localizedDescription
    }
}

extension SourceRegistry {
    /// Sources that can be presented in the switcher; disabled builtins stay in
    /// management but not in the everyday list.
    var enabledSources: [SourceRecord] {
        sources.filter(\.enabled)
    }
}