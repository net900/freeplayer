package cn.freeplayer.mini.core.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryStoreTest {
    private lateinit var db: Db
    private lateinit var library: LibraryStore
    private lateinit var sources: SourceStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Db(context, "test-" + java.util.UUID.randomUUID() + ".db")
        library = LibraryStore(db)
        sources = SourceStore(db)
    }

    @After
    fun tearDown() {
        db.close()
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase(db.databaseName)
    }

    @Test
    fun historyRoundTripAndResume() = runBlocking {
        library.upsertHistory(
            LibraryEntry(
                sourceId = "jiguang",
                itemId = "42",
                title = "测试剧",
                cover = "https://example.com/c.jpg",
                episodeId = "ep3",
                episodeIndex = 3,
                positionMs = 65_000,
                durationMs = 120_000,
            )
        )
        val row = library.historyFor("jiguang", "42")
        assertNotNull(row)
        assertEquals("ep3", row!!.episodeId)
        assertEquals(3, row.episodeIndex)
        assertTrue(row.progress > 0.5f)
        val list = library.history()
        assertEquals(1, list.size)
        library.clearHistory()
        assertTrue(library.history().isEmpty())
    }

    @Test
    fun mergeHistoryNeverMovesNewerLocalProgressBackwards() = runBlocking {
        library.upsertHistory(
            LibraryEntry(
                sourceId = "hongguo",
                itemId = "9",
                title = "本地进度",
                cover = "",
                episodeId = "ep9",
                episodeIndex = 9,
                positionMs = 50_000,
                durationMs = 100_000,
                updatedAt = 2_000,
            ),
        )
        val stale = LibraryEntry(
            sourceId = "hongguo",
            itemId = "9",
            title = "云端旧进度",
            cover = "",
            episodeId = "ep3",
            episodeIndex = 3,
            positionMs = 10_000,
            durationMs = 100_000,
            updatedAt = 1_000,
        )
        assertFalse(library.mergeHistory(stale))
        assertEquals(9, library.historyFor("hongguo", "9")!!.episodeIndex)

        val newer = stale.copy(episodeId = "ep10", episodeIndex = 10, positionMs = 70_000, updatedAt = 3_000)
        assertTrue(library.mergeHistory(newer))
        assertEquals(10, library.historyFor("hongguo", "9")!!.episodeIndex)
    }

    @Test
    fun episodeProgressPersistsPerEpisodeAndDoneStaysMonotonic() = runBlocking {
        library.upsertEpisodeProgress(EpisodeProgress("sg", "item", "ep1", 1, 30_000, 100_000, false, 100))
        library.upsertEpisodeProgress(EpisodeProgress("sg", "item", "ep2", 2, 95_000, 100_000, true, 200))
        val map = library.episodeProgressFor("sg", "item")
        assertEquals(setOf("ep1", "ep2"), map.keys)
        assertTrue(map.getValue("ep2").done)
        assertFalse(map.getValue("ep1").done)
        // Rewatching a finished episode from the start must not clear the watched flag.
        library.upsertEpisodeProgress(EpisodeProgress("sg", "item", "ep2", 2, 0, 100_000, false, 300))
        val rewatched = library.episodeProgressFor("sg", "item", "ep2")!!
        assertTrue(rewatched.done)
        assertEquals(0L, rewatched.positionMs)
        library.clearHistory("sg")
        assertTrue(library.episodeProgressFor("sg", "item").isEmpty())
    }

    @Test
    fun mergeHistoryProtectsLocalRewatchAndNeverRegressesEpisode() = runBlocking {
        library.upsertHistory(LibraryEntry("sg", "item", "T", "", episodeId = "ep5", episodeIndex = 5,
            positionMs = 50_000, durationMs = 100_000, updatedAt = 1_000))
        // Remote old "finished" row with a newer clock must not wipe a partial local rewatch.
        assertFalse(library.mergeHistory(LibraryEntry("sg", "item", "T", "", episodeId = "ep5", episodeIndex = 5,
            positionMs = 99_000, durationMs = 100_000, updatedAt = 2_000)))
        assertEquals(50_000, library.historyFor("sg", "item")!!.positionMs)
        // Remote same-episode farther progress advances.
        assertTrue(library.mergeHistory(LibraryEntry("sg", "item", "T", "", episodeId = "ep5", episodeIndex = 5,
            positionMs = 70_000, durationMs = 100_000, updatedAt = 3_000)))
        assertEquals(70_000, library.historyFor("sg", "item")!!.positionMs)
        // Remote same-episode earlier progress never moves backwards.
        assertFalse(library.mergeHistory(LibraryEntry("sg", "item", "T", "", episodeId = "ep5", episodeIndex = 5,
            positionMs = 60_000, durationMs = 100_000, updatedAt = 4_000)))
        // A lower episode never regresses the series cursor, even with a newer timestamp.
        assertFalse(library.mergeHistory(LibraryEntry("sg", "item", "T", "", episodeId = "ep4", episodeIndex = 4,
            positionMs = 20_000, durationMs = 100_000, updatedAt = 5_000)))
        assertEquals(5, library.historyFor("sg", "item")!!.episodeIndex)
        // A farther episode advances.
        assertTrue(library.mergeHistory(LibraryEntry("sg", "item", "T", "", episodeId = "ep6", episodeIndex = 6,
            positionMs = 10_000, durationMs = 100_000, updatedAt = 6_000)))
        assertEquals(6, library.historyFor("sg", "item")!!.episodeIndex)
    }

    @Test
    fun favoritesLikesFollowsReservationsAreIndependent() = runBlocking {
        val item = Item.minimal("7", "剧", "")
        library.setFavorite("sg", item, true)
        library.setLike("sg", item, true)
        library.setFollow("sg", item, true, lastEpisode = 9)
        library.setReservation("sg", item, true, date = "2026-12-13")
        assertTrue(library.isFavorite("sg", "7"))
        assertTrue(library.isLiked("sg", "7"))
        assertTrue(library.isFollowed("sg", "7"))
        assertTrue(library.isReserved("sg", "7"))
        assertEquals(1, library.favorites().size)
        assertEquals(1, library.likes().size)
        library.setLike("other", item, true)
        assertEquals(setOf("7"), library.likedIds("sg"))
        library.setLike("other", item, false)
        assertTrue(library.likedIds("other").isEmpty())
        assertEquals(setOf("7"), library.likedIds("sg"))
        assertEquals(1, library.follows().size)
        assertEquals(1, library.reservations().size)
        library.setFavorite("sg", item, false)
        assertFalse(library.isFavorite("sg", "7"))
    }

    @Test
    fun clearingHistoryForOneSourceKeepsOtherSources() = runBlocking {
        library.upsertHistory(LibraryEntry("sg", "a", "A", "", episodeId = "1", updatedAt = 1))
        library.upsertHistory(LibraryEntry("other", "b", "B", "", episodeId = "2", updatedAt = 2))
        library.clearHistory("sg")
        assertTrue(library.history().map { it.sourceId } == listOf("other"))
        library.clearHistory()
        assertTrue(library.history().isEmpty())
    }

    @Test
    fun blankItemOrSourceIdsNeverCreateOrDeleteShelfRows() = runBlocking {
        val valid = Item.minimal("7", "剧", "")
        val blankItem = Item.minimal("", "空", "")
        library.setFavorite("sg", valid, true)
        library.setLike("sg", valid, true)
        library.setFavorite("sg", blankItem, true)
        library.setLike("", valid, false)
        library.setFollow("sg", blankItem, true)
        library.setReservation("sg", blankItem, true)
        library.removeFrom("", "7", "favorites")
        library.removeFrom("sg", "", "likes")
        assertEquals(1, library.favorites().size)
        assertEquals(1, library.likes().size)
        assertTrue(library.follows().isEmpty())
        assertTrue(library.reservations().isEmpty())
    }

    @Test
    fun episodeBookmarksAreIndependentByEpisodeItemAndSource() = runBlocking {
        val first = LibraryEntry("hongguo", "work", "Work", "", episodeId = "a", episodeIndex = 1, episodeTitle = "First")
        val second = first.copy(episodeId = "b", episodeIndex = 2, episodeTitle = "Second")
        val otherSource = first.copy(sourceId = "other")
        val otherItem = first.copy(itemId = "other")
        for (entry in listOf(first, second, otherSource, otherItem)) library.setEpisodeBookmark(entry, true)
        assertEquals(3, library.episodeBookmarks("hongguo").size)
        assertEquals(1, library.episodeBookmarks("other").size)
        assertEquals("Second", library.episodeBookmarks("hongguo").first { it.episodeId == "b" }.episodeTitle)
        assertFalse(library.isFavorite("hongguo", "work"))
        library.setEpisodeBookmark(first, false)
        assertFalse(library.isEpisodeBookmarked("hongguo", "work", "a"))
        assertTrue(library.isEpisodeBookmarked("hongguo", "work", "b"))
        assertTrue(library.isEpisodeBookmarked("other", "work", "a"))
        assertTrue(library.isEpisodeBookmarked("hongguo", "other", "a"))
    }

    @Test
    fun bookmarkMigrationKeepsExistingFavorites() = runBlocking {
        val name = db.databaseName
        library.setFavorite("hongguo", Item.minimal("work", "Work", ""), true)
        db.writableDatabase.execSQL("DROP TABLE episode_bookmarks")
        db.writableDatabase.version = 1
        db.close()
        db = Db(ApplicationProvider.getApplicationContext<Context>(), name)
        library = LibraryStore(db)
        assertTrue(library.isFavorite("hongguo", "work"))
        assertTrue(library.episodeBookmarks("hongguo").isEmpty())
    }

    @Test
    fun deletingOneTermOnlyAffectsItsSource() = runBlocking {
        library.addSearchQuery("a", "Film")
        library.addSearchQuery("b", "Film")
        library.addSearchQuery("a", "Drama")
        assertEquals(1, library.deleteSearchQuery("a", "Film"))
        assertEquals(listOf("Drama"), library.searchHistory("a"))
        assertEquals(listOf("Film"), library.searchHistory("b"))
    }

    @Test
    fun searchHistoryDeduplicatesAndCaps() = runBlocking {
        repeat(40) { library.addSearchQuery("src", "query$it") }
        library.addSearchQuery("src", "query39")
        val history = library.searchHistory("src")
        assertEquals(15, history.size)
        assertEquals("query39", history.first())
        library.clearSearchHistory("src")
        assertTrue(library.searchHistory("src").isEmpty())
    }

    @Test
    fun searchHistoryCapDoesNotDeleteOtherSources() = runBlocking {
        repeat(35) { library.addSearchQuery("a", "a$it") }
        library.addSearchQuery("b", "keep-b")
        library.addSearchQuery("c", "keep-c")
        assertEquals(listOf("keep-b"), library.searchHistory("b"))
        assertEquals(listOf("keep-c"), library.searchHistory("c"))
        assertEquals(15, library.searchHistory("a").size)
    }

    @Test
    fun danmakuCacheRoundTrip() = runBlocking {
        library.cacheDanmaku("src", "ep", "{\"items\":[]}")
        assertEquals("{\"items\":[]}", library.cachedDanmaku("src", "ep"))
        library.clearAll()
        assertEquals(null, library.cachedDanmaku("src", "ep"))
    }

    @Test
    fun sourceStoreStartsEmptyAndPersistsInstalledSources() = runBlocking {
        assertTrue(sources.all().isEmpty())
        val record = SourceRecord(id = "custom", name = "自定义", kind = SourceKind.PROTOCOL, baseUrl = "https://x.test")
        sources.upsert(record)
        assertEquals(listOf("custom"), sources.all().map { it.id })
        sources.delete("custom")
        assertTrue(sources.all().isEmpty())
    }
}
