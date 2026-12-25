package cn.freeplayer.mini.core.net

import android.app.Application
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FeedbackServiceTest {
    @Test fun sendsOnlyTheDisclosedFieldsAndIgnoresCookies() = runBlocking {
        MockWebServer().use { server ->
            val service = FeedbackService(server.url("/feedback.php"))
            val confirmed = MockResponse().setResponseCode(201).setBody("""{"ok": true, "details": {"revision": 1.0E2}}""")
            server.enqueue(confirmed.addHeader("Set-Cookie", "mock=ignored; Path=/"))
            server.enqueue(confirmed)
            repeat(2) {
                assertEquals(FeedbackResult.SENT, service.send("  播放\n\"示例\"  ", "Mock TV", "1.0.0"))
                val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("POST", request.method)
                assertEquals("/feedback.php", request.path)
                assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
                val payload = JSONObject(request.body.readUtf8())
                assertEquals(setOf("message", "platform", "device", "version"), payload.keys().asSequence().toSet())
                assertEquals("播放\n\"示例\"", payload.getString("message"))
                assertEquals("android", payload.getString("platform"))
                assertEquals("Mock TV", payload.getString("device"))
                assertEquals("1.0.0", payload.getString("version"))
                assertNull(request.getHeader("Cookie"))
                assertNull(request.getHeader("Authorization"))
                assertNull(request.getHeader("X-Client-Id"))
            }
        }
    }

    @Test fun requiresSuccessStatusAndAnUnambiguousLiteralJsonBoolean() = runBlocking {
        MockWebServer().use { server ->
            val service = FeedbackService(server.url("/feedback.php"))
            val rejected = listOf(
                400 to """{"ok":true}""",
                204 to "",
                200 to "",
                200 to """{"ok":false}""",
                200 to """{"ok":"true"}""",
                200 to """{"ok":1}""",
                200 to """{"data":{"ok":true}}""",
                200 to """{'ok':true}""",
                200 to """{"ok":TRUE}""",
                200 to """{"ok":true,"ok":false}""",
                200 to """{"ok":true} trailing""",
                200 to """{"ok":true,"bad":"\x"}""",
            )
            for ((status, body) in rejected) {
                server.enqueue(MockResponse().setResponseCode(status).setBody(body))
                assertEquals("$status $body", FeedbackResult.NOT_CONFIRMED, service.send("mock", "device", "version"))
            }
            assertEquals(rejected.size, server.requestCount)
        }
    }

    @Test fun doesNotFollowRedirectsRetryOrAcceptOversizedReplies() = runBlocking {
        MockWebServer().use { server ->
            val service = FeedbackService(server.url("/feedback.php"))
            server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/not-feedback")))
            server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setChunkedBody("""{"ok":true}""" + " ".repeat(9_000), 512))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            repeat(4) {
                assertEquals(FeedbackResult.NOT_CONFIRMED, service.send("mock", "device", "version"))
                assertEquals(it + 1, server.requestCount)
            }
        }
    }

    @Test fun rejectsBlankOrOverLimitBeforeAnyRequest() = runBlocking {
        MockWebServer().use { server ->
            val service = FeedbackService(server.url("/feedback.php"))
            val limit = "🎬".repeat(MAX_FEEDBACK_CHARS)
            assertEquals(FeedbackResult.INVALID_MESSAGE, service.send("  \n  ", "device", "version"))
            assertEquals(FeedbackResult.INVALID_MESSAGE, service.send(limit + "剧", "device", "version"))
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            assertEquals(FeedbackResult.SENT, service.send(limit, "device", "version"))
            val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals(limit, JSONObject(request.body.readUtf8()).getString("message"))
        }
    }
}
