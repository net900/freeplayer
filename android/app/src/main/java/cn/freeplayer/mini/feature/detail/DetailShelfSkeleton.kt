package cn.freeplayer.mini.feature.detail

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.Ui

/**
 * Visible loading placeholder for detail related shelves. Resolving series,
 * adaptations and recommendations can take several seconds; showing this
 * immediately avoids the false impression that the page has no shelves.
 */
internal class DetailShelfSkeleton(
    context: Context,
    tv: Boolean,
    hpad: Int,
    landscape: Boolean = false,
    cardWidthDp: Int? = null,
) : LinearLayout(context) {
    private val row: LinearLayout
    private val pulse: ObjectAnimator

    init {
        val ink = DetailInk(context)
        orientation = VERTICAL
        setPaddingRelative(Ui.dp(context, hpad), Ui.dp(context, if (tv) 24 else 22), Ui.dp(context, hpad), 0)
        addView(
            Ui.text(
                context,
                context.getString(R.string.detail_related_loading),
                if (tv) 18f else 15f,
                ink.quiet,
            ),
        )
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
        }
        row = Ui.row(context, Gravity.TOP)
        val cardWidth = Ui.dp(context, cardWidthDp ?: if (tv) 156 else 118)
        val pad = Ui.dp(context, 4)
        val coverHeight = if (landscape) (cardWidth - pad * 2) * 9 / 16 else (cardWidth - pad * 2) * 3 / 2
        repeat(5) {
            val card = Ui.column(context).apply { setPadding(pad, pad, pad, pad) }
            card.addView(
                skeleton(context, ink.surface, 10f),
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverHeight),
            )
            card.addView(
                skeleton(context, ink.surface, 5f),
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 14)).apply {
                    topMargin = Ui.dp(context, 8)
                },
            )
            card.addView(
                skeleton(context, ink.line, 4f),
                LayoutParams(Ui.dp(context, 68), Ui.dp(context, 10)).apply {
                    topMargin = Ui.dp(context, 6)
                },
            )
            row.addView(card, LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(
            row,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(
            scroll,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(context, 12)
            },
        )
        pulse = ObjectAnimator.ofFloat(row, View.ALPHA, 0.45f, 0.95f).apply {
            duration = 850L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }
    }

    private fun skeleton(context: Context, color: Int, radius: Float): View =
        View(context).apply { background = Ui.rounded(context, color, radius) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Ui.motionEnabled(context)) {
            pulse.start()
        } else {
            pulse.cancel()
            row.alpha = 0.95f
        }
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }
}
