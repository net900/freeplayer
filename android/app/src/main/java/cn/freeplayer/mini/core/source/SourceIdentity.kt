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
