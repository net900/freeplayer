package cn.freeplayer.mini.core.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.storage.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedPlaybackControllerTest {
    private val calls = ConcurrentLinkedQueue<String>()
    private val source = object : SourceAdapter {
        override val record = SourceRecord("hongguo", "红果", SourceKind.GATEWAY)
        override val manifest = null
        override val account = AccountUser.GUEST
        override val uiManifest = UIManifest.EMPTY
        override val capabilities = emptySet<String>()
        override suspend fun init() = Result.success(Unit)
        override suspend fun play(request: PlayRequest): MediaPlan {
            calls.add(request.itemId)
            if (request.itemId == "login") throw SourceException("请登录", 40100)
            throw SourceException("超时", kind = SourceException.Kind.TIMEOUT)
        }
    }

    @Test fun firstFrameRequiresTheSameMediaAndBoundOutputThenResetsOnRebindAndRetry() {
        val oldHolder = Any()
        val newHolder = Any()
        val frame = FeedFirstFrame<Any>("media-1")
        frame.bind(oldHolder, 20)
        assertFalse(frame.confirmOnOutput(oldHolder, "media-1")) // No renderer evidence, regardless of READY.
        frame.onAnalyticsFrame("stale-media", 21)
        assertFalse(frame.confirmOnOutput(oldHolder, "media-1"))
        frame.onAnalyticsFrame("media-1", 21)
        assertFalse(frame.rendered) // Analytics alone may report an obsolete/placeholder output.
        assertFalse(frame.confirmOnOutput(newHolder, "media-1"))
        frame.onAnalyticsFrame("media-1", 21)
        assertFalse(frame.confirmOnOutput(oldHolder, "stale-media"))
        frame.onAnalyticsFrame("media-1", 22)
        assertTrue(frame.confirmOnOutput(oldHolder, "media-1"))
        assertTrue(frame.rendered)
        frame.onAnalyticsFrame("media-1", 23)
        assertFalse(frame.confirmOnOutput(oldHolder, "media-1")) // Deliver once per attachment.

        frame.unbind()
        assertFalse(frame.rendered)
        frame.bind(newHolder, 30)
        frame.onAnalyticsFrame("media-1", 29)
        assertFalse(frame.confirmOnOutput(newHolder, "media-1"))
        frame.onAnalyticsFrame("media-1", 31)
        assertTrue(frame.confirmOnOutput(newHolder, "media-1"))

        val retry = FeedFirstFrame<Any>("media-2")
        retry.bind(newHolder, 40)
        retry.onAnalyticsFrame("media-1", 41)
        assertFalse(retry.confirmOnOutput(newHolder, "media-2"))
        retry.onAnalyticsFrame("media-2", 42)
        retry.unbind() // Release before the output callback is delivered.
        assertFalse(retry.confirmOnOutput(newHolder, "media-2"))
    }

    @Test fun swipeSilencesPlaybackWithoutResumingAUserPausedCard() {
        val intent = FeedPlayIntent(requested = true)
        assertTrue(intent.shouldPlay(active = true, scrollSuspended = false))
        assertFalse(intent.shouldPlay(active = true, scrollSuspended = true))
        assertTrue(intent.shouldPlay(active = true, scrollSuspended = false)) // Drag canceled on the same card.
        assertFalse(intent.shouldPlay(active = false, scrollSuspended = false)) // Warm card stays silent.
        intent.requested = false
        assertFalse(intent.shouldPlay(active = true, scrollSuspended = true))
        assertFalse(intent.shouldPlay(active = true, scrollSuspended = false)) // User pause survives the drag.
    }

    @Test fun feedLookAheadBoundsDecodersAndPlanOnlyNeighbors() {
        val lowRam = FeedLookAhead(lowRam = true)
        val normal = FeedLookAhead(lowRam = false)
        assertEquals(1, lowRam.decoders(preload = true))
        assertEquals(2, lowRam.plans(preload = true))
        assertEquals(2, normal.decoders(preload = true))
        assertEquals(4, normal.plans(preload = true))
        for (budget in listOf(lowRam, normal)) {
            assertEquals(0, budget.decoders(preload = false))
            assertEquals(0, budget.plans(preload = false))
        }
    }

    @Test fun firstPlanHasPriorityEvenWhenMoreCardsArriveAndFailureReleasesWarmup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsStore(context)
        settings.update { it.copy(dataSaver = false, dataSaverUserSet = true, preload = true, wifiOnlyPreload = false) }
        val started = Channel<String>(Channel.UNLIMITED)
        val releaseFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
        val delayed = object : SourceAdapter by source {
            override suspend fun play(request: PlayRequest): MediaPlan {
                started.send(request.itemId)
                if (request.itemId == "first") releaseFirst.await()
                throw SourceException("unavailable", 40100)
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var settlements = 0
        val controller = FeedPlaybackController(context, PlaybackEnvironment(context), settings, scope, { delayed },
            object : FeedPlaybackController.Listener {
                override fun onInitialPlanSettled() { settlements++ }
                override fun onSlotState(position: Int, state: FeedPlaybackController.SlotState, message: String) = Unit
                override fun onPlayingChanged(position: Int, playing: Boolean) = Unit
                override fun onPositionChanged(position: Int, positionMs: Long, durationMs: Long, bufferedMs: Long) = Unit
            })
        try {
            withTimeout(5_000) {
                val cards = listOf(Item.minimal("first", "A"), Item.minimal("next", "B"))
                controller.setItems(cards.take(1))
                assertEquals("first", started.receive())
                controller.setItems(cards)
                controller.onSelected(0)
                assertEquals(null, kotlinx.coroutines.withTimeoutOrNull(150) { started.receive() })
                releaseFirst.complete(Unit)
                assertEquals("next", started.receive())
                assertEquals(1, settlements)
            }
        } finally {
            controller.release()
            scope.cancel()
            started.close()
        }
    }

    @Test fun transientWarmupWaitsForPromotionAndOnlyManualRetryResetsTheLimit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsStore(context)
        settings.update { it.copy(dataSaver = false, dataSaverUserSet = true, preload = true, wifiOnlyPreload = false) }
        val errors = Channel<Pair<Int, String>>(Channel.UNLIMITED)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = FeedPlaybackController(context, PlaybackEnvironment(context), settings, scope, { source },
            object : FeedPlaybackController.Listener {
                override fun onSlotState(position: Int, state: FeedPlaybackController.SlotState, message: String) {
                    if (state == FeedPlaybackController.SlotState.ERROR) errors.trySend(position to message)
                }
                override fun onPlayingChanged(position: Int, playing: Boolean) = Unit
                override fun onPositionChanged(position: Int, positionMs: Long, durationMs: Long, bufferedMs: Long) = Unit
            },
        )
        try {
            withTimeout(5_000) {
                val items = listOf(Item.minimal("login", "A"), Item.minimal("timeout", "B"))
                controller.setItems(items)
                assertEquals(0 to "请登录", errors.receive())
                controller.onSelected(1)
                assertEquals(1 to "超时", errors.receive())
                assertEquals(1, calls.count { it == "login" })
                assertEquals(2, calls.count { it == "timeout" })
                controller.onSelected(1)
                assertEquals(1 to "超时", errors.receive())
                assertEquals(2, calls.count { it == "timeout" })
                controller.retry(1)
                assertEquals(1 to "超时", errors.receive())
                assertEquals(4, calls.count { it == "timeout" })
            }
        } finally {
            controller.release()
            scope.cancel()
            errors.close()
        }
    }
}
