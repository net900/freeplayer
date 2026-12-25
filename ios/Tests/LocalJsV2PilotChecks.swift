// Offline macOS CLI check. From ios/ with Xcode command-line tools:
//   build=$(mktemp -d)
//   xcrun --sdk macosx swiftc -swift-version 5 -target "$(uname -m)-apple-macosx12.0" \
//     FreePlayerMini/Core/{JSON,Models,SourceAdapter,LocalJsV2Runtime,LocalJsV2Transport,LocalJsV2Source}.swift \
//     Tests/LocalJsV2PilotChecks.swift -o "$build/v2-checks"
//   "$build/v2-checks" /path/to/freeplayer-server/protocol-v2
// No application, AVPlayer, simulator, browser or listener is started.
import Foundation

@main
struct LocalJsV2PilotChecks {
    static func main() async throws {
        guard CommandLine.arguments.count == 2 else { throw CheckError("Supply the protocol-v2 fixture directory") }
        try verifyRound11PureHelpers()
        let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
        let catalog = try read("hongguo-catalog.js", at: directory)
        let catalogCases = try cases("catalog-fixtures.json", at: directory)
        let catalogOrigin = try LocalJsV2Origin("https://hongguo-fixture.invalid")
        for row in catalogCases {
            let replay = Replay(row)
            let pilot = try LocalJsV2Pilot(id: "hongguo-v2-pilot", name: "Catalog", trustedScript: catalog,
                                           origins: [catalogOrigin], transport: replay.transport)
            let source = LocalJsV2Source(pilot: pilot)
            try await source.load()
            try check(source.capabilities == ["search", "detail", "episodes"], "catalog capabilities")
            let args = row.obj("args") ?? [:]
            let expected = row.obj("expected") ?? [:]
            let data = expected.obj("data") ?? [:]
            let name = row.str("name")
            do {
                switch row.str("operation") {
                case "search":
                    let result = try await source.search(q: args.str("q"), cursor: args.str("cursor"),
                                                         limit: args.int("limit"), tabType: 0)
                    let items = objects(from: data.arr("items"))
                    try check(result.items.map(\.id) == items.map { $0.str("id") }, name)
                    try check(result.items.map(\.title) == items.map { $0.str("title") }, name)
                    try check(result.items.allSatisfy { $0.cover.isEmpty }, "no external artwork handoff")
                    try check(result.next == data.str("next_cursor"), name)
                case "detail":
                    let result = try await source.detail(id: args.str("item_id"))
                    try check(result.id == data.str("id") && result.title == data.str("title") &&
                              result.description == data.str("description") && result.episodeCount == data.int("episode_count"), name)
                case "episodes":
                    let result = try await source.episodes(id: args.str("item_id"), cursor: args.str("cursor"))
                    let episodes = objects(from: data.arr("items"))
                    try check(result.episodes.map(\.id) == episodes.map { $0.str("episode_id") }, name)
                    try check(result.episodes.map(\.index) == episodes.map { $0.int("index") }, name)
                    try check(result.episodes.map(\.durationSec) == episodes.map { $0.int("duration_sec") }, name)
                    try check(result.next == data.str("next_cursor"), name)
                default: throw CheckError("unknown operation: \(name)")
                }
                try check(expected.str("type") == "result", name)
            } catch let error as SourceError {
                try verifyBusiness(error, expected: expected, name: name)
            }
            try replay.verifyConsumed()
        }

        let play = try read("direct-play.js", at: directory)
        let playCases = try cases("direct-fixtures.json", at: directory)
        for row in playCases {
            let replay = Replay(row)
            let source = try LocalJsV2Source.directFixture(trustedScript: play, replay: replay.transport)
            try await source.load()
            try check(!source.capabilities.contains(Cap.play), "fixture must not advertise real playback")
            let args = row.obj("args") ?? [:]
            let request = PlayRequest(itemId: args.str("item_id"), episodeId: args.str("episode_id"),
                                      quality: args.str("quality"), maxHeight: args.int("max_height"),
                                      prewarm: args.bool("prewarm"), skipWarm: args.bool("skip_warm"), preview: args.bool("preview"))
            try await rejects(.unsupported) { _ = try await source.play(request: request) }
            let expected = row.obj("expected") ?? [:]
            let name = row.str("name")
            do {
                let result = try await source.resolveDirectFixturePlan(request, now: Date(timeIntervalSince1970: 1_800_000_000))
                let data = expected.obj("data") ?? [:]
                let stream = objects(from: data.arr("streams")).first ?? [:]
                try check(expected.str("type") == "result", name)
                try check(result.itemId == data.str("item_id") && result.episodeId == data.str("episode_id"), name)
                try check(result.expiresAt == data.str("expires_at"), name)
                try check(!result.decryption.required && result.decryption.algorithm == "none" && result.decryption.location == "none", name)
                try check(result.bestStream?.url == stream.str("url") && result.bestStream?.mimeType == "video/mp4" &&
                          result.bestStream?.codec == "h264" && result.bestStream?.height == stream.int("height"), name)
            } catch let error as SourceError {
                try verifyBusiness(error, expected: expected, name: name)
            }
            try replay.verifyConsumed()
        }

        // The script checks the protection flag but intentionally does not vet the media URL.
        // Prove the host rejects both disallowed origins and expired URLs independently.
        for (url, expiry) in [("https://wrong.invalid/media/a.mp4", 4_102_444_800 as Int64),
                              ("https://direct-fixture.invalid/media/a.mp4", 1 as Int64)] {
            let body = jsonStringify(["url": url, "expires_at": expiry, "codec": "h264", "protected": false]) ?? ""
            let source = try LocalJsV2Source.directFixture(trustedScript: play, replay: LocalJsV2Transport { _, _ in
                LocalJsV2HTTPResponse(status: 200, body: body)
            })
            try await source.load()
            try await rejects(.parse) {
                _ = try await source.resolveDirectFixturePlan(PlayRequest(itemId: "test", episodeId: "e1"),
                                                              now: Date(timeIntervalSince1970: 1_800_000_000))
            }
        }

        // Host policies, independent of what the scripts promise in the manifest.
        for invalidURL in ["http://hongguo-fixture.invalid/a", "https://hongguo-fixture.invalid:444/a",
                           "https://hongguo-fixture.invalid.evil.invalid/a", "https://user@hongguo-fixture.invalid/a",
                           "https://hongguo-fixture.invalid/a#b", "https://hongguo-fixture.invalid:/a"] {
            try await rejects(.http) {
                _ = try LocalJsV2HTTPRequest(["method": "GET", "url": invalidURL], origins: [catalogOrigin])
            }
        }
        try await rejects(.http) {
            _ = try LocalJsV2HTTPRequest(["method": "GET", "url": "https://hongguo-fixture.invalid/a",
                                          "headers": ["Authorization": "secret"]], origins: [catalogOrigin])
        }
        try await rejects(.http) { try LocalJsV2HTTPResponse(status: 302, body: "").validate() }
        try await rejects(.parse) { try LocalJsV2HTTPResponse(status: 200, body: String(repeating: "a", count: 262_145)).validate() }

        let looping = """
            var __FP_SOURCE_V2 = (function () {
              function again() { return {type:'http', request:{method:'GET', url:'https://hongguo-fixture.invalid/again'}, state:{}}; }
              return {manifest:{id:'loop',name:'Loop',protocol:'2',capabilities:['search','auth']}, start:again, resume:again};
            })();
            """
        var visits = 0
        let loopPilot = try LocalJsV2Pilot(id: "loop", name: "Loop", trustedScript: looping,
                                          origins: [catalogOrigin], transport: LocalJsV2Transport { _, _ in
            visits += 1
            return LocalJsV2HTTPResponse(status: 200, body: "{}")
        })
        let loopSource = LocalJsV2Source(pilot: loopPilot)
        try await loopSource.load()
        try check(loopSource.capabilities == ["search"], "unimplemented capabilities are stripped")
        try await rejects(.http) { _ = try await loopSource.search(q: "test", cursor: "", limit: 1, tabType: 0) }
        try check(visits == 4, "continuation request cap")

        // Last: the running timeout quarantines the one V2 lane for this process.
        let started = DispatchTime.now()
        try await rejects(.timeout) {
            _ = try await LocalJsV2Runtime.shared.evaluate("var until=Date.now()+6000; while(Date.now()<until) {}",
                                                           action: "manifest", by: started + .seconds(8))
        }
        try check(DispatchTime.now() < started + .seconds(6), "watchdog releases caller before JS finishes")
        try await rejects(.js) { try await loopSource.load() }
        print("Passed \(catalogCases.count) catalog and \(playCases.count) direct fixtures, plus V2 host boundary checks.")
    }

