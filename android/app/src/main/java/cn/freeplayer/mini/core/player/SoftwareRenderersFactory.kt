@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package cn.freeplayer.mini.core.player

import android.content.Context
import android.os.Handler
import androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * MediaCodec first for normal playback. Only the explicit software-fallback
 * player uses this factory, and it puts the Apache-2.0 FFmpeg renderer ahead
 * of MediaCodec so 10-bit H.264 (High 10) can be decoded on devices whose
 * hardware decoder rejects it.
 */
class SoftwareRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_PREFER)
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
        val renderer = ExperimentalFfmpegVideoRenderer(
            allowedVideoJoiningTimeMs,
            eventHandler,
            eventListener,
            /* maxDroppedFramesToNotify= */ 0,
        )
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) {
            out.add(0, renderer)
        } else {
            out.add(renderer)
        }
    }
}