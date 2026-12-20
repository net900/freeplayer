package cn.freeplayer.mini.feature.sources

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.source.GatewayState
import cn.freeplayer.mini.core.source.RecommendedSource
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Installed source manager: switch, reload, delete, update a JS script,
 * and start the gateway. The official catalog opens only on request. Reads the registry
 * StateFlows and never mutates core state directly.
 */
class SourcesActivity : BaseActivity() {

    private lateinit var installedHost: LinearLayout
    private lateinit var officialHost: LinearLayout
    private var recommended: List<RecommendedSource> = emptyList()
    private var recommendedLoading = false
    private var recommendedError = ""
    private var recommendedSignature = ""
    private var recommendedInstallingId = ""
    private val rows = LinkedHashMap<String, SourceRow>()
    private var managing = false
    private lateinit var manage: FpButton
    private lateinit var refresh: FpButton
    private var installedSignature = "<init>"

    private var busySourceId = ""
    private var busyAction = ""
    private val pickMode: Boolean get() = intent.getBooleanExtra(Router.EXTRA_PICK_SOURCE, false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = PageTopBar(this, getString(if (pickMode) R.string.src_pick_title else R.string.src_title))
        column.addView(top)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@SourcesActivity, 28))
        }
        scroll.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        buildContent(content)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val nav = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            content.setPadding(0, 0, 0, Ui.dp(this@SourcesActivity, 28) + nav)
            insets
        }
        root.requestApplyInsets()
        observe()
        loadRecommended()
    }

    private fun hpad(): Int = maxOf(if (isTv) 48 else 20, (resources.configuration.screenWidthDp - 680) / 2)

    private fun buildContent(content: LinearLayout) {
        installedHost = Ui.column(this)
        officialHost = Ui.column(this)
        val official = Ui.column(this)
        official.addView(Ui.display(this, getString(R.string.src_official), if (isTv) 24f else 20f))
        if (pickMode) {
            official.addView(Ui.text(this, getString(R.string.src_pick_explanation), if (isTv) 16f else 14f,
                Tokens.palette(this).textDim, maxLines = 4))
            official.addView(installedHost, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        }
        official.addView(officialHost, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        official.addView(smallButton(getString(R.string.src_official_open), ButtonStyle.SECONDARY).apply {
            setOnClickListener {
                startActivity(Intent(this@SourcesActivity, AddSourceActivity::class.java)
                    .putExtra(AddSourceActivity.EXTRA_OFFICIAL, true))
            }
        }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        if (!pickMode) content.addView(installedHost, sectionLayout())
        content.addView(official, sectionLayout().apply { topMargin = dp(20) })
        val tools = ChipFlowLayout(this)
        tools.addView(FpButton(this, getString(R.string.src_add), ButtonStyle.SECONDARY, FpIcons.add).apply {
            setOnClickListener { Router.openAddSource(this@SourcesActivity) }
        })
        manage = smallButton(getString(R.string.library_edit), ButtonStyle.GHOST).apply {
            visibility = View.GONE
            setOnClickListener {
                managing = !managing
                setLabel(getString(if (managing) R.string.library_done else R.string.library_edit))
                refresh.visibility = if (managing) View.VISIBLE else View.GONE
                updateDynamic()
                if (isTv && managing) rows.values.firstOrNull()?.focusTools()
            }
        }
        if (!pickMode) tools.addView(manage)
        refresh = smallButton(getString(R.string.src_refresh), ButtonStyle.GHOST).apply {
            visibility = View.GONE
            setOnClickListener { refreshAll() }
        }
        if (!pickMode) tools.addView(refresh)
        content.addView(tools, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
            leftMargin = dp(hpad() - 12)
            rightMargin = leftMargin
            topMargin = dp(16)
        })
    }

    private fun sectionLayout() = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
        marginStart = dp(hpad())
        marginEnd = marginStart
    }

    private fun loadRecommended() {
        if (recommendedLoading) return
        recommendedLoading = true
        recommendedError = ""
        renderRecommended()
        lifecycleScope.launch {
            val result = container.sources.fetchRecommended()
            result.onSuccess {
                recommended = it
                recommendedError = ""
            }.onFailure {
                recommendedError = it.message ?: getString(R.string.state_error)
            }
            recommendedLoading = false
            renderRecommended()
        }
    }

    private fun renderRecommended() {
        val signature = buildString {
            append(recommendedLoading).append('|').append(recommendedError).append('|')
            append(recommendedInstallingId).append('|').append(busySourceId).append('|')
            recommended.forEach { append(it.id).append(':').append(it.packageUrl).append(':').append(it.name).append(';') }
        }
        if (signature == recommendedSignature) return
        recommendedSignature = signature
        officialHost.removeAllViews()
        if (recommendedLoading) {
            officialHost.addView(
                Ui.text(this, getString(R.string.src_recommended_loading), if (isTv) 16f else 14f,
                    Tokens.palette(this).textDim).apply {
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                },
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT),
            )
            return
        }
        if (recommendedError.isNotBlank()) {
            officialHost.addView(
                Ui.text(this, getString(R.string.src_recommended_failed, recommendedError),
                    if (isTv) 16f else 14f, Tokens.palette(this).danger, maxLines = 3).apply {
                    setPadding(dp(14), dp(12), dp(14), dp(8))
                },
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT),
            )
            officialHost.addView(
                smallButton(getString(R.string.src_recommended_retry), ButtonStyle.SECONDARY).apply {
                    setOnClickListener { loadRecommended() }
                },
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(14); bottomMargin = dp(8) },
            )
            return
        }
        if (recommended.isEmpty()) {
            officialHost.addView(
                Ui.text(this, getString(R.string.src_recommended_empty), if (isTv) 16f else 14f,
                    Tokens.palette(this).textDim).apply {
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                },
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT),
            )
            return
        }
        recommended.forEach { source ->
            officialHost.addView(recommendedRow(source), Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = dp(8)
            })
        }
    }

    private fun recommendedRow(source: RecommendedSource): LinearLayout {
        val palette = Tokens.palette(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.controlSurface(this@SourcesActivity, 0, colors = palette)
        }
        row.addView(
            Ui.text(this, source.name.ifBlank { source.id }, if (isTv) 19f else 16f, palette.text, bold = true, maxLines = 2),
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val meta = listOfNotNull(
            SourceUi.kindLabel(this, source.kind),
            source.packageVersion.takeIf { it.isNotBlank() }?.let { getString(R.string.src_version, it) },
        ).joinToString(" · ")
        if (meta.isNotBlank()) {
            row.addView(
                Ui.text(this, meta, if (isTv) 14f else 12f, palette.textDim, maxLines = 1),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(2) },
            )
        }
        val summary = source.summary.ifBlank { source.description }
        if (summary.isNotBlank()) {
            row.addView(
                Ui.text(this, summary, if (isTv) 15f else 13f, palette.textDim, maxLines = 3),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(4) },
            )
        }
        val identity = source.id.ifBlank { source.packageUrl.ifBlank { source.name } }
        row.addView(
            smallButton(getString(R.string.src_install_and_use), ButtonStyle.PRIMARY).apply {
                if (identity == recommendedInstallingId) setLoading(true)
                isEnabled = busySourceId.isEmpty() && recommendedInstallingId.isEmpty()
                setOnClickListener { installRecommended(source) }
            },
            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) },
        )
        return row
    }

    private fun installRecommended(source: RecommendedSource) {
        if (busySourceId.isNotEmpty() || recommendedInstallingId.isNotEmpty()) return
        recommendedInstallingId = source.id.ifBlank { source.packageUrl.ifBlank { source.name } }
        renderRecommended()
        lifecycleScope.launch {
            try {
                val record = container.sources.installRecommended(source).getOrThrow()
                container.sources.select(record.id, chosen = true)
                val status = container.sources.status.value
                val switchError = container.sources.switchError.value
                if (status is SourceStatus.Error || switchError != null) {
                    val message = (status as? SourceStatus.Error)?.message ?: switchError.orEmpty()
                    FpToast.show(this@SourcesActivity, getString(R.string.src_switch_failed, message))
                } else if (status is SourceStatus.Ready && container.sources.active.value?.record?.id == record.id) {
                    FpToast.show(this@SourcesActivity, getString(R.string.src_install_done, record.name))
                    Router.openHome(this@SourcesActivity)
                    finish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FpToast.show(
                    this@SourcesActivity,
                    getString(R.string.src_install_failed, e.message ?: getString(R.string.error_unknown)),
                )
            } finally {
                recommendedInstallingId = ""
                renderRecommended()
                updateDynamic()
            }
        }
    }

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    container.sources.sources.collect { list -> renderInstalled(list) }
                }
                launch { container.sources.active.collect { updateDynamic() } }
                launch { container.sources.activeRecord.collect { updateDynamic() } }
                launch { container.sources.account.collect { updateDynamic() } }
                launch { container.sources.status.collect { updateDynamic() } }
                launch { container.sources.gatewayState.collect { updateGatewayRows() } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            if (container.settings.settings.value.sourceChosen && pickMode &&
                container.sources.active.value != null) {
                finish()
            } else {
                updateDynamic()
            }
        }
    }

    private fun refreshAll() {
        lifecycleScope.launch {
            container.sources.refreshList()
            updateDynamic()
        }
    }

    private fun renderInstalled(list: List<SourceRecord>) {
        val signature = list.joinToString("|") {
            "${it.id}:${it.name}:${it.kind}:${it.packageVersion}:${it.jsPath}:${it.packageSha256}:" +
                "${it.enabled}:${it.builtin}:${it.credentialJson.isNotEmpty()}:${it.manifestJson.hashCode()}"
        }
        if (signature == installedSignature) {
            updateDynamic()
            return
        }
        val focusId = rows.values.firstOrNull { it.root.hasFocus() }?.record?.id
        val focusFirst = isTv && (rows.isEmpty() || focusId != null)
        installedSignature = signature
        manage.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        installedHost.removeAllViews()
        rows.clear()
        if (list.isEmpty()) {
            if (pickMode) {
                installedHost.visibility = View.GONE
                return
            }
            installedHost.visibility = View.VISIBLE
            installedHost.addView(
                Ui.text(
                    this,
                    getString(R.string.src_empty),
                    if (isTv) 16f else 14f,
                    Tokens.palette(this).textDim,
                ).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, Ui.dp(this@SourcesActivity, 26), 0, Ui.dp(this@SourcesActivity, 26))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            return
        }
        installedHost.visibility = View.VISIBLE
        list.forEachIndexed { index, record ->
            val row = SourceRow(record)
            rows[record.id] = row
            installedHost.addView(row.root, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
                if (index > 0) topMargin = dp(8)
            })
        }
        updateDynamic()
        if (focusFirst) {
            val restored = focusId?.let(rows::get)?.focusChoice() == true
            if (!restored) rows.values.any { it.focusChoice() }
        }
    }

    private fun updateDynamic() {
        val activeId = container.sources.active.value?.record?.id
            ?: container.sources.activeRecord.value?.id.orEmpty()
        rows.values.forEach { row ->
            row.bind(activeId)
            row.bindGateway(container.sources.gatewayState.value)
            row.bindBusy()
        }
        renderRecommended()
    }

    private fun updateGatewayRows() {
        val state = container.sources.gatewayState.value
        rows.values.forEach { it.bindGateway(state) }
    }

    private fun clearBusy() {
        busySourceId = ""
        busyAction = ""
        rows.values.forEach { it.bindBusy() }
    }

    private fun switchSource(record: SourceRecord) {
        if (busySourceId.isNotEmpty()) return
        busySourceId = record.id
        busyAction = "switch"
        rows.values.forEach { it.bindBusy() }
        lifecycleScope.launch {
            try {
                container.sources.select(record.id, chosen = true)
                val status = container.sources.status.value
                val switchError = container.sources.switchError.value
                if (status is SourceStatus.Error || switchError != null) {
                    val message = (status as? SourceStatus.Error)?.message ?: switchError.orEmpty()
                    FpToast.show(this@SourcesActivity, getString(R.string.src_switch_failed, message))
                } else if (status is SourceStatus.Ready && container.sources.active.value?.record?.id == record.id) {
                    FpToast.show(this@SourcesActivity, getString(R.string.src_switch_done, record.name))
                    Router.openHome(this@SourcesActivity)
                    finish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FpToast.show(this@SourcesActivity, getString(R.string.src_switch_failed, e.message.orEmpty()))
            } finally {
                if (busySourceId == record.id && busyAction == "switch") clearBusy()
                updateDynamic()
            }
        }
    }

    private fun reloadActive(record: SourceRecord) {
        if (busySourceId.isNotEmpty()) return
        busySourceId = record.id
        busyAction = "reload"
        rows.values.forEach { it.bindBusy() }
        lifecycleScope.launch {
            runCatching { container.sources.reloadActive() }
            val status = container.sources.status.value
            val switchError = container.sources.switchError.value
            if (status is SourceStatus.Error || switchError != null) {
                val message = (status as? SourceStatus.Error)?.message ?: switchError.orEmpty()
                FpToast.show(this@SourcesActivity, getString(R.string.src_reload_failed, message))
            } else {
                FpToast.show(this@SourcesActivity, getString(R.string.src_reload_done))
            }
            clearBusy()
            updateDynamic()
        }
    }

    private fun updateJs(record: SourceRecord) {
        if (busySourceId.isNotEmpty()) return
        busySourceId = record.id
        busyAction = "update"
        rows.values.forEach { it.bindBusy() }
        lifecycleScope.launch {
            val result = runCatching { SourceJsUpdater.update(container, record) }
            result.onSuccess { updated ->
                if (!updated) {
                    FpToast.show(this@SourcesActivity, getString(R.string.src_update_none))
                } else {
                    FpToast.show(this@SourcesActivity, getString(R.string.src_update_done))
                    if (container.sources.active.value?.record?.id == record.id) {
                        runCatching { container.sources.reloadActive() }
                    }
                }
            }.onFailure { error ->
                FpToast.show(
                    this@SourcesActivity,
                    getString(R.string.src_update_failed, error.message ?: getString(R.string.error_unknown)),
                )
            }
            clearBusy()
            updateDynamic()
        }
    }

    private fun checkGateway(record: SourceRecord) {
        if (busySourceId.isNotEmpty()) return
        busySourceId = record.id
        busyAction = "update"
        rows.values.forEach { it.bindBusy() }
        lifecycleScope.launch {
            val scheduled = container.gateway.checkForUpdate()
            FpToast.show(this@SourcesActivity, getString(if (scheduled) R.string.src_check_started else R.string.src_gateway_manage_hint))
            if (busySourceId == record.id && busyAction == "update") clearBusy()
            updateDynamic()
        }
    }

    private fun checkProtocol(record: SourceRecord) {
        if (busySourceId.isNotEmpty()) return
        busySourceId = record.id
        busyAction = "update"
        rows.values.forEach { it.bindBusy() }
        lifecycleScope.launch {
            container.sources.refreshManifest(record.id)
                .onSuccess {
                    FpToast.show(this@SourcesActivity, getString(R.string.src_check_done))
                    runCatching { container.sources.refreshList() }
                }
                .onFailure {
                    FpToast.show(
                        this@SourcesActivity,
                        getString(R.string.src_update_failed, it.message ?: getString(R.string.error_unknown)),
                    )
                }
            clearBusy()
            updateDynamic()
        }
    }

    private fun canUninstall(record: SourceRecord): Boolean = record.enabled &&
        (busySourceId.isEmpty() || (busySourceId == record.id && record.isGateway && busyAction != "delete"))

    private fun confirmDelete(record: SourceRecord) {
        FpDialog.confirm(
            this,
            getString(R.string.src_delete),
            getString(when {
                record.isGateway -> R.string.src_gateway_uninstall_confirm
                record.builtin -> R.string.src_builtin_uninstall_confirm
                else -> R.string.src_delete_confirm
            }, record.name),
            getString(R.string.src_delete),
            danger = true,
        ) {
            if (!canUninstall(record)) return@confirm
            busySourceId = record.id
            busyAction = "delete"
            rows.values.forEach { it.bindBusy() }
            lifecycleScope.launch {
                val result = container.sources.deleteSource(record.id)
                result.onSuccess {
                    FpToast.show(this@SourcesActivity, getString(R.string.src_delete_done, record.name))
                }.onFailure { error ->
                    FpToast.show(
                        this@SourcesActivity,
                        getString(R.string.src_delete_failed, error.message ?: getString(R.string.error_unknown)),
                    )
                }
                clearBusy()
                updateDynamic()
            }
        }
    }

    private fun runGateway(record: SourceRecord) {
        if (!container.gateway.isAuthorized()) {
            switchSource(record)
            return
        }
        if (busySourceId.isNotEmpty()) return
        busySourceId = record.id
        busyAction = "gateway"
        rows.values.forEach { it.bindBusy() }
        lifecycleScope.launch {
            val result = container.gateway.retry()
            result.onSuccess {
                if (container.sources.active.value?.record?.id == record.id) {
                    runCatching { container.sources.reloadActive() }
                }
                FpToast.show(this@SourcesActivity, getString(R.string.src_gateway_started))
            }.onFailure { error ->
                FpToast.show(
                    this@SourcesActivity,
                    getString(R.string.src_gateway_failed_toast, error.message ?: getString(R.string.error_unknown)),
                )
            }
            if (busySourceId == record.id && busyAction == "gateway") clearBusy()
            updateDynamic()
        }
    }

    private fun versionFor(record: SourceRecord): String {
        if (record.packageVersion.isNotBlank()) return record.packageVersion
        if (record.isGateway) {
            val version = container.gateway.currentVersion()
            if (version.isNotBlank()) return version
        }
        return ""
    }

    private fun smallButton(label: String, style: ButtonStyle): FpButton =
        FpButton(this, label, style).apply {
            minimumHeight = Ui.dp(this@SourcesActivity, if (isTv) 52 else 48)
        }

    private fun applyBusy(button: FpButton, loading: Boolean, enabled: Boolean) {
        if (loading) {
            button.setLoading(true)
        } else {
            button.setLoading(false)
            button.isEnabled = enabled
        }
    }

    private inner class SourceRow(val record: SourceRecord) {
        private val ctx = this@SourcesActivity
        private val palette = Tokens.palette(ctx)
        val root = Ui.column(ctx)
        private val choice = Ui.row(ctx)
        private val nameView = Ui.display(ctx, record.name.ifBlank { record.id }, if (isTv) 22f else 19f, maxLines = 2)
        private val stateLabel = Ui.text(ctx, "", if (isTv) 16f else 14f, palette.textDim, maxLines = 2)
        private val check = FpIconView(ctx).apply { setIcon(FpIcons.check, if (isTv) 26 else 22, palette.accent) }
        private val metaView = Ui.text(ctx, "", if (isTv) 15f else 13f, palette.textDim, maxLines = 2)
        private val errorView = Ui.text(ctx, "", if (isTv) 16f else 14f, palette.textDim, maxLines = 3)
        private val actions = ChipFlowLayout(ctx)
        private val reload = smallButton(getString(R.string.src_reload), ButtonStyle.GHOST)
        private val updateButton: FpButton =
            smallButton(getString(R.string.src_check_update), ButtonStyle.GHOST)
        private val deleteButton: FpButton? =
            if (record.enabled) smallButton(getString(R.string.src_delete), ButtonStyle.GHOST) else null
        private val gatewayBlock = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        private val gatewayStatus = Ui.text(ctx, "", if (Tokens.isTv(ctx)) 14f else 12f, palette.textDim, maxLines = 3)
        private val gatewayProgress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.surface3)
        }
        private val gatewayButton = smallButton(getString(R.string.src_gateway_start), ButtonStyle.GHOST)
        private var wasActive: Boolean? = null

        init {
            choice.minimumHeight = dp(if (isTv) 80 else 68)
            choice.isFocusable = true
            choice.setPadding(dp(12), dp(8), dp(12), dp(8))
            FocusHelper.attach(choice, 1.025f)
            choice.addView(nameView, Ui.lp(0, weight = 1f).apply { rightMargin = dp(10) })
            stateLabel.maxWidth = dp(if (isTv) 180 else 96)
            choice.addView(stateLabel)
            choice.addView(check, Ui.lp(dp(28), dp(28)).apply { leftMargin = dp(4) })
            root.addView(choice, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            root.addView(errorView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            root.addView(metaView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            gatewayBlock.addView(gatewayStatus)
            gatewayBlock.addView(gatewayProgress, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply {
                topMargin = dp(6)
            })
            root.addView(gatewayBlock, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            actions.addView(reload)
            actions.addView(updateButton)
            if (record.isGateway) actions.addView(gatewayButton)
            deleteButton?.let { actions.addView(it) }
            root.addView(actions, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            choice.setOnClickListener {
                val prefs = container.settings.settings.value
                if (choice.isSelected && prefs.sourceChosen && prefs.activeSourceId == record.id &&
                    container.sources.status.value is SourceStatus.Ready
                ) {
                    Router.openHome(ctx)
                    finish()
                } else switchSource(record)
            }
            reload.setOnClickListener { reloadActive(record) }
            updateButton.setOnClickListener {
                when {
                    record.isLocalJs -> updateJs(record)
                    record.isGateway -> checkGateway(record)
                    else -> checkProtocol(record)
                }
            }
            deleteButton?.setOnClickListener { confirmDelete(record) }
            gatewayButton.setOnClickListener { runGateway(record) }
        }

        fun focusChoice(): Boolean = choice.requestFocus()
        fun focusTools() { actions.post { actions.requestFocus(View.FOCUS_DOWN) } }

        fun bind(activeId: String) {
            val active = record.id == activeId
            val status = container.sources.status.value
            if (wasActive != active) {
                wasActive = active
                choice.background = Ui.controlSurface(ctx, if (active) palette.accentSoft else 0, colors = palette)
                stateLabel.setTextColor(if (active) palette.accent else palette.textDim)
                nameView.typeface = cn.freeplayer.mini.core.ui.FpType.display(ctx, bold = active)
            }
            errorView.visibility = if (active && status is SourceStatus.Error) {
                errorView.text = status.message
                View.VISIBLE
            } else View.GONE
            metaView.visibility = if (managing) View.VISIBLE else View.GONE
            actions.visibility = metaView.visibility
            reload.visibility = if (active) View.VISIBLE else View.GONE
            if (managing) {
                val version = versionFor(record)
                metaView.text = listOfNotNull(SourceUi.kindLabel(ctx, record.kind),
                    version.takeIf { it.isNotBlank() }?.let { getString(R.string.src_version, it) }).joinToString(" · ")
            }
            if (!record.isGateway) gatewayBlock.visibility = View.GONE
        }

        fun bindGateway(state: GatewayState) {
            if (!record.isGateway) return
            val supported = container.gateway.isSupported()
            if (!supported) {
                gatewayBlock.visibility = View.VISIBLE
                updateButton.visibility = View.GONE
                gatewayStatus.text = getString(R.string.src_gateway_status, getString(R.string.src_gateway_unsupported))
                gatewayStatus.setTextColor(palette.textDim)
                gatewayProgress.visibility = View.GONE
                gatewayButton.visibility = View.GONE
                return
            }
            gatewayBlock.visibility = if (managing || (state !is GatewayState.Ready && state !is GatewayState.Idle && errorView.visibility != View.VISIBLE)) {
                View.VISIBLE
            } else {
                View.GONE
            }
            val stateText = when (state) {
                is GatewayState.Idle -> getString(R.string.src_gateway_idle)
                is GatewayState.Checking -> getString(R.string.src_gateway_checking)
                is GatewayState.Downloading -> {
                    val pct = if (state.total > 0) ((state.received * 100) / state.total).toInt() else 0
                    getString(R.string.src_gateway_downloading, pct)
                }
                is GatewayState.Installing -> getString(R.string.src_gateway_installing)
                is GatewayState.Starting -> getString(R.string.src_gateway_starting)
                is GatewayState.Ready -> {
                    if (state.version.isNotBlank()) {
                        getString(R.string.src_gateway_ready, state.version)
                    } else {
                        getString(R.string.src_gateway_ready_no_version)
                    }
                }
                is GatewayState.Failed -> getString(R.string.src_gateway_failed, state.message)
                is GatewayState.Unsupported -> getString(R.string.src_gateway_unsupported)
            }
            gatewayStatus.text = getString(R.string.src_gateway_status, stateText)
            gatewayStatus.setTextColor(
                when (state) {
                    is GatewayState.Ready -> palette.text
                    is GatewayState.Failed -> palette.text
                    else -> palette.textDim
                },
            )
            when (state) {
                is GatewayState.Downloading -> {
                    gatewayProgress.visibility = View.VISIBLE
                    gatewayProgress.isIndeterminate = state.total <= 0
                    if (state.total > 0) {
                        val pct = ((state.received * 100) / state.total).toInt()
                        gatewayProgress.progress = (pct * 10).coerceIn(0, 1000)
                    }
                }
                is GatewayState.Checking, is GatewayState.Installing, is GatewayState.Starting -> {
                    gatewayProgress.visibility = View.VISIBLE
                    gatewayProgress.isIndeterminate = true
                }
                else -> gatewayProgress.visibility = View.GONE
            }
            gatewayButton.setLabel(
                when (state) {
                    is GatewayState.Idle -> getString(R.string.src_gateway_start)
                    is GatewayState.Checking,
                    is GatewayState.Downloading,
                    is GatewayState.Installing,
                    is GatewayState.Starting,
                    -> getString(R.string.src_gateway_working)
                    is GatewayState.Ready -> getString(R.string.src_gateway_restart)
                    is GatewayState.Failed -> getString(R.string.src_gateway_retry)
                    is GatewayState.Unsupported -> getString(R.string.src_gateway_start)
                },
            )
            bindBusy()
        }

        fun bindBusy() {
            val busyHere = busySourceId == record.id
            val anyBusy = busySourceId.isNotEmpty()
            val switching = busyHere && busyAction == "switch"
            val failed = wasActive == true && container.sources.status.value is SourceStatus.Error
            val unsupported = record.isGateway && !container.gateway.isSupported()
            val selected = wasActive == true && !failed && !switching && !pickMode && !unsupported
            check.visibility = if (selected) View.VISIBLE else View.GONE
            stateLabel.visibility = if (unsupported) View.GONE else View.VISIBLE
            stateLabel.text = getString(when {
                switching -> R.string.src_switching
                failed -> R.string.action_retry
                selected -> R.string.src_badge_active
                !record.enabled -> R.string.src_install
                pickMode && record.isGateway -> R.string.src_install_and_use
                pickMode -> R.string.source_choose
                else -> R.string.src_switch
            })
            choice.isSelected = selected
            choice.contentDescription = if (unsupported) nameView.text else "${nameView.text}, ${stateLabel.text}"
            choice.isFocusable = !unsupported
            choice.isClickable = !anyBusy && !unsupported
            applyBusy(reload, busyHere && busyAction == "reload", !anyBusy)
            applyBusy(updateButton, busyHere && busyAction == "update", !anyBusy)
            deleteButton?.let { applyBusy(it, busyHere && busyAction == "delete", canUninstall(record)) }
            if (record.isGateway && container.gateway.isSupported()) {
                gatewayButton.visibility = View.VISIBLE
                val state = container.sources.gatewayState.value
                val stateBusy = state is GatewayState.Checking ||
                    state is GatewayState.Downloading ||
                    state is GatewayState.Installing ||
                    state is GatewayState.Starting
                applyBusy(
                    gatewayButton,
                    stateBusy || (busyHere && busyAction == "gateway"),
                    !anyBusy,
                )
            } else {
                gatewayButton.visibility = View.GONE
            }
        }
    }
}
