package cn.freeplayer.mini.feature.library

import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.feature.settings.SettingActionRow
import cn.freeplayer.mini.feature.settings.SettingSwitchRow
import cn.freeplayer.mini.feature.settings.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp")
class ProfileNavigationTest {
    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        val group = this@tree as? ViewGroup ?: return@sequence
        for (index in 0 until group.childCount) yieldAll(group.getChildAt(index).tree())
    }

    @Test
    fun resumeSkipsRemoteHistoryWithoutEpisodeAndUsesExactPosition() {
        val unresolved = LibraryEntry("sample", "a", "First", "")
        val playable = unresolved.copy(itemId = "b", episodeId = "episode", positionMs = 65432)
        assertNull(listOf(unresolved).resumeCandidate())
        val latest = listOf(unresolved, playable, playable.copy(itemId = "c")).resumeCandidate()
        assertEquals(playable, latest)
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        var opened: LibraryEntry? = null
        val row = ResumeRow(context, { opened = it }, {})
        row.bind(latest)
        assertTrue(row.performClick())
        assertEquals(playable, opened)
        row.bind(null)
        assertEquals(View.GONE, row.visibility)
    }

    @Test
    fun settingsIndexDefersSlidersUntilOpeningPlayback() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val views = activity.window.decorView.tree().toList()
            assertTrue(views.any { it is SettingSwitchRow })
            assertFalse(views.any { it is SeekBar })
            views.filterIsInstance<SettingActionRow>().single {
                it.contentDescription == activity.getString(R.string.preferences_player)
            }.performClick()
            val next = shadowOf(activity).nextStartedActivity
            val detail = Robolectric.buildActivity(SettingsActivity::class.java, next).setup()
            try {
                assertTrue(detail.get().window.decorView.tree().any { it is SeekBar })
            } finally {
                detail.pause().stop().destroy()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
