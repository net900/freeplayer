package cn.freeplayer.mini.feature.home

import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.core.model.Item
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MiniApp::class)
class ShowcaseSnapshotStoreTest {
    private lateinit var dir: File
    private lateinit var store: ShowcaseSnapshotStore

    @Before
    fun setUp() {
        dir = File(ApplicationProvider.getApplicationContext<MiniApp>().filesDir, "showcase-test-${System.nanoTime()}")
        dir.deleteRecursively()
        store = ShowcaseSnapshotStore(dir)
    }

    @Test
    fun roundTripHeroRankAndNewRows() {
        val hero = Item.minimal("hero-1", "横幅").let {
            Item(it.id, it.title, "https://example.com/a.jpg", "", "", "", 0, listOf("4K"), emptyList(),
                JSONObject().put("banner", "https://example.com/b.jpg"))
        }
        val rank = listOf(Item.minimal("rank-1", "榜单"))
        val fresh = listOf(Item.minimal("new-1", "新剧"), Item.minimal("new-2", "新剧2"))
        store.save("jiguang", hero = listOf(hero), rank = rank, fresh = fresh)
        val loaded = store.load("jiguang")
        assertNotNull(loaded)
        assertEquals(listOf("hero-1"), loaded!!.hero.map { it.id })
        assertEquals("https://example.com/b.jpg", loaded.hero.single().extraString("banner"))
        assertEquals(listOf("rank-1"), loaded.rank.map { it.id })
        assertEquals(2, loaded.fresh.size)
        assertNull(store.load("other"))
    }

    @Test
    fun staleAndCorruptSnapshotsAreIgnored() {
        store.save("src", listOf(Item.minimal("1", "t")), emptyList(), emptyList())
        val file = dir.listFiles()!!.single()
        file.writeText("{oops", Charsets.UTF_8)
        assertNull(store.load("src"))
        store.save("src", listOf(Item.minimal("1", "t")), emptyList(), emptyList())
        val saved = dir.listFiles()!!.single()
        saved.writeText(saved.readText().replace(Regex("\"saved_at\":[0-9]+"), "\"saved_at\":1"), Charsets.UTF_8)
        assertNull(store.load("src"))
    }
}
