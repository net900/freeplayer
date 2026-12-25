package cn.freeplayer.mini.core.source

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HongguoQrPolicyTest {
    @Test fun statusAndTextFieldsAcceptNumericJsonLikeTheGateway() {
        val data = JSONObject("""{"status":3,"error_code":0,"token":"tok","redirect_url":"/passport/sso/finish"}""")
        assertEquals("3", HongguoQrPolicy.text(data, "status"))
        assertEquals("3", HongguoQrPolicy.normalizeStatus(" 3 "))
        assertEquals("confirmed", HongguoQrPolicy.normalizeStatus("Confirmed"))
        assertEquals("tok", HongguoQrPolicy.text(data, "token"))
    }

    @Test fun trustedQrHostsCoverPassportAndByteDanceRedirectSubdomains() {
        for (host in listOf("hongguoduanju.com", "www.hongguoduanju.com", "m.hongguoduanju.com",
            "security.snssdk.com", "snssdk.com", "api5-normal-lq.fqnovel.com")) {
            assertTrue(host, HongguoQrPolicy.isTrustedHost(host))
        }
        for (host in listOf("evil.example", "hongguoduanju.com.evil.example", "notsnssdk.com", "")) {
            assertFalse(host, HongguoQrPolicy.isTrustedHost(host))
        }
    }

    @Test fun cookieDomainRulesKeepPassportAndSnssdkCookiesOnlyForMatchingHosts() {
        assertEquals("hongguoduanju.com", HongguoQrPolicy.cookieDomainKey("www.hongguoduanju.com", null))
        assertEquals("hongguoduanju.com", HongguoQrPolicy.cookieDomainKey("hongguoduanju.com", ".hongguoduanju.com"))
        assertEquals("security.snssdk.com", HongguoQrPolicy.cookieDomainKey("security.snssdk.com", null))
        assertEquals("security.snssdk.com", HongguoQrPolicy.cookieDomainKey("security.snssdk.com", ".snssdk.com"))
        assertNull(HongguoQrPolicy.cookieDomainKey("hongguoduanju.com", ".evil.example"))
        assertEquals("api5-normal-lq.fqnovel.com", HongguoQrPolicy.cookieDomainKey("api5-normal-lq.fqnovel.com", null))
    }

    @Test fun tokenFallsBackToSessionCookieInStablePriorityOrder() {
        val all = linkedMapOf("sid_guard" to "guard", "sid_tt" to "sidtt", "sessionid" to "sid")
        assertEquals("sid", HongguoQrPolicy.tokenFromCookie(all))
        assertEquals("sidtt", HongguoQrPolicy.tokenFromCookie(mapOf("sid_guard" to "guard", "sid_tt" to "sidtt")))
        assertEquals("guard", HongguoQrPolicy.tokenFromCookie(mapOf("sid_guard" to "guard")))
        assertEquals("", HongguoQrPolicy.tokenFromCookie(emptyMap()))
    }
}
