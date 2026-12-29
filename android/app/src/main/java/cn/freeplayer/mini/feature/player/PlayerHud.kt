package cn.freeplayer.mini.feature.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.ThumbStrip
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import kotlin.math.abs
import kotlin.math.floor

/** Keep white glyphs readable on bright footage, without a persistent video overlay. */
internal fun android.widget.TextView.videoShadow() {
    val dp = resources.displayMetrics.density
    setShadowLayer(2.5f * dp, 0f, dp, 0xAE000000.toInt())
}

/** Short-lived readout, independent of whether the playback controls are showing. */
internal class PlayerHud(context: Context) : FrameLayout(context) {
    private val message = Ui.text(context, "", if (Tokens.isTv(context)) 19f else 14f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        videoShadow()
        val x = Ui.dp(context, 18)
        val y = Ui.dp(context, 12)
        setPadding(x, y, x, y)
    }
    private val meter = GestureMeter(context)
    private var dismissing = false

    init {
        visibility = GONE
        background = Ui.rounded(context, 0xDF0B0F17.toInt(), 14f)
        addView(message, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(meter, LayoutParams(Ui.dp(context, if (Tokens.isTv(context)) 288 else 228), Ui.dp(context, if (Tokens.isTv(context)) 74 else 60)))
    }

    fun notice(label: String) {
        message.text = label
        present(false)
    }

    fun preview(target: Long, origin: Long, duration: Long) {
        meter.seek(target, origin, duration)
        present(true)
    }

    fun level(volume: Boolean, value: Float) {
        meter.level(volume, value)
        present(true)
    }

    private fun present(showMeter: Boolean) {
        meter.visibility = if (showMeter) VISIBLE else GONE
        message.visibility = if (showMeter) GONE else VISIBLE
        if (visibility == VISIBLE && !dismissing) return
        animate().cancel()
        dismissing = false
        if (!Ui.motionEnabled(context)) {
            alpha = 1f
            translationY = 0f
            visibility = VISIBLE
            return
        }
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = Ui.dp(context, 5).toFloat()
            visibility = VISIBLE
        }
        animate().alpha(1f).translationY(0f).setDuration(Tokens.motionMicroMs).start()
    }

    fun dismiss() {
        if (visibility != VISIBLE || dismissing) return
        animate().cancel()
        dismissing = true
        if (!Ui.motionEnabled(context)) visibility = GONE
        else animate().alpha(0f).setDuration(Tokens.motionMicroMs).withEndAction { visibility = GONE }.start()
    }
}

/** Bottom seek preview: slices one tile out of the upstream thumbnail sheet. */
internal class SeekThumbView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEB0B0F17.toInt() }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = FpType.body(context, medium = true)
        setShadowLayer(2.5f * dp, 0f, dp, 0xCC000000.toInt())
    }
    private val path = Path()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val labelChars = CharArray(10)
    private var labelCount = 0
    private var strip: ThumbStrip? = null
    private var bitmap: Bitmap? = null
    private var bitmapSheet = -1
    private var targetMs = 0L
    private var durationMs = 1L

    init {
        visibility = GONE
    }

    fun setStrip(strip: ThumbStrip?, bitmap: Bitmap?, sheet: Int = -1) {
        this.strip = strip
        this.bitmap = bitmap
        this.bitmapSheet = sheet
        if (visibility == VISIBLE) invalidate()
    }

    fun hasSheet(sheet: Int): Boolean = bitmap != null && bitmapSheet == sheet

    fun setSheetBitmap(sheet: Int, bitmap: Bitmap?) {
        if (bitmap != null) {
            this.bitmap = bitmap
            this.bitmapSheet = sheet
        } else if (bitmapSheet == sheet) {
            this.bitmap = null
            this.bitmapSheet = -1
        }
        if (visibility == VISIBLE) invalidate()
    }

    fun show(target: Long, duration: Long) {
        val strip = strip
        if (strip == null || duration <= 0L) {
            hide()
            return
        }
        targetMs = target.coerceIn(0L, duration)
        durationMs = duration
        // Update the label only while visible without re-laying out the view.
        // Reuse a char buffer: scrubbing calls show() at refresh rate, and
        // String.format on every move created garbage during gestures.
        val total = (targetMs / 1000).coerceIn(0L, 59_999_999L).toInt()
        var minutes = total / 60
        var i = 0
        var divisor = 10
        while (minutes / divisor >= 10) divisor *= 10
        while (divisor > 0) {
            labelChars[i++] = '0' + minutes / divisor
            minutes %= divisor
            divisor /= 10
        }
        labelChars[i++] = ':'
        labelChars[i++] = '0' + (total % 60) / 10
        labelChars[i++] = '0' + total % 10
        labelCount = i
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    fun hide() {
        if (visibility != GONE) visibility = GONE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        timePaint.textSize = minOf(12f * dp, h * 0.16f)
        path.reset()
        path.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 8f * dp, 8f * dp, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val strip = strip ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.clipPath(path)
        canvas.drawRect(0f, 0f, w, h, background)
        val labelH = 20f * dp
        val imageH = (h - labelH).coerceAtLeast(1f)
        val cols = strip.cols.coerceAtLeast(1)
        val rows = strip.rows.coerceAtLeast(1)
        val index = strip.indexAt(targetMs, durationMs)
        val perSheet = (cols * rows).coerceAtLeast(1)
        val sheet = index / perSheet
        val local = index % perSheet
        val col = local % cols
        val row = (local / cols).coerceAtMost(rows - 1)
        val bitmap = bitmap
        if (bitmap != null && bitmapSheet == sheet) {
            val tileW = (bitmap.width / cols).coerceAtLeast(1)
            val tileH = (bitmap.height / rows).coerceAtLeast(1)
            val sx = col * tileW
            val sy = row * tileH
            if (sx < bitmap.width && sy < bitmap.height) {
                srcRect.set(sx, sy, minOf(sx + tileW, bitmap.width), minOf(sy + tileH, bitmap.height))
                val scale = minOf(w / tileW, imageH / tileH)
                val drawW = tileW * scale
                val drawH = tileH * scale
                val left = (w - drawW) * 0.5f
                val top = (imageH - drawH) * 0.5f
                dstRect.set(left, top, left + drawW, top + drawH)
                canvas.drawBitmap(bitmap, srcRect, dstRect, tilePaint)
            }
        }
        canvas.drawText(labelChars, 0, labelCount, w * 0.5f, h - 6f * dp, timePaint)
        canvas.restore()
    }
}

