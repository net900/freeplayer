package cn.freeplayer.mini.feature.settings

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-port-mdpi")
class HiddenModeInteractionTest {
    private fun idle(ms: Long = 300) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun ViewGroup.hiddenRow(activity: SettingsActivity): SettingSwitchRow? =
        descendants.filterIsInstance<SettingSwitchRow>().firstOrNull {
            it.contentDescription.toString().contains(activity.getString(R.string.st_hidden_mode))
        }

    @Test
    fun aboutVersionUnlockPersistsAdvancedModeAndUpdatesAnchoredState() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        app.container.settings.setHiddenAdvancedMode(false)
        val controller = Robolectric.buildActivity(AboutActivity::class.java).setup()
        try {
            idle()
            val activity = controller.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val unlock = root.descendants.filterIsInstance<HiddenUnlockView>().single()
            assertFalse(unlock.advancedEnabled)
            repeat(5) { unlock.performClick() }
            idle()
            assertTrue(app.container.settings.settings.value.hiddenAdvancedMode)
            assertTrue(unlock.advancedEnabled)
            assertEquals(
                activity.getString(R.string.st_hidden_mode_on),
                unlock.statusLabel.text.toString(),
            )
        } finally {
            controller.pause().stop().destroy()
            app.container.settings.setHiddenAdvancedMode(false)
        }
    }

    @Test
    fun settingsRowRevealsAfterUnlockAndFocusReturnsToAboutWhenTurnedOff() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        app.container.settings.setHiddenAdvancedMode(false)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            idle()
            val activity = controller.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            assertNull(root.hiddenRow(activity))
            app.container.settings.setHiddenAdvancedMode(true)
            idle()
            val row = root.hiddenRow(activity)
            assertNotNull(row)
            assertEquals(View.VISIBLE, row!!.visibility)
            val aboutRow = root.descendants.filterIsInstance<SettingActionRow>().first {
                it.contentDescription.toString().contains(activity.getString(R.string.st_section_about))
            }
            row.requestFocus()
            assertTrue(row.isFocused)
            row.performClick()
            idle(400)
            assertFalse(app.container.settings.settings.value.hiddenAdvancedMode)
            assertNull(root.hiddenRow(activity))
            assertTrue(aboutRow.isFocused)
        } finally {
            controller.pause().stop().destroy()
            app.container.settings.setHiddenAdvancedMode(false)
        }
    }
}
