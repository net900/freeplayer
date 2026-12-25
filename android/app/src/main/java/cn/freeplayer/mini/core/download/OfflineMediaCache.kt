@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.download

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import cn.freeplayer.mini.core.player.PlaybackEnvironment
import java.io.File

/**
 * One disk cache for explicit downloads only.
 *
 * The cache is opened once for the process because SimpleCache forbids a
 * second instance for the same directory. Playback reads from it through
 * [playbackFactory], but that factory has no write sink: merely watching a
 * stream still never writes video to disk. Only DownloadManager writes, and
 * only after the user taps 下载.
 */
class OfflineMediaCache(context: Context) {

    private val appContext = context.applicationContext
    val database = StandaloneDatabaseProvider(appContext)

    val cache: SimpleCache = SimpleCache(
        File(appContext.filesDir, DIRECTORY),
        NoOpCacheEvictor(),
        database,
    )

    val upstreamFactory: DataSource.Factory = DefaultDataSource.Factory(appContext, httpFactory())
    val downloadDataSourceFactory: DataSource.Factory = upstreamFactory

    /**
     * CacheDataSource without a cache write sink: a completed download is
     * served locally, an online stream passes straight through to the network.
     */
    val playbackFactory: DataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory(upstreamFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    fun cacheSpace(): Long = runCatching { cache.cacheSpace }.getOrDefault(0L)

    /** Drop every cached span after the user asks to clear all local data. */
    fun clear() {
        runCatching {
            cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }
        }
    }

    private fun httpFactory(): DefaultHttpDataSource.Factory =
        DefaultHttpDataSource.Factory()
            .setUserAgent(PlaybackEnvironment.USER_AGENT)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)

    companion object {
        private const val DIRECTORY = "offline_downloads"
    }
}