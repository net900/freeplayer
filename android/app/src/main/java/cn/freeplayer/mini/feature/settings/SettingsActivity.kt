package cn.freeplayer.mini.feature.settings

import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.net.NetworkState
import cn.freeplayer.mini.core.storage.AppSettings
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.feature.player.PlayerOptionSheet
import coil.Coil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A short index; detail controls are only created for the requested page. */
class SettingsActivity : BaseActivity() {
    private enum class Page(val title: Int) {
        INDEX(R.string.st_title),
        PLAYER(R.string.preferences_player),
        AUTOMATION(R.string.preferences_automation),
        APPEARANCE(R.string.preferences_appearance),
        BROWSING(R.string.preferences_browsing),
        STORAGE(R.string.preferences_storage),
    }

    private val page by lazy {
        Page.entries.firstOrNull { it.name == intent.getStringExtra("settings_page") } ?: Page.INDEX
    }

    private fun open(page: Page) {
        startActivity(Intent(this, SettingsActivity::class.java).putExtra("settings_page", page.name))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extendBrowseBackground()
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(PageTopBar(this, getString(page.title)).apply {
            // The column handles the cutout for all its children, including the title.
            setOnApplyWindowInsetsListener(null)
        })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val body = Ui.column(this)
        val wide = resources.configuration.screenWidthDp >= if (isTv) 720 else 840
        val edge = dp(if (isTv) 48 else 20)
        val inset = if (page == Page.INDEX && wide) edge else maxOf(edge, dp((resources.configuration.screenWidthDp - 640) / 2))
        body.setPadding(inset, 0, inset, dp(32))
        when (page) {
            Page.INDEX -> buildIndex(body, wide)
            Page.PLAYER -> buildPlayer(body)
            Page.AUTOMATION -> buildAutomation(body)
            Page.APPEARANCE -> buildAppearance(body)
            Page.BROWSING -> buildBrowsing(body)
            Page.STORAGE -> buildStorage(body)
        }
        scroll.addView(
            body,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            column,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        root.insetSettingsContent(column, body)
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun group() = SettingsSection(this, "").apply { setPadding(0, 0, 0, 0) }

    private fun buildIndex(body: LinearLayout, wide: Boolean) {
        val settings = container.settings.settings.value
        val quick = group().apply {
            background = Ui.rounded(context, Tokens.palette(context).surface, 16f)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        val destinations = group()
        if (wide) {
            val columns = Ui.row(this, android.view.Gravity.TOP)
            columns.addView(quick, Ui.lp(0, weight = 1f))
            columns.addView(destinations, Ui.lp(0, weight = 1f).apply { leftMargin = dp(56) })
            body.addView(columns, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            body.addView(quick)
            body.addView(destinations, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(18) })
        }
        val autoNext = SettingSwitchRow(this, getString(R.string.st_auto_next), checked = settings.autoNext) { checked ->
            container.settings.update { it.copy(autoNext = checked) }
        }
        quick.addRow(autoNext)
        val clean = if (!isTv) SettingSwitchRow(this, getString(R.string.st_feed_auto_clean), checked = settings.feedAutoClean) { checked ->
            container.settings.update { it.copy(feedAutoClean = checked) }
        } else null
        val progress = if (!isTv) SettingSwitchRow(this, getString(R.string.st_feed_clean_progress), checked = settings.feedCleanProgress) { checked ->
            container.settings.update { it.copy(feedCleanProgress = checked) }
        } else null
        clean?.let(quick::addRow)
        progress?.let {
            it.visibility = if (settings.feedAutoClean) View.VISIBLE else View.GONE
            it.setPadding(dp(16), it.paddingTop, 0, it.paddingBottom)
            quick.addRow(it)
        }
        fun dataSaver(value: AppSettings) = value.dataSaver || (!value.dataSaverUserSet && !NetworkState.isUnmetered(this))
        val saver = SettingSwitchRow(this, getString(R.string.st_data_saver), getString(R.string.preferences_data_hint), dataSaver(settings)) {
            container.settings.setDataSaver(it)
        }
        quick.addRow(saver)
        fun destination(target: Page) {
            destinations.addRow(SettingActionRow(this, getString(target.title)) { open(target) })
        }
        destination(Page.PLAYER)
        destination(Page.AUTOMATION)
        val danmaku = Ui.column(this)
        destinations.addRow(danmaku)
        destination(Page.APPEARANCE)
        destination(Page.BROWSING)
        val source = SettingActionRow(this, getString(R.string.st_section_sources)) { Router.openSources(this) }
        destinations.addRow(source)
        destination(Page.STORAGE)
        destinations.addRow(SettingActionRow(this, getString(R.string.preferences_updates)) { Router.openUpdate(this) })
        destinations.addRow(SettingActionRow(this, getString(R.string.feedback_title)) { Router.openFeedback(this) })
        val aboutRow = SettingActionRow(
            this,
            getString(R.string.st_section_about),
            trailing = BuildConfig.VERSION_NAME,
        ) {
            Router.openAbout(this)
        }
        destinations.addRow(aboutRow)
        val hiddenModeHost = Ui.column(this)
        destinations.addRow(hiddenModeHost)
        var hiddenModeRow: SettingSwitchRow? = null
        fun removeHiddenModeRow(animate: Boolean) {
            val row = hiddenModeRow ?: return
            hiddenModeRow = null
            val hadFocus = row.hasFocus()
            row.animate().cancel()
            val remove = {
                (row.parent as? ViewGroup)?.removeView(row)
                if (hadFocus && aboutRow.parent != null) aboutRow.requestFocus()
            }
            if (animate && Ui.motionEnabled(this)) {
                row.animate().alpha(0f).translationY(-Ui.dp(this, 6).toFloat())
                    .setDuration(Tokens.motionMicroMs).setInterpolator(Ui.easeInterpolator())
                    .withEndAction(remove).start()
            } else {
                remove()
            }
        }
        fun bindHiddenMode(enabled: Boolean, animate: Boolean = false) {
            if (!enabled) {
                removeHiddenModeRow(animate)
                return
            }
            hiddenModeRow?.let {
                it.setChecked(true)
                return
            }
            val row = SettingSwitchRow(
                this,
                getString(R.string.st_hidden_mode),
                getString(R.string.st_hidden_mode_summary),
                checked = true,
            ) { checked ->
                if (!checked) {
                    container.settings.setHiddenAdvancedMode(false)
                    lifecycleScope.launch { container.sources.syncAdultVisibility() }
                }
            }
            hiddenModeRow = row
            hiddenModeHost.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (animate && Ui.motionEnabled(this)) {
                row.alpha = 0f
                row.translationY = -Ui.dp(this, 6).toFloat()
                row.animate().alpha(1f).translationY(0f).setDuration(Tokens.motionQuickMs)
                    .setInterpolator(Ui.easeInterpolator()).start()
            }
        }
        var hiddenModeSeen = settings.hiddenAdvancedMode
        bindHiddenMode(settings.hiddenAdvancedMode, animate = false)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The storage page can reset all preferences while the index is stopped.
                launch {
                    container.settings.settings.collect { value ->
                        autoNext.setChecked(value.autoNext)
                        clean?.setChecked(value.feedAutoClean)
                        progress?.setChecked(value.feedCleanProgress)
                        progress?.visibility = if (value.feedAutoClean) View.VISIBLE else View.GONE
                        saver.setChecked(dataSaver(value))
                        if (value.hiddenAdvancedMode != hiddenModeSeen) {
                            hiddenModeSeen = value.hiddenAdvancedMode
                            bindHiddenMode(value.hiddenAdvancedMode, animate = true)
                        } else {
                            bindHiddenMode(value.hiddenAdvancedMode, animate = false)
                        }
                    }
                }
                launch { container.sources.activeRecord.collect { source.setSummary(it?.name.orEmpty()) } }
                launch {
                    container.sources.active.collect { active ->
                        if (active?.supports(Cap.DANMAKU) == true) {
                            if (danmaku.childCount == 0) {
                                danmaku.addView(SettingActionRow(this@SettingsActivity, getString(R.string.st_section_danmaku)) {
                                    Router.openDanmakuSettings(this@SettingsActivity)
                                })
                            }
                        } else danmaku.removeAllViews()
                    }
                }
            }
        }
    }

    private fun buildAppearance(content: LinearLayout) {
        val settings = container.settings.settings.value
        val appearance = group()
        val themeModes = listOf("dark", "light", "system")
        val themeLabels = listOf(
            getString(R.string.st_theme_dark),
            getString(R.string.st_theme_light),
            getString(R.string.st_theme_system),
        )
        appearance.addRow(
            SettingChoiceRow(
                this,
                getString(R.string.st_theme),
                themeLabels,
                themeModes.indexOf(settings.themeMode).coerceAtLeast(0),
                onSelect = { index ->
                    val mode = themeModes[index]
                    if (container.settings.settings.value.themeMode != mode) {
                        container.settings.update { it.copy(themeMode = mode) }
                        recreate()
                    }
                },
            ),
        )
        appearance.addRow(
            SettingSliderRow(
                this,
                getString(R.string.st_font_scale),
                85,
                135,
                1,
                settings.fontScale,
                formatter = { value -> getString(R.string.st_font_value, value) },
                onChanged = { value -> container.settings.update { it.copy(fontScale = value) } },
                summary = getString(R.string.st_font_apply_hint),
            ),
        )
        appearance.addRow(
            SettingInfoRow(
                this,
                getString(R.string.st_font_family),
                getString(R.string.st_font_family_value),
            ),
        )
        val applyWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@SettingsActivity, 4), 0, Ui.dp(this@SettingsActivity, 14))
        }
        val applyButton = FpButton(this, getString(R.string.st_font_apply), ButtonStyle.SECONDARY).apply {
            minimumHeight = Ui.dp(this@SettingsActivity, 48)
            setOnClickListener { recreate() }
        }
        applyWrap.addView(applyButton, Ui.lp())
        appearance.addRow(applyWrap)
        content.addView(appearance)
    }

    private fun buildBrowsing(content: LinearLayout) {
        val settings = container.settings.settings.value
        val group = group()
        val modes = listOf("source", "pages", "load_more")
        val labels = listOf(
            getString(R.string.st_paging_source),
            getString(R.string.st_paging_pages),
            getString(R.string.st_paging_lazy),
        )
        group.addRow(
            SettingChoiceRow(
                this,
                getString(R.string.st_paging_mode),
                labels,
                modes.indexOf(settings.v2Paging).coerceAtLeast(0),
                onSelect = { index ->
                    container.settings.update { it.copy(v2Paging = modes[index]) }
                },
                summary = getString(R.string.st_paging_summary),
            ),
        )
        content.addView(group)
    }

    private fun buildPlayer(content: LinearLayout) {
        val settings = container.settings.settings.value
        val playback = group()
        val currentQuality = settings.defaultQuality.toIntOrNull()?.takeIf { it > 0 }?.toString() ?: "auto"
        val qualities = listOf("auto") + (listOf(1080, 720, 480) + listOfNotNull(currentQuality.toIntOrNull()))
            .distinct().sortedDescending().map(Int::toString)
        val qualityLabels = qualities.map { value ->
            when (value) {
                "auto" -> getString(R.string.st_quality_auto)
                "1080" -> getString(R.string.st_quality_1080)
                "720" -> getString(R.string.st_quality_720)
                "480" -> getString(R.string.st_quality_480)
                else -> getString(R.string.player_sheet_resolution, value.toInt())
            }
        }
        playback.addRow(
            SettingChoiceRow(
                this,
                getString(R.string.st_quality),
                qualityLabels,
                qualities.indexOf(currentQuality).coerceAtLeast(0),
                onSelect = { index ->
                    container.settings.update { it.copy(defaultQuality = qualities[index]) }
                },
            ),
        )
        val speeds = (listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f, 4f, 5f) + settings.defaultSpeed)
            .distinct().sorted()
        playback.addRow(
            SettingSliderRow(
                this,
                getString(R.string.st_speed),
                0,
                speeds.lastIndex,
                1,
                speeds.indexOf(settings.defaultSpeed),
                formatter = { index -> getString(R.string.st_speed_value, speeds[index].toString().removeSuffix(".0")) },
                onChanged = { index -> container.settings.update { it.copy(defaultSpeed = speeds[index]) } },
            ),
        )
        playback.addRow(
            SettingSwitchRow(
                this,
                getString(R.string.st_background_play),
                getString(R.string.st_background_play_desc),
                settings.backgroundPlay,
            ) { checked ->
                container.settings.update { it.copy(backgroundPlay = checked) }
                if (checked && Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 902)
                }
            },
        )
        val pipSupported = Build.VERSION.SDK_INT >= 26 &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        if (pipSupported) {
            playback.addRow(
                SettingSwitchRow(
                    this,
                    getString(R.string.st_auto_pip),
                    getString(R.string.st_auto_pip_desc),
                    settings.autoPip,
                ) { checked -> container.settings.update { it.copy(autoPip = checked) } },
            )
        }
        val aspectValues = listOf("fit", "zoom", "fill")
        playback.addRow(
            SettingChoiceRow(
                this,
                getString(R.string.st_aspect),
                listOf(
                    getString(R.string.st_aspect_fit),
                    getString(R.string.st_aspect_zoom),
                    getString(R.string.st_aspect_fill),
                ),
                aspectValues.indexOf(settings.playerAspect).coerceAtLeast(0),
                { index ->
                    container.settings.update { it.copy(playerAspect = aspectValues[index]) }
                },
                summary = getString(R.string.st_aspect_desc),
            ),
        )
        val seekValues = listOf(5, 10, 30)
        playback.addRow(
            SettingChoiceRow(
                this,
                getString(R.string.st_seek_step),
                listOf(
                    getString(R.string.st_seek_step_5),
                    getString(R.string.st_seek_step_10),
                    getString(R.string.st_seek_step_30),
                ),
                seekValues.indexOf(settings.seekStepSec).takeIf { it >= 0 } ?: 1,
                { index ->
                    container.settings.update { it.copy(seekStepSec = seekValues[index]) }
                },
            ),
        )
        content.addView(playback)
    }

    private fun sleepSummary(): String {
        val minutes = container.sleepTimer.remainingMinutes()
        return if (minutes != null) {
            getString(R.string.player_sleep_remaining, minutes)
        } else {
            getString(R.string.player_sleep_desc)
        }
    }

    private fun showSleepTimerSheet(onChanged: () -> Unit = {}) {
        val values = listOf(0, 15, 30, 45, 60, 90, 120)
        val labels = listOf(getString(R.string.player_sleep_off)) +
            values.drop(1).map { getString(R.string.player_sleep_minutes, it) }
        val current = container.sleepTimer.state.value.minutes
        PlayerOptionSheet(this, isTv).choices(
            getString(R.string.player_sleep),
            labels,
            values.indexOfFirst { it == current }.coerceAtLeast(0),
        ) { index ->
            val minutes = values[index]
            if (minutes == 0) {
                container.sleepTimer.cancel()
                FpToast.show(this, getString(R.string.player_sleep_cancelled))
            } else {
                container.sleepTimer.start(minutes)
                FpToast.show(this, getString(R.string.player_sleep_minutes, minutes))
            }
            onChanged()
        }
    }

    private fun buildAutomation(content: LinearLayout) {
        val settings = container.settings.settings.value
        val playback = group()
        var sleepRow: SettingActionRow? = null
        sleepRow = SettingActionRow(
            this,
            getString(R.string.player_sleep),
            sleepSummary(),
        ) {
            showSleepTimerSheet { sleepRow?.setSummary(sleepSummary()) }
        }
        playback.addRow(sleepRow!!)
        playback.addRow(
            SettingSwitchRow(
                this,
                getString(R.string.st_skip_intro_outro),
                getString(R.string.st_skip_intro_outro_desc),
                settings.skipIntroOutro,
            ) { checked ->
                container.settings.update { it.copy(skipIntroOutro = checked) }
            },
        )
        playback.addRow(
            SettingSliderRow(
                this,
                getString(R.string.st_skip_intro),
                0,
                300,
                5,
                settings.skipIntroSec.coerceIn(0, 300),
                formatter = { value -> getString(R.string.st_skip_seconds, value) },
                onChanged = { value ->
                    container.settings.update { it.copy(skipIntroSec = value) }
                },
                summary = getString(R.string.st_skip_intro_desc),
            ),
        )
        playback.addRow(
            SettingSliderRow(
                this,
                getString(R.string.st_skip_outro),
                0,
                300,
                5,
                settings.skipOutroSec.coerceIn(0, 300),
                formatter = { value -> getString(R.string.st_skip_seconds, value) },
                onChanged = { value ->
                    container.settings.update { it.copy(skipOutroSec = value) }
                },
                summary = getString(R.string.st_skip_outro_desc),
            ),
        )
        playback.addRow(
            SettingSwitchRow(
                this,
                getString(R.string.st_preload),
                getString(R.string.st_preload_desc),
                settings.preload,
            ) { checked -> container.settings.update { it.copy(preload = checked) } },
        )
        playback.addRow(
            SettingSwitchRow(
                this,
                getString(R.string.st_wifi_only),
                getString(R.string.st_wifi_only_desc),
                settings.wifiOnlyPreload,
            ) { checked -> container.settings.update { it.copy(wifiOnlyPreload = checked) } },
        )
        content.addView(playback)
    }

    private fun buildStorage(content: LinearLayout) {
        val palette = Tokens.palette(this)
        val cache = group()
        cache.addRow(
            SettingInfoRow(
                this,
                getString(R.string.st_cache_mode),
                getString(R.string.st_cache_mode_value),
            ),
        )
        cache.addRow(
            SettingInfoRow(
                this,
                getString(R.string.st_cache_why),
                getString(R.string.st_cache_why_value),
            ),
        )
        cache.addRow(SettingInfoRow(this, getString(R.string.st_mode), if (isTv) getString(R.string.st_mode_tv) else getString(R.string.st_mode_phone)))
        val modeDescWrap = LinearLayout(this).apply {
            setPadding(0, 0, 0, Ui.dp(this@SettingsActivity, 14))
        }
        modeDescWrap.addView(Ui.text(this, getString(R.string.st_mode_desc), if (isTv) 14f else 12f, palette.textDim, maxLines = 2))
        cache.addRow(modeDescWrap)
        // ------------------------------------------------------------------ data
        val data = group()
        val dataWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@SettingsActivity, 12), 0, Ui.dp(this@SettingsActivity, 14))
        }
        dataWrap.addView(
            Ui.text(this, getString(R.string.st_clear_data_confirm), if (isTv) 15f else 13f, Tokens.palette(this).textDim, maxLines = 3),
        )
        val clearData = FpButton(this, getString(R.string.st_clear_data), ButtonStyle.DANGER).apply {
            minimumHeight = Ui.dp(this@SettingsActivity, 48)
            setOnClickListener { confirmClearData() }
        }
        dataWrap.addView(clearData, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@SettingsActivity, 10)
        })
        data.addRow(dataWrap)
        content.addView(cache)
        content.addView(data)
    }

    private fun confirmClearData() {
        FpDialog.confirm(
            this,
            getString(R.string.st_clear_data),
            getString(R.string.st_clear_data_confirm),
            getString(R.string.action_confirm),
            danger = true,
        ) {
            lifecycleScope.launch {
                val records = container.sources.sources.value
                val active = container.sources.active.value
                if (active != null && active.supports(Cap.AUTH)) {
                    runCatching { active.logout() }
                }
                runCatching { container.downloads.removeAll() }
                withContext(Dispatchers.IO) {
                    runCatching { container.library.clearAll() }
                    runCatching { container.offlineCache.clear() }
                    runCatching { container.decoder.clear() }
                    runCatching { container.clearV2Session() }
                    records.forEach { record ->
                        runCatching { container.sourceStore.updateCredential(record.id, "") }
                    }
                }
                val images = Coil.imageLoader(this@SettingsActivity)
                images.memoryCache?.clear()
                runCatching { images.diskCache?.clear() }
                container.sources.onLoggedOut()
                runCatching { container.sources.refreshList() }
                container.settings.update {
                    // Installed sources + activeSourceId are kept; keep the
                    // explicit-choice flag consistent so the next launch does
                    // not unexpectedly fall back to the source picker.
                    AppSettings(
                        clientId = it.clientId,
                        activeSourceId = it.activeSourceId,
                        sourceChosen = it.sourceChosen && it.activeSourceId.isNotBlank(),
                        hiddenAdvancedMode = it.hiddenAdvancedMode,
                    )
                }
                FpToast.show(this@SettingsActivity, getString(R.string.st_data_cleared))
                recreate()
            }
        }
    }
}
