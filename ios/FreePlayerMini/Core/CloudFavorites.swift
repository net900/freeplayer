import Foundation

/// A cloud favorite row can describe either a work or one of its episodes.
/// Mirrors Android's `FavoriteEpisode` fields (vid/vid_index/episode_id/episode_index).
struct FavoriteEpisode: Hashable {
    var vid: String
    var index: Int
}

struct CloudFavoriteGroup {
    var item: Item
    var hasShowFavorite: Bool
    var episodes: [FavoriteEpisode]
}

extension Item {
    private func favoriteField(_ key: String) -> String {
        guard let value = extra?[key] else { return "" }
        if let text = value as? String {
            return text.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if let number = value as? NSNumber {
            return number.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if let number = value as? Int {
            return String(number)
        }
        if let number = value as? Double {
            return String(number)
        }
        return ""
    }

    func favoriteEpisode() -> FavoriteEpisode? {
        let explicitVid = favoriteField("vid")
        let vid = explicitVid.isEmpty ? favoriteField("episode_id") : explicitVid
        let rawIndex = Int(favoriteField("vid_index")) ?? 0
        let index = rawIndex > 0 ? rawIndex : max(0, Int(favoriteField("episode_index")) ?? 0)
        return vid.isEmpty && index <= 0 ? nil : FavoriteEpisode(vid: vid, index: index)
    }
}

/// Item.id is the work; vid/index (when present) belongs to the returned episode.
/// Rows for episodes are grouped under their work without conflating different works.
func groupFavoriteRows(_ rows: [Item]) -> [CloudFavoriteGroup] {
    var order: [String] = []
    var buckets: [String: [Item]] = [:]
    for row in rows where !row.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
        if buckets[row.id] == nil { order.append(row.id) }
        buckets[row.id, default: []].append(row)
    }
    return order.compactMap { id -> CloudFavoriteGroup? in
        guard let items = buckets[id], !items.isEmpty else { return nil }
        let showRows = items.filter { $0.favoriteEpisode() == nil }
        let episodes = items.compactMap { $0.favoriteEpisode() }
        var identifiedOrder: [String] = []
        var identifiedByVid: [String: FavoriteEpisode] = [:]
        for episode in episodes where !episode.vid.isEmpty {
            if let existing = identifiedByVid[episode.vid] {
                if existing.index <= 0 && episode.index > 0 { identifiedByVid[episode.vid] = episode }
            } else {
                identifiedOrder.append(episode.vid)
                identifiedByVid[episode.vid] = episode
            }
        }
        let identified = identifiedOrder.compactMap { identifiedByVid[$0] }
        let knownIndices = Set(identified.map(\.index))
        var seenIndices = Set<Int>()
        var indexOnly: [FavoriteEpisode] = []
        for episode in episodes where episode.vid.isEmpty && !knownIndices.contains(episode.index) {
            if seenIndices.insert(episode.index).inserted { indexOnly.append(episode) }
        }
        let combined = (identified + indexOnly).enumerated().map { ($0.offset, $0.element) }
        let sortedEpisodes = combined.sorted { lhs, rhs in
            let left = lhs.1.index > 0 ? lhs.1.index : Int.max
            let right = rhs.1.index > 0 ? rhs.1.index : Int.max
            if left != right { return left < right }
            return lhs.0 < rhs.0
        }.map { $0.1 }
        let titleItem = showRows.first { !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            ?? items.first { !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            ?? items[0]
        return CloudFavoriteGroup(item: titleItem, hasShowFavorite: !showRows.isEmpty, episodes: sortedEpisodes)
    }
}

extension SourceAdapter {
    /// Do not turn a failed list read (or a row for an episode) into a show favorite status.
    func showFavoriteStatus(itemId: String) async throws -> Bool {
        try await readFavoritePages { rows in
            rows.contains { $0.id == itemId && $0.favoriteEpisode() == nil }
        }
    }

    func favoriteGroups() async throws -> [CloudFavoriteGroup] {
        var rows: [Item] = []
        _ = try await readFavoritePages { pageRows in
            rows.append(contentsOf: pageRows)
            return false
        }
        return groupFavoriteRows(rows)
    }

    private func readFavoritePages(stop: ([Item]) -> Bool) async throws -> Bool {
        var cursor = ""
        var visited = Set<String>()
        var pages = 0
        repeat {
            try Task.checkCancellation()
            let page = try await favorites(cursor: cursor, limit: 50)
            if stop(page.items) { return true }
            cursor = page.next
            pages += 1
        } while !cursor.isEmpty && pages < 50 && visited.insert(cursor).inserted
        return false
    }

    /// Resolve only an exact index, never another episode on an incomplete/missing list.
    func favoriteEpisodeVid(itemId: String, episode: FavoriteEpisode) async throws -> String? {
        if !episode.vid.isEmpty { return episode.vid }
        if episode.index <= 0 { return nil }
        var cursor = ""
        var visited = Set<String>()
        repeat {
            try Task.checkCancellation()
            let page = try await episodes(id: itemId, cursor: cursor)
            if let match = page.episodes.first(where: { $0.index == episode.index && !$0.id.isEmpty }) {
                return match.id
            }
            cursor = page.next
        } while !cursor.isEmpty && visited.insert(cursor).inserted
        return nil
    }
}

extension SourceAdapter {
    /// Walk every page of a cloud shelf (bounded) instead of concluding "not
    /// found" from the first page. Errors propagate so callers keep "unknown".
    private func anyAcrossPages(maxPages: Int, limit: Int,
                                fetch: (String, Int) async throws -> ItemPage,
                                match: (Item) -> Bool) async throws -> Bool {
        guard maxPages > 0, limit > 0 else { return false }
        var cursor = ""
        var seenCursors = Set<String>()
        for _ in 0..<maxPages {
            try Task.checkCancellation()
            let page = try await fetch(cursor, limit)
            if page.items.contains(where: match) { return true }
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            if next.isEmpty || !seenCursors.insert(next).inserted { return false }
            cursor = next
        }
        return false
    }

    func likedAcrossPages(itemId: String, vid: String = "",
                          limit: Int = 100, maxPages: Int = 50) async throws -> Bool {
        guard supports(Cap.like) else { return false }
        return try await anyAcrossPages(maxPages: maxPages, limit: limit,
                                        fetch: { cursor, size in try await likes(cursor: cursor, limit: size) }) { entry in
            let entryVid = entry.extraString("vid").isEmpty ? entry.extraString("episode_id") : entry.extraString("vid")
            return entry.id == itemId && (vid.isEmpty || entryVid == vid)
        }
    }

    func followedAcrossPages(itemId: String, limit: Int = 100, maxPages: Int = 50) async throws -> Bool {
        guard supports(Cap.follow) else { return false }
        return try await anyAcrossPages(maxPages: maxPages, limit: limit,
                                        fetch: { cursor, size in try await follows(cursor: cursor, limit: size) }) { entry in
            entry.id == itemId
        }
    }

    func reservedAcrossPages(itemId: String, limit: Int = 100, maxPages: Int = 50) async throws -> Bool {
        guard supports(Cap.reserve) || supports(Cap.reservation) else { return false }
        return try await anyAcrossPages(maxPages: maxPages, limit: limit,
                                        fetch: { cursor, size in try await reservations(cursor: cursor, limit: size) }) { entry in
            entry.id == itemId
        }
    }

    func favoriteIdsAcrossPages(limit: Int = 100, maxPages: Int = 50) async throws -> Set<String> {
        var ids = Set<String>()
        guard supports(Cap.favorite), maxPages > 0, limit > 0 else { return ids }
        var cursor = ""
        var seenCursors = Set<String>()
        for _ in 0..<maxPages {
            try Task.checkCancellation()
            let page = try await favorites(cursor: cursor, limit: limit)
            for item in page.items where !item.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                ids.insert(item.id)
            }
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            if next.isEmpty || !seenCursors.insert(next).inserted { break }
            cursor = next
        }
        return ids
    }
}

extension SourceError {
    var isFavoriteAuthError: Bool {
        [401, 40100, 403, 40300].contains(code)
    }
}
