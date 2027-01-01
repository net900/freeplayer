package cn.freeplayer.mini.core.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Scheduling seam so the countdown can be exercised in plain JVM unit tests. */
interface SleepScheduler {
    fun now(): Long
    fun postDelayed(runnable: Runnable, delayMs: Long)
    fun removeCallbacks(runnable: Runnable)
}

class HandlerSleepScheduler : SleepScheduler {
    private val handler = Handler(Looper.getMainLooper())

    override fun now(): Long = SystemClock.elapsedRealtime()

    override fun postDelayed(runnable: Runnable, delayMs: Long) {
        handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    override fun removeCallbacks(runnable: Runnable) {
        handler.removeCallbacks(runnable)
    }
}

/**
 * App-wide sleep timer. It lives in [cn.freeplayer.mini.AppContainer] so it
 * keeps counting down while the player/feed is open and closes the whole app
 * cleanly when it expires.
 */
class SleepTimer(
    private val scheduler: SleepScheduler,
    private val onExpired: () -> Unit = {},
) {
    data class State(val deadlineElapsedMs: Long? = null, val minutes: Int? = null) {
        val active: Boolean get() = deadlineElapsedMs != null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val expireTask = Runnable { expire() }

    val active: Boolean get() = _state.value.active

    fun start(minutes: Int) {
        if (minutes <= 0) {
            cancel()
            return
        }
        scheduler.removeCallbacks(expireTask)
        val delay = minutes.coerceAtMost(24 * 60).toLong() * 60_000L
        _state.value = State(scheduler.now() + delay, minutes)
        scheduler.postDelayed(expireTask, delay)
    }

    fun cancel() {
        scheduler.removeCallbacks(expireTask)
        if (_state.value.active || _state.value.minutes != null) {
            _state.value = State()
        }
    }

    /** Whole minutes left, rounded up; null when no timer is armed. */
    fun remainingMinutes(): Int? {
        val deadline = _state.value.deadlineElapsedMs ?: return null
        val remaining = (deadline - scheduler.now()).coerceAtLeast(0L)
        return ((remaining + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
    }

    private fun expire() {
        if (!_state.value.active) return
        _state.value = State()
        onExpired()
    }
}
