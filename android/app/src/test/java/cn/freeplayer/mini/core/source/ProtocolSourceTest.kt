package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.player.FeedPlan
import cn.freeplayer.mini.core.player.feedEpisodeId
import cn.freeplayer.mini.feature.home.channelPage
import cn.freeplayer.mini.feature.home.feedTabs
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProtocolSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var adapter: ProtocolSource

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        adapter = ProtocolSource(
            record = SourceRecord(
                id = "hongguo",
                name = "红果短剧",
                kind = SourceKind.GATEWAY,
                builtin = true,
                baseUrl = server.url("/").toString().trimEnd('/'),
            ),
            http = OkHttpClient(),
            clientId = "test-client",
            onRecordChanged = {},
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun catalogUsesDeclaredHeroRouteAndSkipsItWhenAbsent() = runBlocking {
        assertTrue(adapter.hero().isEmpty())
        assertEquals(0, server.requestCount)
        val manifest = """{"id":"films","capabilities":["hero"],"endpoints":{"hero":"/catalog/{sid}/slides"}}"""
        val source = ProtocolSource(adapter.record.copy(id = "films", manifestJson = manifest), OkHttpClient(), "test") {}
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"logged_in":false}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"items":[
            {"id":"m","title":"Movie","cover":"portrait","extra":{"backdrop":"wide"}}
        ]}}"""))
        assertTrue(source.init().isSuccess)
        val movie = source.hero().single()
        assertTrue(server.takeRequest().path.orEmpty().contains("/auth/me"))
        assertEquals("/catalog/films/slides", server.takeRequest().path)
        assertEquals("wide", movie.extraString("backdrop"))
    }

    @Test
    fun cachedManifestSkipsSourcesEndpointOnStartup() = runBlocking {
        val cached = ProtocolSource(
            record = SourceRecord(
                id = "hongguo",
                name = "红果短剧",
                kind = SourceKind.GATEWAY,
                builtin = true,
                baseUrl = server.url("/").toString().trimEnd('/'),
                manifestJson = """{"id":"hongguo","name":"红果短剧","version":"1.0.3",
                    "capabilities":["feed","detail","episodes","play"]}""",
            ),
            http = OkHttpClient(),
            clientId = "test-client",
            onRecordChanged = {},
        )
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"logged_in":false}}"""))
        assertTrue(cached.init().isSuccess)
        val request = server.takeRequest()
        assertFalse(request.path.orEmpty().contains("/sources"))
        assertTrue(request.path.orEmpty().contains("/auth/me"))
        assertTrue(cached.supports("play"))
    }

    @Test
    fun negotiatedChannelsSurviveRestartAndSendTheirActualRoutes() = runBlocking {
        var saved = adapter.record
        val client = OkHttpClient()
        val first = ProtocolSource(saved, client, "test-client") { saved = it }
        server.enqueue(MockResponse().setBody("""{"sources":[{"id":"hongguo","capabilities":["feed","ui","category"]}]}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"default_page":"home.feed","home_tabs":[
            {"key":"all","title":"推荐","channel":""},
            {"key":"display-id","title":"真人剧","channel":"src:42"},
            {"key":"tag-only","title":"古装","category_tag":"tag-7"},
            {"key":"duplicate","title":"重复","channel":"src:42"},
            {"key":"no-route","title":"无路由"},
            {"key":"private","title":"登录后查看","channel":"private","requires_auth":true}
        ]}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))
        first.init().getOrThrow()
        assertEquals(3, server.requestCount)
        assertEquals("/v1/sources", server.takeRequest().path)
        val ui = server.takeRequest()
        assertEquals("/v1/hongguo/ui", ui.path)
        assertTrue(ui.getHeader("X-Client-Pages").orEmpty().contains("home.feed"))
        server.takeRequest()

        val restarted = ProtocolSource(saved, client, "test-client") {}
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))
        restarted.init().getOrThrow()
        assertEquals(4, server.requestCount)
        assertTrue(server.takeRequest().path.orEmpty().endsWith("/auth/me"))
        val tabs = restarted.feedTabs("Fallback")
        assertEquals(listOf("推荐", "真人剧", "古装", "登录后查看"), tabs.map { it.title })
        assertTrue(tabs.last().requiresAuth)
        assertFalse(restarted.account.loggedIn)
        assertEquals("home.feed", restarted.uiManifest.defaultPage)
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"items":[{"id":"abc","description":"一段简介"}]}}"""))
        assertEquals("一段简介", restarted.channelPage(tabs[1], "", 12, true).items.single().description)
        val channel = checkNotNull(server.takeRequest().requestUrl)
        assertEquals("/v1/hongguo/feed", channel.encodedPath)
        assertEquals("src:42", channel.queryParameter("channel"))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"items":[]}}"""))
        restarted.channelPage(tabs[2], "next", 12, false)
        val category = checkNotNull(server.takeRequest().requestUrl)
        assertEquals("/v1/hongguo/category", category.encodedPath)
        assertEquals("tag-7", category.queryParameter("tag"))
        assertEquals("next", category.queryParameter("cursor"))
    }

    @Test
    fun oldGatewayCacheRepairsOnlyUiAndKeepsLastGoodChannelsWhenRefreshFails() = runBlocking {
        val manifest = """{"id":"hongguo","capabilities":["feed","ui_manifest"]}"""
        var saved = adapter.record.copy(manifestJson = manifest)
        val source = ProtocolSource(saved, OkHttpClient(), "test-client") { saved = it }
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"home_tabs":[{"title":"推荐"},{"title":"真人剧","channel":"42"}]}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))
        source.init().getOrThrow()
        assertEquals(2, server.requestCount)
        assertEquals("/v1/hongguo/ui", server.takeRequest().path)
        assertEquals("42", source.uiManifest.homeTabs.last().channel)
        assertTrue(saved.manifestJson.contains("home_tabs"))
        server.enqueue(MockResponse().setBody("""{"sources":[$manifest]}"""))
        server.enqueue(MockResponse().setBody("""{"code":50001,"message":"UI offline"}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))
        source.refreshManifest().getOrThrow()
        assertEquals("42", ProtocolSource(saved, OkHttpClient(), "test-client") {}.uiManifest.homeTabs.last().channel)
    }

    @Test
    fun emptyGatewayManifestCapabilitiesFallBackToDocumentedSet() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"sources":[{"id":"hongguo","name":"红果短剧","version":"1.0.3","capabilities":[]}]}"""
            ).setHeader("Content-Type", "application/json")
        )
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"navigation":[]}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"logged_in":false}}"""))
        assertTrue(adapter.init().isSuccess)
        assertTrue(adapter.supports("play"))
        assertTrue(adapter.supports("detail"))
        assertTrue(adapter.supports("episodes"))
        assertTrue(adapter.supports("comments"))
        assertTrue(adapter.supports("download"))
    }

    @Test
    fun partialBuiltInManifestRestoresFeedPlaybackAndHonorsExplicitRoutesOnly() = runBlocking {
        val manifest = """{"id":"hongguo","capabilities":["likes"],"endpoints":{
            "play":"/gateway/{sid}/resolve","episodes":"/gateway/{sid}/episodes/{item_id}",
            "rank":"/gateway/{sid}/top","calendar":""
        }}"""
        val source = ProtocolSource(adapter.record.copy(manifestJson = manifest), OkHttpClient(), "test") {}
        assertEquals(setOf(Cap.FEED, Cap.PLAY, Cap.DETAIL, Cap.EPISODES, Cap.DOWNLOAD, Cap.LIKE, Cap.RANK, Cap.AUTH), source.capabilities)
        assertTrue(source.supportsBrowserSms)
        assertEquals(listOf("qrcode", "sms"), source.loginMethods)
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"items":[
            {"item_id":"series-1","title":"短剧","episode_cnt":"24","vid":7703065456646556696},
            {"id":"series-2","episode_count":26,"episode_cnt":25,"vid":"other","extra":{"vid":"canonical"}},
            {"id":"series-3","episode_id":"alternate","extra":{"episode_cnt":"42"}}
        ]}}"""))
        val items = source.channelPage(source.feedTabs("推荐").single(), "", 12, true).items
        assertEquals("/v1/hongguo/feed", server.takeRequest().requestUrl?.encodedPath)
        assertEquals(listOf(24, 26, 42), items.map { it.episodeCount })
        assertEquals(listOf("7703065456646556696", "canonical", "alternate"), items.map { feedEpisodeId(source, it) })
        assertEquals(1, server.requestCount) // A feed video hint skips episode lookup.
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"streams":[
            {"url":"https://example.invalid/video.m3u8","quality":"720p","height":720}
        ]}}"""))
        val item = items.first()
        val requestedEpisode = feedEpisodeId(source, item)
        val mediaPlan = source.play(PlayRequest(item.id, requestedEpisode, preview = true, maxHeight = 720))
        val play = server.takeRequest()
        assertEquals("POST", play.method)
        assertEquals("/gateway/hongguo/resolve", play.path)
        val request = JSONObject(play.body.readUtf8())
        assertEquals("series-1", request.getString("item_id"))
        assertEquals("7703065456646556696", request.getString("episode_id"))
        assertTrue(request.getBoolean("preview"))
        assertEquals(720, request.getJSONObject("prefer").getInt("max_height"))
        assertEquals(requestedEpisode, FeedPlan(mediaPlan, checkNotNull(mediaPlan.bestStream), requestedEpisode).episodeId)

        val thirdParty = ProtocolSource(adapter.record.copy(kind = SourceKind.PROTOCOL, builtin = false,
            manifestJson = manifest), OkHttpClient(), "test") {}
        assertEquals(setOf(Cap.LIKE), thirdParty.capabilities)
    }

    @Test
    fun knownBuiltInLegacyRankUsesStandardRouteAndDoesNotBypassPermissionErrors() = runBlocking {
        val manifest = """{"id":"hongguo","version":"1.0.3","capabilities":["feed","play"]}"""
        val source = ProtocolSource(adapter.record.copy(manifestJson = manifest), OkHttpClient(), "test") {}
        assertTrue(source.supports(Cap.RANK))
        assertFalse(source.supports(Cap.RANK_META))
        assertFalse(source.supports(Cap.CATEGORY))
        server.enqueue(MockResponse().setBody("""{"data":{"items":[{"id":"a"}],"next":"opaque rank cursor"},"code":0}"""))
        val first = source.rank(limit = 24)
        assertEquals(listOf("a"), first.items.map { it.id })
        assertEquals("/v1/hongguo/rank?limit=24", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(403))
        val error = runCatching { source.rank(cursor = first.next, limit = 24) }.exceptionOrNull() as SourceException
        assertEquals(403, error.code)
        val second = checkNotNull(server.takeRequest().requestUrl)
        assertEquals("/v1/hongguo/rank", second.encodedPath)
        assertEquals("opaque rank cursor", second.queryParameter("cursor"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun onlyBuiltInKnownVersionOrExplicitRankRouteRepairsPartialManifests() = runBlocking {
        val partial = """{"id":"hongguo","version":"9.0.0","capabilities":["feed"],"endpoints":{"rank_meta":"/meta"}}"""
        val explicit = partial.replace("\"rank_meta\":\"/meta\"", "\"rank\":\"/gateway/{sid}/top\"")
        val blank = explicit.replace("9.0.0", "1.0.3").replace("/gateway/{sid}/top", "")
        val http = OkHttpClient()
        val unsupportedSources = listOf(
            adapter.record.copy(manifestJson = partial),
            adapter.record.copy(manifestJson = blank),
            adapter.record.copy(kind = SourceKind.PROTOCOL, builtin = false,
                manifestJson = explicit.replace("9.0.0", "1.0.3")),
        )
        for (record in unsupportedSources) {
            val source = ProtocolSource(record, http, "test") {}
            assertFalse(source.supports(Cap.RANK))
            val error = runCatching { source.rank() }.exceptionOrNull() as SourceException
            assertEquals(SourceException.Kind.UNSUPPORTED, error.kind)
        }
        assertEquals(0, server.requestCount)
        val routed = ProtocolSource(adapter.record.copy(manifestJson = explicit), http, "test") {}
        assertTrue(routed.supports(Cap.RANK))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"items":[]}}"""))
        assertTrue(routed.rank().items.isEmpty())
        assertEquals("/gateway/hongguo/top?limit=20", server.takeRequest().path)
    }

    @Test
    fun previewUsesActualEpisodeLookupWhenHintIsMissingAndDoesNotSuppressAuthFailure() = runBlocking {
        val source = ProtocolSource(adapter.record.copy(manifestJson = """{"id":"hongguo","capabilities":["feed"]}"""),
            OkHttpClient(), "test") {}
        val item = cn.freeplayer.mini.core.model.Item.minimal("series-9", "短剧")
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"episodes":[
            {"index":0}, {"episode_id":"episode-real","index":1}, {"id":"canonical","vid":"other","index":2}
        ],"next":"2"}}"""))
        assertEquals("episode-real", feedEpisodeId(source, item))
        assertEquals("/v1/hongguo/episodes/series-9", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(401))
        val failure = runCatching { feedEpisodeId(source, item) }.exceptionOrNull() as SourceException
        assertEquals(401, failure.code)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun initFeedDetailEpisodesPlayAndCapabilities() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"sources":[{"id":"hongguo","name":"红果短剧","version":"1.0.3",
                   "capabilities":["feed","detail","episodes","play","rank","auth","danmaku","comments","like","favorite","follow","reserve"],
                   "auth":{"methods":["qrcode"],"required":false},
                   "endpoints":{"feed":"/v1/{source_id}/feed","detail":"/v1/{sid}/detail/{item_id}"}}]}"""
            ).setHeader("Content-Type", "application/json")
        )
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"default_page":"home.feed","navigation":[]}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"logged_in":false}}"""))
        val result = adapter.init()
        assertTrue(result.isSuccess)
        // sources + ui + auth/me
        repeat(3) { server.takeRequest() }
        assertEquals("红果短剧", adapter.record.name)
        assertTrue(adapter.supports("danmaku"))
        assertTrue(adapter.supports("auth"))
        // On-device offline download is exposed for the built-in gateway even
        // when an older manifest omitted the optional capability token.
        assertTrue(adapter.supports("download"))

        server.enqueue(
            MockResponse().setBody(
                """{"code":0,"data":{"items":[{"id":"s1","title":"测试短剧","cover":"https://c/1.jpg",
                   "extra":{"vid":"ep1"},"episode_count":80}],"next":"2","total":80}}"""
            )
        )
        val page = adapter.feed("", "", 12, true)
        assertEquals(1, page.items.size)
        assertEquals("ep1", page.items[0].extraString("vid"))
        val feedRequest = server.takeRequest()
        assertEquals("test-client", feedRequest.getHeader("X-Client-Id"))
        assertTrue(feedRequest.path.orEmpty().startsWith("/v1/hongguo/feed"))

        server.enqueue(
            MockResponse().setBody(
                """{"code":0,"data":{"id":"s1","title":"测试短剧","description":"desc","episode_count":80}}"""
            )
        )
        val detail = adapter.detail("s1")
        assertEquals("测试短剧", detail.title)
        val detailRequest = server.takeRequest()
        assertEquals("/v1/hongguo/detail/s1", detailRequest.path)

        server.enqueue(
            MockResponse().setBody(
                """{"code":0,"data":{"episodes":[{"id":"e1","index":1,"title":"第1集"},{"id":"e2","index":2}],"next":"2"}}"""
            )
        )
        val episodes = adapter.episodes("s1")
        assertEquals(2, episodes.episodes.size)
        assertTrue(episodes.hasMore)

        server.enqueue(
            MockResponse().setBody(
                """{"code":0,"data":{"item_id":"s1","episode_id":"e1","next_episode_id":"e2",
                   "duration_ms":90000,"streams":[{"id":"h","quality":"720P","height":720,
                   "width":1280,"url":"https://cdn/1.m3u8","codec":"avc1","mime_type":"application/x-mpegURL"}]}}"""
            )
        )
        val plan = adapter.play(PlayRequest("s1", "e1", preview = true, maxHeight = 720))
        assertEquals("e2", plan.nextEpisodeId)
        assertEquals("720P", plan.bestStream?.quality)
        assertEquals(90000, plan.durationMs)

        // Business errors surface as SourceException with the upstream message.
        server.enqueue(MockResponse().setBody("""{"code":50010,"message":"暂不可用"}"""))
        val error = runCatching { adapter.detail("bad") }.exceptionOrNull()
        assertTrue(error is cn.freeplayer.mini.core.model.SourceException)
        assertTrue(error?.message.orEmpty().contains("暂不可用"))
    }
}
