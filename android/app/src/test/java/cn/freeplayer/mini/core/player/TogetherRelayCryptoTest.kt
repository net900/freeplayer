package cn.freeplayer.mini.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TogetherRelayCryptoTest {
    @Test
    fun sealRoundTripsForTheSameRoomOnly() {
        val payload = """{"type":"state","title":"测试"}"""
        val envelope = TogetherRelayCrypto.seal("12345678", payload)!!
        assertTrue(envelope.startsWith("v2:"))
        assertFalse(envelope.contains("测试"))
        assertEquals(payload, TogetherRelayCrypto.open("12345678", envelope))
        assertNull(TogetherRelayCrypto.open("87654321", envelope))
        val tampered = envelope.dropLast(2) + if (envelope.takeLast(2).startsWith("A")) "BB" else "AA"
        assertNull(TogetherRelayCrypto.open("12345678", tampered))
    }

    @Test
    fun topicsAreStableAndDoNotExposeTheRoomCode() {
        val state = TogetherRelayCrypto.stateTopic("12345678")
        val presence = TogetherRelayCrypto.presenceTopic("12345678")
        assertFalse(state.contains("12345678"))
        assertFalse(presence.contains("12345678"))
        assertEquals(state, TogetherRelayCrypto.stateTopic("12345678"))
        assertTrue(state != TogetherRelayCrypto.stateTopic("87654321"))
        assertTrue(state.startsWith("fpmini/v2/"))
    }
}
