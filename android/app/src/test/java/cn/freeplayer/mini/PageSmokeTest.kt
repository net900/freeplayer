package cn.freeplayer.mini

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.feature.detail.DetailActivity
import cn.freeplayer.mini.feature.discover.CalendarActivity
import cn.freeplayer.mini.feature.discover.ListActivity
import cn.freeplayer.mini.feature.player.PlayerActivity
import cn.freeplayer.mini.feature.search.SearchActivity
import cn.freeplayer.mini.feature.settings.AboutActivity
import cn.freeplayer.mini.feature.settings.DanmakuSettingsActivity
import cn.freeplayer.mini.feature.settings.SettingsActivity
import cn.freeplayer.mini.feature.settings.UpdateActivity
import cn.freeplayer.mini.feature.sources.AddSourceActivity
import cn.freeplayer.mini.feature.sources.SourcesActivity
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageSmokeTest {
    private fun launch(clazz: Class<out android.app.Activity>, intent: Intent.() -> Unit = {}) {
        val context = ApplicationProvider.getApplicationContext<MiniApp>()
        val intent = Intent(context, clazz).apply(intent)
        val controller = Robolectric.buildActivity(clazz, intent).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("finishing: ${clazz.simpleName}", controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun allPagesConstructWithoutCrash() {
        launch(SearchActivity::class.java)
        launch(ListActivity::class.java) { putExtra(Router.EXTRA_MODE, Router.MODE_NEW) }
        launch(ListActivity::class.java) { putExtra(Router.EXTRA_MODE, Router.MODE_RANK) }
        launch(ListActivity::class.java) { putExtra(Router.EXTRA_MODE, Router.MODE_CATEGORY) }
        launch(CalendarActivity::class.java)
        launch(DetailActivity::class.java) {
            putExtra(Router.EXTRA_ITEM_ID, "unknown")
            putExtra(Router.EXTRA_TITLE, "测试")
        }
        launch(SettingsActivity::class.java)
        launch(DanmakuSettingsActivity::class.java)
        launch(UpdateActivity::class.java)
        launch(AboutActivity::class.java)
        launch(SourcesActivity::class.java)
        launch(AddSourceActivity::class.java)
        launch(PlayerActivity::class.java) {
            putExtra(Router.EXTRA_ITEM_ID, "unknown")
            putExtra(Router.EXTRA_EPISODE_ID, "ep")
            putExtra(Router.EXTRA_TITLE, "测试")
        }
    }
}