/** Fixed geometry and reusable digits: moving the finger never reflows text or creates a shader. */
private class GestureMeter(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val volume = resources.getString(R.string.prism_volume)
    private val brightness = resources.getString(R.string.prism_brightness)
    private val digits = CharArray(16)
    private val delta = CharArray(16)
    private var digitCount = 0
    private var deltaCount = 0
    private var label: String? = null
    private var fraction = 0f
    private val main = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = FpType.display(context)
        color = Color.WHITE
        setShadowLayer(2.5f * dp, 0f, dp, 0xAE000000.toInt())
    }
    private val secondary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = FpType.body(context, medium = true)
        textAlign = Paint.Align.RIGHT
        color = Color.WHITE
        setShadowLayer(2.5f * dp, 0f, dp, 0xAE000000.toInt())
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Tokens.dark.accent }
    private val pad = 16f * dp

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        main.textSize = minOf(h * 0.35f, w * 0.1f)
        secondary.textSize = main.textSize * 0.74f
    }

    fun seek(target: Long, origin: Long, duration: Long) {
        label = null
        fraction = (target.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
        digitCount = time(digits, 0, target)
        delta[0] = if (target >= origin) '+' else '−'
        deltaCount = time(delta, 1, abs(target - origin))
        invalidate()
    }

    private fun time(out: CharArray, start: Int, ms: Long): Int {
        val seconds = (ms / 1000).coerceIn(0L, 59_999_999L).toInt()
        var minutes = seconds / 60
        var i = start
        var divisor = 10
        while (minutes / divisor >= 10) divisor *= 10
        while (divisor > 0) {
            out[i++] = '0' + minutes / divisor
            minutes %= divisor
            divisor /= 10
        }
        out[i++] = ':'
        out[i++] = '0' + seconds % 60 / 10
        out[i++] = '0' + seconds % 10
        return i
    }

    fun level(isVolume: Boolean, value: Float) {
        fraction = value
        label = if (isVolume) volume else brightness
        val percent = (value * 100).toInt()
        digitCount = 0
        if (percent == 100) digits[digitCount++] = '1'
        if (percent >= 10) digits[digitCount++] = '0' + percent / 10 % 10
        digits[digitCount++] = '0' + percent % 10
        digits[digitCount++] = '%'
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val baseline = height * 0.54f
        canvas.drawText(digits, 0, digitCount, pad, baseline, main)
        val caption = label
        if (caption != null) canvas.drawText(caption, width - pad, baseline, secondary)
        else canvas.drawText(delta, 0, deltaCount, width - pad, baseline, secondary)
        val y = height * 0.74f
        val r = 1.6f * dp
        canvas.drawRoundRect(pad, y, width - pad, y + 2 * r, r, r, track)
        canvas.drawRoundRect(pad, y, pad + (width - pad * 2) * fraction, y + 2 * r, r, r, fill)
    }
}
