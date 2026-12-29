package cn.freeplayer.mini.core.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalJsV2PolicyIntersectTest {
    @Test fun hostAllowlistWinsOverBroaderScriptPolicy() {
        val host = LocalJsV2HttpPolicy(
            allowedOrigins = setOf("https://api.example.com"),
            requestDomains = setOf("example.com"),
        )
        val script = LocalJsV2HttpPolicy(
            allowedOrigins = setOf("https://api.example.com", "https://evil.example.net"),
            requestDomains = setOf("example.com", "evil.example.net"),
        )
        val merged = host.intersect(script)
        assertTrue(merged.hostAllowed("api.example.com"))
        assertFalse(merged.hostAllowed("evil.example.net"))
    }

    @Test fun genericHostAcceptsScriptPolicyWithoutAllowAll() {
        val host = LocalJsV2HttpPolicy(allowedOrigins = emptySet())
        val script = LocalJsV2HttpPolicy(allowedOrigins = setOf("https://api.example.com"))
        val merged = host.intersect(script)
        assertTrue(merged.hostAllowed("api.example.com"))
        assertFalse(merged.hostAllowed("other.example.com"))
    }
}
