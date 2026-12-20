package cn.freeplayer.mini.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TogetherSyncPolicyTest {
    @Test
    fun bufferingGuestIsNeverSeeked() {
        assertFalse(
            TogetherSyncPolicy.shouldSeek(
                ready = false,
                switching = false,
                driftMs = 20_000,
                viaRelay = false,
                nowMs = 100_000,
                lastSeekAtMs = 0,
            ),
        )
    }

    @Test
    fun smallLanJitterDoesNotSeek() {
        assertFalse(policy(drift = 3_999, relay = false, now = 100_000, last = 0))
        assertTrue(policy(drift = 4_001, relay = false, now = 100_000, last = 0))
    }

    @Test
    fun relayUsesLargerTolerance() {
        assertFalse(policy(drift = 5_500, relay = true, now = 100_000, last = 0))
        assertTrue(policy(drift = 6_500, relay = true, now = 100_000, last = 0))
    }

    @Test
    fun seeksAreRateLimited() {
        assertFalse(policy(drift = 8_000, relay = false, now = 102_000, last = 100_000))
        assertTrue(policy(drift = 8_000, relay = false, now = 104_000, last = 100_000))
    }

    private fun policy(drift: Long, relay: Boolean, now: Long, last: Long): Boolean =
        TogetherSyncPolicy.shouldSeek(
            ready = true,
            switching = false,
            driftMs = drift,
            viaRelay = relay,
            nowMs = now,
            lastSeekAtMs = last,
        )
}
