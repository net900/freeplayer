package cn.freeplayer.mini.feature.settings

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.source.GatewayState
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.core.update.UpdateInfo
import cn.freeplayer.mini.core.update.UpdateState
import kotlinx.coroutines.launch

/**
 * APK update check/download/verify/install plus the Hongguo gateway core
 * installer. Network work always runs on IO inside the core updater; this
 * activity only renders state flows.
 */
class UpdateActivity : BaseActivity() {

    private lateinit var appStatus: TextView
    private lateinit var appChangelogTitle: TextView
    private lateinit var appChangelog: TextView
    private lateinit var appSize: TextView
    private lateinit var appProgress: ProgressBar
    private lateinit var appButton: FpButton
    private lateinit var gatewayStatus: TextView
    private lateinit var gatewayProgress: ProgressBar
    private lateinit var gatewayButton: FpButton

    private var lastInfo: UpdateInfo? = null
    private var gatewayBusy = false
    private var updateBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extendBrowseBackground()
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(PageTopBar(this, getString(R.string.st_update_title)).apply {
            setOnApplyWindowInsetsListener(null)
        })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@UpdateActivity, 28))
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
        observe()
        val autoDownload = intent.getBooleanExtra(EXTRA_AUTO_DOWNLOAD, false)
        lifecycleScope.launch {
            val state = container.updater.check()
            if (autoDownload && state is UpdateState.Available) {
                launchUpdateDownload(state.info)
            }
        }
    }

    private fun buildContent(content: LinearLayout) {
        val palette = Tokens.palette(this)
        val isTv = Tokens.isTv(this)

        // ------------------------------------------------------------- app update
        val app = SettingsSection(this, getString(R.string.st_update_section_app))
        val appWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@UpdateActivity, 12), 0, Ui.dp(this@UpdateActivity, 14))
        }
        val version = Ui.row(this)
        val icon = FpIconView(this).apply { setIcon(FpIcons.update, if (isTv) 30 else 24, palette.accent) }
        version.addView(icon, Ui.lp(dp(32), dp(32)).apply { rightMargin = dp(8) })
        version.addView(Ui.display(this, getString(R.string.st_update_current, BuildConfig.VERSION_NAME),
            if (isTv) 22f else 18f), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        appWrap.addView(version, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { bottomMargin = dp(8) })
        appStatus = Ui.text(this, getString(R.string.st_update_idle), if (isTv) 16f else 14f, palette.text, maxLines = 4)
        appStatus.setLineSpacing(Ui.dp(this, 2).toFloat(), 1.15f)
        appWrap.addView(appStatus)
        appSize = Ui.text(this, "", if (isTv) 14f else 12f, palette.textFaint, maxLines = 1)
        appSize.visibility = View.GONE
        appWrap.addView(appSize, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@UpdateActivity, 4)
        })
        appChangelogTitle = Ui.text(this, getString(R.string.st_update_changelog), if (isTv) 16f else 13f, palette.textDim, bold = true)
        appChangelogTitle.visibility = View.GONE
        appWrap.addView(appChangelogTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@UpdateActivity, 12)
        })
        appChangelog = Ui.text(this, "", if (isTv) 15f else 13f, palette.textDim)
        appChangelog.setLineSpacing(Ui.dp(this, 2).toFloat(), 1.15f)
        appChangelog.visibility = View.GONE
        appWrap.addView(appChangelog, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@UpdateActivity, 6)
        })
        appProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.surface3)
        }
        appWrap.addView(appProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 4)).apply {
            topMargin = Ui.dp(this@UpdateActivity, 12)
        })
        appButton = FpButton(this, getString(R.string.st_update_retry), ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(this@UpdateActivity, 46)
            setOnClickListener { onUpdateAction() }
        }
        appWrap.addView(appButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@UpdateActivity, 14)
        })
        app.addRow(appWrap)
        content.addView(app)

        // ----------------------------------------------------------- gateway core
        val gateway = SettingsSection(this, getString(R.string.st_update_section_gateway))
        val gatewayWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@UpdateActivity, 12), 0, Ui.dp(this@UpdateActivity, 14))
        }
        gatewayStatus = Ui.text(this, getString(R.string.st_gateway_idle), if (isTv) 16f else 14f, palette.textDim, maxLines = 4)
        gatewayStatus.setLineSpacing(Ui.dp(this, 2).toFloat(), 1.15f)
        gatewayWrap.addView(gatewayStatus)
        gatewayProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.surface3)
        }
        gatewayWrap.addView(gatewayProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 4)).apply {
            topMargin = Ui.dp(this@UpdateActivity, 10)
        })
        gatewayButton = FpButton(this, getString(R.string.st_gateway_install), ButtonStyle.SECONDARY).apply {
            minimumHeight = Ui.dp(this@UpdateActivity, 44)
            setOnClickListener { runGatewayAction() }
        }
        gatewayWrap.addView(gatewayButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@UpdateActivity, 12)
        })
        gateway.addRow(gatewayWrap)
        content.addView(gateway)

        content.addView(View(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 12)))
    }

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { container.updater.state.collect { renderUpdate(it) } }
                launch { container.sources.gatewayState.collect { renderGateway(it) } }
            }
        }
    }

    private fun renderUpdate(state: UpdateState) {
        if (!::appStatus.isInitialized) return
        val palette = Tokens.palette(this)
        appChangelogTitle.visibility = View.GONE
        appChangelog.visibility = View.GONE
        appSize.visibility = View.GONE
        appStatus.setTextColor(palette.text)
        when (state) {
            is UpdateState.Idle -> {
                appStatus.text = getString(R.string.st_update_idle)
                appProgress.visibility = View.GONE
                appButton.setLabel(getString(R.string.st_update_retry))
                appButton.setFpStyle(ButtonStyle.PRIMARY)
                appButton.setLoading(updateBusy)
                appButton.visibility = View.VISIBLE
            }
            is UpdateState.Checking -> {
                appStatus.text = getString(R.string.st_update_checking)
                appProgress.visibility = View.VISIBLE
                appProgress.isIndeterminate = true
                appButton.setLabel(getString(R.string.st_update_checking))
                appButton.setLoading(true)
            }
            is UpdateState.UpToDate -> {
                appStatus.text = getString(R.string.st_update_uptodate)
                appProgress.visibility = View.GONE
                appButton.setLabel(getString(R.string.st_update_retry))
                appButton.setFpStyle(ButtonStyle.SECONDARY)
                appButton.setLoading(updateBusy)
                appButton.visibility = View.VISIBLE
            }
            is UpdateState.Available -> {
                lastInfo = state.info
                appStatus.text = getString(R.string.st_update_available, state.info.version)
                if (state.info.size > 0) {
                    appSize.text = getString(R.string.st_update_size, SettingsWidgets.formatSize(this, state.info.size))
                    appSize.visibility = View.VISIBLE
                }
                appChangelogTitle.visibility = View.VISIBLE
                appChangelog.text = state.info.changelog.ifBlank { getString(R.string.st_update_changelog_empty) }
                appChangelog.visibility = View.VISIBLE
                if (state.info.force) {
                    appStatus.append("\n" + getString(R.string.st_update_force))
                }
                appProgress.visibility = View.GONE
                appButton.setLabel(getString(R.string.st_update_download))
                appButton.setFpStyle(ButtonStyle.PRIMARY)
                appButton.setLoading(updateBusy)
                appButton.visibility = View.VISIBLE
            }
            is UpdateState.Downloading -> {
                val pct = if (state.total > 0) ((state.received * 100) / state.total).toInt() else 0
                appStatus.text = getString(R.string.st_update_downloading, pct)
                appProgress.visibility = View.VISIBLE
                appProgress.isIndeterminate = state.total <= 0
                if (state.total > 0) appProgress.progress = (pct * 10).coerceIn(0, 1000)
                appButton.setLabel(getString(R.string.st_update_downloading, pct))
                appButton.setLoading(true)
            }
            is UpdateState.Ready -> {
                appStatus.text = getString(R.string.st_update_ready)
                appStatus.setTextColor(palette.green)
                appProgress.visibility = View.GONE
                appButton.setLabel(getString(R.string.st_update_install))
                appButton.setFpStyle(ButtonStyle.PRIMARY)
                appButton.setLoading(updateBusy)
                appButton.visibility = View.VISIBLE
            }
            is UpdateState.Failed -> {
                appStatus.text = getString(R.string.st_update_failed, state.message)
                appStatus.setTextColor(palette.danger)
                appProgress.visibility = View.GONE
                appButton.setLabel(getString(R.string.st_update_retry))
                appButton.setFpStyle(ButtonStyle.SECONDARY)
                appButton.setLoading(updateBusy)
                appButton.visibility = View.VISIBLE
            }
        }
    }

    private fun launchUpdateDownload(info: UpdateInfo) {
        if (updateBusy) return
        updateBusy = true
        if (::appButton.isInitialized) appButton.setLoading(true)
        lifecycleScope.launch {
            val result = container.updater.download(info)
            updateBusy = false
            renderUpdate(container.updater.state.value)
            if (result is UpdateState.Ready) {
                if (container.updater.install(result.file)) {
                    // The verified APK installer takes over; the package
                    // replacement receiver opens the new build automatically.
                    finishAffinity()
                } else {
                    FpToast.show(this@UpdateActivity, getString(R.string.st_update_install_failed))
                }
            }
        }
    }

    private fun onUpdateAction() {
        if (updateBusy) return
        when (val state = container.updater.state.value) {
            is UpdateState.Available -> launchUpdateDownload(state.info)
            is UpdateState.Ready -> {
                if (!container.updater.install(state.file)) {
                    FpToast.show(this, getString(R.string.st_update_install_failed))
                }
            }
            is UpdateState.Failed -> {
                val info = lastInfo
                updateBusy = true
                appButton.setLoading(true)
                lifecycleScope.launch {
                    if (info != null) {
                        container.updater.download(info)
                    } else {
                        container.updater.check()
                    }
                    updateBusy = false
                    renderUpdate(container.updater.state.value)
                }
            }
            else -> {
                updateBusy = true
                appButton.setLoading(true)
                lifecycleScope.launch {
                    container.updater.check()
                    updateBusy = false
                    renderUpdate(container.updater.state.value)
                }
            }
        }
    }

    companion object {
        const val EXTRA_AUTO_DOWNLOAD = "auto_update_download"
    }

    private fun runGatewayAction() {
        if (gatewayBusy) return
        gatewayBusy = true
        gatewayButton.setLoading(true)
        lifecycleScope.launch {
            if (container.gateway.checkForUpdate()) {
                FpToast.show(this@UpdateActivity, getString(R.string.src_check_started))
            } else {
                Router.openSources(this@UpdateActivity)
            }
            gatewayBusy = false
            renderGateway(container.sources.gatewayState.value)
        }
    }

    private fun renderGateway(state: GatewayState) {
        if (!::gatewayStatus.isInitialized) return
        val palette = Tokens.palette(this)
        if (!container.gateway.isSupported()) {
            gatewayStatus.text = getString(R.string.st_gateway_unsupported)
            gatewayStatus.setTextColor(palette.textDim)
            gatewayProgress.visibility = View.GONE
            gatewayButton.visibility = View.GONE
            return
        }
        gatewayButton.visibility = View.VISIBLE
        gatewayStatus.setTextColor(palette.textDim)
        val version = container.gateway.currentVersion()
        when (state) {
            is GatewayState.Idle -> {
                gatewayStatus.text = buildString {
                    append(getString(R.string.st_gateway_idle))
                    if (version.isNotBlank()) append('\n').append(getString(R.string.st_gateway_version, version))
                }
                gatewayProgress.visibility = View.GONE
                gatewayButton.setLabel(getString(R.string.src_gateway_manage))
                gatewayButton.setLoading(gatewayBusy)
            }
            is GatewayState.Checking -> {
                gatewayStatus.text = getString(R.string.st_gateway_checking)
                gatewayProgress.visibility = View.VISIBLE
                gatewayProgress.isIndeterminate = true
                gatewayButton.setLabel(getString(R.string.st_gateway_working))
                gatewayButton.setLoading(true)
            }
            is GatewayState.Downloading -> {
                val pct = if (state.total > 0) ((state.received * 100) / state.total).toInt() else 0
                gatewayStatus.text = getString(R.string.st_gateway_downloading, pct)
                gatewayProgress.visibility = View.VISIBLE
                gatewayProgress.isIndeterminate = state.total <= 0
                if (state.total > 0) gatewayProgress.progress = (pct * 10).coerceIn(0, 1000)
                gatewayButton.setLabel(getString(R.string.st_gateway_working))
                gatewayButton.setLoading(true)
            }
            is GatewayState.Installing -> {
                gatewayStatus.text = getString(R.string.st_gateway_installing)
                gatewayProgress.visibility = View.VISIBLE
                gatewayProgress.isIndeterminate = true
                gatewayButton.setLabel(getString(R.string.st_gateway_working))
                gatewayButton.setLoading(true)
            }
            is GatewayState.Starting -> {
                gatewayStatus.text = getString(R.string.st_gateway_starting)
                gatewayProgress.visibility = View.VISIBLE
                gatewayProgress.isIndeterminate = true
                gatewayButton.setLabel(getString(R.string.st_gateway_working))
                gatewayButton.setLoading(true)
            }
            is GatewayState.Ready -> {
                gatewayStatus.text = buildString {
                    append(getString(R.string.st_gateway_ready))
                    val shown = state.version.ifBlank { version }
                    if (shown.isNotBlank()) append('\n').append(getString(R.string.st_gateway_version, shown))
                }
                gatewayStatus.setTextColor(palette.green)
                gatewayProgress.visibility = View.GONE
                gatewayButton.setLabel(getString(R.string.st_gateway_restart))
                gatewayButton.setLoading(gatewayBusy)
            }
            is GatewayState.Failed -> {
                gatewayStatus.text = getString(R.string.st_gateway_failed, state.message)
                gatewayStatus.setTextColor(palette.danger)
                gatewayProgress.visibility = View.GONE
                gatewayButton.setLabel(getString(R.string.src_gateway_manage))
                gatewayButton.setLoading(gatewayBusy)
            }
            is GatewayState.Unsupported -> {
                gatewayStatus.text = getString(R.string.st_gateway_unsupported)
                gatewayProgress.visibility = View.GONE
                gatewayButton.visibility = View.GONE
            }
        }
    }
}