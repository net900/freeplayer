package cn.freeplayer.mini.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
    private class FakeScheduler : SleepScheduler {
        var now = 1_000L
        var task: Runnable? = null
        var delayMs: Long? = null
        var postCount = 0
        var removeCount = 0
        override fun now(): Long = now
        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            task = runnable
            this.delayMs = delayMs
            postCount++
        }
        override fun removeCallbacks(runnable: Runnable) {
            removeCount++
            if (task === runnable) task = null
        }
        fun fire() {
            val runnable = task ?: error("no scheduled task")
            task = null
            runnable.run()
        }
    }

    @Test
    fun startsCountsDownAndExpiresOnce() {
        val scheduler = FakeScheduler()
        var expired = 0
        val timer = SleepTimer(scheduler) { expired++ }
        assertFalse(timer.active)
        assertNull(timer.remainingMinutes())

        timer.start(30)
        assertTrue(timer.active)
        assertEquals(30, timer.state.value.minutes)
        assertEquals(30, timer.remainingMinutes())
        assertEquals(30L * 60_000L, scheduler.delayMs)

        scheduler.now += 10L * 60_000L
        assertEquals(20, timer.remainingMinutes())

        scheduler.now += 20L * 60_000L
        assertEquals(1, timer.remainingMinutes())
        scheduler.fire()
        assertEquals(1, expired)
        assertFalse(timer.active)
        assertNull(timer.state.value.minutes)
    }

    @Test
    fun cancelRemovesCallbackAndRescheduleReplacesOldTimer() {
        val scheduler = FakeScheduler()
        var expired = 0
        val timer = SleepTimer(scheduler) { expired++ }
        timer.start(15)
        timer.start(60)
        assertEquals(60, timer.state.value.minutes)
        assertEquals(60L * 60_000L, scheduler.delayMs)
        assertEquals(2, scheduler.postCount)
        assertTrue(scheduler.removeCount >= 1)

        timer.cancel()
        assertFalse(timer.active)
        assertNull(scheduler.task)
        timer.cancel()
        assertEquals(0, expired)

        timer.start(0)
        assertFalse(timer.active)
        timer.start(45)
        scheduler.fire()
        assertEquals(1, expired)
    }
}
