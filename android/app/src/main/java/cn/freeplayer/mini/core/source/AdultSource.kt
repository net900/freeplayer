package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceRecord
import org.json.JSONObject

/**
 * A source is 18+ only when it is marked `adult: true`. Missing, false, or any
 * other value is treated as not 18+. Name, tag, rating and similar text matches
 * are not used.
 */
internal fun jsonMarksAdult(json: JSONObject?): Boolean {
    if (json == null || !json.has("adult") || json.isNull("adult")) return false
    return json.opt("adult") == true
}

internal fun catalogMarksAdult(row: JSONObject): Boolean = jsonMarksAdult(row)

internal fun manifestJsonMarksAdult(manifestJson: String): Boolean {
    if (manifestJson.isBlank()) return false
    return runCatching {
        val root = JSONObject(manifestJson)
        jsonMarksAdult(root) ||
            jsonMarksAdult(root.optJSONObject("meta")) ||
            jsonMarksAdult(root.optJSONObject("manifest"))
    }.getOrDefault(false)
}

internal fun SourceRecord.isAdultSource(): Boolean = manifestJsonMarksAdult(manifestJson)

internal fun SourceRecord.isVisibleWhen(hiddenAdvancedMode: Boolean): Boolean =
    enabled && !isLegacyLocalGatewayRecord() && (hiddenAdvancedMode || !isAdultSource())

internal fun List<RecommendedSource>.visibleRecommendations(hiddenAdvancedMode: Boolean): List<RecommendedSource> =
    if (hiddenAdvancedMode) this else filter { !it.adult }

internal fun stampAdultManifest(manifestJson: String, adult: Boolean): String {
    if (!adult) return manifestJson
    return runCatching {
        if (manifestJson.isBlank()) return@runCatching JSONObject().put("adult", true).toString()
        val root = JSONObject(manifestJson)
        when {
            root.optJSONObject("meta") != null -> {
                root.getJSONObject("meta").put("adult", true)
                root.toString()
            }
            root.optJSONObject("manifest") != null -> {
                root.getJSONObject("manifest").put("adult", true)
                root.toString()
            }
            else -> {
                root.put("adult", true)
                root.toString()
            }
        }
    }.getOrElse { JSONObject().put("adult", true).toString() }
}

/** Settings > About version taps that unlock hidden advanced mode. */
internal class HiddenModeTaps(
    val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    var taps: Int = 0
        private set
    private var lastAtMs: Long = 0L

    val remaining: Int get() = (TARGET_TAPS - taps).coerceAtLeast(0)
    val active: Boolean get() = taps > 0

    sealed class Event {
        data object None : Event()
        data object Hint : Event()
        data object Enabled : Event()
    }

    fun reset() {
        taps = 0
        lastAtMs = 0L
    }

    /** Clear an unfinished sequence once the window since the last tap has elapsed. */
    fun expire(nowMs: Long): Boolean {
        if (taps == 0 || lastAtMs == 0L) return false
        if (nowMs - lastAtMs <= windowMs) return false
        reset()
        return true
    }

    fun tap(nowMs: Long, alreadyEnabled: Boolean): Event {
        if (alreadyEnabled) {
            reset()
            return Event.None
        }
        expire(nowMs)
        lastAtMs = nowMs
        taps += 1
        return when (taps) {
            2 -> Event.Hint
            TARGET_TAPS -> {
                reset()
                Event.Enabled
            }
            else -> Event.None
        }
    }

    companion object {
        const val TARGET_TAPS = 5
        const val DEFAULT_WINDOW_MS = 2_500L
    }
}
