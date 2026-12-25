package cn.freeplayer.mini.feature.player

import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.core.ui.Router
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class PlayerPipTest {
    @Test fun pausingDiscardsSpeculativeStandbyButNotOneOwnedByAHandoffOrPip() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        val intent = Intent(app, PlayerActivity::class.java).putExtra(Router.EXTRA_DOWNLOAD_ID, "isolated-preload-test")
        for ((handoffActive, pictureInPicture) in listOf(false to false, true to false, false to true)) {
            val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
            val activity = controller.get()
            val playerCalls = mutableListOf<String>()
            val standby = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, _ ->
                playerCalls.add(method.name)
                null
            } as ExoPlayer
            val handoff = ReflectionHelpers.getField<EpisodeHandoff>(activity, "handoff")
            if (handoffActive) handoff.begin(EpisodeHandoff.Target("next", 2, 0L, paused = false), 0L)
            try {
                ReflectionHelpers.setField(activity, "standby", standby)
                ReflectionHelpers.setField(activity, "standbyEpisodeId", "next")
                ReflectionHelpers.setField(activity, "standbyIsPreload", true)
                ReflectionHelpers.setField(activity, "pipMode", pictureInPicture)
                controller.pause()
                if (handoffActive || pictureInPicture) {
                    assertTrue(playerCalls.isEmpty())
                    assertTrue(ReflectionHelpers.getField(activity, "standbyIsPreload"))
                } else {
                    assertEquals(listOf("stop", "clearMediaItems"), playerCalls)
                    assertFalse(ReflectionHelpers.getField(activity, "standbyIsPreload"))
                }
            } finally {
                ReflectionHelpers.setField(activity, "standby", null)
                controller.stop().destroy()
            }
        }
    }

    @Test fun enteringPipAfterPauseKeepsPauseAndRepeatedCallbackIsIdempotent() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        val intent = Intent(app, PlayerActivity::class.java).putExtra(Router.EXTRA_DOWNLOAD_ID, "isolated-pip-test")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        var playWhenReady = false
        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> MediaItem.fromUri("https://example.invalid/video.mp4")
                "getPlaybackState" -> Player.STATE_BUFFERING
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> { playWhenReady = args?.firstOrNull() == true; null }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
        } as ExoPlayer
        try {
            ReflectionHelpers.setField(activity, "errorShown", false)
            ReflectionHelpers.setField(activity, "active", player)
            ReflectionHelpers.setField(activity, "userPaused", true)
            controller.pause()
            assertFalse(playWhenReady)
            val configuration = activity.resources.configuration
            activity.onPictureInPictureModeChanged(true, configuration)
            assertFalse(playWhenReady)
            playWhenReady = false
            activity.onPictureInPictureModeChanged(true, configuration)
            assertFalse(playWhenReady)
            // A playing player still continues in PiP when no pause was requested.
            ReflectionHelpers.setField(activity, "pipMode", false)
            ReflectionHelpers.setField(activity, "userPaused", false)
            activity.onPictureInPictureModeChanged(true, configuration)
            assertTrue(playWhenReady)
        } finally {
            ReflectionHelpers.setField(activity, "active", null)
            controller.stop().destroy()
        }
    }
}
