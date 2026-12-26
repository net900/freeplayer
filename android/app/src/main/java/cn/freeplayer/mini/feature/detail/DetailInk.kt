package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.TextView
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

/** Selection is a tint, focus is an outline. Both can be present on the same episode. */
internal class DetailInk(context: Context) {
    private val colors = Tokens.palette(context)
    val light = colors.isLight
    val canvas = colors.bg
    val surface = colors.surface
    val line = colors.line
    val text = colors.text
    val quiet = colors.textDim
    val sand = colors.accent
    val onSand = colors.onAccent

    private fun shape(
        context: Context, fill: Int, stroke: Int? = null, primary: Boolean = false, radiusDp: Int? = null,
    ) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = Ui.dp(context, radiusDp ?: if (primary) 12 else 7).toFloat()
        if (stroke != null) setStroke(Ui.dp(context, 3), stroke)
    }

    fun focus(
        view: View, primary: Boolean = false, surfaceAtRest: Boolean = false, radiusDp: Int? = null,
    ) {
        val context = view.context
        val fill = if (primary) sand else if (surfaceAtRest) surface else 0
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                shape(context, if (primary) colors.accentPressed else colors.surface3, primary = primary, radiusDp = radiusDp))
            addState(intArrayOf(android.R.attr.state_focused),
                shape(context, if (primary) colors.accentPressed else surface, if (primary) text else sand, primary, radiusDp))
            addState(intArrayOf(android.R.attr.state_selected), shape(context, colors.accentSoft, radiusDp = radiusDp))
            addState(intArrayOf(), shape(context, fill, primary = primary, radiusDp = radiusDp))
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) view.defaultFocusHighlightEnabled = false
    }

    fun mark(view: TextView, selected: Boolean) {
        view.isSelected = selected
        view.setTextColor(if (selected) sand else quiet)
        view.paint.isFakeBoldText = selected
    }
}
