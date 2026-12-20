package cn.freeplayer.mini.core

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import cn.freeplayer.mini.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Minimal on-device crash recorder. The app is often tested on phones that are
 * not connected to a PC, so the last uncaught stack trace is persisted and can
 * be shared from About; no network or analytics are involved.
 */
object CrashLogger {
    private const val FILE = "last_crash.txt"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(app, error, thread.name)
            previous?.uncaughtException(thread, error)
        }
    }

    fun record(context: Context, error: Throwable, threadName: String = Thread.currentThread().name) {
        runCatching {
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val text = buildString {
                appendLine("time=$time")
                appendLine("version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} / API ${Build.VERSION.SDK_INT} / ${Build.SUPPORTED_ABIS.joinToString()}")
                appendLine("thread=$threadName")
                appendLine(Log.getStackTraceString(error))
            }
            File(context.filesDir, FILE).writeText(text)
        }
    }

    fun read(context: Context): String =
        runCatching { File(context.filesDir, FILE).takeIf { it.exists() }?.readText().orEmpty() }
            .getOrDefault("")

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}