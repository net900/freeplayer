@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.Stream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackRecoveryTest {
    private fun http(status: Int, body: String = ""): PlaybackException {
        val response = HttpDataSource.InvalidResponseCodeException(
            status, null, null, emptyMap(), DataSpec.Builder().setUri("https://example.test/video").build(), body.toByteArray(),
        )
        return PlaybackException(null, IOException(response), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    @Test fun cdnStatusSurvivesNestedCausesWithoutLeakingTheUrl() {
        listOf(404, 408, 410, 416, 429, 502, 503).forEach { status ->
            val error = http(status)
            assertTrue(error.isRetryablePlaybackFailure())
            assertTrue(error.friendlyMessage().contains("HTTP $status"))
            assertFalse(error.friendlyMessage().contains("example.test"))
        }
        listOf(400, 401, 403, 451).forEach { assertFalse(http(it).isRetryablePlaybackFailure()) }
    }

    @Test fun wrappedTransportFailureIsDistinctFromMediaReadAndDoesNotExposeAddresses() {
        fun wrapped(cause: Throwable) = PlaybackException(null, IOException(cause), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        val privateText = "https://example.test/video?private=1"
        val timeout = wrapped(java.net.SocketTimeoutException(privateText))
        val dns = wrapped(java.net.UnknownHostException(privateText))
        val read = wrapped(IOException(privateText))
        val tls = wrapped(javax.net.ssl.SSLHandshakeException(privateText))
        val rejected = wrapped(DirectMediaRejected(privateText))
        assertTrue(timeout.isRetryablePlaybackFailure())
        assertTrue(dns.isRetryablePlaybackFailure())
        assertTrue(wrapped(java.net.SocketException()).isRetryablePlaybackFailure())
        assertFalse(read.isRetryablePlaybackFailure())
        assertFalse(tls.isRetryablePlaybackFailure())
        assertFalse(rejected.isRetryablePlaybackFailure())
        assertFalse(wrapped(http(403)).isRetryablePlaybackFailure())
        val messages = listOf(timeout, dns, read, tls, rejected).map { it.friendlyMessage() }
        assertEquals(5, messages.distinct().size)
        assertTrue(messages.none { it.contains("example.test") })
    }

    @Test fun retryOnlyTransientPlayerAndSourceErrors() {
        fun playback(code: Int) = PlaybackException(null, null, code).isRetryablePlaybackFailure()
        assertTrue(playback(PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE))
        assertTrue(playback(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertFalse(playback(PlaybackException.ERROR_CODE_IO_NO_PERMISSION))
        assertFalse(playback(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertTrue(SourceException("timeout", kind = SourceException.Kind.TIMEOUT).isRetryablePlaybackFailure())
        assertTrue(SourceException("upstream", 503, SourceException.Kind.HTTP).isRetryablePlaybackFailure())
        listOf(401, 403, 404).forEach {
            assertFalse(SourceException("gateway", it, SourceException.Kind.HTTP).isRetryablePlaybackFailure())
        }
        assertFalse(SourceException("login", 503, SourceException.Kind.BUSINESS).isRetryablePlaybackFailure())
        assertFalse(SourceException("cancel", kind = SourceException.Kind.NETWORK, cause = CancellationException()).isRetryablePlaybackFailure())
    }

    private fun stream(height: Int): Stream = Stream.from(JSONObject().apply {
        put("height", height)
        put("url", "https://cdn.test/$height")
    })

    @Test fun signedExpiryCanRefreshAPlanExactlyOnce() {
        val source = stream(480)
        val expired = http(403, "<Error><Code>RequestExpired</Code></Error>")
        val budget = PlaybackRefreshBudget()
        assertFalse(expired.isRetryablePlaybackFailure()) // No unconditional retry for other callers.
        assertTrue(expired.friendlyMessage().contains("过期"))
        assertTrue(budget.tryAcquireForMedia(source, expired))
        assertFalse(budget.tryAcquireForMedia(source, http(503)))
        assertFalse(budget.tryAcquireForMedia(source)) // Watchdog shares the budget.
        assertFalse(budget.tryAcquire()) // Neither does failed play-plan resolution.
        assertTrue(PlaybackRefreshBudget().tryAcquireForMedia(source, http(400, """{"code":"SignatureExpired"}""")))
    }

    @Test fun authAndAmbiguousForbiddenNeverRefreshOrConsumeTheBudget() {
        val source = stream(480)
        val budget = PlaybackRefreshBudget()
        listOf(
            http(401, """{"code":"RequestExpired"}"""),
            http(403),
            http(403, "<Error><Code>AccessDenied</Code><Message>ExpiredToken</Message></Error>"),
            http(403, """{"code":"Forbidden","message":"SignatureExpired"}"""),
            http(451),
        ).forEach { assertFalse(budget.tryAcquireForMedia(source, it)) }
        assertTrue(budget.tryAcquireForMedia(source, http(410)))
    }

    @Test fun sourceFlagsDoNotFilterQualitySelection() {
        val playback = PlaybackEnvironment(org.robolectric.RuntimeEnvironment.getApplication())
        val plan = MediaPlan.from(JSONObject("""{"streams":[
            {"url":"https://cdn.test/high","height":1080,"extra":{"need_login":true}},
            {"url":"https://cdn.test/mid","height":720},
            {"url":"https://cdn.test/low","height":480,"extra":{"need_login":false}},
            {"url":"https://cdn.test/smaller","height":360,"extra":{"need_login":false}}
        ]}"""))
        assertEquals(1080, playback.chooseStream(plan, 1080)?.height)
        assertEquals(720, playback.chooseStream(plan, 720)?.height)
        assertEquals(360, playback.chooseStream(plan, 400)?.height)
        assertEquals(1080, playback.chooseStream(plan, 240)?.height)
        assertEquals(720, playback.chooseStream(MediaPlan.from(JSONObject("""{"streams":[
            {"url":"https://cdn.test/unknown","height":720}
        ]}""")), 720)?.height)
    }

    @Test fun freshPlanFallbackSkipsFailedDecoderHeights() {
        val playback = PlaybackEnvironment(org.robolectric.RuntimeEnvironment.getApplication())
        val plan = MediaPlan.from(JSONObject("""{"streams":[
            {"url":"https://cdn.test/1080","height":1080},
            {"url":"https://cdn.test/720","height":720},
            {"url":"https://cdn.test/480","height":480}
        ]}"""))
        assertEquals(1080, playback.chooseStream(plan, 1080)?.height)
        assertEquals(720, playback.chooseStream(plan, 1080, setOf(1080))?.height)
        assertEquals(480, playback.chooseStream(plan, 1080, setOf(1080, 720))?.height)
        assertEquals(null, playback.chooseStream(plan, 1080, setOf(1080, 720, 480)))
    }

    @Test fun vvcPreviewFallsBackToDecodableHevc() {
        val playback = PlaybackEnvironment(org.robolectric.RuntimeEnvironment.getApplication())
        val cache = PlaybackEnvironment::class.java.getDeclaredField("cachedCodecs").apply { isAccessible = true }
        cache.set(playback, setOf("video/hevc"))
        assertFalse(playback.isCodecSupported("bytevc2"))
        assertTrue(playback.isCodecSupported("hevc"))
        val plan = MediaPlan.from(JSONObject("""{"streams":[
            {"url":"https://cdn.test/720","height":720,"codec":"bytevc2"},
            {"url":"https://cdn.test/1080","height":1080,"codec":"hevc"}
        ]}"""))
        assertEquals(1080, playback.chooseStream(plan, 720)?.height)
    }

    @Test fun aReplacementPlayerDoesNotReceiveAnotherBudget() {
        val budget = PlaybackRefreshBudget()
        assertTrue(budget.tryAcquire())
        repeat(3) { assertFalse(budget.tryAcquire()) }
        assertTrue(PlaybackRefreshBudget().tryAcquire())
    }

    @Test fun ipBoundForbiddenAllowsOneExtraRefreshAndExplainsTheMismatch() {
        val error = http(403, "the source ip is forbidden")
        assertTrue(error.isIpBoundForbidden())
        assertTrue(error.friendlyMessage().contains("不匹配"))
        assertFalse(error.isRetryablePlaybackFailure())
        val budget = PlaybackRefreshBudget()
        assertTrue(budget.tryAcquire())
        budget.allowExtraAttempt()
        assertTrue(budget.tryAcquire())
        assertFalse(budget.tryAcquire())
        assertTrue(isIpBoundMediaUrl("https://cdn.test/a.m3u8?whip=1.2.3.4"))
    }

    @Test fun networkHandoverAllowsOneForcedRefreshForAnIpBoundUrl() {
        val source = stream(480)
        val budget = PlaybackRefreshBudget()
        // A stale IP-bound URL may answer 403 without a provider expiry code.
        assertFalse(budget.tryAcquireForMedia(source, http(403)))
        val forced = PlaybackRefreshBudget()
        assertTrue(forced.tryAcquireForMedia(source, http(403), force = true))
        assertFalse(forced.tryAcquireForMedia(source, http(403), force = true))
        assertFalse(forced.tryAcquire())
        assertTrue(PlaybackRefreshBudget().tryAcquireForMedia(null, http(403), force = true))
    }
}
