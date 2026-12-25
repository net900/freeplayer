package cn.freeplayer.mini.core.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** A quiet stage wash in one draw; the existing light theme keeps its soft tint. No screenshots, blur or frame clock. */
internal class CinemaBackdrop(private val palette: Palette, private val maxDepth: Float) : Drawable() {
    private val ink = Paint(Paint.DITHER_FLAG)

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val depth = minOf(maxDepth, bounds.height() * .86f)
        val wash = LinearGradient(left, top, left, top + depth,
            intArrayOf(if (palette.isLight) 0xFFECE4F5.toInt() else 0xFF171D2A.toInt(),
                if (palette.isLight) 0xFFF0F0F7.toInt() else 0xFF101623.toInt(), palette.bg),
            floatArrayOf(0f, .4f, 1f), Shader.TileMode.CLAMP)
        val radius = minOf(depth * 1.12f, bounds.width() * .95f)
        val glow = if (palette.isLight) {
            RadialGradient(left + bounds.width() * .09f, top - radius * .12f, radius,
                0xFFD2EEE9.toInt(), 0x00D2EEE9, Shader.TileMode.CLAMP)
        } else {
            // A subdued warm reflection at the top edge, not a saturated wash over lists.
            RadialGradient(left + bounds.width() * .78f, top - radius * .28f, radius * .82f,
                0x49B39775, 0x00B39775, Shader.TileMode.CLAMP)
        }
        ink.shader = ComposeShader(wash, glow, PorterDuff.Mode.SRC_OVER)
    }

    override fun draw(canvas: Canvas) = canvas.drawRect(bounds, ink)
    override fun setAlpha(alpha: Int) { ink.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { ink.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = if (ink.alpha == 255) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT
}
