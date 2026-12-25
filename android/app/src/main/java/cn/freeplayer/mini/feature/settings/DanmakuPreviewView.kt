package cn.freeplayer.mini.feature.settings

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.Ui

/**
 * One-line danmaku preview that uses exactly the persisted settings: font
 * size, opacity, color, speed and visible area. The animation is stopped when
 * the view detaches so no frame callbacks leak.
 */
class DanmakuPreviewView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sampleText = context.getString(R.string.st_dm_preview_text)
    private val sampleUser = context.getString(R.string.st_dm_preview_user)

    private var textSizeSp = 15
    private var opacity = 90
    private var speed = 100
    private var area = 100
    private var textColor = Color.WHITE
    private var showUser = false

    private var displayText = sampleText
    private var offset = 0f
    private var measuredWidth = 0f
    private var animator: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.st_dm_preview)
        applySettings(textSizeSp, opacity, speed, area, "#FFFFFF", showUser)
    }

    fun applySettings(
        fontSp: Int,
        opacityPercent: Int,
        speedPercent: Int,
        areaPercent: Int,
        colorHex: String,
        showUser: Boolean,
    ) {
        textSizeSp = fontSp.coerceIn(10, 28)
        opacity = opacityPercent.coerceIn(20, 100)
        speed = speedPercent.coerceIn(50, 200)
        area = areaPercent.coerceIn(25, 100)
        this.showUser = showUser
        textColor = runCatching { Color.parseColor(colorHex.ifBlank { "#FFFFFF" }) }
            .getOrDefault(Color.WHITE)
        displayText = if (showUser) "$sampleUser：$sampleText" else sampleText
        paint.textSize = Ui.sp(context, textSizeSp) * resources.displayMetrics.scaledDensity
        paint.color = textColor
        paint.alpha = opacity * 255 / 100
        measuredWidth = paint.measureText(displayText)
        restart()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        restart()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restart()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val w = width.toFloat()
        if (h <= 0f || w <= 0f) return

        val zoneHeight = h * (area / 100f)
        val baseline = ((zoneHeight - paint.ascent() - paint.descent()) / 2f).coerceAtLeast(-paint.ascent())
        canvas.drawText(displayText, offset, baseline, paint)
    }

    private fun restart() {
        animator?.cancel()
        animator = null
        val w = width.toFloat()
        if (w <= 0f || measuredWidth <= 0f || !isAttachedToWindow) {
            offset = w
            invalidate()
            return
        }
        // Preview a single approach at the selected speed, then leave the sample readable.
        val duration = 2400L * 100L / speed
        val resting = ((w - measuredWidth) / 2f).coerceAtLeast(0f)
        if (!Ui.motionEnabled(context)) {
            offset = resting
            invalidate()
            return
        }
        offset = w
        animator = ValueAnimator.ofFloat(w, resting).apply {
            this.duration = duration
            interpolator = LinearInterpolator()
            addUpdateListener {
                offset = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
}