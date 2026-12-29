package cn.freeplayer.mini.feature.settings

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.CrashLogger
import cn.freeplayer.mini.core.player.PlaybackDecoderMode
import cn.freeplayer.mini.core.player.PlaybackDiagnostics
import cn.freeplayer.mini.core.player.PlaybackHealth
import cn.freeplayer.mini.core.source.HiddenModeTaps
import cn.freeplayer.mini.core.player.PlaybackSurface
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** App identity, honest description/disclaimer, project link and licenses. */
class AboutActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extendBrowseBackground()
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(PageTopBar(this, getString(R.string.st_about_title)).apply {
            setOnApplyWindowInsetsListener(null)
        })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@AboutActivity, 28))
        }
        scroll.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        buildContent(content)
        root.insetSettingsContent(column, content)
        root.requestApplyInsets()
    }

    private fun buildContent(content: LinearLayout) {
        val palette = Tokens.palette(this)
        val isTv = Tokens.isTv(this)
        val hpad = if (isTv) 48 else 16

        // ----------------------------------------------------------------- header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val icon = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.app_name)
        }
        header.addView(icon, LinearLayout.LayoutParams(Ui.dp(this@AboutActivity, if (isTv) 76 else 64), Ui.dp(this@AboutActivity, if (isTv) 76 else 64)).apply {
            rightMargin = Ui.dp(this@AboutActivity, 16)
        })
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(Ui.display(this, getString(R.string.app_name), if (isTv) 23f else 20f, palette.text, maxLines = 2))
        val versionView = HiddenUnlockView(
            this,
            versionText = getString(
                R.string.st_about_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
            ),
            isTv = isTv,
            onEvent = { event ->
                when (event) {
                    HiddenModeTaps.Event.Hint ->
                        FpToast.show(this@AboutActivity, getString(R.string.st_hidden_mode_hint))
                    HiddenModeTaps.Event.Enabled -> {
                        container.settings.setHiddenAdvancedMode(true)
                        lifecycleScope.launch { container.sources.syncAdultVisibility() }
                        FpToast.show(this@AboutActivity, getString(R.string.st_hidden_mode_on))
                    }
                    HiddenModeTaps.Event.None -> Unit
                }
            },
        )
        versionView.bind(container.settings.settings.value.hiddenAdvancedMode)
        names.addView(
            versionView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@AboutActivity, 4)
            },
        )
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.settings.settings.collect { value ->
                    versionView.bind(value.hiddenAdvancedMode)
                }
            }
        }
        header.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@AboutActivity, hpad)
            rightMargin = Ui.dp(this@AboutActivity, hpad)
            topMargin = Ui.dp(this@AboutActivity, 14)
        })

        // ------------------------------------------------------------------ intro
        val intro = SettingsSection(this, getString(R.string.st_about_section_intro))
        intro.addRow(wrapText(getString(R.string.st_about_desc)))
        content.addView(intro)

        // ------------------------------------------------------------- disclaimer
        val disclaimer = SettingsSection(this, getString(R.string.st_about_section_disclaimer))
        disclaimer.addRow(wrapText(getString(R.string.st_about_disclaimer)))

        // ------------------------------------------------------------------ diagnostics
        val diagnostics = SettingsSection(this, getString(R.string.st_about_section_diagnostics))
        diagnostics.addRow(
            SettingActionRow(
                this,
                getString(R.string.playback_diagnostics_title),
                getString(R.string.playback_diagnostics_summary),
            ) { showPlaybackDiagnostics() },
        )
        diagnostics.addRow(
            SettingActionRow(
                this,
                getString(R.string.browse_view_log),
                getString(R.string.st_about_crash_log_desc),
            ) {
                lifecycleScope.launch {
                    val log = withContext(Dispatchers.IO) { CrashLogger.read(this@AboutActivity) }
                    if (log.isBlank()) {
                        FpToast.show(this@AboutActivity, getString(R.string.st_about_crash_empty))
                    } else {
                        val sheet = FpSheet(this@AboutActivity, getString(R.string.st_about_crash_header))
                        sheet.setBodyScrollable(wrapText(log).apply { setPadding(dp(20), 0, dp(20), dp(20)) })
                        sheet.show()
                    }
                }
            },
        )
        diagnostics.addRow(
            SettingActionRow(
                this,
                getString(R.string.st_about_crash_clear),
                getString(R.string.browse_clear_log_desc),
            ) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { CrashLogger.clear(this@AboutActivity) }
                    FpToast.show(this@AboutActivity, getString(R.string.st_about_crash_cleared))
                }
            },
        )

        // ------------------------------------------------------------------ links
        val links = SettingsSection(this, getString(R.string.st_about_section_links))
        links.addRow(
            SettingActionRow(
                this,
                getString(R.string.st_about_project),
                getString(R.string.st_about_project_desc),
            ) { Router.openUrl(this, BuildConfig.PROJECT_URL) },
        )
        links.addRow(
            SettingActionRow(
                this,
                getString(R.string.st_about_update),
                getString(R.string.st_about_update_desc, BuildConfig.VERSION_NAME),
            ) { Router.openUpdate(this) },
        )
        links.addRow(
            SettingActionRow(
                this,
                getString(R.string.st_about_license),
                getString(R.string.st_about_license_desc),
            ) { showLicenses() },
        )
        content.addView(links)
        content.addView(diagnostics)
        content.addView(disclaimer)

        val footer = Ui.text(
            this,
            getString(R.string.st_about_footer),
            if (isTv) 14f else 12f,
            palette.textFaint,
            maxLines = 2,
        )
        footer.gravity = Gravity.CENTER
        content.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@AboutActivity, hpad)
            rightMargin = Ui.dp(this@AboutActivity, hpad)
            topMargin = Ui.dp(this@AboutActivity, 22)
        })
        content.addView(View(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 12)))
    }

    private fun wrapText(value: String): View {
        val text = Ui.text(
            this,
            value,
            if (isTv) 16f else 14f,
            Tokens.palette(this).textDim,
        )
        text.setLineSpacing(Ui.dp(this, 2).toFloat(), 1.18f)
        return text
    }

    private fun showPlaybackDiagnostics() {
        val sheet = FpSheet(this, getString(R.string.playback_diagnostics_title))
        val body = Ui.column(this).apply { setPadding(dp(20), 0, dp(20), dp(20)) }
        body.addView(wrapText(getString(R.string.playback_diagnostics_privacy)))
        val snapshots = PlaybackDiagnostics.snapshot()
        if (snapshots.isEmpty()) {
            body.addView(wrapText(getString(R.string.playback_diagnostics_empty)).apply {
                setPadding(0, dp(12), 0, 0)
            })
        }
        for (snapshot in snapshots) {
            val heading = when (snapshot.surface) {
                PlaybackSurface.PLAYER -> R.string.playback_diagnostics_player
                PlaybackSurface.FEED -> R.string.playback_diagnostics_feed
            }
            body.addView(Ui.text(this, getString(heading), if (isTv) 18f else 16f, bold = true).apply {
                setPadding(0, dp(16), 0, dp(4))
            })
            val lines = buildList {
                add(getString(if (snapshot.prewarmed) R.string.playback_diagnostics_warm else R.string.playback_diagnostics_cold))
                snapshot.preparedMs?.let { add(getString(R.string.playback_diagnostics_ready, it)) }
                snapshot.firstFrameMs?.let { add(getString(R.string.playback_diagnostics_frame, it)) }
                add(getString(R.string.playback_diagnostics_rebuffer, snapshot.rebufferCount, snapshot.rebufferMs))
                add(getString(R.string.playback_diagnostics_dropped, snapshot.droppedFrames))
                add(getString(R.string.playback_diagnostics_recovery, snapshot.retryCount, snapshot.fallbackCount))
                snapshot.decoderMode?.let {
                    add(getString(when (it) {
                        PlaybackDecoderMode.HARDWARE -> R.string.playback_diagnostics_hardware
                        PlaybackDecoderMode.SOFTWARE -> R.string.playback_diagnostics_software
                    }))
                }
                snapshot.codecIdentifier?.let { add(getString(R.string.playback_diagnostics_codec, it)) }
                val width = snapshot.width
                val height = snapshot.height
                if (width != null && height != null) add(getString(R.string.playback_diagnostics_resolution, width, height))
                snapshot.bufferedAheadMs?.let { add(getString(R.string.playback_diagnostics_buffered, it)) }
                snapshot.supportedChoices?.let { add(getString(R.string.playback_diagnostics_choices, it)) }
                snapshot.lastError?.let { add(getString(R.string.playback_diagnostics_error, healthLabel(it))) }
                snapshot.lastStall?.let { add(getString(R.string.playback_diagnostics_stall, healthLabel(it))) }
            }
            body.addView(wrapText(lines.joinToString("\n")))
        }
        sheet.setBodyScrollable(body)
        sheet.show()
    }

    private fun healthLabel(health: PlaybackHealth): String = getString(when (health) {
        PlaybackHealth.NETWORK -> R.string.playback_diagnostics_network_error
        PlaybackHealth.DECODER -> R.string.playback_diagnostics_decoder_error
        PlaybackHealth.OTHER -> R.string.playback_diagnostics_other_error
        PlaybackHealth.NETWORK_STALL -> R.string.playback_diagnostics_low_buffer
        PlaybackHealth.BUFFERED_STALL -> R.string.playback_diagnostics_buffered_stall
        PlaybackHealth.POSSIBLE_FREEZE -> R.string.playback_diagnostics_possible_freeze
    })

    private fun showLicenses() {
        val sheet = FpSheet(this, getString(R.string.st_about_license))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@AboutActivity, 16))
        }
        val intro = Ui.text(
            this,
            getString(R.string.st_license_intro),
            if (Tokens.isTv(this)) 15f else 13f,
            Tokens.palette(this).textDim,
        )
        intro.setLineSpacing(Ui.dp(this, 2).toFloat(), 1.15f)
        body.addView(intro, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@AboutActivity, 20)
            rightMargin = Ui.dp(this@AboutActivity, 20)
            bottomMargin = Ui.dp(this@AboutActivity, 8)
        })
        val apache = "https://www.apache.org/licenses/LICENSE-2.0"
        val mpl = "https://www.mozilla.org/en-US/MPL/2.0/"
        val entries = listOf(
            Triple(getString(R.string.st_license_material), getString(R.string.st_license_apache), apache),
            Triple(getString(R.string.st_license_media3), getString(R.string.st_license_apache), apache),
            Triple(getString(R.string.st_license_okhttp), getString(R.string.st_license_apache), apache),
            Triple(getString(R.string.st_license_coil), getString(R.string.st_license_apache), apache),
            Triple(getString(R.string.st_license_rhino), getString(R.string.st_license_mpl), mpl),
            Triple(getString(R.string.st_license_zxing), getString(R.string.st_license_apache), apache),
            Triple(getString(R.string.st_license_kotlin), getString(R.string.st_license_apache), apache),
            Triple(getString(R.string.st_license_androidx), getString(R.string.st_license_apache), apache),
        )
        entries.forEach { (name, license, url) ->
            body.addView(
                SettingActionRow(this, name, "$license · ${getString(R.string.st_license_open)}") {
                    Router.openUrl(this, url)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        sheet.setBodyScrollable(body)
        sheet.show()
    }
}