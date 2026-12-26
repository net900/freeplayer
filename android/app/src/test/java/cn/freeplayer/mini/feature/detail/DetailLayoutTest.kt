package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.storage.LibraryEntry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class DetailLayoutTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun View.measureAt(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, width, measuredHeight)
    }
    private fun ViewGroup.boundsOf(view: View) = Rect(0, 0, view.width, view.height).also {
        offsetDescendantRectToMyCoords(view, it)
    }
    private fun episodes(count: Int) = (1..count).map { Episode("source-$it", it, "", 0, null) }
    private fun EpisodePages.control(label: String) = descendants.filterIsInstance<TextView>().first { it.text.toString() == label }

    @Test fun toolbarIsOutsideScrollAndProgrammeSectionsFollowReadingOrder() {
        val root = LayoutInflater.from(context).inflate(R.layout.activity_detail_programme, null)
        val body = root.findViewById<LinearLayout>(R.id.detail_programme)
        val toolbar = root.findViewById<View>(R.id.detail_toolbar)
        val scroll = root.findViewById<ScrollView>(R.id.detail_scroll)
        assertEquals(root, toolbar.parent)
        assertEquals(scroll, body.parent)
        assertEquals(listOf(R.id.detail_title_slot, R.id.detail_actions_slot, R.id.detail_episode_slot,
            R.id.detail_synopsis_slot, R.id.detail_shelf_slot), (0 until body.childCount).map { body.getChildAt(it).id })
    }

    @Test fun phoneStacksFullWidthTitleAndResumeBelowTheCoverStage() {
        val film = Item.minimal("film", "When the winter sun comes back over the mountains",
            "android.resource://android/${android.R.drawable.ic_media_play}")
        val history = LibraryEntry("source", film.id, film.title, "", "e14", 14, 91000, 180000)
        var played = false
        val titleSpread = TitleSpread(context, false) { played = true }
        titleSpread.bind(film, null, "", "", "")
        titleSpread.playback(true, history)
        titleSpread.measureAt(320)
        val stageH = 60 + 97 * 3 / 2 + 24
        val art = titleSpread.boundsOf(titleSpread.poster)
        val title = titleSpread.boundsOf(titleSpread.title)
        val play = titleSpread.boundsOf(titleSpread.playButton)
        val bounds = "art=$art title=$title play=$play"
        assertEquals(View.VISIBLE, titleSpread.poster.visibility)
        assertEquals(View.VISIBLE, titleSpread.ambient.visibility)
        assertEquals(View.GONE, titleSpread.backdrop.visibility)
        assertTrue(bounds, art.height() == art.width() * 3 / 2)
        assertTrue(bounds, art.top >= 60 && art.bottom <= stageH - 20)
        assertEquals((320 - art.width()) / 2, art.left)
        assertTrue(bounds, title.top >= stageH)
        assertEquals(16, title.left)
        assertEquals(304, title.right)
        assertEquals(16, play.left)
        assertEquals(304, play.right)
        assertTrue(bounds, title.bottom < play.top && play.height() >= 48)
        assertTrue(bounds, play.bottom <= titleSpread.height)
        assertTrue(titleSpread.playButton.contentDescription.toString().contains("01:31"))
        assertTrue(titleSpread.playButton.isFocusable && titleSpread.playButton.performClick() && played)
        titleSpread.playback(false, history)
        assertEquals(View.GONE, titleSpread.playButton.visibility)
    }

    @Test fun landscapeCoverPhoneUsesFullBleedStageAndFullWidthTitle() {
        val film = Item.minimal("film", "When the winter sun comes back over the mountains and the city wakes up again",
            "android.resource://android/${android.R.drawable.ic_media_play}")
        val spread = TitleSpread(context, false) {}
        spread.landscapeCover = true
        spread.bind(film, null, "", "", "")
        spread.playback(true, null)
        spread.measureAt(320)
        val art = spread.boundsOf(spread.backdrop)
        val title = spread.boundsOf(spread.title)
        val play = spread.boundsOf(spread.playButton)
        assertEquals(View.VISIBLE, spread.backdrop.visibility)
        assertEquals(View.GONE, spread.poster.visibility)
        assertEquals(View.GONE, spread.ambient.visibility)
        assertEquals(Rect(0, 0, 320, 180), art)
        assertEquals(16, title.left)
        assertEquals(304, title.right)
        assertTrue(title.top >= art.bottom)
        assertTrue(title.bottom < play.top)
        assertEquals(16, play.left)
        assertEquals(304, play.right)
        assertTrue(spread.title.layout.lineCount <= 2)
        assertEquals(film.title.length, spread.title.layout.getLineEnd(spread.title.layout.lineCount - 1))
    }

    @Test fun wideProgrammeKeepsPosterAdjacentToTheTitleAndResume() {
        val film = Item.minimal("film", "When the winter sun comes back over the mountains",
            "android.resource://android/${android.R.drawable.ic_media_play}")
        val history = LibraryEntry("source", film.id, film.title, "", "e14", 14, 91000, 180000)
        for (width in listOf(600, 960)) {
            var played = false
            val titleSpread = TitleSpread(context, width == 960) { played = true }
            titleSpread.bind(film, null, "", "", "")
            titleSpread.playback(true, history)
            titleSpread.measureAt(width)
            val art = titleSpread.boundsOf(titleSpread.poster)
            val title = titleSpread.boundsOf(titleSpread.title)
            val play = titleSpread.boundsOf(titleSpread.playButton)
            val bounds = "screen=$width art=$art title=$title play=$play"
            assertTrue(bounds, art.height() in 100..260 && art.height() == art.width() * 3 / 2)
            assertTrue(bounds, title.right < art.left && title.bottom < play.top)
            assertTrue(bounds, art.top < title.bottom && art.bottom > play.top)
            assertEquals(title.left, play.left)
            assertTrue(bounds, play.right <= title.right && play.height() >= 48)
            assertTrue(titleSpread.playButton.contentDescription.toString().contains("01:31"))
            assertTrue(titleSpread.playButton.isFocusable && titleSpread.playButton.performClick() && played)
            titleSpread.playback(false, history)
            assertEquals(View.GONE, titleSpread.playButton.visibility)
        }
    }

    @Test fun openingUsesSideBySideOnlyWithRoomAndAVisibleProgramme() {
        val title = TitleSpread(context, false) {}
        title.bind(Item.minimal("film", "Film", ""), null, "", "", "")
        title.playback(true, null)
        val slot = LinearLayout(context)
        val pages = EpisodePages(context, false) {}
        pages.bind(episodes(80), "source-7")
        slot.addView(pages, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val opening = ProgrammeOpening(context, false, title, slot)
        opening.measureAt(320)
        assertTrue(slot.top >= title.bottom && slot.width == 320)
        opening.measureAt(960)
        assertTrue(title.right <= slot.left && title.bottom > slot.top)
        assertTrue(pages.findViewWithTag<View>("source-7").isSelected)
        slot.visibility = View.GONE
        opening.measureAt(960)
        assertEquals(960, title.width)
        assertEquals(title.height, opening.height)
    }

    @Test fun narrowLargeTypeMovesTheWholeResumeActionBelowThePoster() {
        val large = context.createConfigurationContext(Configuration(context.resources.configuration).apply { fontScale = 1.35f })
        val spread = TitleSpread(large, false) {}
        spread.bind(Item.minimal("film", "Film", "poster.jpg"), null, "", "", "")
        spread.playback(true, LibraryEntry("source", "film", "Film", "", "source-124", 124, 91000, 180000))
        spread.measureAt(320)
        assertTrue(spread.playButton.top > spread.poster.bottom)
        assertTrue(spread.playButton.top > spread.title.bottom)
        assertEquals(288, spread.playButton.width)
        assertTrue(spread.playButton.bottom <= spread.height)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch")
    fun tvRemoteEntersTheWatchingCellWithoutLaunchingIt() {
        var opened = false
        val title = TitleSpread(context, true) { opened = true }
        title.bind(Item.minimal("film", "Film", ""), null, "", "", "")
        title.playback(true, null)
        val pages = EpisodePages(context, true) { opened = true }
        pages.bind(episodes(80), "source-23")
        val slot = LinearLayout(context)
        slot.addView(pages, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val opening = ProgrammeOpening(context, true, title, slot)
        org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).use { controller ->
            controller.setup().get().setContentView(opening)
            opening.measureAt(960)
            assertTrue(title.playButton.requestFocusFromTouch())
            val current = checkNotNull(pages.findViewWithTag<View>("source-23"))
            assertEquals(current, title.playButton.focusSearch(View.FOCUS_RIGHT))
            assertFalse(opened)
        }
    }

    @Test fun missingArtAndMetadataDoNotReserveSpaceOrInventResumeState() {
        val spread = TitleSpread(context, false) {}
        val film = Item.from(Item.minimal("film", "Film", "null").toJson().put("updated_at", "2026-12-17"))
        spread.bind(film, null, "", "", "")
        spread.playback(true, null)
        spread.measureAt(320)
        assertEquals(View.GONE, spread.poster.visibility)
        assertEquals(View.GONE, spread.backdrop.visibility)
        assertEquals(View.GONE, spread.ambient.visibility)
        assertEquals(View.GONE, spread.facts.visibility)
        assertEquals(16, spread.boundsOf(spread.title).left)
        assertEquals(8, spread.boundsOf(spread.title).top)
        assertEquals(context.getString(R.string.action_play), spread.playButton.contentDescription)
    }

    @Test fun independentStillFillsTheStageBehindBottomStartTitleAndAction() {
        val film = Item.minimal("film", "A night at the cinema", "poster.jpg")
        val independent = Item.from(film.toJson().put("tags", JSONArray().put("悬疑")).put("extra",
            JSONObject().put("backdrop", "still.jpg").put("year", "2024").put("area", "中国").put("score", "8.3")))
        for ((width, inset) in listOf(320 to 16, 600 to 32, 960 to 48)) {
            val spread = TitleSpread(context, width == 960) {}
            spread.bind(independent, null, "", "", "")
            spread.playback(true, null)
            spread.measureAt(width)
            val art = spread.boundsOf(spread.backdrop)
            val title = spread.boundsOf(spread.title)
            val play = spread.boundsOf(spread.playButton)
            assertEquals(View.GONE, spread.poster.visibility)
            assertEquals(ImageView.ScaleType.CENTER_CROP, spread.backdrop.scaleType)
            assertEquals(inset, title.left)
            assertEquals(inset, play.left)
            assertEquals(spread, spread.title.parent) // Keeps the scrolling toolbar threshold in stage coordinates.
            if (width == 320) {
                // Phone: the still is a full-bleed stage and the copy reads below it at full width.
                assertEquals(Rect(0, 0, width, 180), art)
                assertTrue(title.top >= art.bottom && title.bottom < play.top)
                assertEquals(304, title.right)
                assertEquals(304, play.right)
                assertFalse(art.contains(title))
            } else {
                assertEquals(Rect(0, 0, width, spread.height), art)
                assertTrue(art.contains(title) && art.contains(play) && title.top > 0 && title.bottom < play.top)
                assertTrue(play.bottom in (art.height() * 3 / 4) until art.bottom)
            }
            for (field in listOf("2024", "中国", "8.3", "悬疑")) assertTrue(field in spread.facts.text)
        }
    }

    @Test fun backdropReusingAnyKnownPosterStaysInThePortraitComposition() {
        val spread = TitleSpread(context, false) {}
        val film = Item.minimal("film", "A night at the cinema", "poster.jpg")
        val repeated = Item.from(film.toJson().put("extra", JSONObject().put("backdrop", "route-cover.jpg")))
        spread.bind(repeated, null, "", "route-cover.jpg", "")
        spread.measureAt(320)
        assertEquals(View.GONE, spread.backdrop.visibility)
        assertEquals(View.VISIBLE, spread.poster.visibility)
        assertEquals(View.VISIBLE, spread.ambient.visibility)
        val poster = spread.boundsOf(spread.poster)
        val title = spread.boundsOf(spread.title)
        assertTrue(title.top >= poster.bottom)
        assertEquals(16, title.left)
        assertEquals(304, title.right)
    }

    @Test fun narrowProgrammeAllowsLongTitlesAndLargeTextWithoutClippingControls() {
        val large = context.createConfigurationContext(Configuration(context.resources.configuration).apply { fontScale = 2f })
        val film = Item.minimal("film", "When the winter sun comes back over the mountains and the city wakes up again", "poster.jpg")
        val spread = TitleSpread(large, false) {}
        val still = Item.from(film.toJson().put("extra", JSONObject().put("backdrop", "still.jpg")))
        spread.playback(true, LibraryEntry("source", film.id, film.title, "", "source-34", 34, 91000, 180000))
        for (item in listOf(film, still)) {
            spread.bind(item, null, "", "", "")
            spread.measureAt(320)
            val title = spread.boundsOf(spread.title)
            val play = spread.boundsOf(spread.playButton)
            assertEquals(Int.MAX_VALUE, spread.title.maxLines)
            assertEquals(film.title.length, spread.title.layout.getLineEnd(spread.title.lineCount - 1))
            assertTrue((0 until spread.title.lineCount).all { spread.title.layout.getEllipsisCount(it) == 0 })
            assertTrue(title.bottom < play.top && play.left >= 16 && play.right <= 304 && play.height() >= 48)
            assertTrue(play.bottom <= spread.height)
            if (item === still) assertTrue(title.top >= spread.boundsOf(spread.backdrop).bottom)
        }

        val page = EpisodePages(large, false) {}
        page.bind(episodes(80), "source-34")
        page.measureAt(288)
        val current = page.findViewWithTag<TextView>("source-34")
        assertTrue(current.isSelected && current.width >= 48 && current.height >= 48)
        assertTrue(page.boundsOf(page.currentEntry).bottom < page.boundsOf(current).top)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi-notouch")
    fun tvRangeMovesToCurrentInFirstRowButDoesNotSkipFirstRowOtherwise() {
        var opened = ""
        val tv = EpisodePages(context, true) { opened = it.id }
        tv.bind(episodes(80), "source-25")
        tv.measureAt(864)
        val current = tv.findViewWithTag<TextView>("source-25")
        val range = tv.control("21–40")
        assertTrue(current.isSelected && current.height >= 54)
        assertEquals(context.getString(R.string.detail_last_watched_status), ViewCompat.getStateDescription(current))
        assertEquals(current, tv.focusSearch(range, View.FOCUS_DOWN))
        assertEquals(range, tv.focusSearch(current, View.FOCUS_UP))
        assertTrue(current.performClick())
        assertEquals("source-25", opened)

        tv.bind(episodes(80), "source-36")
        tv.measureAt(864)
        assertEquals(tv.findViewWithTag<View>("source-21"), tv.focusSearch(tv.control("21–40"), View.FOCUS_DOWN))
    }

    @Test fun phoneActionChipsWrapByNaturalWidthWithoutClipping() {
        data class Case(val width: Int, val fontScale: Float)
        for (case in listOf(Case(320, 1f), Case(320, 1.4f), Case(280, 1f))) {
            val ctx = if (case.fontScale == 1f) context else context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { fontScale = case.fontScale },
            )
            val grid = DetailActionGrid(ctx).apply { setPadding(4, 4, 4, 4) }
            val labels = listOf("OK", "Longer action label", "A", "Another action", "Download", "Share", "Save")
            val naturalWidths = listOf(80, 150, 60, 130, 96, 70, 60)
            val actions = labels.mapIndexed { index, label ->
                TextView(ctx).apply {
                    text = label
                    minimumHeight = 46
                    minimumWidth = naturalWidths[index]
                    gravity = Gravity.CENTER
                }
            }
            actions.forEach { grid.addAction(it) }
            grid.measureAt(case.width)
            val label = "case=$case"
            assertTrue(label, actions.all { it.width > 0 && it.height >= 46 })
            assertTrue(label, actions.all { it.left >= 4 && it.right <= case.width - 4 && it.bottom <= grid.height })
            assertTrue("$label should wrap seven varied chips: " + actions.joinToString { "${it.text}:w=${it.width},l=${it.left},t=${it.top}" },
                actions.any { it.top > actions.first().top })
            for (index in 0 until actions.size - 1) {
                if (actions[index].top == actions[index + 1].top) {
                    assertTrue("$label overlap at $index", actions[index].right <= actions[index + 1].left)
                }
            }
            assertTrue("$label chips should keep natural widths", actions.map { it.width }.distinct().size > 1)
        }
    }

    @Test fun wideActionGridKeepsEqualColumns() {
        val grid = DetailActionGrid(context).apply { setPadding(4, 4, 4, 4) }
        val actions = (0 until 7).map { index ->
            TextView(context).apply {
                text = "Action $index"
                minimumHeight = 78
                gravity = Gravity.CENTER
            }
        }
        actions.forEach { grid.addAction(it) }
        grid.measureAt(620)
        assertTrue(actions.all { it.width > 0 && it.height >= 78 })
        assertTrue(actions.all { it.left >= 0 && it.right <= 620 && it.bottom <= grid.height })
        val firstRow = actions.take(6)
        assertTrue(firstRow.maxOf { it.width } - firstRow.minOf { it.width } <= 6)
        assertTrue(actions[6].top > firstRow[0].bottom)
    }

    @Test fun actionGridFollowsRtlReadingOrder() {
        val grid = DetailActionGrid(context)
        val actions = (0 until 4).map { TextView(context).apply { text = "Action $it"; minimumHeight = 60 } }
        actions.forEach { grid.addAction(it) }
        grid.layoutDirection = View.LAYOUT_DIRECTION_RTL
        grid.measureAt(320)
        assertTrue(actions[0].left > actions[1].left)
        assertTrue(actions[3].left < actions[0].left)
    }

    @Test fun reAddingAnActionDoesNotDuplicateIt() {
        val grid = DetailActionGrid(context)
        val action = TextView(context).apply { text = "Once" }
        grid.addAction(action)
        grid.addAction(action, 0)
        assertEquals(1, grid.actionCount)
        assertEquals(action, grid.firstAction())
        grid.removeAction(action)
        assertEquals(0, grid.actionCount)
    }

    @Test fun browsingOtherRangesKeepsLastWatchedVisibleAndJumpNeverStartsPlayback() {
        var opened = ""
        val pages = EpisodePages(context, false) { opened = it.id }
        val series = episodes(125)
        pages.bind(series, "source-74")
        pages.measureAt(288)
        assertTrue(pages.control("74").isSelected && pages.control("71–80").isSelected)
        assertTrue(pages.control("11–20").performClick())
        assertFalse(pages.descendants.filterIsInstance<TextView>().any { it.text == "74" })
        assertTrue("74" in pages.currentEntry.text && pages.currentEntry.isFocusable)
        assertTrue(pages.currentEntry.performClick())
        assertEquals("", opened)
        assertFalse(pages.currentEntry.isClickable)
        assertTrue(pages.control("74").isSelected)
        assertTrue(pages.control("74").performClick())
        assertEquals("source-74", opened)

        pages.bind(series.reversed(), "source-74")
        pages.measureAt(288)
        assertTrue(pages.control("74").isSelected)
        assertTrue(pages.control("75–66").isSelected)
    }

    @Test fun currentOutsideLoadedPagesIsInformationalUntilItsRealIdIsAvailable() {
        val pages = EpisodePages(context, false) {}
        pages.bind(episodes(20), "source-53", 53)
        pages.measureAt(288)
        assertTrue("53" in pages.currentEntry.text)
        assertFalse(pages.currentEntry.isClickable)
        assertFalse(pages.descendants.filterIsInstance<TextView>().any { it.tag != null && it.isSelected })
        pages.bind(episodes(60), "source-53", 53)
        assertTrue(pages.currentEntry.isClickable)
        assertTrue(pages.currentEntry.performClick())
        assertTrue(pages.findViewWithTag<View>("source-53").isSelected)
    }

    @Test fun playbackProgressFollowsTheRealEpisodeAcrossRangeAndSortChanges() {
        val pages = EpisodePages(context, false) {}
        val series = episodes(80)
        pages.bind(series, "source-24", 24, .42f)
        pages.measureAt(288)
        assertEquals(4200, pages.control("24").foreground.level)
        pages.bind(series.reversed(), "source-24", 24, .67f)
        pages.measureAt(288)
        assertEquals(6700, pages.control("24").foreground.level)
        assertTrue(pages.control("23").foreground == null)
    }

    @Test fun validEpisodesDropBlankAndDuplicateIdsInWireOrder() {
        val list = listOf(
            Episode("", 1, "blank", 0, null),
            Episode("a", 2, "first", 0, null),
            Episode("a", 3, "duplicate", 0, null),
            Episode("b", 4, "second", 0, null),
        )
        val valid = validEpisodeList(list)
        assertEquals(listOf("a", "b"), valid.map { it.id })
        assertEquals(2, valid.first().index)
    }

    @Test fun episodeCursorCycleStopsWithoutDroppingAdvancedCursor() {
        val visited = mutableSetOf("A")
        assertEquals("B", advanceEpisodeCursor("A", " B ", visited))
        assertEquals("C", advanceEpisodeCursor("B", "C", visited))
        assertEquals("", advanceEpisodeCursor("C", "A", visited))
        assertEquals("", advanceEpisodeCursor("C", "C", visited))
        assertEquals("", advanceEpisodeCursor("C", "  ", visited))
    }
}
