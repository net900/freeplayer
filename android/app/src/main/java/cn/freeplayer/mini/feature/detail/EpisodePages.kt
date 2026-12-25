package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.storage.EpisodeProgress
import cn.freeplayer.mini.core.ui.Ui

/** The current entry remains identified even while the viewer browses another range. */
internal class EpisodePages(context: Context, private val tv: Boolean, private val open: (Episode) -> Unit) : LinearLayout(context) {
    private val ink = DetailInk(context)
    private fun dp(value: Int) = Ui.dp(context, value)
    internal val currentEntry = Ui.text(context, "", if (tv) 17f else 14f, ink.sand, bold = true).apply {
        setPaddingRelative(dp(8), dp(6), dp(8), dp(6))
        visibility = GONE
    }
    private val ranges = Ui.row(context)
    private val strip = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isFocusable = false
        addView(ranges)
    }
    private val cells = Ui.column(context)
    private var ordered = emptyList<Episode>()
    private var progressById: Map<String, EpisodeProgress> = emptyMap()
    private var currentId = ""
    private var currentNumber = 0
    private var currentIndex = -1
    private var progress = 0f
    private var anchor = 0
    private var columns = 0
    private val pageSize get() = columns * 2

    init {
        orientation = VERTICAL
        addView(currentEntry, Ui.lp(LayoutParams.MATCH_PARENT).apply { bottomMargin = dp(4) })
        addView(strip, Ui.lp(LayoutParams.MATCH_PARENT).apply { bottomMargin = dp(6) })
        addView(cells, Ui.lp(LayoutParams.MATCH_PARENT))
    }

    fun bind(
        episodes: List<Episode>,
        current: String,
        episodeNumber: Int = 0,
        fraction: Float = 0f,
        episodeProgress: Map<String, EpisodeProgress> = emptyMap(),
    ) {
        if (fraction == progress && current == currentId && episodeNumber == currentNumber &&
            ordered == episodes && progressById == episodeProgress
        ) return
        val keep = if (current == currentId) ordered.getOrNull(anchor)?.id else null
        progress = fraction.coerceIn(0f, 1f)
        progressById = episodeProgress
        currentId = current
        currentNumber = episodeNumber
        ordered = episodes
        currentIndex = if (current.isBlank()) -1 else ordered.indexOfFirst { it.id == current }
        anchor = keep?.let { id -> ordered.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: currentIndex.coerceAtLeast(0)
        if (columns > 0) rebuild()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) / resources.displayMetrics.density
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        val cellWidth = (if (tv) 82 else 56) * scale
        val next = (available / cellWidth).toInt().coerceIn(1, if (tv) 12 else 10)
        if (columns != next) {
            columns = next
            rebuild()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun control(label: String, size: Float, surface: Boolean = false, click: () -> Unit): TextView =
        Ui.text(context, label, size, ink.quiet).apply {
            minimumHeight = dp(if (tv) 54 else 48)
            gravity = Gravity.CENTER
            isFocusable = true
            setOnClickListener { click() }
            ink.focus(this, surfaceAtRest = surface)
        }

    internal fun entryTarget(): View? = currentCell() ?: firstCell()

    internal fun focusEpisode(): Boolean = entryTarget()?.requestFocus() == true

    private fun currentCell(): View? = currentId.takeUnless(String::isBlank)?.let { cells.findViewWithTag<View>(it) }

    private fun firstCell(): View? = (cells.getChildAt(0) as? LinearLayout)?.getChildAt(0)

    private fun selectedRange(): View? = if (strip.visibility == VISIBLE && pageSize > 0) ranges.getChildAt(anchor / pageSize) else null

    override fun focusSearch(focused: View?, direction: Int): View? {
        if (tv && direction == FOCUS_DOWN && focused?.parent === ranges) {
            val currentInFirstRow = currentCell()?.takeIf { it.parent === cells.getChildAt(0) }
            return currentInFirstRow ?: firstCell() ?: super.focusSearch(focused, direction)
        }
        if (tv && direction == FOCUS_UP && focused != null && focused.parent === cells.getChildAt(0)) {
            selectedRange()?.let { return it }
        }
        return super.focusSearch(focused, direction)
    }

    private fun rebuild() {
        val focused = if (tv) findFocus() else null
        val episodeFocusId = focused?.tag as? String
        val rangeHadFocus = focused != null && focused.parent === ranges
        ranges.removeAllViews()
        strip.visibility = if (ordered.size > pageSize) VISIBLE else GONE
        if (strip.visibility == VISIBLE) {
            for (start in ordered.indices step pageSize) {
                val end = minOf(start + pageSize, ordered.size) - 1
                val first = ordered[start].index.takeIf { it > 0 } ?: start + 1
                val last = ordered[end].index.takeIf { it > 0 } ?: end + 1
                val range = control(if (first == last) "$first" else "$first–$last", if (tv) 16f else 13f) {
                    if (anchor / pageSize != start / pageSize) {
                        anchor = start
                        showPage()
                        Ui.reveal(cells, 5)
                    }
                }
                range.setPaddingRelative(dp(10), 0, dp(10), 0)
                range.minimumWidth = dp(if (tv) 96 else 68)
                val params = Ui.lp().apply { marginEnd = dp(4) }
                ranges.addView(range, params)
            }
        }
        showPage()
        if (episodeFocusId != null) {
            if (cells.findViewWithTag<View>(episodeFocusId)?.requestFocus() != true) focusEpisode()
        } else if (rangeHadFocus && selectedRange()?.requestFocus() != true) {
            focusEpisode()
        }
    }

    private fun showPage() {
        val page = anchor / pageSize
        for (i in 0 until ranges.childCount) ink.mark(ranges.getChildAt(i) as TextView, i == page)
        selectedRange()?.let { selected ->
            strip.post {
                if (selected === selectedRange()) strip.scrollTo((selected.left - strip.width / 3).coerceAtLeast(0), 0)
            }
        }
        cells.removeAllViews()
        val start = page * pageSize
        val end = minOf(start + pageSize, ordered.size)
        for (rowStart in start until end step columns) {
            val row = Ui.row(context).apply { weightSum = columns.toFloat() }
            for (i in rowStart until minOf(rowStart + columns, end)) {
                val ep = ordered[i]
                val number = ep.index.takeIf { it > 0 }
                val label = number?.toString() ?: ep.title.ifBlank { (i + 1).toString() }
                val cell = control(label, if (tv) 18f else 16f, surface = true) { open(ep) }
                cell.tag = ep.id
                cell.contentDescription = if (number != null || ep.title.isBlank()) {
                    val numbered = context.getString(R.string.detail_episode_single, number ?: i + 1)
                    ep.title.takeIf { it.isNotBlank() && it != label && it != numbered }?.let { "$numbered, $it" } ?: numbered
                } else ep.title
                val isCurrent = currentId.isNotBlank() && ep.id == currentId
                val saved = progressById[ep.id]
                val isDone = saved?.done == true
                ink.mark(cell, isCurrent)
                if (isDone) {
                    cell.text = "✓ $label"
                    cell.contentDescription = cell.contentDescription.toString() + "，" +
                        context.getString(R.string.detail_episode_watched)
                }
                if (isCurrent) {
                    ViewCompat.setStateDescription(cell, context.getString(R.string.detail_last_watched_status))
                } else if (isDone) {
                    ViewCompat.setStateDescription(cell, context.getString(R.string.detail_episode_watched))
                }
                val cellFraction = when {
                    isDone -> 1f
                    saved != null && saved.durationMs > 0 -> saved.progress
                    isCurrent -> progress
                    else -> 0f
                }.coerceIn(0f, 1f)
                if (cellFraction > 0f && !isDone) {
                    val fill = android.graphics.drawable.ClipDrawable(
                        Ui.rounded(context, ink.sand, 2f), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)
                    cell.foreground = android.graphics.drawable.LayerDrawable(arrayOf(fill)).apply {
                        setLayerHeight(0, dp(3))
                        setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
                        setLayerInset(0, dp(8), 0, dp(8), dp(6))
                        level = (cellFraction * 10000).toInt()
                    }
                }
                row.addView(cell, Ui.lp(0, weight = 1f).apply {
                    if (i > rowStart) marginStart = dp(6)
                    bottomMargin = dp(6)
                })
            }
            cells.addView(row, Ui.lp(LayoutParams.MATCH_PARENT))
        }
        showCurrentEntry()
    }

    private fun showCurrentEntry() {
        val episode = ordered.getOrNull(currentIndex)
        val number = episode?.index?.takeIf { it > 0 } ?: currentNumber.takeIf { it > 0 }
        val label = number?.let { context.getString(R.string.detail_episode_single, it) } ?: episode?.title.orEmpty()
        val visible = currentId.isNotBlank() && label.isNotBlank()
        val canJump = visible && currentIndex >= 0 && currentIndex / pageSize != anchor / pageSize
        val restoreFocus = tv && currentEntry.isFocused && !canJump
        currentEntry.visibility = if (visible) VISIBLE else GONE
        currentEntry.text = if (!visible) "" else context.getString(
            if (canJump) R.string.detail_jump_last_watched else R.string.detail_last_watched, label,
        )
        currentEntry.minimumHeight = if (canJump) dp(if (tv) 54 else 48) else 0
        currentEntry.setOnClickListener(if (canJump) OnClickListener {
            anchor = currentIndex
            showPage()
            Ui.reveal(cells, 5)
        } else null)
        currentEntry.isClickable = canJump
        currentEntry.isFocusable = canJump
        if (canJump) ink.focus(currentEntry, surfaceAtRest = true) else currentEntry.background = null
        if (restoreFocus) focusEpisode()
    }
}
