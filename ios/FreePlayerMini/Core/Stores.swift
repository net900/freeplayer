import Foundation
import Combine

final class SourceStore {
    static let jiguangAsset = "sources_jiguang.js"
    static let jiguangURL = "https://freeplayer.8a5.cn/sources/jiguang.js"
    static let jiguangSHA = "4ec12392cad810a511eee01e1a23af17299238fa78aedad348dc6f1e63fd3229"
    static let jiguangVersion = "1.0.0"

    private let db: Database

    init(db: Database) {
        self.db = db
    }

    func all() async throws -> [SourceRecord] {
        let rows = try await db.query("SELECT * FROM sources ORDER BY sort ASC, rowid ASC")
        return rows.map(Self.record)
    }

    func find(_ id: String) async throws -> SourceRecord? {
        let rows = try await db.query("SELECT * FROM sources WHERE id = ? LIMIT 1", [id])
        return rows.first.map(Self.record)
    }

    func upsert(_ record: SourceRecord) async throws {
        try await db.write("""
        INSERT OR REPLACE INTO sources
        (id, name, kind, base_url, js_asset, js_path, package_url, package_sha256,
         package_version, builtin, enabled, sort, manifest_json, credential_json)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """, [
            record.id, record.name, record.kind.rawValue, record.baseUrl, record.jsAsset,
            record.jsPath, record.packageUrl, record.packageSha256, record.packageVersion,
            record.builtin ? 1 : 0, record.enabled ? 1 : 0, record.order,
            record.manifestJson, record.credentialJson,
        ])
    }

    func delete(_ id: String) async throws {
        try await db.write("DELETE FROM sources WHERE id = ?", [id])
    }

    func updateManifest(id: String, manifestJson: String, name: String, version: String) async throws {
        try await db.write(
            "UPDATE sources SET manifest_json = ?, name = ?, package_version = ? WHERE id = ?",
            [manifestJson, name, version, id]
        )
    }

    func updateCredential(id: String, credentialJson: String) async throws {
        try await db.write("UPDATE sources SET credential_json = ? WHERE id = ?", [credentialJson, id])
    }

    func updatePath(id: String, jsPath: String) async throws {
        try await db.write("UPDATE sources SET js_path = ? WHERE id = ?", [jsPath, id])
    }

    func updateBaseUrl(id: String, baseUrl: String) async throws {
        try await db.write("UPDATE sources SET base_url = ? WHERE id = ?", [baseUrl, id])
    }

    func setEnabled(id: String, enabled: Bool) async throws {
        try await db.write("UPDATE sources SET enabled = ? WHERE id = ?", [enabled ? 1 : 0, id])
    }

    func seedBuiltins() async throws {
        let existing = try await all()
        let ids = Set(existing.map(\.id))
        if !ids.contains("hongguo") {
            try await upsert(SourceRecord(
                id: "hongguo", name: "红果短剧", kind: .gateway,
                builtin: true, order: 0
            ))
        }
        if !ids.contains("jiguang") {
            try await upsert(SourceRecord(
                id: "jiguang", name: "极光影院", kind: .localJs,
                jsAsset: Self.jiguangAsset,
                packageUrl: Self.jiguangURL,
                packageSha256: Self.jiguangSHA,
                packageVersion: Self.jiguangVersion,
                builtin: true, order: 1
            ))
        }
    }

    private static func record(_ row: [String: Any]) -> SourceRecord {
        let kind = SourceKind(rawValue: FPDatabaseValues.string(row, "kind")) ?? .protocolSource
        return SourceRecord(
            id: FPDatabaseValues.string(row, "id"),
            name: FPDatabaseValues.string(row, "name"),
            kind: kind,
            baseUrl: FPDatabaseValues.string(row, "base_url"),
            jsAsset: FPDatabaseValues.string(row, "js_asset"),
            jsPath: FPDatabaseValues.string(row, "js_path"),
            packageUrl: FPDatabaseValues.string(row, "package_url"),
            packageSha256: FPDatabaseValues.string(row, "package_sha256"),
            packageVersion: FPDatabaseValues.string(row, "package_version"),
            builtin: FPDatabaseValues.int(row, "builtin") != 0,
            enabled: FPDatabaseValues.int(row, "enabled") != 0,
            order: FPDatabaseValues.int(row, "sort"),
            manifestJson: FPDatabaseValues.string(row, "manifest_json"),
            credentialJson: FPDatabaseValues.string(row, "credential_json")
        )
    }
}

