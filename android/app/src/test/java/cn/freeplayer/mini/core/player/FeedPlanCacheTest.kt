package cn.freeplayer.mini.core.player

import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPlanCacheTest {
    private fun plan(expiry: String = ""): FeedPlan {
        val model = MediaPlan.from(JSONObject("""{"expires_at":"$expiry","streams":[{"url":"https://example.test/video"}]}"""))
        return FeedPlan(model, model.streams.single())
    }

    @Test fun relativeExpiryAnchorsToReceiptAndShortUrlsAreNotReused() {
        val relative = plan("60")
        val now = System.currentTimeMillis()
        assertTrue(relative.reusable(now))
        assertFalse(relative.reusable(now + 41_000))
        assertTrue(relative.expired(now + 61_000))
        assertFalse(plan("10").reusable())
        assertTrue(plan("2000-01-01T00:00:00Z").expired())
        assertFalse(plan().reusable(System.currentTimeMillis() + 300_001))
    }

    @Test fun failedWarmupsNeverPoisonTheNextResolution() = runBlocking {
        val cache = FeedPlanCache(this)
        val failure = SourceException("timeout", kind = SourceException.Kind.TIMEOUT)
        assertSame(failure, runCatching { cache.resolve("item") { throw failure } }.exceptionOrNull())
        val expired = plan("2000-01-01T00:00:00Z")
        assertSame(expired, cache.resolve("item") { expired })
        val first = plan()
        assertSame(first, cache.resolve("item") { first })
        cache.invalidate("item", first)
        val fresh = plan()
        assertSame(fresh, cache.resolve("item") { fresh })
        cache.invalidate("item", first)
        assertSame(fresh, cache.resolve("item") { error("stale failure evicted fresh plan") })
    }

    @Test fun cancelledWaiterCannotRemoveReplacementRequest() = runBlocking {
        val cache = FeedPlanCache(this)
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                cache.resolve("item") { started.complete(Unit); awaitCancellation() }
            }
            started.await()
            cache.refresh("item")
            val next = CompletableDeferred<FeedPlan>()
            val replacement = async(start = CoroutineStart.UNDISPATCHED) { cache.resolve("item") { next.await() } }
            old.join()
            assertTrue(old.isCancelled)
            val promoted = async(start = CoroutineStart.UNDISPATCHED) {
                cache.resolve("item") { error("duplicate resolution") }
            }
            val fresh = plan()
            next.complete(fresh)
            assertSame(fresh, replacement.await())
            assertSame(fresh, promoted.await())
        }
    }
}
