package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.widget.TextView

/** Every icon uses the same bundled glyph font, including selected states. */
class FpIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : TextView(context, attrs) {

    init {
        typeface = iconTypeface(context)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Color.WHITE)
        maxLines = 1
        textDirection = TEXT_DIRECTION_LTR
        // Decorative icon glyph: interactive parents carry the description.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setIcon(code: String, sizeDp: Int = 22, color: Int = Color.WHITE) {
        text = code
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, sizeDp.toFloat())
        setTextColor(color)
    }

    companion object {
        @Volatile
        private var cached: Typeface? = null

        fun iconTypeface(context: Context): Typeface {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val loaded = Typeface.createFromAsset(
                    context.applicationContext.assets,
                    "fonts/MaterialIcons-Regular.ttf",
                )
                cached = loaded
                return loaded
            }
        }
    }
}