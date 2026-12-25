package cn.freeplayer.mini.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TimestampNormalizationTest {
    @Test
    fun normalizesUnixSecondsButLeavesMillisecondsAlone() {
        assertEquals(1_700_000_000_000L, normalizeEpochMs(1_700_000_000L))
        assertEquals(1_700_000_000_000L, normalizeEpochMs(1_700_000_000_000L))
        assertEquals(0L, normalizeEpochMs(0L))
        assertEquals(999_999_999L, normalizeEpochMs(999_999_999L))
    }
}
