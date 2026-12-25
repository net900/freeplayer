import Foundation

/// Disk snapshots for the home first screen. Restoring the last visible page
/// lets the feed and showcase draw content before the JS runtime and network
/// refresh finish. Files are bounded, expire after two weeks, contain only
/// public catalog fields and are read/written on a private utility queue.
struct FeedSnapshot {
    var sourceId: String
    var tabs: [HomeTab]
    var tabIndex: Int
    var items: [Item]
    var next: String
    var canLoadMore: Bool
    var savedAt: Int64
}

struct ShowcaseRowSnapshot {
    var tab: HomeTab
    var items: [Item]
    var isNew: Bool
}

struct ShowcaseSnapshot {
    var sourceId: String
    var hero: [Item]
    var rows: [ShowcaseRowSnapshot]
    var savedAt: Int64
}

private enum HomeSnapshotCoding {
    static let maxBytes = 1024 * 1024
    static let maxAgeMs: Int64 = 14 * 24 * 60 * 60 * 1000

    static var directory: URL {
        AppPaths.applicationSupport.appendingPathComponent("home_snapshots", isDirectory: true)
    }

    static var nowMs: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    static func fileURL(_ name: String) -> URL {
        let digest = fpSHA256(Data(name.utf8)).prefix(16)
        return directory.appendingPathComponent("\(name.prefix(while: { $0 != ":" }))_\(digest).json")
    }

    static func read(_ name: String, sourceId: String) -> JSONObject? {
        let file = fileURL(name)
        guard let values = try? file.resourceValues(forKeys: [.fileSizeKey]), let size = values.fileSize,
              size > 0, size <= maxBytes,
              let data = try? Data(contentsOf: file, options: [.mappedIfSafe]),
              let root = parseJSONObject(data),
              root.int("version") == 1, root.str("source_id") == sourceId else { return nil }
        let savedAt = root.long("saved_at")
        guard savedAt > 0, nowMs - savedAt <= maxAgeMs else { return nil }
        return root
    }

    static func write(_ payload: JSONObject, name: String) {
        guard JSONSerialization.isValidJSONObject(payload),
              let data = try? JSONSerialization.data(withJSONObject: payload),
              data.count <= maxBytes else { return }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try? data.write(to: fileURL(name), options: .atomic)
    }

    static func itemJson(_ item: Item) -> JSONObject {
        var out: JSONObject = [
            "id": item.id, "title": item.title, "cover": item.cover,
            "description": item.description, "type": item.type,
            "updated_at": item.updatedAt, "episode_count": item.episodeCount,
            "badges": item.badges, "tags": item.tags,
        ]
        if let extra = item.extra { out["extra"] = extra }
        return out
    }

    static func tabJson(_ tab: HomeTab) -> JSONObject {
        [
            "key": tab.key, "title": tab.title, "channel": tab.channel,
            "requires_auth": tab.requiresAuth, "category_tag": tab.categoryTag,
        ]
    }

    static func tabFrom(_ row: JSONObject) -> HomeTab? {
        let title = row.str("title").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { return nil }
        return HomeTab(
            key: row.str("key"), title: title,
            channel: row.str("channel").trimmingCharacters(in: .whitespacesAndNewlines),
            requiresAuth: row.bool("requires_auth"),
            categoryTag: row.str("category_tag").trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }

    static func items(from array: [Any]?, limit: Int) -> [Item] {
        var seen = Set<String>()
        var out: [Item] = []
        for item in objects(from: array).map(Item.from) {
            guard !item.id.isEmpty, seen.insert(item.id).inserted else { continue }
            out.append(item)
            if out.count >= limit { break }
        }
        return out
    }
}

final class FeedSnapshotStore {
    static let shared = FeedSnapshotStore()
    private static let maxItems = 40
    private static let maxTabs = 12

    private let queue = DispatchQueue(label: "cn.freeplayer.mini.feed-snapshots", qos: .utility)

