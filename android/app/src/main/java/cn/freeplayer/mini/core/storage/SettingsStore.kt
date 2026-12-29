package cn.freeplayer.mini.core.storage

import android.content.Context
import android.content.SharedPreferences
import cn.freeplayer.mini.core.net.NetworkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

data class AppSettings(
    val themeMode: String = "dark",
    val fontScale: Int = 100,
    val defaultQuality: String = "auto",
    val defaultSpeed: Float = 1f,
    val autoNext: Boolean = true,
    val autoPip: Boolean = false,
    val feedAutoClean: Boolean = false,
    val feedCleanProgress: Boolean = true,
    /** Generic V2 pages: source default, pages (page numbers), or load_more (lazy scroll). */
    val v2Paging: String = "source",
    /** Non-short-drama series: auto-skip intro/outro. Off by default. */
    val skipIntroOutro: Boolean = false,
    /** Global opening end in seconds; 0 = use source `skips`. */
    val skipIntroSec: Int = 0,
    /** Global tail duration to skip in seconds; 0 = use source `skips`. */
    val skipOutroSec: Int = 0,
    /** Keep audio playing when the screen turns off or the app goes Home. */
    val backgroundPlay: Boolean = true,
    /**
     * Manual data-saver switch. The effective value is this OR (metered network
     * and the user has never touched the switch), so first launch on mobile
     * data does not autoplay/preload unless the user explicitly disables it.
     */
    val dataSaver: Boolean = false,
    val dataSaverUserSet: Boolean = false,
    /** The one-time "using mobile data to download" notice was accepted. */
    val mobileDownloadNoticeSeen: Boolean = false,
    val playerAspect: String = "fit",
    val seekStepSec: Int = 10,
    /** -1 auto (boost series, leave short drama alone), 0 off, 1 +4 dB, 2 +8 dB. */
    val audioBoost: Int = -1,
    val preload: Boolean = true,
    val wifiOnlyPreload: Boolean = true,
    val danmakuEnabled: Boolean = true,
    val danmakuFontSp: Int = 15,
    val danmakuOpacity: Int = 90,
    val danmakuSpeed: Int = 100,
    val danmakuArea: Int = 100,
    val danmakuColor: String = "#FFFFFF",
    val danmakuShowUser: Boolean = false,
    val danmakuBlockWords: String = "",
    val clientId: String = "",
    val activeSourceId: String = "",
    val sourceChosen: Boolean = false,
    val language: String = "zh",
    /** Hidden advanced mode: 18+ sources stay installed but unused until this is on. */
    val hiddenAdvancedMode: Boolean = false,
)

class SettingsStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings
    private val writeLock = Any()

    private fun load(): AppSettings {
        var clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        if (clientId.isEmpty()) {
            clientId = "fp-mini-" + UUID.randomUUID().toString().take(8)
            prefs.edit().putString(KEY_CLIENT_ID, clientId).apply()
        }
        val activeSource = prefs.getString("active_source_id", "").orEmpty()
        return AppSettings(
            themeMode = prefs.getString("theme_mode", "dark").orEmpty(),
            fontScale = prefs.getInt("font_scale", 100).coerceIn(85, 135),
            defaultQuality = prefs.getString("default_quality", "auto").orEmpty(),
            defaultSpeed = prefs.getFloat("default_speed", 1f).coerceIn(0.25f, 5f),
            autoNext = prefs.getBoolean("auto_next", true),
            autoPip = prefs.getBoolean("auto_pip", false),
            feedAutoClean = prefs.getBoolean("feed_auto_clean", false),
            feedCleanProgress = prefs.getBoolean("feed_clean_progress", true),
            v2Paging = prefs.getString("v2_paging", "source").orEmpty().let {
                if (it == "pages" || it == "load_more") it else "source"
            },
            skipIntroOutro = prefs.getBoolean("skip_intro_outro", false),
            skipIntroSec = prefs.getInt("skip_intro_sec", 0).coerceIn(0, 1800),
            skipOutroSec = prefs.getInt("skip_outro_sec", 0).coerceIn(0, 1800),
            backgroundPlay = prefs.getBoolean("background_play", true),
            dataSaver = prefs.getBoolean("data_saver", false),
            dataSaverUserSet = prefs.getBoolean("data_saver_user_set", false),
            mobileDownloadNoticeSeen = prefs.getBoolean("mobile_download_notice_seen", false),
            playerAspect = prefs.getString("player_aspect", "fit").orEmpty(),
            seekStepSec = prefs.getInt("seek_step_sec", 10).coerceIn(5, 30),
            audioBoost = prefs.getInt("audio_boost", -1).coerceIn(-1, 2),
            preload = prefs.getBoolean("preload", true),
            wifiOnlyPreload = prefs.getBoolean("wifi_only_preload", true),
            danmakuEnabled = prefs.getBoolean("danmaku_enabled", true),
            danmakuFontSp = prefs.getInt("danmaku_font_sp", 15).coerceIn(10, 28),
            danmakuOpacity = prefs.getInt("danmaku_opacity", 90).coerceIn(20, 100),
            danmakuSpeed = prefs.getInt("danmaku_speed", 100).coerceIn(50, 200),
            danmakuArea = prefs.getInt("danmaku_area", 100).coerceIn(25, 100),
            danmakuColor = prefs.getString("danmaku_color", "#FFFFFF").orEmpty(),
            danmakuShowUser = prefs.getBoolean("danmaku_show_user", false),
            danmakuBlockWords = prefs.getString("danmaku_block_words", "").orEmpty(),
            clientId = clientId,
            activeSourceId = activeSource,
            sourceChosen = prefs.getBoolean("source_chosen", false),
            language = prefs.getString("language", "zh") ?: "zh",
            hiddenAdvancedMode = prefs.getBoolean("hidden_advanced_mode", false),
        )
    }

    fun update(transform: (AppSettings) -> AppSettings) = synchronized(writeLock) {
        val current = _settings.value
        val next = transform(current).let { it.copy(defaultSpeed = it.defaultSpeed.coerceIn(0.25f, 5f)) }
        // Cold start re-selects the persisted source; skipping an identical
        // value avoids rewriting all ~30 keys and waking every collector.
        if (next == current) return@synchronized
        val editor = prefs.edit()
        editor.putString("theme_mode", next.themeMode)
        editor.putInt("font_scale", next.fontScale)
        editor.putString("default_quality", next.defaultQuality)
        editor.putFloat("default_speed", next.defaultSpeed.coerceIn(0.25f, 5f))
        editor.putBoolean("auto_next", next.autoNext)
        editor.putBoolean("auto_pip", next.autoPip)
        editor.putBoolean("feed_auto_clean", next.feedAutoClean)
        editor.putBoolean("feed_clean_progress", next.feedCleanProgress)
        editor.putString("v2_paging", next.v2Paging)
        editor.putBoolean("skip_intro_outro", next.skipIntroOutro)
        editor.putInt("skip_intro_sec", next.skipIntroSec.coerceIn(0, 1800))
        editor.putInt("skip_outro_sec", next.skipOutroSec.coerceIn(0, 1800))
        editor.putBoolean("background_play", next.backgroundPlay)
        editor.putBoolean("data_saver", next.dataSaver)
        editor.putBoolean("data_saver_user_set", next.dataSaverUserSet)
        editor.putBoolean("mobile_download_notice_seen", next.mobileDownloadNoticeSeen)
        editor.putString("player_aspect", next.playerAspect)
        editor.putInt("seek_step_sec", next.seekStepSec)
        editor.putInt("audio_boost", next.audioBoost)
        editor.putBoolean("preload", next.preload)
        editor.putBoolean("wifi_only_preload", next.wifiOnlyPreload)
        editor.putBoolean("danmaku_enabled", next.danmakuEnabled)
        editor.putInt("danmaku_font_sp", next.danmakuFontSp)
        editor.putInt("danmaku_opacity", next.danmakuOpacity)
        editor.putInt("danmaku_speed", next.danmakuSpeed)
        editor.putInt("danmaku_area", next.danmakuArea)
        editor.putString("danmaku_color", next.danmakuColor)
        editor.putBoolean("danmaku_show_user", next.danmakuShowUser)
        editor.putString("danmaku_block_words", next.danmakuBlockWords)
        editor.putString("active_source_id", next.activeSourceId)
        editor.putBoolean("source_chosen", next.sourceChosen)
        editor.putString("language", next.language)
        editor.putBoolean("hidden_advanced_mode", next.hiddenAdvancedMode)
        editor.apply()
        _settings.value = next
    }

    fun setActiveSource(id: String) = update { it.copy(activeSourceId = id) }

    /**
     * Effective "do not spend mobile data on autoplay/preload" state:
     * - explicit on always wins;
     * - otherwise metered networks turn it on automatically;
     * - after the user touches the switch (on or off), metered networks respect
     *   that manual choice forever.
     */
    fun dataSaverActive(): Boolean {
        val current = _settings.value
        return current.dataSaver ||
            (!current.dataSaverUserSet && !NetworkState.isUnmetered(appContext))
    }

    fun setDataSaver(enabled: Boolean) {
        update { it.copy(dataSaver = enabled, dataSaverUserSet = true) }
    }

    /**
     * Explicit downloads are allowed on Wi-Fi and mobile data. Only the first
     * mobile-data download is gated by a warning; once accepted, later
     * downloads start immediately.
     */
    fun needsMobileDownloadNotice(): Boolean =
        !_settings.value.mobileDownloadNoticeSeen && !NetworkState.isUnmetered(appContext)

    fun markMobileDownloadNoticeSeen() = synchronized(writeLock) {
        // Commit synchronously: if the process dies right after the user
        // confirms, the next mobile download must not warn again.
        prefs.edit().putBoolean("mobile_download_notice_seen", true).commit()
        _settings.value = _settings.value.copy(mobileDownloadNoticeSeen = true)
    }

    /**
     * Explicit user choice. Uses a synchronous commit: the next cold start
     * must see the pick even if the process is killed right after the tap
     * (the async `apply()` in [update] is not guaranteed to reach disk).
     */
    fun setChosenSource(id: String) = synchronized(writeLock) {
        prefs.edit()
            .putString("active_source_id", id)
            .putBoolean("source_chosen", true)
            .commit()
        _settings.value = _settings.value.copy(activeSourceId = id, sourceChosen = true)
    }

    /**
     * Persist hidden advanced mode immediately so a process kill after the
     * fifth version tap still keeps the mode on the next launch.
     */
    fun setHiddenAdvancedMode(enabled: Boolean) = synchronized(writeLock) {
        prefs.edit().putBoolean("hidden_advanced_mode", enabled).commit()
        _settings.value = _settings.value.copy(hiddenAdvancedMode = enabled)
    }

    /** Clear a removed legacy source so the next startup asks the user to choose again. */
    fun clearChosenSource() = synchronized(writeLock) {
        prefs.edit()
            .putString("active_source_id", "")
            .putBoolean("source_chosen", false)
            .commit()
        _settings.value = _settings.value.copy(activeSourceId = "", sourceChosen = false)
    }

    companion object {
        private const val KEY_CLIENT_ID = "client_id"
    }
}