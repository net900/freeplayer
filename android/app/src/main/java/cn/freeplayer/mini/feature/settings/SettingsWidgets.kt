package cn.freeplayer.mini.feature.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvQrInput
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpIconView
import kotlin.math.roundToInt

/** Section hierarchy comes from type and spacing, not a container around the rows. */
class SettingsSection(context: Context, val title: String) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        val tv = Tokens.isTv(context)
        val edge = Ui.dp(context, if (tv) 48 else 20)
        setPadding(edge, Ui.dp(context, if (tv) 32 else 26), edge, 0)
        clipChildren = false
        if (title.isNotBlank()) {
            addView(Ui.display(context, title, if (tv) 20f else 17f, Tokens.palette(context).accent).apply {
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            },
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { bottomMargin = Ui.dp(context, 6) })
        }
    }

    fun addRow(row: View) {
        if (row.isFocusable && row.background == null) row.background = Ui.controlSurface(context)
        addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

/** The artwork is on the outer view; only the settings content observes insets. */
internal fun View.insetSettingsContent(column: View, body: View) {
    val left = body.paddingLeft
    val top = body.paddingTop
    val right = body.paddingRight
    val bottom = body.paddingBottom
    setOnApplyWindowInsetsListener { _, insets ->
        val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
        val safe = compat.getInsets(
            androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
        )
        val ime = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
        column.setPadding(safe.left, safe.top, safe.right, 0)
        body.setPadding(left, top, right, bottom + maxOf(safe.bottom, ime))
        insets
    }
}

/** Preserve platform editing, IME and accessibility, but use the same focus cue in every form. */
internal fun EditText.styleBrowseInput() {
    val palette = Tokens.palette(context)
    fun field(color: Int, height: Int) = Ui.rounded(context, palette.surface, 10f).apply {
        setStroke(Ui.dp(context, height).coerceAtLeast(1), color)
    }
    backgroundTintList = null
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), field(palette.accent, 2))
        addState(intArrayOf(), field(palette.line, 1))
    }
    highlightColor = palette.accentSoft
    // TV remotes cannot type into EditText directly: OK opens QR + remote keyboard.
    if (TvQrInput.isTvInput(context)) {
        val multilineText = (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val label = hint?.toString().orEmpty().ifBlank { contentDescription?.toString().orEmpty() }
        TvQrInput.adapt(
            context,
            this,
            label,
            maxLength = if (multilineText) 262144 else 8192,
        )
    }
    if (Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false)
    if (Build.VERSION.SDK_INT >= 29) {
        textCursorDrawable = GradientDrawable().apply {
            setSize(Ui.dp(context, 2), -1)
            setColor(palette.accent)
        }
    }
}

object SettingsWidgets {

    fun rowPadding(context: Context): IntArray =
        intArrayOf(0, Ui.dp(context, 12), 0, Ui.dp(context, 12))

    fun formatSize(context: Context, bytes: Long): String {
        if (bytes <= 0L) return context.getString(R.string.st_cache_none)
        if (bytes < 1024L * 1024L) {
            val kb = ((bytes + 1023) / 1024).coerceAtLeast(1L)
            return context.getString(R.string.st_bytes_kb, kb)
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return context.getString(R.string.st_bytes_mb, bytes / 1024.0 / 1024.0)
        }
        return context.getString(R.string.st_bytes_gb, bytes / 1024.0 / 1024.0 / 1024.0)
    }

