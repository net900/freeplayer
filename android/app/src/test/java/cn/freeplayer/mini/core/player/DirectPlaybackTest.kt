@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.source.LocalJsV2HttpPolicy
import cn.freeplayer.mini.core.source.decodeDirectPlay
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DirectPlaybackTest {
    @Test fun typedPlanSurvivesPrefetchAndMakesAProgressiveMp4SourceWithRangeSeek() = runBlocking<Unit> {
        val plan = plan()
        val selected = PlaybackEnvironment(org.robolectric.RuntimeEnvironment.getApplication()).chooseStream(plan, 480)!!
        assertEquals("480p", selected.label)
        val cache = FeedPlanCache(this)
        val warmed = cache.resolve("v2|item|ep|480") { FeedPlan(plan, selected) }
        val promoted = cache.resolve("v2|item|ep|480") { error("warm plan must not be reparsed") }
        assertSame(warmed, promoted)
        assertSame(plan, promoted.plan)
        val calls = mutableListOf<Request>()
        val media = DirectMedia(promoted.plan, promoted.stream, "direct|item|ep", fake(calls) { request ->
            when (request.header("Range")) {
                null -> reply(request, 200, byteArrayOf(1, 2, 3, 4, 5)).header("Set-Cookie", "must-not-leak=1")
                "bytes=2-" -> reply(request, 206, byteArrayOf(3, 4, 5)).header("Content-Range", "bytes 2-4/5")
                else -> error("Unexpected Range")
            }
        }) { NOW }
        val item = media.mediaSource().mediaItem
        assertEquals("direct|item|ep", item.mediaId)
        val config = item.localConfiguration!!
        assertEquals(LOW, config.uri.toString())
        assertEquals("video/mp4", config.mimeType)
        assertNull(config.drmConfiguration)
        assertTrue(config.subtitleConfigurations.isEmpty())
        assertTrue(calls.isEmpty()) // Merely building a source does not predownload the MP4.
        val data = media.dataSource()
        try {
            assertEquals(5L, data.open(DataSpec(config.uri)))
            val prefix = ByteArray(2)
            assertEquals(2, data.read(prefix, 0, 2))
            assertArrayEquals(byteArrayOf(1, 2), prefix)
        } finally { data.close() }
        try {
            assertEquals(3L, data.open(DataSpec(config.uri, 2, C.LENGTH_UNSET.toLong())))
            val suffix = ByteArray(3)
            assertEquals(3, data.read(suffix, 0, 3))
            assertArrayEquals(byteArrayOf(3, 4, 5), suffix)
            assertEquals(C.RESULT_END_OF_INPUT, data.read(suffix, 0, 3))
        } finally { data.close() }
        assertEquals(listOf(LOW, LOW), calls.map { it.url.toString() })
        assertTrue(calls.all { it.method == "GET" && it.header("Authorization") == null && it.header("Cookie") == null })
        assertThrows(IllegalArgumentException::class.java) {
            DirectMedia(promoted.plan, plan().streams.first(), "tampered", fake(calls) { error("unexpected call") })
        }
    }

    @Test fun redirectAndAccessDeniedAreTerminalWithoutAnAlternateRequest() {
        val calls = mutableListOf<Request>()
        val plan = plan()
        for (status in listOf(302, 307, 401, 403)) {
            calls.clear()
            val media = DirectMedia(plan, plan.streams.first(), "item", fake(calls) { request ->
                reply(request, status).header("Location", "http://127.0.0.1/relay")
            }) { NOW }
            val data = media.dataSource()
            val error = assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
                data.open(DataSpec(media.item.localConfiguration!!.uri))
            }
            assertEquals(status, error.responseCode)
            val playbackError = PlaybackException(null, error, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            assertFalse(PlaybackRefreshBudget().tryAcquireForMedia(plan.streams.first(), playbackError))
            assertEquals(1, calls.size)
            data.close()
        }
        val client = directMediaHttpClient()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertFalse(client.retryOnConnectionFailure)
        assertSame(Proxy.NO_PROXY, client.proxy)
        assertSame(CookieJar.NO_COOKIES, client.cookieJar)
        assertSame(Authenticator.NONE, client.authenticator)
        val unresolved = assertThrows(UnknownHostException::class.java) { client.dns.lookup("direct-fixture.invalid") }
        assertEquals("V2 fixture media is offline", unresolved.message)
    }

    @Test fun refusesExpiredOrUnvettedDataSpecsBeforeTransmissionAndAllowsOnlyOneExpiryRefresh() {
        val plan = plan()
        var now = NOW
        val calls = mutableListOf<Request>()
        val stream = plan.streams.first()
        val media = DirectMedia(plan, stream, "item", fake(calls) { error("unexpected call") }) { now }
        val data = media.dataSource()
        val spec = DataSpec(media.item.localConfiguration!!.uri)
        assertThrows(IOException::class.java) {
            data.open(spec.withAdditionalHeaders(mapOf("Cookie" to "must-not-leak")))
        }
        assertThrows(IOException::class.java) { data.open(DataSpec.Builder().setUri(LOW).build()) }
        now = plan.expiryEpochMs()
        val expired = assertThrows(DirectMediaExpired::class.java) { data.open(spec) }
        assertTrue(calls.isEmpty())
        val error = PlaybackException(null, expired, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        val budget = PlaybackRefreshBudget()
        assertTrue(budget.tryAcquireForMedia(stream, error))
        assertFalse(budget.tryAcquireForMedia(stream, error))
        assertFalse(FeedPlan(plan, stream).reusable(now))
    }

    @Test fun rangeRequestsTolerateClampedAndIgnoredOrigins() {
        val plan = plan()
        val cases = listOf(
            // Origin ignores Range and returns the whole file.
            Triple(200, null, byteArrayOf(1, 2, 3, 4, 5)),
            // Origin answers from zero instead of the requested offset.
            Triple(206, "BYTES  0 - 4 / 5", byteArrayOf(1, 2, 3, 4, 5)),
            // A proxy labels a partial body as 200 but keeps Content-Range.
            Triple(200, "bytes 2-4/5", byteArrayOf(3, 4, 5)),
            // A 206 without Content-Range still honors the requested start.
            Triple(206, null, byteArrayOf(3, 4, 5)),
        )
        cases.forEach { (status, contentRange, body) ->
            val media = DirectMedia(plan, plan.streams.first(), "item", fake(mutableListOf()) { request ->
                reply(request, status, body).apply {
                    if (contentRange != null) header("Content-Range", contentRange)
                }
            }) { NOW }
            val data = media.dataSource()
            try {
                assertEquals(3L, data.open(DataSpec(media.item.localConfiguration!!.uri, 2, 3)))
                val out = ByteArray(3)
                assertEquals(3, data.read(out, 0, 3))
                assertArrayEquals(byteArrayOf(3, 4, 5), out)
            } finally {
                data.close()
            }
        }
    }

    @Test fun cappedPartialRangesContinueTransparentlyAndReportContentLength() {
        val plan = plan()
        val total = ByteArray(10) { (it + 1).toByte() }
        val calls = mutableListOf<Request>()
        val media = DirectMedia(plan, plan.streams.first(), "item", fake(calls) { request ->
            when (request.header("Range")) {
                null -> reply(request, 206, total.copyOfRange(0, 4)).header("Content-Range", "bytes 0-3/10")
                "bytes=4-9" -> reply(request, 206, total.copyOfRange(4, 8)).header("Content-Range", "bytes 4-7/10")
                "bytes=8-9" -> reply(request, 206, total.copyOfRange(8, 10)).header("Content-Range", "bytes 8-9/10")
                else -> error("Unexpected Range")
            }
        }) { NOW }
        val data = media.dataSource() as DirectMediaDataSource
        try {
            assertEquals(10L, data.open(DataSpec(media.item.localConfiguration!!.uri)))
            assertEquals(10L, data.contentLength())
            val out = ByteArray(10)
            var offset = 0
            while (offset < out.size) {
                val read = data.read(out, offset, out.size - offset)
                if (read == C.RESULT_END_OF_INPUT) break
                offset += read
            }
            assertEquals(10, offset)
            assertArrayEquals(total, out)
            assertEquals(C.RESULT_END_OF_INPUT, data.read(out, 0, 1))
        } finally { data.close() }
        assertEquals(listOf(null, "bytes=4-9", "bytes=8-9"), calls.map { it.header("Range") })
    }

    @Test fun continuation200WithoutContentRangeSkipsToTheRequestedOffset() {
        val plan = plan()
        val total = ByteArray(10) { (it + 1).toByte() }
        val calls = mutableListOf<Request>()
        val media = DirectMedia(plan, plan.streams.first(), "item", fake(calls) { request ->
            when (request.header("Range")) {
                null -> reply(request, 206, total.copyOfRange(0, 4)).header("Content-Range", "bytes 0-3/10")
                "bytes=4-9" -> reply(request, 200, total)
                else -> error("Unexpected Range")
            }
        }) { NOW }
        val data = media.dataSource() as DirectMediaDataSource
        try {
            assertEquals(10L, data.open(DataSpec(media.item.localConfiguration!!.uri)))
            val out = ByteArray(10)
            var offset = 0
            while (offset < out.size) {
                val read = data.read(out, offset, out.size - offset)
                if (read == C.RESULT_END_OF_INPUT) break
                offset += read
            }
            assertEquals(10, offset)
            assertArrayEquals(total, out)
        } finally { data.close() }
        assertEquals(listOf(null, "bytes=4-9"), calls.map { it.header("Range") })
    }

    @Test fun emptyContinuation206WithoutContentRangeFailsWithoutLooping() {
        val plan = plan()
        val total = ByteArray(10) { (it + 1).toByte() }
        val calls = mutableListOf<Request>()
        val media = DirectMedia(plan, plan.streams.first(), "item", fake(calls) { request ->
            when (request.header("Range")) {
                null -> reply(request, 206, total.copyOfRange(0, 4)).header("Content-Range", "bytes 0-3/10")
                "bytes=4-9" -> reply(request, 206, ByteArray(0))
                else -> error("Unexpected Range")
            }
        }) { NOW }
        val data = media.dataSource()
        try {
            data.open(DataSpec(media.item.localConfiguration!!.uri))
            val out = ByteArray(10)
            var offset = 0
            assertThrows(IOException::class.java) {
                while (offset < out.size) {
                    val read = data.read(out, offset, out.size - offset)
                    if (read == C.RESULT_END_OF_INPUT) break
                    offset += read
                }
            }
        } finally { data.close() }
        assertEquals(listOf(null, "bytes=4-9"), calls.map { it.header("Range") })
    }

    @Test fun manifestMediaHeadersRideEveryRangeRequestAndHostFramingWins() {
        val headers = linkedMapOf(
            "Referer" to "https://source-fixture.invalid/",
            "Origin" to "https://source-fixture.invalid",
            "User-Agent" to "Browser/1.0",
            "Accept" to "*/*",
            "Range" to "bytes=0-0",
            "Accept-Encoding" to "gzip",
            "Host" to "wrong.invalid",
        )
        val decoded = decodeDirectPlay(JSONObject("""
            {"source":"v2","item_id":"item","episode_id":"ep","expires_at":4102444800,
             "decryption":{"location":"none","scheme":"none","required":false},
             "streams":[{"id":"low","url":"$LOW","quality":"480p","width":854,"height":480,
              "codec":"h264","container":"mp4","protocol":"http","mime_type":"video/mp4"}]}
        """), "v2", PlayRequest("item", "ep"), LocalJsV2HttpPolicy(setOf(ORIGIN)), NOW, mediaHeaders = headers)
        val total = ByteArray(10) { (it + 1).toByte() }
        val calls = mutableListOf<Request>()
        val media = DirectMedia(decoded, decoded.streams.first(), "item", fake(calls) { request ->
            when (request.header("Range")) {
                null -> reply(request, 206, total.copyOfRange(0, 4)).header("Content-Range", "bytes 0-3/10")
                "bytes=4-9" -> reply(request, 206, total.copyOfRange(4, 10)).header("Content-Range", "bytes 4-9/10")
                else -> error("Unexpected Range")
            }
        }) { NOW }
        val data = media.dataSource()
        try {
            assertEquals(10L, data.open(DataSpec(media.item.localConfiguration!!.uri)))
            val out = ByteArray(10)
            var offset = 0
            while (offset < out.size) {
                val read = data.read(out, offset, out.size - offset)
                if (read == C.RESULT_END_OF_INPUT) break
                offset += read
            }
            assertEquals(10, offset)
        } finally { data.close() }
        assertEquals(2, calls.size)
        calls.forEach { request ->
            assertEquals("https://source-fixture.invalid/", request.header("Referer"))
            assertEquals("https://source-fixture.invalid", request.header("Origin"))
            assertEquals("Browser/1.0", request.header("User-Agent"))
            assertEquals("*/*", request.header("Accept"))
            assertEquals("identity", request.header("Accept-Encoding"))
            assertFalse(request.header("Host") == "wrong.invalid")
        }
        assertEquals(listOf(null, "bytes=4-9"), calls.map { it.header("Range") })
    }

    @Test fun streamLevelDecryptionUsesTheSelectedStreamSpec() {
        val keyA = "00112233445566778899aabbccddeeff"
        val keyB = "ffeeddccbbaa99887766554433221100"
        val clear = """{"location":"none","scheme":"none","required":false}"""
        fun encrypted(key: String) =
            """{"location":"client","scheme":"cenc-ctr","algorithm":"cenc-aes-ctr","required":true,"key_hex":"$key","iv_size":8}"""
        val json = JSONObject("""
            {"source":"v2","item_id":"item","episode_id":"ep","expires_at":4102444800,
             "decryption":$clear,
             "streams":[
              {"id":"high","url":"$HIGH","quality":"720p","width":1280,"height":720,
               "codec":"h264","container":"mp4","protocol":"http","mime_type":"video/mp4",
               "decryption":${encrypted(keyA)}},
              {"id":"low","url":"$LOW","quality":"480p","width":854,"height":480,
               "codec":"h264","container":"mp4","protocol":"http","mime_type":"video/mp4",
               "decryption":${encrypted(keyB)}}]}
        """)
        val policy = LocalJsV2HttpPolicy(setOf(ORIGIN))
        val decoded = decodeDirectPlay(json, "v2", PlayRequest("item", "ep"), policy, NOW)
        assertEquals(keyA, decoded.streams[0].decryption?.keyHex)
        assertEquals(keyB, decoded.streams[1].decryption?.keyHex)
        assertFalse(decoded.decryption.required)
        val high = DirectMedia(decoded, decoded.streams[0], "item", fake(mutableListOf()) { error("unexpected") }) { NOW }
        val low = DirectMedia(decoded, decoded.streams[1], "item", fake(mutableListOf()) { error("unexpected") }) { NOW }
        assertTrue(high.dataSource() is CencMediaDataSource)
        assertTrue(low.dataSource() is CencMediaDataSource)
    }

    @Test fun cdnsMayLabelMp4BodiesWithGenericContentTypes() {
        listOf(null, "", "video/mp4", "application/octet-stream", "application/x-download", "binary/octet-stream")
            .forEach { assertTrue(mediaContentTypeAllowed(it)) }
        listOf("text/html", "text/plain", "application/json", "application/xhtml+xml")
            .forEach { assertFalse(mediaContentTypeAllowed(it)) }
    }

    private fun fake(calls: MutableList<Request>, response: (Request) -> Response.Builder): OkHttpClient =
        directMediaHttpClient().newBuilder().addInterceptor { chain ->
            calls += chain.request()
            response(chain.request()).build() // Never calls proceed, opens a socket, or uses system DNS.
        }.build()

    private fun reply(request: Request, status: Int, bytes: ByteArray = ByteArray(0)) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fake")
            .header("Content-Type", "video/mp4").body(bytes.toResponseBody())

    private fun plan(): MediaPlan = decodeDirectPlay(JSONObject("""
        {"source":"v2","item_id":"item","episode_id":"ep","expires_at":4102444800,
         "decryption":{"location":"none","scheme":"none","required":false},
         "streams":[
          {"id":"high","url":"$HIGH","quality":"720p","width":1280,"height":720,
           "codec":"h264","container":"mp4","protocol":"http","mime_type":"video/mp4"},
          {"id":"low","url":"$LOW","quality":"480p","width":854,"height":480,
           "codec":"h264","container":"mp4","protocol":"http","mime_type":"video/mp4"}]}
    """), "v2", PlayRequest("item", "ep"), LocalJsV2HttpPolicy(setOf(ORIGIN)), NOW)

    private companion object {
        const val NOW = 4_000_000_000_000L
        const val ORIGIN = "https://direct-fixture.invalid"
        const val HIGH = "$ORIGIN/media/high.mp4"
        const val LOW = "$ORIGIN/media/low.mp4"
    }
}
