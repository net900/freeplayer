package cn.freeplayer.mini.feature.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeHandoffTest {
    private val handoff = EpisodeHandoff()
    private val next = EpisodeHandoff.Target("ep2", 2, 0, false)

    @Test fun repeatedReadyAfterSeekCannotCommitAnotherTransition() {
        handoff.begin(next, 100)
        assertNull(handoff.consume("episode-2"))
        assertTrue(handoff.arm(next, "episode-2"))
        assertSame(next, handoff.consume("episode-2"))
        repeat(10) { assertNull(handoff.consume("episode-2")) }
        assertNull(handoff.pending)
        assertFalse(handoff.timedOut(90_000))
    }

    @Test fun replacingRequestRejectsOldResolutionAndWrongMedia() {
        val previous = EpisodeHandoff.Target("ep1", 1, 500, true)
        handoff.begin(next, 0)
        handoff.begin(previous, 500)
        assertFalse(handoff.arm(next, "episode-2"))
        assertTrue(handoff.arm(previous, "episode-1"))
        assertNull(handoff.consume("episode-2"))
        assertNull(handoff.consume(null))
        assertSame(previous, handoff.consume("episode-1"))
    }

    @Test fun timeoutOrExitInvalidatesLateCallbacksAndRetainsRetryTarget() {
        handoff.begin(next, 12_000)
        handoff.arm(next, "episode-2")
        assertFalse(handoff.timedOut(26_999))
        assertTrue(handoff.timedOut(27_000))
        assertSame(next, handoff.cancel())
        assertNull(handoff.consume("episode-2"))
        assertFalse(handoff.arm(next, "episode-2"))
    }

    @Test fun stalePreloadIsNotPromotedAtTheRefreshBoundary() {
        assertTrue(EpisodeHandoff.usableUntil(0, 90_000))
        assertTrue(EpisodeHandoff.usableUntil(110_001, 90_000))
        assertFalse(EpisodeHandoff.usableUntil(110_000, 90_000))
        assertFalse(EpisodeHandoff.usableUntil(50_000, 90_000))
    }
}
