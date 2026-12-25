package cn.freeplayer.mini.core.storage

import android.content.Context
import android.content.SharedPreferences

/** Per-series playback speed override. Missing entries fall back to the global setting. */
class SeriesSpeedStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("fp_series_speed", Context.MODE_PRIVATE)

    fun get(sourceId: String, itemId: String): Float? {
        if (itemId.isEmpty()) return null
        val value = prefs.getFloat(key(sourceId, itemId), Float.NaN)
        return value.takeIf { it.isFinite() && it in 0.25f..5f }
    }

    fun set(sourceId: String, itemId: String, speed: Float) {
        if (itemId.isEmpty() || !speed.isFinite()) return
        prefs.edit().putFloat(key(sourceId, itemId), speed.coerceIn(0.25f, 5f)).apply()
    }

    fun clear(sourceId: String, itemId: String) {
        if (itemId.isEmpty()) return
        prefs.edit().remove(key(sourceId, itemId)).apply()
    }

    private fun key(sourceId: String, itemId: String) = "$sourceId|$itemId"
}
