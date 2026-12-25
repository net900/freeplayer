package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class HongguoFavoritesTest {
    @Test fun groupsCloudRowsAcrossPagesWithoutConflatingShowsOrEpisodes() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway)
            gateway.enqueue(reply("""{"items":[{"id":"a","title":"Show A","extra":{"vid":"a-2","vid_index":"2"}},{"id":"b","title":"Show B","extra":{"vid":"b-2","vid_index":2}}],"next":"more"}"""))
            gateway.enqueue(reply("""{"items":[{"id":"a","title":"Show A"},{"id":"a","title":"Show A","extra":{"vid":"a-8","vid_index":8}},{"id":"a","title":"Show A","extra":{"vid":"a-2"}},{"id":"a","title":"Show A","extra":{"vid_index":2}},{"id":"a","title":"Show A","extra":{"vid_index":10}},{"title":"Invalid row"}]}"""))

            val groups = source.hongguoFavoriteGroups()
            assertEquals(listOf("a", "b"), groups.map { it.item.id })
            assertEquals(listOf(FavoriteEpisode("a-2", 2), FavoriteEpisode("a-8", 8), FavoriteEpisode("", 10)), groups[0].episodes)
            assertTrue(groups[0].hasShowFavorite)
            assertFalse(groups[1].hasShowFavorite)
            assertEquals(listOf(FavoriteEpisode("b-2", 2)), groups[1].episodes)
            assertEquals("/v1/hongguo/favorites", gateway.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
            assertEquals("more", gateway.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.queryParameter("cursor"))
        }
    }

    @Test fun showFavoriteIgnoresEpisodeRowsAndDoesNotSwallowCloudFailure() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway)
            val episode = reply("""{"items":[{"id":"a","title":"Show A","extra":{"vid":"a-2","vid_index":2}}]}""")
            gateway.enqueue(episode)
            assertFalse(source.hongguoShowFavorite("a"))
            gateway.enqueue(reply("""{"items":[{"id":"a","title":"Show A"}]}"""))
            assertTrue(source.hongguoShowFavorite("a"))
            gateway.enqueue(MockResponse().setResponseCode(401))
            assertTrue(runCatching { source.hongguoShowFavorite("a") }.exceptionOrNull()?.isFavoriteAuthError() == true)
            assertEquals(3, gateway.requestCount)
        }
    }

    @Test fun opensOnlyRealVideosOrExactEpisodeIndices() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway)
            assertEquals("exact-vid", source.favoriteEpisodeVid("a", FavoriteEpisode("exact-vid", 0)))
            assertEquals(0, gateway.requestCount)
            gateway.enqueue(reply("""{"episodes":[{"id":"first","index":1}],"next":"page2"}"""))
            gateway.enqueue(reply("""{"episodes":[{"id":"exact","index":5},{"id":"next","index":6}]}"""))
            assertEquals("exact", source.favoriteEpisodeVid("a", FavoriteEpisode("", 5)))
            assertEquals("/v1/hongguo/episodes/a", gateway.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
            assertEquals("page2", gateway.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.queryParameter("cursor"))
            gateway.enqueue(reply("""{"episodes":[{"id":"wrong","index":6}]}"""))
            assertNull(source.favoriteEpisodeVid("a", FavoriteEpisode("", 7)))
        }
    }

    @Test fun cloudOnlyPolicyDoesNotDependOnFavoriteCapabilityOrAThirdPartyLookalike() {
        MockWebServer().use { gateway ->
            assertTrue(adapter(gateway, true).usesHongguoCloudFavorites())
            assertFalse(adapter(gateway, false).usesHongguoCloudFavorites())
        }
    }

    private fun adapter(gateway: MockWebServer, builtin: Boolean = true) = ProtocolSource(
        SourceRecord(id = "hongguo", name = "Test", kind = if (builtin) SourceKind.GATEWAY else SourceKind.PROTOCOL,
            builtin = builtin, baseUrl = gateway.url("/").toString(), manifestJson = """{"id":"hongguo","capabilities":["play"]}"""),
        OkHttpClient(), "test-client",
    ) {}

    private fun reply(data: String) = MockResponse().setBody("""{"code":0,"data":$data}""")
}
