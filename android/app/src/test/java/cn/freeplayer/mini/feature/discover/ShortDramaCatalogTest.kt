package cn.freeplayer.mini.feature.discover

import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.FilterOption
import cn.freeplayer.mini.core.model.HomeTab
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ShortDramaCatalogTest {
    private val category = CatalogRoute(Cap.CATEGORY)
    private val rank = CatalogRoute(Cap.RANK)

    @Test fun rankIsFirstAndBrowseAndAuthorizedChannelsRemainIndependent() {
        val ui = UIManifest(emptyList(), listOf(
            HomeTab("not-a-route", "频道一", "57", false, "not-used"),
            HomeTab("duplicate", "重复入口", "57", false, ""),
            HomeTab("period", "古装", "", false, "t7"),
            HomeTab("private", "仅会员", "81", true, ""),
        ), "home.feed", emptyMap(), true)
        val caps = setOf(Cap.CATEGORY, Cap.FEED, Cap.RANK)
        val tabs = catalogTabs(caps, ui, loggedIn = false)
        assertEquals(listOf(rank, category, CatalogRoute(Cap.FEED, "57"),
            CatalogRoute(Cap.CATEGORY, "t7")), tabs.map { it.route })
        assertEquals(listOf("频道一", "古装"), tabs.map { it.sourceTitle }.filter(String::isNotEmpty))
        assertTrue(catalogTabs(caps, ui, loggedIn = true).any { it.route == CatalogRoute(Cap.FEED, "81") })
        assertEquals(listOf(CatalogRoute(Cap.FEED, "57"), CatalogRoute(Cap.NEW)),
            catalogTabs(setOf(Cap.FEED, Cap.NEW), ui, loggedIn = false).map { it.route })
        assertTrue(catalogTabs(setOf(Cap.SEARCH), ui, loggedIn = true).isEmpty())
        val taken = UIManifest(emptyList(), listOf(HomeTab("locked", "登录后浏览", "", true, "")),
            "home.feed", emptyMap(), true)
        assertTrue(catalogTabs(setOf(Cap.FEED), taken, loggedIn = false).isEmpty())
    }

    @Test fun failedRankNeverSubstitutesBrowseAndCanBeRetriedOrLeft() = runTest {
        var shouldFail = true
        val source = TestSource { call ->
            when {
                call.route == rank && shouldFail -> throw IOException("rank offline")
                call.route == rank -> page("rank:next", 1..12)
                else -> page("browse:next", 21..32)
            }
        }
        val states = mutableListOf<CatalogPageState>()
        val pager = CatalogPager(this, { true }, { states.add(it) }, StandardTestDispatcher(testScheduler))
        pager.select(source, rank, columns = 3)
        advanceUntilIdle()
        assertEquals(CatalogStatus.FAILED, states.last().status)
        assertTrue(states.last().items.isEmpty())
        assertEquals(listOf(Call(rank, "", 24)), source.calls)
        shouldFail = false
        pager.retry()
        advanceUntilIdle()
        assertEquals("item-1", states.last().items.first().id)
        pager.select(source, category, columns = 3)
        advanceUntilIdle()
        assertEquals("item-21", states.last().items.first().id)
        pager.select(source, rank, columns = 3)
        advanceUntilIdle()
        assertEquals(listOf(Call(rank, "", 24), Call(rank, "", 24), Call(category, "", 24), Call(rank, "", 24)), source.calls)
    }

    @Test fun unavailableRankCannotBeRequestedEvenThroughAnObsoleteSelection() = runTest {
        val source = TestSource { error("No request permitted") }.apply { capabilities = setOf(Cap.FEED) }
        val pager = CatalogPager(this, { true }, { error("Nothing to publish") }, StandardTestDispatcher(testScheduler))
        pager.select(source, rank, columns = 3)
        pager.retry()
        pager.loadMore()
        advanceUntilIdle()
        assertTrue(source.calls.isEmpty())
    }

    @Test fun fillsTwoRowsThenAppendsOnDemandWithoutReusingAnOpaqueCursor() = runTest {
        val source = TestSource { call -> when (call.cursor) {
            "" -> page("one", 1..3)
            "one" -> page("two", 3..6)
            "two" -> page("three", 7..9)
            "three" -> page("one", 10..13)
            else -> error("Unexpected cursor ${call.cursor}")
        } }
        val states = mutableListOf<CatalogPageState>()
        val pager = CatalogPager(this, { it === source }, { states.add(it) }, StandardTestDispatcher(testScheduler))
        pager.select(source, category, columns = 3)
        advanceUntilIdle()
        assertEquals(listOf("", "one"), source.calls.map { it.cursor })
        assertTrue(source.calls.all { it.route == category && it.limit == 24 })
        assertEquals((1..6).map { "item-$it" }, states.last().items.map { it.id })
        assertEquals(CatalogStatus.READY, states.last().status)
        assertTrue(states.any { it.status == CatalogStatus.LOADING && it.items.size == 3 })
        pager.loadMore()
        pager.loadMore() // A scroll and a button tap can't start two simultaneous fetches.
        advanceUntilIdle()
        assertEquals(listOf("", "one", "two"), source.calls.map { it.cursor })
        pager.loadMore()
        advanceUntilIdle()
        pager.loadMore()
        advanceUntilIdle()
        assertEquals(listOf("", "one", "two", "three"), source.calls.map { it.cursor })
        assertEquals((1..13).map { "item-$it" }, states.last().items.map { it.id })
        assertFalse(states.last().hasMore)
    }

    @Test fun threeEmptyPagesStopAndExplicitRetryRestartsOnlyTheCurrentFeed() = runTest {
        var retry = false
        val route = CatalogRoute(Cap.FEED, "channel-42")
        val source = TestSource { call -> when (call.cursor) {
            "" -> if (retry) page("", 1..6) else page("a", IntRange.EMPTY)
            "a" -> page("b", IntRange.EMPTY)
            "b" -> page("c", IntRange.EMPTY)
            else -> error("Unexpected cursor ${call.cursor}")
        } }
        val states = mutableListOf<CatalogPageState>()
        val pager = CatalogPager(this, { true }, { states.add(it) }, StandardTestDispatcher(testScheduler))
        pager.select(source, route, columns = 3)
        advanceUntilIdle()
        assertEquals(listOf("", "a", "b"), source.calls.map { it.cursor })
        assertTrue(states.last().items.isEmpty())
        assertFalse(states.last().hasMore)
        assertEquals(CatalogStatus.READY, states.last().status)
        retry = true
        pager.retry()
        advanceUntilIdle()
        assertEquals(6, states.last().items.size)
        assertEquals(listOf(false, false, false, true), source.calls.map { it.refresh })
        assertTrue(source.calls.all { it.route == route })
    }

    @Test fun partialFailureKeepsPostersAndOnlyExplicitRetryRepeatsTheFailedCursor() = runTest {
        var shouldFail = true
        val source = TestSource { call -> when (call.cursor) {
            "" -> page("next-1", 1..6)
            "next-1" -> if (shouldFail) throw IOException("temporary") else page("", 7..9)
            else -> error("Unexpected cursor ${call.cursor}")
        } }
        val states = mutableListOf<CatalogPageState>()
        val pager = CatalogPager(this, { true }, { states.add(it) }, StandardTestDispatcher(testScheduler))
        pager.select(source, category, columns = 4)
        advanceUntilIdle()
        assertEquals(CatalogStatus.FAILED, states.last().status)
        assertEquals(6, states.last().items.size)
        pager.loadMore()
        assertEquals(2, source.calls.size)
        shouldFail = false
        pager.retry()
        advanceUntilIdle()
        assertEquals(listOf("", "next-1", "next-1"), source.calls.map { it.cursor })
        assertEquals((1..9).map { "item-$it" }, states.last().items.map { it.id })
        assertEquals(CatalogStatus.READY, states.last().status)
    }

    @Test fun switchingChannelCancelsTheQueuedRankPageAndReselectingRankStartsAtOne() = runTest {
        var oldPageCancelled = false
        val channel = CatalogRoute(Cap.FEED, "channel-42")
        val source = TestSource { call ->
            when {
                call.route == channel -> page("", 21..26)
                call.cursor.isEmpty() -> page("opaque rank cursor", 1..6)
                else -> try { awaitCancellation() } finally { oldPageCancelled = true }
            }
        }
        val states = mutableListOf<CatalogPageState>()
        val pager = CatalogPager(this, { true }, { states.add(it) }, StandardTestDispatcher(testScheduler))
        pager.select(source, rank, columns = 3)
        advanceUntilIdle()
        pager.loadMore()
        runCurrent()
        pager.select(source, channel, columns = 3)
        advanceUntilIdle()
        assertTrue(oldPageCancelled)
        assertEquals("item-21", states.last().items.first().id)
        pager.select(source, rank, columns = 3)
        advanceUntilIdle()
        assertEquals("item-1", states.last().items.first().id)
        assertEquals(listOf(Call(rank, "", 24), Call(rank, "opaque rank cursor", 24),
            Call(channel, "", 24), Call(rank, "", 24)), source.calls)
    }

    @Test fun replacingSourceCancelsInFlightPageAndNewSelectionStartsWithFreshCursor() = runTest {
        var cancelled = false
        val oldSource = TestSource {
            try { awaitCancellation() } finally { cancelled = true }
        }
        val newSource = TestSource { page("", 1..6) }
        var active = oldSource
        val states = mutableListOf<CatalogPageState>()
        val pager = CatalogPager(this, { it === active }, { states.add(it) }, StandardTestDispatcher(testScheduler))
        pager.select(oldSource, category, columns = 3)
        runCurrent()
        active = newSource
        val newRoute = CatalogRoute(Cap.NEW)
        pager.select(newSource, newRoute, columns = 3)
        advanceUntilIdle()
        assertTrue(cancelled)
        assertEquals(listOf(Call(category, "", 24)), oldSource.calls)
        assertEquals(listOf(Call(newRoute, "", 24)), newSource.calls)
        assertEquals(listOf(CatalogStatus.LOADING, CatalogStatus.LOADING, CatalogStatus.READY), states.map { it.status })
        assertEquals(6, states.last().items.size)
    }

    @Test fun rankDefaultsAndPanelAreKeptOnEveryPageWithoutLeakingIntoTimeOrFilter() = runTest {
        val outer = FilterGroup("outer", "Audience", false, "", listOf(FilterOption("all", "All", "")))
        val sub = FilterGroup("sub", "Board", false, "outer", listOf(
            FilterOption("invalid", "Wrong parent", "other"), FilterOption("shared", "Shared", ""),
            FilterOption("hot", "Hot", "all"),
        ))
        val panel = FilterGroup("panel_state", "State", true, "sub", listOf(FilterOption("fresh", "Fresh", "hot")))
        val filter = FilterGroup("genre", "Genre", true, "", listOf(FilterOption("history", "History", "")))
        val selection = RankSelection(hongguo = true).apply {
            apply(RankMeta(listOf(outer, sub, panel, filter), mapOf("outer" to "all", "sub" to "invalid")))
            choosePanel(panel, "fresh")
            filters[filter.key] = linkedSetOf("history")
        }
        val source = TestSource { call -> if (call.cursor.isEmpty()) page("next", 1..6) else page("", 7..9) }
        val pager = CatalogPager(this, { true }, {}, StandardTestDispatcher(testScheduler))
        pager.select(source, rank, columns = 3, rank = selection.query())
        advanceUntilIdle()
        pager.loadMore()
        advanceUntilIdle()
        assertEquals(listOf("", "next"), source.calls.map { it.cursor })
        assertEquals(List(2) { RankQuery(type = "all", sub = "hot", panel = "fresh", filter = "history") }, source.rankQueries)
    }

    @Test fun validDefaultsAndManualBoardScopedPanelsMatchFreePlayer2() {
        val sub = FilterGroup("sub", "Board", false, "outer", listOf(
            FilterOption("popular", "Popular", "all"), FilterOption("rising", "Rising", "all"),
            FilterOption("shared", "Shared", ""), FilterOption("female", "Female", "women"),
        ))
        val primary = FilterGroup("panel_popular", "Popular", false, "sub", listOf(FilterOption("p", "P", "popular")))
        val secondary = FilterGroup("panel_global", "All", false, "", listOf(FilterOption("q", "Q", "")))
        val meta = RankMeta(listOf(sub, primary, secondary), mapOf("outer" to "all", "sub" to "popular", primary.key to "p"))
        val selection = RankSelection(hongguo = true)
        selection.apply(meta)
        assertEquals(RankQuery("all", "popular", "p"), selection.query())
        selection.choosePanel(secondary, "q")
        assertEquals(RankQuery("all", "popular", "q"), selection.query())
        assertTrue(selection.chooseSub("rising"))
        selection.apply(meta)
        assertEquals(RankQuery("all", "rising"), selection.query())
        assertTrue(selection.chooseType("women"))
        selection.apply(meta)
        assertEquals(RankQuery("women", "female"), selection.query())
    }

    @Test fun otherSourceKeepsPeriodAndOptionalFilterMapping() {
        val period = FilterGroup("sub", "Period", false, "", listOf(FilterOption("3", "Month", "")))
        val filters = FilterGroup("panel_other", "Legacy filter", false, "", listOf(FilterOption("f", "Filter", "")))
        val selection = RankSelection(hongguo = false, initialType = "tv")
        selection.apply(RankMeta(listOf(period, filters), mapOf("outer" to "movie", "sub" to "3")))
        selection.filters[filters.key] = linkedSetOf("f")
        assertEquals(RankQuery("tv", "3", time = "3", filter = "f"), selection.query())
        assertFalse(TestSource { error("Unexpected request") }.hasRankMeta)
    }

    @Test fun hongguoV2LocalJsUsesHongguoRankPanels() {
        val adapter = object : SourceAdapter {
            override val record = SourceRecord("hongguo-v2", "红果 V2", SourceKind.LOCAL_JS, builtin = true)
            override val manifest = null
            override var capabilities = setOf(Cap.RANK, Cap.RANK_META)
            override val account = AccountUser.GUEST
            override val uiManifest = UIManifest.EMPTY
            override suspend fun init(): Result<Unit> = Result.success(Unit)
        }
        assertTrue(adapter.usesHongguoRank)
        assertTrue(adapter.hasRankMeta)
    }

    private fun page(next: String, ids: IntRange) = ItemPage(ids.map { Item.minimal("item-$it", "Item $it") }, next, 0)

    private data class Call(val route: CatalogRoute, val cursor: String, val limit: Int, val refresh: Boolean = false)

    private class TestSource(private val response: suspend (Call) -> ItemPage) : SourceAdapter {
        val calls = mutableListOf<Call>()
        val rankQueries = mutableListOf<RankQuery>()
        override val record = SourceRecord("test", "Test", SourceKind.GATEWAY)
        override val manifest = null
        override var capabilities = setOf(Cap.CATEGORY, Cap.FEED, Cap.RANK, Cap.NEW)
        override val uiManifest = UIManifest.EMPTY
        override val account = AccountUser.GUEST
        override suspend fun init(): Result<Unit> = Result.success(Unit)
        override suspend fun category(params: Map<String, String>, cursor: String, limit: Int) =
            request(Call(CatalogRoute(Cap.CATEGORY, params["tag"].orEmpty()), cursor, limit))
        override suspend fun newItems(gender: String, cursor: String, limit: Int) =
            request(Call(CatalogRoute(Cap.NEW), cursor, limit))
        override suspend fun rank(type: String, sub: String, panel: String, time: String, filter: String,
                                  cursor: String, limit: Int): ItemPage {
            rankQueries += RankQuery(type, sub, panel, time, filter)
            return request(Call(CatalogRoute(Cap.RANK), cursor, limit))
        }
        override suspend fun feed(channel: String, cursor: String, limit: Int, refresh: Boolean) =
            request(Call(CatalogRoute(Cap.FEED, channel), cursor, limit, refresh))
        private suspend fun request(call: Call): ItemPage {
            calls.add(call)
            return response(call)
        }
    }
}
