package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.view.View
import android.view.ViewGroup
import cn.freeplayer.mini.core.ui.Ui

/**
 * Equal-width action tiles that wrap onto additional rows instead of hiding
 * later actions behind a horizontal scroll. The column count adapts to the
 * window width and display font scale so every action stays visible.
 */
internal class DetailActionGrid(context: Context) : ViewGroup(context) {
    private val actions = ArrayList<View>()
    private val gap = Ui.dp(context, 6)
    private var columns = 4
    private var rowHeights = IntArray(0)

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
        setMeasuredDimension(
            resolveSize(width, widthMeasureSpec),
            resolveSize(totalHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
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
}
