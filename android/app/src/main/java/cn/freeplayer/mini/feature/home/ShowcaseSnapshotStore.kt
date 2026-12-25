package cn.freeplayer.mini.feature.home

import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.arr
import cn.freeplayer.mini.core.model.int
import cn.freeplayer.mini.core.model.objects
import cn.freeplayer.mini.core.model.str
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal data class ShowcaseSnapshot(
    val sourceId: String,
    val hero: List<Item>,
    val rank: List<Item>,
    val fresh: List<Item>,
    val savedAt: Long,
)

/** Disk snapshot for the poster/directory home hero; restored before network refreshes. */
internal class ShowcaseSnapshotStore(private val dir: File) {
    private val ioLock = Any()

    fun load(sourceId: String): ShowcaseSnapshot? {
        if (sourceId.isBlank()) return null
        return synchronized(ioLock) { loadLocked(sourceId) }
    }

    private fun loadLocked(sourceId: String): ShowcaseSnapshot? {
        return runCatching {
            val file = fileFor(sourceId)
            if (!file.isFile || file.length() > MAX_BYTES) return@runCatching null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optInt("version") != 1 || root.str("source_id") != sourceId) return@runCatching null
            val savedAt = root.optLong("saved_at", 0L)
            if (savedAt <= 0L || System.currentTimeMillis() - savedAt > MAX_AGE_MS) return@runCatching null
            val hero = items(root.arr("hero"), MAX_HERO)
            val rank = items(root.arr("rank"), MAX_ROW)
            val fresh = items(root.arr("new"), MAX_ROW)
            if (hero.isEmpty() && rank.isEmpty() && fresh.isEmpty()) return@runCatching null
            ShowcaseSnapshot(sourceId, hero, rank, fresh, savedAt)
        }.getOrNull()
    }

    fun save(sourceId: String, hero: List<Item>, rank: List<Item>, fresh: List<Item>) {
        if (sourceId.isBlank() || (hero.isEmpty() && rank.isEmpty() && fresh.isEmpty())) return
        val payload = runCatching {
            JSONObject().apply {
                put("version", 1)
                put("source_id", sourceId)
                put("hero", itemsJson(hero, MAX_HERO))
                put("rank", itemsJson(rank, MAX_ROW))
                put("new", itemsJson(fresh, MAX_ROW))
                put("saved_at", System.currentTimeMillis())
            }.toString()
        }.getOrNull() ?: return
        val bytes = payload.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return
        synchronized(ioLock) {
            runCatching {
                if (!dir.exists() && !dir.mkdirs()) return@runCatching
                val file = fileFor(sourceId)
                val temp = File.createTempFile("showcase-", ".tmp", dir)
                try {
                    temp.writeBytes(bytes)
                    if (!temp.renameTo(file)) file.writeBytes(bytes)
                } finally {
                    if (temp.exists()) temp.delete()
                }
            }
        }
    }

    private fun itemsJson(list: List<Item>, cap: Int): JSONArray {
        val out = JSONArray()
        list.take(cap).forEach { out.put(it.toJson()) }
        return out
    }

    private fun items(array: JSONArray?, cap: Int): List<Item> =
        array?.objects().orEmpty().take(cap).map(Item::from).filter { it.id.isNotBlank() }

    private fun fileFor(sourceId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sourceId.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return File(dir, "showcase_$digest.json")
    }

    private companion object {
        const val MAX_BYTES = 1024 * 1024
        const val MAX_HERO = 12
        const val MAX_ROW = 16
        const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000L
    }
}
