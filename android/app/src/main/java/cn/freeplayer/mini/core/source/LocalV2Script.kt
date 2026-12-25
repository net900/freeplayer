package cn.freeplayer.mini.core.source

import android.content.Context
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Reads the already-downloaded Hongguo V2 script from app-private storage.
 * Startup never downloads here: installing and silently replacing the script
 * are explicit SourceRegistry operations. If the cached file is gone the user
 * is told to download the source again instead of silently hitting the cloud.
 */
class LocalV2Script(
    private val context: Context,
    private val store: SourceStore,
) {
    suspend fun load(): String = withContext(Dispatchers.IO) {
        val record = store.all().firstOrNull { it.enabled && it.isHongguoV2Package() }
            ?: store.find("hongguo-v2")?.takeIf { it.enabled }
            ?: throw SourceException("请先在内容源中下载红果本地 JS 源")
        val file = ownedSourceScript(File(context.filesDir, "sources"), record.jsPath)
        val text = runCatching {
            file?.takeIf { it.isFile && it.length() in 1..MAX_BYTES }?.readText(Charsets.UTF_8)
        }.getOrNull()
        if (text == null || !isHongguoV2Script(text)) {
            throw SourceException("本地红果源文件缺失或无效，请在内容源中重新下载")
        }
        text
    }

    companion object {
        private const val MAX_BYTES = 2 * 1024 * 1024
    }
}
