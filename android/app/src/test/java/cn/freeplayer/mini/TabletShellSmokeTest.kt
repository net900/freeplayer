package cn.freeplayer.mini

import android.content.pm.PackageManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp-port")
class TabletShellSmokeTest {
    @Test
    fun tabletShellBuildsWithoutLetterboxOrientationLock() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        val pm = Shadows.shadowOf(app.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        app.deleteDatabase("freeplayer_mini.db")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        assertTrue(app.container.isTablet)
        assertNotNull(activity.window?.decorView)
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()
    }
}