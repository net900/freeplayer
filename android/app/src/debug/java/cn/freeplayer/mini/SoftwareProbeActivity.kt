@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini

import android.app.Activity
import android.os.Bundle
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import cn.freeplayer.mini.core.player.PlaybackEnvironment

/** Debug-only probe: play one URL with the FFmpeg software renderer and log first frame. */
class SoftwareProbeActivity : Activity() {
    private var player: ExoPlayer? = null
    private var environment: PlaybackEnvironment? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url").orEmpty()
        if (url.isEmpty()) {
            finish()
            return
        }
        val pv = PlayerView(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        setContentView(pv)
        val container = (application as MiniApp).container
        Log.i("FP_SWPROBE", "decoderLoaded=${container.decoder.loadInstalled()}")
        val env = PlaybackEnvironment(this)
        environment = env
        val p = env.newPlayer(softwareDecoder = true)
        player = p
        pv.player = p
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                Log.i("FP_SWPROBE", "FIRST_FRAME")
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Log.i("FP_SWPROBE", "state=$playbackState")
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e("FP_SWPROBE", "error code=${error.errorCode} msg=${error.message}")
            }
        })
        p.setMediaItem(MediaItem.fromUri(url))
        p.prepare()
        p.playWhenReady = true
    }

    override fun onDestroy() {
        player?.release()
        player = null
        environment = null
        super.onDestroy()
    }
}
