package cn.freeplayer.mini.core.storage

import android.content.ContentValues
import android.database.Cursor
import cn.freeplayer.mini.core.model.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LibraryEntry(
    val sourceId: String,
    val itemId: String,
    val title: String,
    val cover: String,
    val episodeId: String = "",
    val episodeIndex: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = 0,
    val episodeCount: Int = 0,
    val reserveDate: String = "",
    val episodeTitle: String = "",
) {
    // PosterAdapter needs a distinct identifier for multiple episodes of one work.
    val episodeBookmarkKey: String get() = "${itemId.length}:$itemId$episodeId"

    fun toItem(id: String = itemId): Item = Item(
        id = id,
        title = title,
        cover = cover,
        description = "",
        type = "",
        updatedAt = "",
        episodeCount = episodeCount,
        badges = emptyList(),
        tags = emptyList(),
        extra = null,
    )

    val progress: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

data class EpisodeProgress(
    val sourceId: String,
    val itemId: String,
    val episodeId: String,
    val episodeIndex: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val done: Boolean = false,
    val updatedAt: Long = 0,
) {
    val progress: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

class LibraryStore(private val db: Db) {

    suspend fun upsertHistory(entry: LibraryEntry) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("source_id", entry.sourceId)
            put("item_id", entry.itemId)
            put("title", entry.title)
            put("cover", entry.cover)
            put("episode_id", entry.episodeId)
            put("episode_index", entry.episodeIndex)
            put("position_ms", entry.positionMs)
            put("duration_ms", entry.durationMs)
            put("updated_at", if (entry.updatedAt > 0) entry.updatedAt else System.currentTimeMillis())
        }
        db.writableDatabase.insertWithOnConflict("history", null, values, 5)
    }

    /**
     * Merge a cloud history row monotonically:
     *  - older/equal remote rows never overwrite local progress;
     *  - a remote "finished" row never wipes a newer local partial rewatch of the same episode;
     *  - timestamps never move the latest episode index backwards;
     *  - only a farther episode (or farther position in the same episode) advances the cursor.
     */
    suspend fun mergeHistory(entry: LibraryEntry): Boolean = withContext(Dispatchers.IO) {
        val existing = db.readableDatabase.query(
            "history", null, "source_id = ? AND item_id = ?",
            arrayOf(entry.sourceId, entry.itemId), null, null, null,
        ).use { cursor -> if (cursor.moveToFirst()) readEntry(cursor) else null }
        if (existing == null) {
            upsertHistory(entry)
            return@withContext true
        }
        if (entry.updatedAt <= 0L || entry.updatedAt <= existing.updatedAt) return@withContext false
        val remoteDone = isFinished(entry)
        val localDone = isFinished(existing)
        val remoteProgress = entry.progress
        val localProgress = existing.progress
        val sameEpisode = entry.episodeId.isNotEmpty() && entry.episodeId == existing.episodeId
        if (sameEpisode) {
            if (entry.episodeIndex in 1 until existing.episodeIndex) return@withContext false
            if (remoteDone && !localDone && localProgress > 0f && localProgress < 0.98f) {
                // Cloud may still carry an old finished row with a newer clock; keep local rewatch.
                return@withContext false
            }
            if (!remoteDone && remoteProgress + 0.001f < localProgress) return@withContext false
            upsertHistory(entry.copy(episodeIndex = maxOf(entry.episodeIndex, existing.episodeIndex)))
            return@withContext true
        }
        // Different (or previously unknown) episode: advance only, never regress the series cursor.
        val localIndex = existing.episodeIndex
        val remoteIndex = entry.episodeIndex
        if (localIndex > 0 && remoteIndex <= localIndex) return@withContext false
        if (entry.episodeId.isEmpty() && existing.episodeId.isNotEmpty()) return@withContext false
        upsertHistory(entry.copy(episodeIndex = if (remoteIndex > 0) remoteIndex else localIndex))
        true
    }

    private fun isFinished(entry: LibraryEntry): Boolean =
        entry.durationMs > 0 && entry.positionMs > 0 &&
            entry.positionMs >= (entry.durationMs - 5_000L).coerceAtLeast(1L)

    suspend fun upsertEpisodeProgress(entry: EpisodeProgress): Unit = withContext(Dispatchers.IO) {
        if (entry.sourceId.isBlank() || entry.itemId.isBlank() || entry.episodeId.isBlank()) return@withContext
        val existing = episodeProgressFor(entry.sourceId, entry.itemId, entry.episodeId)
        val now = if (entry.updatedAt > 0) entry.updatedAt else System.currentTimeMillis()
        val values = ContentValues().apply {
            put("source_id", entry.sourceId)
            put("item_id", entry.itemId)
            put("episode_id", entry.episodeId)
            put("episode_index", maxOf(entry.episodeIndex, existing?.episodeIndex ?: 0))
            put("position_ms", entry.positionMs.coerceAtLeast(0L))
            put("duration_ms", entry.durationMs.coerceAtLeast(0L))
            // Finished stays finished when replaying; partial playback never clears it.
            put("done", if (entry.done || existing?.done == true) 1 else 0)
            put("updated_at", maxOf(now, existing?.updatedAt ?: 0L))
        }
        db.writableDatabase.insertWithOnConflict("episode_progress", null, values, 5)
    }

    suspend fun episodeProgressFor(sourceId: String, itemId: String, episodeId: String): EpisodeProgress? =
        withContext(Dispatchers.IO) {
            db.readableDatabase.query(
                "episode_progress", null, "source_id = ? AND item_id = ? AND episode_id = ?",
                arrayOf(sourceId, itemId, episodeId), null, null, null,
            ).use { cursor -> if (cursor.moveToFirst()) readEpisodeProgress(cursor) else null }
        }

    suspend fun episodeProgressFor(sourceId: String, itemId: String): Map<String, EpisodeProgress> =
        withContext(Dispatchers.IO) {
            db.readableDatabase.query(
                "episode_progress", null, "source_id = ? AND item_id = ?",
                arrayOf(sourceId, itemId), null, null, "episode_index ASC, updated_at ASC",
            ).use { cursor ->
                val out = LinkedHashMap<String, EpisodeProgress>()
                while (cursor.moveToNext()) {
                    val row = readEpisodeProgress(cursor)
                    out[row.episodeId] = row
                }
                out
            }
        }

    suspend fun history(limit: Int = 100): List<LibraryEntry> = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "history", null, null, null, null, null, "updated_at DESC", limit.toString(),
        ).use(::readEntries)
    }

    suspend fun historyFor(sourceId: String, itemId: String): LibraryEntry? = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "history", null, "source_id = ? AND item_id = ?", arrayOf(sourceId, itemId), null, null, null,
        ).use { cursor -> if (cursor.moveToFirst()) readEntry(cursor) else null }
    }

    suspend fun clearHistory(sourceId: String? = null) = withContext(Dispatchers.IO) {
        if (sourceId == null) {
            db.writableDatabase.delete("history", null, null)
            db.writableDatabase.delete("episode_progress", null, null)
        } else {
            db.writableDatabase.delete("history", "source_id = ?", arrayOf(sourceId))
            db.writableDatabase.delete("episode_progress", "source_id = ?", arrayOf(sourceId))
        }
    }

    suspend fun setFavorite(sourceId: String, item: Item, favorite: Boolean) = withContext(Dispatchers.IO) {
        if (sourceId.isBlank() || item.id.isBlank()) return@withContext
        if (!favorite) {
            db.writableDatabase.delete("favorites", "source_id = ? AND item_id = ?", arrayOf(sourceId, item.id))
        } else {
            val values = ContentValues().apply {
                put("source_id", sourceId)
                put("item_id", item.id)
                put("title", item.title)
                put("cover", item.cover)
                put("episode_count", item.episodeCount)
                put("updated_at", System.currentTimeMillis())
            }
            db.writableDatabase.insertWithOnConflict("favorites", null, values, 5)
        }
    }

    suspend fun isFavorite(sourceId: String, itemId: String): Boolean = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "favorites", arrayOf("item_id"), "source_id = ? AND item_id = ?", arrayOf(sourceId, itemId), null, null, null,
        ).use { it.moveToFirst() }
    }

    suspend fun favorites(): List<LibraryEntry> = withContext(Dispatchers.IO) {
        db.readableDatabase.query("favorites", null, null, null, null, null, "updated_at DESC")
            .use { cursor -> readEntriesWithCount(cursor) }
    }

    suspend fun setEpisodeBookmark(entry: LibraryEntry, bookmarked: Boolean): Unit = withContext(Dispatchers.IO) {
        require(entry.sourceId.isNotBlank() && entry.itemId.isNotBlank() && entry.episodeId.isNotBlank())
        if (bookmarked) {
            val values = ContentValues().apply {
                put("source_id", entry.sourceId)
                put("item_id", entry.itemId)
                put("episode_id", entry.episodeId)
                put("episode_index", entry.episodeIndex)
                put("episode_title", entry.episodeTitle)
                put("title", entry.title)
                put("cover", entry.cover)
                put("updated_at", System.currentTimeMillis())
            }
            check(db.writableDatabase.insertWithOnConflict("episode_bookmarks", null, values, 5) != -1L)
        } else {
            db.writableDatabase.delete("episode_bookmarks", "source_id = ? AND item_id = ? AND episode_id = ?",
                arrayOf(entry.sourceId, entry.itemId, entry.episodeId))
        }
    }

    suspend fun isEpisodeBookmarked(sourceId: String, itemId: String, episodeId: String): Boolean =
        withContext(Dispatchers.IO) {
            db.readableDatabase.query("episode_bookmarks", arrayOf("episode_id"),
                "source_id = ? AND item_id = ? AND episode_id = ?", arrayOf(sourceId, itemId, episodeId),
                null, null, null).use { it.moveToFirst() }
        }

    suspend fun episodeBookmarks(sourceId: String): List<LibraryEntry> = withContext(Dispatchers.IO) {
        db.readableDatabase.query("episode_bookmarks", null, "source_id = ?", arrayOf(sourceId),
            null, null, "updated_at DESC").use(::readEntries)
    }

    suspend fun setLike(sourceId: String, item: Item, liked: Boolean) = withContext(Dispatchers.IO) {
        if (sourceId.isBlank() || item.id.isBlank()) return@withContext
        if (!liked) {
            db.writableDatabase.delete("likes", "source_id = ? AND item_id = ?", arrayOf(sourceId, item.id))
        } else {
            val values = ContentValues().apply {
                put("source_id", sourceId)
                put("item_id", item.id)
                put("title", item.title)
                put("cover", item.cover)
                put("updated_at", System.currentTimeMillis())
            }
            db.writableDatabase.insertWithOnConflict("likes", null, values, 5)
        }
    }

    suspend fun isLiked(sourceId: String, itemId: String): Boolean = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "likes", arrayOf("item_id"), "source_id = ? AND item_id = ?", arrayOf(sourceId, itemId), null, null, null,
        ).use { it.moveToFirst() }
    }

    suspend fun likedIds(sourceId: String): Set<String> = withContext(Dispatchers.IO) {
        db.readableDatabase.query("likes", arrayOf("item_id"), "source_id = ?", arrayOf(sourceId), null, null, null)
            .use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    }

    suspend fun likes(): List<LibraryEntry> = withContext(Dispatchers.IO) {
        db.readableDatabase.query("likes", null, null, null, null, null, "updated_at DESC")
            .use(::readEntries)
    }

    suspend fun setFollow(sourceId: String, item: Item, followed: Boolean, lastEpisode: Int = 0) =
        withContext(Dispatchers.IO) {
            if (sourceId.isBlank() || item.id.isBlank()) return@withContext
            if (!followed) {
                db.writableDatabase.delete("follows", "source_id = ? AND item_id = ?", arrayOf(sourceId, item.id))
            } else {
                val values = ContentValues().apply {
                    put("source_id", sourceId)
                    put("item_id", item.id)
                    put("title", item.title)
                    put("cover", item.cover)
                    put("last_episode", lastEpisode)
                    put("updated_at", System.currentTimeMillis())
                }
                db.writableDatabase.insertWithOnConflict("follows", null, values, 5)
            }
        }

    suspend fun isFollowed(sourceId: String, itemId: String): Boolean = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "follows", arrayOf("item_id"), "source_id = ? AND item_id = ?", arrayOf(sourceId, itemId), null, null, null,
        ).use { it.moveToFirst() }
    }

    suspend fun follows(): List<LibraryEntry> = withContext(Dispatchers.IO) {
        db.readableDatabase.query("follows", null, null, null, null, null, "updated_at DESC")
            .use { cursor -> readEntriesWithCount(cursor) }
    }

    suspend fun setReservation(sourceId: String, item: Item, reserve: Boolean, date: String = "") =
        withContext(Dispatchers.IO) {
            if (sourceId.isBlank() || item.id.isBlank()) return@withContext
            if (!reserve) {
                db.writableDatabase.delete("reservations", "source_id = ? AND item_id = ?", arrayOf(sourceId, item.id))
            } else {
                val values = ContentValues().apply {
                    put("source_id", sourceId)
                    put("item_id", item.id)
                    put("title", item.title)
                    put("cover", item.cover)
                    put("reserve_date", date)
                    put("created_at", System.currentTimeMillis())
                }
                db.writableDatabase.insertWithOnConflict("reservations", null, values, 5)
            }
        }

    suspend fun isReserved(sourceId: String, itemId: String): Boolean = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "reservations", arrayOf("item_id"), "source_id = ? AND item_id = ?", arrayOf(sourceId, itemId), null, null, null,
        ).use { it.moveToFirst() }
    }

    suspend fun reservations(): List<LibraryEntry> = withContext(Dispatchers.IO) {
        db.readableDatabase.query("reservations", null, null, null, null, null, "created_at DESC")
            .use { cursor -> readReservations(cursor) }
    }

    suspend fun removeFrom(sourceId: String, itemId: String, table: String) = withContext(Dispatchers.IO) {
        if (table !in ALLOWED_TABLES || sourceId.isBlank() || itemId.isBlank()) return@withContext
        db.writableDatabase.delete(table, "source_id = ? AND item_id = ?", arrayOf(sourceId, itemId))
    }

    suspend fun addSearchQuery(sourceId: String, query: String) = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext
        val wdb = db.writableDatabase
        wdb.delete("search_history", "source_id = ? AND query = ?", arrayOf(sourceId, q))
        wdb.insert("search_history", null, ContentValues().apply {
            put("source_id", sourceId)
            put("query", q)
            put("created_at", System.currentTimeMillis())
        })
        wdb.execSQL(
            "DELETE FROM search_history WHERE source_id = ? AND id NOT IN " +
                "(SELECT id FROM search_history WHERE source_id = ? ORDER BY created_at DESC, id DESC LIMIT 30)",
            arrayOf(sourceId, sourceId),
        )
    }

    suspend fun searchHistory(sourceId: String): List<String> = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "search_history", arrayOf("query"), "source_id = ?", arrayOf(sourceId),
            null, null, "created_at DESC, id DESC", "15",
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    }

    suspend fun deleteSearchQuery(sourceId: String, query: String) = withContext(Dispatchers.IO) {
        db.writableDatabase.delete("search_history", "source_id = ? AND query = ?", arrayOf(sourceId, query.trim()))
    }

    suspend fun clearSearchHistory(sourceId: String) = withContext(Dispatchers.IO) {
        db.writableDatabase.delete("search_history", "source_id = ?", arrayOf(sourceId))
    }

    suspend fun cacheDanmaku(sourceId: String, episodeId: String, payload: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        db.writableDatabase.insertWithOnConflict(
            "danmaku_cache", null,
            ContentValues().apply {
                put("source_id", sourceId)
                put("episode_id", episodeId)
                put("payload", payload)
                put("updated_at", now)
            },
            5,
        )
        // The cache is only useful for a few hours; trim week-old rows so
        // long-running installs do not accumulate megabytes of stale JSON.
        runCatching {
            db.writableDatabase.delete("danmaku_cache", "updated_at < ?",
                arrayOf((now - 7L * 24 * 60 * 60 * 1000L).toString()))
        }
    }

    suspend fun cachedDanmaku(sourceId: String, episodeId: String, ttlMs: Long = 6 * 60 * 60 * 1000L): String? =
        withContext(Dispatchers.IO) {
            db.readableDatabase.query(
                "danmaku_cache", arrayOf("payload", "updated_at"),
                "source_id = ? AND episode_id = ?", arrayOf(sourceId, episodeId), null, null, null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                if (System.currentTimeMillis() - cursor.getLong(1) > ttlMs) return@use null
                cursor.getString(0)
            }
        }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        val wdb = db.writableDatabase
        for (table in listOf("history", "episode_progress", "favorites", "likes", "follows", "reservations", "search_history", "danmaku_cache", "episode_bookmarks")) {
            wdb.delete(table, null, null)
        }
    }

    private fun readEntries(cursor: Cursor): List<LibraryEntry> =
        buildList { while (cursor.moveToNext()) add(readEntry(cursor)) }

    private fun readEntriesWithCount(cursor: Cursor): List<LibraryEntry> =
        buildList { while (cursor.moveToNext()) add(readEntry(cursor)) }

    private fun readEntry(cursor: Cursor): LibraryEntry {
        fun str(name: String): String = cursor.getColumnIndex(name).takeIf { it >= 0 }?.let { cursor.getString(it) } ?: ""
        fun int(name: String): Int = cursor.getColumnIndex(name).takeIf { it >= 0 }?.let { cursor.getInt(it) } ?: 0
        fun long(name: String): Long = cursor.getColumnIndex(name).takeIf { it >= 0 }?.let { cursor.getLong(it) } ?: 0
        return LibraryEntry(
            sourceId = str("source_id"),
            itemId = str("item_id"),
            title = str("title"),
            cover = str("cover"),
            episodeId = str("episode_id"),
            episodeIndex = int("episode_index"),
            positionMs = long("position_ms"),
            durationMs = long("duration_ms"),
            updatedAt = long("updated_at"),
            episodeCount = int("episode_count").takeIf { it > 0 } ?: int("last_episode"),
            reserveDate = str("reserve_date"),
            episodeTitle = str("episode_title"),
        )
    }

    private fun readEpisodeProgress(cursor: Cursor): EpisodeProgress = EpisodeProgress(
        sourceId = cursor.getString(cursor.getColumnIndexOrThrow("source_id")),
        itemId = cursor.getString(cursor.getColumnIndexOrThrow("item_id")),
        episodeId = cursor.getString(cursor.getColumnIndexOrThrow("episode_id")),
        episodeIndex = cursor.getInt(cursor.getColumnIndexOrThrow("episode_index")),
        positionMs = cursor.getLong(cursor.getColumnIndexOrThrow("position_ms")),
        durationMs = cursor.getLong(cursor.getColumnIndexOrThrow("duration_ms")),
        done = cursor.getInt(cursor.getColumnIndexOrThrow("done")) != 0,
        updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")),
    )

    private fun readReservations(cursor: Cursor): List<LibraryEntry> =
        buildList {
            while (cursor.moveToNext()) {
                add(
                    LibraryEntry(
                        sourceId = cursor.getString(cursor.getColumnIndexOrThrow("source_id")),
                        itemId = cursor.getString(cursor.getColumnIndexOrThrow("item_id")),
                        title = cursor.getString(cursor.getColumnIndexOrThrow("title")) ?: "",
                        cover = cursor.getString(cursor.getColumnIndexOrThrow("cover")) ?: "",
                        updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                        reserveDate = cursor.getString(cursor.getColumnIndexOrThrow("reserve_date")) ?: "",
                    )
                )
            }
        }

    companion object {
        private val ALLOWED_TABLES = setOf("history", "favorites", "likes", "follows", "reservations")
    }
}