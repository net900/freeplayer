package cn.freeplayer.mini.feature.settings

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.storage.AppSettings
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar

/**
 * Danmaku display settings. Every change is written immediately and the
 * preview above the controls renders with the exact same values.
 */
class DanmakuSettingsActivity : BaseActivity() {

    private lateinit var preview: DanmakuPreviewView
    private lateinit var previewHint: TextView
    private lateinit var enabledRow: SettingSwitchRow
    private lateinit var fontSlider: SettingSliderRow
    private lateinit var opacitySlider: SettingSliderRow
    private lateinit var speedSlider: SettingSliderRow
    private lateinit var areaRow: SettingChoiceRow
    private lateinit var colors: ColorSwatchRow
    private lateinit var showUserRow: SettingSwitchRow
    private lateinit var blockInput: EditText
    private var blockBinding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extendBrowseBackground()
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(PageTopBar(this, getString(R.string.st_dm_title)).apply {
            setOnApplyWindowInsetsListener(null)
        })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@DanmakuSettingsActivity, 28))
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
        refreshPreview()
    }

    private fun buildContent(content: LinearLayout) {
        val settings = container.settings.settings.value
        val palette = Tokens.palette(this)
        val isTv = Tokens.isTv(this)

        // -------------------------------------------------------------- preview
        val previewSection = SettingsSection(this, getString(R.string.st_dm_preview))
        val previewWrap = Ui.column(this)
        preview = DanmakuPreviewView(this).apply {
            // Show the selected color against the same black as the player, even in light mode.
            setBackgroundColor(Tokens.dark.bg)
        }
        previewWrap.addView(
            preview,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this@DanmakuSettingsActivity, if (isTv) 190 else 150),
            ),
        )
        previewHint = Ui.text(this, "", if (isTv) 14f else 12f, palette.textFaint, maxLines = 2)
        previewWrap.addView(previewHint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@DanmakuSettingsActivity, 8)
        })
        previewSection.addRow(previewWrap)
        content.addView(previewSection)

        // ---------------------------------------------------------------- basic
        val basic = SettingsSection(this, getString(R.string.st_section_appearance))
        enabledRow = SettingSwitchRow(
            this,
            getString(R.string.st_dm_enabled),
            getString(R.string.st_dm_enabled_desc),
            settings.danmakuEnabled,
        ) { checked ->
            update { it.copy(danmakuEnabled = checked) }
        }
        basic.addRow(enabledRow)
        fontSlider = SettingSliderRow(
            this,
            getString(R.string.st_dm_font),
            10,
            28,
            1,
            settings.danmakuFontSp,
            formatter = { value -> getString(R.string.st_dm_font_value, value) },
            onChanged = { value -> update { it.copy(danmakuFontSp = value) } },
        )
        basic.addRow(fontSlider)
        opacitySlider = SettingSliderRow(
            this,
            getString(R.string.st_dm_opacity),
            20,
            100,
            5,
            settings.danmakuOpacity,
            formatter = { value -> getString(R.string.st_dm_opacity_value, value) },
            onChanged = { value -> update { it.copy(danmakuOpacity = value) } },
        )
        basic.addRow(opacitySlider)
        speedSlider = SettingSliderRow(
            this,
            getString(R.string.st_dm_speed),
            50,
            200,
            10,
            settings.danmakuSpeed,
            formatter = { value -> getString(R.string.st_dm_speed_value, value) },
            onChanged = { value -> update { it.copy(danmakuSpeed = value) } },
        )
        basic.addRow(speedSlider)
        val areas = listOf(100, 50, 25)
        val areaLabels = listOf(
            getString(R.string.st_dm_area_100),
            getString(R.string.st_dm_area_50),
            getString(R.string.st_dm_area_25),
        )
        areaRow = SettingChoiceRow(
            this,
            getString(R.string.st_dm_area),
            areaLabels,
            areas.indexOf(settings.danmakuArea).coerceAtLeast(0),
            onSelect = { index -> update { it.copy(danmakuArea = areas[index]) } },
        )
        basic.addRow(areaRow)
        content.addView(basic)

        // ---------------------------------------------------------------- color
        val colorSection = SettingsSection(this, getString(R.string.st_dm_color))
        val colorWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@DanmakuSettingsActivity, 12), 0, Ui.dp(this@DanmakuSettingsActivity, 14))
        }
        val colorEntries = listOf(
            ColorEntry("#FFFFFF", getString(R.string.st_dm_color_white)),
            ColorEntry("#FF6B6B", getString(R.string.st_dm_color_red)),
            ColorEntry("#F2B84B", getString(R.string.st_dm_color_gold)),
            ColorEntry("#6BB6FF", getString(R.string.st_dm_color_blue)),
            ColorEntry("#6BE39B", getString(R.string.st_dm_color_green)),
            ColorEntry("#C79BFF", getString(R.string.st_dm_color_purple)),
        )
        colors = ColorSwatchRow(this, colorEntries, settings.danmakuColor) { hex ->
            update { it.copy(danmakuColor = hex) }
        }
        colorWrap.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
            clipToPadding = false
            addView(colors)
        }, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        colorSection.addRow(colorWrap)
        content.addView(colorSection)

        // --------------------------------------------------------------- extras
        val extras = SettingsSection(this, getString(R.string.prism_dm_content))
        showUserRow = SettingSwitchRow(
            this,
            getString(R.string.st_dm_show_user),
            getString(R.string.st_dm_show_user_desc),
            settings.danmakuShowUser,
        ) { checked ->
            update { it.copy(danmakuShowUser = checked) }
        }
        extras.addRow(showUserRow)
        val blockWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@DanmakuSettingsActivity, 12), 0, Ui.dp(this@DanmakuSettingsActivity, 14))
        }
        blockWrap.addView(Ui.text(this, getString(R.string.st_dm_block), if (isTv) 18f else 15f, palette.text))
        blockInput = SettingsWidgets.input(this, getString(R.string.st_dm_block_hint)).apply {
            setText(settings.danmakuBlockWords)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        blockWrap.addView(blockInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@DanmakuSettingsActivity, 8)
        })
        blockInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (blockBinding) return
                val text = s?.toString().orEmpty()
                update { it.copy(danmakuBlockWords = text) }
            }
        })
        extras.addRow(blockWrap)
        val resetWrap = LinearLayout(this).apply {
            setPadding(0, Ui.dp(this@DanmakuSettingsActivity, 8), 0, Ui.dp(this@DanmakuSettingsActivity, 14))
        }
        resetWrap.addView(
            FpButton(this, getString(R.string.st_dm_reset), ButtonStyle.GHOST).apply {
                minimumHeight = Ui.dp(this@DanmakuSettingsActivity, 44)
                setOnClickListener { confirmReset() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        extras.addRow(resetWrap)
        content.addView(extras)

        content.addView(View(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 12)))
    }

    private fun update(transform: (AppSettings) -> AppSettings) {
        container.settings.update(transform)
        refreshPreview()
    }

    private fun refreshPreview() {
        val settings = container.settings.settings.value
        preview.applySettings(
            settings.danmakuFontSp,
            settings.danmakuOpacity,
            settings.danmakuSpeed,
            settings.danmakuArea,
            settings.danmakuColor,
            settings.danmakuShowUser,
        )
        previewHint.text = if (settings.danmakuEnabled) {
            ""
        } else {
            getString(R.string.st_dm_disabled_hint)
        }
        previewHint.visibility = if (previewHint.text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun confirmReset() {
        FpDialog.confirm(
            this,
            getString(R.string.st_dm_reset),
            getString(R.string.st_dm_reset_confirm),
            getString(R.string.action_confirm),
        ) {
            val defaults = AppSettings()
            container.settings.update {
                it.copy(
                    danmakuEnabled = defaults.danmakuEnabled,
                    danmakuFontSp = defaults.danmakuFontSp,
                    danmakuOpacity = defaults.danmakuOpacity,
                    danmakuSpeed = defaults.danmakuSpeed,
                    danmakuArea = defaults.danmakuArea,
                    danmakuColor = defaults.danmakuColor,
                    danmakuShowUser = defaults.danmakuShowUser,
                    danmakuBlockWords = defaults.danmakuBlockWords,
                )
            }
            enabledRow.setChecked(defaults.danmakuEnabled)
            fontSlider.setValue(defaults.danmakuFontSp)
            opacitySlider.setValue(defaults.danmakuOpacity)
            speedSlider.setValue(defaults.danmakuSpeed)
            areaRow.setSelected(0)
            colors.setSelected(defaults.danmakuColor)
            showUserRow.setChecked(defaults.danmakuShowUser)
            blockBinding = true
            blockInput.setText("")
            blockBinding = false
            refreshPreview()
            FpToast.show(this, getString(R.string.st_dm_reset_done))
        }
    }
}

private data class ColorEntry(val hex: String, val label: String)

/**
 * Swatches use a contrasting check mark for selection so
 * the choice is visible on a dark background and with D-pad focus.
 */
private class ColorSwatchRow(
    context: android.content.Context,
    entries: List<ColorEntry>,
    initial: String,
    private val onPick: (String) -> Unit,
) : LinearLayout(context) {

    private val swatches = ArrayList<Pair<String, FrameLayout>>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        entries.forEach { entry ->
            val size = Ui.dp(context, 48)
            val swatch = FrameLayout(context).apply {
                isFocusable = true
                isClickable = true
                contentDescription = entry.label
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    rightMargin = Ui.dp(context, 10)
                }
            }
            val dot = View(context)
            swatch.addView(dot, Ui.frameLp(Ui.dp(context, 38), Ui.dp(context, 38), Gravity.CENTER))
            val check = FpIconView(context)
            check.setIcon(FpIcons.check, if (Tokens.isTv(context)) 22 else 19, contrast(entry.hex))
            check.visibility = View.GONE
            swatch.addView(check, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.CENTER
            })
            swatch.setOnClickListener { setSelected(entry.hex); onPick(entry.hex) }
            FocusHelper.attach(swatch, 1.12f)
            swatches.add(entry.hex to swatch)
            addView(swatch)
        }
        setSelected(initial)
    }

    fun setSelected(hex: String) {
        val normalized = hex.uppercase()
        swatches.forEach { (value, swatch) ->
            val dot = swatch.getChildAt(0)
            val selected = value.equals(normalized, ignoreCase = true)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(runCatching { Color.parseColor(value) }.getOrDefault(Color.WHITE))
            }
            swatch.isSelected = selected
            swatch.getChildAt(1).visibility = if (selected) View.VISIBLE else View.GONE
        }
    }

    private fun contrast(hex: String): Int {
        val color = runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE)
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return if (luminance > 0.6) Color.BLACK else Color.WHITE
    }
}