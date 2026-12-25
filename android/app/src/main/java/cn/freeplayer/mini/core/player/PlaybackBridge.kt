package cn.freeplayer.mini.core.player

import androidx.media3.exoplayer.ExoPlayer

/**
 * The single place the foreground background-playback service can reach the
 * Activity-owned player without moving the whole playback stack into a
 * MediaSessionService. All access happens on the main thread.
 */
object PlaybackBridge {
    private val observers = java.util.concurrent.CopyOnWriteArrayList<(ExoPlayer?) -> Unit>()

    @Volatile
    var player: ExoPlayer? = null
        set(value) {
            if (field === value) return
            field = value
            observers.forEach { observer -> observer(value) }
        }

    fun addPlayerObserver(observer: (ExoPlayer?) -> Unit) {
        observers.add(observer)
        observer(player)
    }

    fun removePlayerObserver(observer: (ExoPlayer?) -> Unit) {
        observers.remove(observer)
    }

    @Volatile
    var pausedByUser: Boolean = false

    @Volatile
    var title: String = ""

    @Volatile
    var subtitle: String = ""

    @Volatile
    var cover: String = ""

    @Volatile
    var sourceId: String = ""

    @Volatile
    var itemId: String = ""

    @Volatile
    var episodeId: String = ""

    @Volatile
    var episodeIndex: Int = 0

    /**
     * Set while an offline download is playing. The notification's content
     * intent must carry it, otherwise tapping the notification after the
     * Activity was destroyed resolves the (possibly expired) source URL
     * online instead of reopening the downloaded file.
     */
    @Volatile
    var downloadId: String = ""

    /** Needed when the foreground notification recreates a destroyed player. */
    @Volatile
    var contentType: String = ""

    @Volatile
    var albumId: String = ""
}