final class LibraryStore: ObservableObject {
    private let db: Database

    init(db: Database) {
        self.db = db
    }

    // MARK: history

    func upsertHistory(_ entry: LibraryEntry) async throws {
        let updated = entry.updatedAt > 0 ? entry.updatedAt : Int64(Date().timeIntervalSince1970 * 1000)
        try await db.write("""
        INSERT OR REPLACE INTO history
        (source_id, item_id, title, cover, episode_id, episode_index, position_ms, duration_ms, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """, [
            entry.sourceId, entry.itemId, entry.title, entry.cover, entry.episodeId,
            entry.episodeIndex, entry.positionMs, entry.durationMs, updated,
        ])
    }

    func history(sourceId: String? = nil, limit: Int = 200) async throws -> [LibraryEntry] {
        let sql: String
        let binds: [Any?]
        if let sourceId, !sourceId.isEmpty {
            sql = "SELECT * FROM history WHERE source_id = ? ORDER BY updated_at DESC LIMIT ?"
            binds = [sourceId, limit]
        } else {
            sql = "SELECT * FROM history ORDER BY updated_at DESC LIMIT ?"
            binds = [limit]
        }
        let rows = try await db.query(sql, binds)
        return rows.map(Self.entry)
    }

    func historyEntry(sourceId: String, itemId: String) async throws -> LibraryEntry? {
        let rows = try await db.query(
            "SELECT * FROM history WHERE source_id = ? AND item_id = ? LIMIT 1",
            [sourceId, itemId]
        )
        return rows.first.map(Self.entry)
    }

    func removeHistory(sourceId: String, itemId: String) async throws {
        try await db.write("DELETE FROM history WHERE source_id = ? AND item_id = ?", [sourceId, itemId])
        try await db.write("DELETE FROM episode_progress WHERE source_id = ? AND item_id = ?", [sourceId, itemId])
    }

    func clearHistory() async throws {
        try await db.write("DELETE FROM history")
        try await db.write("DELETE FROM episode_progress")
    }

    // MARK: episode progress

    /// Per-episode writes never erase a watched flag once set and never move
    /// the position backwards with an older timestamp. A rewatch at a newer
    /// position updates resume data while keeping `done = 1`.
    func upsertEpisodeProgress(_ progress: EpisodeProgress) async throws {
        let updated = progress.updatedAt > 0 ? progress.updatedAt : Int64(Date().timeIntervalSince1970 * 1000)
        try await db.write("""
        INSERT INTO episode_progress
        (source_id, item_id, episode_id, episode_index, position_ms, duration_ms, done, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT(source_id, item_id, episode_id) DO UPDATE SET
            episode_index = CASE WHEN excluded.episode_index > 0 THEN excluded.episode_index ELSE episode_progress.episode_index END,
            position_ms = CASE WHEN excluded.updated_at >= episode_progress.updated_at THEN excluded.position_ms ELSE episode_progress.position_ms END,
            duration_ms = CASE WHEN excluded.duration_ms > 0 THEN excluded.duration_ms ELSE episode_progress.duration_ms END,
            done = CASE WHEN episode_progress.done = 1 OR excluded.done = 1 THEN 1 ELSE 0 END,
            updated_at = CASE WHEN excluded.updated_at > episode_progress.updated_at THEN excluded.updated_at ELSE episode_progress.updated_at END
        """, [
            progress.sourceId, progress.itemId, progress.episodeId, progress.episodeIndex,
            progress.positionMs, progress.durationMs, progress.done ? 1 : 0, updated,
        ])
    }

    func episodeProgress(sourceId: String, itemId: String) async throws -> [EpisodeProgress] {
        let rows = try await db.query(
            "SELECT * FROM episode_progress WHERE source_id = ? AND item_id = ? ORDER BY episode_index ASC, updated_at DESC",
            [sourceId, itemId]
        )
        return rows.map(Self.progress)
    }

    func episodeProgress(sourceId: String, itemId: String, episodeId: String) async throws -> EpisodeProgress? {
        guard !episodeId.isEmpty else { return nil }
        let rows = try await db.query(
            "SELECT * FROM episode_progress WHERE source_id = ? AND item_id = ? AND episode_id = ? LIMIT 1",
            [sourceId, itemId, episodeId]
        )
        return rows.first.map(Self.progress)
    }

