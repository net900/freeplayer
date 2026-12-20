package cn.freeplayer.mini.core.update

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import cn.freeplayer.mini.MainActivity

/**
 * After a core/app update the process must die so the new binary/APK is used.
 * Setting an AlarmManager activity PendingIntent first lets the OS bring the
 * shell back after the process exit without needing a foreground Activity.
 */
object AppRelaunch {
    private const val RELAUNCH_RC = 413

    fun restart(context: Context, delayMs: Long = 1_200L) {
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val pending = PendingIntent.getActivity(
            context,
            RELAUNCH_RC,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarm = context.getSystemService(AlarmManager::class.java)
        if (alarm != null) {
            alarm.set(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + delayMs,
                pending,
            )
        }
        if (context is Activity) context.finishAffinity()
        Process.killProcess(Process.myPid())
    }
}

/** Best-effort relaunch after the package installer replaces the APK. */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_REPLACED) return
        if (intent.data?.schemeSpecificPart != context.packageName) return
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching { context.startActivity(launch) }
    }
}