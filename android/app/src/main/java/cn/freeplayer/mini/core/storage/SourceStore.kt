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
        // Resolve every column once per row instead of 14 name lookups.
        val idIndex = cursor.getColumnIndexOrThrow("id")
        val nameIndex = cursor.getColumnIndexOrThrow("name")
        val kindIndex = cursor.getColumnIndexOrThrow("kind")
        val baseUrlIndex = cursor.getColumnIndexOrThrow("base_url")
        val jsAssetIndex = cursor.getColumnIndexOrThrow("js_asset")
        val jsPathIndex = cursor.getColumnIndexOrThrow("js_path")
        val packageUrlIndex = cursor.getColumnIndexOrThrow("package_url")
        val packageShaIndex = cursor.getColumnIndexOrThrow("package_sha256")
        val packageVersionIndex = cursor.getColumnIndexOrThrow("package_version")
        val builtinIndex = cursor.getColumnIndexOrThrow("builtin")
        val enabledIndex = cursor.getColumnIndexOrThrow("enabled")
        val orderIndex = cursor.getColumnIndexOrThrow("sort")
        val manifestIndex = cursor.getColumnIndexOrThrow("manifest_json")
        val credentialIndex = cursor.getColumnIndexOrThrow("credential_json")
        fun str(index: Int) = cursor.getString(index) ?: ""
        val kind = runCatching { SourceKind.valueOf(str(kindIndex)) }.getOrDefault(SourceKind.PROTOCOL)
        return SourceRecord(
            id = str(idIndex),
            name = str(nameIndex),
            kind = kind,
            baseUrl = str(baseUrlIndex),
            jsAsset = str(jsAssetIndex),
            jsPath = str(jsPathIndex),
            packageUrl = str(packageUrlIndex),
            packageSha256 = str(packageShaIndex),
            packageVersion = str(packageVersionIndex),
            builtin = cursor.getInt(builtinIndex) != 0,
            enabled = cursor.getInt(enabledIndex) != 0,
            order = cursor.getInt(orderIndex),
            manifestJson = str(manifestIndex),
            credentialJson = str(credentialIndex),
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

    companion object {
        const val HONGGUO_V2_URL = "https://freeplayer.8a5.cn/sources/hongguo-v2.js"
    }
}