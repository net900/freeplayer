package cn.freeplayer.mini.core.player

import androidx.media3.common.PlaybackException

/** Diagnostic hints only; these categories don't decide retries or change playback policy. */
enum class PlaybackHealth {
    NETWORK,
    DECODER,
    OTHER,
    NETWORK_STALL,
    BUFFERED_STALL,
    POSSIBLE_FREEZE;

    companion object {
        /** Accepts just a Media3 error code, never exception text or request metadata. */
        fun classify(errorCode: Int): PlaybackHealth = when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            -> NETWORK

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            -> DECODER

            else -> OTHER
        }

        internal const val STALL_THRESHOLD_MS = 3_000L
        internal const val LOW_BUFFER_MS = 1_000L
        internal const val ADEQUATE_BUFFER_MS = 2_000L
        internal const val RENDERER_BUFFER_MS = 5_000L
    }
}
