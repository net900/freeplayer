@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.download

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.feature.download.DownloadsActivity

/**
 * Foreground host for Media3's DownloadManager. It uses a dataSync service
 * type (not mediaPlayback): downloading must continue while the screen is off
 * or another app is in front, but it is not playing media.
 */
class OfflineDownloadService : DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.download_channel_name,
    R.string.download_channel_description,
) {

    override fun getDownloadManager(): DownloadManager =
        MiniApp.container(application).downloads.manager

    /**
     * Media3 normally delegates delay-until-Wi-Fi to an Android JobScheduler.
     * This app keeps the lightweight route: the AndroidX DownloadManager checks
     * Requirements itself, while the foreground service stays alive to resume
     * once Wi-Fi returns. No new scheduler component is added to the APK.
     */
    override fun getScheduler(): Scheduler = NoopScheduler

    override fun getForegroundNotification(
        downloads: List<Download>,
        notMetRequirements: Int,
    ): Notification =
        DownloadNotificationHelper(this, CHANNEL_ID).buildProgressNotification(
            this,
            R.drawable.ic_stat_player,
            contentIntent(),
            getString(R.string.download_notification_title),
            downloads,
            notMetRequirements,
        )

    private fun contentIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private object NoopScheduler : Scheduler {
        override fun schedule(
            requirements: Requirements,
            servicePackage: String,
            serviceAction: String,
        ): Boolean = true

        override fun cancel(): Boolean = true

        override fun getSupportedRequirements(requirements: Requirements): Requirements = requirements
    }

    companion object {
        const val CHANNEL_ID = "fp_offline_downloads"
        const val FOREGROUND_NOTIFICATION_ID = 4102
    }
}