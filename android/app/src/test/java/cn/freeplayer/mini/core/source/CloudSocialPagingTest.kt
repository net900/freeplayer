package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.UIManifest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSocialPagingTest {

    private class PagedSocialSource : SourceAdapter {
        override val record = SourceRecord("test", "Test", cn.freeplayer.mini.core.model.SourceKind.PROTOCOL)
        override val manifest = null
        override var capabilities = setOf(Cap.LIKE, Cap.FOLLOW, Cap.RESERVE, Cap.FAVORITE)
        override val account = AccountUser.GUEST
        override val uiManifest = UIManifest.EMPTY
        override suspend fun init(): Result<Unit> = Result.success(Unit)

        val likeCursors = mutableListOf<String>()
        val favoriteCursors = mutableListOf<String>()

        override suspend fun likes(cursor: String, limit: Int): ItemPage {
            likeCursors += cursor
            return when (cursor) {
                "" -> ItemPage(listOf(item("a", "1")), "like-2", 2)
                "like-2" -> ItemPage(listOf(item("b", "1")), "", 2)
                else -> ItemPage(emptyList(), "", 0)
            }
        }

        override suspend fun favorites(cursor: String, limit: Int): ItemPage {
            favoriteCursors += cursor
            return when (cursor) {
                "" -> ItemPage(listOf(item("f1")), "fav-2", 3)
                "fav-2" -> ItemPage(listOf(item("f2")), "fav-3", 3)
                "fav-3" -> ItemPage(listOf(item("f3")), "fav-2", 3) // cycle must stop
                else -> ItemPage(emptyList(), "", 0)
            }
        }

        private fun item(id: String, vid: String = ""): Item =
            Item(id, id, "", "", "", "", 0, emptyList(), emptyList(), org.json.JSONObject().put("vid", vid))
    }

    @Test
    fun likesWalkEveryPageAndStopAtMatch() = runTest {
        val source = PagedSocialSource()
        assertTrue(source.likedAcrossPages("b", "1"))
        assertEquals(listOf("", "like-2"), source.likeCursors)
        assertFalse(source.likedAcrossPages("b", "wrong"))
        assertFalse(source.likedAcrossPages("missing", "1"))
    }

    @Test
    fun favoritesCollectAllPagesAndBreakCursorCycle() = runTest {
        val source = PagedSocialSource()
        assertEquals(setOf("f1", "f2", "f3"), source.favoriteIdsAcrossPages())
        assertEquals(listOf("", "fav-2", "fav-3"), source.favoriteCursors)
    }
}
