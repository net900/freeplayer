package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord

/** Script-backed identities come from the downloaded script/manifest, never a seeded row. */
internal fun SourceRecord.isHongguoV2Package(): Boolean =
    kind == SourceKind.LOCAL_JS && (
        id == "hongguo-v2" || id.startsWith("hongguo-v2_") ||
            packageUrl.substringBefore('?').trimEnd('/').endsWith("/hongguo-v2.js", ignoreCase = true)
        )

internal fun SourceRecord.isJiguangPackage(): Boolean =
    kind == SourceKind.LOCAL_JS && (
        id == "jiguang" || id.startsWith("jiguang_") ||
            packageUrl.substringBefore('?').trimEnd('/').endsWith("/jiguang.js", ignoreCase = true)
        )

internal val SourceAdapter.isHongguoV2Source: Boolean
    get() = record.isHongguoV2Package() || (record.isLocalJs && manifest?.id == "hongguo-v2")

internal val SourceAdapter.isHongguoGatewaySource: Boolean
    get() = record.isGateway && (record.id == "hongguo" || record.id.startsWith("hongguo_") || manifest?.id == "hongguo")

internal val SourceAdapter.isHongguoSource: Boolean
    get() = isHongguoV2Source || isHongguoGatewaySource

internal val SourceAdapter.isJiguangSource: Boolean
    get() = record.isJiguangPackage() || (record.isLocalJs && manifest?.id == "jiguang")

/** Keep the public jiguang label consistent across catalog, search and settings. */
internal fun displaySourceName(name: String): String =
    if (name.contains("极光影院")) name.replace("极光影院", "极光影视") else name

private fun normalizedSourceUrl(raw: String): String =
    raw.trim().substringBefore('?').substringBefore('#').trimEnd('/')

/** Whether a recommendation entry corresponds to an already-installed record. */
internal fun RecommendedSource.matchesInstalled(record: SourceRecord): Boolean {
    if (!record.enabled || record.isGateway) return false
    val srcPackage = normalizedSourceUrl(packageUrl)
    val recPackage = normalizedSourceUrl(record.packageUrl)
    if (srcPackage.isNotEmpty() && recPackage.isNotEmpty() && srcPackage.equals(recPackage, ignoreCase = true)) {
        return true
    }
    val srcBase = normalizedSourceUrl(url)
    val recBase = normalizedSourceUrl(record.baseUrl)
    if (srcBase.isNotEmpty() && recBase.isNotEmpty() && srcBase.equals(recBase, ignoreCase = true)) {
        return true
    }
    if (id.isNotBlank() && (record.id == id || record.id.startsWith("${id}_"))) return true
    if ((kind.isBlank() || kind == "local-js") && isHongguoV2Recommendation(this) && record.isHongguoV2Package()) {
        return true
    }
    if (kind == "local-js" && record.isLocalJs && record.packageUrl.isBlank() &&
        id.isNotBlank() && record.manifestJson.contains("\"id\":\"$id\"")
    ) return true
    return false
}

internal fun RecommendedSource.installedRecord(
    records: List<SourceRecord>,
    activeId: String,
): SourceRecord? {
    val matches = records.filter { matchesInstalled(it) }
    return matches.firstOrNull { it.id == activeId } ?: matches.firstOrNull()
}

/** True when the catalog advertises a different build/version than the installed record. */
internal fun RecommendedSource.hasNewerBuildThan(record: SourceRecord): Boolean {
    if (kind != "local-js") return false
    val wantedSha = packageSha256.trim()
    val installedSha = record.packageSha256.trim()
    if (wantedSha.isNotEmpty() && installedSha.isNotEmpty()) {
        return !wantedSha.equals(installedSha, ignoreCase = true)
    }
    val wantedVersion = packageVersion.trim()
    val installedVersion = record.packageVersion.trim()
    return wantedVersion.isNotEmpty() && installedVersion.isNotEmpty() && wantedVersion != installedVersion
}

/** Old Hongguo local-gateway V1 rows (native core/DLL/loopback protocol) must never show as sources. */
internal fun SourceRecord.isLegacyLocalGatewayRecord(): Boolean {
    if (isGateway) return true
    val text = listOf(id, name, baseUrl, jsAsset, jsPath, packageUrl).joinToString(" ").lowercase()
    if (text.contains(".dll") || text.contains(".exe") || text.contains(".so") ||
        text.contains("freeplayer_core") || text.contains("freeplayer-gateway") ||
        text.contains("freeplayer_gateway") ||
        name.contains("本地核心") || name.contains("云端核心") || name.contains("红果完整版") ||
        name.contains("本地网关") || name.contains("红果网关") || name.contains("本地核心网关") ||
        (id.equals("hongguo", ignoreCase = true) && kind != SourceKind.LOCAL_JS)
    ) return true
    val url = baseUrl.trim().lowercase()
    val loopback = url.startsWith("http://127.0.0.1") || url.startsWith("https://127.0.0.1") ||
        url.startsWith("http://localhost") || url.startsWith("https://localhost") ||
        url.startsWith("http://[::1]") || url.startsWith("https://[::1]")
    return loopback && (kind == SourceKind.PROTOCOL || name.contains("红果") ||
        name.contains("hongguo", ignoreCase = true) || id.contains("hongguo", ignoreCase = true))
}
