package cn.freeplayer.mini.core

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Low-volume cold-start markers for on-device measurement. No URLs, tokens or
 * user data are logged: only event names, monotonic elapsed milliseconds since
 * this process first touched the trace, and small counters/durations.
 * Tag `FPStartup`; see tools/android-startup-bench.sh.
 */
object StartupTrace {
    const val TAG = "FPStartup"
    private val startedAt = now()
    private val onceSeen = ConcurrentHashMap.newKeySet<String>()

    // Pure-JVM unit tests use android.jar stubs for SystemClock; fall back to
    // nanoTime there so instrumentation never breaks non-Robolectric tests.
    private fun now(): Long = runCatching { SystemClock.elapsedRealtime() }
        .getOrElse { System.nanoTime() / 1_000_000 }

    fun mark(event: String, detail: String = "") {
        val line = buildString {
            append(event)
            append(" at=")
            append(now() - startedAt)
            if (detail.isNotEmpty()) {
                append(' ')
                append(detail)
            }
        }
        runCatching { Log.i(TAG, line) }
    }

    /** Mark only the first occurrence per process (e.g. first_content, compile). */
    fun markOnce(event: String, detail: String = "") {
        if (onceSeen.add(event)) mark(event, detail)
    }
}
