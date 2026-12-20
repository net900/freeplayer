package cn.freeplayer.mini.core.storage

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * Per-series skip-intro/outro override. A source item maps to one record; once
 * saved, every episode of that item uses the same values until changed.
 */
data class SeriesSkip(
    val enabled: Boolean,
    val introMs: Long,
    val outroMs: Long,
)

class SkipStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("fp_skip", Context.MODE_PRIVATE)

    fun get(sourceId: String, itemId: String): SeriesSkip? {
        if (itemId.isEmpty()) return null
        val raw = prefs.getString(key(sourceId, itemId), null) ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return SeriesSkip(
            enabled = json.optBoolean("enabled", false),
            introMs = json.optLong("intro_ms", 0L).coerceAtLeast(0L),
            outroMs = json.optLong("outro_ms", 0L).coerceAtLeast(0L),
        )
    }

    fun set(sourceId: String, itemId: String, value: SeriesSkip) {
        if (itemId.isEmpty()) return
        prefs.edit()
            .putString(
                key(sourceId, itemId),
                JSONObject()
                    .put("enabled", value.enabled)
                    .put("intro_ms", value.introMs.coerceAtLeast(0L))
                    .put("outro_ms", value.outroMs.coerceAtLeast(0L))
                    .toString(),
            )
            .apply()
    }

    fun clear(sourceId: String, itemId: String) {
        if (itemId.isEmpty()) return
        prefs.edit().remove(key(sourceId, itemId)).apply()
    }

    private fun key(sourceId: String, itemId: String) = "$sourceId|$itemId"
}