    func allEpisodeProgress(sourceId: String, limit: Int = 20_000) async throws -> [EpisodeProgress] {
        let rows = try await db.query(
            "SELECT * FROM episode_progress WHERE source_id = ? ORDER BY updated_at DESC LIMIT ?",
            [sourceId, max(1, limit)]
        )
        return rows.map(Self.progress)
    }

    // MARK: favorites

    func setFavorite(sourceId: String, item: Item, favorite: Bool) async throws {
        if favorite {
            try await db.write("""
            INSERT OR REPLACE INTO favorites
            (source_id, item_id, title, cover, episode_count, updated_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """, [sourceId, item.id, item.title, item.cover, item.episodeCount,
                  Int64(Date().timeIntervalSince1970 * 1000)])
        } else {
            try await db.write("DELETE FROM favorites WHERE source_id = ? AND item_id = ?", [sourceId, item.id])
        }
    }

    func isFavorite(sourceId: String, itemId: String) async throws -> Bool {
        let rows = try await db.query(
            "SELECT item_id FROM favorites WHERE source_id = ? AND item_id = ? LIMIT 1",
            [sourceId, itemId]
        )
        return !rows.isEmpty
    }

    func favorites(sourceId: String? = nil) async throws -> [LibraryEntry] {
        let rows: [[String: Any]]
        if let sourceId, !sourceId.isEmpty {
            rows = try await db.query(
                "SELECT * FROM favorites WHERE source_id = ? ORDER BY updated_at DESC", [sourceId]
            )
        } else {
            rows = try await db.query("SELECT * FROM favorites ORDER BY updated_at DESC")
        }
        return rows.map(Self.entry)
    }

    // MARK: local episode bookmarks (not the remote series favorite)

    func setEpisodeBookmark(_ entry: LibraryEntry, bookmarked: Bool) async throws {
        guard !entry.itemId.isEmpty, !entry.episodeId.isEmpty else { return }
        if bookmarked {
            try await db.write("""
            INSERT OR REPLACE INTO episode_bookmarks
            (source_id, item_id, episode_id, title, cover, episode_index, episode_count, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """, [entry.sourceId, entry.itemId, entry.episodeId, entry.title, entry.cover,
                  entry.episodeIndex, entry.episodeCount, Int64(Date().timeIntervalSince1970 * 1000)])
        } else {
            try await db.write("DELETE FROM episode_bookmarks WHERE source_id = ? AND item_id = ? AND episode_id = ?",
                               [entry.sourceId, entry.itemId, entry.episodeId])
        }
    }

    func isEpisodeBookmarked(sourceId: String, itemId: String, episodeId: String) async throws -> Bool {
        let rows = try await db.query("SELECT episode_id FROM episode_bookmarks WHERE source_id = ? AND item_id = ? AND episode_id = ? LIMIT 1",
                                      [sourceId, itemId, episodeId])
        return !rows.isEmpty
    }

    func episodeBookmarks(sourceId: String) async throws -> [LibraryEntry] {
        let rows = try await db.query("SELECT * FROM episode_bookmarks WHERE source_id = ? ORDER BY updated_at DESC",
                                      [sourceId])
        return rows.map(Self.entry)
    }

