package cn.freeplayer.mini.feature.together

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TogetherJoinTest {
    @Test fun codeAcceptsOnlyEightAsciiDigits() {
        assertEquals("00123456", roomCode(" 00123456 "))
        for (input in listOf("1234567", "123456789", "1234 5678", "Ⅷ1234567", "１２３４５６７８", "abcdefgh")) {
            assertNull(input, roomCode(input))
        }
    }

    @Test fun roomContentIdentifiersMustBePresentAndBounded() {
        assertTrue(validRoomContentId("series-1"))
        assertFalse(validRoomContentId(""))
        assertFalse(validRoomContentId("bad\nvalue"))
        assertFalse(validRoomContentId("a".repeat(257)))
    }
}
