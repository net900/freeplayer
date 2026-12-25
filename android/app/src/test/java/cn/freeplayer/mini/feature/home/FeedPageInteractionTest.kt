package cn.freeplayer.mini.feature.home

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.view.descendants
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-mdpi")
class FeedPageInteractionTest : FeedPageView.Actions {
    private val likes = mutableListOf<String>()
    private val toggles = mutableListOf<Int>()

    @Test fun sideActionOnlyFiresOnCompletedPressAndTargetsTheReboundCard() = withPage { page ->
        bind(page, "first", 0)
        fun pressLike(end: Int = MotionEvent.ACTION_UP) {
            val like = page.descendants.first { it.contentDescription == page.context.getString(R.string.fp_home_like) }
            val bounds = Rect(0, 0, like.width, like.height)
            page.offsetDescendantRectToMyCoords(like, bounds)
            assertTrue(like.width > 0 && like.height > 0)
            page.press(bounds.exactCenterX(), bounds.exactCenterY(), end)
        }

        pressLike(MotionEvent.ACTION_CANCEL)
        assertEquals(emptyList<String>(), likes)
        pressLike()
        assertEquals(listOf("first"), likes)

        bind(page, "second", 1)
        pressLike()
        assertEquals(listOf("first", "second"), likes)
        assertTrue(toggles.isEmpty())
    }

    @Test fun videoTapCanceledOrAwaitingConfirmationAtRebindDoesNotTogglePlayback() = withPage { page ->
        bind(page, "first", 0)
        page.press(160f, 310f, MotionEvent.ACTION_CANCEL)
        assertTrue(toggles.isEmpty())

        page.press(160f, 310f, waitForConfirmation = false)
        bind(page, "second", 1)
        settleTouch()
        assertTrue(toggles.isEmpty())

        page.press(160f, 310f)
        assertEquals(listOf(1), toggles)
    }

    @Test fun prewarmedPageNeverFlashesLoadingButSlowPlaybackAndRetriesStillGiveFeedback() = withPage { page ->
        val clock = shadowOf(Looper.getMainLooper())
        val buffering = page.context.getString(R.string.player_buffering)
        fun visible() = page.descendants.filterIsInstance<android.widget.TextView>().any {
            it.text == buffering && it.visibility == View.VISIBLE
        }
        bind(page, "next", 1)
        page.setCurrent(false)
        page.setLoading(true, buffering)
        clock.idleFor(1, TimeUnit.SECONDS)
        assertTrue(!visible())
        page.setReady()
        page.setFirstFrameRendered(true)
        page.setCurrent(true)
        clock.idleFor(1, TimeUnit.SECONDS)
        assertTrue(!visible())
        page.setLoading(true, buffering)
        clock.idleFor(100, TimeUnit.MILLISECONDS)
        assertTrue(!visible())
        page.setReady()
        clock.idleFor(1, TimeUnit.SECONDS)
        assertTrue(!visible())
        bind(page, "cold", 2)
        page.setLoading(true, buffering)
        page.setReady()
        page.setPlaying(true)
        clock.idleFor(1, TimeUnit.SECONDS)
        assertTrue(visible()) // No frame for this recycled output yet.
        page.setFirstFrameRendered(true)
        assertTrue(!visible())
        page.setFirstFrameRendered(false)
        page.setLoading(true, buffering)
        page.setFirstFrameRendered(true)
        clock.idleFor(1, TimeUnit.SECONDS)
        assertTrue(visible()) // New frame before READY.
        page.setReady()
        assertTrue(!visible())
        page.setLoading(true, buffering)
        page.setError("Offline")
        clock.idleFor(1, TimeUnit.SECONDS)
        assertTrue(!visible())
    }

    @Test fun localLikeIsAvailableOnlyForPlayableFeedsAndDoesNotShowRemoteCounts() = withPage { page ->
        val item = Item.minimal("local", "Series")
        page.bind(item, 0, this, setOf(Cap.FEED, Cap.PLAY), true, false, true)
        page.setCounts(FeedCounts(likes = 321L))
        val like = page.descendants.first { it.contentDescription?.contains(page.context.getString(R.string.fp_feed_local_like)) == true }
        assertTrue(like.visibility == View.VISIBLE && like.isSelected && like.performClick())
        assertEquals(listOf("local"), likes)
        page.bind(item, 0, this, setOf(Cap.PLAY), false, false, true)
        assertEquals(View.GONE, like.visibility)
    }

    @Test fun updateItemRefreshesSameCardMetadataWithoutResettingThePage() = withPage { page ->
        val old = Item("card", "原标题", "", "旧简介", "series", "", 0, emptyList(), emptyList(), null)
        page.bind(old, 0, this, setOf(Cap.FEED, Cap.PLAY), liked = false, favorited = false, current = true)
        val updated = Item("card", "新标题", "", "新简介", "series", "", 0, emptyList(), emptyList(), null)
        page.updateItem(updated)
        val texts = page.descendants.filterIsInstance<android.widget.TextView>()
        assertTrue(texts.any {
            it.text == "新标题" && it.contentDescription?.toString()?.contains("新标题") == true
        })
        assertTrue(texts.any { it.text == "新简介" })
        assertEquals("card", page.itemId)
    }

    private fun withPage(test: (FeedPageView) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val activity = controller.setup().get()
            val page = FeedPageView(activity)
            activity.setContentView(page)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(page.isAttachedToWindow)
            test(page)
        }
    }

    private fun bind(page: FeedPageView, id: String, position: Int) {
        page.bind(Item.minimal(id, id), position, this, setOf(Cap.PLAY, Cap.LIKE),
            liked = false, favorited = false, current = true)
        page.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 360, 720)
    }

    private fun FeedPageView.press(x: Float, y: Float, end: Int = MotionEvent.ACTION_UP,
                                   waitForConfirmation: Boolean = true) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, end)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                assertTrue(dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        }
        if (waitForConfirmation) settleTouch()
    }

    private fun settleTouch() = shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)

    override fun onDetail(item: Item, position: Int) = error("Unexpected details")
    override fun onLike(item: Item) { likes += item.id }
    override fun onTogglePlay(position: Int) { toggles += position }
    override fun onPlay(item: Item, position: Int) = error("Unexpected full-player launch")
    override fun onFavorite(item: Item) = error("Unexpected favorite")
    override fun onComment(item: Item) = error("Unexpected comment")
    override fun onRetry(position: Int) = error("Unexpected retry")
    override fun onDoubleTapLike(item: Item) = error("Unexpected double tap")
    override fun onSpeedLockChanged(locked: Boolean) = error("Unexpected speed lock change")
}
