import Foundation
import SQLite3

private let fpSQLiteTransient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

/// SQLite3 C API on one serial background queue. The schema intentionally
/// mirrors the Android database (same table and column names) so the same
/// migration decisions apply on both platforms.
final class Database {
    private let db: OpaquePointer
    private let queue = DispatchQueue(label: "cn.freeplayer.mini.db", qos: .userInitiated)
    // Read and written only on `queue`; queued before any query so schema work
    // never blocks app launch and every operation observes the same order.
    private var setupError: Error?

    init(path: String) throws {
        var handle: OpaquePointer?
        let flags = SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX
        let result = sqlite3_open_v2(path, &handle, flags, nil)
        guard result == SQLITE_OK, let handle else {
            if let handle { sqlite3_close(handle) }
            throw SourceError("无法打开本地数据库", kind: .parse)
        }
        db = handle
        queue.async { [self] in
            do {
                try Database.execSync(self.db, "PRAGMA journal_mode=WAL;")
                try Database.execSync(self.db, "PRAGMA synchronous=NORMAL;")
                try Database.execSync(self.db, "PRAGMA foreign_keys=ON;")
                try self.createSchema()
            } catch {
                self.setupError = error
            }
        }
    }

    deinit {
        sqlite3_close(db)
    }

    func perform<T>(_ work: @escaping (OpaquePointer) throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                if let error = self.setupError {
                    continuation.resume(throwing: error)
                    return
                }
                do {
                    continuation.resume(returning: try work(self.db))
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    func write(_ sql: String, _ binds: [Any?] = []) async throws {
        try await perform { handle in
            try Database.runSync(handle, sql, binds)
        }
    }

    func query(_ sql: String, _ binds: [Any?] = []) async throws -> [[String: Any]] {
        try await perform { try Database.querySync($0, sql, binds) }
    }

    func execute(_ sql: String) async throws {
        try await perform { try Database.execSync($0, sql) }
    }

    // MARK: - synchronous helpers (called only on the queue)

    private func createSchema() throws {
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS sources (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            kind TEXT NOT NULL,
            base_url TEXT NOT NULL DEFAULT '',
            js_asset TEXT NOT NULL DEFAULT '',
            js_path TEXT NOT NULL DEFAULT '',
            package_url TEXT NOT NULL DEFAULT '',
            package_sha256 TEXT NOT NULL DEFAULT '',
            package_version TEXT NOT NULL DEFAULT '',
            builtin INTEGER NOT NULL DEFAULT 0,
            enabled INTEGER NOT NULL DEFAULT 1,
            sort INTEGER NOT NULL DEFAULT 0,
            manifest_json TEXT NOT NULL DEFAULT '',
            credential_json TEXT NOT NULL DEFAULT ''
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS history (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            cover TEXT NOT NULL DEFAULT '',
            episode_id TEXT NOT NULL DEFAULT '',
            episode_index INTEGER NOT NULL DEFAULT 0,
            position_ms INTEGER NOT NULL DEFAULT 0,
            duration_ms INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id)
        );
        """)
        try Database.execSync(db, "CREATE INDEX IF NOT EXISTS idx_history_time ON history(updated_at DESC);")
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS episode_progress (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            episode_id TEXT NOT NULL,
            episode_index INTEGER NOT NULL DEFAULT 0,
            position_ms INTEGER NOT NULL DEFAULT 0,
            duration_ms INTEGER NOT NULL DEFAULT 0,
            done INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id, episode_id)
        );
        """)
        try Database.execSync(db, "CREATE INDEX IF NOT EXISTS idx_episode_progress_item ON episode_progress(source_id, item_id, updated_at DESC);")
        // Migration from the single-row history table: seed one episode row for
        // existing local history. `done` only for episodes saved at/near end;
        // partial rows keep resuming but are not marked watched.
        try Database.execSync(db, """
        INSERT OR IGNORE INTO episode_progress
            (source_id, item_id, episode_id, episode_index, position_ms, duration_ms, done, updated_at)
        SELECT source_id, item_id, episode_id, episode_index, position_ms, duration_ms,
            CASE WHEN position_ms > 0 AND duration_ms > 0 AND duration_ms - position_ms <= 5000 THEN 1 ELSE 0 END,
            updated_at
        FROM history
        WHERE episode_id <> '' AND position_ms > 0;
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS favorites (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            cover TEXT NOT NULL DEFAULT '',
            episode_count INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id)
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS episode_bookmarks (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            episode_id TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            cover TEXT NOT NULL DEFAULT '',
            episode_index INTEGER NOT NULL DEFAULT 0,
            episode_count INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id, episode_id)
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS likes (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            cover TEXT NOT NULL DEFAULT '',
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id)
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS local_video_likes (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            episode_id TEXT NOT NULL,
            title TEXT NOT NULL,
            cover TEXT NOT NULL,
            episode_index INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (source_id, item_id, episode_id)
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS follows (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            cover TEXT NOT NULL DEFAULT '',
            last_episode INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id)
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS reservations (
            source_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            cover TEXT NOT NULL DEFAULT '',
            reserve_date TEXT NOT NULL DEFAULT '',
            created_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, item_id)
        );
        """)
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS search_history (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            source_id TEXT NOT NULL DEFAULT '',
            query TEXT NOT NULL,
            created_at INTEGER NOT NULL DEFAULT 0
        );
        """)
        try Database.execSync(db, "CREATE INDEX IF NOT EXISTS idx_search_time ON search_history(source_id, created_at DESC);")
        try Database.execSync(db, """
        CREATE TABLE IF NOT EXISTS danmaku_cache (
            source_id TEXT NOT NULL,
            episode_id TEXT NOT NULL,
            payload TEXT NOT NULL,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (source_id, episode_id)
        );
        """)
    }

    static func execSync(_ db: OpaquePointer, _ sql: String) throws {
        var errorMessage: UnsafeMutablePointer<CChar>?
        let result = sqlite3_exec(db, sql, nil, nil, &errorMessage)
        if result != SQLITE_OK {
            let message = errorMessage.map { String(cString: $0) } ?? "SQLite 错误 \(result)"
            sqlite3_free(errorMessage)
            throw SourceError(message, kind: .parse)
        }
    }

    static func runSync(_ db: OpaquePointer, _ sql: String, _ binds: [Any?] = []) throws {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else {
            throw SourceError(lastError(db), kind: .parse)
        }
        defer { sqlite3_finalize(statement) }
        try bind(statement, binds)
        let result = sqlite3_step(statement)
        guard result == SQLITE_DONE || result == SQLITE_ROW else {
            throw SourceError(lastError(db), kind: .parse)
        }
    }

    static func querySync(_ db: OpaquePointer, _ sql: String, _ binds: [Any?] = []) throws -> [[String: Any]] {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else {
            throw SourceError(lastError(db), kind: .parse)
        }
        defer { sqlite3_finalize(statement) }
        try bind(statement, binds)
        var rows: [[String: Any]] = []
        let columnCount = sqlite3_column_count(statement)
        var stepResult = sqlite3_step(statement)
        while stepResult == SQLITE_ROW {
            var row: [String: Any] = [:]
            for index in 0..<columnCount {
                let name = String(cString: sqlite3_column_name(statement, index))
                switch sqlite3_column_type(statement, index) {
                case SQLITE_INTEGER:
                    row[name] = sqlite3_column_int64(statement, index)
                case SQLITE_FLOAT:
                    row[name] = sqlite3_column_double(statement, index)
                case SQLITE_TEXT:
                    if let text = sqlite3_column_text(statement, index) {
                        row[name] = String(cString: text)
                    } else {
                        row[name] = ""
                    }
                case SQLITE_BLOB:
                    let length = Int(sqlite3_column_bytes(statement, index))
                    if let bytes = sqlite3_column_blob(statement, index) {
                        row[name] = Data(bytes: bytes, count: length)
                    } else {
                        row[name] = Data()
                    }
                default:
                    row[name] = NSNull()
                }
            }
            rows.append(row)
            stepResult = sqlite3_step(statement)
        }
        guard stepResult == SQLITE_DONE else {
            throw SourceError(lastError(db), kind: .parse)
        }
        return rows
    }

    private static func bind(_ statement: OpaquePointer?, _ binds: [Any?]) throws {
        for (offset, value) in binds.enumerated() {
            let index = Int32(offset + 1)
            switch value {
            case nil, is NSNull:
                sqlite3_bind_null(statement, index)
            case let value as String:
                sqlite3_bind_text(statement, index, value, -1, fpSQLiteTransient)
            case let value as Int:
                sqlite3_bind_int64(statement, index, Int64(value))
            case let value as Int64:
                sqlite3_bind_int64(statement, index, value)
            case let value as Bool:
                sqlite3_bind_int(statement, index, value ? 1 : 0)
            case let value as Double:
                sqlite3_bind_double(statement, index, value)
            case let value as Float:
                sqlite3_bind_double(statement, index, Double(value))
            case let value as Data:
                value.withUnsafeBytes { raw in
                    if let base = raw.baseAddress {
                        sqlite3_bind_blob(statement, index, base, Int32(value.count), fpSQLiteTransient)
                    } else {
                        sqlite3_bind_blob(statement, index, nil, 0, fpSQLiteTransient)
                    }
                }
            default:
                sqlite3_bind_text(statement, index, "\(value!)", -1, fpSQLiteTransient)
            }
        }
    }

    private static func lastError(_ db: OpaquePointer) -> String {
        let message = sqlite3_errmsg(db)
        return message.map { String(cString: $0) } ?? "数据库错误"
    }
}

enum FPDatabaseValues {
    static func int64(_ row: [String: Any], _ key: String) -> Int64 {
        if let value = row[key] as? Int64 { return value }
        if let value = row[key] as? Int { return Int64(value) }
        if let value = row[key] as? NSNumber { return value.int64Value }
        return 0
    }

    static func int(_ row: [String: Any], _ key: String) -> Int {
        Int(int64(row, key))
    }

    static func string(_ row: [String: Any], _ key: String) -> String {
        if let value = row[key] as? String { return value }
        if let value = row[key] as? NSNumber { return value.stringValue }
        return ""
    }
}