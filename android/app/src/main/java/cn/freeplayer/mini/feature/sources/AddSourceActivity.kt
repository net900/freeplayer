package cn.freeplayer.mini.feature.sources

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.source.RecommendedSource
import cn.freeplayer.mini.core.source.hasNewerBuildThan
import cn.freeplayer.mini.core.source.installedRecord
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvQrInput
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Three ways to add a source: a SourceProtocol gateway URL, a pasted or
 * picked local-JS script, or the recommended catalog. Each path validates,
 * shows progress, switches to the new source and finishes with a toast.
 */
class AddSourceActivity : BaseActivity() {

    private lateinit var modeChips: SelectableChips
    private lateinit var urlPane: LinearLayout
    private lateinit var jsPane: LinearLayout
    private lateinit var recommendedPane: LinearLayout
    private lateinit var urlInput: EditText
    private lateinit var jsInput: EditText
    private lateinit var fileNameView: TextView
    private lateinit var urlButton: FpButton
    private lateinit var jsButton: FpButton
    private lateinit var pickButton: FpButton
    private lateinit var recommendedHost: LinearLayout

    private var busy = false
    private var recommendedLoading = false
    private var recommendedError = ""
    private var recommendedCatalog: List<RecommendedSource> = emptyList()
    private var recommended: List<RecommendedSource> = emptyList()
    private var installedRecords: List<SourceRecord> = emptyList()
    private var activeId = ""
    private var installingId = ""