    fun styleSwitch(context: Context, sw: Switch) {
        val palette = Tokens.palette(context)
        sw.showText = false
        sw.background = null
        sw.splitTrack = false
        sw.switchMinWidth = Ui.dp(context, 46)
        sw.trackDrawable = Ui.rounded(context, palette.surface3, 12f).apply {
            setSize(Ui.dp(context, 46), Ui.dp(context, 24))
        }
        val knob = Ui.rounded(context, palette.textDim, 10f).apply {
            setSize(Ui.dp(context, 18), Ui.dp(context, 18))
        }
        sw.thumbDrawable = InsetDrawable(knob, Ui.dp(context, 3))
        // The whole row owns D-pad focus; keep the switch touch-clickable.
        sw.isFocusable = false
        sw.isClickable = true
        sw.minWidth = Ui.dp(context, 48)
        sw.minHeight = Ui.dp(context, 48)
        sw.thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(palette.onAccent, palette.textDim),
        )
        sw.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(palette.accent, palette.surface3),
        )
    }

    fun styleSeek(context: Context, seek: SeekBar) {
        val palette = Tokens.palette(context)
        seek.background = null
        val track = Ui.rounded(context, palette.line, 2f)
        val filled = ClipDrawable(Ui.rounded(context, palette.accent, 2f), Gravity.START, ClipDrawable.HORIZONTAL)
        seek.progressDrawable = LayerDrawable(arrayOf(track, filled)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            for (index in 0..1) {
                setLayerGravity(index, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
                setLayerHeight(index, Ui.dp(context, 3))
            }
        }
        seek.thumb = Ui.rounded(context, palette.accent, 8f).apply {
            setSize(Ui.dp(context, 16), Ui.dp(context, 16))
        }
        seek.progressTintList = ColorStateList.valueOf(palette.accent)
        seek.thumbTintList = ColorStateList.valueOf(palette.accent)
        seek.progressBackgroundTintList = ColorStateList.valueOf(palette.line)
        seek.splitTrack = false
        seek.isFocusable = true
        seek.minimumHeight = Ui.dp(context, 48)
        FocusHelper.attach(seek, 1.03f)
    }

    fun input(context: Context, hint: String, multiline: Boolean = false): EditText {
        val palette = Tokens.palette(context)
        return EditText(Ui.editorContext(context)).apply {
            this.hint = hint
            setTextColor(palette.text)
            setHintTextColor(palette.textFaint)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (Tokens.isTv(context)) 17f else 15f)
            includeFontPadding = false
            setSingleLine(!multiline)
            inputType = if (multiline) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            gravity = if (multiline) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 14), Ui.dp(context, if (multiline) 12 else 0), Ui.dp(context, 14), Ui.dp(context, if (multiline) 12 else 0))
            minHeight = Ui.dp(context, if (multiline) 140 else 50)
            styleBrowseInput()
            isFocusable = true
            isFocusableInTouchMode = !cn.freeplayer.mini.core.ui.Tokens.isTv(context)
        }
    }

    fun actionButton(context: Context, label: String, style: ButtonStyle = ButtonStyle.SECONDARY): FpButton =
        FpButton(context, label, style).apply {
            minimumHeight = Ui.dp(context, if (Tokens.isTv(context)) 48 else 42)
        }
}

/** Tappable row that opens another page / list. */
class SettingActionRow @JvmOverloads constructor(
    context: Context,
    private val titleText: String,
    summary: String = "",
    private val trailing: String = "",
    private val onClick: () -> Unit,
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val summaryView: TextView

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val p = SettingsWidgets.rowPadding(context)
        setPadding(p[0], p[1], p[2], p[3])
        minimumHeight = Ui.dp(context, if (Tokens.isTv(context)) 60 else 52)
        isClickable = true
        isFocusable = true
        FocusHelper.attach(this, 1.02f)
        val column = Ui.column(context)
        val titleView = Ui.text(context, titleText, if (Tokens.isTv(context)) 19f else 16f, palette.text)
        column.addView(titleView)
        summaryView = Ui.text(context, summary, if (Tokens.isTv(context)) 15f else 13f, palette.textDim, maxLines = 2)
        summaryView.visibility = if (summary.isBlank()) GONE else VISIBLE
        column.addView(summaryView, Ui.lp().apply { topMargin = Ui.dp(context, 3) })
        addView(column, Ui.lp(0, weight = 1f))
        if (trailing.isNotEmpty()) {
            addView(Ui.text(context, trailing, if (Tokens.isTv(context)) 15f else 13f, palette.textFaint, maxLines = 1))
        }
        val chevron = FpIconView(context)
        chevron.setIcon(FpIcons.chevron_right, if (Tokens.isTv(context)) 22 else 18, palette.textFaint)
        addView(chevron, Ui.lp(Ui.dp(context, 22), Ui.dp(context, 22)).apply { leftMargin = Ui.dp(context, 4) })
        setOnClickListener { onClick() }
        updateDescription()
    }

    fun setSummary(value: String) {
        summaryView.text = value
        summaryView.visibility = if (value.isBlank()) GONE else VISIBLE
        updateDescription()
    }

    private fun updateDescription() {
        contentDescription = listOf(titleText, summaryView.text?.toString().orEmpty(), trailing)
            .filter { it.isNotBlank() }
            .joinToString("，")
    }
}

