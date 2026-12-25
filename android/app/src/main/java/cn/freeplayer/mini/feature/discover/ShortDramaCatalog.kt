package cn.freeplayer.mini.feature.discover

import androidx.annotation.StringRes
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CatalogRoute(val kind: String, val parameter: String = "") {
    suspend fun page(source: SourceAdapter, cursor: String, limit: Int, refresh: Boolean, rank: RankQuery): ItemPage = when (kind) {
        Cap.CATEGORY -> source.category(if (parameter.isEmpty()) emptyMap() else mapOf("tag" to parameter), cursor, limit)
        Cap.FEED -> source.feed(parameter, cursor, limit, refresh)
        Cap.RANK -> rank.page(source, cursor, limit)
        Cap.NEW -> source.newItems(cursor = cursor, limit = limit)
        else -> error("Not a catalog route: $kind")
    }
}

internal data class CatalogTab(val route: CatalogRoute, @StringRes val label: Int = 0, val sourceTitle: String = "")

internal fun catalogTabs(caps: Set<String>, ui: UIManifest, loggedIn: Boolean): List<CatalogTab> = buildList {
    val channels = ui.homeTabs.mapNotNull { tab ->
        if (tab.title.isBlank() || (tab.requiresAuth && !loggedIn)) return@mapNotNull null
        val route = when {
            tab.channel.isBlank() && tab.categoryTag.isNotBlank() ->
                if (Cap.CATEGORY in caps) CatalogRoute(Cap.CATEGORY, tab.categoryTag) else null
            Cap.FEED in caps -> CatalogRoute(Cap.FEED, tab.channel)
            else -> null
        }
        route?.let { CatalogTab(it, sourceTitle = tab.title) }
    }.distinctBy { it.route }

    // A real rank is the first tab and the initial route. Browsing stays independently
    // selectable, including when the rank is empty or its request fails.
    if (Cap.RANK in caps) add(CatalogTab(CatalogRoute(Cap.RANK), R.string.catalog_rank))

    // Use the general category endpoint for browsing when available; otherwise
    // use an accessible manifest tab or the unfiltered feed.
    val protectedDefault = !loggedIn && ui.homeTabs.any {
        it.requiresAuth && it.channel.isBlank() && it.categoryTag.isBlank()
    }
    val browse = when {
        Cap.CATEGORY in caps -> CatalogTab(CatalogRoute(Cap.CATEGORY), R.string.catalog_browse)
        else -> channels.firstOrNull()
            ?: if (Cap.FEED in caps && !protectedDefault) CatalogTab(CatalogRoute(Cap.FEED), R.string.catalog_browse) else null
    }
    if (browse != null) add(browse)
    if (Cap.NEW in caps) add(CatalogTab(CatalogRoute(Cap.NEW), R.string.nav_new))
    addAll(channels.filterNot { it.route == browse?.route })
}

internal enum class CatalogStatus { LOADING, FAILED, READY }

internal data class CatalogPageState(
    val items: List<Item> = emptyList(),
    val status: CatalogStatus = CatalogStatus.LOADING,
    val hasMore: Boolean = false,
)

/** View-scoped, single-flight cursor walk. All public calls and state publication are confined to the UI scope. */
internal class CatalogPager(
    private val scope: CoroutineScope,
    private val isCurrentSource: (SourceAdapter) -> Boolean,
    private val publish: (CatalogPageState) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Session(val source: SourceAdapter, val route: CatalogRoute, val firstRows: Int, val rank: RankQuery) {
        var state = CatalogPageState()
        var next: String? = ""
        val visited = mutableSetOf<String>()
        val ids = mutableSetOf<String>()
        var noProgress = 0
    }

    private var current: Session? = null
    private var job: Job? = null

    fun select(source: SourceAdapter, route: CatalogRoute, columns: Int, rank: RankQuery = RankQuery()) {
        clear()
        start(source, route, columns * FIRST_ROWS, rank, refresh = false)
    }

    fun clear() {
        current = null
        job?.cancel()
        job = null
    }

    val canLoadMore: Boolean
        get() = current?.let { it.state.status == CatalogStatus.READY && it.next != null && canRequest(it) } == true

    fun loadMore() {
        if (canLoadMore) current?.let { load(it, minimum = 1) }
    }

    fun retry() {
        val session = current ?: return
        when {
            session.state.status == CatalogStatus.FAILED -> load(session,
                minimum = (session.firstRows - session.state.items.size).coerceAtLeast(1))
            session.state.status == CatalogStatus.READY && session.state.items.isEmpty() ->
                start(session.source, session.route, session.firstRows, session.rank, refresh = true)
        }
    }

    private fun start(source: SourceAdapter, route: CatalogRoute, minimum: Int, rank: RankQuery, refresh: Boolean) {
        val session = Session(source, route, minimum, rank)
        current = session
        load(session, minimum, refresh)
    }

    private fun canRequest(session: Session) = current === session &&
        isCurrentSource(session.source) && session.source.supports(session.route.kind)

    private fun load(session: Session, minimum: Int, refresh: Boolean = false) {
        if (!canRequest(session)) return
        update(session, CatalogStatus.LOADING)
        job = scope.launch {
            val additions = mutableListOf<Item>()
            var status = CatalogStatus.READY
            try {
                var remaining = minimum
                for (attempt in 1..REQUESTS_PER_BATCH) {
                    if (!canRequest(session)) return@launch
                    val cursor = session.next ?: break
                    val page = withContext(io) {
                        session.route.page(session.source, cursor, PAGE_SIZE, refresh && cursor.isEmpty(), session.rank)
                    }
                    ensureActive()
                    if (!canRequest(session)) return@launch
                    session.visited.add(cursor)
                    page.items.forEach { if (it.id.isNotBlank() && session.ids.add(it.id)) additions.add(it) }
                    session.noProgress = if (additions.isEmpty()) session.noProgress + 1 else 0
                    session.next = page.next.takeIf {
                        it.isNotBlank() && it !in session.visited && session.noProgress < REQUESTS_PER_BATCH &&
                            session.visited.size < MAX_PAGES
                    }
                    remaining -= additions.size
                    if (remaining <= 0 || session.next == null || attempt == REQUESTS_PER_BATCH) break
                    // A small first response is useful immediately even while the next cursor fills the row.
                    if (additions.isNotEmpty()) {
                        update(session, CatalogStatus.LOADING, additions)
                        additions.clear()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Only successful cursors enter visited; an explicit retry can resume the failed page.
                status = CatalogStatus.FAILED
            }
            ensureActive()
            if (canRequest(session)) update(session, status, additions)
        }
    }

    private fun update(session: Session, status: CatalogStatus, additions: List<Item> = emptyList()) {
        session.state = CatalogPageState(
            items = if (additions.isEmpty()) session.state.items else session.state.items + additions,
            status = status,
            hasMore = session.next != null,
        )
        publish(session.state)
    }

    private companion object {
        const val FIRST_ROWS = 2
        const val PAGE_SIZE = 24
        const val REQUESTS_PER_BATCH = 3 // Initial request plus at most two follow-ups; also caps no-progress pages.
        const val MAX_PAGES = 500
    }
}
