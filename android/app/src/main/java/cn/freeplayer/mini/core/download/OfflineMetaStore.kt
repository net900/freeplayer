package cn.freeplayer.mini.core.download

import android.content.Context

/** Tiny SharedPreferences shelf for [OfflineMeta]; the videos live in SimpleCache. */
class OfflineMetaStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("fp_downloads", Context.MODE_PRIVATE)

    @Synchronized
    fun get(id: String): OfflineMeta? =
        prefs.getString(id, null)?.let(OfflineMeta::fromJson)

    @Synchronized
    fun put(meta: OfflineMeta) {
        prefs.edit().putString(meta.id, meta.toJson()).apply()
    }

    @Synchronized
    fun remove(id: String) {
        prefs.edit().remove(id).apply()
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().apply()
    }

    @Synchronized
    fun all(): Map<String, OfflineMeta> = prefs.all.mapNotNull { (key, value) ->
        (value as? String)?.let(OfflineMeta::fromJson)?.let { key to it }
    }.toMap()

    /** Drop metadata whose cache record disappeared (cache cleared externally). */
    @Synchronized
    fun prune(keep: Set<String>) {
        val stale = prefs.all.keys.filter { it !in keep }
        if (stale.isEmpty()) return
        prefs.edit().apply {
            stale.forEach { remove(it) }
        }.apply()
    }
}