package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import cn.freeplayer.mini.core.ui.Tokens
import kotlin.math.max

/** Time in milliseconds. Dragging previews a separate playhead; only release commits it. */
class FpSeekBar(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val tv = Tokens.isTv(context)
    // Keep the 7 dp drag thumb inside the hit area without wasting compact row space.
    private val inset = (if (tv) 15 else 8) * dp
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x45FFFFFF }
    private val buffer = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
    private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Tokens.dark.accent }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Tokens.dark.text }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55E9C18E }
    private var fineScrubbed = false
    private var lastX = 0f
    private var startY = 0f
    private var dragFraction = 0f
    var dragging = false
        private set
    var durationMs = 0L
        set(value) {
            if (field == value) return
            field = max(0L, value)
            if (field == 0L) cancelDrag()
            updateFocusable()
            invalidate()
        }
    var positionMs = 0L
        set(value) {
            field = value.coerceIn(0L, if (durationMs > 0) durationMs else Long.MAX_VALUE)
            if (!dragging) invalidate()
        }
    var bufferedMs = 0L
        set(value) {
            if (field == value) return
            field = value.coerceAtLeast(0)
            invalidate()
        }
    var onSeekStart: (() -> Unit)? = null
    var onSeekPreview: ((Long) -> Unit)? = null
    var onSeekEnd: ((Long) -> Unit)? = null
    var onSeekCancel: (() -> Unit)? = null

    /** Room guests see progress without an actionable thumb. */
    var interactive = true
        set(value) {
            if (value == field) return
            field = value
            if (!value) cancelDrag()
            updateFocusable()
            invalidate()
        }

    var onFocusInvalidated: (() -> Unit)? = null

    private fun updateFocusable() {
        val canFocus = tv && interactive && durationMs > 0
        if (canFocus == isFocusable) return
        val restore = isFocused && !canFocus
        isFocusable = canFocus
        if (restore) onFocusInvalidated?.invoke()
    }

    init {
        isFocusable = false
        if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false)
        minimumHeight = (48 * dp).toInt()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setOnFocusChangeListener { _, _ -> invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(minimumHeight, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val span = width - 2 * inset
        if (span <= 0) return
        val cy = height * 0.5f
        val engaged = dragging || isFocused
        val radius = if (engaged) 3f * dp else 1.5f * dp
        canvas.drawRoundRect(inset, cy - radius, width - inset, cy + radius, radius, radius, track)
        if (durationMs <= 0) return
        val buffered = inset + span * (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f)
        val current = inset + span * (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        val thumb = if (dragging) inset + span * dragFraction else current
        canvas.drawRoundRect(inset, cy - radius, buffered, cy + radius, radius, radius, buffer)
        canvas.drawRoundRect(inset, cy - radius, thumb, cy + radius, radius, radius, played)
        if (!interactive) return
        if (engaged) canvas.drawCircle(thumb, cy, 12f * dp, halo)
        if (dragging) canvas.drawCircle(current, cy, 3f * dp, thumbPaint)
        canvas.drawCircle(thumb, cy, (if (engaged) 7f else 4f) * dp, thumbPaint)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive || durationMs <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                fineScrubbed = false
                startY = event.y
                lastX = event.x
                onSeekStart?.invoke()
                updateDrag(event.x)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) moveDrag(event)
            MotionEvent.ACTION_UP -> if (dragging) {
                moveDrag(event)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                commit((dragFraction * durationMs).toLong())
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelDrag()
        }
        return true
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) cancelDrag()
    }

    private fun cancelDrag() {
        if (!dragging) return
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        onSeekCancel?.invoke()
        invalidate()
    }

    // Moving above the rail slows scrubbing without snapping to absolute X on release.
    private fun moveDrag(event: MotionEvent) {
        val delta = event.x - lastX
        lastX = event.x
        if (delta == 0f) return
        val fine = startY - event.y >= 56f * dp
        if (fine) fineScrubbed = true
        if (!fineScrubbed) updateDrag(event.x)
        else updateDrag(inset + dragFraction * (width - 2 * inset) + delta * (if (fine) .25f else 1f))
    }

    private fun updateDrag(x: Float) {
        dragFraction = ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
        invalidate()
        onSeekPreview?.invoke((dragFraction * durationMs).toLong())
    }

    private fun commit(value: Long) {
        positionMs = value.coerceIn(0L, durationMs)
        onSeekEnd?.invoke(positionMs)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!interactive || durationMs <= 0) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> commit(positionMs - 10_000L)
            KeyEvent.KEYCODE_DPAD_RIGHT -> commit(positionMs + 10_000L)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = if (interactive) "android.widget.SeekBar" else "android.widget.ProgressBar"
        if (durationMs <= 0) return
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, durationMs.toFloat(), positionMs.toFloat(),
        )
        if (interactive) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (interactive && durationMs > 0) {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> commit(positionMs + 10_000L)
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> commit(positionMs - 10_000L)
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                    val key = AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE
                    if (arguments?.containsKey(key) != true) return false
                    commit(arguments.getFloat(key).toLong())
                }
                else -> return super.performAccessibilityAction(action, arguments)
            }
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }
}
