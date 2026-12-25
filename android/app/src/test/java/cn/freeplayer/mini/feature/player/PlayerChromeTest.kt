package cn.freeplayer.mini.feature.player

import android.content.Intent
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.descendants
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.TvMode
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.DecryptionSpec
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.Stream
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.widget.EpisodeAdapter
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSeekBar
import cn.freeplayer.mini.core.ui.widget.FpSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class PlayerChromeTest {
    private val title = "A very long series title ".repeat(8)

    private fun withPlayer(test: PlayerActivity.(ViewGroup) -> Unit) {
        val intent = Intent(ApplicationProvider.getApplicationContext<MiniApp>(), PlayerActivity::class.java)
            .putExtra(Router.EXTRA_TITLE, title)
            .putExtra(Router.EXTRA_DOWNLOAD_ID, "missing-offline-test-item")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
            activity.test(root)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun ViewGroup.icon(id: Int) = descendants.filterIsInstance<FpIconView>()
        .single { it.contentDescription == resources.getString(id) }

    private fun ViewGroup.bounds(view: View) = Rect(0, 0, view.width, view.height).also {
        offsetDescendantRectToMyCoords(view, it)
    }

    private fun View.layoutAt(width: Int, height: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    private fun View.touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try { assertTrue(dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    @Test fun aspectModesApplyZoomAndStretchRegardlessOfOrientation() {
        assertEquals(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM, playerAspectResizeMode("zoom"))
        assertEquals(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL, playerAspectResizeMode("fill"))
        assertEquals(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT, playerAspectResizeMode("fit"))
        assertEquals(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT, playerAspectResizeMode(""))
    }

    @Test fun phoneBackAlwaysLeavesVisiblePlaybackWithoutWaitingForMedia() = withPlayer {
        onBackPressedDispatcher.onBackPressed()
        assertTrue(isFinishing)
    }

    @Test fun oneTransportLineAndCenteredEdgeActionsSurviveRotationAndLock() = withPlayer { root ->
        val seek = root.descendants.filterIsInstance<FpSeekBar>().single()
        val bottom = seek.parent as LinearLayout
        val time = bottom.descendants.filterIsInstance<TextView>().single { it !is FpIconView }
        val heading = root.descendants.filterIsInstance<TextView>().first { it.text.toString() == this@PlayerChromeTest.title }
        val more = root.icon(R.string.action_more)
        val lock = root.icon(R.string.player_lock)
        val unlock = root.icon(R.string.player_unlock)
        val previous = root.icon(R.string.player_previous)
        val play = root.icon(R.string.action_play)
        val next = root.icon(R.string.player_next)
        val episodes = root.icon(R.string.player_episodes)
        val fullscreen = root.icon(R.string.player_fullscreen)
        assertTrue(root.descendants.none { it.contentDescription == getString(R.string.cast_action) })
        assertEquals(View.GONE, episodes.visibility)
        assertEquals(LinearLayout.HORIZONTAL, bottom.orientation)
        assertEquals(4, bottom.childCount) // transport, seek, time and fullscreen; no second row or hint
        // Force the densest state without fetching any media.
        (play.parent as View).visibility = View.VISIBLE
        listOf(previous, next, episodes).forEach { it.visibility = View.VISIBLE }
        val quality = root.descendants.filterIsInstance<TextView>().single { it.text == getString(R.string.player_quality) }
        ReflectionHelpers.setField(this, "qualityAvailable", true)
        for ((width, height) in listOf(320 to 640, 720 to 320, 320 to 640)) {
            val landscape = width > height
            val left = if (landscape) 38 else 0
            val right = if (landscape) 54 else 0
            root.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(left, 0, right, 12)).build())
            root.layoutAt(width, height)
            assertTrue(heading.width > 0 && root.bounds(heading).right <= root.bounds(more).left)
            assertTrue(quality.isShown && root.bounds(heading).right <= root.bounds(quality).left)
            assertEquals(landscape, time.text.contains('/'))
            assertEquals(1, time.maxLines)
            assertTrue(seek.width >= 60)
            assertEquals(getString(if (landscape) R.string.player_exit_fullscreen else R.string.player_fullscreen), fullscreen.contentDescription)
            val targets = listOf(previous, play, next, seek, time, fullscreen).map { root.bounds(it) }
            assertTrue(targets.zipWithNext().all { (a, b) -> a.right <= b.left })
            for (r in targets) {
                assertEquals(targets.first().centerY(), r.centerY())
                assertTrue("$width x $height: $r", r.width() >= 48 && r.height() >= 48 && r.left >= left && r.right <= width - right)
                assertTrue(r.bottom <= height - 12)
            }
            for (side in listOf(lock, episodes)) {
                assertEquals(height / 2, root.bounds(side).centerY())
                assertTrue(side.background == null && side.currentTextColor == Color.WHITE)
            }
            assertTrue(root.bounds(lock).left >= left && root.bounds(lock).right < width / 2)
            assertTrue(root.bounds(episodes).right <= width - right && root.bounds(episodes).left > width / 2)
            val position = root.bounds(lock)
            assertTrue(lock.performClick())
            root.layoutAt(width, height)
            assertTrue(!bottom.isShown && !more.isShown && !episodes.isShown && !lock.isShown)
            assertTrue(unlock.isShown)
            assertEquals(position, root.bounds(unlock))
            assertTrue(unlock.performClick())
            assertTrue(bottom.isShown && lock.isShown && episodes.isShown && !unlock.isShown)
        }
    }

    @Test fun draggingCommitsOnceAndLockedTouchesCannotMoveThePlayhead() = withPlayer { root ->
        val seek = root.descendants.filterIsInstance<FpSeekBar>().single()
        val time = (seek.parent as ViewGroup).descendants.filterIsInstance<TextView>().single { it !is FpIconView }
        seek.durationMs = 600_000L
        root.layoutAt(320, 640)
        val bounds = root.bounds(seek)
        val y = bounds.exactCenterY()
        root.touch(MotionEvent.ACTION_DOWN, bounds.left + 1f, y)
        root.touch(MotionEvent.ACTION_MOVE, bounds.exactCenterX(), y)
        assertTrue(seek.dragging)
        assertEquals(0L, seek.positionMs)
        root.touch(MotionEvent.ACTION_UP, bounds.exactCenterX(), y)
        assertFalse(seek.dragging)
        assertEquals(300_000L, seek.positionMs)
        assertTrue(time.performClick())
        assertTrue(time.contentDescription.toString().contains(getString(R.string.player_remaining, "05:00")))
        root.icon(R.string.player_lock).performClick()
        root.touch(MotionEvent.ACTION_DOWN, bounds.right - 1f, y)
        root.touch(MotionEvent.ACTION_UP, bounds.right - 1f, y)
        assertEquals(300_000L, seek.positionMs)
        onBackPressedDispatcher.onBackPressed()
        assertTrue(!isFinishing && seek.isShown)
        onBackPressedDispatcher.onBackPressed()
        assertTrue(isFinishing)
    }

    @Test fun activeScrubBlocksAutoHideAndKeepsChromeMounted() = withPlayer { root ->
        val seek = root.descendants.filterIsInstance<FpSeekBar>().single()
        val bottom = seek.parent as LinearLayout
        seek.durationMs = 600_000L
        root.layoutAt(320, 640)
        val bounds = root.bounds(seek)
        val y = bounds.exactCenterY()
        root.touch(MotionEvent.ACTION_DOWN, bounds.left + 1f, y)
        root.touch(MotionEvent.ACTION_MOVE, bounds.exactCenterX(), y)
        assertTrue(seek.dragging)
        // A pending auto-hide firing mid-drag must leave bottom chrome visible.
        ReflectionHelpers.callInstanceMethod<Unit>(this, "hideControls")
        assertTrue(bottom.isShown)
        root.layoutAt(320, 640)
        assertTrue(bottom.isShown)
        root.touch(MotionEvent.ACTION_UP, bounds.exactCenterX(), y)
        assertFalse(seek.dragging)
        assertTrue(bottom.isShown)
    }

    @Test fun cleanScreenStopsEdgeHitTestingBeforeTheFadeCompletes() = withPlayer { root ->
        root.layoutAt(320, 640)
        val lock = root.icon(R.string.player_lock)
        val target = root.bounds(lock)
        val chrome = lock.parent as ViewGroup
        ReflectionHelpers.callInstanceMethod<Unit>(this, "hideControls")
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, chrome.importantForAccessibility)
        root.touch(MotionEvent.ACTION_DOWN, target.exactCenterX(), target.exactCenterY())
        root.touch(MotionEvent.ACTION_UP, target.exactCenterX(), target.exactCenterY())
        assertFalse(root.icon(R.string.player_unlock).isShown)
        val center = KeyEvent.KEYCODE_DPAD_CENTER
        assertTrue(onKeyDown(center, KeyEvent(KeyEvent.ACTION_DOWN, center)))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, chrome.importantForAccessibility)
        assertTrue(lock.isShown)
    }

    @Test fun offlineMoreAndSpeedUseSheetsAndExposeOnlyApplicableChoices() = withPlayer { root ->
        assertTrue(root.icon(R.string.action_more).performClick())
        val more = ShadowDialog.getLatestDialog() as FpSheet
        try {
            val labels = more.content.descendants.filterIsInstance<TextView>().toList()
            for (id in listOf(R.string.player_episodes, R.string.player_quality, R.string.player_auto_next,
                R.string.cast_action, R.string.danmaku_settings, R.string.together_title, R.string.download_this_episode)) {
                assertTrue(labels.none { it.text.startsWith(getString(id)) })
            }
            val speed = labels.single { it.text.startsWith(getString(R.string.player_speed)) }
            assertTrue((speed.parent as View).performClick())
            val choices = ShadowDialog.getLatestDialog() as FpSheet
            try {
                assertTrue(choices !== more)
                choices.content.layoutAt(296, 360)
                val slider = choices.content.descendants.filterIsInstance<SeekBar>().single()
                assertEquals(10, slider.max)
                assertEquals("1×", ViewCompat.getStateDescription(slider))
                assertTrue(slider.width >= 200 && slider.height >= 48)
                val xStart = slider.paddingLeft.toFloat()
                val xEnd = (slider.width - slider.paddingRight).toFloat()
                val y = slider.height / 2f
                slider.touch(MotionEvent.ACTION_DOWN, xStart, y)
                slider.touch(MotionEvent.ACTION_MOVE, xEnd, y)
                assertEquals(5f, ReflectionHelpers.getField<Float>(this, "speed"), 0f)
                assertEquals("5×", ViewCompat.getStateDescription(slider))
                assertTrue(choices.isShowing)
                slider.touch(MotionEvent.ACTION_UP, xEnd, y)
            } finally { choices.dismiss() }
        } finally { more.dismiss() }
    }

    @Test fun authorizedSameResolutionLinesShowQualityEvenWithoutSourceCapability() = withPlayer { root ->
        val a = Stream("a", "720p", 720, 1280, 0, "", "", "https://example.invalid/a", "", null)
        val b = Stream("b", "720p", 720, 1280, 0, "", "", "https://example.invalid/b", "", null)
        fun useLines(vararg lines: Stream) {
            ReflectionHelpers.setField(this, "plan", MediaPlan("item", "episode", lines.toList(),
                DecryptionSpec.NONE, "", "", false, 0L, null))
            ReflectionHelpers.callInstanceMethod<Unit>(this, "updateUi")
        }
        ReflectionHelpers.setField(this, "offlineMode", false)
        ReflectionHelpers.setField(this, "stream", a)
        val quality = root.descendants.filterIsInstance<TextView>().single { it.text == getString(R.string.player_quality) }
        useLines(a, a)
        root.layoutAt(320, 640)
        assertFalse(quality.isShown)
        useLines(a, b)
        root.layoutAt(320, 640)
        assertTrue(quality.isShown)
        root.layoutAt(220, 640)
        assertFalse(quality.isShown)

        fun FpSheet.labelView(id: Int) = content.descendants.filterIsInstance<TextView>().single { it.text == getString(id) }
        assertTrue(root.icon(R.string.action_more).performClick())
        val main = ShadowDialog.getLatestDialog() as FpSheet
        val moreQuality = main.labelView(R.string.player_quality).parent as View
        assertTrue(moreQuality.isFocusable && moreQuality.isClickable)
        assertTrue(main.content.descendants.filterIsInstance<TextView>().none { it.text == getString(R.string.cast_action) })
        assertTrue((main.labelView(R.string.prism_connect).parent as View).performClick())
        val connections = ShadowDialog.getLatestDialog() as FpSheet
        try {
            assertFalse(main.isShowing)
            assertTrue((connections.labelView(R.string.cast_action).parent as View).isFocusable)
            assertTrue((connections.labelView(R.string.together_title).parent as View).isFocusable)
            assertTrue((connections.labelView(R.string.player_menu_back).parent as View).performClick())
            val returned = ShadowDialog.getLatestDialog() as FpSheet
            try { assertTrue((returned.labelView(R.string.player_quality).parent as View).isClickable) }
            finally { returned.dismiss() }
        } finally { connections.dismiss(); main.dismiss() }
    }

    @Test fun episodeCapabilityAndCurrentSelectionFollowTheActualSheetWidth() = withPlayer { root ->
        val source = object : SourceAdapter {
            override val record = SourceRecord("local-test", "Test", SourceKind.LOCAL_JS)
            override val manifest = null
            override var capabilities = emptySet<String>()
            override val account = AccountUser.GUEST
            override val uiManifest = UIManifest.EMPTY
            override suspend fun init() = Result.success(Unit)
        }
        ReflectionHelpers.setField(this, "source", source)
        ReflectionHelpers.setField(this, "offlineMode", false)
        ReflectionHelpers.setField(this, "episodeId", "87")
        val items = ReflectionHelpers.getField<MutableList<Episode>>(this, "episodes")
        items.addAll((1..120).map { Episode(it.toString(), it, "", 0, null) })
        ReflectionHelpers.getField<EpisodeAdapter>(this, "episodeAdapter").submitList(items.toList())
        val episodes = root.icon(R.string.player_episodes)
        ReflectionHelpers.callInstanceMethod<Unit>(this, "updateUi")
        assertEquals(View.GONE, episodes.visibility)
        source.capabilities = setOf(Cap.EPISODES, Cap.DANMAKU)
        ReflectionHelpers.callInstanceMethod<Unit>(this, "updateUi")
        assertEquals(View.VISIBLE, episodes.visibility)
        assertTrue(root.icon(R.string.action_more).performClick())
        val more = ShadowDialog.getLatestDialog() as FpSheet
        try {
            val labels = more.content.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(getString(R.string.player_episodes) in labels)
            assertFalse(getString(R.string.danmaku_settings) in labels)
            assertFalse(getString(R.string.player_danmaku_send) in labels)
            val settings = more.content.descendants.filterIsInstance<TextView>().single {
                it.text == getString(R.string.player_menu_settings)
            }
            assertTrue((settings.parent as View).performClick())
            val submenu = ShadowDialog.getLatestDialog() as FpSheet
            try {
                assertFalse(more.isShowing)
                assertTrue(submenu.content.descendants.filterIsInstance<TextView>().any { it.text == getString(R.string.danmaku_settings) })
                assertTrue(submenu.content.descendants.filterIsInstance<TextView>().none { it.text == getString(R.string.player_episodes) })
            } finally { submenu.dismiss() }
        } finally { more.dismiss() }
        assertTrue(episodes.performClick())
        val sheet = ShadowDialog.getLatestDialog() as FpSheet
        try {
            val summary = sheet.content.descendants.filterIsInstance<TextView>().toList()
            assertTrue(summary.any { it.text == getString(R.string.player_sheet_current_episode) })
            assertTrue(summary.any { it.text == getString(R.string.player_episode_title, 87) })
            val grid = sheet.content.descendants.filterIsInstance<RecyclerView>().single()
            grid.layoutAt(264, 190)
            val layout = grid.layoutManager as GridLayoutManager
            assertEquals(3, layout.spanCount)
            val active = requireNotNull(layout.findViewByPosition(86))
            assertTrue(active.isSelected && active.isFocusable)
            assertEquals(getString(R.string.player_episode_title, 87), active.contentDescription)
            assertTrue(layout.findFirstVisibleItemPosition() > 0)
            grid.layoutAt(540, 240)
            assertTrue(layout.spanCount > 3)
        } finally { sheet.dismiss() }
    }

    @Test fun episodePickerAddsAndRemovesSeriesWithoutReplacingTheEpisodeGrid() = withPlayer {
        val sheet = FpSheet(this, getString(R.string.player_episodes))
        val episodeAdapter = EpisodeAdapter(true) {}
        episodeAdapter.submitList(listOf(Episode("current", 1, "", 0, null)))
        var seriesClicks = 0
        val setSeriesAvailable = PlayerOptionSheet(this, false).episodes(
            sheet, episodeAdapter, { "current" }, { "" }, {}, false, { seriesClicks++ }, {},
        )
        fun seriesLabels() = sheet.content.descendants.filterIsInstance<TextView>()
            .filter { it.text == getString(R.string.detail_seasons) }.toList()
        try {
            val grid = sheet.content.descendants.filterIsInstance<RecyclerView>().single()
            assertTrue(seriesLabels().isEmpty())
            setSeriesAvailable(true)
            setSeriesAvailable(true)
            val row = seriesLabels().single().parent as View
            assertTrue(row.isFocusable && row.performClick())
            assertEquals(1, seriesClicks)
            setSeriesAvailable(false)
            assertTrue(seriesLabels().isEmpty())
            assertSame(grid, sheet.content.descendants.filterIsInstance<RecyclerView>().single())
            assertTrue(sheet.isShowing)
        } finally { sheet.dismiss() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch", shadows = [TvMode::class])
    fun remoteSpeedStartsFocusedAndChangesOneStopWithoutClosing() = withPlayer {
        val stops = listOf("0.25×", "0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×", "3×", "4×")
        val picked = mutableListOf<Int>()
        val committed = mutableListOf<Int>()
        val sheet = PlayerOptionSheet(this, true).speed(getString(R.string.player_speed), stops, 6,
            onCommit = { committed.add(it) }) { picked.add(it) }
        try {
            sheet.window!!.decorView.layoutAt(680, 280)
            shadowOf(Looper.getMainLooper()).idle()
            val slider = sheet.content.descendants.filterIsInstance<SeekBar>().single()
            assertTrue(slider.isFocused)
            assertTrue(picked.isEmpty())
            assertEquals("2×", ViewCompat.getStateDescription(slider))
            assertTrue(slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            assertEquals("3×", ViewCompat.getStateDescription(slider))
            val target = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 8f) }
            val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
            assertTrue(slider.performAccessibilityAction(action, target))
            slider.performAccessibilityAction(action, target) // Setting the same stop must not apply it again.
            assertEquals("4×", ViewCompat.getStateDescription(slider))
            assertTrue(sheet.isShowing)
        } finally { sheet.dismiss() }
        assertEquals(listOf(7, 8), picked)
        assertEquals(picked, committed)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch", shadows = [TvMode::class])
    fun remoteQualityStartsAtCurrentResolutionAndNavigatesToAnotherChoice() = withPlayer {
        val streams = listOf(
            Stream("a", "高清", 720, 1280, 0, "H.264", "", "https://example.invalid/a", "", null),
            Stream("b", "1080P", 1080, 1920, 0, "HEVC", "", "https://example.invalid/b", "", null),
            Stream("c", "省流", 0, 0, 0, "", "", "https://example.invalid/c", "", null),
        )
        var picked = -1
        val options = PlayerOptionSheet(this, true)
        val sheet = options.rows(getString(R.string.player_quality), options.streamChoices(streams), 1) { picked = it }
        try {
            sheet.window!!.decorView.layoutAt(680, 340)
            shadowOf(Looper.getMainLooper()).idle()
            val rows = sheet.content.descendants.filter { it.isClickable }.toList()
            assertEquals(3, rows.size)
            val selected = rows.single { it.isSelected }
            assertSame(rows[1], selected)
            assertTrue(selected.isFocused)
            val labels = (selected as ViewGroup).descendants.filterIsInstance<TextView>()
                .filter { it !is FpIconView }.toList()
            assertEquals(listOf(getString(R.string.player_sheet_resolution, 1080), "HEVC"), labels.map { it.text.toString() })
            assertTrue(labels[0].textSize > labels[1].textSize)
            assertTrue(rows[2].contentDescription.toString().contains("省流"))
            assertSame(rows[0], selected.focusSearch(View.FOCUS_UP))
            assertTrue(rows[0].requestFocus())
            assertTrue(rows[0].isFocused && rows[1].isSelected)
            assertTrue(rows[0].performClick())
            assertEquals(0, picked)
            assertFalse(sheet.isShowing)
        } finally { sheet.dismiss() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch", shadows = [TvMode::class])
    fun remoteCanLeaveTimelineAndLockKeepsFocusOnUnlock() = withPlayer { root ->
        val seek = root.descendants.filterIsInstance<FpSeekBar>().single()
        val play = root.icon(R.string.action_play)
        val lock = root.icon(R.string.player_lock)
        val episodes = root.icon(R.string.player_episodes)
        (play.parent as View).visibility = View.VISIBLE
        episodes.visibility = View.VISIBLE
        seek.durationMs = 120_000L
        root.dispatchApplyWindowInsets(WindowInsets.Builder().build())
        root.layoutAt(960, 540)
        assertTrue(root.bounds(lock).left >= 48 && root.bounds(episodes).right <= 912)
        assertFalse(root.icon(R.string.player_exit_fullscreen).isShown)
        assertTrue(play.requestFocus())
        assertSame(lock, play.focusSearch(View.FOCUS_UP))
        assertTrue(seek.requestFocus())
        assertTrue(seek.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertEquals(10_000L, seek.positionMs)
        assertSame(episodes, seek.focusSearch(View.FOCUS_UP))
        lock.performClick()
        assertTrue(root.icon(R.string.player_unlock).isFocused)
        assertFalse(seek.isShown)
        onBackPressedDispatcher.onBackPressed()
        assertTrue(!isFinishing && seek.isShown)
    }
}
