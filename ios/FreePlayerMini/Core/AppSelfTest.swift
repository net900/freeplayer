import Foundation

/// On-device simulator acceptance checks enabled only by the `-fp-selftest`
/// launch argument. Results are written to Documents/selftest_result.txt so a
/// macOS runner can inspect real app-process execution without UI scripting.
@MainActor
enum AppSelfTest {
    struct Failure: Error, LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    private final class ProgressBox: @unchecked Sendable {
        private let lock = NSLock()
        private var written: Int64 = 0
        private var expected: Int64 = 0
        func update(written: Int64, expected: Int64) {
            lock.lock()
            self.written = written
            self.expected = expected
            lock.unlock()
        }
        func snapshot() -> (written: Int64, expected: Int64) {
            lock.lock()
            defer { lock.unlock() }
            return (written, expected)
        }
    }

    static var isSelfTestLaunch: Bool {
        ProcessInfo.processInfo.arguments.contains("-fp-selftest")
    }

    static var isLifecycleLaunch: Bool {
        ProcessInfo.processInfo.arguments.contains("-fp-bg-phase")
    }

    static var isUiFixtureLaunch: Bool {
        ProcessInfo.processInfo.arguments.contains("-fp-ui-fixture")
    }

    static func runIfRequested() async -> Int32? {
        let arguments = ProcessInfo.processInfo.arguments
        if let index = arguments.firstIndex(of: "-fp-bg-phase"), index + 1 < arguments.count {
            let phase = arguments[index + 1]
            if phase == "start" {
                await BackgroundLifecycleTest.start()
                return nil
            }
            if phase == "verify" {
                return await BackgroundLifecycleTest.verify()
            }
        }
        guard arguments.contains("-fp-selftest") else { return nil }
        var lines: [String] = []
        lines.append(await run("v2_login_cloud_favorites_follows") { try await testV2Source() })
        lines.append(await run("player_model_smoke") { try await testPlayerModel() })
        lines.append(await run("download_range_resume") { try await testDownloadResume() })
        lines.append(await run("background_download_recovery") { try await testBackgroundRecovery() })
        lines.append(await run("together_cross_source_join") { try await testTogetherJoin() })
        lines.append(await run("proxy_ech_helpers") { try await testProxyEchHelpers() })
        let output = lines.joined(separator: "\n") + "\n"
        if let directory = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try? output.data(using: .utf8)?.write(
                to: directory.appendingPathComponent("selftest_result.txt"), options: .atomic)
        }
        try? output.data(using: .utf8)?.write(
            to: FileManager.default.temporaryDirectory.appendingPathComponent("selftest_result.txt"),
            options: .atomic)
        print(output)
        return lines.contains { !$0.hasPrefix("PASS ") } ? 1 : 0
    }

    private static func run(_ name: String, _ body: () async throws -> Void) async -> String {
        do {
            try await body()
            return "PASS \(name)"
        } catch {
            return "FAIL \(name): \(error.localizedDescription)"
        }
    }

    private static func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
        if !condition() { throw Failure(message: message) }
    }

    // MARK: - V2 source: login, auth persistence, cloud favorites/follows/likes

    private static let v2Script = """
    var __FP_SOURCE_V2 = (function () {
      var rows = {
        favorites: [
          { id: 'show1', title: 'Show One', cover: '', extra: { vid: '', vid_index: 0 } },
          { id: 'show1', title: 'Show One', cover: '', extra: { vid: 'v1', vid_index: 1 } },
          { id: 'show2', title: 'Show Two', cover: '', extra: { vid: 'v3', vid_index: 3 } },
          { id: 'show3', title: 'Show Three', cover: '', extra: { vid: '', vid_index: 2 } }
        ],
        likes: [
          { id: 'show1', title: 'Show One', cover: '', extra: { vid: 'v1', vid_index: 1 } },
          { id: 'show1', title: 'Show One', cover: '', extra: { vid: 'v2', vid_index: 2 } }
        ],
        follows: [
          { id: 'show1', title: 'Show One', cover: '', extra: { up_to_date: false, vid_index: 2 } },
          { id: 'show2', title: 'Show Two', cover: '', extra: { up_to_date: true, vid_index: 3 } }
        ],
        reservations: [
          { id: 'show2', title: 'Show Two', cover: '', extra: { is_online: true } }
        ]
      };
      function page(list, cursor) {
        if (cursor === 'p2') return { items: list.slice(1), has_more: false, next_cursor: '', total: list.length };
        var more = list.length > 1;
        return { items: [list[0]], has_more: more, next_cursor: more ? 'p2' : '', total: list.length };
      }
      function ok(data) { return { type: 'result', data: data }; }
      return {
        manifest: {
          id: 'selftest-v2', name: 'SelfTest V2', version: '1.0', protocol: '2',
          capabilities: ['auth', 'favorite', 'follow', 'like', 'reservation', 'episodes', 'comments', 'search', 'detail'],
          comments: { detail_kind: 'review', requires_episode: false, episode_scoped_like: false },
          ui: { home_tabs: [] }
        },
        start: function (operation, args) {
          args = args || {};
          if (operation === 'login') {
            return ok({ auth: { cookie: 'selftest-session' },
                        user: { logged_in: true, user_id: 'u1', user_name: 'Tester', avatar: '' } });
          }
          if (operation === 'account') {
            var auth = (args.__auth && args.__auth.cookie) || '';
            return ok(auth === 'selftest-session'
              ? { logged_in: true, user_id: 'u1', user_name: 'Tester', avatar: '' }
              : { logged_in: false });
          }
          if (operation === 'favorites' || operation === 'likes' ||
              operation === 'follows' || operation === 'reservations') {
            return ok(page(rows[operation], args.cursor || ''));
          }
          if (operation === 'episodes') {
            return ok({ items: [
              { id: 'ep1', episode_id: 'ep1', index: 1, title: '第 1 集', duration_sec: 60 },
              { id: 'ep2', episode_id: 'ep2', index: 2, title: '第 2 集', duration_sec: 60 }
            ], has_more: false, next_cursor: '', total: 2 });
          }
          if (operation === 'detail') {
            return ok({ id: args.item_id || 'show1', title: 'Show One', cover: '',
                        description: 'Self test', type: 'series', episode_count: 2 });
          }
          if (operation === 'favorite' || operation === 'follow' || operation === 'like' ||
              operation === 'reserve') {
            return ok({});
          }
          if (operation === 'comments') {
            return ok({ items: [], total: 0, next: '', has_more: false, source: 'selftest' });
          }
          return { type: 'error', code: 'unsupported', message: 'unsupported ' + operation };
        },
        resume: function () { return { type: 'error', code: 'unsupported', message: 'unexpected http' }; }
      };
    })();
    """

    private static func makeV2Source() async throws -> LocalJsV2Source {
        let record = SourceRecord(id: "selftest-v2", name: "SelfTest V2", kind: .localJs)
        let source = LocalJsV2Source(record: record, script: v2Script, http: HTTPClient(),
                                     onRecordChanged: { _ in })
        try await source.load()
        return source
    }

    private static func testV2Source() async throws {
        let store = V2AuthStateStore.shared
        store.clearSource(sourceId: "selftest-v2")
        defer { store.clearSource(sourceId: "selftest-v2") }
        let source = try await makeV2Source()
        try require(source.supports(Cap.auth), "auth capability missing")
        try require(source.supports(Cap.favorite), "favorite capability missing")
        try require(source.supports(Cap.follow), "follow capability missing")
        let user = try await source.login(method: "custom", fields: ["phone": "10086"])
        try require(user.loggedIn && user.userId == "u1" && user.userName == "Tester", "login result")
        let restored = try await source.accountInfo()
        try require(restored.loggedIn && restored.userId == "u1", "account restore from saved auth")
        try require(store.auth(sourceId: "selftest-v2")?.str("cookie") == "selftest-session",
                    "V2 auth state persisted")
        try require(store.user(sourceId: "selftest-v2")?.userId == "u1", "V2 user state persisted")
        try require(source.detailCommentsKind() == "review", "manifest comments kind")
        try require(!source.detailCommentsRequireEpisode(), "manifest comments episode requirement")
        try require(!source.hasEpisodeScopedSocial(), "manifest episode scoped like")

        let groups = try await source.favoriteGroups()
        try require(groups.count == 3, "favorite groups count \(groups.count)")
        let show1 = groups.first { $0.item.id == "show1" }
        try require(show1?.hasShowFavorite == true, "show favorite row kept")
        let show1Episodes = show1?.episodes ?? []
        try require(show1Episodes == [FavoriteEpisode(vid: "v1", index: 1)], "show favorite episode")
        let show3 = groups.first { $0.item.id == "show3" }
        let show3Episodes = show3?.episodes ?? []
        try require(show3Episodes == [FavoriteEpisode(vid: "", index: 2)], "index-only favorite episode")
        let show1Favorite = try await source.showFavoriteStatus(itemId: "show1")
        try require(show1Favorite, "show1 favorite status")
        let show3Favorite = try await source.showFavoriteStatus(itemId: "show3")
        try require(!show3Favorite, "episode row is not show status")
        let resolved = try await source.favoriteEpisodeVid(itemId: "show3",
                                                           episode: FavoriteEpisode(vid: "", index: 2))
        try require(resolved == "ep2", "favorite episode vid resolution \(resolved ?? "nil")")
        let liked = try await source.likedAcrossPages(itemId: "show1", vid: "v2")
        try require(liked, "liked across pages")
        let followed = try await source.followedAcrossPages(itemId: "show1")
        try require(followed, "followed across pages")
        let reserved = try await source.reservedAcrossPages(itemId: "show2")
        try require(reserved, "reserved across pages")
        let favoriteIds = try await source.favoriteIdsAcrossPages()
        try require(favoriteIds == Set(["show1", "show2", "show3"]), "favorite ids across pages")
        try await source.setFavorite(itemId: "show1", favorite: false)
        try await source.setFollow(itemId: "show1", followed: false)
        try await source.setLike(itemId: "show1", liked: false, episodeId: "v1")
        try await source.setReservation(itemId: "show2", reserve: false)
        try await source.logout()
        let guest = try await source.accountInfo()
        try require(!guest.loggedIn, "logout clears restored account")
        source.close()
    }

    // MARK: - Player model smoke

    private static func testPlayerModel() async throws {
        let source = try await makeV2Source()
        let db = try Database(path: ":memory:")
        let library = LibraryStore(db: db)
        let defaults = UserDefaults(suiteName: "fp.selftest.player") ?? .standard
        defaults.removePersistentDomain(forName: "fp.selftest.player")
        let settings = SettingsStore(defaults: defaults)
        SeriesSpeedStore.clear(sourceId: source.record.id, itemId: "show1")
        defer { SeriesSpeedStore.clear(sourceId: source.record.id, itemId: "show1") }
        let request = PlaybackRequest(sourceId: source.record.id, itemId: "show1",
                                      title: "Show One", cover: "", episodeId: "ep1",
                                      episodeCount: 2, contentType: "")
        let vm = PlayerViewModel(source: source, library: library, settings: settings, request: request)
        try require(abs(vm.rate - 1.0) < 0.001, "default rate")
        vm.setRate(1.75)
        vm.persistRate()
        try require(SeriesSpeedStore.load(sourceId: source.record.id, itemId: "show1") == 1.75,
                    "per-series speed persisted")
        vm.togetherSetRate(2.25)
        try require(abs(vm.rate - 2.25) < 0.001, "together rate clamp/apply")
        vm.setTemporaryRate(2)
        try require(abs(vm.playbackSpeed - 2.0) < 0.001, "hold speed boost")
        vm.setTemporaryRate(nil)
        try require(abs(vm.playbackSpeed - 2.25) < 0.001, "hold speed restored")
        vm.isTogetherGuest = true
        vm.setRate(3.0)
        try require(abs(vm.rate - 2.25) < 0.001, "guest cannot change speed")
        vm.setTemporaryRate(2)
        try require(abs(vm.playbackSpeed - 2.25) < 0.001, "guest cannot hold boost")
        vm.isTogetherGuest = false
        vm.setNetworkWiFi(false)
        try require(settings.dataSaverActive(isWiFi: false), "data saver on cellular default")
        vm.updateSkipOverride(SeriesSkipOverride(enabled: true, introSec: 12, outroSec: 8))
        vm.applySkipNow()
        vm.stop()
        let offline = DownloadItem(
            id: "download-1", sourceId: "source-1", itemId: "item-1", title: "Title",
            cover: "", episodeId: "ep-1", episodeIndex: 1, episodeTitle: "第 1 集",
            contentType: "series", qualityLabel: "720P", container: "mp4",
            relativePath: "", status: "paused", progress: 0.4, bytes: 10, totalBytes: 25,
            error: nil, durationMs: 0, createdAt: 1, updatedAt: 2,
            preferredMaxHeight: 720, partialFile: "download-1.part"
        )
        let encoded = try JSONEncoder().encode(offline)
        let decoded = try JSONDecoder().decode(DownloadItem.self, from: encoded)
        try require(decoded.preferredMaxHeight == 720 && decoded.partialFile == "download-1.part",
                    "download metadata Codable")
        let offlineRequest = decoded.playbackRequest()
        try require(offlineRequest.sourceId == "source-1" && offlineRequest.offlineItem?.id == "download-1",
                    "offline playback request")
        source.close()
    }

    // MARK: - Resumable download (local Range server supplied by the runner)

    private static func testDownloadResume() async throws {
        try require(BackgroundDownloadManager.shared.usesBackgroundSession,
                    "download transport is not using Background URLSession")
        guard let rawURL = ProcessInfo.processInfo.environment["FP_SELFTEST_RANGE_URL"],
              let url = URL(string: rawURL) else {
            throw Failure(message: "missing FP_SELFTEST_RANGE_URL")
        }
        let full = Data("ABCDEFGHIJKLMNOPQRSTUVWXYZ".utf8)
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("fp-selftest-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let partial = directory.appendingPathComponent("resume.part")
        try Data(full.prefix(10)).write(to: partial)
        let box = ProgressBox()
        let resumedURL = try await DownloadTaskRunner.run(
            url: url, headers: [:], resumeFile: partial, resumeOffset: 10, maxBytes: 1024
        ) { written, expected in
            box.update(written: written, expected: expected)
        }
        let resumed = try Data(contentsOf: resumedURL)
        try require(resumedURL.standardizedFileURL == partial.standardizedFileURL,
                    "resume target path")
        try require(resumed == full, "resumed content mismatch")
        let progress = box.snapshot()
        try require(progress.written == Int64(full.count), "resume progress written \(progress.written)")
        try require(progress.expected == Int64(full.count), "resume progress expected \(progress.expected)")
        let fresh = directory.appendingPathComponent("fresh.part")
        let freshURL = try await DownloadTaskRunner.run(
            url: url, headers: [:], resumeFile: fresh, resumeOffset: 0, maxBytes: 1024
        ) { _, _ in }
        let freshData = try Data(contentsOf: freshURL)
        try require(freshData == full, "fresh download content mismatch")
    }

    /// Simulates the post-suspension/relaunch callback: a background task finished
    /// a ranged direct download and DownloadStore must append + finalize it.
    private static func testBackgroundRecovery() async throws {
        let store = DownloadStore.shared
        await store.waitUntilLoaded()
        let fileManager = FileManager.default
        let id = "selftest-bg-\(UUID().uuidString)"
        let directory = AppPaths.downloadsDirectory
        try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        let partialRelative = "\(id).part"
        let finalRelative = "\(id).mp4"
        let partialURL = directory.appendingPathComponent(partialRelative)
        let finalURL = directory.appendingPathComponent(finalRelative)
        defer { store.delete(id: id) }
        let full = Data("ABCDEFGHIJKLMNOPQRSTUVWXYZ".utf8)
        try Data(full.prefix(10)).write(to: partialURL)
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        store.seedDownloadForSelfTest(DownloadItem(
            id: id, sourceId: "selftest", itemId: id, title: "Background Recovery",
            cover: "", episodeId: "e1", episodeIndex: 1, episodeTitle: "E1",
            contentType: "movie", qualityLabel: "测试", container: "mp4",
            relativePath: finalRelative, status: "downloading", progress: 0.2,
            bytes: 10, totalBytes: Int64(full.count), error: nil, durationMs: 0,
            createdAt: now, updatedAt: now, preferredMaxHeight: nil,
            partialFile: partialRelative
        ))
        let staged = fileManager.temporaryDirectory
            .appendingPathComponent("\(id)-staged.tmp")
        try Data(full.dropFirst(10)).write(to: staged)
        let remote = URL(string: "https://example.com/media.mp4")!
        guard let response = HTTPURLResponse(
            url: remote, statusCode: 206, httpVersion: "HTTP/1.1",
            headerFields: ["Content-Range": "bytes 10-25/26"]
        ) else {
            throw Failure(message: "cannot build recovery response")
        }
        let metadata: JSONObject = [
            "kind": "direct",
            "downloadId": id,
            "finalFile": finalRelative,
            "partialFile": partialRelative,
            "resumeOffset": 10,
            "needsCenc": false,
            "keyHex": "",
            "qualityLabel": "测试",
        ]
        await store.handleBackgroundRecovery(metadata: metadata, stagedURL: staged, response: response)
        let restored = store.item(id: id)
        try require(restored?.isCompleted == true, "background recovery did not complete")
        try require(restored?.relativePath == finalRelative, "background recovery path mismatch")
        let completed = try Data(contentsOf: finalURL)
        try require(completed == full, "background recovery content mismatch")
        try require(!fileManager.fileExists(atPath: partialURL.path),
                    "background recovery left partial file")
    }

    private static func testProxyEchHelpers() async throws {
        let remote = URL(string: "https://example.com/a/master.m3u8?token=1")!
        let custom = HLSHeaderResource.customURL(for: remote)
        try require(custom?.scheme == "fp-hls" && custom?.host == "example.com" &&
                    custom?.path == "/a/master.m3u8" && custom?.query == "token=1",
                    "HLS header proxy URL mapping")
        let playlist = """
        #EXTM3U
        #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
        #EXT-X-MAP:URI="init.mp4"
        #EXT-X-STREAM-INF:BANDWIDTH=1000
        seg.ts
        """
        let hlsResource = HLSHeaderResource(headers: [:], expires: "")
        let rewritten = hlsResource.rewritePlaylist(
            playlist, base: URL(string: "https://example.com/a/master.m3u8")!
        )
        try require(rewritten.contains("URI=\"fp-hls://example.com/a/key.bin\""),
                    "HLS key URI rewrite")
        try require(rewritten.contains("URI=\"fp-hls://example.com/a/init.mp4\""),
                    "HLS map URI rewrite")
        try require(rewritten.contains("fp-hls://example.com/a/seg.ts"),
                    "HLS segment URI rewrite")
        EchChallengeCenter.shared.dismiss()
        EchChallengeCenter.shared.present(host: "example.com",
                                          urlString: "https://example.com/challenge")
        try require(EchChallengeCenter.shared.challenge?.host == "example.com",
                    "ECH challenge presentation")
        EchChallengeCenter.shared.dismiss()
        try require(EchChallengeCenter.shared.challenge == nil, "ECH challenge dismiss")
        CrashLogger.clear()
        CrashLogger.record("selftest crash entry")
        try require(CrashLogger.read().contains("selftest crash entry"), "crash log write/read")
        CrashLogger.clear()
        try require(CrashLogger.read().isEmpty, "crash log clear")
    }

    // MARK: - Together cross-source join

    private static func makeProtocolRecord(id: String, name: String) -> SourceRecord {
        let ui: JSONObject = ["home_tabs": [Any]()]
        let manifest: JSONObject = [
            "id": id, "name": name, "version": "1", "protocol": "1",
            "capabilities": ["feed"], "ui": ui,
        ]
        var record = SourceRecord(id: id, name: name, kind: .protocolSource)
        record.baseUrl = "https://\(id).example.com"
        record.manifestJson = jsonStringify(manifest) ?? ""
        return record
    }

    private static func testTogetherJoin() async throws {
        let db = try Database(path: ":memory:")
        let store = SourceStore(db: db)
        let library = LibraryStore(db: db)
        let defaults = UserDefaults(suiteName: "fp.selftest.together") ?? .standard
        defaults.removePersistentDomain(forName: "fp.selftest.together")
        let settings = SettingsStore(defaults: defaults)
        let registry = SourceRegistry(store: store, settings: settings, library: library, http: HTTPClient())
        let first = makeProtocolRecord(id: "selftest-source-a", name: "Source A")
        let second = makeProtocolRecord(id: "selftest-source-b", name: "Source B")
        try await store.upsert(first)
        try await store.upsert(second)
        await registry.refreshList()
        await registry.select(first.id, persist: false)
        try require(registry.activeRecord?.id == first.id && registry.status == .ready,
                    "initial source selection")
        let coordinator = PlayerCoordinator()
        let state = TogetherRemoteState(
            itemId: "item-b", episodeId: "ep-b", playing: true, positionMs: 4321,
            speed: 1.0, sourceId: second.id, title: "Host Show", cover: "",
            episodeIndex: 2, viaRelay: true, seekAt: 0, hostId: "host"
        )
        let accepted = await TogetherJoinRouter.open(state, fallbackSourceId: first.id,
                                                     registry: registry, coordinator: coordinator)
        try require(accepted, "cross-source join accepted")
        try require(registry.activeRecord?.id == second.id && registry.status == .ready,
                    "source switched for together join")
        try require(coordinator.request?.sourceId == second.id &&
                    coordinator.request?.itemId == "item-b" &&
                    coordinator.request?.episodeId == "ep-b" &&
                    coordinator.request?.startPositionMs == 4321,
                    "joined playback request")
        coordinator.close()
        var missing = state
        missing.sourceId = "missing-source"
        let rejected = await TogetherJoinRouter.open(missing, fallbackSourceId: first.id,
                                                     registry: registry, coordinator: coordinator)
        try require(!rejected && coordinator.request == nil, "missing source rejected")
        let firstRequest = PlaybackRequest(sourceId: second.id, itemId: "item-one",
                                           title: "One", cover: "", episodeId: "ep-one")
        coordinator.open(firstRequest)
        let replacement = PlaybackRequest(sourceId: second.id, itemId: "item-two",
                                          title: "Two", cover: "", episodeId: "ep-two")
        coordinator.replace(replacement)
        try require(coordinator.request?.id == replacement.id &&
                    coordinator.request?.itemId == "item-two", "coordinator replace request")
        registry.closeActive()
    }
}
