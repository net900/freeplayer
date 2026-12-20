package cn.freeplayer.mini

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import cn.freeplayer.mini.core.download.OfflineDownloads
import cn.freeplayer.mini.core.download.OfflineMediaCache
import cn.freeplayer.mini.core.source.GatewayManager
import cn.freeplayer.mini.core.source.LocalJsV2Plugin
import cn.freeplayer.mini.core.source.OkHttpLocalJsV2Transport
import cn.freeplayer.mini.core.source.RemoteV2Script
import cn.freeplayer.mini.core.source.SourceRegistry
import cn.freeplayer.mini.core.storage.Db
import cn.freeplayer.mini.core.storage.LibraryStore
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.storage.SourceStore
import cn.freeplayer.mini.core.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class AppContainer(val app: Application, localJsV2Plugins: Map<String, LocalJsV2Plugin> = emptyMap()) {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val v2Auth = cn.freeplayer.mini.core.source.HongguoV2Auth(app, http)
    val db = Db(app)
    val settings = SettingsStore(app)
    val sourceStore = SourceStore(db)
    val library = LibraryStore(db)
    private val v2LocalLibrary = cn.freeplayer.mini.core.source.V2LocalLibrary(
        followItems = { id -> library.follows().filter { it.sourceId == id }.map { it.toItem() } },
        reservationItems = { id -> library.reservations().filter { it.sourceId == id }.map { it.toItem() } },
    )
    val skip = cn.freeplayer.mini.core.storage.SkipStore(app)
    val seriesSpeed = cn.freeplayer.mini.core.storage.SeriesSpeedStore(app)
    private val v2Script = RemoteV2Script(app, sourceStore, http)
    /**
     * Host-owned V2 policy. For both the asset and explicit updates,
     * only these origins, headers and CDN suffixes are ever reachable.
     */
    private val v2Plugins = if (localJsV2Plugins.isNotEmpty()) localJsV2Plugins else mapOf(
        "hongguo-v2" to LocalJsV2Plugin(
            loadScript = { v2Script.load() },
            allowedOrigins = setOf(
                "https://log5-applog-lq.fqnovel.com",
                "https://api5-normal-lq.fqnovel.com",
                "https://api5-normal-lf.fqnovel.com",
                "https://api5-normal-hl.fqnovel.com",
                "https://api3-normal-lq.fqnovel.com",
                "https://reading.snssdk.com",
                "https://api5-normal-sinfonlinea.fqnovel.com",
                "https://api5-normal-sinfonlineb.fqnovel.com",
                "https://api5-normal-sinfonlinec.fqnovel.com",
            ),
            allowedHeaders = setOf(
                "user-agent", "cookie", "accept", "accept-encoding", "x-helios", "x-medusa",
                "content-type", "content-encoding", "log-encode-type", "sdk-version",
                "passport-sdk-version", "x-vc-bdturing-sdk-version", "x-ss-dp", "x-ss-stub",
                "x-xs-from-web", "x-ss-req-ticket", "comment-source", "server-channel",
                "x-gorgon", "x-argus", "x-ladon", "x-khronos", "x-tt-token",
                "lc", "x-reading-request",
            ),
            mediaDomains = setOf("qznovelvod.com"),
            requestDomains = setOf(
                "snssdk.com", "fqnovel.com", "bytedance.com", "bytevcloudapi.com", "toutiaoapi.com",
            ),
            transport = OkHttpLocalJsV2Transport(http),
            auth = v2Auth,
            localLibrary = v2LocalLibrary,
        )
    )
    val gateway = GatewayManager(
        context = app,
        http = http,
        clientId = settings.settings.value.clientId,
        scope = scope,
        onCoreUpdated = { cn.freeplayer.mini.core.update.AppRelaunch.restart(app) },
    )
    /**
     * Lazy so a normal browse-only cold start does not open the download
     * database or scan the offline cache; the first player creation opens the
     * cache (read-only unless the user later downloads), and the downloads
     * shelf/service opens DownloadManager on demand.
     */
    val offlineCache by lazy { OfflineMediaCache(app) }
    val playback by lazy { cn.freeplayer.mini.core.player.PlaybackEnvironment(app) }
    val downloads by lazy { OfflineDownloads(app, offlineCache, settings, playback, sources, scope) }
    val decoder = cn.freeplayer.mini.core.player.DecoderManager(app, http)
    val sources = SourceRegistry(
        context = app,
        http = http,
        store = sourceStore,
        settings = settings,
        gateway = gateway,
        scope = scope,
        localJsV2Plugins = v2Plugins,
        onSourceRemoved = { id -> if (id == "hongguo-v2") clearV2Session() },
    )
    val updater = AppUpdater(app, http, BuildConfig.APP_UPDATE_URL)
    /**
     * Room-scoped, not Activity-scoped: the host can leave the player to pick
     * another show and the relay survives; the next PlayerActivity rebinds and
     * broadcasts the new content.
     */
    val together = cn.freeplayer.mini.core.player.TogetherSession(
        context = app,
        scope = scope,
        selfId = settings.settings.value.clientId,
    )

    val isTv: Boolean = detectTv(app)
    /** Touch-first large screen: tablet, foldable unfolded, Chromebook. */
    val isTablet: Boolean = detectTablet(app)

    init {
        // If a previous process left queued downloads, initialize the manager
        // during app startup so its listener can restart the dataSync service;
        // the lazy manager alone is not reachable from a browse-only launch.
        if (File(app.filesDir, "offline_downloads").exists()) {
            runCatching { downloads }
        }
        scope.launch {
            // Caches are memory-only now; remove the old on-disk budgets once
            // so an upgrade frees the hundreds of MB accumulated before.
            runCatching { File(app.cacheDir, "video_cache").deleteRecursively() }
            runCatching { File(app.cacheDir, "covers").deleteRecursively() }
        }
        scope.launch {
            runCatching { sources.init() }
            // Background checks for installed gateways and app updates.
            if (!BuildConfig.DEBUG) {
                kotlinx.coroutines.delay(4_000)
                runCatching { sources.checkInstalledSourceUpdates() }
                runCatching { updater.check() }
            }
        }
    }

    /** Remove the saved Hongguo V2 login cookie/token from SharedPreferences. */
    fun clearV2Session() {
        runCatching { v2Auth.clearSession() }
    }

    companion object {
        fun detectTv(context: Context): Boolean {
            val pm = context.packageManager
            val uiMode = (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)
                ?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
            val leanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
            val noTouch = !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
            val wide = context.resources.configuration.smallestScreenWidthDp >= 600
            return uiMode || (leanback && wide) || (noTouch && wide)
        }

        fun detectTablet(context: Context): Boolean =
            !detectTv(context) && context.resources.configuration.smallestScreenWidthDp >= 600
    }
}