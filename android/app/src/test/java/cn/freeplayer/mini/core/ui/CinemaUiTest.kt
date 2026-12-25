package cn.freeplayer.mini.core.ui

import android.content.Context
import android.widget.TextView
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import cn.freeplayer.mini.core.ui.widget.FpSeekBar
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.core.ui.widget.CinemaTabs
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class CinemaUiTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun View.layoutAt(w: Int, h: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun dock() = CinemaTabs(context).apply {
        addTab("Home") { select(0, true) }
        addTab("Discover") { select(1, false) }
        addTab("Library") { select(2, false) }
        select(0, true)
    }

    @Test fun transparentTabsKeepTargetsAndSelectionOnResize() {
        val bar = dock()
        bar.layoutAt(288, 68)
        assertEquals(3, bar.childCount)
        assertTrue(bar.background == null)
        val tab = bar.getChildAt(2) as TextView
        assertTrue(tab.height >= 48 && tab.background == null)
        assertTrue(tab.performClick())
        assertSame(tab, bar.getChildAt(2))
        assertTrue(tab.isSelected && !bar.getChildAt(0).isSelected)
        bar.layoutAt(720, 68)
        assertTrue(tab.isSelected && tab.right <= bar.width)
        assertEquals(tab.width, bar.getChildAt(0).width)
    }

    @Test fun cleanTabsCannotInterceptTheFirstWakeUpTouch() {
        val bar = dock()
        bar.layoutAt(320, 68)
        bar.setClean(true)
        val event = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 180f, 30f, 0)
        try { assertTrue(!bar.dispatchTouchEvent(event)) } finally { event.recycle() }
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, bar.importantForAccessibility)
        bar.setClean(false)
        assertEquals(View.VISIBLE, bar.visibility)
        assertTrue(bar.getChildAt(1).performClick() && bar.getChildAt(1).isSelected)
    }

    @Test fun cancelledSeekNeverCommitsAndAccessibleStepClampsAtEnd() {
        val bar = FpSeekBar(context)
        bar.layoutAt(288, 44)
        bar.durationMs = 60_000
        bar.positionMs = 55_000
        val commits = mutableListOf<Long>()
        var cancelled = 0
        bar.onSeekEnd = { commits.add(it) }
        bar.onSeekCancel = { cancelled++ }
        fun touch(action: Int) {
            val event = MotionEvent.obtain(0L, 0L, action, 144f, 22f, 0)
            try { bar.onTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_CANCEL)
        touch(MotionEvent.ACTION_UP)
        assertEquals(1, cancelled)
        assertTrue(commits.isEmpty() && !bar.dragging)
        assertTrue(bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        assertEquals(listOf(60_000L, 30_000L), commits)
        bar.interactive = false
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        assertEquals(2, commits.size)
    }

    @Test fun liftingFingerSlowsSeekAndReleaseKeepsPreview() {
        val bar = FpSeekBar(context)
        bar.layoutAt(416, 48)
        bar.durationMs = 100_000
        var committed = -1L
        bar.onSeekEnd = { committed = it }
        fun touch(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(0L, 0L, action, x, y, 0)
            try { bar.onTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 208f, 24f)
        touch(MotionEvent.ACTION_MOVE, 368f, -60f)
        assertEquals(-1L, committed)
        touch(MotionEvent.ACTION_UP, 368f, 24f)
        assertEquals(60_000L, committed)
    }

    @Test fun longSourceLeavesActionsReachable() {
        val top = PageTopBar(context, "Long browse page title", false)
        top.setSource("A very long source name ".repeat(4)) {}
        top.addAction(FpIcons.search, "Search") {}
        val last = top.addAction(FpIcons.settings, "Settings") {}
        top.layoutAt(320, 72)
        val container = last.parent as ViewGroup
        assertTrue(last.width >= 44 && container.left + last.right <= top.width)
    }

    @Test fun primaryActionHasContrastAndIconKeepsItsTransparentHitArea() {
        val icon = FpIconButton(context, FpIcons.search)
        val action = FpButton(context, "Play", iconCode = FpIcons.play_arrow)
        assertTrue(icon.background == null && icon.icon.background == null)
        assertTrue(action.background != null && action.minimumHeight >= 48)
        for (code in listOf(FpIcons.search, FpIcons.volume_up, FpIcons.favorite_border, FpIcons.bookmark,
            FpIcons.comment, FpIcons.download, FpIcons.star_border, FpIcons.bookmark_border, FpIcons.cast, FpIcons.notifications_active,
            FpIcons.skip_previous, FpIcons.skip_next, FpIcons.play_arrow, FpIcons.pause, FpIcons.list)) {
            icon.setIcon(code)
            icon.layoutAt(48, 48)
            assertEquals(code, icon.icon.text.toString())
            assertSame(FpIconView.iconTypeface(context), icon.icon.typeface)
            assertTrue(icon.icon.width > 0 && icon.icon.height > 0 && icon.icon.currentTextColor != 0)
        }
    }
}
