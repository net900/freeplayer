package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Cap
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

class HongguoAvailabilityTest {
    @Test fun partialHongguoManifestCanProveRankWithoutStartupFetch() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway, """{"id":"hongguo","version":"2.1","capabilities":["play"]}""")
            assertFalse(source.supports(Cap.RANK))
            assertEquals(0, gateway.requestCount)
            gateway.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/v1/hongguo/rank" -> reply("""{"items":[]}""")
                    "/v1/hongguo/rank/meta" -> reply("""{"groups":[],"defaults":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            assertTrue(source.confirmRankAvailability())
            assertTrue(source.supports(Cap.RANK_META))
            assertTrue(source.confirmRankAvailability())
            assertEquals(2, gateway.requestCount)
            repeat(2) {
                val request = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("GET", request.method)
                assertNull(request.getHeader("Authorization"))
            }
        }
    }

    @Test fun metadataCannotEnableAnExplicitlyDisabledRankOrOtherSource() = runBlocking {
        MockWebServer().use { gateway ->
            val manifest = """{"id":"hongguo","version":"2.1","capabilities":["play"],"endpoints":{"rank":""}}"""
            val other = adapter(gateway, manifest, builtin = false)
            assertFalse(other.confirmRankAvailability())
            assertEquals(0, gateway.requestCount)
            val source = adapter(gateway, manifest)
            gateway.enqueue(reply("""{"groups":[]}"""))
            assertFalse(source.confirmRankAvailability())
            assertEquals("/v1/hongguo/rank/meta", checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS)).path)
        }
    }

    @Test fun relatedPlanAndAlbumUseKnownParametersAndPreserveTemplates() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway, """{"id":"hongguo","capabilities":["play"],"endpoints":{"album":"/season/{item_id}?album_id={album_id}","plan":"/recommend/{sid}"}}""")
            assertTrue(source.supports(Cap.ALBUM))
            assertTrue(source.supports(Cap.RELATED))
            gateway.enqueue(reply("""{"items":[{"id":"next-season","title":"Season 2"}]}"""))
            gateway.enqueue(reply("""{"items":[{"id":"related","title":"Related"}]}"""))
            assertEquals("next-season", source.album("a/b", "album & 2").items.single().id)
            assertEquals("related", source.related("a/b").items.single().id)
            val album = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS)).requestUrl!!
            assertEquals("/season/a%2Fb", album.encodedPath)
            assertEquals(listOf("album & 2"), album.queryParameterValues("album_id"))
            val plan = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS)).requestUrl!!
            assertEquals("/recommend/hongguo", plan.encodedPath)
            assertEquals("a/b", plan.queryParameter("item_id"))
            assertEquals("10", plan.queryParameter("scene"))
            assertEquals("detail_page_more_related", plan.queryParameter("from"))
            assertEquals("20", plan.queryParameter("limit"))
        }
    }

    @Test fun partialHongguoLoadsRealShelvesWithoutPromotingCapabilities() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway, """{"id":"hongguo","version":"1.0.3","capabilities":["feed","play"]}""")
            assertEquals(0, gateway.requestCount)
            assertTrue(source.canLoadWorkShelf(Cap.ALBUM))
            assertTrue(source.canLoadWorkShelf(Cap.RELATED))
            assertFalse(source.supports(Cap.ALBUM))
            assertFalse(source.supports(Cap.RELATED))
            gateway.enqueue(reply("""{"id":"current","extra":{"album_id":"collection & 2","multi_season":true}}"""))
            gateway.enqueue(reply("""{"items":[{"id":"current","title":"Current"},{"item_id":"sibling","title":"Other work"},{"id":"sibling","title":"Duplicate"},{"id":"malformed"}]}"""))
            gateway.enqueue(reply("""{"items":[{"id":"recommended","title":"Recommended"}]}"""))
            val albumId = source.seriesAlbumHint("current")
            assertEquals("collection & 2", albumId)
            assertEquals(listOf("sibling"), source.album("current", albumId).otherWorks("current").map { it.id })
            assertEquals(listOf("recommended"), source.related("current").otherWorks("current").map { it.id })
            assertFalse(source.supports(Cap.ALBUM))
            assertFalse(source.supports(Cap.RELATED))
            val requests = List(3) { checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS)) }
            requests.forEach { request ->
                assertEquals("GET", request.method)
                assertNull(request.getHeader("Authorization"))
                assertNull(request.getHeader("Cookie"))
            }
            assertEquals("/v1/hongguo/detail/current", requests[0].path)
            assertEquals("/v1/hongguo/album/current", requests[1].requestUrl!!.encodedPath)
            assertEquals("collection & 2", requests[1].requestUrl!!.queryParameter("album_id"))
            assertEquals("/v1/hongguo/plan?item_id=current&scene=10&from=detail_page_more_related&limit=20", requests[2].path)
        }
    }

    @Test fun optionalShelvesFailClosedWithoutRedirectsOrRequestsToLookalikeSources() = runBlocking {
        MockWebServer().use { gateway ->
            val partial = """{"id":"hongguo","capabilities":["play"]}"""
            val disabled = adapter(gateway, """{"id":"hongguo","endpoints":{"album":"","plan":""}}""")
            val wrongManifest = adapter(gateway, """{"id":"other","capabilities":["play"],"endpoints":{"plan":"/override"}}""")
            val external = adapter(gateway, partial, builtin = false)
            for (source in listOf(disabled, wrongManifest, external)) {
                assertFalse(source.canLoadWorkShelf(Cap.ALBUM))
                assertFalse(source.canLoadWorkShelf(Cap.RELATED))
                assertTrue(source.album("current").items.isEmpty())
                assertTrue(source.related("current").items.isEmpty())
            }
            assertEquals(0, gateway.requestCount)
            val source = adapter(gateway, partial)
            gateway.enqueue(MockResponse().setResponseCode(302).addHeader("Location", gateway.url("/redirected")))
            assertTrue(source.album("current").items.isEmpty())
            assertEquals(1, gateway.requestCount)
            gateway.enqueue(reply("""{"items":[{"id":"current","title":"Only current"}]}"""))
            assertTrue(source.album("current").otherWorks("current").isEmpty())
            gateway.enqueue(MockResponse().setResponseCode(404))
            assertTrue(source.related("current").items.isEmpty())
            assertEquals(3, gateway.requestCount)
        }
    }

    @Test fun statsKeepActualZeroUnknownAndEpisodeIdentitySeparate() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway, """{"id":"hongguo","capabilities":["stats"]}""")
            gateway.enqueue(reply("""{"stats":{"show":{"like_count":0,"favorite_count":null,"comment_count":"7","liked":false},"unavailable":{"error":"offline"}}}"""))
            val stats = source.stats(listOf("show", "unavailable"), "ep 2")
            assertEquals(setOf("show"), stats.keys)
            val row = stats.getValue("show")
            assertEquals(0L, row.likeCountOrNull)
            assertNull(row.favoriteCountOrNull)
            assertEquals(7L, row.commentCountOrNull)
            assertEquals(false, row.likedOrNull)
            val request = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS)).requestUrl!!
            assertEquals("show,unavailable", request.queryParameter("ids"))
            assertEquals("ep 2", request.queryParameter("vid"))
        }
    }

    @Test fun reactionsAndReviewsRespectEpisodeScope() = runBlocking {
        MockWebServer().use { gateway ->
            val source = adapter(gateway, """{"id":"hongguo","capabilities":["likes","favorites","comments"]}""")
            repeat(3) { gateway.enqueue(reply("{}")) }
            source.setLike("show", true, "ep2")
            source.setFavorite("show", true)
            source.comments("show", "ep1", kind = "review")
            val like = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/v1/hongguo/like", like.path)
            assertEquals("ep2", org.json.JSONObject(like.body.readUtf8()).getString("episode_id"))
            val favorite = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/v1/hongguo/favorite", favorite.path)
            assertFalse(org.json.JSONObject(favorite.body.readUtf8()).has("episode_id"))
            val review = checkNotNull(gateway.takeRequest(1, TimeUnit.SECONDS)).requestUrl!!
            assertEquals("/v1/hongguo/comments", review.encodedPath)
            assertEquals("ep1", review.queryParameter("episode_id"))
            assertEquals("review", review.queryParameter("kind"))
        }
    }

    private fun adapter(gateway: MockWebServer, manifest: String, builtin: Boolean = true) = ProtocolSource(
        SourceRecord(id = "hongguo", name = "Test", kind = if (builtin) SourceKind.GATEWAY else SourceKind.PROTOCOL,
            builtin = builtin, baseUrl = gateway.url("/").toString(), manifestJson = manifest),
        OkHttpClient(), "test-client",
    ) {}

    private fun reply(data: String) = MockResponse().setBody("""{"code":0,"data":$data}""")
}
