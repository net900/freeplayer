package cn.freeplayer.mini.feature.settings

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.source.HiddenModeTaps
import cn.freeplayer.mini.core.ui.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class HiddenUnlockViewTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private class Mounted(val view: HiddenUnlockView, val close: () -> Unit)

    private fun mount(
        events: MutableList<HiddenModeTaps.Event> = mutableListOf(),
        now: () -> Long = { SystemClock.elapsedRealtime() },
        motion: () -> Boolean = { false },
    ): Mounted {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val view = HiddenUnlockView(
            activity,
            versionText = "版本 0.1.9（1）",
            isTv = false,
            nowMs = now,
            motionEnabled = motion,
            onEvent = { events.add(it) },
        )
        activity.setContentView(view)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, 240, view.measuredHeight)
        return Mounted(view) { controller.pause().stop().destroy() }
    }

    private fun touchTap(view: View) {
        val now = SystemClock.uptimeMillis()
        val x = view.width / 2f
        val y = view.height / 2f
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now + 30, MotionEvent.ACTION_UP, x, y, 0)
        try {
            view.dispatchTouchEvent(down)
            view.dispatchTouchEvent(up)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun keyTap(view: View) {
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
    }

    private fun pipColor(view: View): Int =
        ((view.background as GradientDrawable).color?.defaultColor ?: 0)

    @Test
    fun touchTapsFillTrailAndFifthTapMorphsToEnabledState() {
        val events = mutableListOf<HiddenModeTaps.Event>()
        val mounted = mount(events)
        val view = mounted.view
        try {
            assertEquals(View.GONE, view.statusRow.visibility)
            assertTrue(view.isClickable && view.isFocusable)
            assertTrue(view.minimumHeight >= (48 * context.resources.displayMetrics.density).toInt())
            repeat(5) { touchTap(view) }
            assertEquals(
                listOf(
                    HiddenModeTaps.Event.None,
                    HiddenModeTaps.Event.Hint,
                    HiddenModeTaps.Event.None,
                    HiddenModeTaps.Event.None,
                    HiddenModeTaps.Event.Enabled,
                ),
                events,
            )
            assertTrue(view.advancedEnabled)
            assertEquals(view.context.getString(R.string.st_hidden_mode_on), view.statusLabel.text.toString())
            assertEquals(View.VISIBLE, view.statusRow.visibility)
            assertEquals(View.VISIBLE, view.checkIcon.visibility)
            assertEquals(View.GONE, view.pipsRow.visibility)
            assertTrue(view.contentDescription.toString().contains(view.context.getString(R.string.st_hidden_mode_on)))
            touchTap(view)
            assertEquals(5, events.size)
        } finally {
            mounted.close()
        }
    }

    @Test
    fun keyboardFocusAndEnterActivateTheSameUnlockPath() {
        val events = mutableListOf<HiddenModeTaps.Event>()
        val mounted = mount(events)
        val view = mounted.view
        try {
            assertTrue(view.requestFocus())
            assertTrue(view.isFocused)
            keyTap(view)
            keyTap(view)
            assertEquals(listOf(HiddenModeTaps.Event.None, HiddenModeTaps.Event.Hint), events)
            assertEquals(View.VISIBLE, view.statusRow.visibility)
            assertEquals(context.getString(R.string.st_hidden_mode_progress, 2), view.statusLabel.text.toString())
            keyTap(view)
            keyTap(view)
            assertEquals(context.getString(R.string.st_hidden_mode_progress, 4), view.statusLabel.text.toString())
            keyTap(view)
            assertTrue(view.advancedEnabled)
            assertEquals(HiddenModeTaps.Event.Enabled, events.last())
        } finally {
            mounted.close()
        }
    }

    @Test
    fun reducedMotionUpdatesAndDecaysWithoutTravelOrScale() {
        val events = mutableListOf<HiddenModeTaps.Event>()
        var now = 1_000L
        val mounted = mount(events, now = { now }, motion = { false })
        val view = mounted.view
        try {
            view.performClick()
            assertEquals(View.GONE, view.statusRow.visibility)
            view.performClick()
            assertEquals(View.VISIBLE, view.statusRow.visibility)
            assertEquals(1f, view.statusRow.alpha, 0f)
            assertEquals(0f, view.statusRow.translationY, 0f)
            assertEquals(context.getString(R.string.st_hidden_mode_progress, 2), view.statusLabel.text.toString())
            val palette = Tokens.palette(context)
            assertEquals(palette.accent, pipColor(view.pips[0]))
            assertEquals(palette.accent, pipColor(view.pips[1]))
            assertEquals(palette.line, pipColor(view.pips[2]))
            view.pips.forEach { pip ->
                assertEquals(1f, pip.scaleX, 0f)
                assertEquals(1f, pip.alpha, 0f)
            }
            now += 3_000L
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_700))
            assertEquals(View.GONE, view.statusRow.visibility)
            assertEquals(1f, view.statusRow.alpha, 0f)
            assertEquals(0f, view.statusRow.translationY, 0f)
            view.performClick()
            assertEquals(HiddenModeTaps.Event.None, events.last())
            assertEquals(View.GONE, view.statusRow.visibility)
        } finally {
            mounted.close()
        }
    }

    @Test
    fun motionPathSettlesAtRestWithoutOvershootAndExpiresCleanly() {
        val events = mutableListOf<HiddenModeTaps.Event>()
        var now = 5_000L
        val mounted = mount(events, now = { now }, motion = { true })
        val view = mounted.view
        try {
            view.performClick()
            view.performClick()
            assertEquals(View.VISIBLE, view.statusRow.visibility)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertEquals(1f, view.statusRow.alpha, 0f)
            assertEquals(0f, view.statusRow.translationY, 0f)
            view.pips.forEach { pip ->
                assertEquals(1f, pip.scaleX, 0f)
                assertEquals(1f, pip.alpha, 0f)
            }
            now += 3_000L
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000))
            assertEquals(View.GONE, view.statusRow.visibility)
            assertEquals(1f, view.statusRow.alpha, 0f)
            assertEquals(0f, view.statusRow.translationY, 0f)
        } finally {
            mounted.close()
        }
    }
}
