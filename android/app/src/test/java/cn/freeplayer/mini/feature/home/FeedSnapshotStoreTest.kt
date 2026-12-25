package cn.freeplayer.mini.feature.home

import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.core.model.HomeTab
import cn.freeplayer.mini.core.model.Item
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MiniApp::class)
class FeedSnapshotStoreTest {
    private lateinit var dir: File
    private lateinit var store: FeedSnapshotStore

    @Before
    fun setUp() {
        dir = File(ApplicationProvider.getApplicationContext<MiniApp>().filesDir, "snapshot-test-${System.nanoTime()}")
        dir.deleteRecursively()
        store = FeedSnapshotStore(dir)
    }

    @Test
    fun roundTripKeepsItemsTabsAndCursor() {
        val item = Item(
            id = "item-1",
            title = "第一集",
            cover = "https://example.com/cover.jpg",
            description = "desc",
            type = "short_drama",
            updatedAt = "今天",
            episodeCount = 42,
            badges = listOf("热播"),
            tags = listOf("都市"),
            extra = JSONObject().put("vid", "vid-1").put("like_count", 99),
        )
        val tabs = listOf(
            HomeTab("all", "全部", "", false, ""),
            HomeTab("live", "真人剧", "live", false, ""),
        )
        store.save(
            "hongguo-v2",
            videoFeed = true,
            state = FeedUiState(
                sourceId = "hongguo-v2",
                items = listOf(item),
                tabs = tabs,
                tabIndex = 1,
                next = "cursor-2",
                canLoadMore = true,
                capabilities = setOf("feed", "play"),
            ),
        )
        val loaded = store.load("hongguo-v2", videoFeed = true)
        assertNotNull(loaded)
        loaded!!
        assertEquals("hongguo-v2", loaded.sourceId)
        assertEquals(1, loaded.tabIndex)
        assertEquals(2, loaded.tabs.size)
        assertEquals("live", loaded.tabs[1].channel)
        assertEquals("item-1", loaded.items.single().id)
        assertEquals("第一集", loaded.items.single().title)
        assertEquals("vid-1", loaded.items.single().extraString("vid"))
        assertEquals(99, loaded.items.single().extraInt("like_count"))
        assertEquals("cursor-2", loaded.next)
        assertTrue(loaded.canLoadMore)
        assertTrue(loaded.capabilities.contains("play"))
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun videoAndCatalogSnapshotsDoNotMix() {
        val item = Item.minimal("1", "标题")
        store.save("src", videoFeed = true, state = FeedUiState(sourceId = "src", items = listOf(item), tabs = emptyList()))
        assertNotNull(store.load("src", videoFeed = true))
        assertNull(store.load("src", videoFeed = false))
        assertNull(store.load("other", videoFeed = true))
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun corruptOversizedAndStaleSnapshotsAreIgnored() {
        val state = FeedUiState(
            sourceId = "src",
            items = listOf(Item.minimal("1", "标题")),
            tabs = listOf(HomeTab("all", "全部", "", false, "")),
            next = "next",
            canLoadMore = true,
        )
        store.save("src", videoFeed = false, state = state)
        val file = dir.listFiles()!!.single()

        file.writeText("{broken", Charsets.UTF_8)
        assertNull(store.load("src", videoFeed = false))

        store.save("src", videoFeed = false, state = state)
        val saved = dir.listFiles()!!.single()
        saved.writeText(saved.readText().replace(Regex("\"saved_at\":[0-9]+"), "\"saved_at\":1"), Charsets.UTF_8)
        assertNull(store.load("src", videoFeed = false))

        val huge = File(dir, "feed_video_" + "0".repeat(16) + ".json")
        huge.writeText("x".repeat(1024 * 1024 + 1), Charsets.UTF_8)
        assertNull(store.load("src", videoFeed = true))

        store.save("src", videoFeed = false, state = state.copy(items = List(100) { Item.minimal("$it", "t$it") }))
        val loaded = store.load("src", videoFeed = false)
        assertNotNull(loaded)
        assertEquals(40, loaded!!.items.size)
    }

    @Test
    fun concurrentWritersLeaveAtomicReadableSnapshotWithoutTempFiles() {
        val stores = List(4) { FeedSnapshotStore(dir) }
        val pool = Executors.newFixedThreadPool(6)
        try {
            repeat(48) { index ->
                pool.submit {
                    val items = listOf(Item.minimal("item-$index", "标题$index"))
                    stores[index % stores.size].save(
                        "src",
                        videoFeed = true,
                        state = FeedUiState(sourceId = "src", items = items),
                    )
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        val files = dir.listFiles().orEmpty()
        assertEquals(1, files.size)
        assertTrue(files.single().name.endsWith(".json"))
        val loaded = store.load("src", videoFeed = true)
        assertNotNull(loaded)
        assertTrue(loaded!!.items.single().id.startsWith("item-"))
    }

    @Test
    fun perRouteSnapshotsStayIsolatedWhileActiveSnapshotTracksLastTab() {
        val tabs = listOf(
            HomeTab("all", "全部", "", false, ""),
            HomeTab("live", "真人剧", "live", false, ""),
        )
        store.save(
            "src",
            videoFeed = true,
            state = FeedUiState(
                sourceId = "src",
                tabs = tabs,
                tabIndex = 0,
                items = listOf(Item.minimal("all-1", "全部剧")),
                next = "all-next",
                canLoadMore = true,
            ),
            route = "feed:",
        )
        store.save(
            "src",
            videoFeed = true,
            state = FeedUiState(
                sourceId = "src",
                tabs = tabs,
                tabIndex = 1,
                items = listOf(Item.minimal("live-1", "真人剧")),
                next = "live-next",
                canLoadMore = true,
            ),
            route = "feed:live",
        )
        val all = store.load("src", videoFeed = true, route = "feed:")
        assertNotNull(all)
        assertEquals("all-1", all!!.items.single().id)
        assertEquals("all-next", all.next)
        val live = store.load("src", videoFeed = true, route = "feed:live")
        assertNotNull(live)
        assertEquals("live-1", live!!.items.single().id)
        assertEquals("live-next", live.next)
        val active = store.load("src", videoFeed = true)
        assertNotNull(active)
        assertEquals("live-1", active!!.items.single().id)
        assertNull(store.load("src", videoFeed = true, route = "feed:other"))
        // Legacy active snapshot + two per-route files.
        assertEquals(3, dir.listFiles()!!.count { it.name.endsWith(".json") })
    }
}
