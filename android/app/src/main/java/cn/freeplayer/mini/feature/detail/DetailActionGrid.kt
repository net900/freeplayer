package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.view.View
import android.view.ViewGroup
import cn.freeplayer.mini.core.ui.Ui

/**
 * Secondary actions. Phones wrap compact chips by their natural width so a
 * single action stays modest; wider windows keep equal-width tiles in columns.
 */
internal class DetailActionGrid(context: Context) : ViewGroup(context) {
    private val actions = ArrayList<View>()
    private val gap = Ui.dp(context, 6)
    private val flowGap = Ui.dp(context, 8)
    private var columns = 4
    private var flow = false
    private var rowHeights = IntArray(0)
    private val flowRows = ArrayList<IntArray>()

    val actionCount: Int get() = actions.size

    fun firstAction(): View? = actions.firstOrNull()

    fun addAction(action: View, at: Int = actions.size) {
        if (action.parent === this) {
            actions.remove(action)
            removeView(action)
        }
        actions.add(at.coerceIn(0, actions.size), action)
        addView(action)
        requestLayout()
    }

    fun removeAction(action: View) {
        if (actions.remove(action)) {
            removeView(action)
            requestLayout()
        }
    }

    fun clearActions() {
        if (actions.isNotEmpty()) actions.clear()
        removeAllViews()
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams =
        LayoutParams(context, attrs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            paddingLeft + paddingRight + Ui.dp(context, 280)
        } else {
            MeasureSpec.getSize(widthMeasureSpec)
        }
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val widthDp = (inner / resources.displayMetrics.density).toInt()
        flow = widthDp < 600
        if (flow) measureFlow(width, inner, heightMeasureSpec) else measureGrid(width, inner, widthDp, heightMeasureSpec)
    }

    private fun measureFlow(width: Int, inner: Int, heightMeasureSpec: Int) {
        flowRows.clear()
        val rows = ArrayList<IntArray>()
        val heights = ArrayList<Int>()
        val childWidthSpec = MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var row = ArrayList<Int>()
        var rowWidth = 0
        var rowHeight = 0
        actions.forEachIndexed { index, child ->
            child.measure(childWidthSpec, childHeightSpec)
            if (child.measuredWidth > inner) {
                child.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), childHeightSpec)
            }
            val nextWidth = if (row.isEmpty()) child.measuredWidth else rowWidth + flowGap + child.measuredWidth
            if (row.isNotEmpty() && nextWidth > inner) {
                rows.add(row.toIntArray())
                heights.add(rowHeight)
                row = ArrayList()
                rowWidth = 0
                rowHeight = 0
            }
            row.add(index)
            rowWidth = if (row.size == 1) child.measuredWidth else rowWidth + flowGap + child.measuredWidth
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        if (row.isNotEmpty()) {
            rows.add(row.toIntArray())
            heights.add(rowHeight)
        }
        rows.forEach(flowRows::add)
        rowHeights = heights.toIntArray()
        var totalHeight = paddingTop + paddingBottom
        if (rowHeights.size > 1) totalHeight += flowGap * (rowHeights.size - 1)
        for (height in rowHeights) totalHeight += height
        setMeasuredDimension(width, resolveSize(totalHeight, heightMeasureSpec))
    }

    private fun measureGrid(width: Int, inner: Int, widthDp: Int, heightMeasureSpec: Int) {
        val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
        columns = when {
            widthDp >= 600 -> 6
            widthDp >= 480 -> 5
            widthDp < 300 || fontScale >= 1.3f -> 3
            else -> 4
        }.coerceAtLeast(1)
        val cellWidth = ((inner - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val rows = (actions.size + columns - 1) / columns
        rowHeights = IntArray(rows)
        val childWidthSpec = MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        actions.forEachIndexed { index, child ->
            child.measure(childWidthSpec, childHeightSpec)
            val row = index / columns
            if (child.measuredHeight > rowHeights[row]) rowHeights[row] = child.measuredHeight
        }
        var totalHeight = paddingTop + paddingBottom
        if (rows > 1) totalHeight += gap * (rows - 1)
        for (height in rowHeights) totalHeight += height
        setMeasuredDimension(width, resolveSize(totalHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (flow) {
            layoutFlow()
            return
        }
        if (columns <= 0) return
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val cellWidth = ((inner - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val rows = rowHeights.size
        var y = paddingTop
        for (row in 0 until rows) {
            for (col in 0 until columns) {
                val index = row * columns + col
                if (index >= actions.size) break
                val child = actions[index]
                val visualCol = if (rtl) columns - 1 - col else col
                val left = paddingLeft + visualCol * (cellWidth + gap)
                val right = if (visualCol == columns - 1) width - paddingRight else left + cellWidth
                child.layout(left, y, right, y + rowHeights[row])
            }
            y += rowHeights[row] + if (row < rows - 1) gap else 0
        }
    }

    private fun layoutFlow() {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = paddingTop
        for (rowIndex in flowRows.indices) {
            val row = flowRows[rowIndex]
            val rowHeight = rowHeights.getOrElse(rowIndex) { 0 }
            if (rtl) {
                var x = width - paddingRight
                for (index in row) {
                    val child = actions[index]
                    x -= child.measuredWidth
                    child.layout(x, y, x + child.measuredWidth, y + rowHeight)
                    x -= flowGap
                }
            } else {
                var x = paddingLeft
                for (index in row) {
                    val child = actions[index]
                    child.layout(x, y, x + child.measuredWidth, y + rowHeight)
                    x += child.measuredWidth + flowGap
                }
            }
            y += rowHeight + if (rowIndex < flowRows.size - 1) flowGap else 0
        }
    }
}
