package cn.freeplayer.mini.core.ui

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpChipRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class InteractionConsistencyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun chipsExposeSelectedStateAndKeep48DpTouchTarget() {
        val chip = FpChip(context, "全部")
        chip.setSelectedChip(true)
        assertTrue(chip.isSelected)
        assertEquals(context.getString(R.string.state_selected), ViewCompat.getStateDescription(chip))
        chip.setSelectedChip(false)
        assertEquals(context.getString(R.string.state_not_selected), ViewCompat.getStateDescription(chip))
        assertTrue(chip.isFocusable && chip.isClickable)
        chip.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertTrue(chip.measuredHeight >= (48 * context.resources.displayMetrics.density).toInt())
    }

    @Test
    fun chipRowRestoresKeyboardFocusToTheSameLabelAfterRebuild() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val row = FpChipRow(activity)
            row.setChips(listOf("全部", "电影", "剧集"), 0) {}
            activity.setContentView(row)
            row.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            row.layout(0, 0, 320, row.measuredHeight)
            val film = row.descendants.filterIsInstance<FpChip>().first { it.text.toString() == "电影" }
            assertTrue(film.requestFocus())
            assertTrue(film.isFocused)

            row.setChips(listOf("全部", "电影", "剧集"), 1) {}
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val focused = row.findFocus() as? FpChip
            assertEquals("电影", focused?.text?.toString())
            assertTrue(focused!!.isSelected)
            assertEquals(context.getString(R.string.state_selected), ViewCompat.getStateDescription(focused))
            val rebuilt = row.descendants.filterIsInstance<FpChip>().toList()
            assertEquals(listOf("全部", "电影", "剧集"), rebuilt.map { it.text.toString() })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun focusHelperPressFeedbackUsesMotionTokensAndKeyboardActivation() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val view = android.widget.Button(activity).apply {
                text = "动作"
                isFocusable = true
                isClickable = true
                FocusHelper.attach(this, 1.05f)
            }
            activity.setContentView(view)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 200, 100)
            assertTrue(view.isFocusable && view.isClickable)
            assertTrue(view.requestFocus())
            assertTrue(view.isFocused)
            assertTrue(Tokens.motionPressDownMs > 0 && Tokens.motionPressUpMs >= Tokens.motionPressDownMs)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
