package cn.freeplayer.mini.feature.home

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.HomeTab
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemStats
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.ProtocolSource
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.feature.player.PlayerActivity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-mdpi")
class FeedWakeTest : FeedPageView.Actions {
    private var toggles = 0
    private var likes = 0
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun View.layoutAt(width: Int, height: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    @Test fun feedSelectionIgnoresProvisionalPositionsButNotImmediateNavigationOrReturn() {
        val selection = FeedSelection()
        assertTrue(selection.commit(0, settled = true))
        assertFalse(selection.commit(1, settled = false))
        assertFalse(selection.commit(2, settled = false))
        assertEquals(0, selection.position)
        assertTrue(selection.commit(3, settled = true))
        assertFalse(selection.commit(3, settled = true))
        assertTrue(selection.commit(4, settled = false, immediate = true)) // TV smooth scroll.
        assertFalse(selection.commit(4, settled = true))
        selection.clear() // Leaving the screen releases the current player.
        assertNull(selection.position)
        assertTrue(selection.commit(4, settled = false, immediate = true)) // Return without waiting for IDLE.
    }

    @Test fun hongguoLoadsFreshFeedWithoutRestoringStaleSnapshot() {
        assertFalse(partialHongguo().restoresFeedSnapshot())
        val jiguang = object : SourceAdapter {
            override val record = SourceRecord("jiguang", "极光", SourceKind.LOCAL_JS,
                packageUrl = "https://example.invalid/jiguang.js")
            override val manifest = null
            override val capabilities = emptySet<String>()
            override val account = AccountUser.GUEST
            override val uiManifest = UIManifest.EMPTY
            override suspend fun init() = Result.success(Unit)
        }
        assertTrue(jiguang.restoresFeedSnapshot())
    }

    @Test fun feedCountsRetainInlineZeroOnlyFillMissingAndNeverSubstituteFollows() {
        val inline = JSONObject().put("like_count", 0).put("comment_count", "bad").put("follow_count", 32)
        val item = Item("work", "Title", "", "", "", "", 1, emptyList(), emptyList(), inline)
        val counts = FeedCounts.inline(item)
        assertEquals(FeedCounts(likes = 0), counts)
        val stats = ItemStats.from(JSONObject().put("like_count", 12).put("follow_count", 80).put("comment_count", 3))
        assertEquals(FeedCounts(likes = 0, comments = 3), counts.withStats(stats))
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun longSynopsisExpandsInsideTheCardAndResetsOnPageChangeAndRecycle() {
        val page = FeedPageView(context)
        val summary = (1..24).joinToString("\n") { "第 $it 行简介" }
        val item = Item("first", "这是一部在窄屏上需要换行显示的长标题短剧", "", summary,
            "", "", 36, emptyList(), emptyList(), null)
        page.bind(item, 0, this, setOf(Cap.PLAY), false, false, true)
        page.setReady()
        page.layoutAt(320, 640)
        page.layoutAt(320, 640)
        val labels = page.descendants.filterIsInstance<TextView>()
        val title = labels.first { it.text.toString() == item.title }
        val synopsis = labels.first { it.text.toString() == summary }
        val more = labels.first { it.text == context.getString(R.string.fp_feed_expand) }
        val viewport = synopsis.parent as ScrollView
        assertEquals(17f, title.textSize, .1f)
        assertEquals(2, title.maxLines)
        assertEquals(2, synopsis.maxLines)
        assertTrue(viewport.visibility == View.VISIBLE && viewport.height > 0 && viewport.width <= 230)
        assertTrue(more.visibility == View.VISIBLE && more.performClick())
        page.layoutAt(320, 640)
        assertEquals(context.getString(R.string.fp_feed_collapse), more.text)
        assertTrue(viewport.height in 1..106 && synopsis.height > viewport.height)
        assertTrue(synopsis.performClick())
        assertEquals(2, synopsis.maxLines)
        more.performClick()
        page.setCurrent(false)
        assertEquals(2, synopsis.maxLines)
        page.bind(Item.minimal("second", "B"), 1, this, emptySet(), false, false, true)
        page.layoutAt(320, 640)
        assertEquals(View.GONE, viewport.visibility)
        assertEquals(View.GONE, more.visibility)
        assertEquals(0, toggles)
    }

    private fun partialHongguo() = ProtocolSource(
        SourceRecord("hongguo", "红果", SourceKind.GATEWAY, baseUrl = "http://127.0.0.1:8787",
            builtin = true, manifestJson = """{"id":"hongguo","capabilities":["feed"]}"""),
        OkHttpClient(), "test-client", {},
    )

    @Test fun failedGatewayWithoutAnActiveAdapterExposesErrorThenRecoversOnRetry() = runBlocking {
        val active = MutableStateFlow<SourceAdapter?>(null)
        val status = MutableStateFlow<SourceStatus>(SourceStatus.Error("核心启动失败"))
        val observed = Channel<FeedSourceState>(Channel.UNLIMITED)
        val observer = launch { feedSourceStates(active, status).collect { observed.send(it) } }
        try {
            withTimeout(2_000) {
                assertEquals(FeedSourceState(null, "核心启动失败"), observed.receive())
                status.value = SourceStatus.Loading
                assertEquals(FeedSourceState(null, null), observed.receive())
                val ready = partialHongguo()
                active.value = ready
                status.value = SourceStatus.Ready
                assertEquals(FeedSourceState(ready, null), observed.receive())
            }
        } finally {
            observer.cancel()
            observed.close()
        }
    }

    @Test fun titleOpensDetailsWhileEpisodePreservesProgressAndSource() {
        val page = FeedPageView(context)
        val app = shadowOf(ApplicationProvider.getApplicationContext<Application>())
        val item = Item("series", "Series", "poster", "", "", "", 42, emptyList(), emptyList(),
            JSONObject().put("vid", "hint"))
        var resolved = "episode-17"
        val actions = object : FeedPageView.Actions by this {
            override fun onDetail(item: Item, position: Int) {
                assertEquals(6, position)
                Router.openDetail(context, item, "source-2")
            }
            override fun onPlay(item: Item, position: Int) {
                assertEquals(6, position)
                page.openFullPlayer(item, "source-2", resolved)
            }
        }
        page.bind(item, 6, actions, partialHongguo().capabilities, false, false, true)
        page.setReady()
        page.setProgress(12_345L, 90_000L)
        page.layoutAt(320, 640)
        val labels = page.descendants.filterIsInstance<TextView>()
        val title = labels.first { it.text == item.title }
        val watch = labels.first { it.text == context.getString(R.string.fp_feed_watch_count, 42) }
        assertEquals(1, watch.maxLines)
        assertTrue(title.performClick())
        val detail = checkNotNull(app.nextStartedActivity)
        assertEquals(cn.freeplayer.mini.feature.detail.DetailActivity::class.java.name, detail.component?.className)
        assertEquals("source-2", detail.getStringExtra(Router.EXTRA_SOURCE_ID))
        assertEquals(item.id, detail.getStringExtra(Router.EXTRA_ITEM_ID))
        run {
            assertTrue(watch.isClickable && watch.performClick())
            val intent = checkNotNull(app.nextStartedActivity)
            assertEquals(PlayerActivity::class.java.name, intent.component?.className)
            assertEquals("source-2", intent.getStringExtra(Router.EXTRA_SOURCE_ID))
            assertEquals(item.id, intent.getStringExtra(Router.EXTRA_ITEM_ID))
            assertEquals("episode-17", intent.getStringExtra(Router.EXTRA_EPISODE_ID))
            assertEquals(12_345L, intent.getLongExtra(Router.EXTRA_POSITION_MS, -1L))
        }
        resolved = ""
        page.bind(item, 6, actions, setOf(Cap.PLAY), false, false, true)
        title.performClick()
        val cold = checkNotNull(app.nextStartedActivity)
        assertEquals("hint", cold.getStringExtra(Router.EXTRA_EPISODE_ID))
        assertEquals(0L, cold.getLongExtra(Router.EXTRA_POSITION_MS, -1L))
        page.bind(Item.minimal("other", "Other"), 7, actions, setOf(Cap.PLAY), false, false, false)
        assertEquals(context.getString(R.string.fp_feed_watch), watch.text)
        watch.performClick()
        assertTrue(app.nextStartedActivity == null)
        page.bind(item, 6, actions, setOf(Cap.DETAIL), false, false, true)
        assertTrue(title.isClickable && title.performClick())
        assertEquals(detail.component, app.nextStartedActivity.component)
        assertTrue(watch.visibility == View.GONE && !watch.performClick())
        assertTrue(app.nextStartedActivity == null)
    }

    @Test fun watchLabelsDistinguishTotalAndReleasedEpisodesWithoutUsingPreviewIndex() {
        val totalOnly = Item.from(JSONObject("""{"id":"total","episode_count":42}"""))
        val updating = Item.from(JSONObject("""{"id":"open","episode_count":42,"badges":["更新至12集"],
            "extra":{"episode_index":2,"finished":false}}"""))
        val ongoing = Item.from(JSONObject("""{"id":"ongoing","episode_count":7,"extra":{"finished":false}}"""))
        val unknown = Item.from(JSONObject("""{"id":"unknown","extra":{"episode_index":9}}"""))
        assertEquals(context.getString(R.string.fp_feed_watch_count, 42), feedWatchLabel(context, totalOnly))
        for ((item, released) in listOf(updating to 12, ongoing to 7)) {
            val episode = context.getString(R.string.feed_episode, released)
            assertEquals(context.getString(R.string.detail_updated, episode) + "  " + context.getString(R.string.fp_feed_watch),
                feedWatchLabel(context, item))
        }
        assertEquals(context.getString(R.string.fp_feed_watch), feedWatchLabel(context, unknown))
    }

    @Test fun channelsStayCenteredWithOnlySearchAndScrollWithinNarrowWindows() {
        val bar = FeedMasthead(context, {}, null) {}
        val state = FeedUiState(
            items = listOf(Item.minimal("test", "Test")),
            tabs = listOf(HomeTab("home", "推荐", "", false, ""), HomeTab("a", "真人剧", "42", false, "")),
            capabilities = setOf(Cap.FEED, Cap.PLAY, Cap.SEARCH),
        )
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also { bar.offsetDescendantRectToMyCoords(view, it) }
        bar.bind(state)
        bar.layoutAt(360, 56)
        val actions = bar.descendants.filterIsInstance<FpIconButton>().toList()
        assertEquals(1, actions.size)
        assertEquals(context.getString(R.string.nav_search), actions.single().contentDescription)
        assertTrue(actions.all { it.background == null && it.width >= 48 && it.height >= 48 })
        val buttons = bar.channels.descendants.filterIsInstance<TextView>()
        fun assertCentered() {
            val first = bounds(buttons.first())
            val last = bounds(buttons.last())
            assertEquals(360f, (first.left + last.right).toFloat(), 1f)
            if (actions.single().visibility == View.VISIBLE) {
                assertEquals(bounds(actions.single()).centerY(), first.centerY())
                assertTrue(last.right <= bounds(actions.single()).left)
            }
        }
        assertCentered()
        bar.bind(state.copy(capabilities = setOf(Cap.FEED, Cap.PLAY)))
        bar.layoutAt(360, 56)
        assertTrue(actions.first().visibility != View.VISIBLE)
        assertCentered()
        bar.bind(state.copy(tabs = (1..12).map { HomeTab("$it", "Channel $it", "$it", false, "") }))
        bar.layoutAt(320, 56)
        assertTrue(bar.channels.canScrollHorizontally(1))
        assertTrue(bar.channels.right <= bounds(actions.single()).left)
    }

    @Test fun realChannelsStaySelectableOnEmptyAndErrorPagesAndRespectCapabilities() {
        var selected = -1
        val strip = FeedChannels(context) { selected = it }
        val tabs = listOf(HomeTab("home", "推荐", "", false, ""), HomeTab("a", "真人剧", "42", false, ""))
        val state = FeedUiState(tabs = tabs, loading = true, capabilities = setOf(Cap.FEED))
        strip.bind(state)
        strip.layoutAt(320, 48)
        val labels = strip.descendants.filterIsInstance<TextView>()
        assertTrue(labels.first { it.text == "推荐" }.isSelected)
        assertTrue(labels.first { it.text == "真人剧" }.performClick())
        assertEquals(1, selected)
        strip.bind(state.copy(tabIndex = 1, loading = false, empty = true))
        strip.layoutAt(320, 48)
        assertTrue(labels.first { it.text == "真人剧" }.isSelected)
        strip.bind(state.copy(tabIndex = 1, loading = false, error = "Unavailable"))
        assertTrue(labels.first { it.text == "推荐" }.performClick())
        assertEquals(0, selected)
        strip.bind(state.copy(tabs = tabs.take(1)))
        assertEquals(View.VISIBLE, strip.visibility)
        assertEquals("推荐", labels.single().text)
        strip.bind(state.copy(capabilities = emptySet()))
        assertEquals(View.GONE, strip.visibility)
    }

    @Test fun wakeDoesNotPauseOrHitControlsOnFirstTouch() {
        val root = FeedRoot(context)
        val page = FeedPageView(context)
        root.addView(page)
        page.bind(Item.minimal("test", "Test"), 0, this, setOf(Cap.LIKE, Cap.PLAY),
            liked = false, favorited = false, current = true)
        page.setReady()
        root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 360, 720)
        var timer: Runnable? = null
        val idle = FeedCleanController({ true }, { r, _ -> timer = r }, { timer = null }) {
            page.setClean(it, showProgress = false, animated = false)
        }
        root.idle = idle
        idle.refresh()
        checkNotNull(timer).run()
        assertTrue(idle.clean)
        assertTrue(page.descendants.any { it.contentDescription == context.getString(R.string.fp_feed_reveal) })
        fun tap() {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 160f, 310f, 0)
                try { assertTrue(root.dispatchTouchEvent(event)) } finally { event.recycle() }
                shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            }
        }
        tap()
        shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        assertTrue(!idle.clean)
        assertEquals(0, toggles)
        tap()
        shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        assertEquals(1, toggles)
        checkNotNull(timer).run()
        tap()
        shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS)
        tap()
        shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        assertEquals(1, likes)
        assertEquals(1, toggles)
    }

    override fun onTogglePlay(position: Int) { toggles++ }
    override fun onDoubleTapLike(item: Item) { likes++ }
    override fun onPlay(item: Item, position: Int) = error("Unexpected play action")
    override fun onDetail(item: Item, position: Int) = error("Unexpected details")
    override fun onLike(item: Item) = error("Unexpected like button")
    override fun onFavorite(item: Item) = error("Unexpected favorite action")
    override fun onComment(item: Item) = error("Unexpected comment action")
    override fun onRetry(position: Int) = error("Unexpected retry action")
    override fun onSpeedLockChanged(locked: Boolean) = error("Unexpected speed lock")
}
