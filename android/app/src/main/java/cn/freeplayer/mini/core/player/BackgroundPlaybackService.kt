package cn.freeplayer.mini.core.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.feature.player.PlayerActivity

/**
 * Keeps the Activity-owned ExoPlayer alive and audible while the screen is off
 * or another app is in front. A platform MediaSession exposes lock-screen /
 * headset controls without pulling in media3-session (keeps the APK small).
 */
class BackgroundPlaybackService : Service() {

    private lateinit var session: MediaSession
    private val handler = Handler(Looper.getMainLooper())
    private var boundPlayer: ExoPlayer? = null
    private val playerObserver: (ExoPlayer?) -> Unit = { player ->
        // null means the Activity is releasing; service shutdown handles it.
        if (player != null) {
            bind(player)
            if (::session.isInitialized) updateSessionAndNotification()
        }
    }
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = updateSessionAndNotification()
        override fun onPlaybackStateChanged(playbackState: Int) = updateSessionAndNotification()
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        PlaybackBridge.addPlayerObserver(playerObserver)
        session = MediaSession(this, "FreePlayerMini").apply {
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS,
            )
            setPlaybackToLocal(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = stopPlayback()
                override fun onSeekTo(pos: Long) {
                    PlaybackBridge.player?.seekTo(pos)
                    updateSessionAndNotification()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                val player = PlaybackBridge.player
                if (player == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                bind(player)
                if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) pause() else play()
                startForegroundCompat()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopPlayback()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                val player = PlaybackBridge.player
                if (player == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                bind(player)
                pause()
                startForegroundCompat()
                return START_NOT_STICKY
            }
            ACTION_PLAY -> {
                val player = PlaybackBridge.player
                if (player == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                bind(player)
                play()
                startForegroundCompat()
                return START_NOT_STICKY
            }
        }
        val player = PlaybackBridge.player
        if (player == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        bind(player)
        updateSessionAndNotification()
        startForegroundCompat()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopPlayback()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        PlaybackBridge.removePlayerObserver(playerObserver)
        boundPlayer?.removeListener(listener)
        boundPlayer = null
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    private fun bind(player: ExoPlayer) {
        if (boundPlayer === player) return
        boundPlayer?.removeListener(listener)
        boundPlayer = player
        player.addListener(listener)
    }

    private fun play() {
        PlaybackBridge.player?.let { player ->
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
            PlaybackBridge.pausedByUser = false
        }
        updateSessionAndNotification()
    }

    private fun pause() {
        PlaybackBridge.player?.let { player ->
            player.pause()
            PlaybackBridge.pausedByUser = true
        }
        updateSessionAndNotification()
    }

    private fun stopPlayback() {
        PlaybackBridge.player?.let { player ->
            player.pause()
            PlaybackBridge.pausedByUser = true
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateSessionAndNotification() {
        val player = PlaybackBridge.player ?: return
        val state = when {
            player.playbackState == Player.STATE_ENDED -> PlaybackState.STATE_STOPPED
            !player.playWhenReady -> PlaybackState.STATE_PAUSED
            player.isPlaying -> PlaybackState.STATE_PLAYING
            player.playbackState == Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(state, player.currentPosition.coerceAtLeast(0), player.playbackParameters.speed)
                .build(),
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, PlaybackBridge.title.ifBlank { "FreePlayer Mini" })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "FreePlayer Mini")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, PlaybackBridge.subtitle)
                .build(),
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val player = PlaybackBridge.player
        val playing = player?.let {
            it.playWhenReady && it.playbackState != Player.STATE_ENDED
        } == true
        val toggle = if (playing) {
            notificationAction(android.R.drawable.ic_media_pause, "暂停", ACTION_TOGGLE)
        } else {
            notificationAction(android.R.drawable.ic_media_play, "播放", ACTION_TOGGLE)
        }
        val stop = notificationAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", ACTION_STOP)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_stat_player)
            .setContentTitle(PlaybackBridge.title.ifBlank { getString(R.string.app_name) })
            .setContentText(PlaybackBridge.subtitle.ifBlank { getString(R.string.background_playing) })
            .setContentIntent(contentIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(toggle)
            .addAction(stop)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1),
            )
            .build()
    }

    private fun notificationAction(icon: Int, title: String, action: String): Notification.Action =
        Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon),
            title,
            PendingIntent.getService(
                this,
                action.hashCode(),
                Intent(this, BackgroundPlaybackService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        ).build()

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(Router.EXTRA_SOURCE_ID, PlaybackBridge.sourceId)
            putExtra(Router.EXTRA_ITEM_ID, PlaybackBridge.itemId)
            putExtra(Router.EXTRA_EPISODE_ID, PlaybackBridge.episodeId)
            putExtra(Router.EXTRA_EPISODE_INDEX, PlaybackBridge.episodeIndex)
            putExtra(Router.EXTRA_TITLE, PlaybackBridge.title)
            putExtra(Router.EXTRA_COVER, PlaybackBridge.cover)
            if (PlaybackBridge.contentType.isNotEmpty()) {
                putExtra(Router.EXTRA_CONTENT_TYPE, PlaybackBridge.contentType)
            }
            if (PlaybackBridge.albumId.isNotEmpty()) {
                putExtra(Router.EXTRA_ALBUM_ID, PlaybackBridge.albumId)
            }
            if (PlaybackBridge.downloadId.isNotEmpty()) {
                putExtra(Router.EXTRA_DOWNLOAD_ID, PlaybackBridge.downloadId)
            }
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.background_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.background_channel_desc)
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val ACTION_TOGGLE = "cn.freeplayer.mini.action.TOGGLE"
        const val ACTION_STOP = "cn.freeplayer.mini.action.STOP"
        const val ACTION_PLAY = "cn.freeplayer.mini.action.PLAY"
        const val ACTION_PAUSE = "cn.freeplayer.mini.action.PAUSE"
        private const val CHANNEL_ID = "fp_playback"
        private const val NOTIFICATION_ID = 1101

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, BackgroundPlaybackService::class.java),
                )
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, BackgroundPlaybackService::class.java)) }
        }
    }
}