    // Pure Round 11 helper checks (no fixtures, no UIKit/SQLite): category
    // selector pass-through, monotonic history merge, and done/stats semantics.
    private static func verifyRound11PureHelpers() throws {
        let groups = [
            FilterGroup(key: "genre", title: "体裁", multi: false, dependsOn: "", options: [
                FilterOption(id: "", label: "全部", parent: ""),
                FilterOption(id: "comic_series", label: "漫剧", parent: ""),
                FilterOption(id: "ai_series", label: "AI剧", parent: ""),
            ]),
            FilterGroup(key: "content_type", title: "系列剧", multi: false, dependsOn: "", options: [
                FilterOption(id: "series", label: "系列剧", parent: ""),
            ]),
            FilterGroup(key: "category_dim_art_style", title: "画风", multi: true, dependsOn: "content_type", options: [
                FilterOption(id: "a1", label: "日漫", parent: "series"),
                FilterOption(id: "a2", label: "国漫", parent: "series"),
                FilterOption(id: "b1", label: "其他", parent: "movie"),
            ]),
            FilterGroup(key: "update_status", title: "状态", multi: true, dependsOn: "", options: [
                FilterOption(id: "done", label: "完结", parent: ""),
                FilterOption(id: "ongoing", label: "连载", parent: ""),
            ]),
            FilterGroup(key: "category_dim_theme", title: "主题", multi: true, dependsOn: "", options: [
                FilterOption(id: "t1", label: "重生", parent: ""),
                FilterOption(id: "t2", label: "逆袭", parent: ""),
            ]),
        ]
        var selection: [String: Set<String>] = [
            "genre": ["comic_series"],
            "content_type": ["series"],
            "category_dim_art_style": ["a1", "a2"],
            "update_status": ["ongoing", "done"],
            "category_dim_theme": ["t1", "t2"],
        ]
        let params = CategoryFilterQuery.params(groups: groups, selection: selection, tag: "comic_series")
        try check(params["genre"] == "comic_series", "category genre param")
        try check(params["content_type"] == "series", "category arbitrary key param")
        try check(params["update_status"] == "done,ongoing", "category multi-select joined")
        try check(params["category_dim_art_style"] == "a1,a2", "category art style param")
        try check(params["theme"] == "t1,t2" && params["area"] == "t1,t2", "category legacy aliases")
        let meta = CategoryFilterQuery.metaParams(groups: groups, selection: selection, tag: "comic_series")
        try check(meta["tag"] == "comic_series" && meta["type"] == "comic_series", "meta tag compatibility")
        try check(meta["genre"] == "comic_series" && meta["content_type"] == "series", "meta genre/content_type")
        try check(meta["scene"] == "comic_series", "meta scene derivation")
        var stale = selection
        stale["removed_group"] = ["x"]
        stale["update_status"] = ["removed", "done"]
        stale["category_dim_art_style"] = ["a1", "b1"]
        let reconciled = CategoryFilterQuery.reconcile(groups: groups, selection: stale)
        try check(reconciled["removed_group"] == nil, "reconcile removes unknown group")
        try check(reconciled["update_status"] == Set(["done"]), "reconcile removes stale option")
        try check(reconciled["category_dim_art_style"] == Set(["a1"]), "reconcile honors depends_on")
        let options = groups[2].visibleOptions(in: selection)
        try check(options.map(\.id) == ["a1", "a2"], "visible options honor parent")

        func entry(id: String, episode: String, index: Int, pos: Int64, dur: Int64, updated: Int64,
                   count: Int = 80, done: Bool = false) -> LibraryEntry {
            LibraryEntry(sourceId: "s", itemId: id, title: id, cover: "", episodeId: episode,
                         episodeIndex: index, positionMs: pos, durationMs: dur, updatedAt: updated,
                         episodeCount: count, done: done)
        }
        let local = entry(id: "a", episode: "e5", index: 5, pos: 30_000, dur: 100_000, updated: 200)
        let olderRemote = entry(id: "a", episode: "e5", index: 5, pos: 80_000, dur: 100_000, updated: 100)
        let kept = HistoryMerge.merge(local: local, remote: olderRemote)
        try check(kept.positionMs == 30_000 && kept.updatedAt == 200, "older remote keeps local")
        let sameShorter = entry(id: "a", episode: "e5", index: 5, pos: 10_000, dur: 100_000, updated: 300)
        let sameKept = HistoryMerge.merge(local: local, remote: sameShorter)
        try check(sameKept.positionMs == 30_000, "same episode keeps farther position")
        let newerFarther = entry(id: "a", episode: "e5", index: 5, pos: 60_000, dur: 100_000, updated: 400)
        let advanced = HistoryMerge.merge(local: local, remote: newerFarther)
        try check(advanced.positionMs == 60_000 && advanced.updatedAt == 400, "newer farther remote advances")
        let lowerEpisode = entry(id: "a", episode: "e3", index: 3, pos: 90_000, dur: 100_000, updated: 500)
        let noRegress = HistoryMerge.merge(local: local, remote: lowerEpisode)
        try check(noRegress.episodeIndex == 5 && noRegress.episodeId == "e5", "later episode never regresses")
        let rewatch = entry(id: "a", episode: "e5", index: 5, pos: 40_000, dur: 100_000, updated: 600)
        let oldFinished = entry(id: "a", episode: "e5", index: 5, pos: 100_000, dur: 100_000, updated: 500, done: true)
        let rewatchKept = HistoryMerge.merge(local: rewatch, remote: oldFinished)
        try check(rewatchKept.positionMs == 40_000 && !rewatchKept.done, "newer local rewatch protected")
        let nextEpisode = entry(id: "a", episode: "e6", index: 6, pos: 12_000, dur: 100_000, updated: 700)
        let nextAdvanced = HistoryMerge.merge(local: local, remote: nextEpisode)
        try check(nextAdvanced.episodeId == "e6" && nextAdvanced.episodeIndex == 6, "newer later episode advances")

        let partialRow = EpisodeProgress(sourceId: "s", itemId: "a", episodeId: "e5", episodeIndex: 5,
                                         positionMs: 100_000, durationMs: 100_000, done: true, updatedAt: 10)
        let partialEntry = entry(id: "a", episode: "e5", index: 5, pos: 100_000, dur: 100_000, updated: 10)
        try check(!HistoryCompletion.isFinished(entry: partialEntry, progress: [partialRow]), "ep5 of 80 is not finished")
        let lastRow = EpisodeProgress(sourceId: "s", itemId: "a", episodeId: "e80", episodeIndex: 80,
                                      positionMs: 90_000, durationMs: 100_000, done: true, updatedAt: 20)
        let lastEntry = entry(id: "a", episode: "e80", index: 80, pos: 90_000, dur: 100_000, updated: 20)
        try check(HistoryCompletion.isFinished(entry: lastEntry, progress: [lastRow]), "last episode done is finished")
        let legacyPartial = entry(id: "b", episode: "e5", index: 5, pos: 100_000, dur: 100_000, updated: 10)
        try check(!HistoryCompletion.isFinished(entry: legacyPartial, progress: []), "legacy partial is not watched")
        let legacyLast = entry(id: "b", episode: "e80", index: 80, pos: 100_000, dur: 100_000, updated: 10)
        try check(HistoryCompletion.isFinished(entry: legacyLast, progress: []), "legacy last episode watched")
        var inflated = entry(id: "c", episode: "e80", index: 80, pos: 100_000, dur: 100_000, updated: 10, count: 1000)
        inflated.episodeCount = 1000
        try check(HistoryCompletion.effectiveEpisodeCount(entry: inflated, progress: [lastRow]) == 80,
                  "inflated cloud count clamped")
        try check(EpisodeProgress.isDone(positionMs: 95_000, durationMs: 100_000, ended: false),
                  "remaining 5s marks done")
        try check(!EpisodeProgress.isDone(positionMs: 94_000, durationMs: 100_000, ended: false),
                  "remaining 6s is partial")
        try check(EpisodeProgress.isDone(positionMs: 3_000, durationMs: 100_000, ended: true),
                  "ended marks done even near start")
        let rewatchRow = EpisodeProgress(sourceId: "s", itemId: "a", episodeId: "e5", episodeIndex: 5,
                                         positionMs: 30_000, durationMs: 100_000, done: true, updatedAt: 30)
        try check(rewatchRow.resumePositionMs == 30_000, "rewatch partial resumes while done stays sticky")
        let endedRow = EpisodeProgress(sourceId: "s", itemId: "a", episodeId: "e5", episodeIndex: 5,
                                       positionMs: 100_000, durationMs: 100_000, done: true, updatedAt: 30)
        try check(endedRow.resumePositionMs == 0, "completed episode starts from zero on replay")
    }

