package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.feature.login.BrowserSmsLogin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSmsLoginTest {
    @Test fun builtInHongguoRepairsOnlyItsOwnLoginMethods() {
        val base = "http://127.0.0.1:9"
        val partial = """{"id":"hongguo","capabilities":["play"]}"""
        val builtin = source(base, partial)
        assertTrue(builtin.supports(Cap.AUTH))
        assertTrue(builtin.supportsBrowserSms)
        assertEquals(listOf("qrcode", "sms"), builtin.loginMethods)

        val thirdParty = source(base, partial, builtin = false)
        assertFalse(thirdParty.supports(Cap.AUTH))
        assertFalse(thirdParty.supportsBrowserSms)
        val mismatched = source(base, """{"id":"films","capabilities":["play"]}""")
        assertFalse(mismatched.supportsBrowserSms)
        val legacyThirdParty = source(base, """{"id":"films","capabilities":["auth"],"auth":{"methods":["sms","qr"]}}""", false)
        assertFalse(legacyThirdParty.supportsBrowserSms)
        assertEquals(listOf("sms", "qr"), legacyThirdParty.loginMethods)
        val optedIn = source(base, """{"id":"films","capabilities":["auth"],"auth":{"methods":["browser_sms"]}}""", false)
        assertTrue(optedIn.supportsBrowserSms)
    }

    @Test fun browserRequestsNeverSendOrRetainCredentials() = runBlocking {
        MockWebServer().use { gateway ->
            val adapter = source(gateway.url("/").toString(), """{"id":"hongguo","capabilities":["play"]}""")
            gateway.enqueue(response("""{"session_id":"mock & session","login_url":"https://verify.example/login","status":"new","expire_at":1797362247,"return_url":"freeplayer://login?status=confirmed","token":"ignore"}""")
                .addHeader("Set-Cookie", "not-a-real-cookie=ignore; Path=/"))
            gateway.enqueue(response("""{"status":"new","logged_in":true,"user":{"user_id":"ignore"}}"""))
            gateway.enqueue(response("""{"status":"confirmed","user_error":"lag","credentials":{"token":"ignore"},"user":{"user_id":"mock-user","user_name":"Mock"}}"""))
            gateway.enqueue(response("""{"logged_in":true,"user_id":"mock-user","credentials":{"token":"ignore"}}"""))
            val session = adapter.createSmsLogin()
            val request = gateway.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v1/hongguo/auth/sms/send", request.path)
            assertEquals("{}", request.body.readUtf8())
            assertEquals("1", request.getHeader("X-Source-Protocol"))
            assertEquals("mock-client", request.getHeader("X-Client-Id"))
            assertNull(request.getHeader("Authorization"))
            assertEquals(1797362247L, session.expireAt)
            assertEquals("https://verify.example/login", session.loginUrl)

            val waiting = adapter.smsLoginStatus(session.sessionId)
            assertFalse(waiting.confirmed)
            val status = gateway.takeRequest()
            assertEquals("GET", status.method)
            assertEquals("/v1/hongguo/auth/sms/status", status.requestUrl!!.encodedPath)
            assertEquals("mock & session", status.requestUrl!!.queryParameter("session_id"))
            assertNull(status.getHeader("Cookie"))
            assertNull(status.getHeader("Authorization"))

            val confirmed = adapter.smsLoginStatus(session.sessionId)
            assertTrue(confirmed.confirmed)
            assertEquals("mock-user", confirmed.user?.userId)
            assertFalse(adapter.account.loggedIn) // Only the active login owner can publish this result.
            assertEquals("mock-user", adapter.browserSmsAccount().userId)
            gateway.takeRequest()
            val account = gateway.takeRequest()
            assertEquals("/v1/hongguo/auth/me", account.path)
            assertNull(account.getHeader("Cookie"))
            assertNull(account.getHeader("Authorization"))
            assertEquals("""{"token":"not-a-real-credential","header":"Authorization"}""", adapter.record.credentialJson)
        }
    }

    @Test fun oldGatewayCodesAreRecognizedAndSessionIsNotRedirected() = runBlocking {
        MockWebServer().use { gateway ->
            val adapter = source(gateway.url("/").toString(), """{"id":"hongguo","capabilities":["auth"]}""")
            gateway.enqueue(MockResponse().setResponseCode(400).setBody("""{"code":40001,"message":"missing mobile"}"""))
            val old = runCatching { adapter.createSmsLogin() }.exceptionOrNull()
            assertTrue(BrowserSmsLogin.isOldGateway(checkNotNull(old)))
            gateway.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/not-the-gateway-endpoint"))
            val redirected = runCatching { adapter.smsLoginStatus("mock-session") }.exceptionOrNull() as SourceException
            assertEquals(302, redirected.code)
            assertEquals(2, gateway.requestCount)
        }
    }

    @Test fun validatesBrowserUrlAndTreatsReturnOnlyAsForegroundSignal() {
        assertEquals("https://verify.example/login?session=x", BrowserSmsLogin.safeUrl("https://verify.example/login?session=x"))
        for (value in listOf("http://verify.example", "//verify.example", "intent://verify.example", "https://name@verify.example",
            "https://verify.example\\@other.example", "https://127.0.0.1/login", "https://[::1]/login", "https://server.local", "https://verify.example:80", "https:///login", "https://verify.example\n/login")) {
            assertNull(value, BrowserSmsLogin.safeUrl(value))
        }
        assertTrue(BrowserSmsLogin.isReturn("android.intent.action.VIEW", "freeplayer", "login"))
        assertFalse(BrowserSmsLogin.isReturn("android.intent.action.VIEW", "freeplayer", "wrong"))
        assertFalse(BrowserSmsLogin.isReturn("android.intent.action.VIEW", "freeplayer", "user@login"))
        assertFalse(BrowserSmsLogin.isReturn("android.intent.action.MAIN", "freeplayer", "login"))
        assertEquals(0L, BrowserSmsLogin.sessionDuration(1_797_362_247L, 1_797_362_247_000L))
        assertEquals(1_000L, BrowserSmsLogin.sessionDuration(1_797_362_248_000L, 1_797_362_247_000L))
    }

    private fun source(base: String, manifest: String, builtin: Boolean = true) = ProtocolSource(
        SourceRecord(id = "hongguo", name = "Mock", kind = if (builtin) SourceKind.GATEWAY else SourceKind.PROTOCOL,
            builtin = builtin, baseUrl = base, manifestJson = manifest,
            credentialJson = """{"token":"not-a-real-credential","header":"Authorization"}"""),
        OkHttpClient(), "mock-client",
    ) {}

    private fun response(data: String) = MockResponse().setBody("""{"code":0,"data":$data}""")
}
