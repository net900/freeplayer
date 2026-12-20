package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.view.MotionEvent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

enum class ButtonStyle { PRIMARY, SECONDARY, OUTLINE, GHOST, DANGER }

/**
 * Primary actions carry the accent. Utility and destructive actions keep their own text hierarchy.
 */
class FpButton @JvmOverloads constructor(
    context: Context,
    label: String = "",
    style: ButtonStyle = ButtonStyle.PRIMARY,
    iconCode: String? = null,
) : FrameLayout(context) {

    private val palette = Tokens.palette(context)
    private var currentStyle: ButtonStyle = style
    private val row = LinearLayout(context)
    private val icon = FpIconView(context)
    private val text = TextView(context)
    private val progress by lazy {
        ProgressBar(context).also { spinner ->
            addView(spinner, LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
    }
    private var loading = false

    init {
        isFocusable = true
        isClickable = true
        minimumHeight = dp(if (Tokens.isTv(context)) 52 else 48)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        val inset = dp(if (iconCode == null) 16 else 12)
        row.setPadding(inset, 0, inset, 0)
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        icon.visibility = if (iconCode == null) GONE else VISIBLE
        icon.setIcon(iconCode ?: "", if (Tokens.isTv(context)) 22 else 19, textColor())
        val iconParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) }
        row.addView(icon, iconParams)
        text.text = label
        text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (Tokens.isTv(context)) 17f else 15f)
        text.setTextColor(textColor())
        text.includeFontPadding = false
        text.gravity = Gravity.CENTER
        text.letterSpacing = 0.01f
        text.maxLines = 2
        text.ellipsize = android.text.TextUtils.TruncateAt.END
        row.addView(text)
        val rowParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        }
        addView(row, rowParams)
        applyStyle()
        FocusHelper.attach(this, 1.05f)
    }

    fun setLoading(value: Boolean) {
        if (value == loading) return
        loading = value
        progress.indeterminateTintList = android.content.res.ColorStateList.valueOf(textColor())
        progress.visibility = if (value) VISIBLE else GONE
        row.visibility = if (value) INVISIBLE else VISIBLE
        isClickable = !value
        isEnabled = !value
        alpha = if (value) 0.8f else 1f
    }

    fun setLabel(value: String) {
        text.text = value
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
    }

    private fun textColor(): Int = when (currentStyle) {
        ButtonStyle.PRIMARY -> palette.onAccent
        ButtonStyle.DANGER -> if (palette.isLight) palette.danger else 0xFFFF787D.toInt()
        ButtonStyle.SECONDARY -> palette.text
        ButtonStyle.OUTLINE -> palette.text
        ButtonStyle.GHOST -> palette.textDim
    }

    fun setFpStyle(style: ButtonStyle) {
        if (currentStyle == style) return
        currentStyle = style
        text.setTextColor(textColor())
        icon.setTextColor(textColor())
        applyStyle()
    }

    private fun applyStyle() {
        background = when (currentStyle) {
            ButtonStyle.PRIMARY -> Ui.controlSurface(context, colors = palette, primary = true)
            ButtonStyle.SECONDARY -> Ui.controlSurface(context, palette.surface2, colors = palette)
            ButtonStyle.OUTLINE -> Ui.rounded(context, 0, 10f).apply { setStroke(dp(1), palette.line) }
            else -> null
        }
        text.typeface = when (currentStyle) {
            ButtonStyle.PRIMARY, ButtonStyle.DANGER -> FpType.display(context)
            else -> FpType.body(context, medium = currentStyle != ButtonStyle.GHOST)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** The glyph is the only visible element. Keep the touch area independent of it. */
class FpIconButton @JvmOverloads constructor(
    context: Context,
    private val iconCode: String = "",
    private val sizeDp: Int = 48,
) : FrameLayout(context) {
    private val palette = Tokens.palette(context)
    private var tintColor = palette.text
    val icon = FpIconView(context)

    init {
        isFocusable = true
        isClickable = true
        val size = dp(maxOf(sizeDp, 48))
        layoutParams = LayoutParams(size, size)
        icon.setIcon(iconCode, if (Tokens.isTv(context)) 27 else 24, tintColor)
        addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        FocusHelper.attach(this, 1.1f)
    }

    fun setIcon(code: String) = icon.setIcon(code, if (Tokens.isTv(context)) 27 else 24, tintColor)

    fun setTint(color: Int) {
        tintColor = color
        icon.setTextColor(color)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** No plate or focus frame: a focused TV target comes forward, not its background. */
object FocusHelper {
    fun attach(view: View, scale: Float = 1.06f) {
        if (!Tokens.isTv(view.context)) {
            val pressedScale = if (view is FpIconButton) .90f else .97f
            view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> resize(v, pressedScale, 80)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resize(v, 1f, 140)
                }
                false
            }
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) view.setDefaultFocusHighlightEnabled(false)
        val resting = if (view is FpIconButton) .74f else .88f
        if (view.isEnabled) view.alpha = resting
        view.setOnFocusChangeListener { v, focused ->
            v.translationZ = if (focused) Ui.dp(v.context, 2).toFloat() else 0f
            resize(v, if (focused) scale else 1f, 150)
            if (v.isEnabled) v.alpha = if (focused) 1f else resting
            if (v is TextView) v.paint.isFakeBoldText = focused
            v.invalidate()
        }
    }

    private fun resize(view: View, factor: Float, duration: Long) {
        if (Ui.motionEnabled(view.context)) {
            view.animate().scaleX(factor).scaleY(factor).setDuration(duration).start()
        } else {
            view.scaleX = factor
            view.scaleY = factor
        }
    }
}