    private static func rejects(_ kind: SourceErrorKind, _ run: () async throws -> Void) async throws {
        do { try await run() }
        catch let error as SourceError where error.kind == kind { return }
        throw CheckError("expected host error \(kind)")
    }

    private static func verifyBusiness(_ error: SourceError, expected: JSONObject, name: String) throws {
        let codes = ["not_found": 404, "bad_request": 400, "unsupported": 501]
        try check(expected.str("type") == "error" && error.code == codes[expected.str("code")] &&
                  error.message == expected.str("message"), name)
    }

    private static func check(_ condition: Bool, _ name: String) throws {
        if !condition { throw CheckError(name) }
    }

    private static func read(_ name: String, at directory: URL) throws -> String {
        try String(contentsOf: directory.appendingPathComponent(name), encoding: .utf8)
    }

    private static func cases(_ name: String, at directory: URL) throws -> [JSONObject] {
        guard let result = try parseJSONObject(read(name, at: directory))?["cases"] as? [JSONObject] else {
            throw CheckError("invalid cases: \(name)")
        }
        return result
    }

    private struct CheckError: Error { let message: String; init(_ message: String) { self.message = message } }

    private final class Replay {
        let exchanges: [JSONObject]
        var index = 0

        init(_ row: JSONObject) { exchanges = objects(from: row.arr("exchanges")) }

        var transport: LocalJsV2Transport {
            LocalJsV2Transport { [self] request, seconds in
                guard seconds > 0, seconds <= 4, index < exchanges.count,
                      let expected = exchanges[index].obj("request"), let response = exchanges[index].obj("response"),
                      request.method == expected.str("method"), request.url.absoluteString == expected.str("url"),
                      request.body == (expected["body"] as? String) else { throw CheckError("unexpected exchange #\(index)") }
                index += 1
                return LocalJsV2HTTPResponse(status: response.int("status"), body: response.str("body"))
            }
        }

        func verifyConsumed() throws { try check(index == exchanges.count, "unused exchanges") }
    }
}
