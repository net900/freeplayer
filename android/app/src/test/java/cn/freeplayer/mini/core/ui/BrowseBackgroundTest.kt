package cn.freeplayer.mini.core.ui

import android.graphics.Color
import android.graphics.Insets
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import cn.freeplayer.mini.feature.search.SearchActivity
import cn.freeplayer.mini.feature.settings.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-port-mdpi")
class BrowseBackgroundTest {
    private fun simulateCutout(root: View) {
        root.dispatchApplyWindowInsets(WindowInsets.Builder()
            .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 24, 0, 0))
            .setInsets(WindowInsets.Type.displayCutout(), Insets.of(9, 38, 7, 0))
            .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 15)).build())
    }

    @Test fun settingsPaintsThroughCutoutWhileHeaderUsesOneTopInset() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val surface = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
            assertTrue(surface.background is CinemaBackdrop)
            assertEquals(Color.TRANSPARENT, activity.window.statusBarColor)
            assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
                activity.window.attributes.layoutInDisplayCutoutMode)
            simulateCutout(surface)
            val column = surface.getChildAt(0) as ViewGroup
            assertEquals(0, surface.paddingTop)
            assertEquals(38, column.paddingTop)
            assertEquals(9, column.paddingLeft)
            assertEquals(7, column.paddingRight)
            assertEquals(8, column.getChildAt(0).paddingTop)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun searchUsesTheSameCanvasBehindSystemBars() {
        val controller = Robolectric.buildActivity(SearchActivity::class.java).setup()
        try {
            val activity = controller.get()
            val surface = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            assertTrue(surface.background is CinemaBackdrop)
            assertEquals(Color.TRANSPARENT, activity.window.statusBarColor)
            simulateCutout(surface)
            assertEquals(38, surface.paddingTop)
            assertEquals(9, surface.paddingLeft)
            assertEquals(7, surface.paddingRight)
            assertEquals(15, surface.paddingBottom)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
