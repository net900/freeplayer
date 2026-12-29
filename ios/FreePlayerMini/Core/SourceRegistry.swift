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
        case .needsRemoteGateway: return "需要远程网关"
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
    @Published private(set) var needsStartupChoice = false
    @Published var officialPickerPresented = false
    @Published private(set) var account: AccountUser = .guest {
        didSet {
            if oldValue.loggedIn != account.loggedIn || oldValue.userId != account.userId {
                cloudFavoriteChanges = [:]
                cloudFavoriteRequests = [:]
                cloudFavoriteIds = []
            }
        }
    }
    @Published private(set) var cloudFavoriteChanges: [String: Bool] = [:]
    @Published private(set) var cloudFavoriteRequests: [String: UUID] = [:]
    @Published private(set) var cloudFavoriteIds: Set<String> = []

    private let store: SourceStore
    private let settings: SettingsStore
    private let library: LibraryStore
    private let http: HTTPClient
    private var generation = 0
    private var activeV2Pilot: LocalJsV2Pilot?
    private var recommendedCache: [RecommendedSource] = []
    private var recommendedAt: TimeInterval = 0
    private var uiTestAdapters: [String: any SourceAdapter] = [:]
    private static let recommendedEndpoint = URL(string: "https://freeplayer.8a5.cn/api/sources?featured=1")!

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
        SourceManifest.matches(capability: capability, in: capabilities)
    }

    func supportsAny(_ list: [String]) -> Bool {
        list.contains { supports($0) }
    }

    func recordState(_ record: SourceRecord) -> SourceStatus {
        if record.id == activeRecord?.id { return status }
        if record.needsRemoteGateway { return .needsRemoteGateway }
        return .idle
    }

    func start() async {
        do {
            try await migrateLegacyBuiltins()
            await refreshList()
            migrateExistingChoiceIfNeeded()
            let prefs = settings.settings
            let target = startupSource(
                id: prefs.activeSourceId,
                chosen: prefs.sourceChosen,
                records: sources,
                hiddenAdvancedMode: prefs.hiddenAdvancedMode
            )
            needsStartupChoice = target == nil
            if let target {
                officialPickerPresented = false
                await select(target, persist: true, chosen: false)
            } else {
                status = .idle
            }
        } catch {
            status = .error(Self.friendly(error))
        }
    }

    /// Older iOS builds seeded sources without a `sourceChosen` flag. Keep those
    /// already-installed records usable after upgrade; a fresh install stays empty.
    private func migrateExistingChoiceIfNeeded() {
        guard !settings.settings.sourceChosen else { return }
        let installed = sources.filter(\.enabled)
        guard !installed.isEmpty else { return }
        let preferred = settings.settings.activeSourceId
        let visible = installed.filter { settings.settings.hiddenAdvancedMode || !$0.isAdultSource }
        if let target = visible.first(where: { $0.id == preferred }) ?? visible.first ?? installed.first {
            settings.setChosenSource(target.id)
        }
    }

    func syncAdultVisibility() async {
        await refreshList()
        let allowAdult = settings.settings.hiddenAdvancedMode
        if let current = activeRecord, !current.isVisibleWhen(allowAdult) {
            closeActive()
            activeRecord = nil
            status = .idle
            if let fallback = startupSource(
                id: settings.settings.activeSourceId,
                chosen: true,
                records: sources,
                hiddenAdvancedMode: allowAdult
            ) {
                settings.setChosenSource(fallback)
                needsStartupChoice = false
                await select(fallback, persist: true, chosen: false)
            } else {
                settings.clearChosenSource()
                needsStartupChoice = true
                officialPickerPresented = true
            }
        } else if enabledSources.isEmpty {
            needsStartupChoice = active == nil
        }
    }

    func presentOfficialPicker() {
        officialPickerPresented = true
        Task { try? await fetchRecommended() }
    }

    /// Remove retired V1 local-gateway / DLL rows and built-in placeholders.
    /// A previously selected, locally valid built-in JS file is retained as a
    /// normal installed source; everything else is removed.
    private func migrateLegacyBuiltins() async throws {
        let records = try await store.all()
        var removedActive = false
        for record in records {
            if isLegacyLocalGatewayRecord(record) {
                try await store.delete(record.id)
                if record.isLocalJs { Self.removeOwnedScript(record) }
                if settings.settings.activeSourceId == record.id { removedActive = true }
            } else if record.builtin {
                let fileValid: Bool
                if !record.jsPath.isEmpty,
                   let values = try? URL(fileURLWithPath: record.jsPath)
                    .resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                   values.isRegularFile == true, let size = values.fileSize,
                   size > 0, size <= 2 * 1024 * 1024 {
                    fileValid = true
                } else {
                    fileValid = !record.jsAsset.isEmpty
                }
                let keep = record.enabled && fileValid && settings.settings.activeSourceId == record.id
                if keep {
                    var updated = record
                    updated.builtin = false
                    try await store.upsert(updated)
                } else {
                    try await store.delete(record.id)
                    if record.isLocalJs { Self.removeOwnedScript(record) }
                    if settings.settings.activeSourceId == record.id { removedActive = true }
                }
            }
        }
        if removedActive { settings.setActiveSource("") }
    }

    func recordedBaseUrl(for id: String) async -> String {
        (try? await store.find(id))?.baseUrl ?? ""
    }

    func refreshList() async {
        do {
            sources = try await store.all().filter { !isLegacyLocalGatewayRecord($0) }
            if activeV2Pilot == nil, let current = activeRecord,
               let fresh = sources.first(where: { $0.id == current.id }) {
                activeRecord = fresh
            }
        } catch {
            status = .error(Self.friendly(error))
        }
    }

    func select(_ id: String, persist: Bool = true, chosen: Bool = false) async {
        generation += 1
        let myGeneration = generation
        let found = try? await store.find(id)
        guard myGeneration == generation else { return }
        guard var record = found else {
            status = .error("内容源不存在")
            return
        }
        if record.kind == .localJs {
            if let repaired = Self.repairedScriptURL(for: record) {
                if repaired.path != record.jsPath {
                    record.jsPath = repaired.path
                    try? await store.upsert(record)
                    await refreshList()
                    if myGeneration != generation { return }
                }
            } else if let recovered = await recoverLocalScript(record) {
                record = recovered
                if myGeneration != generation { return }
            }
        }
        if chosen {
            settings.setChosenSource(record.id)
            needsStartupChoice = false
            officialPickerPresented = false
        }
        await activate(record, persist: persist, generation: myGeneration)
    }

    /// UI acceptance fixture injection. Only called by `-fp-ui-fixture` launch
    /// arguments in `UiTestFixture`; adapters are never persisted as scripts.
    func installUiTestSources(active: any SourceAdapter, others: [any SourceAdapter]) async throws {
        let all = others + [active]
        for adapter in all {
            uiTestAdapters[adapter.record.id] = adapter
            try await store.upsert(adapter.record)
        }
        await refreshList()
        await select(active.record.id, persist: false)
        needsStartupChoice = false
    }

    /// Explicit opt-in for trusted host-provided code. It is never seeded,
    /// written to SQLite, or reconstructed from an installed source record.
    func selectTrustedV2Pilot(_ pilot: LocalJsV2Pilot) async {
        generation += 1
        let myGeneration = generation
        do {
            let existing = try await store.find(pilot.record.id)
            guard myGeneration == generation else { return }
            guard existing == nil else {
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
        guard record.enabled, settings.settings.hiddenAdvancedMode || !record.isAdultSource else {
            active = nil
            activeRecord = record
            status = .error(record.enabled ? "该源标记为 18+，需先开启高级模式" : "该内容源已禁用")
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
            if let fixture = uiTestAdapters[record.id] {
                adapter = fixture
            } else if let pilot {
                adapter = LocalJsV2Source(pilot: pilot)
            } else {
                adapter = try await makeAdapter(record)
            }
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
        let manifestPolicy = adapter.manifest?.raw?.obj("policy")
        let mediaHeaders = manifestPolicy?.stringMap("media_headers") ?? [:]
        var mediaDomains = manifestPolicy?.strList("media_domains") ?? []
        let origins = manifestPolicy?.strList("origins") ?? []
        if let imageHosts = try? SourceImageDecryptPolicy.validatedHosts(
            images: adapter.manifest?.raw?.obj("images")
        ) {
            mediaDomains.append(contentsOf: imageHosts)
        }
        MediaRequestPolicy.shared.configure(headers: mediaHeaders, mediaDomains: mediaDomains, origins: origins)
        FpArtwork.clear()
        needsStartupChoice = false
        if persist {
            settings.setChosenSource(record.id)
        }
        await refreshList()
        if myGeneration == generation, pilot == nil,
           let fresh = sources.first(where: { $0.id == record.id }) {
            activeRecord = fresh
        }
    }

    /// Refresh the active protocol source manifest from its remote gateway.
    func refreshActiveManifest() async throws {
        guard let source = active as? ProtocolSource, activeRecord?.kind == .protocolSource else {
            throw SourceError("仅远程网关源支持刷新清单", kind: .unsupported)
        }
        try await source.refreshManifest()
        try? await store.upsert(source.record)
        account = (try? await source.accountInfo()) ?? source.account
        status = .ready
        await refreshList()
        if let fresh = sources.first(where: { $0.id == source.record.id }) {
            activeRecord = fresh
        }
        let manifestPolicy = source.manifest?.raw?.obj("policy")
        var mediaDomains = manifestPolicy?.strList("media_domains") ?? []
        if let imageHosts = try? SourceImageDecryptPolicy.validatedHosts(
            images: source.manifest?.raw?.obj("images")
        ) {
            mediaDomains.append(contentsOf: imageHosts)
        }
        MediaRequestPolicy.shared.configure(
            headers: manifestPolicy?.stringMap("media_headers") ?? [:],
            mediaDomains: mediaDomains,
            origins: manifestPolicy?.strList("origins") ?? []
        )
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
        active.adoptVerifiedAccount(user)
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
        cloudFavoriteChanges = [:]
        cloudFavoriteRequests = [:]
        cloudFavoriteIds = []
        MediaRequestPolicy.shared.clear()
        SourceImageDecryptPolicy.shared.clear()
        FpArtwork.clear()
    }

    func isCloudFavorite(_ item: Item) -> Bool {
        account.loggedIn && (cloudFavoriteChanges[item.id]
            ?? (cloudFavoriteIds.contains(item.id) || item.extraBool("favorited")))
    }

    /// Load show-level favorite IDs from the cloud so feed/showcase cards show
    /// their state even when list rows omit the `favorited` flag.
    func refreshCloudFavorites(source: any SourceAdapter) async {
        guard let active, active === source, account.loggedIn,
              source.usesCloudFavorites, source.supports(Cap.favorite) else { return }
        let accountID = account.userId
        guard let groups = try? await source.favoriteGroups() else { return }
        guard self.active === source, account.loggedIn, account.userId == accountID else { return }
        cloudFavoriteIds = Set(groups.filter(\.hasShowFavorite).map { $0.item.id })
    }

    func refreshCloudFavorite(source: any SourceAdapter, itemId: String) async {
        guard let active, active === source, account.loggedIn,
              source.usesCloudFavorites, source.supports(Cap.favorite),
              !itemId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let accountID = account.userId
        guard let saved = try? await source.showFavoriteStatus(itemId: itemId) else { return }
        guard self.active === source, account.loggedIn, account.userId == accountID else { return }
        cloudFavoriteChanges[itemId] = saved
        if saved { cloudFavoriteIds.insert(itemId) } else { cloudFavoriteIds.remove(itemId) }
    }

    func setCloudFavorite(source: any SourceAdapter, itemId: String, favorite: Bool) async throws -> Bool {
        try await updateCloudFavorite(source: source, item: .minimal(id: itemId, title: ""), target: favorite) != nil
    }

    func toggleCloudFavorite(source: any SourceAdapter, item: Item, toast: ToastCenter) async {
        do {
            if let target = try await updateCloudFavorite(source: source, item: item, target: nil) {
                toast.show(target ? "已收藏" : "已取消收藏")
            }
        } catch {
            toast.show((error as? SourceError)?.message ?? "云端收藏更新失败，请重试")
        }
    }

    private func updateCloudFavorite(source: any SourceAdapter, item: Item, target: Bool?) async throws -> Bool? {
        let id = item.id
        guard let active, active === source, source.supportsCloudCollections,
              account.loggedIn, !id.isEmpty, cloudFavoriteRequests[id] == nil else { return nil }
        let requestID = UUID()
        cloudFavoriteRequests[id] = requestID
        defer {
            if cloudFavoriteRequests[id] == requestID { cloudFavoriteRequests[id] = nil }
        }
        do {
            let favorite: Bool
            if let target { favorite = target }
            else if let saved = cloudFavoriteChanges[id] ?? item.extra?.optionalBool("favorited") { favorite = !saved }
            else {
                // Older/partial items may omit the account flag. Consult the cloud,
                // never the preexisting SQLite row, before toggling an unknown state.
                let found = try await source.showFavoriteStatus(itemId: id)
                guard cloudFavoriteRequests[id] == requestID, !Task.isCancelled else { return nil }
                favorite = !found
            }
            guard cloudFavoriteRequests[id] == requestID, !Task.isCancelled else { return nil }
            try await source.setFavorite(itemId: id, favorite: favorite)
            guard cloudFavoriteRequests[id] == requestID else { return nil }
            cloudFavoriteChanges[id] = favorite
            if favorite { cloudFavoriteIds.insert(id) } else { cloudFavoriteIds.remove(id) }
            return favorite
        } catch {
            guard cloudFavoriteRequests[id] == requestID, !Task.isCancelled else { return nil }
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

    @discardableResult
    func addProtocol(url: String) async throws -> SourceRecord {
        let manifests = try await gatewayManifests(url: url)
        guard let manifest = manifests.first else {
            throw SourceError("该地址没有返回 SourceProtocol 源")
        }
        if manifest.adult && !settings.settings.hiddenAdvancedMode {
            throw SourceError("该源标记为 18+，需先开启高级模式")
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
            manifestJson: stampAdultManifest(
                manifest.raw.flatMap { jsonStringify($0) } ?? "",
                adult: manifest.adult
            )
        )
        try await store.upsert(record)
        await refreshList()
        return record
    }

    func probeLocalJs(script rawScript: String) async throws -> SourceManifest {
        guard rawScript.utf8.count <= 2 * 1024 * 1024 else {
            throw SourceError("JS 源过大（上限 2 MB）")
        }
        let script = rawScript.hasPrefix("\u{FEFF}") ? String(rawScript.dropFirst()) : rawScript
        if script.contains("__FP_SOURCE_V2") {
            let probe = LocalJsV2Source(
                record: SourceRecord(id: "probe", name: "预览", kind: .localJs),
                script: script, http: http, probe: true, onRecordChanged: { _ in }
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
    func addLocalJs(script rawScript: String, packageUrl: String = "", replace: Bool = false,
                    catalogAdult: Bool = false) async throws -> SourceRecord {
        guard rawScript.utf8.count <= 2 * 1024 * 1024 else {
            throw SourceError("JS 源过大（上限 2 MB）")
        }
        let script = rawScript.hasPrefix("\u{FEFF}") ? String(rawScript.dropFirst()) : rawScript
        let manifest = try await probeLocalJs(script: script)
        let markedAdult = catalogAdult || manifest.adult
        if markedAdult && !settings.settings.hiddenAdvancedMode {
            throw SourceError("该源标记为 18+，需先开启高级模式")
        }
        let baseId = manifest.id.isEmpty
            ? "js-\(Int(Date().timeIntervalSince1970) % 100000)" : manifest.id
        let existing = try await store.find(baseId)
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
        try writeScript(script, to: file)
        let previous = existing
        let record = SourceRecord(
            id: recordId,
            name: manifest.name.isEmpty ? recordId : manifest.name,
            kind: .localJs,
            jsPath: file.path,
            packageUrl: packageUrl,
            packageSha256: fpSHA256(Data(script.utf8)),
            packageVersion: manifest.version,
            builtin: false,
            enabled: true,
            order: previous?.order ?? ((sources.map(\.order).max() ?? 1) + 1),
            manifestJson: stampAdultManifest(
                manifest.raw.flatMap { jsonStringify($0) } ?? "",
                adult: markedAdult
            )
        )
        do {
            try await store.upsert(record)
        } catch {
            if previous == nil { try? FileManager.default.removeItem(at: file) }
            throw error
        }
        if let previous, previous.jsPath != file.path { Self.removeOwnedScript(previous) }
        await refreshList()
        return record
    }

    /// Removes account credentials, library state, cached media and user
    /// preferences while keeping the installed source list.
    func clearAllLocalData() async {
        if let active { try? await active.logout() }
        let current = activeRecord?.id ?? settings.settings.activeSourceId
        closeActive()
        let records = (try? await store.all()) ?? sources
        for record in records {
            try? await store.updateCredential(id: record.id, credentialJson: "")
            CredentialStore.delete(sourceId: record.id)
            CredentialStore.delete(sourceId: "v2auth-\(record.id)")
            V2AuthStateStore.shared.clearSource(sourceId: record.id)
            UserDefaults.standard.removeObject(forKey: "v2_device_\(record.id)")
        }
        V2AuthStateStore.shared.clearAll()
        V2EchClient.shared.clearCookies()
        try? await library.clearAll()
        settings.resetAllPreservingSources()
        FpArtwork.clear()
        URLCache.shared.removeAllCachedResponses()
        await refreshList()
        if let target = current ?? enabledSources.first?.id {
            await select(target, persist: false)
        } else {
            status = .idle
        }
    }

    func deleteSource(_ id: String) async throws {
        guard let record = try await store.find(id) else {
            throw SourceError("源不存在")
        }
        if activeRecord?.id == id {
            closeActive()
            activeRecord = nil
        }
        Self.removeOwnedScript(record)
        try await store.delete(id)
        try? await library.deleteSourceData(sourceId: id)
        CredentialStore.delete(sourceId: id)
        CredentialStore.delete(sourceId: "v2auth-\(id)")
        V2AuthStateStore.shared.clearSource(sourceId: id)
        UserDefaults.standard.removeObject(forKey: "v2_device_\(id)")
        if let manifest = parseJSONObject(record.manifestJson),
           let ech = manifest.obj("ech"), ech.bool("enabled") {
            let hosts = Set(ech.strList("domains").map { $0.lowercased() })
            V2EchClient.shared.clearCookies(hosts: hosts)
        }
        if !record.manifestJson.isEmpty, let manifest = parseJSONObject(record.manifestJson) {
            let manifestId = manifest.str("id").trimmingCharacters(in: .whitespacesAndNewlines)
            if !manifestId.isEmpty, manifestId != id {
                CredentialStore.delete(sourceId: "v2auth-\(manifestId)")
                V2AuthStateStore.shared.clearSource(sourceId: manifestId)
                UserDefaults.standard.removeObject(forKey: "v2_device_\(manifestId)")
            }
        }
        await refreshList()
        if activeRecord == nil {
            if let next = enabledSources.first(where: { !$0.needsRemoteGateway }) ?? enabledSources.first {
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
            if let next = enabledSources.first(where: { !$0.needsRemoteGateway }) ?? enabledSources.first {
                await select(next.id, persist: true)
            } else {
                status = .idle
            }
        }
    }

    // MARK: - recommended sources

    private func visibleRecommendedList(_ list: [RecommendedSource]) -> [RecommendedSource] {
        list.visibleRecommendations(hiddenAdvancedMode: settings.settings.hiddenAdvancedMode)
    }

    func visibleRecommended() -> [RecommendedSource] {
        visibleRecommendedList(cachedRecommended())
    }

    func cachedRecommended() -> [RecommendedSource] {
        if !recommendedCache.isEmpty { return visibleRecommendedList(recommendedCache) }
        let file = AppPaths.applicationSupport.appendingPathComponent("recommended_sources.json")
        guard let data = try? Data(contentsOf: file), data.count <= 512 * 1024,
              let payload = parseJSONObject(data),
              let rows = payload.arr("sources") else { return [] }
        let list = objects(from: rows).compactMap(RecommendedSource.init)
        if !list.isEmpty {
            recommendedCache = list
            recommendedAt = TimeInterval(payload.long("saved_at")) / 1000
        }
        return visibleRecommendedList(list)
    }

    func fetchRecommended(force: Bool = false) async throws -> [RecommendedSource] {
        let now = Date().timeIntervalSince1970
        if !force {
            if recommendedCache.isEmpty { _ = cachedRecommended() }
            if !recommendedCache.isEmpty, now - recommendedAt >= 0, now - recommendedAt < 12 * 3600 {
                return visibleRecommendedList(recommendedCache)
            }
        }
        do {
            var request = URLRequest(url: Self.recommendedEndpoint)
            request.setValue("application/json", forHTTPHeaderField: "Accept")
            let (data, response) = try await http.send(request, timeout: 20, cookieStore: nil, retries: 1)
            guard (200...299).contains(response.statusCode) else {
                throw SourceError("HTTP \(response.statusCode)", code: response.statusCode, kind: .http)
            }
            guard data.count <= 2 * 1024 * 1024 else { throw SourceError("推荐源数据过大", kind: .parse) }
            guard let root = parseJSONObject(data) else {
                throw SourceError("推荐源格式不正确", kind: .parse)
            }
            let rows = root.arr("sources") ?? root.obj("data")?.arr("sources") ?? []
            let list = objects(from: rows).compactMap(RecommendedSource.init)
            recommendedCache = list
            recommendedAt = now
            saveRecommendedDisk(list, savedAt: now)
            return visibleRecommendedList(list)
        } catch {
            if !recommendedCache.isEmpty { return visibleRecommendedList(recommendedCache) }
            throw error
        }
    }

    private func saveRecommendedDisk(_ list: [RecommendedSource], savedAt: TimeInterval) {
        let payload: JSONObject = [
            "saved_at": Int64(savedAt * 1000),
            "sources": list.map(\.rawJSON),
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        try? data.write(to: AppPaths.applicationSupport.appendingPathComponent("recommended_sources.json"),
                         options: .atomic)
    }

    @discardableResult
    func installRecommended(_ source: RecommendedSource, updateOnly: SourceRecord? = nil) async throws -> SourceRecord {
        if source.adult && !settings.settings.hiddenAdvancedMode {
            throw SourceError("该源标记为 18+，需先开启高级模式")
        }
        switch source.kind {
        case "local-js":
            guard !source.packageUrl.isEmpty else { throw SourceError("推荐源没有下载地址") }
            let bytes = try await downloadBytes(source.packageUrl, maxBytes: 2 * 1024 * 1024)
            if !source.packageSha256.isEmpty,
               !SourceHashes.matches(bytes, expected: source.packageSha256) {
                throw SourceError("源包 SHA-256 与目录校验值不匹配")
            }
            let sidecar = await fetchSidecarSha(source.packageUrl)
            if let sidecar, !SourceHashes.matches(bytes, expected: sidecar) {
                throw SourceError("源包 SHA-256 与校验文件不匹配")
            }
            guard let script = String(data: bytes, encoding: .utf8) else {
                throw SourceError("源脚本不是 UTF-8 文本", kind: .parse)
            }
            return try await installLocalScript(
                sourceName: source.name, script: script,
                packageUrl: source.packageUrl, packageSha256: fpSHA256(bytes),
                packageVersion: source.packageVersion, updateOnly: updateOnly,
                catalogAdult: source.adult
            )
        case "gateway":
            throw SourceError("旧版本地核心已停用，请安装本地 JS 源")
        case "online":
            guard !source.url.isEmpty else { throw SourceError("推荐源没有地址") }
            return try await addProtocol(url: source.url)
        default:
            throw SourceError("未知的源类型 \(source.kind)")
        }
    }

    func probeRemoteJs(url rawURL: String) async throws -> SourceManifest {
        let trimmed = rawURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw SourceError("地址不能为空") }
        let bytes = try await downloadBytes(trimmed, maxBytes: 2 * 1024 * 1024)
        let sidecar = await fetchSidecarSha(trimmed)
        if let sidecar, !SourceHashes.matches(bytes, expected: sidecar) {
            throw SourceError("源脚本 SHA-256 与校验文件不一致")
        }
        guard let script = String(data: bytes, encoding: .utf8) else {
            throw SourceError("源脚本不是 UTF-8 文本", kind: .parse)
        }
        return try await probeLocalJs(script: script)
    }

    @discardableResult
    func addJsUrl(_ rawURL: String) async throws -> SourceRecord {
        let trimmed = rawURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw SourceError("地址不能为空") }
        let bytes = try await downloadBytes(trimmed, maxBytes: 2 * 1024 * 1024)
        let sidecar = await fetchSidecarSha(trimmed)
        if let sidecar, !SourceHashes.matches(bytes, expected: sidecar) {
            throw SourceError("源脚本 SHA-256 与校验文件不一致")
        }
        guard let script = String(data: bytes, encoding: .utf8) else {
            throw SourceError("源脚本不是 UTF-8 文本", kind: .parse)
        }
        return try await installLocalScript(
            sourceName: "", script: script, packageUrl: trimmed,
            packageSha256: fpSHA256(bytes), packageVersion: "", updateOnly: nil
        )
    }

    /// Bundled official snapshots keep critical sources usable even when the
    /// remote script distribution is temporarily stale. Matching is by the
    /// manifest id (no source-specific branches) and only a strictly newer
    /// semantic version may replace the installed/downloaded script.
    private func bundledScript(manifestId: String) -> String? {
        guard !manifestId.isEmpty,
              manifestId.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil else {
            return nil
        }
        let candidates: [String?] = [nil, "BundledSources", "Resources/BundledSources"]
        for directory in candidates {
            guard let url = Bundle.main.url(forResource: manifestId, withExtension: "js",
                                            subdirectory: directory),
                  let values = try? url.resourceValues(forKeys: [.fileSizeKey]),
                  let size = values.fileSize, size > 0, size <= 2 * 1024 * 1024,
                  let data = try? Data(contentsOf: url),
                  let text = String(data: data, encoding: .utf8) else { continue }
            return text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text
        }
        return nil
    }

    private static func versionIsNewer(_ candidate: String, than current: String) -> Bool {
        let left = candidate.split(separator: ".").map { Int($0.prefix { $0.isNumber }) ?? 0 }
        let right = current.split(separator: ".").map { Int($0.prefix { $0.isNumber }) ?? 0 }
        guard !left.isEmpty else { return false }
        for index in 0..<max(left.count, right.count) {
            let l = index < left.count ? left[index] : 0
            let r = index < right.count ? right[index] : 0
            if l != r { return l > r }
        }
        return false
    }

    private func writeScript(_ script: String, to file: URL) throws {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            try Data(script.utf8).write(to: file, options: .atomic)
        } catch {
            throw SourceError("写入源文件失败：\(error.localizedDescription)")
        }
    }

    private func applyBundledScript(_ bundled: String, manifest: SourceManifest,
                                    to existing: SourceRecord) async throws {
        let markedAdult = existing.isAdultSource || manifest.adult
        if markedAdult && !existing.isAdultSource && !settings.settings.hiddenAdvancedMode {
            throw SourceError("该源标记为 18+，需先开启高级模式")
        }
        let file = AppPaths.jsSourceDirectory.appendingPathComponent("\(existing.id).js")
        try writeScript(bundled, to: file)
        var updated = existing
        updated.jsPath = file.path
        updated.packageSha256 = fpSHA256(Data(bundled.utf8))
        updated.packageVersion = manifest.version.isEmpty ? existing.packageVersion : manifest.version
        updated.manifestJson = stampAdultManifest(
            manifest.raw.flatMap { jsonStringify($0) } ?? existing.manifestJson,
            adult: markedAdult
        )
        updated.enabled = true
        updated.builtin = false
        try await store.upsert(updated)
        if existing.jsPath != file.path { Self.removeOwnedScript(existing) }
        await refreshList()
        if activeRecord?.id == existing.id { activeRecord = updated }
    }

    private func installLocalScript(sourceName: String, script rawScript: String, packageUrl: String,
                                    packageSha256: String, packageVersion: String,
                                    updateOnly: SourceRecord?,
                                    catalogAdult: Bool = false) async throws -> SourceRecord {
        var script = rawScript.hasPrefix("\u{FEFF}") ? String(rawScript.dropFirst()) : rawScript
        let bytes = Data(script.utf8)
        guard !bytes.isEmpty, bytes.count <= 2 * 1024 * 1024 else {
            throw SourceError("JS 源过大或为空")
        }
        var sha = packageSha256.isEmpty ? fpSHA256(bytes) : packageSha256.lowercased()
        var manifest = try await probeLocalJs(script: script)
        if !manifest.id.isEmpty, let bundled = bundledScript(manifestId: manifest.id),
           let bundledManifest = try? await probeLocalJs(script: bundled),
           bundledManifest.id == manifest.id,
           Self.versionIsNewer(bundledManifest.version, than: manifest.version) {
            script = bundled
            manifest = bundledManifest
            sha = fpSHA256(Data(script.utf8))
        }
        let markedAdult = catalogAdult || manifest.adult
        if markedAdult && !settings.settings.hiddenAdvancedMode {
            throw SourceError("该源标记为 18+，需先开启高级模式")
        }
        let manifestId = manifest.id.isEmpty
            ? "js-\(Int(Date().timeIntervalSince1970) % 100000)" : manifest.id
        let metaName = sourceName.isEmpty
            ? (manifest.name.isEmpty ? manifestId : manifest.name) : sourceName
        let metaVersion = manifest.version.isEmpty ? packageVersion : manifest.version

        var existing: SourceRecord?
        var recordId: String
        if let updateOnly {
            guard let found = try await store.find(updateOnly.id), found.enabled else {
                throw SourceError("该源已被卸载或更新")
            }
            existing = found
            recordId = found.id
        } else {
            let all = try await store.all().filter { $0.enabled && $0.kind == .localJs }
            let pkg = normalizedSourceURL(packageUrl)
            if !pkg.isEmpty, let same = all.first(where: { normalizedSourceURL($0.packageUrl) == pkg }) {
                existing = same
                recordId = same.id
            } else if let duplicate = try await store.find(manifestId), duplicate.enabled,
                      duplicate.kind == .localJs,
                      duplicate.packageSha256.lowercased() == sha.lowercased(),
                      duplicate.packageUrl == packageUrl || duplicate.packageUrl.isEmpty || packageUrl.isEmpty {
                return duplicate
            } else {
                recordId = try await uniqueSourceId(manifestId)
            }
        }
        guard recordId.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil else {
            throw SourceError("源 id 无效", kind: .js)
        }
        let file = AppPaths.jsSourceDirectory.appendingPathComponent("\(recordId).js")
        try writeScript(script, to: file)
        let record = SourceRecord(
            id: recordId,
            name: metaName,
            kind: .localJs,
            jsPath: file.path,
            packageUrl: packageUrl,
            packageSha256: sha,
            packageVersion: metaVersion,
            builtin: false,
            enabled: true,
            order: existing?.order ?? ((sources.map(\.order).max() ?? 1) + 1),
            manifestJson: stampAdultManifest(
                manifest.raw.flatMap { jsonStringify($0) } ?? "",
                adult: markedAdult
            )
        )
        do {
            try await store.upsert(record)
        } catch {
            if existing == nil { try? FileManager.default.removeItem(at: file) }
            throw error
        }
        if let existing, existing.jsPath != file.path { Self.removeOwnedScript(existing) }
        await refreshList()
        return record
    }

    private func uniqueSourceId(_ candidate: String) async throws -> String {
        if (try? await store.find(candidate)) == nil { return candidate }
        let base = String(candidate.prefix(40))
        for _ in 0..<8 {
            let suffix = UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(8)
            let next = "\(base)_\(suffix)"
            if (try? await store.find(next)) == nil { return next }
        }
        throw SourceError("无法生成唯一源 id", kind: .business)
    }

    func updateLocalJsSource(_ record: SourceRecord) async throws -> Bool {
        guard record.kind == .localJs else { throw SourceError("只有本地 JS 源支持脚本更新") }
        guard !record.packageUrl.isEmpty else { throw SourceError("此源没有脚本地址，无法在线更新") }
        guard let existing = try await store.find(record.id) else {
            throw SourceError("该源已被卸载")
        }
        let existingManifest = parseJSONObject(existing.manifestJson).map(SourceManifest.from)
        let manifestId = existingManifest?.id ?? ""
        let existingVersion = existing.packageVersion
        if !manifestId.isEmpty, let bundled = bundledScript(manifestId: manifestId),
           let bundledManifest = try? await probeLocalJs(script: bundled),
           bundledManifest.id == manifestId,
           Self.versionIsNewer(bundledManifest.version, than: existingVersion) {
            try await applyBundledScript(bundled, manifest: bundledManifest, to: existing)
            return true
        }
        let current = currentScriptBytes(existing)
        let announced = await fetchSidecarSha(record.packageUrl)
        if let announced, let current, SourceHashes.matches(current, expected: announced) {
            return false
        }
        let bytes = try await downloadBytes(record.packageUrl, maxBytes: 2 * 1024 * 1024)
        if let announced, !SourceHashes.matches(bytes, expected: announced) {
            throw SourceError("源脚本 SHA-256 与校验文件不一致")
        }
        if let current, SourceHashes.equivalent(bytes, current) { return false }
        guard let scriptRaw = String(data: bytes, encoding: .utf8) else {
            throw SourceError("源脚本不是 UTF-8 文本", kind: .parse)
        }
        let script = scriptRaw.hasPrefix("\u{FEFF}") ? String(scriptRaw.dropFirst()) : scriptRaw
        var manifest = try await probeLocalJs(script: script)
        let markedAdult = existing.isAdultSource || manifest.adult
        if markedAdult && !settings.settings.hiddenAdvancedMode && !existing.isAdultSource {
            throw SourceError("该源标记为 18+，需先开启高级模式")
        }
        if !manifest.id.isEmpty, let bundled = bundledScript(manifestId: manifest.id),
           let bundledManifest = try? await probeLocalJs(script: bundled),
           bundledManifest.id == manifest.id,
           Self.versionIsNewer(bundledManifest.version, than: manifest.version) {
            try await applyBundledScript(bundled, manifest: bundledManifest, to: existing)
            return true
        }
        // Never downgrade a newer bundled/installed snapshot to an older remote script.
        // A remote manifest that drops its version must not replace a versioned snapshot.
        if !existingVersion.isEmpty, manifest.version.isEmpty { return false }
        if !manifest.version.isEmpty, Self.versionIsNewer(existingVersion, than: manifest.version) {
            return false
        }
        let finalBytes = Data(script.utf8)
        let file = AppPaths.jsSourceDirectory.appendingPathComponent("\(record.id).js")
        try writeScript(script, to: file)
        var updated = existing
        updated.jsPath = file.path
        updated.packageUrl = existing.packageUrl.isEmpty ? record.packageUrl : existing.packageUrl
        updated.packageSha256 = fpSHA256(finalBytes)
        updated.packageVersion = manifest.version.isEmpty ? existing.packageVersion : manifest.version
        updated.manifestJson = stampAdultManifest(
            manifest.raw.flatMap { jsonStringify($0) } ?? existing.manifestJson,
            adult: markedAdult
        )
        updated.enabled = true
        updated.builtin = false
        try await store.upsert(updated)
        if existing.jsPath != file.path { Self.removeOwnedScript(existing) }
        await refreshList()
        if activeRecord?.id == record.id { activeRecord = updated }
        return true
    }

    func checkJsUpdate(_ record: SourceRecord) async -> Bool {
        guard record.kind == .localJs, !record.packageUrl.isEmpty else { return false }
        let current = currentScriptBytes(record)
        if let manifest = parseJSONObject(record.manifestJson).map(SourceManifest.from),
           let current, let bundled = bundledScript(manifestId: manifest.id),
           SourceHashes.equivalent(Data(bundled.utf8), current) {
            return false
        }
        if let announced = await fetchSidecarSha(record.packageUrl) {
            return current == nil || !SourceHashes.matches(current!, expected: announced)
        }
        guard let bytes = try? await downloadBytes(record.packageUrl, maxBytes: 2 * 1024 * 1024) else {
            return false
        }
        return current == nil || !SourceHashes.equivalent(bytes, current!)
    }

    /// App updates can move the iOS sandbox container path, making absolute
    /// js_path values stale even though the file still exists inside the new
    /// sources directory. Re-link those records on launch and before selecting.
    @discardableResult
    func repairLocalJsPaths() async -> Int {
        guard let records = try? await store.all() else { return 0 }
        var repairedIds = Set<String>()
        for var record in records where record.kind == .localJs {
            guard let url = Self.repairedScriptURL(for: record),
                  url.path != record.jsPath else { continue }
            record.jsPath = url.path
            do {
                try await store.upsert(record)
                repairedIds.insert(record.id)
            } catch {
                continue
            }
        }
        if !repairedIds.isEmpty {
            await refreshList()
            if let activeId = activeRecord?.id, repairedIds.contains(activeId) {
                await reloadActive()
            }
        }
        return repairedIds.count
    }

    func syncInstalledLocalSources() async -> [String] {
        let records = (try? await store.all())?.filter {
            $0.enabled && $0.kind == .localJs
        } ?? []
        var updated = Set<String>()
        for var record in records {
            // Missing file: recover from the installed package URL or the
            // bundled script copy before trying a versioned update.
            if let repaired = Self.repairedScriptURL(for: record), repaired.path != record.jsPath {
                record.jsPath = repaired.path
                if (try? await store.upsert(record)) != nil { updated.insert(record.id) }
                continue
            }
            if Self.repairedScriptURL(for: record) == nil {
                if let recovered = await recoverLocalScript(record) { updated.insert(recovered.id) }
                continue
            }
            guard !record.packageUrl.isEmpty else { continue }
            do {
                if try await updateLocalJsSource(record) { updated.insert(record.id) }
            } catch {
                continue
            }
        }
        if let activeId = activeRecord?.id, updated.contains(activeId) {
            await reloadActive()
        }
        return Array(updated)
    }

    /// Last-resort restore when a local JS file is genuinely absent (not just
    /// moved by an app update): fetch from packageUrl or copy the bundled
    /// script, then persist the refreshed record.
    private func recoverLocalScript(_ record: SourceRecord) async -> SourceRecord? {
        guard record.id.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil else {
            return nil
        }
        var bytes: Data?
        if !record.packageUrl.isEmpty,
           let downloaded = try? await downloadBytes(record.packageUrl, maxBytes: 2 * 1024 * 1024) {
            let sidecar = await fetchSidecarSha(record.packageUrl)
            if sidecar == nil || SourceHashes.matches(downloaded, expected: sidecar!) {
                bytes = downloaded
            }
        }
        if bytes == nil {
            var ids = [record.id]
            if let manifest = parseJSONObject(record.manifestJson) {
                let mid = manifest.str("id").trimmingCharacters(in: .whitespacesAndNewlines)
                if !mid.isEmpty, !ids.contains(mid) { ids.append(mid) }
            }
            for id in ids {
                if let bundled = bundledScript(manifestId: id) {
                    bytes = Data(bundled.utf8)
                    break
                }
            }
        }
        guard let bytes, bytes.count > 0, bytes.count <= 2 * 1024 * 1024,
              let script = String(data: bytes, encoding: .utf8) else { return nil }
        let file = AppPaths.jsSourceDirectory.appendingPathComponent("\(record.id).js")
        do { try writeScript(script, to: file) } catch { return nil }
        var updated = record
        updated.jsPath = file.path
        updated.packageSha256 = fpSHA256(bytes)
        updated.enabled = true
        if let manifest = try? await probeLocalJs(script: script) {
            let adult = record.isAdultSource || manifest.adult
            updated.manifestJson = stampAdultManifest(
                manifest.raw.flatMap { jsonStringify($0) } ?? record.manifestJson,
                adult: adult
            )
            if !manifest.version.isEmpty { updated.packageVersion = manifest.version }
        }
        do {
            try await store.upsert(updated)
        } catch {
            return nil
        }
        await refreshList()
        return updated
    }

    private func currentScriptBytes(_ record: SourceRecord) -> Data? {
        guard !record.jsPath.isEmpty else { return nil }
        let target = URL(fileURLWithPath: record.jsPath).standardizedFileURL
        guard Self.isInsideSourcesDirectory(target),
              let values = try? target.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
              values.isRegularFile == true,
              let size = values.fileSize, size > 0, size <= 2 * 1024 * 1024 else { return nil }
        return try? Data(contentsOf: target)
    }

    private func downloadBytes(_ rawURL: String, maxBytes: Int) async throws -> Data {
        let trimmed = rawURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed), url.scheme?.lowercased() == "https",
              let host = url.host, !host.isEmpty, !HostPolicy.isPrivate(host),
              url.user == nil, url.password == nil else {
            throw SourceError("源下载地址无效")
        }
        var request = URLRequest(url: url)
        request.setValue("application/octet-stream", forHTTPHeaderField: "Accept")
        let (data, response) = try await http.send(request, timeout: 20, cookieStore: nil, retries: 1)
        guard (200...299).contains(response.statusCode) else {
            throw SourceError("下载失败（HTTP \(response.statusCode)）", code: response.statusCode, kind: .http)
        }
        guard !data.isEmpty else { throw SourceError("下载为空", kind: .parse) }
        guard data.count <= maxBytes else { throw SourceError("下载内容过大", kind: .parse) }
        return data
    }

    private func fetchSidecarSha(_ packageUrl: String) async -> String? {
        guard let url = SourceHashes.sidecarURL(for: packageUrl) else { return nil }
        var request = URLRequest(url: url)
        request.setValue("text/plain, */*", forHTTPHeaderField: "Accept")
        guard let (data, response) = try? await http.send(request, timeout: 8, cookieStore: nil, retries: 0),
              (200...299).contains(response.statusCode), data.count <= 8192,
              let text = String(data: data, encoding: .utf8) else { return nil }
        return SourceHashes.parseSidecar(text)
    }

    // MARK: - internals

    private func makeAdapter(_ record: SourceRecord) async throws -> any SourceAdapter {
        let onChange: (SourceRecord) -> Void = { [weak self] updated in
            Task { @MainActor in
                await self?.persistAdapterRecord(updated)
            }
        }
        switch record.kind {
        case .gateway:
            throw SourceError("旧版本地网关已停用，请安装本地 JS 源")
        case .protocolSource:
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
            if script.contains("__FP_SOURCE_V2") {
                let library = self.library
                let localLibrary = V2LocalLibrary(
                    followItems: { sourceId in
                        ((try? await library.follows(sourceId: sourceId)) ?? []).map { $0.toItem() }
                    },
                    reservationItems: { sourceId in
                        ((try? await library.reservations(sourceId: sourceId)) ?? []).map { $0.toItem() }
                    }
                )
                return LocalJsV2Source(
                    record: record, script: script, http: http,
                    localLibrary: localLibrary, onRecordChanged: onChange
                )
            }
            return LocalJsSource(record: record, script: script, http: http, onRecordChanged: onChange)
        }
    }

    /// Local sources can be up to 2 MB; read them off the main thread so
    /// switching/starting a source does not stall the first frame.
    private func loadScript(_ record: SourceRecord) async -> String? {
        let jsAsset = record.jsAsset
        return await Task.detached(priority: .userInitiated) {
            if let target = Self.repairedScriptURL(for: record),
               let text = try? String(contentsOf: target, encoding: .utf8),
               text.utf8.count <= 2 * 1024 * 1024 {
                return text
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

    private nonisolated static func validScriptFile(_ url: URL) -> Bool {
        let target = url.standardizedFileURL
        guard isInsideSourcesDirectory(target),
              let values = try? target.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
              values.isRegularFile == true,
              let size = values.fileSize, size > 0, size <= 2 * 1024 * 1024 else { return false }
        return true
    }

    /// Resolve the current container path for a local JS record. Prefer the
    /// stored path when valid, then fall back to the stable filename in the
    /// current sources directory after an app update changes the sandbox UUID.
    nonisolated static func repairedScriptURL(for record: SourceRecord) -> URL? {
        if !record.jsPath.isEmpty {
            let stored = URL(fileURLWithPath: record.jsPath).standardizedFileURL
            if validScriptFile(stored) { return stored }
        }
        var names: [String] = []
        names.append("\(record.id).js")
        if !record.jsPath.isEmpty {
            let last = URL(fileURLWithPath: record.jsPath).lastPathComponent
            if !last.isEmpty, !names.contains(last) { names.append(last) }
        }
        if let manifest = parseJSONObject(record.manifestJson) {
            let manifestId = manifest.str("id").trimmingCharacters(in: .whitespacesAndNewlines)
            if !manifestId.isEmpty {
                let name = "\(manifestId).js"
                if !names.contains(name) { names.append(name) }
            }
        }
        for name in names where !name.isEmpty && name != "." && name != ".."
            && !name.contains("/") && !name.contains("\\") {
            let candidate = AppPaths.jsSourceDirectory.appendingPathComponent(name)
            if validScriptFile(candidate) { return candidate.standardizedFileURL }
        }
        return nil
    }

    /// Stored script paths must remain inside the app's private sources directory.
    private nonisolated static func isInsideSourcesDirectory(_ url: URL) -> Bool {
        let directory = AppPaths.jsSourceDirectory.standardizedFileURL.path
        return url.standardizedFileURL.path.hasPrefix(directory + "/")
    }

    private static func removeOwnedScript(_ record: SourceRecord) {
        var candidates: [URL] = []
        if !record.jsPath.isEmpty { candidates.append(URL(fileURLWithPath: record.jsPath)) }
        if record.isLocalJs,
           record.id.range(of: #"\A[A-Za-z0-9._-]{1,64}\z"#, options: .regularExpression) != nil {
            candidates.append(AppPaths.jsSourceDirectory.appendingPathComponent("\(record.id).js"))
        }
        for candidate in candidates {
            let target = candidate.standardizedFileURL
            if isInsideSourcesDirectory(target) {
                try? FileManager.default.removeItem(at: target)
            }
        }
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
        let allowAdult = settings.settings.hiddenAdvancedMode
        return sources.filter { $0.enabled && (allowAdult || !$0.isAdultSource) }
    }

    var settingsAllowAdult: Bool { settings.settings.hiddenAdvancedMode }
}