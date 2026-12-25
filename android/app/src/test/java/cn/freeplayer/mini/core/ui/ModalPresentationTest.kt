package cn.freeplayer.mini.core.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.modalSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-port-mdpi")
class ModalPresentationTest {
    @Test fun portraitPanelKeepsHeaderOutsideScrollableBodyAndDragsToDismiss() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val sheet = FpSheet(activity, "Speed")
        try {
            sheet.setBodyScrollable(Ui.column(activity).apply {
                repeat(25) { addView(Ui.text(context, "Option $it"), Ui.lp(height = 48)) }
            })
            sheet.show()
            val params = requireNotNull(sheet.window).attributes
            assertEquals(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, params.gravity)
            assertEquals(336, params.width)
            val card = sheet.content.parent as ViewGroup
            assertTrue(card.background is GradientDrawable)
            assertTrue(sheet.content.getChildAt(0) is ScrollView)
            val header = card.getChildAt(0)
            fun send(action: Int, y: Float) {
                val event = MotionEvent.obtain(0L, 0L, action, 30f, y, 0)
                try { header.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, 8f)
            send(MotionEvent.ACTION_UP, 20f)
            assertTrue(sheet.isShowing)
            send(MotionEvent.ACTION_DOWN, 8f)
            send(MotionEvent.ACTION_MOVE, 80f)
            send(MotionEvent.ACTION_UP, 100f)
            assertFalse(sheet.isShowing)
        } finally {
            sheet.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "w720dp-h360dp-land-mdpi")
    fun landscapePanelKeepsPartOfVideoVisible() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val sheet = FpSheet(activity, "Episodes")
        try {
            sheet.setBody(View(activity))
            sheet.show()
            val params = requireNotNull(sheet.window).attributes
            assertEquals(Gravity.END or Gravity.CENTER_VERTICAL, params.gravity)
            assertTrue(params.width in 360..460)
            if (Ui.motionEnabled(activity)) assertEquals(R.style.FpSideSheetAnimation, params.windowAnimations)
        } finally {
            sheet.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun modalStopsAreTranslucentAndTextContrastsOnBothExtremes() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val prefs = activity.getSharedPreferences("fp_settings", Activity.MODE_PRIVATE)
        try {
            for (mode in listOf("dark", "light")) {
                prefs.edit().putString("theme_mode", mode).apply()
                val palette = Tokens.palette(activity)
                for (stop in requireNotNull(modalSurface(activity).colors)) {
                    assertTrue(Color.alpha(stop) in 1..254)
                    for (frame in listOf(Color.BLACK, Color.WHITE)) {
                        val ground = ColorUtils.compositeColors(stop, frame)
                        assertTrue(ColorUtils.calculateContrast(palette.text, ground) >= 4.5)
                        assertTrue(ColorUtils.calculateContrast(palette.textDim, ground) >= 4.5)
                        assertTrue(ColorUtils.calculateContrast(palette.accent, ground) >= 4.5)
                    }
                }
            }
        } finally {
            prefs.edit().remove("theme_mode").apply()
            controller.pause().stop().destroy()
        }
    }
}