/** Title + summary + switch; the row itself is also a large touch target. */
class SettingSwitchRow @JvmOverloads constructor(
    context: Context,
    title: String,
    summary: String = "",
    checked: Boolean,
    private val onChanged: (Boolean) -> Unit,
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val toggle = Switch(context)
    private var binding = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val p = SettingsWidgets.rowPadding(context)
        val inset = if (summary.isBlank()) Ui.dp(context, if (Tokens.isTv(context)) 6 else 2) else p[1]
        setPadding(p[0], inset, p[2], inset)
        minimumHeight = Ui.dp(context, if (Tokens.isTv(context)) 60 else 52)
        isClickable = true
        isFocusable = true
        FocusHelper.attach(this, 1.015f)
        val column = Ui.column(context)
        column.addView(Ui.text(context, title, if (Tokens.isTv(context)) 19f else 16f, palette.text))
        if (summary.isNotEmpty()) {
            column.addView(
                Ui.text(context, summary, if (Tokens.isTv(context)) 15f else 13f, palette.textDim, maxLines = 4),
                Ui.lp().apply { topMargin = Ui.dp(context, 4) },
            )
        }
        addView(column, Ui.lp(0, weight = 1f))
        SettingsWidgets.styleSwitch(context, toggle)
        addView(toggle, Ui.lp(Ui.dp(context, 56), Ui.dp(context, 48)).apply { leftMargin = Ui.dp(context, 12) })
        toggle.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        toggle.isChecked = checked
        toggle.setOnCheckedChangeListener { _: CompoundButton, value: Boolean ->
            if (!binding) onChanged(value)
        }
        setOnClickListener { toggle.isChecked = !toggle.isChecked }
        contentDescription = listOf(title, summary).filter { it.isNotBlank() }.joinToString(", ")
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Switch::class.java.name
        info.isCheckable = true
        info.isChecked = toggle.isChecked
    }

    fun setChecked(value: Boolean, notify: Boolean = false) {
        if (toggle.isChecked == value) return
        binding = true
        toggle.isChecked = value
        binding = false
        if (notify) onChanged(value)
    }
}

