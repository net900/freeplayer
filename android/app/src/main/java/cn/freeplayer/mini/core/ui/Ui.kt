package cn.freeplayer.mini.core.ui

import android.content.Context
import cn.freeplayer.mini.R
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Unified system sans stack. Microsoft YaHei is a proprietary Windows font and
 * is not present on Android/iOS, so the app uses the platform's native CJK
 * sans (Noto Sans CJK / OEM Chinese sans). No font is bundled: this keeps the
 * APK small and avoids licensing/size problems on phones and TV boxes.
 */
object FpType {
    fun display(context: Context, bold: Boolean = true): Typeface =
        Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)

    fun body(context: Context, medium: Boolean = false): Typeface =
        Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)

    fun numeric(context: Context): Typeface =
        Typeface.create("sans-serif-condensed", Typeface.NORMAL)
}

/** Small layout helpers used by every screen so spacing and type stay uniform. */
object Ui {

    fun dp(context: Context, value: Number): Int =
        (value.toFloat() * context.resources.displayMetrics.density).toInt()

    /** Palette-aware editor theme: cursor, selection handles and action mode stay readable in both themes. */
    fun editorContext(context: Context): Context =
        android.view.ContextThemeWrapper(
            context,
            if (Tokens.palette(context).isLight) R.style.SearchEditorTheme_Light else R.style.SearchEditorTheme,
        )

    fun sp(context: Context, value: Number): Float = value.toFloat()

    /** Display heading used for page, hero and section headlines. */
    fun display(
        context: Context,
        value: CharSequence,
        sizeSp: Float = 26f,
        color: Int = Tokens.palette(context).text,
        maxLines: Int = Int.MAX_VALUE,
        bold: Boolean = true,
    ): TextView = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        includeFontPadding = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        typeface = FpType.display(context, bold)
        setLineSpacing(0f, 1.06f)
        this.maxLines = maxLines
        ellipsize = if (maxLines != Int.MAX_VALUE) android.text.TextUtils.TruncateAt.END else null
    }

    fun label(
        context: Context,
        value: CharSequence,
        sizeSp: Float = 10.5f,
        color: Int = Tokens.palette(context).textFaint,
    ): TextView = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        includeFontPadding = false
        letterSpacing = 0.06f
        gravity = Gravity.CENTER_VERTICAL
        typeface = FpType.body(context, medium = true)
    }

    fun text(
        context: Context,
        value: CharSequence,
        sizeSp: Float = 15f,
        color: Int = Tokens.palette(context).text,
        bold: Boolean = false,
        maxLines: Int = Int.MAX_VALUE,
    ): TextView = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        includeFontPadding = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        typeface = FpType.body(context)
        if (bold) typeface = Typeface.create(typeface, Typeface.BOLD)
        this.maxLines = maxLines
        ellipsize = if (maxLines != Int.MAX_VALUE) android.text.TextUtils.TruncateAt.END else null
        setLineSpacing(0f, 1.12f)
    }

    fun row(context: Context, gravity: Int = Gravity.CENTER_VERTICAL): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            this.gravity = gravity
        }

    fun column(context: Context): LinearLayout =
        LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun lp(
        width: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        weight: Float = 0f,
        margins: Int = 0,
        gravity: Int = -1,
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(width, height).apply {
        this.weight = weight
        if (margins != 0) setMargins(margins, margins, margins, margins)
        if (gravity != -1) this.gravity = gravity
    }

    fun frameLp(
        width: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        gravity: Int = -1,
        margins: Int = 0,
    ): FrameLayout.LayoutParams = FrameLayout.LayoutParams(width, height).apply {
        if (gravity != -1) this.gravity = gravity
        if (margins != 0) setMargins(margins, margins, margins, margins)
    }

    /** The text or scrim controls opacity; no window blur is involved. */
    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** A short underline, not a container or a border. */
    fun selectionMark(context: Context, color: Int): Drawable = object : Drawable() {
        private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = dp(context, 2).coerceAtLeast(1).toFloat()
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        private val half = dp(context, 8).toFloat()
        private val inset = dp(context, 3).toFloat()
        override fun draw(canvas: android.graphics.Canvas) {
            val x = bounds.exactCenterX()
            val y = bounds.bottom - inset
            canvas.drawLine(x - half, y, x + half, y, line)
        }
        override fun setAlpha(alpha: Int) { line.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { line.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** Multi-stop scrim used behind copy that sits on a poster or video. */
    fun scrim(
        colors: IntArray,
        positions: FloatArray? = null,
        horizontal: Boolean = false,
    ): Drawable = object : Drawable() {
        private val paint = android.graphics.Paint()
        override fun onBoundsChange(bounds: android.graphics.Rect) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            paint.shader = LinearGradient(
                bounds.left.toFloat(), bounds.top.toFloat(),
                (if (horizontal) bounds.right else bounds.left).toFloat(),
                (if (horizontal) bounds.top else bounds.bottom).toFloat(),
                colors,
                positions,
                Shader.TileMode.CLAMP,
            )
        }

        override fun draw(canvas: android.graphics.Canvas) {
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** One quiet shape at rest; a clear gold boundary for D-pad / hardware keys. */
    fun controlSurface(context: Context, fill: Int = 0, radius: Float = 10f,
                       colors: Palette = Tokens.palette(context), primary: Boolean = false): Drawable {
        fun shape(color: Int, focus: Boolean = false) = rounded(context, color, radius).apply {
            if (focus) setStroke(dp(context, 2), if (primary) colors.text else colors.accent)
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(if (primary) colors.accentPressed else colors.surface3))
            addState(intArrayOf(android.R.attr.state_focused), shape(if (primary) colors.accent else colors.surface2, true))
            addState(intArrayOf(), shape(if (primary) colors.accent else fill))
        }
    }

    /** Enter newly bound content once, never individual recycled cells. */
    fun reveal(view: View, distance: Int = 8) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        if (!motionEnabled(view.context) || !view.isAttachedToWindow) return
        view.translationY = dp(view.context, distance).toFloat()
        view.alpha = .25f
        view.animate().alpha(1f).translationY(0f).setDuration(190L)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    fun motionEnabled(context: Context): Boolean = if (android.os.Build.VERSION.SDK_INT >= 26) {
        android.animation.ValueAnimator.areAnimatorsEnabled()
    } else {
        android.provider.Settings.Global.getFloat(context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }

    /** Static two-light wash. The shader is sized once per viewport, never per frame. */
    fun atmosphere(context: Context, palette: Palette = Tokens.palette(context)): Drawable =
        CinemaBackdrop(palette, dp(context, 540).toFloat())

    /** Only artwork is clipped, never the controls above it. */
    fun rounded(context: Context, color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radiusDp).toFloat()
    }
}
