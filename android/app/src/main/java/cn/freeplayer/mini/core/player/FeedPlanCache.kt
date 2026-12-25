package cn.freeplayer.mini.core.player

import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class FeedPlan(val plan: MediaPlan, val stream: Stream, requestedEpisodeId: String = "") {
    val episodeId = plan.episodeId.ifBlank { requestedEpisodeId }

    // Parse once on IO. For relative TTLs, calling expiryEpochMs() at each lookup
    // would move the deadline forward every time.
    private val receivedAt = System.currentTimeMillis()
    private val expiresAt = plan.expiryEpochMs()

    fun expired(now: Long = System.currentTimeMillis()) = expiresAt > 0 && now >= expiresAt

    fun reusable(now: Long = System.currentTimeMillis()) =
        now - receivedAt in 0L until 300_000L && !expired(now + 20_000L)
}

/** Accessed on Main; only the two bounded producers run on IO. */
internal class FeedPlanCache(private val scope: CoroutineScope) {
    private val plans = LinkedHashMap<String, FeedPlan>()
    private val resolving = mutableMapOf<String, Deferred<Result<FeedPlan>>>()
    private val gate = Semaphore(2)

    suspend fun resolve(key: String, load: suspend () -> FeedPlan): FeedPlan {
        plans[key]?.let {
            if (it.reusable()) return it
            plans.remove(key)
        }
        val request = resolving.getOrPut(key) {
            scope.async(Dispatchers.IO) {
                try {
                    Result.success(gate.withPermit { load() })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
        try {
            val plan = request.await().getOrThrow()
            // An obsolete waiter must not overwrite a manual refresh or reinsert
            // a plan that another waiter has already invalidated after prepare.
            if (resolving[key] === request && plan.reusable()) {
                plans[key] = plan
                if (plans.size > 64) plans.remove(plans.keys.first())
            }
            return plan
        } finally {
            if (request.isCompleted) resolving.remove(key, request)
        }
    }

    fun invalidate(key: String, failed: FeedPlan) {
        plans.remove(key, failed)
    }

    fun refresh(key: String) {
        plans.remove(key)
        resolving.remove(key)?.cancel()
    }

    fun clear() {
        plans.clear()
        cancelPending()
    }

    fun cancelPending(keep: Set<String> = emptySet()) {
        for (key in resolving.keys - keep) resolving.remove(key)?.cancel()
    }
}
