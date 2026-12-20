package cn.freeplayer.mini.core.storage

import android.content.ContentValues
import android.database.Cursor
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SourceStore(private val db: Db) {

    suspend fun all(): List<SourceRecord> = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "sources", null, null, null, null, null, "sort ASC, rowid ASC",
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(read(cursor)) } }
    }

    suspend fun find(id: String): SourceRecord? = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            "sources", null, "id = ?", arrayOf(id), null, null, null,
        ).use { cursor -> if (cursor.moveToFirst()) read(cursor) else null }
    }

    suspend fun upsert(record: SourceRecord) = withContext(Dispatchers.IO) {
        db.writableDatabase.insertWithOnConflict(
            "sources", null, values(record), android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        db.writableDatabase.delete("sources", "id = ?", arrayOf(id))
    }

    // Retain built-in identity and credentials, but persist that it is uninstalled.
    // Seeding on the next startup must not resurrect a removed source.
    suspend fun setInstalled(id: String, installed: Boolean) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put("enabled", if (installed) 1 else 0) }
        check(db.writableDatabase.update("sources", values, "id = ?", arrayOf(id)) == 1)
    }

    suspend fun updateManifest(id: String, manifestJson: String, name: String, version: String) =
        withContext(Dispatchers.IO) {
            db.writableDatabase.execSQL(
                "UPDATE sources SET manifest_json = ?, name = ?, package_version = ? WHERE id = ?",
                arrayOf(manifestJson, name, version, id),
            )
        }

    suspend fun updateCredential(id: String, credentialJson: String) = withContext(Dispatchers.IO) {
        db.writableDatabase.execSQL(
            "UPDATE sources SET credential_json = ? WHERE id = ?",
            arrayOf(credentialJson, id),
        )
    }

    suspend fun updatePath(id: String, jsPath: String) = withContext(Dispatchers.IO) {
        db.writableDatabase.execSQL("UPDATE sources SET js_path = ? WHERE id = ?", arrayOf(jsPath, id))
    }

    private fun read(cursor: Cursor): SourceRecord {
        fun str(name: String) = cursor.getString(cursor.getColumnIndexOrThrow(name)) ?: ""
        val kind = runCatching { SourceKind.valueOf(str("kind")) }.getOrDefault(SourceKind.PROTOCOL)
        return SourceRecord(
            id = str("id"),
            name = str("name"),
            kind = kind,
            baseUrl = str("base_url"),
            jsAsset = str("js_asset"),
            jsPath = str("js_path"),
            packageUrl = str("package_url"),
            packageSha256 = str("package_sha256"),
            packageVersion = str("package_version"),
            builtin = cursor.getInt(cursor.getColumnIndexOrThrow("builtin")) != 0,
            enabled = cursor.getInt(cursor.getColumnIndexOrThrow("enabled")) != 0,
            order = cursor.getInt(cursor.getColumnIndexOrThrow("sort")),
            manifestJson = str("manifest_json"),
            credentialJson = str("credential_json"),
        )
    }

    private fun values(record: SourceRecord) = ContentValues().apply {
        put("id", record.id)
        put("name", record.name)
        put("kind", record.kind.name)
        put("base_url", record.baseUrl)
        put("js_asset", record.jsAsset)
        put("js_path", record.jsPath)
        put("package_url", record.packageUrl)
        put("package_sha256", record.packageSha256)
        put("package_version", record.packageVersion)
        put("builtin", if (record.builtin) 1 else 0)
        put("enabled", if (record.enabled) 1 else 0)
        put("sort", record.order)
        put("manifest_json", record.manifestJson)
        put("credential_json", record.credentialJson)
    }

    suspend fun seedBuiltins() {
        val existing = all().associateBy { it.id }
        // Restore the gateway removed by the V2-only build. Never replace an existing
        // record: its enabled flag, credential and cached UI belong to the user.
        if (existing["hongguo"] == null) {
            upsert(SourceRecord("hongguo", "红果短剧（完整版）", SourceKind.GATEWAY, builtin = true, order = -1))
        }
        val v2 = existing["hongguo-v2"]
        if (v2 == null) {
            upsert(
                SourceRecord(
                    id = "hongguo-v2",
                    name = "红果 V2（免核心）",
                    kind = SourceKind.LOCAL_JS,
                    packageUrl = HONGGUO_V2_URL,
                    builtin = true,
                )
            )
        } else if (v2.builtin && v2.isLocalJs &&
            (v2.name != "红果 V2（免核心）" || v2.packageUrl != HONGGUO_V2_URL)
        ) {
            // Preserve jsPath/packageSha256/login state so a downloaded update
            // survives upgrades and no Hongguo JavaScript is embedded in the APK.
            upsert(v2.copy(name = "红果 V2（免核心）", packageUrl = HONGGUO_V2_URL))
        }
        if (existing["jiguang"] == null) {
            upsert(
                SourceRecord(
                    id = "jiguang",
                    name = "极光影院",
                    kind = SourceKind.LOCAL_JS,
                    jsAsset = JIGUANG_ASSET,
                    packageUrl = JIGUANG_URL,
                    packageSha256 = JIGUANG_SHA,
                    packageVersion = JIGUANG_VERSION,
                    builtin = true,
                    order = 1,
                )
            )
        }
    }

    companion object {
        const val HONGGUO_V2_URL = "https://freeplayer.8a5.cn/sources/hongguo-v2.js"
        const val JIGUANG_ASSET = "sources_jiguang.js"
        const val JIGUANG_URL = "https://freeplayer.8a5.cn/sources/jiguang.js"
        const val JIGUANG_SHA = "880fb9b6d6b07c2b7a601346ba16c3a585088f111daec5b50ce192cf2d7b78a8"
        const val JIGUANG_VERSION = "1.0.0"
    }
}