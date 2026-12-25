package cn.freeplayer.mini.feature.home

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import cn.freeplayer.mini.R
import cn.freeplayer.mini.TvMode
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class HomePrismTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val item = Item("1", "A Winter Night on the Last Train", "", "A late train changes course.",
        "", "", 24, listOf("Drama"), listOf("Drama", "Mystery"), null)
    private val second = Item.minimal("2", "Tides")
    private var opened = ""
    private val actions = object : FeedPageView.Actions {
        override fun onPlay(item: Item, position: Int) { opened = item.id }
        override fun onDetail(item: Item, position: Int) = error("Unexpected details")
        override fun onLike(item: Item) = Unit
        override fun onFavorite(item: Item) = Unit
        override fun onComment(item: Item) = Unit
        override fun onRetry(position: Int) = Unit
        override fun onTogglePlay(position: Int) = Unit
        override fun onDoubleTapLike(item: Item) = Unit
        override fun onSpeedLockChanged(locked: Boolean) = Unit
    }

    private fun banner(movie: Item, url: String = "wide-${movie.id}"): Item = Item.from(movie.toJson()
        .put("cover", "poster-${movie.id}").put("extra", JSONObject().put("backdrop", url)))

    private fun View.layoutAt(w: Int, h: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun ViewGroup.boundsOf(view: View) = Rect(0, 0, view.width, view.height).also {
        offsetDescendantRectToMyCoords(view, it)
    }

    private fun scene(page: FeedPageView, width: Int, height: Int) {
        val top = HomeMasthead(context).apply {
            addAction(FpIcons.search, "Search") {}
            addAction(FpIcons.volume_up, "Action") {}
        }
        FrameLayout(context).apply {
            addView(page)
            addView(top, Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT))
            layoutAt(width, height)
            val controls = top.descendants.filterIsInstance<FpIconButton>().toList()
            assertEquals(2, controls.size)
            assertTrue(controls.all { it.width >= 48 && boundsOf(it).right <= width })
        }
    }

    @Test
    fun narrowFeedClearsDockAndKeepsLocalFavorites() {
        val page = FeedPageView(context)
        page.bind(item, 0, actions, setOf(Cap.LIKE, Cap.PLAY, Cap.COMMENTS),
            liked = true, favorited = false, current = true)
        page.setReady()
        page.setProgress(12_000, 90_000)
        scene(page, 320, 640)
        val title = page.descendants.filterIsInstance<TextView>().first { it.text == item.title }
        val save = page.descendants.first { it.contentDescription == context.getString(R.string.fp_home_save) }
        val watch = page.descendants.filterIsInstance<TextView>().first {
            it.text == context.getString(R.string.fp_feed_watch_count, item.episodeCount)
        }
        assertTrue(page.boundsOf(title).right < page.boundsOf(save).left)
        assertTrue(page.boundsOf(watch).bottom < 640 - 74 && watch.height >= 48)
        assertTrue(save.width >= 48 && save.height >= 48)
        assertTrue(title.performClick())
        assertEquals(item.id, opened)
        page.bind(second, 1, actions, emptySet(), liked = false, favorited = true, current = true)
        assertTrue(save.visibility == View.VISIBLE && save.isSelected)
        assertEquals(View.GONE, watch.visibility)
        assertFalse(title.isClickable)
    }

    @Test fun narrowBannerKeepsPictureAndActionsClearOfTitle() {
        val hero = ShowcaseHeroView(context) { opened = it.id }
        hero.setItems(listOf(banner(item), banner(second)), true, savingData = true)
        assertEquals(300, bannerHeight(320, 640))
        hero.layoutAt(320, bannerHeight(320, 640))
        val action = hero.descendants.filterIsInstance<FpIconButton>().single { it.visibility == View.VISIBLE }
        val title = hero.descendants.filterIsInstance<TextView>().first { it.text == item.title }
        val image = hero.descendants.filterIsInstance<ImageView>().first()
        assertEquals(Rect(0, 0, 320, 300), hero.boundsOf(image))
        assertEquals(ImageView.ScaleType.CENTER_CROP, image.scaleType)
        assertEquals(context.getString(R.string.fp_home_item_details, item.title), action.contentDescription)
        assertTrue(action.background == null)
        val bounds = hero.boundsOf(action)
        assertTrue(hero.boundsOf(title).bottom <= bounds.top && bounds.right <= 320 && bounds.bottom <= hero.height)
        assertTrue(title.width >= 280)
        assertTrue(action.width >= 48 && action.height >= 48)
        val pager = hero.descendants.filterIsInstance<ViewPager2>().single()
        assertFalse((pager.getChildAt(0) as RecyclerView).layoutManager!!.isItemPrefetchEnabled)
        pager.setCurrentItem(1, false)
        assertTrue(action.performClick())
        assertEquals(second.id, opened)
        hero.setItems(listOf(banner(second)), false)
        assertEquals(View.GONE, action.visibility)
        assertFalse(pager.isUserInputEnabled)
    }

    @Test fun phoneSearchUsesSafeInsetWithoutPushingRealArtworkDown() {
        val staging = Ui.column(context)
        val search = FpIconButton(context, FpIcons.search)
        staging.addView(search)
        val hero = ShowcaseHeroView(context) {}
        hero.setItems(listOf(banner(item)), true)
        val stage = ShowcaseStage(context, hero).apply { visibility = View.VISIBLE }
        stage.placeSearch(search, safeTop = 24, edge = 10)
        stage.layoutAt(320, 180)
        assertEquals(Rect(0, 0, 320, 180), stage.boundsOf(hero))
        assertEquals(Rect(262, 24, 310, 72), stage.boundsOf(search))
        assertEquals(0, staging.childCount)
        assertEquals(null, search.background)
        stage.placeSearch(search, safeTop = 30, edge = 10)
        stage.layoutAt(320, 180)
        assertEquals(30, stage.boundsOf(search).top)
        assertEquals(0, hero.top)
    }

    @Test fun onlyDedicatedNonDramaCapabilitiesCanProvideBanners() {
        fun source(id: String, caps: Set<String>) = object : SourceAdapter {
            override val record = SourceRecord(id, id, SourceKind.LOCAL_JS)
            override val manifest = null
            override val account = AccountUser.GUEST
            override val uiManifest = UIManifest.EMPTY
            override val capabilities = caps
            override suspend fun init() = Result.success(Unit)
        }
        assertFalse(source("directory", setOf(Cap.FEED, Cap.RANK, Cap.NEW)).hasCatalogHero())
        assertTrue(source("jiguang", setOf(Cap.HERO)).hasCatalogHero())
    }

    @Test fun missingOrRepeatedPosterNeverOccupiesTheBannerSlot() {
        val hero = ShowcaseHeroView(context) { opened = it.id }
        val pager = hero.descendants.filterIsInstance<ViewPager2>().single()
        val coverOnly = Item.from(item.toJson().put("cover", "ordinary"))
        assertEquals("ordinary", coverOnly.backdrop()) // This fallback is intentionally forbidden in hero.
        hero.setItems(listOf(coverOnly, banner(item, "  "), banner(second, " poster-2 "), second), true)
        assertEquals(View.GONE, hero.visibility)
        assertEquals(0, pager.adapter!!.itemCount)
        val valid = banner(second)
        hero.setItems(List(6) { coverOnly } + listOf(valid, valid), true)
        assertEquals(View.VISIBLE, hero.visibility)
        assertEquals(1, pager.adapter!!.itemCount)
        hero.setItems(emptyList(), false)
        assertEquals(View.GONE, hero.visibility)
    }

    @Test fun onlyDecodedLandscapeArtCanBeABanner() {
        assertTrue(isLandscapeBanner(1920, 1080))
        assertTrue(isLandscapeBanner(3200, 1000))
        assertFalse(isLandscapeBanner(1080, 1920))
        assertFalse(isLandscapeBanner(1000, 1000))
        assertFalse(isLandscapeBanner(1920, 0))
        assertFalse(isLandscapeBanner(-1, -1))
    }

    @Test fun sourceResetForgetsThePreviousSlideAndFavoriteEvenWhenIdsOverlap() {
        val hero = ShowcaseHeroView(context) { opened = it.title }
        val pager = hero.descendants.filterIsInstance<ViewPager2>().single()
        hero.setItems(listOf(banner(item), banner(second)), true, onFavorite = {})
        hero.setSaved(setOf(second.id))
        hero.layoutAt(320, 180)
        pager.setCurrentItem(1, false)
        hero.setItems(emptyList(), false)
        hero.setSaved(emptySet())
        val fresh = banner(Item.minimal("1", "New library"), "different")
        hero.setItems(listOf(fresh, banner(second)), true, onFavorite = {})
        hero.layoutAt(320, 180)
        assertEquals(0, pager.currentItem)
        val buttons = hero.descendants.filterIsInstance<FpIconButton>().toList()
        assertFalse(buttons.last().isSelected)
        buttons.first().performClick()
        assertEquals(fresh.title, opened)
    }

    @Test fun releasesAndRecommendationsUsePortraitCoversAndKeepEveryTitle() {
        val parent = FrameLayout(context)
        val movies = (1..12).map { banner(Item.minimal("$it", "Title $it")) }
        for (style in ShowcaseShelf.Style.entries) {
            val shelf = ShowcaseShelf(style, null)
            shelf.submitList(movies)
            val holder = shelf.onCreateViewHolder(parent, 0)
            shelf.onBindViewHolder(holder, 0)
            assertEquals(movies, shelf.currentList)
            val imageBox = (holder.image.parent as View).layoutParams
            assertEquals(style == ShowcaseShelf.Style.RESUME, imageBox.width > imageBox.height)
            val expected = if (style == ShowcaseShelf.Style.RESUME) "wide-1" else "poster-1"
            assertEquals(expected, showcaseImage(movies.first(), style))
            assertTrue(!holder.itemView.isClickable && !holder.itemView.isFocusable)
            assertEquals(style == ShowcaseShelf.Style.CHART, holder.rank != null)
        }
    }

    @Test fun heroPlayAndSaveFollowSelectionWithoutReplacingDetails() {
        var saved = ""
        val hero = ShowcaseHeroView(context) { opened = "detail:${it.id}" }
        hero.setItems(listOf(banner(item), banner(second)), true,
            onPlay = { opened = "play:${it.id}" }, onFavorite = { saved = it.id })
        hero.setSaved(setOf(second.id))
        hero.layoutAt(320, 180)
        val actions = hero.descendants.filterIsInstance<FpIconButton>().toList()
        assertEquals(3, actions.size)
        assertTrue(actions.all { it.visibility == View.VISIBLE && it.width >= 48 && it.height >= 48 && it.background == null })
        assertTrue(hero.boundsOf(actions.first()).right <= hero.boundsOf(actions.last()).left)
        assertTrue(hero.boundsOf(actions.last()).right <= 320)
        assertFalse(actions.last().isSelected)
        hero.descendants.filterIsInstance<ViewPager2>().single().setCurrentItem(1, false)
        assertTrue(actions.last().isSelected)
        actions.first().performClick()
        actions.last().performClick()
        assertEquals("play:2", opened)
        assertEquals("2", saved)
        assertTrue(actions[1].performClick())
        assertEquals("detail:2", opened)
        hero.setItems(listOf(banner(item), banner(second)), true)
        assertEquals(1, hero.descendants.filterIsInstance<ViewPager2>().single().currentItem)
        assertEquals(1, actions.count { it.visibility == View.VISIBLE })
        hero.setItems(listOf(banner(item)), false)
        assertTrue(actions.all { it.visibility == View.GONE })
    }

    @Test fun resumeIsSourceScopedAndRequiresUsableProgress() {
        val row = LibraryEntry("film", "id", "A", "", "ep", 1, 30_000, 120_000)
        val entries = listOf(row.copy(sourceId = "other"), row.copy(episodeId = ""), row.copy(positionMs = 0),
            row.copy(positionMs = row.durationMs), row.copy(durationMs = 0), row)
        assertEquals(listOf(row), continuing(entries, "film"))
        assertTrue(continuing(entries, "missing").isEmpty())
        val shelf = ShowcaseShelf(ShowcaseShelf.Style.RESUME) { opened = it.id }
        shelf.submitHistory(listOf(row))
        val holder = shelf.onCreateViewHolder(FrameLayout(context), 0)
        shelf.onBindViewHolder(holder, 0)
        assertEquals(.25f, holder.progress!!.scaleX, .001f)
        assertTrue(holder.image.layoutParams != null && holder.itemView.isClickable)
        assertEquals(context.getString(R.string.fp_home_watched, 25), holder.subtitle.text)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-notouch", shadows = [TvMode::class])
    fun remoteCanReturnToTheCurrentTabWithoutABannerOrNotice() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val tab = View(activity).apply { isFocusable = true; tag = "fp_tv_current_tab" }
        val browse = View(activity).apply { isFocusable = true }
        val shelf = Ui.column(activity).apply {
            addView(browse, Ui.lp(120, 48))
            addView(RecyclerView(activity), Ui.lp(600, 180))
        }
        val catalog = TvCatalogScroll(activity).apply {
            hero = ShowcaseHeroView(activity) {}
            hero.setItems(listOf(item), true)
            notice = View(activity).apply { visibility = View.GONE }
            sections = Ui.column(activity).apply { addView(shelf) }
            addView(Ui.column(activity).also { body ->
                body.addView(hero)
                body.addView(notice)
                body.addView(sections)
            })
        }
        activity.setContentView(Ui.column(activity).apply {
            addView(tab, Ui.lp(120, 72))
            addView(catalog, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight = 1f))
        })
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(browse.requestFocus())
        assertTrue(catalog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue(tab.isFocused)
        controller.pause().stop().destroy()
    }

    @Test @Config(qualifiers = "sw720dp-w1280dp-h720dp-land-mdpi")
    fun wideSingleBannerFillsActualViewportWithoutLetterboxing() {
        val hero = ShowcaseHeroView(context) { opened = it.id }
        hero.setItems(listOf(banner(item)), true)
        val height = bannerHeight(960, 480)
        assertEquals(360, height)
        hero.layoutAt(960, height)
        val title = hero.descendants.filterIsInstance<TextView>().first { it.text == item.title }
        val photo = hero.descendants.filterIsInstance<ImageView>().first { it.width > 300 }
        assertEquals(Rect(0, 0, 960, height), hero.boundsOf(photo))
        assertEquals(ImageView.ScaleType.CENTER_CROP, photo.scaleType)
        assertTrue(hero.boundsOf(title).left >= 24 && hero.boundsOf(title).bottom <= hero.height)
        assertFalse(hero.descendants.filterIsInstance<ViewPager2>().single().isUserInputEnabled)
    }
}