    func load(sourceId: String) async -> FeedSnapshot? {
        guard !sourceId.isEmpty else { return nil }
        return await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: self.loadLocked(sourceId)) }
        }
    }

    func save(sourceId: String, tabs: [HomeTab], tabIndex: Int, items: [Item], next: String, canLoadMore: Bool) {
        guard !sourceId.isEmpty, !items.isEmpty, !tabs.isEmpty, tabs.indices.contains(tabIndex) else { return }
        var savedTabs = Array(tabs.prefix(Self.maxTabs))
        var savedTabIndex = tabIndex
        if savedTabIndex >= savedTabs.count {
            savedTabs[savedTabs.count - 1] = tabs[tabIndex]
            savedTabIndex = savedTabs.count - 1
        }
        let savedItems = Array(items.prefix(Self.maxItems))
        queue.async {
            let lastTab = max(0, savedTabs.count - 1)
            let payload: JSONObject = [
                "version": 1,
                "source_id": sourceId,
                "tab_index": min(max(0, savedTabIndex), lastTab),
                "tabs": savedTabs.map(HomeSnapshotCoding.tabJson),
                "items": savedItems.map(HomeSnapshotCoding.itemJson),
                "next": next,
                "can_load_more": canLoadMore,
                "saved_at": HomeSnapshotCoding.nowMs,
            ]
            HomeSnapshotCoding.write(payload, name: "feed:\(sourceId)")
        }
    }

    private func loadLocked(_ sourceId: String) -> FeedSnapshot? {
        guard let root = HomeSnapshotCoding.read("feed:\(sourceId)", sourceId: sourceId) else { return nil }
        let items = HomeSnapshotCoding.items(from: root.arr("items"), limit: Self.maxItems)
        guard !items.isEmpty else { return nil }
        var seenTabs = Set<String>()
        let tabs = objects(from: root.arr("tabs")).prefix(Self.maxTabs)
            .compactMap(HomeSnapshotCoding.tabFrom)
            .filter { seenTabs.insert($0.id).inserted }
        return FeedSnapshot(
            sourceId: sourceId, tabs: Array(tabs), tabIndex: root.int("tab_index"),
            items: items, next: root.str("next"), canLoadMore: root.bool("can_load_more"),
            savedAt: root.long("saved_at")
        )
    }
}

final class ShowcaseSnapshotStore {
    static let shared = ShowcaseSnapshotStore()
    private static let maxHero = 12
    private static let maxRows = 8
    private static let maxRowItems = 16

    private let queue = DispatchQueue(label: "cn.freeplayer.mini.showcase-snapshots", qos: .utility)

    func load(sourceId: String) async -> ShowcaseSnapshot? {
        guard !sourceId.isEmpty else { return nil }
        return await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: self.loadLocked(sourceId)) }
        }
    }

    func save(sourceId: String, hero: [Item], rows: [ShowcaseRowSnapshot]) {
        guard !sourceId.isEmpty, !hero.isEmpty || !rows.isEmpty else { return }
        let savedHero = Array(hero.prefix(Self.maxHero))
        let savedRows = rows.prefix(Self.maxRows).map { row in
            ShowcaseRowSnapshot(tab: row.tab, items: Array(row.items.prefix(Self.maxRowItems)), isNew: row.isNew)
        }.filter { !$0.items.isEmpty }
        queue.async {
            let payload: JSONObject = [
                "version": 1,
                "source_id": sourceId,
                "hero": savedHero.map(HomeSnapshotCoding.itemJson),
                "rows": savedRows.map { row -> JSONObject in
                    [
                        "tab": HomeSnapshotCoding.tabJson(row.tab),
                        "is_new": row.isNew,
                        "items": row.items.map(HomeSnapshotCoding.itemJson),
                    ]
                },
                "saved_at": HomeSnapshotCoding.nowMs,
            ]
            HomeSnapshotCoding.write(payload, name: "showcase:\(sourceId)")
        }
    }

    private func loadLocked(_ sourceId: String) -> ShowcaseSnapshot? {
        guard let root = HomeSnapshotCoding.read("showcase:\(sourceId)", sourceId: sourceId) else { return nil }
        let hero = HomeSnapshotCoding.items(from: root.arr("hero"), limit: Self.maxHero)
        let rows = objects(from: root.arr("rows")).prefix(Self.maxRows).compactMap { row -> ShowcaseRowSnapshot? in
            guard let tab = row.obj("tab").flatMap(HomeSnapshotCoding.tabFrom) else { return nil }
            let items = HomeSnapshotCoding.items(from: row.arr("items"), limit: Self.maxRowItems)
            guard !items.isEmpty else { return nil }
            return ShowcaseRowSnapshot(tab: tab, items: items, isNew: row.bool("is_new"))
        }
        guard !hero.isEmpty || !rows.isEmpty else { return nil }
        return ShowcaseSnapshot(sourceId: sourceId, hero: hero, rows: rows, savedAt: root.long("saved_at"))
    }
}
