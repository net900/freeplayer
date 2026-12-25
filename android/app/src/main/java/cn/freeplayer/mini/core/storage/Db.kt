package cn.freeplayer.mini.core.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Db(context: Context, name: String = NAME) : SQLiteOpenHelper(context.applicationContext, name, null, VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sources (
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
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE history (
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
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_history_time ON history(updated_at DESC)")
        db.execSQL(
            """
            CREATE TABLE favorites (
                source_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                cover TEXT NOT NULL DEFAULT '',
                episode_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (source_id, item_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE likes (
                source_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                cover TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (source_id, item_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE follows (
                source_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                cover TEXT NOT NULL DEFAULT '',
                last_episode INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (source_id, item_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE reservations (
                source_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                cover TEXT NOT NULL DEFAULT '',
                reserve_date TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (source_id, item_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE search_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_id TEXT NOT NULL DEFAULT '',
                query TEXT NOT NULL,
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE danmaku_cache (
                source_id TEXT NOT NULL,
                episode_id TEXT NOT NULL,
                payload TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (source_id, episode_id)
            )
            """.trimIndent()
        )
        createEpisodeBookmarks(db)
        createEpisodeProgress(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createEpisodeBookmarks(db)
        if (oldVersion < 3) createEpisodeProgress(db)
    }

    private fun createEpisodeBookmarks(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE episode_bookmarks (
                source_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                episode_id TEXT NOT NULL,
                episode_index INTEGER NOT NULL DEFAULT 0,
                episode_title TEXT NOT NULL DEFAULT '',
                title TEXT NOT NULL DEFAULT '',
                cover TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (source_id, item_id, episode_id)
            )
            """.trimIndent()
        )
    }

    private fun createEpisodeProgress(db: SQLiteDatabase) {
        db.execSQL(
            """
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
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_episode_progress_item ON episode_progress(source_id, item_id, updated_at DESC)")
    }

    companion object {
        private const val NAME = "freeplayer_mini.db"
        private const val VERSION = 3
    }
}