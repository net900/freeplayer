package cn.freeplayer.mini

import android.app.Activity
import android.app.Application
import android.os.Bundle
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
import java.util.Collections
import java.util.WeakHashMap

class MiniApp : Application(), ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    private val liveActivities: MutableSet<Activity> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Activity, Boolean>()))

    override fun onCreate() {
        StartupTrace.markOnce("app_create_start")
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                liveActivities.add(activity)
            }

            override fun onActivityDestroyed(activity: Activity) {
                liveActivities.remove(activity)
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
        RhinoSnapshotCache.configure(File(filesDir, "js_snapshots"))
        CrashLogger.install(this)
        container = AppContainer(this)
        StartupTrace.markOnce("app_create_end")
    }

    /** Finishes every live activity (same task affinity) before process exit. */
    fun finishAllActivities() {
        val snapshot = synchronized(liveActivities) { liveActivities.toList() }
        snapshot.forEach { activity ->
            runCatching {
                if (!activity.isFinishing) activity.finishAffinity()
            }
        }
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