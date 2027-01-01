package cn.freeplayer.mini.feature.search

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvQrInput
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView

/** Title and source above a persistent editor. History, suggestions and results never replace its IME connection. */
internal class SearchBar(
    context: Context,
    back: () -> Unit,
    private val edited: (String) -> Unit,
    private val submit: (String) -> Unit,
    focusContent: () -> Boolean,
) : LinearLayout(context) {
    private val palette = Tokens.palette(context)
    private val tv = Tokens.isTv(context)
    private val compact = resources.configuration.screenWidthDp < 400
    private val editingContext = Ui.editorContext(context)
    private val editor = EditText(editingContext)
    private val backButton = FpIconButton(context, FpIcons.arrow_back)
    private val clear = FpIconButton(context, FpIcons.close)
    private val action = Button(context)
    private val field = Ui.row(context)
    private val queryRow = Ui.row(context)
    private val sourceLabel = Ui.text(context, "", if (tv) 16f else 12f, palette.textDim, maxLines = 1)
    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)
    private var updating = false
    val query get() = editor.text.toString().trim()
    val editing get() = editor.hasFocus()
    val focusParked get() = backButton.hasFocus()
    val editorId = View.generateViewId()

    init {
        orientation = VERTICAL
        clipChildren = false
        val edge = dp(searchEdgeDp(context))
        setPaddingRelative(edge, dp(if (tv) 20 else 6), edge, dp(if (tv) 20 else 14))
        addView(Ui.row(context).apply {
            addView(backButton.apply {
                id = View.generateViewId()
                contentDescription = context.getString(R.string.action_back)
                applySearchFocus(10f)
                setOnClickListener { back() }
            }, Ui.lp(dp(48), dp(48)))
            addView(Ui.display(context, context.getString(R.string.nav_search), if (tv) 32f else 25f, maxLines = 1).apply {
                ViewCompat.setAccessibilityHeading(this, true)
            }, Ui.lp(0, weight = 1f).apply { marginStart = dp(8) })
            addView(sourceLabel.apply {
                visibility = GONE
                maxWidth = dp((resources.configuration.screenWidthDp / 3).coerceIn(96, 260))
            }, Ui.lp().apply { marginStart = dp(10) })
        }, Ui.lp(MATCH_PARENT))

        field.apply {
            background = searchOutline(context, palette.surface, 12f, palette.line)
            setPaddingRelative(dp(if (compact) 8 else 12), 0, dp(2), 0)
            addView(FpIconView(context).apply {
                setIcon(FpIcons.search, if (tv) 24 else 20, palette.textDim)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, Ui.lp(dp(24), dp(36)))
        }
        editor.apply {
            id = editorId
            backgroundTintList = null
            background = null
            if (Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            hint = context.getString(R.string.search_hint)
            ellipsize = null
            setTextColor(palette.text)
            setHintTextColor(palette.textDim)
            setLinkTextColor(palette.accent)
            highlightColor = (palette.accent and 0x00FFFFFF) or (if (palette.isLight) 0x38000000 else 0x53000000)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, when { tv -> 22f; compact -> 16f; else -> 18f })
            typeface = FpType.body(context, medium = true)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minHeight = dp(if (tv) 62 else 54)
            setPaddingRelative(dp(6), dp(8), dp(4), dp(8))
            setOnFocusChangeListener { _, focused ->
                field.background = searchOutline(context, palette.surface, 12f,
                    if (focused) palette.accent else palette.line, strokeDp = if (focused) 2 else 1)
            }
            doAfterTextChanged {
                updateActions()
                if (!updating) edited(query)
            }
            setOnEditorActionListener { _, id, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER || event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (id != EditorInfo.IME_ACTION_SEARCH && !enter) return@setOnEditorActionListener false
                if (event == null || (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)) submitQuery()
                true
            }
            setOnKeyListener { _, key, event ->
                if (!tv) return@setOnKeyListener false
                val start = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
                when (key) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> start && focusContent()
                    // Remote OK edits; the explicit search action and keyboard Enter submit.
                    KeyEvent.KEYCODE_DPAD_CENTER -> {
                        if (start) {
                            if (TvQrInput.isTvInput(context)) {
                                TvQrInput.show(context, editor, context.getString(R.string.nav_search), 128) { submitQuery() }
                            } else edit(showKeyboard = true)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (start) submitQuery()
                        true
                    }
                    else -> false
                }
            }
        }
        field.addView(editor, Ui.lp(0, weight = 1f))
        if (tv) {
            TvQrInput.adapt(
                context, editor, context.getString(R.string.nav_search), maxLength = 128,
                onReceived = { submitQuery() }, handleKeys = false,
            )
            field.addView(
                TvQrInput.button(context, editor, context.getString(R.string.nav_search), maxLength = 128) { submitQuery() },
                Ui.lp(dp(48), dp(48)).apply { marginStart = dp(4) },
            )
        }
        field.addView(clear.apply {
            setTint(palette.textDim)
            applySearchFocus(10f)
            contentDescription = context.getString(R.string.search_clear_input)
            setOnClickListener { editor.text.clear(); edit(showKeyboard = !tv) }
        }, Ui.lp(dp(48), dp(48)))
        queryRow.addView(field, Ui.lp(0, weight = 1f))
        action.apply {
            text = context.getString(R.string.action_search)
            setAllCaps(false)
            setSingleLine(true)
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (tv) 18f else 15f)
            typeface = FpType.display(context)
            setPaddingRelative(dp(if (compact) 8 else 14), dp(6), dp(if (compact) 8 else 14), dp(6))
            minWidth = dp(if (tv) 90 else 52)
            minHeight = dp(if (tv) 62 else 54)
            stateListAnimator = null
            backgroundTintList = null
            setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(palette.textFaint, palette.onAccent, palette.onAccent)))
            background = StateListDrawable().apply {
                addState(intArrayOf(-android.R.attr.state_enabled), Ui.rounded(context, palette.surface2, 12f))
                addState(intArrayOf(), Ui.controlSurface(context, radius = 12f, colors = palette, primary = true))
            }
            setOnClickListener { submitQuery() }
            if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            FocusHelper.attach(this, 1.03f)
        }
        queryRow.addView(action, Ui.lp().apply { marginStart = dp(if (tv) 12 else 8) })
        addView(queryRow, Ui.lp(MATCH_PARENT).apply { topMargin = dp(if (tv) 14 else 8) })
        editor.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitHint() }
        if (tv) {
            backButton.nextFocusDownId = editorId
            for (control in listOf(backButton, clear, action)) {
                control.setOnKeyListener { _, key, event ->
                    key == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN &&
                        event.repeatCount == 0 && (focusContent() || (control === backButton && requestEditorFocus()))
                }
            }
        }
        updateActions()
    }

    fun setSource(name: String?) {
        sourceLabel.text = name?.takeIf(String::isNotBlank)?.let {
            context.getString(R.string.search_source_label, cn.freeplayer.mini.core.source.displaySourceName(it))
        }
        sourceLabel.visibility = if (sourceLabel.text.isNullOrEmpty()) GONE else VISIBLE
    }

    /** Back remains available even if a stale search intent points to a source without search. */
    fun setAvailable(available: Boolean) {
        if (!available && editing) {
            dismissKeyboard()
            if (tv) parkFocus()
        }
        queryRow.visibility = if (available) VISIBLE else GONE
        updateActions()
    }

    fun setQuery(value: String) {
        if (editor.text.toString() == value) return
        updating = true
        editor.setText(value)
        editor.setSelection(value.length)
        updating = false
    }

    fun edit(showKeyboard: Boolean, selectAll: Boolean = false) {
        if (!requestEditorFocus()) return
        if (selectAll) editor.selectAll()
        if (showKeyboard) editor.post {
            if (editor.isAttachedToWindow && editing) keyboard?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun requestEditorFocus(): Boolean = queryRow.visibility == VISIBLE && editor.requestFocus()

    fun parkFocus() { backButton.requestFocus() }

    fun dismissKeyboard() {
        keyboard?.hideSoftInputFromWindow(editor.windowToken, 0)
        if (!tv) editor.clearFocus()
    }

    private fun updateActions() {
        clear.visibility = if (editor.text.isNullOrEmpty()) GONE else VISIBLE
        action.isEnabled = query.isNotEmpty()
        action.isFocusable = action.isEnabled
        fitHint()
    }

    /** Keep a complete localized hint; fall back to the short phrase before any mid-word cut. */
    private fun fitHint() {
        val full = context.getString(R.string.search_hint)
        val short = context.getString(R.string.search_hint_short)
        val available = editor.width - editor.compoundPaddingLeft - editor.compoundPaddingRight - dp(4)
        editor.hint = if (available > 0 && editor.paint.measureText(full) > available) short else full
    }

    private fun submitQuery() { query.takeIf(String::isNotEmpty)?.let(submit) }

    private fun dp(value: Int) = Ui.dp(context, value)
}

private fun searchOutline(context: Context, color: Int, radius: Float, stroke: Int, strokeDp: Int = 1) =
    Ui.rounded(context, color, radius).apply { setStroke(Ui.dp(context, strokeDp), stroke) }

internal fun searchEdgeDp(context: Context): Int = when {
    Tokens.isTv(context) -> 48
    Tokens.isTablet(context) -> 32
    else -> 16
}

/** Explicit focus/press states keep platform/OEM highlight colors out of search interactions. */
internal fun View.applySearchFocus(radius: Float, resting: Int = Color.TRANSPARENT) {
    val palette = Tokens.palette(context)
    if (Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false)
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), searchOutline(context, palette.surface2, radius, palette.accent, 2))
        addState(intArrayOf(android.R.attr.state_pressed), Ui.rounded(context, palette.accentSoft, radius))
        addState(intArrayOf(), Ui.rounded(context, resting, radius))
    }
}
