package cn.freeplayer.mini.feature.discover

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.GridLayoutManager
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MainActivity
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.TvMode
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceRegistry
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.feature.detail.DetailActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiscoverTabNavigationTest {
    @Test
    @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun fixedToolsFitNarrowScreensAndRebindIndependentlyOfChannels() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        val header = DiscoverHeader(app)
        val source = DelayedBrowse()
        fun tool(label: Int) = header.descendants.single { it.contentDescription?.toString() == app.getString(label) }
        val category = tool(R.string.nav_category)
        val calendar = tool(R.string.gallery_calendar)
        val search = tool(R.string.nav_search)
        for (short in listOf(false, true)) {
            source.capabilities = setOf(Cap.CATEGORY, Cap.CALENDAR, Cap.SEARCH)
            header.bind(source, short)
            header.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            header.layout(0, 0, 320, header.measuredHeight)
            assertTrue(header.descendants.none { it is HorizontalScrollView })
            for (view in listOf(category, calendar, search)) {
                assertEquals(View.VISIBLE, view.visibility)
                assertTrue(view.isClickable && view.isFocusable && view.width >= 48 && view.height >= 48)
                val bounds = android.graphics.Rect()
                view.getDrawingRect(bounds)
                header.offsetDescendantRectToMyCoords(view, bounds)
                assertTrue(bounds.left >= 0 && bounds.right <= 320)
            }
            source.capabilities = setOf(Cap.CALENDAR)
            header.bind(source, short)
            assertEquals(View.GONE, category.visibility)
            assertEquals(View.GONE, search.visibility)
            assertEquals(calendar, header.firstAction)
            header.bind(null, short)
            assertEquals(View.GONE, calendar.visibility)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch", shadows = [TvMode::class])
    fun retainedTvDiscoverWithoutRankResetsOnExplicitTabActionsButNotDetailBack() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        // Stop automatic startup, then drive only the two SourceRegistry outputs this scenario needs.
        runBlocking { app.container.scope.coroutineContext[Job]?.cancelAndJoin() }
        val source = DelayedBrowse()
        app.container.settings.setChosenSource(source.record.id)
        app.container.sources.setTestFlow<SourceAdapter?>("_active", source)
        app.container.sources.setTestFlow<SourceStatus>("_status", SourceStatus.Ready)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val window = activity.window.decorView as ViewGroup
            fun layout() {
                shadowOf(Looper.getMainLooper()).idle()
                window.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
                window.layout(0, 0, 960, 540)
                shadowOf(Looper.getMainLooper()).idle()
            }
            fun shellTab(label: Int) = window.descendants.filterIsInstance<TextView>().first {
                it.isClickable && it.text == activity.getString(label) && it !in contentDescendants(activity)
            }
            layout()
            fun select(label: Int) {
                assertTrue(shellTab(label).performClick())
                activity.supportFragmentManager.executePendingTransactions()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
                layout()
            }
            select(R.string.nav_discover)
            val content = checkNotNull(activity.supportFragmentManager.findFragmentByTag("tab1")?.view)
            val grid = contentDescendants(activity).filterIsInstance<GalleryGrid>().single()
            val manager = grid.layoutManager as GridLayoutManager
            val category = contentDescendants(activity).filterIsInstance<TextView>().single {
                it.text == activity.getString(R.string.nav_category)
            }
            assertTrue(contentDescendants(activity).any {
                it.contentDescription == activity.getString(R.string.together_title) && it.isShown && it.isFocusable
            })
            assertEquals(1, grid.adapter?.itemCount) // Loading, not ranked or fabricated content.
            source.initial.complete(ItemPage((1..24).map { Item.minimal("item-$it", "Item $it") }, "", 24))
            val deadline = System.nanoTime() + 5_000_000_000L
            while (grid.adapter?.itemCount != 24 && System.nanoTime() < deadline) {
                Thread.sleep(10)
                layout()
            }
            layout()
            assertEquals(24, grid.adapter?.itemCount)
            assertEquals(0, manager.findFirstVisibleItemPosition())

            fun focusDeep() {
                manager.scrollToPositionWithOffset(18, 0)
                layout()
                assertTrue(grid.focusPoster(18))
                assertTrue(manager.findFirstVisibleItemPosition() > 0)
            }
            focusDeep()
            checkNotNull(manager.findViewByPosition(18)).performClick()
            assertEquals(DetailActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
            val beforeBack = manager.findFirstVisibleItemPosition()
            controller.pause().stop().restart().start().resume().visible()
            layout()
            assertEquals(beforeBack, manager.findFirstVisibleItemPosition())

            select(R.string.nav_home)
            select(R.string.nav_discover)
            layout()
            assertTrue(content.isShown)
            assertTrue(category.isFocused)
            assertEquals(0, manager.findFirstVisibleItemPosition())

            focusDeep()
            select(R.string.nav_discover) // Explicit reselect of the current main tab.
            assertTrue(category.isFocused)
            assertEquals(0, manager.findFirstVisibleItemPosition())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun contentDescendants(activity: MainActivity): List<View> =
        (activity.supportFragmentManager.findFragmentByTag("tab1")?.view as? ViewGroup)?.descendants?.toList().orEmpty()

    private class DelayedBrowse : SourceAdapter {
        val initial = CompletableDeferred<ItemPage>()
        override val record = SourceRecord("test-discover", "Test Discover", SourceKind.PROTOCOL)
        override val manifest = null
        override var capabilities = setOf(Cap.CATEGORY)
        override val uiManifest = UIManifest.EMPTY
        override val account = AccountUser.GUEST
        override suspend fun init(): Result<Unit> = Result.success(Unit)
        override suspend fun category(params: Map<String, String>, cursor: String, limit: Int): ItemPage = initial.await()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> SourceRegistry.setTestFlow(field: String, value: T) {
        val output = SourceRegistry::class.java.getDeclaredField(field).apply { isAccessible = true }
        (output.get(this) as MutableStateFlow<T>).value = value
    }
}
