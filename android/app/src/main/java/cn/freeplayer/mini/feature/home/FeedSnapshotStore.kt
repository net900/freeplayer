package cn.freeplayer.mini.feature.home

import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.HomeTab
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.arr
import cn.freeplayer.mini.core.model.bool
import cn.freeplayer.mini.core.model.int
import cn.freeplayer.mini.core.model.objects
import cn.freeplayer.mini.core.model.str
import cn.freeplayer.mini.core.model.strList
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal data class FeedSnapshot(
    val sourceId: String,
    val tabIndex: Int,
    val tabs: List<HomeTab>,
    val items: List<Item>,
    val next: String,
    val canLoadMore: Boolean,
    val capabilities: Set<String>,
    val savedAt: Long,
    val route: String = "",
)

/**
 * Disk snapshot of the first visible feed page. Cold starts render this
 * immediately and refresh from the source in the background, instead of
 * holding a blank/loading screen behind JS compilation and a multi-MB feed
 * response. Per-tab snapshots make switching back to a channel instant too.
 * Files are small (bounded count and size) and written atomically.
 */
internal class FeedSnapshotStore(private val dir: File) {
    private val ioLock = Any()

    fun load(sourceId: String, videoFeed: Boolean, route: String? = null): FeedSnapshot? {
        if (sourceId.isBlank()) return null
        return synchronized(ioLock) { loadLocked(sourceId, videoFeed, route?.takeIf { it.isNotBlank() }) }
    }

    private fun loadLocked(sourceId: String, videoFeed: Boolean, route: String?): FeedSnapshot? {
        if (route != null) {
            loadFile(fileFor(sourceId, videoFeed, route), sourceId)?.let { snapshot ->
                if (snapshot.route.isBlank() || snapshot.route == route) return snapshot
            }
            // Upgrade path: snapshots written before per-tab files only stored
            // the active tab, so use it when it belongs to the requested route.
            return loadFile(fileFor(sourceId, videoFeed), sourceId)?.takeIf { snapshot ->
                snapshot.route == route || snapshot.route.isBlank() &&
                    tabRoute(snapshot.tabs.getOrNull(snapshot.tabIndex)) == route
            }
        }
        return loadFile(fileFor(sourceId, videoFeed), sourceId)
    }

    private fun loadFile(file: File, sourceId: String): FeedSnapshot? {
        return runCatching {
            if (!file.isFile || file.length() > MAX_BYTES) return@runCatching null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optInt("version") != 1) return@runCatching null
            if (root.str("source_id") != sourceId) return@runCatching null
            val savedAt = root.optLong("saved_at", 0L)
            if (savedAt <= 0L || System.currentTimeMillis() - savedAt > MAX_AGE_MS) return@runCatching null
            val items = (root.arr("items") ?: JSONArray()).objects()
                .take(MAX_ITEMS)
                .map(Item::from)
                .filter { it.id.isNotBlank() }
            if (items.isEmpty()) return@runCatching null
            val tabs = (root.arr("tabs") ?: JSONArray()).objects().mapNotNull(::tabFrom)
            val tabIndex = root.int("tab_index").coerceAtLeast(0)
            FeedSnapshot(
                sourceId = sourceId,
                tabIndex = tabIndex,
                tabs = tabs,
                items = items,
                next = root.str("next"),
                canLoadMore = root.bool("can_load_more"),
                capabilities = Cap.normalize(root.strList("capabilities")),
                savedAt = savedAt,
                route = root.str("route").ifBlank { tabRoute(tabs.getOrNull(tabIndex)) },
            )
        }.getOrNull()
    }

    fun save(sourceId: String, videoFeed: Boolean, state: FeedUiState, route: String? = null) {
        if (sourceId.isBlank() || state.items.isEmpty()) return
        val tabRoute = route?.takeIf { it.isNotBlank() }
        val payload = runCatching {
            val items = JSONArray()
            state.items.take(MAX_ITEMS).forEach { items.put(it.toJson()) }
            val tabs = JSONArray()
            state.tabs.take(MAX_TABS).forEach { tab ->
                tabs.put(JSONObject().apply {
                    put("key", tab.key)
                    put("title", tab.title)
                    put("channel", tab.channel)
                    put("requires_auth", tab.requiresAuth)
                    put("category_tag", tab.categoryTag)
                })
            }
            JSONObject().apply {
                put("version", 1)
                put("source_id", sourceId)
                put("tab_index", state.tabIndex)
                put("tabs", tabs)
                put("items", items)
                put("next", state.next)
                put("can_load_more", state.canLoadMore)
                put("capabilities", JSONArray(state.capabilities.toList()))
                put("route", tabRoute ?: "")
                put("saved_at", System.currentTimeMillis())
            }.toString()
        }.getOrNull() ?: return
        // Encode once; the old code encoded the whole payload for the size
        // check and then again in writeText.
        val bytes = payload.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return
        synchronized(ioLock) {
            runCatching {
                if (!dir.exists() && !dir.mkdirs()) return@runCatching
                // Always update the active cold-start snapshot, plus a small
                // per-route snapshot so switching channels restores instantly.
                writeAtomic(fileFor(sourceId, videoFeed), bytes)
                if (tabRoute != null) writeAtomic(fileFor(sourceId, videoFeed, tabRoute), bytes)
                pruneLocked()
            }
        }
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val temp = File.createTempFile("feed-", ".tmp", dir)
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) file.writeBytes(bytes)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun pruneLocked() {
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(MAX_FILES).forEach { runCatching { it.delete() } }
    }

    fun clear() {
        synchronized(ioLock) { runCatching { dir.deleteRecursively() } }
    }

    private fun fileFor(sourceId: String, videoFeed: Boolean, route: String? = null): File {
        val base = "feed_${if (videoFeed) "video" else "catalog"}_${digest(sourceId)}"
        return if (route.isNullOrBlank()) {
            File(dir, "$base.json")
        } else {
            File(dir, "${base}_r${digest(route)}.json")
        }
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }

    private fun tabRoute(tab: HomeTab?): String {
        if (tab == null) return ""
        return if (tab.channel.isBlank() && tab.categoryTag.isNotBlank()) {
            "category:${tab.categoryTag}"
        } else {
            "feed:${tab.channel}"
        }
    }

    private fun tabFrom(json: JSONObject): HomeTab? {
        val title = json.str("title")
        if (title.isBlank()) return null
        return HomeTab(
            key = json.str("key"),
            title = title,
            channel = json.str("channel"),
            requiresAuth = json.bool("requires_auth"),
            categoryTag = json.str("category_tag"),
        )
    }

    private companion object {
        const val MAX_BYTES = 1024 * 1024
        const val MAX_ITEMS = 40
        const val MAX_TABS = 12
        const val MAX_FILES = 24
        const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000L
    }
}