    private val pickJs = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readPickedFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(PageTopBar(this, getString(if (intent.getBooleanExtra(EXTRA_OFFICIAL, false)) R.string.src_official else R.string.src_add_title)))
        val modeWrap = LinearLayout(this).apply {
            setPadding(Ui.dp(this@AddSourceActivity, hpad()), Ui.dp(this@AddSourceActivity, 8), Ui.dp(this@AddSourceActivity, hpad()), Ui.dp(this@AddSourceActivity, 4))
        }
        val modes = listOf(
            getString(R.string.src_mode_url),
            getString(R.string.src_mode_js),
            getString(R.string.src_mode_recommended),
        )
        val initialMode = if (intent.getBooleanExtra(EXTRA_OFFICIAL, false)) 2 else 0
        modeChips = SelectableChips(this, modes, initialMode) { index -> showMode(index) }
        modeWrap.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(modeChips)
        }, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        column.addView(modeWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@AddSourceActivity, 28))
        }
        scroll.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        buildContent(content)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
            val nav = compat.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = compat.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(nav.left, 0, nav.right, 0)
            content.setPadding(0, 0, 0, Ui.dp(this@AddSourceActivity, 28) + maxOf(nav.bottom, ime))
            insets
        }
        root.requestApplyInsets()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    container.sources.visibleSources.collect { list ->
                        installedRecords = list
                        renderRecommended()
                    }
                }
                launch {
                    container.settings.settings.collect {
                        recommended = container.sources.visibleRecommended(recommendedCatalog)
                        renderRecommended()
                    }
                }
                launch {
                    container.sources.active.collect { adapter ->
                        activeId = adapter?.record?.id.orEmpty()
                        renderRecommended()
                    }
                }
            }
        }
        if (intent.getBooleanExtra(EXTRA_OFFICIAL, false)) showMode(2)
    }

    private fun hpad(): Int = maxOf(if (isTv) 48 else 16, (resources.configuration.screenWidthDp - 680) / 2)

    private fun buildContent(content: LinearLayout) {
        val palette = Tokens.palette(this)
        val isTv = Tokens.isTv(this)
        val paneWrap = Ui.column(this).apply { setPadding(0, dp(16), 0, dp(8)) }
        urlPane = buildUrlPane()
        jsPane = buildJsPane()
        recommendedPane = buildRecommendedPane()
        urlPane.visibility = View.VISIBLE
        jsPane.visibility = View.GONE
        recommendedPane.visibility = View.GONE
        paneWrap.addView(urlPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        paneWrap.addView(jsPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        paneWrap.addView(recommendedPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(paneWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@AddSourceActivity, hpad())
            rightMargin = Ui.dp(this@AddSourceActivity, hpad())
        })

        val hint = Ui.text(
            this,
            getString(R.string.src_add_select_hint),
            if (isTv) 15f else 13f,
            palette.textFaint,
            maxLines = 2,
        )
        content.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@AddSourceActivity, hpad() + 4)
            rightMargin = Ui.dp(this@AddSourceActivity, hpad() + 4)
            topMargin = Ui.dp(this@AddSourceActivity, 12)
        })
        content.addView(View(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 16)))
    }

    private fun buildUrlPane(): LinearLayout {
        val palette = Tokens.palette(this)
        val isTv = Tokens.isTv(this)
        val pane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pane.addView(Ui.text(this, getString(R.string.src_url_label), if (isTv) 17f else 14f, palette.text))
        urlInput = SourceUi.input(
            this,
            getString(R.string.src_url_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        pane.addView(
            TvQrInput.wrap(this, urlInput, getString(R.string.src_url_label), maxLength = 8192),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@AddSourceActivity, 8)
            },
        )
        urlButton = FpButton(this, getString(R.string.src_url_verify), ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(this@AddSourceActivity, 48)
            setOnClickListener { addUrl() }
        }
        pane.addView(urlButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@AddSourceActivity, 14)
        })
        return pane
    }

    private fun buildJsPane(): LinearLayout {
        val palette = Tokens.palette(this)
        val isTv = Tokens.isTv(this)
        val pane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pane.addView(Ui.text(this, getString(R.string.src_js_label), if (isTv) 17f else 14f, palette.text))
        jsInput = SourceUi.input(this, getString(R.string.src_js_hint), multiline = true)
        jsInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        pane.addView(
            TvQrInput.wrap(
                this, jsInput, getString(R.string.src_js_label),
                maxLength = 262144, rowHeight = Ui.dp(this@AddSourceActivity, 190),
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@AddSourceActivity, 190)).apply {
                topMargin = Ui.dp(this@AddSourceActivity, 8)
            },
        )
        fileNameView = Ui.text(this, "", if (isTv) 14f else 12f, palette.textFaint, maxLines = 2)
        fileNameView.visibility = View.GONE
        pane.addView(fileNameView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@AddSourceActivity, 6)
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pickButton = FpButton(this, getString(R.string.src_js_pick), ButtonStyle.OUTLINE).apply {
            minimumHeight = Ui.dp(this@AddSourceActivity, 48)
            setOnClickListener { pickFile() }
        }
        actions.addView(pickButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = Ui.dp(this@AddSourceActivity, 8)
        })
        jsButton = FpButton(this, getString(R.string.src_js_add), ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(this@AddSourceActivity, 48)
            setOnClickListener { addJs() }
        }
        actions.addView(jsButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pane.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@AddSourceActivity, 14)
        })
        pane.addView(
            Ui.text(this, getString(R.string.src_js_file_hint), if (isTv) 15f else 13f, palette.textFaint, maxLines = 2),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@AddSourceActivity, 8)
            },
        )
        return pane
    }

    private fun buildRecommendedPane(): LinearLayout {
        val palette = Tokens.palette(this)
        val pane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pane.addView(
            Ui.text(
                this,
                getString(R.string.src_recommended_hint),
                if (Tokens.isTv(this)) 15f else 12.5f,
                palette.textDim,
                maxLines = 3,
            ),
        )
        recommendedHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        pane.addView(recommendedHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@AddSourceActivity, 10)
        })
        return pane
    }

    private fun showMode(index: Int) {
        urlPane.visibility = if (index == 0) View.VISIBLE else View.GONE
        jsPane.visibility = if (index == 1) View.VISIBLE else View.GONE
        recommendedPane.visibility = if (index == 2) View.VISIBLE else View.GONE
        if (index == 2 && recommended.isEmpty() && !recommendedLoading && recommendedError.isBlank()) {
            loadRecommended()
        }
    }

    // ------------------------------------------------------------------- URL path

    private fun addUrl() {
        if (busy) return
        val url = urlInput.text?.toString()?.trim().orEmpty()
        if (url.isEmpty()) {
            FpToast.show(this, getString(R.string.src_url_empty))
            return
        }
        val scheme = url.lowercase()
        if (!scheme.startsWith("http://") && !scheme.startsWith("https://")) {
            FpToast.show(this, getString(R.string.src_url_invalid))
            return
        }
        if (scheme.startsWith("http://")) {
            FpDialog.confirm(
                this,
                getString(R.string.src_http_warning_title),
                getString(R.string.src_http_warning_message),
                getString(R.string.src_http_warning_continue),
            ) { submitUrl(url) }
            return
        }
        submitUrl(url)
    }

    private fun submitUrl(url: String) {
        val isScriptUrl = Uri.parse(url).path?.endsWith(".js", ignoreCase = true) == true
        busy = true
        urlButton.setLoading(true)
        lifecycleScope.launch {
            val result = if (isScriptUrl) {
                container.sources.addJsUrl(url)
            } else {
                container.sources.addProtocol(url)
            }
            result.onSuccess { record ->
                FpToast.show(this@AddSourceActivity, getString(R.string.src_added, record.name))
                switchAndFinish(record)
                busy = false
                urlButton.setLoading(false)
            }.onFailure { error ->
                busy = false
                urlButton.setLoading(false)
                FpToast.show(
                    this@AddSourceActivity,
                    getString(R.string.src_add_failed, error.message ?: getString(R.string.error_unknown)),
                )
            }
        }
    }

    // -------------------------------------------------------------------- JS path

    private fun pickFile() {
        runCatching {
            pickJs.launch(
                arrayOf(
                    "text/*",
                    "application/javascript",
                    "application/x-javascript",
                    "application/octet-stream",
                ),
            )
        }.onFailure {
            FpToast.show(this, getString(R.string.src_no_file_picker))
        }
    }

    private fun readPickedFile(uri: Uri) {
        if (busy) return
        lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { readScript(uri) } }
            result.onSuccess { (script, name) ->
                jsInput.setText(script)
                fileNameView.text = getString(R.string.src_file_name, name)
                fileNameView.visibility = View.VISIBLE
            }.onFailure { error ->
                FpToast.show(
                    this@AddSourceActivity,
                    getString(R.string.src_js_read_failed, error.message ?: getString(R.string.error_unknown)),
                )
            }
        }
    }

    private fun readScript(uri: Uri): Pair<String, String> {
        val name = displayName(uri)
        val descriptor = contentResolver.openAssetFileDescriptor(uri, "r")
        try {
            val declared = descriptor?.length ?: -1L
            if (declared > MAX_SCRIPT_BYTES) throw IOException(getString(R.string.src_js_too_large))
        } finally {
            runCatching { descriptor?.close() }
        }
        val stream = contentResolver.openInputStream(uri) ?: throw IOException(getString(R.string.src_js_read_failed, ""))
        stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > MAX_SCRIPT_BYTES) throw IOException(getString(R.string.src_js_too_large))
                output.write(buffer, 0, read)
            }
            if (output.size() <= 0) throw IOException(getString(R.string.src_js_empty))
            val text = String(output.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF")
            return text to name
        }
    }

    private fun displayName(uri: Uri): String {
        val queried = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                } else null
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment
            ?: getString(R.string.src_mode_js)
    }

    private fun addJs() {
        if (busy) return
        val script = jsInput.text?.toString()?.trim().orEmpty()
        if (script.isEmpty()) {
            FpToast.show(this, getString(R.string.src_js_empty))
            return
        }
        if (script.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_BYTES) {
            FpToast.show(this, getString(R.string.src_js_too_large))
            return
        }
        busy = true
        jsButton.setLoading(true)
        lifecycleScope.launch {
            val result = container.sources.addLocalJs(script)
            result.onSuccess { record ->
                FpToast.show(this@AddSourceActivity, getString(R.string.src_added, record.name))
                switchAndFinish(record)
                busy = false
                jsButton.setLoading(false)
            }.onFailure { error ->
                busy = false
                jsButton.setLoading(false)
                FpToast.show(
                    this@AddSourceActivity,
                    getString(R.string.src_add_failed, error.message ?: getString(R.string.error_unknown)),
                )
            }
        }
    }

    // ----------------------------------------------------------- recommended path

    private fun loadRecommended() {
        if (recommendedLoading) return
        recommendedLoading = true
        recommendedError = ""
        renderRecommended()
        lifecycleScope.launch {
            if (recommended.isEmpty()) {
                val cached = container.sources.cachedRecommended()
                if (!cached.isNullOrEmpty()) {
                    recommendedCatalog = cached
                    recommended = container.sources.visibleRecommended(cached)
                    recommendedLoading = false
                    renderRecommended()
                }
            }
            // Always revalidate when the user opens the recommended list; cached
            // entries are shown above immediately while this runs.
            val result = container.sources.fetchRecommended(force = true)
            result.onSuccess {
                recommendedCatalog = it
                recommended = container.sources.visibleRecommended(it)
                recommendedError = ""
            }.onFailure {
                if (recommended.isEmpty()) recommendedError = it.message ?: getString(R.string.state_error)
            }
            recommendedLoading = false
            renderRecommended()
        }
    }

    private fun renderRecommended() {
        if (!::recommendedHost.isInitialized) return
        recommendedHost.removeAllViews()
        if (recommendedLoading) {
            recommendedHost.addView(recommendedText(getString(R.string.src_recommended_loading), Tokens.palette(this).textDim))
            return
        }
        if (recommendedError.isNotBlank()) {
            recommendedHost.addView(
                recommendedText(
                    getString(R.string.src_recommended_failed, recommendedError),
                    Tokens.palette(this).dangerText,
                ),
            )
            val retryWrap = LinearLayout(this).apply {
                setPadding(Ui.dp(this@AddSourceActivity, 14), 0, Ui.dp(this@AddSourceActivity, 14), Ui.dp(this@AddSourceActivity, 12))
            }
            retryWrap.addView(
                FpButton(this, getString(R.string.src_recommended_retry), ButtonStyle.SECONDARY).apply {
                    minimumHeight = Ui.dp(this@AddSourceActivity, 42)
                    setOnClickListener { loadRecommended() }
                },
            )
            recommendedHost.addView(retryWrap)
        }
        if (recommended.isEmpty()) {
            if (recommendedError.isBlank()) {
                recommendedHost.addView(recommendedText(getString(R.string.src_recommended_empty), Tokens.palette(this).textDim))
            }
            return
        }
        recommended.forEach { source ->
            recommendedHost.addView(
                recommendedRow(source),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
    }

    private fun recommendedText(value: String, color: Int): TextView =
        Ui.text(this, value, if (isTv) 15f else 13f, color, maxLines = 3).apply {
            setPadding(Ui.dp(this@AddSourceActivity, 14), Ui.dp(this@AddSourceActivity, 14), Ui.dp(this@AddSourceActivity, 14), Ui.dp(this@AddSourceActivity, 14))
        }

    private fun recommendedRow(source: RecommendedSource): LinearLayout {
        val palette = Tokens.palette(this)
        val installed = source.installedRecord(installedRecords, activeId)
        val active = installed != null && installed.id == activeId
        val newer = installed != null && source.hasNewerBuildThan(installed)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@AddSourceActivity, 14), Ui.dp(this@AddSourceActivity, 12), Ui.dp(this@AddSourceActivity, 14), Ui.dp(this@AddSourceActivity, 12))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            Ui.text(
                this,
                cn.freeplayer.mini.core.source.displaySourceName(source.name).ifBlank { source.id },
                if (isTv) 18f else 15f,
                palette.text,
                bold = true,
                maxLines = 2,
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        head.addView(
            Ui.text(
                this,
                getString(
                    R.string.src_meta,
                    SourceUi.kindLabel(this, source.kind),
                    getString(R.string.src_version, source.packageVersion.ifBlank { getString(R.string.src_version_unknown) }),
                ),
                if (isTv) 13f else 11.5f,
                palette.textDim,
                maxLines = 1,
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = Ui.dp(this@AddSourceActivity, 8)
            },
        )
        row.addView(head)
        val summary = source.summary.ifBlank { source.description }
        if (summary.isNotBlank()) {
            row.addView(
                Ui.text(this, summary, if (isTv) 14f else 12f, palette.textDim, maxLines = 3),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(this@AddSourceActivity, 4)
                },
            )
        }
        if (installed != null) {
            row.addView(
                Ui.text(
                    this,
                    getString(if (active) R.string.src_badge_active else R.string.src_installed_badge),
                    if (isTv) 14f else 12f,
                    palette.accent,
                    bold = true,
                    maxLines = 1,
                ),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(this@AddSourceActivity, 6)
                },
            )
        }
        val identity = recommendedIdentity(source)
        val busyHere = identity == installingId && installingId.isNotEmpty()
        val anyBusy = busy || installingId.isNotEmpty()
        val actions = ChipFlowLayout(this)
        if (installed == null) {
            val install = FpButton(this, getString(R.string.src_install_and_use), ButtonStyle.SECONDARY).apply {
                minimumHeight = Ui.dp(this@AddSourceActivity, 44)
                if (busyHere) setLoading(true) else isEnabled = !anyBusy
                setOnClickListener { installRecommended(source, null) }
            }
            actions.addView(install)
        } else if (newer) {
            val update = FpButton(
                this,
                getString(if (active) R.string.src_update else R.string.src_update_and_use),
                ButtonStyle.PRIMARY,
            ).apply {
                minimumHeight = Ui.dp(this@AddSourceActivity, 44)
                if (busyHere) setLoading(true) else isEnabled = !anyBusy
                setOnClickListener { installRecommended(source, installed, switchAfter = !active) }
            }
            actions.addView(update)
        } else if (!active) {
            val use = FpButton(this, getString(R.string.src_use), ButtonStyle.PRIMARY).apply {
                minimumHeight = Ui.dp(this@AddSourceActivity, 44)
                isEnabled = !anyBusy
                setOnClickListener { lifecycleScope.launch { switchAndFinish(installed) } }
            }
            actions.addView(use)
        }
        if (installed != null) {
            val uninstall = FpButton(this, getString(R.string.src_delete), ButtonStyle.GHOST).apply {
                minimumHeight = Ui.dp(this@AddSourceActivity, 44)
                isEnabled = !anyBusy
                setOnClickListener { confirmUninstall(source, installed) }
            }
            actions.addView(uninstall)
        }
        row.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@AddSourceActivity, 8)
        })
        return row
    }

    private fun recommendedIdentity(source: RecommendedSource): String =
        source.id.ifBlank { source.packageUrl.ifBlank { source.name } }

    private fun installRecommended(
        source: RecommendedSource,
        updateOnly: SourceRecord?,
        switchAfter: Boolean = true,
    ) {
        if (busy || installingId.isNotEmpty()) return
        installingId = recommendedIdentity(source)
        busy = true
        renderRecommended()
        lifecycleScope.launch {
            val result = container.sources.installRecommended(source, updateOnly = updateOnly)
            result.onSuccess { record ->
                installingId = ""
                busy = false
                if (!switchAfter && updateOnly != null &&
                    container.sources.active.value?.record?.id == record.id
                ) {
                    runCatching { container.sources.reloadActive() }
                    FpToast.show(this@AddSourceActivity, getString(R.string.src_update_done))
                    renderRecommended()
                } else {
                    switchAndFinish(record)
                    installingId = ""
                    busy = false
                    if (!isFinishing) renderRecommended()
                }
            }.onFailure { error ->
                installingId = ""
                busy = false
                renderRecommended()
                FpToast.show(
                    this@AddSourceActivity,
                    getString(R.string.src_install_failed, error.message ?: getString(R.string.error_unknown)),
                )
            }
        }
    }

    private fun confirmUninstall(source: RecommendedSource, installed: SourceRecord) {
        if (busy || installingId.isNotEmpty()) return
        FpDialog.confirm(
            this,
            getString(R.string.src_delete),
            getString(R.string.src_delete_confirm, installed.name),
            getString(R.string.src_delete),
            danger = true,
        ) {
            if (busy || installingId.isNotEmpty()) return@confirm
            installingId = recommendedIdentity(source)
            busy = true
            renderRecommended()
            lifecycleScope.launch {
                val result = container.sources.deleteSource(installed.id)
                installingId = ""
                busy = false
                result.onSuccess {
                    FpToast.show(this@AddSourceActivity, getString(R.string.src_delete_done, installed.name))
                }.onFailure { error ->
                    FpToast.show(
                        this@AddSourceActivity,
                        getString(R.string.src_delete_failed, error.message ?: getString(R.string.error_unknown)),
                    )
                }
                if (!isFinishing) renderRecommended()
            }
        }
    }

    // -------------------------------------------------------------------- shared

    private suspend fun switchAndFinish(record: SourceRecord) {
        try {
            container.sources.select(record.id, chosen = true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            FpToast.show(this, getString(R.string.src_switch_failed, e.message.orEmpty()))
            return
        }
        val status = container.sources.status.value
        val switchError = container.sources.switchError.value
        if (status is SourceStatus.Error || switchError != null) {
            val message = (status as? SourceStatus.Error)?.message ?: switchError.orEmpty()
            FpToast.show(this@AddSourceActivity, getString(R.string.src_switch_failed, message))
        } else {
            cn.freeplayer.mini.core.ui.Router.openHome(this@AddSourceActivity)
        }
        setResult(RESULT_OK)
        finish()
    }

    companion object {
        internal const val EXTRA_OFFICIAL = "official_recommendations"
        private const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024
    }
}