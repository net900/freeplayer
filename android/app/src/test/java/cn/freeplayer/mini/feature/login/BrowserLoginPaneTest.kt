package cn.freeplayer.mini.feature.login

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class BrowserLoginPaneTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun BrowserLoginPane.measureAt(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, width, measuredHeight)
    }

    @Test fun browserHandoffIsTheOnlyFilledActionAndComesBeforeLiveStatus() {
        val settings = context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
        try {
            for (mode in listOf("dark", "light")) {
                settings.edit().putString("theme_mode", mode).commit()
                val palette = Tokens.palette(context)
                val pane = BrowserLoginPane(context, false, {}, {}, {})
                pane.render(R.string.lg_browser_waiting, hasSession = true, confirming = false)
                pane.measureAt(288)
                assertEquals(288, pane.open.width)
                assertTrue(pane.open.height >= 52 && pane.open.bottom < pane.status.top)
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, pane.status.accessibilityLiveRegion)
                val fill = pane.open.background.current as GradientDrawable
                assertEquals(palette.accent, fill.color!!.defaultColor)
                assertTrue(ColorUtils.calculateContrast(pane.open.currentTextColor, fill.color!!.defaultColor) >= 4.5)
                assertTrue(pane.restart.background == null && pane.cancel.background == null)
                assertTrue(pane.open.isFocusable)
                pane.open.background.state = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused)
                assertNotSame(fill, pane.open.background.current)
            }
        } finally {
            settings.edit().remove("theme_mode").apply()
        }
    }

    @Test fun narrowLargeTypeKeepsTheActionReachableAndBrowserStatesKeepTheirActions() {
        val large = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            fontScale = 2f
        })
        val actions = mutableListOf<String>()
        val pane = BrowserLoginPane(large, false, { actions.add("open") }, { actions.add("restart") }, { actions.add("cancel") })
        fun verify(message: Int, hasSession: Boolean, confirming: Boolean, label: Int, enabled: Boolean, restart: Boolean, cancel: Boolean) {
            pane.render(message, hasSession, confirming)
            pane.measureAt(288)
            assertEquals(large.getString(label), pane.open.text)
            assertEquals(large.getString(message), pane.status.text)
            assertEquals(enabled, pane.open.isEnabled)
            assertEquals(if (restart) View.VISIBLE else View.GONE, pane.restart.visibility)
            assertEquals(if (cancel) View.VISIBLE else View.GONE, pane.cancel.visibility)
            assertFalse((0 until pane.open.lineCount).any { pane.open.layout.getEllipsisCount(it) > 0 })
            assertTrue(pane.open.height >= 52 && pane.open.bottom < pane.status.top)
        }
        verify(R.string.lg_browser_idle, false, false, R.string.lg_browser_open, true, false, false)
        assertTrue(pane.open.performClick())
        verify(R.string.lg_browser_loading, false, false, R.string.lg_browser_open, false, false, true)
        verify(R.string.lg_browser_waiting, true, false, R.string.lg_browser_reopen, true, true, true)
        assertTrue(pane.open.performClick() && pane.restart.performClick() && pane.cancel.performClick())
        verify(R.string.lg_browser_confirming, true, true, R.string.lg_browser_retry_account, false, false, true)
        verify(R.string.lg_browser_account_pending, true, true, R.string.lg_browser_retry_account, true, false, true)
        assertTrue(pane.open.performClick())
        verify(R.string.lg_browser_expired, false, false, R.string.lg_browser_open, true, false, false)
        assertEquals(listOf("open", "open", "restart", "cancel", "open"), actions)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch")
    fun televisionGetsAVisibleFocusableTargetBeforeTheStatus() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val activity = controller.setup().get()
            val pane = BrowserLoginPane(activity, true, {}, {}, {})
            pane.render(R.string.lg_browser_waiting, hasSession = true, confirming = false)
            activity.setContentView(pane)
            pane.measureAt(560)
            assertTrue(pane.open.height >= 60 && pane.open.bottom < pane.status.top)
            assertTrue(pane.open.requestFocus())
            assertEquals(pane.restart, pane.open.focusSearch(View.FOCUS_DOWN))
        }
    }
}
