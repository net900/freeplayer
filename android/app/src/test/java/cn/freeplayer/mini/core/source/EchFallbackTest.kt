package cn.freeplayer.mini.core.source

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EchFallbackTest {
    @After
    fun resetRoutes() {
        EchClient.clearRouteCache()
    }

    @Test
    fun gatewayPlainText502IsDetectedAsTransportFailure() {
        assertTrue(EchClient.isGatewayFailure(502, "doh resolution failed for thisav2.com".toByteArray()))
        assertTrue(EchClient.isGatewayFailure(502, "tcp connect: connection refused".toByteArray()))
        assertTrue(EchClient.isGatewayFailure(502, "dns_nxdomain: thisav2.com".toByteArray()))
        assertFalse(EchClient.isGatewayFailure(502, "<html>502 Bad Gateway</html>".toByteArray()))
        assertFalse(EchClient.isGatewayFailure(403, "doh resolution failed".toByteArray()))
        assertFalse(EchClient.isGatewayFailure(502, ByteArray(0)))
    }

    @Test
    fun failedEchRoutePrefersDirectUntilTtlExpires() {
        EchClient.clearRouteCache()
        assertFalse(EchClient.shouldPreferDirect("thisav2.com", now = 1_000L))
        EchClient.preferDirect("thisav2.com", now = 1_000L)
        assertTrue(EchClient.shouldPreferDirect("thisav2.com", now = 2_000L))
        assertTrue(EchClient.shouldPreferDirect("sub.thisav2.com", now = 2_000L))
        assertFalse(EchClient.shouldPreferDirect("thisav2.com", now = 601_001L))
        EchClient.preferEch("thisav2.com")
        assertFalse(EchClient.shouldPreferDirect("sub.thisav2.com", now = 2_000L))
    }
}
