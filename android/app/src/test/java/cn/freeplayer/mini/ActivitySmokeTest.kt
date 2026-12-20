package cn.freeplayer.mini

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActivitySmokeTest {

    @Test
    fun mainActivityBuildsPhoneShell() {
        val context = ApplicationProvider.getApplicationContext<MiniApp>()
        context.deleteDatabase("freeplayer_mini.db")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        assertNotNull(activity.window?.decorView)
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()
    }
}