package cn.freeplayer.mini.core.source

import androidx.media3.common.MimeTypes
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.net.PrivateNetworks
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.player.playAccessStatus
import cn.freeplayer.mini.core.player.isRetryablePlaybackFailure
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Exercises the complete local-JS adapter: JS contract + HTTP + DTO mapping. */
class LocalJsSourceHttpTest {
    private lateinit var server: MockWebServer
    private lateinit var adapter: LocalJsSource

    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader?.getResource(name)).readText()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val upstream = server.url("/").toString().trimEnd('/')
        val script = resource("sources_jiguang.js")
            .replace("https://hellociqryx6e.com", upstream)
        adapter = LocalJsSource(
            record = SourceRecord(
                id = "jiguang",
                name = "极光影院",
                kind = SourceKind.LOCAL_JS,
            ),
            script = script,
            http = OkHttpClient(),
            onRecordChanged = {},
        )
    }

    @After
    fun tearDown() {
        adapter.close()
        server.shutdown()
    }

    @Test
    fun heroUsesBannerEndpointAndKeepsBothArtworkRoles() = runBlocking {
        // The bundled script does not list hero in its original capability array.
        assertTrue(adapter.supports(Cap.HERO))
        server.enqueue(MockResponse().setBody("""{"data":{"items":[
            {"img":"https://img.test/wide.jpg","videoData":{"vodId":42,"vodName":"First","vodPic":"https://img.test/portrait.jpg"}},
            {"imgDay":"https://img.test/day.jpg","videoData":{"vodId":43,"vodName":"Second"}},
            {"img":"https://img.test/promo.jpg"}
        ]}}"""))
        val items = adapter.hero()
        val request = server.takeRequest()
        assertEquals("/api/mw-movie/anonymous/home/banner", request.requestUrl?.encodedPath)
        assertEquals("1", request.requestUrl?.queryParameter("clientType"))
        assertEquals(40, request.getHeader("sign")?.length)
        assertEquals(listOf("42", "43"), items.map { it.id })
        assertEquals("https://img.test/portrait.jpg", items.first().cover)
        assertEquals(listOf("https://img.test/wide.jpg", "https://img.test/day.jpg"),
            items.map { it.extraString("backdrop") })
    }

    @Test
    fun missingParserCannotAdvertiseHero() = runBlocking {
        val script = """var __FP_SOURCE = {api:1,id:'demo',name:'Demo',capabilities:['hero'],
            urls:{hero:function(){return '/unused';}}};"""
        LocalJsSource(adapter.record, script, OkHttpClient()) {}.use { source ->
            assertTrue(!source.supports(Cap.HERO))
            assertTrue(source.hero().isEmpty())
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun feedDetailEpisodesAndPlayMapToModels() = runBlocking {
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_feed.json")).setHeader("Content-Type", "application/json"))
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_detail.json")).setHeader("Content-Type", "application/json"))
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_play.json")).setHeader("Content-Type", "application/json"))

        assertEquals(true, adapter.capabilities.contains(Cap.FEED))
        assertEquals(true, adapter.capabilities.contains(Cap.PLAY))
        val page = adapter.feed("home", "", 12, true)
        assertTrue(page.items.size >= 10)
        val item = page.items.first()
        assertTrue(item.id.isNotEmpty())

        val episodes = adapter.episodes(item.id)
        assertEquals(1, episodes.episodes.size)
        val episode = episodes.episodes.first()
        assertTrue(episode.id.isNotEmpty())

        val plan = adapter.play(PlayRequest(item.id, episode.id, preview = true, maxHeight = 720))
        // Every rendition returned by the source stays selectable, highest first.
        assertEquals(listOf(1080, 720, 480), plan.streams.map { it.height })
        assertEquals("1080P", plan.bestStream?.quality)
        assertEquals(MimeTypes.APPLICATION_M3U8, plan.bestStream?.mimeType)
        assertTrue(plan.bestStream?.url?.startsWith("http") == true)
        assertEquals(episode.id, plan.episodeId)

        // Verify the host sent a signed request and kept the feed context.
        val first = server.takeRequest()
        assertTrue(first.path.orEmpty().contains("/anonymous/v1/home/all/list"))
        assertNotNull(first.getHeader("sign"))
        assertEquals(40, first.getHeader("sign")?.length)
        assertEquals("1", first.getHeader("client-type"))
        val second = server.takeRequest()
        assertTrue(second.path.orEmpty().contains("/anonymous/video/detail"))
        val third = server.takeRequest()
        assertTrue(third.path.orEmpty().contains("/anonymous/v2/video/episode/url"))
        assertTrue(third.path.orEmpty().contains("nid="))
    }

    @Test
    fun sourceFlagsDoNotDropOrReorderReturnedStreams() = runBlocking {
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_detail.json")))
        server.enqueue(MockResponse().setBody("""{"data":{"list":[
            {"url":"https://cdn.test/unknown", "flag":true,"resolution":1080},
            {"url":"https://cdn.test/ambiguous", "needLogin":"false","resolution":720},
            {"url":"https://cdn.test/conflict", "needLogin":false,"resolution":540},
            {"url":"https://cdn.test/conflict", "needLogin":true,"resolution":540},
            {"url":"https://cdn.test/public", "needLogin":false,"flag":false,"resolution":480}
        ]}}"""))
        val request = PlayRequest("item", "episode")
        val plan = adapter.play(request)
        assertEquals(listOf("https://cdn.test/unknown", "https://cdn.test/ambiguous",
            "https://cdn.test/conflict", "https://cdn.test/public"), plan.streams.map { it.url })
        assertEquals(listOf(1080, 720, 540, 480), plan.streams.map { it.height })

        server.enqueue(MockResponse().setBody("""{"data":{"list":[
            {"url":"https://cdn.test/high","needLogin":true,"resolution":1080},
            {"url":"https://cdn.test/unmarked","resolution":720}
        ]}}"""))
        val second = adapter.play(request)
        assertEquals(listOf("https://cdn.test/high", "https://cdn.test/unmarked"), second.streams.map { it.url })
        assertEquals("https://cdn.test/high", second.bestStream?.url)
    }

    @Test
    fun jiguangKeepsDistinctPlayableUrlsAndClassifiesOnlyRealHlsHints() = runBlocking {
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_detail.json")))
        server.enqueue(MockResponse().setBody("""{"data":{"list":[
            {"url":"https://cdn.test/opaque?quality=1","needLogin":false,"resolution":720,"mime_type":"Application/Vnd.Apple.MpegUrl; charset=utf-8"},
            {"url":"https://cdn.test/opaque?quality=2","needLogin":false,"resolution":720,"container":"hls"},
            {"url":"https://cdn.test/video.M3U8?v=1","needLogin":false,"resolution":720},
            {"url":"https://cdn.test/video.M3U8?v=1","resolution":720},
            {"url":"https://cdn.test/progressive?name=file.m3u8","needLogin":false,"resolution":480},
            {"url":"https://cdn.test/locked#open","needLogin":false,"resolution":1080},
            {"url":"https://CDN.test:443/locked#closed","needLogin":true,"resolution":1080},
            {"url":"file:///not-a-media-url","needLogin":false,"resolution":1080}
        ]}}"""))
        val streams = adapter.play(PlayRequest("item", "episode")).streams
        assertEquals(listOf("https://cdn.test/locked#open", "https://cdn.test/opaque?quality=1",
            "https://cdn.test/opaque?quality=2", "https://cdn.test/video.M3U8?v=1",
            "https://cdn.test/progressive?name=file.m3u8"), streams.map { it.url })
        assertEquals(listOf(1080, 720, 720, 720, 480), streams.map { it.height })
        assertEquals(listOf("", MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_M3U8, ""),
            streams.map { it.mimeType })
        assertEquals(2, server.requestCount) // No probe or alternate request for a direct-media choice.
    }

    @Test
    fun explicitAuthIsNotATransientOrEmptyPlanEvenWithoutAUrl() = runBlocking {
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_detail.json")))
        val request = PlayRequest("item", "episode")
        val responses = listOf(
            Triple(MockResponse().setBody("""{"data":{"list":[{"needLogin":true}]}}"""), null, SourceException.Kind.BUSINESS),
            Triple(MockResponse().setBody("""{"code":40100,"data":{"list":[]}}"""), 401, SourceException.Kind.BUSINESS),
            Triple(MockResponse().setResponseCode(401), 401, SourceException.Kind.HTTP),
            Triple(MockResponse().setResponseCode(403), 403, SourceException.Kind.HTTP),
            Triple(MockResponse().setBody("""{"code":40300,"data":{"list":[
                {"url":"https://cdn.test/public","needLogin":false}
            ]}}"""), 403, SourceException.Kind.BUSINESS),
        )
        for ((response, status, kind) in responses) {
            server.enqueue(response)
            val error = runCatching { adapter.play(request) }.exceptionOrNull() as SourceException
            assertEquals(status, error.playAccessStatus())
            assertEquals(kind, error.kind)
            assertTrue(!error.isRetryablePlaybackFailure())
        }
        assertEquals(1 + responses.size, server.requestCount)
    }

    @Test
    fun legacySingleUrlWithoutAuthFlagStillPlaysButIsNotMarkedPublic() = runBlocking {
        val script = """var __FP_SOURCE = {api:1,id:'demo',name:'Demo',upstream:'${server.url("/").toString().trimEnd('/')}',
            capabilities:['play'],urls:{play:function(){return '/play';}},
            parsePlay:function(){return {url:'https://cdn.test/legacy',name:'自动'};}};"""
        LocalJsSource(adapter.record, script, OkHttpClient()) {}.use { source ->
            server.enqueue(MockResponse().setBody("{}"))
            val stream = source.play(PlayRequest("item", "episode")).bestStream
            assertEquals("https://cdn.test/legacy", stream?.url)
            assertEquals(null, stream?.extra?.opt("need_login"))
        }
    }

    @Test
    fun localJsDuplicateUrlsKeepTheFirstEntryRegardlessOfAuthFlags() = runBlocking {
        val script = """var __FP_SOURCE = {api:1,id:'demo',name:'Demo',upstream:'${server.url("/").toString().trimEnd('/')}',
            capabilities:['play'],urls:{play:function(){return '/play';}},parsePlay:function(body){return JSON.parse(body);}};"""
        LocalJsSource(adapter.record, script, OkHttpClient()) {}.use { source ->
            server.enqueue(MockResponse().setBody("""{"streams":[
                {"url":"https://cdn.test/ambiguous","need_login":false},
                {"play_url":"https://cdn.test/ambiguous","extra":{"need_login":"false"}},
                {"url":"https://cdn.test/unmarked","extra":{"need_login":false}},
                {"url":"https://cdn.test/unmarked"},
                {"url":"https://cdn.test/flagged","extra":{"need_login":false},"need_login":true}
            ]}"""))
            val streams = source.play(PlayRequest("item", "episode")).streams
            assertEquals(listOf("https://cdn.test/ambiguous", "https://cdn.test/unmarked", "https://cdn.test/flagged"),
                streams.map { it.url })
        }
    }

    @Test
    fun playHttpFailureRemainsTransientAndAFreshPlanCanContainANewPublicUrl() = runBlocking {
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_detail.json")))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""{"code":200,"data":{"list":[
            {"url":"https://cdn.test/fresh","needLogin":false}
        ]}}"""))
        val request = PlayRequest("item", "episode")
        val error = runCatching { adapter.play(request) }.exceptionOrNull() as SourceException
        assertEquals(null, error.playAccessStatus())
        assertTrue(error.isRetryablePlaybackFailure())
        assertEquals("https://cdn.test/fresh", adapter.play(request.copy(skipWarm = true)).bestStream?.url)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun scriptHeadersCannotOverrideFramingAndMalformedUrlBecomesSourceError() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        val script = """var __FP_SOURCE = {api:1,id:'demo',name:'Demo',upstream:'$base',
            capabilities:['feed'],
            urls:{feed:function(){return '/feed';}},
            headers:function(){return {'X-Safe':'ok','Connection':'close','Host':'evil.test',
                'Content-Length':'999','Transfer-Encoding':'chunked','Upgrade':'websocket','X-Long':'${"a".repeat(5000)}'};},
            parseList:function(){return {items:[]};}};"""
        LocalJsSource(adapter.record, script, OkHttpClient()) {}.use { source ->
            server.enqueue(MockResponse().setBody("{}"))
            source.feed("home", "", 10, true)
            val request = server.takeRequest()
            assertEquals("ok", request.getHeader("X-Safe"))
            assertEquals(null, request.getHeader("X-Long"))
            assertTrue(request.requestUrl?.host != "evil.test")
            assertTrue(request.getHeader("Host")?.contains("evil") != true)
            assertTrue(request.getHeader("Connection") != "close")
        }
        val bad = """var __FP_SOURCE = {api:1,id:'demo',name:'Demo',capabilities:['feed'],
            urls:{feed:function(){return 'http://';}},parseList:function(){return {items:[]};}};"""
        LocalJsSource(adapter.record, bad, OkHttpClient()) {}.use { source ->
            val error = runCatching { source.feed("home", "", 10, true) }.exceptionOrNull() as SourceException
            assertEquals(SourceException.Kind.PARSE, error.kind)
        }
    }

    @Test
    fun playPlanKeepsSafeMediaHeadersFromTheScript() = runBlocking {
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_detail.json")))
        server.enqueue(MockResponse().setBody(resource("fixtures/jiguang_play.json")))
        val plan = adapter.play(PlayRequest("148717", "1337353"))
        assertTrue(plan.streams.isNotEmpty())
        assertTrue(plan.mediaHeaders["User-Agent"].orEmpty().isNotEmpty())
        assertTrue(plan.mediaHeaders["Referer"].orEmpty().endsWith("/"))
        assertTrue(plan.mediaHeaders["Origin"].orEmpty().isNotEmpty())
        assertEquals(null, plan.mediaHeaders["sign"])
        assertEquals(null, plan.mediaHeaders["deviceId"])
    }

    @Test
    fun publicScriptCannotTargetLoopbackOrPrivateNetworks() = runBlocking {
        val port = server.port
        val script = """var __FP_SOURCE = {api:1,id:'demo',name:'Demo',upstream:'https://example.invalid',
            capabilities:['feed'],urls:{feed:function(){return 'http://127.0.0.1:$port/secret';}},
            parseList:function(){return {items:[]};}};"""
        LocalJsSource(adapter.record, script, OkHttpClient()) {}.use { source ->
            val error = runCatching { source.feed("home", "", 10, true) }.exceptionOrNull() as SourceException
            assertEquals(SourceException.Kind.PARSE, error.kind)
        }
        assertEquals(0, server.requestCount)
        assertTrue(PrivateNetworks.isPrivateHost("127.0.0.1"))
        assertTrue(PrivateNetworks.isPrivateHost("10.1.2.3"))
        assertTrue(PrivateNetworks.isPrivateHost("169.254.169.254"))
        assertTrue(PrivateNetworks.isPrivateHost("100.64.0.1"))
        assertTrue(PrivateNetworks.isPrivateHost("::1"))
        assertTrue(PrivateNetworks.isPrivateHost("localhost"))
        assertTrue(PrivateNetworks.isPrivateHost("printer.local"))
        assertTrue(!PrivateNetworks.isPrivateHost("example.com"))
    }
}
