package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.descendants
import cn.freeplayer.mini.core.ui.Ui

/** The title and the programme share a row only if both have room for their controls. */
internal class ProgrammeOpening(
    context: Context,
    private val tv: Boolean,
    private val titleSlot: View,
    private val episodes: LinearLayout,
) : LinearLayout(context) {
    init {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        addView(titleSlot, Ui.lp(LayoutParams.MATCH_PARENT))
        addView(episodes, Ui.lp(LayoutParams.MATCH_PARENT))
    }

    override fun focusSearch(focused: View?, direction: Int): View? {
        if (tv && orientation == HORIZONTAL) {
            val towardEpisodes = if (layoutDirection == LAYOUT_DIRECTION_RTL) FOCUS_LEFT else FOCUS_RIGHT
            if (direction == towardEpisodes && focused != null && focused === titleSlot.findFocus()) {
                val pages = episodes.descendants.filterIsInstance<EpisodePages>().firstOrNull()
                pages?.takeIf { it.visibility == VISIBLE }?.entryTarget()?.let { return it }
            }
        }
        return super.focusSearch(focused, direction)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val wide = width >= Ui.dp(context, 600)
        val margin = Ui.dp(context, programmeInsetDp(tv, wide))
        val threshold = Ui.dp(context, if (tv) 840 else 760)
        val split = episodes.visibility != GONE && width >= threshold * resources.configuration.fontScale.coerceAtLeast(1f)
        val start = if (split) Ui.dp(context, if (tv) 28 else 24) else margin
        if (episodes.paddingStart != start || episodes.paddingEnd != margin) episodes.setPaddingRelative(start, 0, margin, 0)
        orientation = if (split) HORIZONTAL else VERTICAL
        val titleWidth = if (split) width / 2 else LayoutParams.MATCH_PARENT
        titleSlot.layoutParams.width = titleWidth
        episodes.layoutParams.width = if (split) width - titleWidth else LayoutParams.MATCH_PARENT
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
