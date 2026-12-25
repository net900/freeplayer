package cn.freeplayer.mini.feature.library

import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import cn.freeplayer.mini.R
import cn.freeplayer.mini.TvMode
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.feature.discover.DiscoverFragment
import cn.freeplayer.mini.feature.sources.SourcesActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SourceEntryTest {
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun phone() = verifyEntry()

    @Test @Config(qualifiers = "w720dp-h1024dp-mdpi")
    fun tablet() = verifyEntry()

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-notouch", shadows = [TvMode::class])
    fun television() = verifyEntry()

    private fun verifyEntry() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        fun sourceLinks() = root.descendants.filter {
            it.visibility == View.VISIBLE && it.contentDescription == activity.getString(R.string.action_switch_source)
        }
        activity.supportFragmentManager.beginTransaction().replace(android.R.id.content, DiscoverFragment()).commitNow()
        assertFalse(sourceLinks().any())
        activity.supportFragmentManager.beginTransaction().replace(android.R.id.content, LibraryFragment()).commitNow()
        val entry = sourceLinks().single()
        assertTrue(entry.isFocusable && entry.performClick())
        val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(SourcesActivity::class.java.name, intent.component?.className)
        assertFalse(intent.getBooleanExtra(Router.EXTRA_PICK_SOURCE, true))
        controller.pause().stop().destroy()
    }
}
