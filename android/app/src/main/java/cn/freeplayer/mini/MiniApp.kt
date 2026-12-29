package cn.freeplayer.mini

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import cn.freeplayer.mini.core.CrashLogger
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.source.RhinoSnapshotCache
import cn.freeplayer.mini.core.net.EncryptedImageInterceptor
import coil.request.CachePolicy
import okhttp3.OkHttpClient
import java.io.File

class MiniApp : Application(), ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        StartupTrace.markOnce("app_create_start")
        super.onCreate()
        RhinoSnapshotCache.configure(File(filesDir, "js_snapshots"))
        CrashLogger.install(this)
        container = AppContainer(this)
        StartupTrace.markOnce("app_create_end")
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient(
                OkHttpClient.Builder()
                    .dns(cn.freeplayer.mini.core.net.FilteredDns { false })
                    .addInterceptor(EncryptedImageInterceptor())
                    .build(),
            )
            // Opt in on small browse covers, never animate every image by default.
            .crossfade(false)
            .allowRgb565(true)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.16)
                    .build()
            }
            // Covers and hero art survive process restarts in a bounded disk
            // cache instead of being re-downloaded on every cold start.
            .diskCache(
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache_v2"))
                    .maxSizeBytes(160L * 1024 * 1024)
                    .build(),
            )
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .respectCacheHeaders(false)
            .build()

    companion object {
        fun container(app: Application): AppContainer = (app as MiniApp).container
    }
}