    // Local video reactions are independent of legacy, work-level remote caches.
    func setLocalVideoLike(sourceId: String, item: Item, episodeId: String,
                           index: Int, liked: Bool) async throws {
        if liked {
            try await db.write("""
                INSERT OR REPLACE INTO local_video_likes
                (source_id, item_id, episode_id, title, cover, episode_index, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, [sourceId, item.id, episodeId, item.title, item.cover, index,
                      Int64(Date().timeIntervalSince1970 * 1000)])
        } else {
            try await db.write("DELETE FROM local_video_likes WHERE source_id = ? AND item_id = ? AND episode_id = ?",
                               [sourceId, item.id, episodeId])
        }
    }

    func localVideoLiked(sourceId: String, ref: EpisodeReference) async throws -> Bool {
        let rows = try await db.query(
            "SELECT 1 FROM local_video_likes WHERE source_id = ? AND item_id = ? AND episode_id = ? LIMIT 1",
            [sourceId, ref.itemId, ref.episodeId])
        return !rows.isEmpty
    }

    func localVideoLikes(sourceId: String) async throws -> [LibraryEntry] {
        let rows = try await db.query("SELECT * FROM local_video_likes WHERE source_id = ? ORDER BY updated_at DESC", [sourceId])
        return rows.map(Self.entry)
    }

    // MARK: follows

    func setFollow(sourceId: String, item: Item, followed: Bool, lastEpisode: Int = 0) async throws {
        if followed {
            try await db.write("""
            INSERT OR REPLACE INTO follows (source_id, item_id, title, cover, last_episode, updated_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """, [sourceId, item.id, item.title, item.cover, lastEpisode,
                  Int64(Date().timeIntervalSince1970 * 1000)])
        } else {
            try await db.write("DELETE FROM follows WHERE source_id = ? AND item_id = ?", [sourceId, item.id])
        }
    }

    func isFollowed(sourceId: String, itemId: String) async throws -> Bool {
        let rows = try await db.query(
            "SELECT item_id FROM follows WHERE source_id = ? AND item_id = ? LIMIT 1",
            [sourceId, itemId]
        )
        return !rows.isEmpty
    }

    func follows(sourceId: String? = nil) async throws -> [LibraryEntry] {
        let rows: [[String: Any]]
        if let sourceId, !sourceId.isEmpty {
            rows = try await db.query("SELECT * FROM follows WHERE source_id = ? ORDER BY updated_at DESC", [sourceId])
        } else {
            rows = try await db.query("SELECT * FROM follows ORDER BY updated_at DESC")
        }
        return rows.map(Self.entry)
    }

    // MARK: reservations

    func setReservation(sourceId: String, item: Item, reserve: Bool, date: String = "") async throws {
        if reserve {
            try await db.write("""
            INSERT OR REPLACE INTO reservations
            (source_id, item_id, title, cover, reserve_date, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """, [sourceId, item.id, item.title, item.cover, date,
                  Int64(Date().timeIntervalSince1970 * 1000)])
        } else {
            try await db.write("DELETE FROM reservations WHERE source_id = ? AND item_id = ?", [sourceId, item.id])
        }
    }

    func isReserved(sourceId: String, itemId: String) async throws -> Bool {
        let rows = try await db.query(
            "SELECT item_id FROM reservations WHERE source_id = ? AND item_id = ? LIMIT 1",
            [sourceId, itemId]
        )
        return !rows.isEmpty
    }

    func reservations(sourceId: String? = nil) async throws -> [LibraryEntry] {
        let rows: [[String: Any]]
        if let sourceId, !sourceId.isEmpty {
            rows = try await db.query("SELECT * FROM reservations WHERE source_id = ? ORDER BY created_at DESC", [sourceId])
        } else {
            rows = try await db.query("SELECT * FROM reservations ORDER BY created_at DESC")
        }
        return rows.map(Self.entry)
    }

    func remove(sourceId: String, itemId: String, table: String) async throws {
        guard ["history", "favorites", "likes", "follows", "reservations"].contains(table) else { return }
        try await db.write("DELETE FROM \(table) WHERE source_id = ? AND item_id = ?", [sourceId, itemId])
        if table == "history" {
            try await db.write("DELETE FROM episode_progress WHERE source_id = ? AND item_id = ?", [sourceId, itemId])
        }
    }

    // MARK: search history

    func addSearchQuery(sourceId: String, query: String) async throws {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        try await db.perform { handle -> Void in
            try Database.runSync(handle, "BEGIN IMMEDIATE;", [])
            do {
                try Database.runSync(handle,
                    "DELETE FROM search_history WHERE source_id = ? AND query = ?",
                    [sourceId, trimmed])
                try Database.runSync(handle,
                    "INSERT INTO search_history (source_id, query, created_at) VALUES (?, ?, ?)",
                    [sourceId, trimmed, now])
                try Database.runSync(handle, """
                    DELETE FROM search_history WHERE source_id = ? AND id NOT IN
                    (SELECT id FROM search_history WHERE source_id = ?
                     ORDER BY created_at DESC, id DESC LIMIT 30)
                    """, [sourceId, sourceId])
                try Database.runSync(handle, "COMMIT;", [])
            } catch {
                try? Database.runSync(handle, "ROLLBACK;", [])
                throw error
            }
        }
    }

    func searchHistory(sourceId: String) async throws -> [String] {
        let rows = try await db.query(
            "SELECT query FROM search_history WHERE source_id = ? ORDER BY created_at DESC, id DESC LIMIT 15",
            [sourceId]
        )
        var seen = Set<String>()
        return rows.compactMap { row in
            let query = FPDatabaseValues.string(row, "query")
            guard !query.isEmpty, seen.insert(query).inserted else { return nil }
            return query
        }
    }

    func deleteSearchQuery(sourceId: String, query: String) async throws {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        try await db.write("DELETE FROM search_history WHERE source_id = ? AND query = ?", [sourceId, trimmed])
    }

    func clearSearchHistory(sourceId: String) async throws {
        try await db.write("DELETE FROM search_history WHERE source_id = ?", [sourceId])
    }

    // MARK: danmaku cache

    func cacheDanmaku(sourceId: String, episodeId: String, payload: String) async throws {
        try await db.write("""
        INSERT OR REPLACE INTO danmaku_cache (source_id, episode_id, payload, updated_at)
        VALUES (?, ?, ?, ?)
        """, [sourceId, episodeId, payload, Int64(Date().timeIntervalSince1970 * 1000)])
    }

    func cachedDanmaku(sourceId: String, episodeId: String, ttlMs: Int64 = 6 * 60 * 60 * 1000) async throws -> String? {
        let rows = try await db.query(
            "SELECT payload, updated_at FROM danmaku_cache WHERE source_id = ? AND episode_id = ? LIMIT 1",
            [sourceId, episodeId]
        )
        guard let row = rows.first else { return nil }
        let updated = FPDatabaseValues.int64(row, "updated_at")
        let age = Int64(Date().timeIntervalSince1970 * 1000) - updated
        if age > ttlMs { return nil }
        return FPDatabaseValues.string(row, "payload")
    }

    func clearDanmakuCache() async throws {
        try await db.write("DELETE FROM danmaku_cache")
    }

    func clearAll() async throws {
        for table in ["history", "episode_progress", "favorites", "likes", "follows", "reservations",
                      "search_history", "danmaku_cache", "episode_bookmarks", "local_video_likes"] {
            try await db.write("DELETE FROM \(table)")
        }
    }

    func deleteSourceData(sourceId: String) async throws {
        for table in ["history", "episode_progress", "favorites", "likes", "follows", "reservations",
                      "search_history", "danmaku_cache", "episode_bookmarks", "local_video_likes"] {
            try await db.write("DELETE FROM \(table) WHERE source_id = ?", [sourceId])
        }
    }

    func searchHistoryCount(sourceId: String? = nil) async throws -> Int {
        let rows: [[String: Any]]
        if let sourceId, !sourceId.isEmpty {
            rows = try await db.query("SELECT COUNT(*) AS c FROM search_history WHERE source_id = ?", [sourceId])
        } else {
            rows = try await db.query("SELECT COUNT(*) AS c FROM search_history")
        }
        return FPDatabaseValues.int(rows.first ?? [:], "c")
    }

    private static func progress(_ row: [String: Any]) -> EpisodeProgress {
        EpisodeProgress(
            sourceId: FPDatabaseValues.string(row, "source_id"),
            itemId: FPDatabaseValues.string(row, "item_id"),
            episodeId: FPDatabaseValues.string(row, "episode_id"),
            episodeIndex: FPDatabaseValues.int(row, "episode_index"),
            positionMs: FPDatabaseValues.int64(row, "position_ms"),
            durationMs: FPDatabaseValues.int64(row, "duration_ms"),
            done: FPDatabaseValues.int(row, "done") != 0,
            updatedAt: FPDatabaseValues.int64(row, "updated_at")
        )
    }

    private static func entry(_ row: [String: Any]) -> LibraryEntry {
        let episodeCountValue = FPDatabaseValues.int(row, "episode_count")
        let lastEpisode = FPDatabaseValues.int(row, "last_episode")
        let created = FPDatabaseValues.int64(row, "created_at")
        let updated = FPDatabaseValues.int64(row, "updated_at")
        return LibraryEntry(
            sourceId: FPDatabaseValues.string(row, "source_id"),
            itemId: FPDatabaseValues.string(row, "item_id"),
            title: FPDatabaseValues.string(row, "title"),
            cover: FPDatabaseValues.string(row, "cover"),
            episodeId: FPDatabaseValues.string(row, "episode_id"),
            episodeIndex: FPDatabaseValues.int(row, "episode_index"),
            positionMs: FPDatabaseValues.int64(row, "position_ms"),
            durationMs: FPDatabaseValues.int64(row, "duration_ms"),
            updatedAt: updated > 0 ? updated : created,
            episodeCount: episodeCountValue > 0 ? episodeCountValue : lastEpisode,
            reserveDate: FPDatabaseValues.string(row, "reserve_date")
        )
    }
}