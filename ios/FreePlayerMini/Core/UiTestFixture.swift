import Foundation

/// Deterministic source adapter for simulator XCUITest interaction flows. Only
/// installed when the app is launched with `-fp-ui-fixture <scenario>`.
final class UiFixtureSource: SourceAdapter {
    let record: SourceRecord
    let manifest: SourceManifest?
    let capabilities: Set<String>
    let uiManifest: UIManifest = .empty
    private(set) var account: AccountUser = .guest

    init(id: String, name: String, capabilities: Set<String>, auth: AuthInfo? = nil) {
        self.record = SourceRecord(id: id, name: name, kind: .localJs)
        self.manifest = SourceManifest(
            id: id, name: name, version: "1.0", protocolVersion: "1",
            description: "", icon: "", capabilities: capabilities, auth: auth,
            endpoints: [:], theme: nil, raw: nil
        )
        self.capabilities = capabilities
    }

    func load() async throws {}

    func login(method: String, fields: [String: String]) async throws -> AccountUser {
        guard fields["account"] == "tester", fields["password"] == "secret" else {
            throw SourceError("账号或密码错误", kind: .business)
        }
        account = AccountUser(loggedIn: true, userId: "uitest-user",
                              userName: "UI测试账号", avatar: "")
        return account
    }

    func logout() async throws {
        account = .guest
    }

    func favorites(cursor: String, limit: Int) async throws -> ItemPage {
        guard cursor.isEmpty else { return .empty }
        let item = Item(
            id: "ui-v2-favorite", title: "云端收藏作品", cover: "", description: "",
            type: "movie", updatedAt: "2026", episodeCount: 1, badges: [], tags: [],
            extra: ["vid": "ui-v2-episode", "vid_index": 1]
        )
        return ItemPage(items: [item], next: "", total: 1)
    }

    func feed(channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> ItemPage {
        .empty
    }

    func episodes(id: String, cursor: String) async throws -> EpisodePage {
        EpisodePage(episodes: [Episode(id: "ui-episode", index: 1, title: "正片",
                                      durationSec: 60, extra: nil)], next: "")
    }

    func close() {}
}

@MainActor
enum UiTestFixture {
    static var scenario: String? {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: "-fp-ui-fixture"), index + 1 < args.count else {
            return nil
        }
        return args[index + 1]
    }

    static func configure(container: AppContainer) async {
        guard let scenario else { return }
        switch scenario {
        case "v2":
            let flow = LoginFlow(
                title: "账号登录", description: "", method: "password",
                submitLabel: "登录",
                fields: [
                    LoginField(key: "account", label: "账号", type: "text",
                               required: true, placeholder: ""),
                    LoginField(key: "password", label: "密码", type: "password",
                               required: true, placeholder: ""),
                ],
                successFields: []
            )
            let auth = AuthInfo(required: true, methods: ["password"], login: flow,
                                credentialHeader: "", credentialPrefix: "")
            let source = UiFixtureSource(
                id: "ui-v2-source", name: "UI V2 源",
                capabilities: [Cap.auth, Cap.favorite, Cap.detail, Cap.episodes, Cap.play],
                auth: auth
            )
            try? await container.registry.installUiTestSources(active: source, others: [])
            container.navigation.selectedTab = .library
            container.navigation.libraryTabRequest = .favorites
        case "player":
            let source = UiFixtureSource(
                id: "ui-player-source", name: "播放器测试源",
                capabilities: [Cap.detail, Cap.play, Cap.danmaku]
            )
            try? await container.registry.installUiTestSources(active: source, others: [])
            let id = "ui-player-offline"
            let relative = "\(id).mp4"
            let directory = AppPaths.downloadsDirectory
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let media = directory.appendingPathComponent(relative)
            try? Data("ui-player-offline-fixture".utf8).write(to: media)
            let now = Int64(Date().timeIntervalSince1970 * 1000)
            let offline = DownloadItem(
                id: id, sourceId: source.record.id, itemId: "ui-player-item",
                title: "播放器交互测试", cover: "", episodeId: "ui-player-episode",
                episodeIndex: 1, episodeTitle: "正片", contentType: "movie",
                qualityLabel: "测试", container: "mp4", relativePath: relative,
                status: "completed", progress: 1, bytes: 29, totalBytes: 29,
                error: nil, durationMs: 60_000, createdAt: now, updatedAt: now,
                preferredMaxHeight: nil, partialFile: nil
            )
            container.player.replace(PlaybackRequest(
                sourceId: source.record.id, itemId: "ui-player-item",
                title: "播放器交互测试", cover: "", episodeId: "ui-player-episode",
                offlineItem: offline
            ))
        case "together":
            let first = UiFixtureSource(
                id: "ui-together-a", name: "源 A",
                capabilities: [Cap.feed, Cap.detail, Cap.play, Cap.danmaku]
            )
            let second = UiFixtureSource(
                id: "ui-together-b", name: "源 B",
                capabilities: [Cap.detail, Cap.play, Cap.danmaku]
            )
            try? await container.registry.installUiTestSources(active: first, others: [second])
            let remote = TogetherRemoteState(
                itemId: "ui-together-item", episodeId: "te1", playing: true,
                positionMs: 0, speed: 1, sourceId: second.record.id,
                title: "跨源一起看作品", cover: "", episodeIndex: 1,
                viaRelay: true, seekAt: 0, hostId: "ui-host"
            )
            container.together.configureUiTestGuest(roomCode: "12345678", state: remote)
            container.navigation.selectedTab = .discover
        default:
            break
        }
    }
}
