package cn.freeplayer.mini.feature.discover

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.GridLayoutManager
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.R
import cn.freeplayer.mini.TvMode
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpCover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class GalleryGridTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val titles = (1..12).map { Item.minimal("film-$it", "Film $it") }

    private fun GalleryGrid.sizeAt(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(530, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, 530)
    }

    @Test fun firstViewportHasThreeRankedPostersAndAnUnnumberedSecondCollection() {
        val grid = GalleryGrid(context)
        var opened = ""
        val ranks = GallerySection(Cap.RANK, true, null, {}) { opened = it.id }
        val recent = GallerySection(Cap.NEW, false, R.string.new_title, {}) {}
        grid.showSections(listOf(ranks, recent))
        // A slower rank response must not change the order or consume the full screen.
        recent.loaded(titles)
        grid.sizeAt(320)
        ranks.loaded(titles)
        grid.sizeAt(320)
        val manager = grid.layoutManager as GridLayoutManager
        assertEquals(3, manager.spanCount)
        val row = (0..2).map { requireNotNull(manager.findViewByPosition(it)) }
        assertTrue(row.all { it.isFocusable && it.width >= 84 && it.top == row.first().top })
        assertTrue(row.zipWithNext().all { (a, b) -> a.right < b.left })
        assertTrue(row[1].performClick())
        assertEquals("film-2", opened)
        assertEquals(3, manager.spanSizeLookup.getSpanSize(3))
        val covers = grid.descendants.filterIsInstance<FpCover>().toList()
        assertTrue(covers.size >= 6)
        assertTrue(covers[0].height < covers[3].height)
        assertEquals(listOf("01", "02", "03"), grid.descendants.filterIsInstance<TextView>()
            .map { it.text.toString() }.filter { it.matches(Regex("[0-9]{2}")) }.toList())
        grid.sizeAt(770)
        assertEquals(7, manager.spanCount)
        assertEquals(7, ranks.itemCount)
        assertEquals(7, manager.spanSizeLookup.getSpanSize(7))
    }

    @Test fun emptyAndErrorOfferRetryWithoutDisablingNeighboringFilms() {
        val grid = GalleryGrid(context)
        var attempts = 0
        val rank = GallerySection(Cap.RANK, true, null, { attempts++ }) {}
        val recent = GallerySection(Cap.NEW, false, R.string.new_title, {}) {}
        grid.showSections(listOf(rank, recent))
        recent.loaded(titles)
        rank.failed()
        repeat(2) {
            grid.sizeAt(360)
            val retry = grid.descendants.filterIsInstance<TextView>().first { it.text == context.getString(R.string.action_retry) }
            assertTrue(retry.isFocusable && retry.visibility == View.VISIBLE && retry.performClick())
            assertTrue(grid.descendants.any { it is FpCover })
            rank.loaded(emptyList())
        }
        assertEquals(2, attempts)
    }

    @Test fun shortCatalogHasTwoCompleteRowsAndKeepsPostersOnAppend() {
        val grid = GalleryGrid(context)
        var more = 0
        val section = GallerySection(Cap.CATEGORY, false, null, {}, CatalogColors.forTheme(light = false), { more++ }) {}
        grid.showSections(listOf(section))
        section.renderCatalog(CatalogPageState(titles.take(6), CatalogStatus.READY, hasMore = true))
        grid.sizeAt(320)
        val manager = grid.layoutManager as GridLayoutManager
        val rowOne = (0..2).map { requireNotNull(manager.findViewByPosition(it)) }
        val rowTwo = (3..5).map { requireNotNull(manager.findViewByPosition(it)) }
        assertTrue(rowOne.all { it.isFocusable && it.top == rowOne.first().top })
        assertTrue(rowTwo.all { it.isFocusable && it.top == rowTwo.first().top && it.top > rowOne.first().top })
        assertEquals(3, manager.spanSizeLookup.getSpanSize(6))
        val footer = grid.descendants.filterIsInstance<TextView>().first { it.text == context.getString(R.string.catalog_more) }
        assertTrue(footer.isFocusable && footer.performClick())
        assertEquals(1, more)
        section.renderCatalog(CatalogPageState(titles, CatalogStatus.READY))
        grid.sizeAt(320)
        assertTrue(rowOne.first() === manager.findViewByPosition(0))
        assertEquals(12, section.itemCount)
        assertEquals(1, manager.spanSizeLookup.getSpanSize(6))
    }

    @Test fun phoneCatalogReplacesDeepBrowsePositionWithTheFirstRankRow() {
        val grid = GalleryGrid(context)
        val colors = CatalogColors.forTheme(light = false)
        val browse = GallerySection(Cap.CATEGORY, false, null, {}, colors) {}
        grid.showSections(listOf(browse))
        browse.renderCatalog(CatalogPageState(titles + titles + titles, CatalogStatus.READY))
        grid.sizeAt(320)
        grid.scrollBy(0, 900)
        val manager = grid.layoutManager as GridLayoutManager
        assertTrue(manager.findFirstVisibleItemPosition() > 0)

        var retries = 0
        val rank = GallerySection(Cap.RANK, false, null, { retries++ }, colors) {}
        grid.showSections(listOf(rank))
        rank.renderCatalog(CatalogPageState(status = CatalogStatus.FAILED))
        grid.sizeAt(320)
        assertEquals(0, manager.findFirstVisibleItemPosition())
        val errorLabels = grid.descendants.filterIsInstance<TextView>().toList()
        assertTrue(errorLabels.any { it.text == context.getString(R.string.catalog_rank_failed) })
        assertTrue(errorLabels.single { it.text == context.getString(R.string.action_retry) }.performClick())
        assertEquals(1, retries)

        rank.renderCatalog(CatalogPageState(titles, CatalogStatus.READY))
        grid.sizeAt(320)
        val first = manager.findViewByPosition(0) as ViewGroup
        assertTrue(first.descendants.filterIsInstance<TextView>().any { it.text.toString() == "01" })
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch", shadows = [TvMode::class])
    fun tvCatalogKeepsFocusedPosterWhenLoadingAppendsAnotherRow() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val grid = GalleryGrid(activity)
            // An unattached View has no TV window focus/touch-mode state.
            activity.setContentView(grid)
            val section = GallerySection(Cap.RANK, false, null, {}, CatalogColors.forTheme(light = false), {}) {}
            grid.showSections(listOf(section))
            section.renderCatalog(CatalogPageState(titles.take(6), CatalogStatus.READY, hasMore = true))
            shadowOf(Looper.getMainLooper()).idle()
            grid.sizeAt(960)
            assertEquals(6, grid.columnCount)
            val poster = requireNotNull(grid.layoutManager?.findViewByPosition(2))
            assertTrue(grid.focusPoster(2))
            // The grid is measured directly in this test; DecorView.currentFocus can
            // still hold the window's initial focus before its next traversal.
            assertTrue(poster.isFocused)
            assertSame(poster, grid.findFocus())
            section.renderCatalog(CatalogPageState(titles.take(6), CatalogStatus.LOADING, hasMore = true))
            section.renderCatalog(CatalogPageState(titles, CatalogStatus.READY))
            shadowOf(Looper.getMainLooper()).idle()
            grid.sizeAt(960)
            assertSame(poster, grid.layoutManager?.findViewByPosition(2))
            assertSame(poster, grid.findFocus())
            assertTrue(poster.isFocused)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch", shadows = [TvMode::class])
    fun tvRankTabLeadsDownToTheFirstRowAfterReplacingAnOldFocusedGrid() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val grid = GalleryGrid(activity)
            val rankTab = TextView(activity).apply {
                setText(R.string.catalog_rank)
                isFocusable = true
            }
            val root = Ui.column(activity).apply {
                addView(rankTab, Ui.lp(140, 54))
                addView(grid, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            activity.setContentView(root)
            fun layout() {
                root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 960, 540)
            }
            val colors = CatalogColors.forTheme(light = false)
            val browse = GallerySection(Cap.CATEGORY, false, null, {}, colors) {}
            grid.showSections(listOf(browse))
            browse.renderCatalog(CatalogPageState(titles + titles + titles, CatalogStatus.READY))
            shadowOf(Looper.getMainLooper()).idle()
            layout()
            val manager = grid.layoutManager as GridLayoutManager
            manager.scrollToPositionWithOffset(18, 0)
            layout()
            assertTrue(grid.focusPoster(18))
            assertTrue(manager.findFirstVisibleItemPosition() > 0)

            // A route replacement moves focus to its tab before swapping the grid.
            assertTrue(rankTab.requestFocus())
            val rank = GallerySection(Cap.RANK, false, null, {}, colors) {}
            grid.showSections(listOf(rank))
            rank.renderCatalog(CatalogPageState(titles, CatalogStatus.READY, hasMore = true))
            layout()
            assertTrue(rankTab.isFocused)
            assertEquals(0, manager.findFirstVisibleItemPosition())
            val next = requireNotNull(FocusFinder.getInstance().findNextFocus(root, rankTab, View.FOCUS_DOWN))
            assertTrue(grid.getChildAdapterPosition(next) in 0 until grid.columnCount)
            assertTrue(next.requestFocus())
            assertTrue(next.isFocused)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun sourceCapabilitiesSelectOnlyUsableCollections() {
        assertEquals(listOf(Cap.RANK, Cap.NEW), gallerySections(setOf(Cap.CATEGORY, Cap.NEW, Cap.RANK)))
        assertEquals(listOf(Cap.CATEGORY), gallerySections(setOf(Cap.CATEGORY, Cap.FEED)))
        assertEquals(listOf(Cap.CALENDAR), gallerySections(setOf(Cap.CALENDAR)))
        assertEquals(listOf(Cap.FEED), gallerySections(setOf(Cap.FEED)))
        assertTrue(gallerySections(setOf(Cap.SEARCH)).isEmpty())
        assertEquals(2, GalleryGrid.columns(228, false))
        assertEquals(6, GalleryGrid.columns(880, true))
        assertEquals(8, GalleryGrid.columns(1184, true))
    }
}
