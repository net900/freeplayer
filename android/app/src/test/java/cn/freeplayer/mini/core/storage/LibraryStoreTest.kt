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
    fun danmakuCacheRoundTrip() = runBlocking {
        library.cacheDanmaku("src", "ep", "{\"items\":[]}")
        assertEquals("{\"items\":[]}", library.cachedDanmaku("src", "ep"))
        library.clearAll()
        assertEquals(null, library.cachedDanmaku("src", "ep"))
    }

    @Test
    fun sourceSeedingIsIdempotent() = runBlocking {
        sources.seedBuiltins()
        sources.seedBuiltins()
        val all = sources.all()
        assertEquals(3, all.size)
        val gateway = all.single { it.id == "hongguo" && it.isGateway }
        val removed = gateway.copy(enabled = false, credentialJson = "fixture", manifestJson = "{}")
        sources.upsert(removed)
        sources.seedBuiltins()
        assertEquals(removed, sources.find(gateway.id))
        assertTrue(all.any { it.id == "hongguo-v2" && it.kind == SourceKind.LOCAL_JS })
        assertTrue(all.any { it.id == "jiguang" && it.kind == SourceKind.LOCAL_JS })
        sources.upsert(
            SourceRecord(id = "custom", name = "自定义", kind = SourceKind.PROTOCOL, baseUrl = "https://x.test")
        )
        assertEquals(4, sources.all().size)
        sources.delete("custom")
        assertEquals(3, sources.all().size)
    }
}
