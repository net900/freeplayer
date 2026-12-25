package cn.freeplayer.mini.core.net

import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProtocolClientSecurityTest {
    private lateinit var server: MockWebServer
    private lateinit var other: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
        other = MockWebServer().also { it.start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
        other.shutdown()
    }

    @Test
    fun manifestRouteCannotEscapeGatewayOrigin() = runBlocking {
        val client = ProtocolClient(
            baseUrl = server.url("/").toString(),
            clientId = "test",
            http = OkHttpClient(),
            routes = mapOf("meta" to other.url("/collect").toString()),
            credentialHeader = "X-Token",
            credentialToken = "secret",
        )
        val error = runCatching { client.meta() }.exceptionOrNull() as SourceException
        assertEquals(SourceException.Kind.PARSE, error.kind)
        assertEquals(0, server.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun redirectIsNotFollowedAndCustomCredentialDoesNotLeak() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/steal").toString()))
        val client = ProtocolClient(
            baseUrl = server.url("/").toString(),
            clientId = "test",
            http = OkHttpClient(),
            credentialHeader = "X-Token",
            credentialToken = "secret",
        )
        val error = runCatching { client.meta() }.exceptionOrNull() as SourceException
        assertEquals(SourceException.Kind.HTTP, error.kind)
        assertEquals(302, error.code)
        val request = server.takeRequest()
        assertEquals("secret", request.getHeader("X-Token"))
        assertEquals(0, other.requestCount)
    }

    @Test
    fun secureAndPathScopedCookiesAreNotReplayed() = runBlocking {
        server.enqueue(
            MockResponse()
                .addHeader("Set-Cookie", "secure=1; Secure; Path=/")
                .addHeader("Set-Cookie", "scoped=1; Path=/other")
                .addHeader("Set-Cookie", "ok=1; Path=/v1/meta")
                .setBody("""{"code":0,"data":{"n":1}}"""),
        )
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"n":2}}"""))
        val client = ProtocolClient(
            baseUrl = server.url("/").toString(),
            clientId = "test",
            http = OkHttpClient(),
        )
        client.meta()
        client.meta()
        server.takeRequest()
        val second = server.takeRequest()
        val cookie = second.getHeader("Cookie")
        assertEquals("ok=1", cookie)
    }

    @Test
    fun baseUrlWithCredentialsIsRejected() {
        val error = runCatching {
            ProtocolClient("http://user:pass@example.com", "test", OkHttpClient())
        }.exceptionOrNull()
        assertTrue(error is SourceException)
        assertNull(server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS))
    }
}
