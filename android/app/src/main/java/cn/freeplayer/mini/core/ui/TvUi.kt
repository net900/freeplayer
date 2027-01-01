package cn.freeplayer.mini.core.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.KeyEvent
import android.view.View
import cn.freeplayer.mini.BuildConfig

/**
 * TV-edition focus visual language (inspired by modern 10-foot launchers):
 * dark charcoal surfaces, white capsule for the focused navigation item,
 * white rim on focused posters and a soft translucent pill for selection.
 */
object TvUi {
    val edition: Boolean get() = BuildConfig.TV_EDITION

    private fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun pillBackground(context: Context, radiusDp: Float = 22f): StateListDrawable {
        val palette = Tokens.palette(context)
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(palette.text)
            cornerRadius = dp(context, radiusDp)
        }
        val selected = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(0x2EF5F5F7)
            cornerRadius = dp(context, radiusDp)
        }
        val idle = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(context, radiusDp)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_selected), selected)
            addState(intArrayOf(), idle)
        }
    }

    fun pillTextColors(context: Context): ColorStateList {
        val palette = Tokens.palette(context)
        return ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_focused),
                intArrayOf(android.R.attr.state_selected),
                intArrayOf(),
            ),
            intArrayOf(palette.onAccent, palette.text, palette.textDim),
        )
    }

    /** Subtle idle rim; crisp white rim when focused (cards and input+scan buttons). */
    fun ringForeground(context: Context, radiusDp: Float = 10f, strokeDp: Float = 3f): StateListDrawable {
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(context, radiusDp)
            setStroke(dp(context, strokeDp).toInt().coerceAtLeast(2), 0xFFF5F5F7.toInt())
        }
        val idle = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(context, radiusDp)
            setStroke(maxOf(1, dp(context, 1f).toInt()), 0x24FFFFFF)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    /** Gives a focusable control reliable OK/Enter activation on remotes. */
    fun activateOnEnter(view: View) {
        view.setOnKeyListener { v, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN &&
                (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                v.performClick()
                true
            } else false
        }
    }
}
