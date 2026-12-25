package cn.freeplayer.mini.core.model

import org.json.JSONArray
import org.json.JSONObject

/** Unix seconds (10 digits) and milliseconds (13 digits) both appear in source payloads. */
internal fun normalizeEpochMs(raw: Long): Long =
    if (raw in 1_000_000_000L..99_999_999_999L) raw * 1000L else raw

/** Safe JSON readers shared by every DTO. Missing/null/wrong types never throw. */
internal fun JSONObject.str(key: String, def: String = ""): String {
    if (!has(key) || isNull(key)) return def
    val value = opt(key)
    return when (value) {
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> def
    }
}

internal fun JSONObject.int(key: String, def: Int = 0): Int {
    if (!has(key) || isNull(key)) return def
    return when (val value = opt(key)) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: def
        is Boolean -> if (value) 1 else 0
        else -> def
    }
}

internal fun JSONObject.long(key: String, def: Long = 0L): Long {
    if (!has(key) || isNull(key)) return def
    return when (val value = opt(key)) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: def
        else -> def
    }
}

internal fun JSONObject.dbl(key: String, def: Double = 0.0): Double {
    if (!has(key) || isNull(key)) return def
    return when (val value = opt(key)) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull() ?: def
        else -> def
    }
}

internal fun JSONObject.bool(key: String, def: Boolean = false): Boolean {
    if (!has(key) || isNull(key)) return def
    return when (val value = opt(key)) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> value == "true" || value == "1"
        else -> def
    }
}

internal fun JSONObject.obj(key: String): JSONObject? {
    if (!has(key) || isNull(key)) return null
    return optJSONObject(key)
}

internal fun JSONObject.arr(key: String): JSONArray? {
    if (!has(key) || isNull(key)) return null
    return optJSONArray(key)
}

internal fun JSONObject.strList(key: String): List<String> {
    val array = arr(key) ?: return emptyList()
    val out = ArrayList<String>(array.length())
    for (i in 0 until array.length()) {
        val value = array.opt(i)
        if (value is String && value.isNotEmpty()) out.add(value)
        else if (value is Number) out.add(value.toString())
    }
    return out
}

internal fun JSONObject.stringMap(key: String): Map<String, String> {
    val source = obj(key) ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    val keys = source.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        val v = source.opt(k)
        if (v != null && v != JSONObject.NULL) out[k] = v.toString()
    }
    return out
}

internal fun JSONArray.objects(): List<JSONObject> {
    val out = ArrayList<JSONObject>(length())
    for (i in 0 until length()) {
        optJSONObject(i)?.let(out::add)
    }
    return out
}

internal fun JSONArray.strings(): List<String> {
    val out = ArrayList<String>(length())
    for (i in 0 until length()) {
        val value = opt(i)
        if (value is String && value.isNotEmpty()) out.add(value)
        else if (value is Number) out.add(value.toString())
    }
    return out
}

internal fun JSONObject.toMap(): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    val keys = keys()
    while (keys.hasNext()) {
        val key = keys.next()
        out[key] = when (val value = opt(key)) {
            null, JSONObject.NULL -> null
            is JSONObject -> value.toMap()
            is JSONArray -> value.toList()
            else -> value
        }
    }
    return out
}

private fun JSONArray.toList(): List<Any?> {
    val out = ArrayList<Any?>(length())
    for (i in 0 until length()) {
        out.add(
            when (val value = opt(i)) {
                null, JSONObject.NULL -> null
                is JSONObject -> value.toMap()
                is JSONArray -> value.toList()
                else -> value
            }
        )
    }
    return out
}