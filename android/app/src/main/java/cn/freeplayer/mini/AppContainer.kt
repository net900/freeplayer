package cn.freeplayer.mini

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import cn.freeplayer.mini.core.download.OfflineDownloads
import cn.freeplayer.mini.core.download.OfflineMediaCache
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.source.EchChallengeGate
import cn.freeplayer.mini.core.source.EchChallengeVerifier
import cn.freeplayer.mini.core.source.LocalJsV2Plugin
import cn.freeplayer.mini.core.source.OkHttpLocalJsV2Transport
import cn.freeplayer.mini.core.source.LocalV2Script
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
    // Browse-only startup never opens the player-only preference files.
    val skip by lazy { cn.freeplayer.mini.core.storage.SkipStore(app) }
    val seriesSpeed by lazy { cn.freeplayer.mini.core.storage.SeriesSpeedStore(app) }
    private val v2Script = LocalV2Script(app, sourceStore)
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
        ),
        "huangguoai-v2" to LocalJsV2Plugin(
            loadScript = { throw SourceException("黄果短剧源脚本需从本地文件读取") },
            allowedOrigins = setOf(
                "https://d2f1636icqru0f.cloudfront.net",
                "https://d2prlw64zv3q3a.cloudfront.net",
            ),
            allowedHeaders = setOf("accept", "content-type"),
            mediaDomains = setOf("bustvg.cn", "bnghgs.cn"),
            transport = OkHttpLocalJsV2Transport(http),
        ),
        "thisav2-v2" to LocalJsV2Plugin(
            loadScript = { throw SourceException("ThisAv2 源脚本需从本地文件读取") },
            allowedOrigins = setOf("https://thisav2.com"),
            allowedHeaders = setOf(
                "user-agent", "accept", "accept-language", "referer", "origin",
                "content-type", "accept-encoding",
            ),
            mediaDomains = setOf("surrit.com"),
            requestDomains = setOf("surrit.com"),
            transport = OkHttpLocalJsV2Transport(
                http,
                java.io.File(app.filesDir, "thisav2_ech_cookies.json"),
                EchChallengeVerifier { client, host, path ->
                    EchChallengeGate.verify(app, client, host, path)
                },
            ),
            mediaHeaders = mapOf(
                "Referer" to "https://thisav2.com/",
                "Origin" to "https://thisav2.com",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            ),
        )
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
    val sources = SourceRegistry(
        context = app,
        http = http,
        store = sourceStore,
        settings = settings,
        scope = scope,
        localJsV2Plugins = v2Plugins,
        onSourceRemoved = { id -> if (id == "hongguo-v2" || id.startsWith("hongguo-v2_")) clearV2Session() },
    )
    val updater by lazy { AppUpdater(app, http, BuildConfig.APP_UPDATE_URL) }
    /**
     * Room-scoped, not Activity-scoped: the host can leave the player to pick
     * another show and the relay survives; the next PlayerActivity rebinds and
     * broadcasts the new content. Created on first player/room use.
     */
    val decoder by lazy { cn.freeplayer.mini.core.player.DecoderManager(app, http) }

    val together by lazy {
        cn.freeplayer.mini.core.player.TogetherSession(
            context = app,
            scope = scope,
            selfId = settings.settings.value.clientId,
        )
    }

    val isTv: Boolean = detectTv(app)
    /** Touch-first large screen: tablet, foldable unfolded, Chromebook. */
    val isTablet: Boolean = !isTv && app.resources.configuration.smallestScreenWidthDp >= 600

    init {
        scope.launch {
            runCatching { sources.init() }
            // Startup loads only the cached local JS source. Non-essential
            // maintenance waits until the first home frame and playback plan
            // have had a chance to use the network and JS lock uncontended.
            if (!BuildConfig.DEBUG) {
                if (sources.needsStartupChoice) {
                    // First run lands on the source picker: warm its catalog in
                    // parallel with Activity inflation and the first frame.
                    launch { runCatching { sources.fetchRecommended() } }
                }
                launch {
                    kotlinx.coroutines.delay(8_000)
                    runCatching { sources.syncInstalledLocalSources() }
                }
                launch {
                    kotlinx.coroutines.delay(15_000)
                    runCatching { updater.check() }
                }
            }
        }
        scope.launch {
            kotlinx.coroutines.delay(1_500)
            // If a previous process left queued downloads, initialize the manager
            // shortly after startup so its listener can restart the dataSync service.
            if (File(app.filesDir, "offline_downloads").exists()) {
                runCatching { downloads }
            }
        }
        scope.launch {
            kotlinx.coroutines.delay(4_000)
            // Caches are memory-only now; remove the old on-disk budgets once
            // so an upgrade frees the hundreds of MB accumulated before.
            runCatching { File(app.cacheDir, "video_cache").deleteRecursively() }
            runCatching { File(app.cacheDir, "covers").deleteRecursively() }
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