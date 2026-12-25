package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

/** Three text targets on the picture. A clean feed has no active hit area here. */
internal class CinemaTabs(context: Context) : LinearLayout(context) {
    private val palette = Tokens.palette(context)
    private var current = -1
    private var overVideo = false
    private var clean = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setOnApplyWindowInsetsListener { _, insets ->
            val safe = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val side = Ui.dp(context, 16) + maxOf(safe.left, safe.right)
            setPadding(side, Ui.dp(context, 12), side, safe.bottom + Ui.dp(context, 4))
            insets
        }
    }

    fun addTab(label: String, select: () -> Unit) {
        val tab = Ui.text(context, label, 16f, maxLines = 1).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            setOnClickListener { select() }
            FocusHelper.attach(this)
        }
        addView(tab, Ui.lp(0, Ui.dp(context, 52), 1f))
    }

    fun select(index: Int, video: Boolean) {
        if (index !in 0 until childCount || (index == current && video == overVideo)) return
        current = index
        overVideo = video
        // FeedPageView supplies its own lower falloff. Lists only need a local fade
        // where rows scroll under text, never a dock-shaped background.
        val colors = if (index == 0) Tokens.dark else palette
        background = if (video) null else Ui.scrim(intArrayOf(
            Ui.withAlpha(colors.bg, 0), Ui.withAlpha(colors.bg, 0xF8), colors.bg,
        ), floatArrayOf(0f, .28f, 1f))
        for (i in 0 until childCount) {
            val label = getChildAt(i) as TextView
            label.isSelected = i == index
            label.typeface = if (label.isSelected) FpType.display(context) else FpType.body(context)
            label.setTextColor(if (label.isSelected) colors.accent else if (video) colors.text else colors.textDim)
            label.foreground = if (label.isSelected) Ui.selectionMark(context, colors.accent) else null
            if (label.isSelected && label.isLaidOut && Ui.motionEnabled(context)) {
                label.translationY = Ui.dp(context, 4).toFloat()
                label.animate().translationY(0f).setDuration(160L).start()
            }
            if (video) label.setShadowLayer(3f, 0f, 1.5f, 0xB3000000.toInt()) else label.paint.clearShadowLayer()
        }
    }

    fun setClean(value: Boolean) {
        if (clean == value) return
        clean = value
        animate().cancel()
        importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        val target = if (value) 0f else 1f
        visibility = VISIBLE
        if (isLaidOut && Ui.motionEnabled(context)) {
            animate().alpha(target).setDuration(if (value) 240L else 160L).withEndAction {
                if (clean) visibility = INVISIBLE
            }.start()
        } else {
            alpha = target
            if (value) visibility = INVISIBLE
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = !clean && super.dispatchTouchEvent(ev)
}