/** Title, live value label and a seek bar. Works with D-pad left/right. */
class SettingSliderRow @JvmOverloads constructor(
    context: Context,
    title: String,
    private val minValue: Int,
    private val maxValue: Int,
    private val step: Int,
    initialValue: Int,
    private val formatter: (Int) -> String,
    private val onChanged: (Int) -> Unit,
    summary: String = "",
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val isTv = Tokens.isTv(context)
    private val valueLabel = Ui.text(context, "", if (isTv) 16f else 14f, palette.accent, bold = true)
    private val seek = SeekBar(context)
    private var binding = false

    init {
        orientation = VERTICAL
        val p = SettingsWidgets.rowPadding(context)
        setPadding(p[0], p[1], p[2], p[3])
        val head = Ui.row(context)
        head.addView(Ui.text(context, title, if (isTv) 19f else 16f, palette.text), Ui.lp(weight = 1f))
        head.addView(valueLabel)
        addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (summary.isNotEmpty()) {
            addView(
                Ui.text(context, summary, if (isTv) 15f else 13f, palette.textDim, maxLines = 4),
                Ui.lp().apply { topMargin = Ui.dp(context, 4) },
            )
        }
        seek.max = ((maxValue - minValue) / step).coerceAtLeast(1)
        SettingsWidgets.styleSeek(context, seek)
        addView(seek, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(context, 6)
        })
        contentDescription = title
        seek.contentDescription = title
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val value = valueFor(progress)
                val formatted = formatter(value)
                valueLabel.text = formatted
                androidx.core.view.ViewCompat.setStateDescription(bar, formatted)
                if (fromUser && !binding) onChanged(value)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        setValue(initialValue, notify = false)
    }

    fun setValue(value: Int, notify: Boolean = false) {
        val clamped = value.coerceIn(minValue, maxValue)
        val progress = progressFor(clamped)
        binding = true
        seek.progress = progress
        binding = false
        val formatted = formatter(clamped)
        valueLabel.text = formatted
        androidx.core.view.ViewCompat.setStateDescription(seek, formatted)
        if (notify) onChanged(clamped)
    }

    private fun valueFor(progress: Int): Int =
        (minValue + progress * step).coerceIn(minValue, maxValue)

    private fun progressFor(value: Int): Int =
        ((value - minValue).toFloat() / step).roundToInt().coerceIn(0, seek.max)
}

/** Title + single-select chips. Used for theme, quality and display area. */
class SettingChoiceRow @JvmOverloads constructor(
    context: Context,
    title: String,
    options: List<String>,
    selectedIndex: Int,
    private val onSelect: (Int) -> Unit,
    summary: String = "",
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val isTv = Tokens.isTv(context)
    private val chipViews = ArrayList<FpChip>()
    private val chipRow = cn.freeplayer.mini.feature.sources.ChipFlowLayout(context)

    init {
        orientation = VERTICAL
        val p = SettingsWidgets.rowPadding(context)
        setPadding(p[0], p[1], p[2], p[3])
        addView(Ui.text(context, title, if (isTv) 19f else 16f, palette.text))
        if (summary.isNotEmpty()) {
            addView(
                Ui.text(context, summary, if (isTv) 15f else 13f, palette.textDim, maxLines = 4),
                Ui.lp().apply { topMargin = Ui.dp(context, 4) },
            )
        }
        options.forEachIndexed { index, label ->
            val chip = FpChip(context, label)
            chip.setSelectedChip(index == selectedIndex)
            chip.setOnClickListener {
                setSelected(index)
                onSelect(index)
            }
            chip.minimumHeight = Ui.dp(context, 48)
            chipRow.addView(chip)
            chipViews.add(chip)
        }
        addView(chipRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(context, 8)
        })
    }

    fun setSelected(index: Int) {
        chipViews.forEachIndexed { position, chip ->
            chip.setSelectedChip(position == index)
        }
    }
}

/** Read-only title/value row (cache size, mode label, gateway version). */
class SettingInfoRow @JvmOverloads constructor(
    context: Context,
    title: String,
    value: String = "",
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val valueView = Ui.text(
        context,
        value,
        if (Tokens.isTv(context)) 16f else 13.5f,
        palette.textDim,
    )

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val p = SettingsWidgets.rowPadding(context)
        setPadding(p[0], p[1], p[2], p[3])
        minimumHeight = Ui.dp(context, if (Tokens.isTv(context)) 58 else 50)
        val label = Ui.text(context, title, if (Tokens.isTv(context)) 19f else 16f, palette.text)
        addView(label, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        valueView.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        addView(valueView, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f).apply { leftMargin = Ui.dp(context, 12) })
        setValue(value)
    }

    fun setValue(text: String) {
        valueView.text = text
        valueView.visibility = if (text.isBlank()) GONE else VISIBLE
    }
}