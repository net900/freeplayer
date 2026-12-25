package cn.freeplayer.mini.core.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDiagnosticsTest {
    private var now = 0L
    private val store = PlaybackDiagnosticStore { now }

    @Test fun `startup and rebuffer timings are distinct and latched only once`() {
        val tracker = store.track(PlaybackSurface.PLAYER)
        tracker.onFirstFrame() // Preload callbacks don't create snapshots.
        assertTrue(store.snapshot().isEmpty())

        tracker.begin()
        tracker.onBuffering(true)
        now = 350L
        tracker.onPrepared()
        now = 460L
        tracker.onFirstFrame()
        now = 600L
        tracker.onFirstFrame()
        tracker.onPrepared()
        tracker.onBuffering(true)
        now = 900L
        tracker.onBuffering(true)
        assertEquals(300L, store.snapshot().single().rebufferMs)
        tracker.onBuffering(false)
        now = 1_000L
        tracker.onBuffering(true)
        now = 1_120L
        tracker.end()
        now = 4_000L
        tracker.onDroppedFrames(10)

        val snapshot = store.snapshot().single()
        assertEquals(350L, snapshot.preparedMs)
        assertEquals(460L, snapshot.firstFrameMs)
        assertEquals(2, snapshot.rebufferCount)
        assertEquals(420L, snapshot.rebufferMs)
        assertEquals(0, snapshot.droppedFrames)
    }

    @Test fun `only the newest visible attempt per surface is retained`() {
        val firstFeed = store.track(PlaybackSurface.FEED)
        val nextFeed = store.track(PlaybackSurface.FEED)
        val player = store.track(PlaybackSurface.PLAYER)
        firstFeed.begin()
        firstFeed.onDroppedFrames(20)
        player.begin()
        player.onFallback()
        nextFeed.begin(prepared = true)
        nextFeed.onRetry()
        firstFeed.onDroppedFrames(90)
        firstFeed.onError(PlaybackHealth.OTHER)
        firstFeed.end()
        nextFeed.onDroppedFrames(3)

        val bySurface = store.snapshot().associateBy { it.surface }
        val feed = bySurface.getValue(PlaybackSurface.FEED)
        assertEquals(0L, feed.preparedMs)
        assertEquals(3, feed.droppedFrames)
        assertEquals(1, feed.retryCount)
        assertNull(feed.lastError)
        assertEquals(1, bySurface.getValue(PlaybackSurface.PLAYER).fallbackCount)
    }

    @Test fun `decoder names are returned from exact allowlist only`() {
        val tracker = store.track(PlaybackSurface.PLAYER)
        tracker.begin()
        tracker.onDecoderInitialized("OMX.qcom.video.decoder.avc")
        assertEquals("omx.qcom.video.decoder.avc", store.snapshot().single().codecIdentifier)
        assertEquals(PlaybackDecoderMode.HARDWARE, store.snapshot().single().decoderMode)
        tracker.onDecoderInitialized("c2.android.avc.decoder")
        assertEquals(PlaybackDecoderMode.SOFTWARE, store.snapshot().single().decoderMode)

        val rejected = listOf(
            null,
            "https://example.test/video.m3u8?token=private",
            "example.test",
            "omx.qcom.video.decoder.avc.hidden.id",
            "omx.qcom.video.decoder.avc/hidden",
            "omx.qcom.video.decoder.avc?cookie=hidden",
            "omx.qcom.video.decoder.avc\r\nAuthorization: private",
            "omx.qcom.video.decoder.avc ",
            "ｃ2.android.avc.decoder",
            "c2.private." + "a".repeat(10_000) + ".decoder",
        )
        for (name in rejected) {
            tracker.onDecoderInitialized(name)
            assertNull(store.snapshot().single().codecIdentifier)
            assertNull(store.snapshot().single().decoderMode)
        }
        tracker.onDecoderInitialized(null, software = true)
        assertNull(store.snapshot().single().codecIdentifier)
        assertEquals(PlaybackDecoderMode.SOFTWARE, store.snapshot().single().decoderMode)
    }

    @Test fun `metrics reject invalid inputs and saturate without overflow`() {
        val tracker = store.track(PlaybackSurface.PLAYER)
        tracker.begin()
        tracker.onSample(-1, 0, -1L, -1)
        tracker.onDroppedFrames(Int.MIN_VALUE)
        val initial = store.snapshot().single()
        assertNull(initial.width)
        assertNull(initial.height)
        assertNull(initial.bufferedAheadMs)
        assertNull(initial.supportedChoices)
        assertEquals(0, initial.droppedFrames)

        tracker.onSample(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE, Int.MAX_VALUE)
        tracker.onDroppedFrames(Int.MAX_VALUE)
        tracker.onDroppedFrames(Int.MAX_VALUE)
        now = Long.MAX_VALUE
        tracker.onFirstFrame()
        repeat(2_000) { tracker.onRetry() }
        val capped = store.snapshot().single()
        assertEquals(16_384, capped.width)
        assertEquals(16_384, capped.height)
        assertEquals(600_000L, capped.bufferedAheadMs)
        assertEquals(600_000L, capped.firstFrameMs)
        assertEquals(99, capped.supportedChoices)
        assertEquals(99_999, capped.droppedFrames)
        assertEquals(999, capped.retryCount)
    }

    @Test fun `only expected buffered playback with sustained lack of progress hints at freeze`() {
        val tracker = store.track(PlaybackSurface.FEED)
        tracker.begin()
        tracker.onFirstFrame()
        fun sample(expected: Boolean = true, advanced: Boolean? = false, ahead: Long = 5_000L) {
            tracker.onBuffering(false) // State sampling must not reset an ongoing freeze observation.
            tracker.onSample(bufferedAheadMs = ahead, playbackExpected = expected, positionAdvanced = advanced)
        }

        sample()
        now = 2_999L
        sample()
        assertNull(store.snapshot().single().lastStall)
        sample(advanced = true)
        now = 3_000L
        sample()
        now = 6_000L
        sample(expected = false)
        now = 10_000L
        sample(advanced = null)
        sample(ahead = 300L)
        assertNull(store.snapshot().single().lastStall)
        sample()
        now = 13_000L
        sample()
        assertEquals(PlaybackHealth.POSSIBLE_FREEZE, store.snapshot().single().lastStall)
    }

    @Test fun `a running timeline without new frames is distinct from startup with a full buffer`() {
        val tracker = store.track(PlaybackSurface.PLAYER)
        tracker.begin()
        tracker.onBuffering(true)
        now = 3_000L
        tracker.onSample(bufferedAheadMs = 6_000L, playbackExpected = true)
        assertEquals(PlaybackHealth.BUFFERED_STALL, store.snapshot().single().lastStall)
        tracker.onPrepared()
        tracker.onFirstFrame()
        val sample = {
            tracker.onSample(bufferedAheadMs = 4_000L, playbackExpected = true,
                positionAdvanced = true, framesAdvanced = false)
        }
        sample()
        now = 6_000L
        sample()
        assertEquals(PlaybackHealth.POSSIBLE_FREEZE, store.snapshot().single().lastStall)
    }

    @Test fun `low-buffer visible loading is distinct from decoder error`() {
        val tracker = store.track(PlaybackSurface.PLAYER)
        tracker.begin()
        tracker.onBuffering(true)
        now = 3_000L
        tracker.onSample(bufferedAheadMs = 500L, playbackExpected = false)
        tracker.onSample(bufferedAheadMs = 2_500L, playbackExpected = true)
        assertNull(store.snapshot().single().lastStall)
        tracker.onSample(bufferedAheadMs = 500L, playbackExpected = true)
        tracker.onError(PlaybackHealth.classify(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        val snapshot = store.snapshot().single()
        assertEquals(PlaybackHealth.NETWORK_STALL, snapshot.lastStall)
        assertEquals(PlaybackHealth.DECODER, snapshot.lastError)
        assertEquals(0, snapshot.rebufferCount)
    }
}
