package cn.freeplayer.mini.feature.download

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.ui.widget.FpDialog

/**
 * Downloads are explicit user intent, so they may run on mobile data. To avoid
 * surprising data charges, the very first mobile-data download shows one
 * warning; accepting it persists the choice and later downloads start directly.
 */
object MobileDownloadNotice {

    fun run(activity: Activity, settings: SettingsStore, action: () -> Unit) {
        val proceed = {
            ensureNotificationPermission(activity)
            action()
        }
        if (!settings.needsMobileDownloadNotice()) {
            proceed()
            return
        }
        FpDialog.confirm(
            activity,
            activity.getString(R.string.download_mobile_title),
            activity.getString(R.string.download_mobile_message),
            activity.getString(R.string.download_mobile_continue),
            onConfirm = {
                settings.markMobileDownloadNoticeSeen()
                proceed()
            },
        )
    }

    private fun ensureNotificationPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 902)
        }
    }
}