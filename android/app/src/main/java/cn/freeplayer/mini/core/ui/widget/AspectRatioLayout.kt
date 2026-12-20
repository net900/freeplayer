package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** FrameLayout whose height follows a width ratio (posters stay 2:3 without XML). */
class AspectRatioLayout @JvmOverloads constructor(
    context: Context,
    private val ratio: Float = 1.5f,
) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (width * ratio).toInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }
}