package cn.freeplayer.mini.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedCleanControllerTest {
    private var playing = true
    private var timer: Runnable? = null
    private val renders = mutableListOf<Boolean>()
    private val idle = FeedCleanController(
        eligible = { playing },
        schedule = { task, delay ->
            assertEquals(4_000L, delay)
            check(timer == null)
            timer = task
        },
        cancel = { if (timer === it) timer = null },
        render = { renders.add(it) },
    )

    private fun expire() {
        val task = checkNotNull(timer)
        timer = null
        task.run()
    }

    @Test fun repeatedReadyDoesNotPostponeIdleAndPauseAlwaysRestores() {
        idle.refresh()
        val pending = timer
        repeat(10) { idle.refresh() }
        assertSame(pending, timer)
        expire()
        idle.refresh()
        assertTrue(idle.clean && timer == null)
        playing = false
        idle.refresh()
        assertEquals(listOf(true, false), renders)
        assertFalse(idle.clean)
    }

    @Test fun cancelledTimerCannotHideControlsAfterSwipeOrWhileHolding() {
        idle.refresh()
        val stale = checkNotNull(timer)
        idle.touch(true)
        idle.refresh()
        assertTrue(timer == null)
        idle.touch(false)
        stale.run()
        assertFalse(idle.clean)
        expire()
        idle.touch(true)
        assertFalse(idle.clean)
        idle.touch(false)
        idle.stop()
        assertTrue(timer == null)
        assertEquals(listOf(true, false), renders)
    }

    @Test fun expiryRechecksEligibilityAndStopIsIdempotent() {
        idle.refresh()
        playing = false
        expire()
        assertTrue(renders.isEmpty())
        playing = true
        idle.refresh()
        expire()
        idle.stop()
        idle.stop()
        assertEquals(listOf(true, false), renders)
    }
}
