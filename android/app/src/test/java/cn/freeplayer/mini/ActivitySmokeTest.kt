package cn.freeplayer.mini

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.ui.widget.CinemaTabs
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

    @Test
    fun coldStartCreatesOnlyHomeTabAndAddsOthersOnDemand() {
        val context = ApplicationProvider.getApplicationContext<MiniApp>()
        context.deleteDatabase("freeplayer_mini.db")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        val fm = activity.supportFragmentManager
        fm.executePendingTransactions()
        assertNotNull(fm.findFragmentByTag("tab0"))
        assertNull(fm.findFragmentByTag("tab1"))
        assertNull(fm.findFragmentByTag("tab2"))

        val tabs = findView(activity.window.decorView, CinemaTabs::class.java)
        assertNotNull(tabs)
        tabs!!.getChildAt(1).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        fm.executePendingTransactions()
        assertNotNull(fm.findFragmentByTag("tab1"))
        assertNull(fm.findFragmentByTag("tab2"))
        assertTrue(fm.findFragmentByTag("tab1")!!.isAdded)
        assertTrue(fm.findFragmentByTag("tab0")!!.isHidden)
        controller.pause().stop().destroy()
    }

    private fun <T : View> findView(root: View, type: Class<T>): T? {
        if (type.isInstance(root)) return type.cast(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findView(root.getChildAt(i), type)?.let { return it }
        }
        return null
    }
}