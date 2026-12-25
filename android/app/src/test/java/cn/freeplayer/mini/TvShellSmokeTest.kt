package cn.freeplayer.mini

import android.os.Looper
import android.view.View
import android.view.KeyEvent
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.feature.home.ShowcaseHeroView
import cn.freeplayer.mini.feature.home.TvCatalogScroll
import org.junit.Assert.assertEquals
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

// The display qualifier alone does not change UiModeManager at application startup.
@org.robolectric.annotation.Implements(android.app.UiModeManager::class)
class TvMode {
    @org.robolectric.annotation.Implementation
    fun getCurrentModeType(): Int = android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-notouch", shadows = [TvMode::class])
class TvShellSmokeTest {
    @Test fun heroOffersBothPlayAndDetailAndRemoteCanReachRetryAndViewAll() {
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = controller.get()
        val movie = Item("42", "A Film", "poster", "", "", "", 0, emptyList(), emptyList(),
            org.json.JSONObject().put("backdrop", "landscape"))
        val opened = mutableListOf<String>()
        val hero = ShowcaseHeroView(activity) { opened.add("detail:${it.id}") }
        hero.setItems(listOf(movie), true, onPlay = { opened.add("play:${it.id}") })
        val retry = View(activity).apply { isFocusable = true }
        val more = View(activity).apply { isFocusable = true }
        val row = RecyclerView(activity).apply { isFocusable = false }
        val section = Ui.column(activity).apply {
            addView(more, Ui.lp(100, 48))
            addView(row, Ui.lp(600, 120))
        }
        val shelves = Ui.column(activity).apply { addView(section) }
        val catalog = TvCatalogScroll(activity)
        catalog.hero = hero
        catalog.notice = retry
        catalog.sections = shelves
        catalog.addView(Ui.column(activity).apply {
            addView(hero, Ui.lp(800, 260))
            addView(retry, Ui.lp(100, 48))
            addView(shelves)
        })
        activity.setContentView(catalog)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        fun action(id: Int) = hero.descendants.first {
            it.isFocusable && it.isShown && it.contentDescription == activity.getString(id, movie.title)
        }
        val play = action(R.string.showcase_play_item)
        val detail = action(R.string.fp_home_item_details)
        play.performClick()
        detail.performClick()
        assertEquals(listOf("play:42", "detail:42"), opened)
        assertTrue(play.requestFocus())
        fun press(key: Int) = catalog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN) && retry.isFocused)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN) && more.isFocused)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP) && retry.isFocused)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP) && hero.hasFocus())
        hero.setItems(listOf(movie), false, onPlay = {})
        assertEquals(View.GONE, detail.visibility)
        controller.pause().stop().destroy()
    }

    @Test
    fun tvShellBuildsHorizontalMenuAndPreservesTabs() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        app.deleteDatabase("freeplayer_mini.db")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        assertNotNull(activity.window?.decorView)
        assertFalse(activity.isFinishing)
        val window = activity.findViewById<ViewGroup>(android.R.id.content)
        val root = window.getChildAt(0) as ViewGroup
        val scroll = root.getChildAt(1) as HorizontalScrollView
        val menu = scroll.getChildAt(0) as LinearLayout
        assertTrue(menu.orientation == LinearLayout.HORIZONTAL)
        assertTrue(root.getChildAt(0).paddingLeft == 0)
        // Do not depend on an asynchronously loaded source or on whether the
        // optional wordmark consumes the first slot in this window configuration.
        activity.setCatalogHeroVisible(false)
        fun tab(label: Int) = (0 until menu.childCount).map { menu.getChildAt(it) }
            .filterIsInstance<android.widget.TextView>()
            .single { it.text.toString() == activity.getString(label) }
        val home = tab(R.string.nav_home)
        val discover = tab(R.string.nav_discover)
        assertTrue(home.isSelected)
        assertSame(home, menu.findViewWithTag<View>("fp_tv_current_tab"))
        assertTrue(discover.performClick())
        val discoverAfter = tab(R.string.nav_discover)
        val homeAfter = tab(R.string.nav_home)
        assertTrue(discoverAfter.isSelected && !homeAfter.isSelected)
        assertSame(discoverAfter, menu.findViewWithTag<android.view.View>("fp_tv_current_tab"))
        assertTrue(homeAfter.performClick())
        val homeAgain = tab(R.string.nav_home)
        val discoverAgain = tab(R.string.nav_discover)
        assertTrue(homeAgain.isSelected && !discoverAgain.isSelected)

        val content = root.getChildAt(0)
        val reserved = content.paddingTop
        assertTrue(reserved > 0)
        activity.setCatalogHeroVisible(true)
        assertEquals(0, content.paddingTop)
        assertTrue(scroll.background == null)
        assertSame(menu.getChildAt(0), menu.findViewWithTag<View>("fp_tv_current_tab"))
        activity.setCatalogHeroVisible(false)
        assertEquals(reserved, content.paddingTop)
        controller.pause().stop().destroy()
    }
}
