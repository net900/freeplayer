package cn.freeplayer.mini.feature.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.HomeTab
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.player.feedEpisodeId
import cn.freeplayer.mini.core.model.ItemStats
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.hongguoFavoriteGroups
import cn.freeplayer.mini.core.source.hongguoShowFavorite
import cn.freeplayer.mini.core.source.isHongguoSource
import cn.freeplayer.mini.core.source.usesHongguoCloudFavorites
import cn.freeplayer.mini.core.source.favoriteIdsAcrossPages
import cn.freeplayer.mini.core.source.SourceStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

// A tab's key is an identifier, not a feed channel. Never guess a route from its title or key.
internal fun SourceAdapter.feedTabs(defaultTitle: String): List<HomeTab> {
    if (!supports(Cap.FEED)) return emptyList()
    val declared = uiManifest.homeTabs.filter { tab ->
        tab.title.isNotBlank() && (!tab.requiresAuth || supports(Cap.AUTH) || account.loggedIn) &&
            (!tab.categoryOnly || supports(Cap.CATEGORY))
    }.distinctBy { it.route }
    return declared.ifEmpty { listOf(HomeTab("all", defaultTitle, "", false, "")) }
}

private val HomeTab.categoryOnly get() = channel.isBlank() && categoryTag.isNotBlank()
private val HomeTab.route get() = if (categoryOnly) "category:$categoryTag" else "feed:$channel"

internal suspend fun SourceAdapter.channelPage(tab: HomeTab, cursor: String, limit: Int, reset: Boolean) =
    if (tab.categoryOnly) category(mapOf("tag" to tab.categoryTag), cursor, limit)
    else feed(tab.channel, cursor, limit, reset)

data class FeedCounts(val likes: Long? = null, val favorites: Long? = null, val comments: Long? = null) {
    internal fun withStats(stats: ItemStats?) = FeedCounts(
        likes ?: stats?.likeCountOrNull, favorites ?: stats?.favoriteCountOrNull, comments ?: stats?.commentCountOrNull,
    )

    companion object {
        internal fun inline(item: Item): FeedCounts {
            fun count(key: String) = item.extra?.opt(key)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }
            return FeedCounts(count("like_count"), count("favorite_count"), count("comment_count"))
        }
    }
}

internal fun SourceAdapter.hasEpisodeContext(): Boolean = isHongguoSource

/** Hongguo's live feed must never flash a stale disk snapshot before refreshing. */
internal fun SourceAdapter.restoresFeedSnapshot(): Boolean = !isHongguoSource

data class FeedSocial(val itemId: String, val episodeId: String, val counts: FeedCounts, val liked: Boolean? = null)

data class FeedUiState(
    val items: List<Item> = emptyList(),
    val tabs: List<HomeTab> = emptyList(),
    val tabIndex: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val empty: Boolean = false,
    val capabilities: Set<String> = emptySet(),
    val liked: Set<String> = emptySet(),
    val favorited: Set<String> = emptySet(),
    val showFavorite: Boolean = false,
    val next: String = "",
    val canLoadMore: Boolean = true,
    val sourceId: String = "",
    val currentSocial: FeedSocial? = null,
)

internal data class FeedSourceState(val adapter: SourceAdapter?, val error: String?)

internal fun feedSourceStates(active: Flow<SourceAdapter?>, status: Flow<SourceStatus>): Flow<FeedSourceState> =
    active.combine(status) { adapter, current ->
        FeedSourceState(adapter, if (adapter == null) (current as? SourceStatus.Error)?.message else null)
    }.distinctUntilChanged()

sealed class FeedEvent {
    data class Toast(val message: String) : FeedEvent()
    data class NeedLogin(val message: String) : FeedEvent()
    data class OpenComments(val source: SourceAdapter, val item: Item, val episodeId: String) : FeedEvent()
}

// Only the vertical player can immediately consume a one-item page. The catalogue
// uses FeedViewModel directly and needs a full shelf even on a fresh launch.
class VideoFeedViewModel(app: Application) : FeedViewModel(app, videoFeed = true)

open class FeedViewModel @JvmOverloads constructor(app: Application, private val videoFeed: Boolean = false) : AndroidViewModel(app) {
    private val container = MiniApp.container(app)
    private val recommended = app.getString(R.string.fp_feed_recommended)
    private val snapshotStore by lazy { FeedSnapshotStore(File(app.filesDir, "feed_snapshots")) }
    private var snapshotLoadedKey: String = ""
    private val _state = MutableStateFlow(FeedUiState())
    val state: StateFlow<FeedUiState> = _state.asStateFlow()
    private val _events = MutableSharedFlow<FeedEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<FeedEvent> = _events.asSharedFlow()

    private var adapter: SourceAdapter? = null
    private var loadingJob: kotlinx.coroutines.Job? = null
    private var prefetchJob: kotlinx.coroutines.Job? = null
    private var pendingLoginAction: (() -> Unit)? = null
    private var currentItem: Item? = null
    private var resolvedEpisode = ""
    private var socialJob: Job? = null
    private var actionJob: Job? = null
    private var commentJob: Job? = null
    private var favoriteJob: Job? = null
    private var favoriteRead: Job? = null
    private var favoritesOwner: Account? = null
    private val localLikesLock = Mutex()
    private val cloudLikes = LinkedHashMap<LikeKey, Boolean>()

    private data class Account(val epoch: Int, val loggedIn: Boolean, val user: String)
    private data class LikeKey(val account: Account, val itemId: String, val episodeId: String)

    private fun account(source: SourceAdapter) =
        Account(container.sources.loginEpoch.value, source.account.loggedIn, source.account.userId)

    private fun isActive(source: SourceAdapter, owner: Account) =
        source === adapter && source === container.sources.active.value && owner == account(source)

    private fun isCurrent(item: Item) = item === currentItem && _state.value.items.any { it === item }

    init {
        viewModelScope.launch {
            // A failed cold start may have never emitted an active adapter.
            // Observe both values together so that a null-active event cannot
            // overwrite the registry's terminal error with indefinite loading.
            feedSourceStates(container.sources.active, container.sources.status)
                .collectLatest { selected ->
                    loadingJob?.cancel()
                    prefetchJob?.cancel()
                    if (adapter !== selected.adapter) {
                        selectSocialCard(null)
                        pendingLoginAction = null
                        cloudLikes.clear()
                        favoriteRead?.cancel()
                        favoriteJob?.cancel()
                        favoritesOwner = null
                        _state.value = _state.value.copy(favorited = emptySet())
                    }
                    adapter = selected.adapter
                    val source = selected.adapter
                    if (source != null) bindSource(source)
                    else _state.value = FeedUiState(loading = selected.error == null, error = selected.error)
                }
        }
        viewModelScope.launch {
            combine(container.sources.account, container.sources.loginEpoch) { _, _ -> adapter?.let(::account) }
                .distinctUntilChanged().collect {
                    cloudLikes.clear()
                    favoriteRead?.cancel()
                    favoriteJob?.cancel()
                    favoritesOwner = null
                    val source = adapter
                    _state.value = _state.value.copy(currentSocial = null,
                        liked = if (Cap.localFeedLikes(_state.value.capabilities)) _state.value.liked else emptySet(),
                        showFavorite = source?.canShowFavorite() == true,
                        favorited = if (source?.usesHongguoCloudFavorites() == true || source?.supports(Cap.FAVORITE) == true)
                            emptySet() else _state.value.favorited)
                    scheduleSocial()
                    if (source != null) refreshHongguoFavorites(source)
                }
        }
    }

    // Checking for updates can refresh an adapter in place, without emitting a new active source.
    fun syncChannels() {
        val source = adapter ?: return
        val state = _state.value
        if (state.sourceId != source.record.id) return
        val current = state.tabs.getOrNull(state.tabIndex)
        val tabs = source.feedTabs(recommended)
        val index = tabs.indexOfFirst { current != null && it.route == current.route && it.requiresAuth == current.requiresAuth }
        _state.value = state.copy(capabilities = source.capabilities,
            showFavorite = source.canShowFavorite(),
            tabs = tabs, tabIndex = index.coerceAtLeast(0))
        refreshLocalLikes(source)
        if (state.capabilities != source.capabilities) refreshHongguoFavorites(source)
        if (index < 0 && (current != null || tabs.isNotEmpty())) load(reset = true, source = source)
    }

    private suspend fun bindSource(source: SourceAdapter) {
        val sourceId = source.record.id
        if (_state.value.sourceId == sourceId && _state.value.items.isNotEmpty()) {
            // A cancelled in-flight refresh may leave loading=true; clear it so
            // loadMore is not blocked (loadingJob was just cancelled by the collector).
            _state.value = _state.value.copy(loading = false, loadingMore = false)
            syncChannels()
            return
        }
        _state.value = FeedUiState(sourceId = sourceId, loading = true)
        val tabs = source.feedTabs(recommended)
        val key = "$sourceId|$videoFeed"
        // Hongguo's recommendation feed rotates constantly. Restoring yesterday's
        // snapshot and silently swapping it for fresh rows a moment later feels
        // like the feed jumped; start directly with the live first page instead.
        val allowSnapshot = source.restoresFeedSnapshot()
        val cached = if (allowSnapshot && snapshotLoadedKey != key) {
            snapshotLoadedKey = key
            withContext(Dispatchers.IO) { snapshotStore.load(sourceId, videoFeed) }
        } else null
        val cachedTab = cached?.tabs?.getOrNull(cached?.tabIndex ?: -1)
        val wantedRoute = cachedTab?.route
        val matchedIndex = if (wantedRoute != null) tabs.indexOfFirst { it.route == wantedRoute } else 0
        val routeStillExists = wantedRoute == null || matchedIndex >= 0
        val restoredIndex = matchedIndex.coerceAtLeast(0)
        val targetTab = tabs.getOrNull(restoredIndex) ?: cachedTab
        val authBlocked = targetTab?.requiresAuth == true && !source.account.loggedIn
        if (cached != null && cached.sourceId == sourceId && source.supports(Cap.FEED) &&
            routeStillExists && !authBlocked
        ) {
            StartupTrace.markOnce("feed_snapshot_restored", "items=${cached.items.size} video=$videoFeed")
            val sameTab = restoredIndex == cached.tabIndex
            _state.value = FeedUiState(
                sourceId = sourceId,
                tabs = tabs.ifEmpty { cached.tabs },
                tabIndex = restoredIndex,
                capabilities = source.capabilities.ifEmpty { cached.capabilities },
                showFavorite = source.canShowFavorite(),
                items = cached.items,
                next = if (sameTab) cached.next else "",
                canLoadMore = sameTab && cached.canLoadMore,
                loading = true,
            )
            // Let the first playback plan claim the JS sandbox before the
            // stale-while-revalidate feed refresh blocks on the same lock.
            load(reset = true, source = source, keepItems = true, delayMs = SNAPSHOT_REFRESH_DELAY_MS)
        } else {
            _state.value = FeedUiState(
                sourceId = sourceId,
                tabs = tabs,
                capabilities = source.capabilities,
                showFavorite = source.canShowFavorite(),
                loading = true,
            )
            load(reset = true, source = source)
        }
        if (!source.usesHongguoCloudFavorites() && !source.supports(Cap.FAVORITE)) {
            // Keep this read in favoriteRead so a quick local favorite toggle
            // cancels the stale initial load instead of being overwritten by it.
            favoriteRead?.cancel()
            favoriteRead = viewModelScope.launch {
                val favorites = runCatching {
                    withContext(Dispatchers.IO) {
                        container.library.favorites().filter { it.sourceId == sourceId }.map { it.itemId }.toSet()
                    }
                }.getOrDefault(emptySet())
                if (adapter === source && _state.value.sourceId == sourceId) {
                    _state.value = _state.value.copy(favorited = favorites)
                }
            }
        }
        refreshLocalLikes(source)
        refreshHongguoFavorites(source)
    }

    private fun SourceAdapter.canShowFavorite() = !usesHongguoCloudFavorites() ||
        supports(Cap.FAVORITE) && (account.loggedIn || supports(Cap.AUTH))

    fun refreshHongguoFavoriteStatus() { adapter?.let(::refreshHongguoFavorites) }

    private fun refreshHongguoFavorites(source: SourceAdapter) {
        if (!source.usesHongguoCloudFavorites() || !source.supports(Cap.FAVORITE) ||
            !source.account.loggedIn || favoriteJob?.isActive == true || favoriteRead?.isActive == true) return
        val owner = account(source)
        favoriteRead = viewModelScope.launch {
            try {
                val ids = source.hongguoFavoriteGroups().filter { it.hasShowFavorite }.mapTo(mutableSetOf()) { it.item.id }
                if (isActive(source, owner)) _state.value = _state.value.copy(favorited = ids)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Do not infer status from stale device data. */ }
        }
    }

    /** Replay the action/tab that asked for login, once the user returns. */
    fun retryAfterLogin() {
        val action = pendingLoginAction
        pendingLoginAction = null
        if (action != null) action() else refresh()
    }

    fun refresh() {
        val active = adapter ?: return
        load(reset = true, source = active)
        refreshHongguoFavorites(active)
    }

    fun retry() {
        val active = adapter ?: return
        if (_state.value.items.isEmpty()) {
            load(reset = true, source = active)
        } else {
            load(reset = false, source = active)
        }
    }

    fun selectTab(index: Int) {
        val tabs = _state.value.tabs
        if (index !in tabs.indices || index == _state.value.tabIndex) return
        _state.value = _state.value.copy(tabIndex = index)
        val active = adapter ?: return
        val tab = tabs[index]
        // Never flash a cached auth tab while logged out; the network path
        // will show the login-required state instead.
        val snapshotRoute = tab.route.takeUnless {
            !active.restoresFeedSnapshot() || (tab.requiresAuth && !active.account.loggedIn)
        }
        load(reset = true, source = active, snapshotRoute = snapshotRoute)
    }

    fun loadMore() {
        val active = adapter ?: return
        val s = _state.value
        if (s.loading || s.loadingMore || !s.canLoadMore) return
        load(reset = false, source = active)
    }

    private fun load(
        reset: Boolean,
        source: SourceAdapter,
        keepItems: Boolean = false,
        delayMs: Long = 0L,
        snapshotRoute: String? = null,
    ) {
        loadingJob?.cancel()
        if (reset) prefetchJob?.cancel()
        if (reset) selectSocialCard(null)
        loadingJob = viewModelScope.launch {
            var restoredSnapshot = false
            var waitMs = delayMs
            if (reset && snapshotRoute != null && !keepItems && source.restoresFeedSnapshot()) {
                val sourceId = source.record.id
                val cached = withContext(Dispatchers.IO) {
                    snapshotStore.load(sourceId, videoFeed, snapshotRoute)
                }
                val tabNow = _state.value.tabs.getOrNull(_state.value.tabIndex)
                if (cached != null && cached.items.isNotEmpty() && adapter === source &&
                    _state.value.sourceId == sourceId && tabNow?.route == snapshotRoute
                ) {
                    StartupTrace.markOnce("feed_tab_snapshot_restored", "items=${cached.items.size}")
                    _state.value = _state.value.copy(
                        items = cached.items,
                        next = cached.next,
                        canLoadMore = cached.canLoadMore,
                        capabilities = source.capabilities.ifEmpty { cached.capabilities },
                        showFavorite = source.canShowFavorite(),
                        loading = true,
                        loadingMore = false,
                        error = null,
                        empty = false,
                    )
                    restoredSnapshot = true
                    if (waitMs == 0L) waitMs = SNAPSHOT_REFRESH_DELAY_MS
                }
            }
            if (waitMs > 0L) delay(waitMs)
            val tab = _state.value.tabs.getOrNull(_state.value.tabIndex)
            if (tab == null || !source.supports(Cap.FEED)) {
                _state.value = _state.value.copy(items = emptyList(), loading = false, loadingMore = false,
                    empty = true, error = null, next = "", canLoadMore = false)
                return@launch
            }
            if (tab.requiresAuth && !source.account.loggedIn) {
                val message = getApplication<Application>().getString(R.string.fp_feed_login_required)
                pendingLoginAction = { refresh() }
                _state.value = _state.value.copy(
                    loading = false,
                    loadingMore = false,
                    error = message,
                    items = emptyList(),
                    empty = false,
                    next = "",
                    canLoadMore = false,
                )
                if (source.supports(Cap.AUTH)) _events.tryEmit(FeedEvent.NeedLogin(message))
                return@launch
            }
            val keep = reset && ((keepItems && _state.value.items.isNotEmpty()) || restoredSnapshot)
            _state.value = if (reset) {
                _state.value.copy(
                    loading = true,
                    loadingMore = false,
                    error = null,
                    empty = false,
                    items = if (keep) _state.value.items else emptyList(),
                    next = if (keep) _state.value.next else "",
                    canLoadMore = if (keep) _state.value.canLoadMore else true,
                )
            } else {
                _state.value.copy(loadingMore = true, error = null)
            }
            try {
                val cursor = if (reset) "" else _state.value.next
                val page = source.channelPage(tab, cursor, PAGE_SIZE, reset)
                ensureActive()
                val current = if (reset) emptyList() else _state.value.items
                val seen = HashSet<String>(current.size + page.items.size)
                current.mapTo(seen) { it.id }
                val merged = current + page.items.filter { seen.add(it.id) }
                val updated = _state.value.copy(
                    items = merged,
                    loading = false,
                    loadingMore = false,
                    error = null,
                    empty = merged.isEmpty(),
                    next = page.next,
                    canLoadMore = page.next.isNotEmpty(),
                    capabilities = source.capabilities,
                    showFavorite = source.canShowFavorite(),
                )
                _state.value = updated
                if (reset) StartupTrace.markOnce("feed_refresh_done", "items=${merged.size} video=$videoFeed")
                if (reset && merged.isNotEmpty() && source.restoresFeedSnapshot()) {
                    val snapSource = source.record.id
                    val route = tab.route
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching { snapshotStore.save(snapSource, videoFeed, updated.copy(items = merged), route) }
                    }
                }
                if (reset && !tab.categoryOnly && !container.settings.dataSaverActive()) {
                    val prefetchSource = source
                    val channel = tab.channel
                    val nextCursor = page.next
                    prefetchJob?.cancel()
                    prefetchJob = viewModelScope.launch {
                        // Let playback plan and the stale refresh settle first;
                        // the V2 sandbox serializes JS operations.
                        delay(PREFETCH_DELAY_MS)
                        if (adapter === prefetchSource) {
                            try {
                                prefetchSource.prefetchFeed(channel, nextCursor, PAGE_SIZE)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Next-page prefetch is speculative; load-more retries visibly.
                            }
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = when (e) {
                    is SourceException -> e.message
                    else -> e.message ?: getApplication<Application>().getString(R.string.state_error)
                }
                val keepMore = if (reset && _state.value.items.isEmpty()) false
                else _state.value.canLoadMore || _state.value.next.isNotEmpty()
                _state.value = _state.value.copy(
                    loading = false,
                    loadingMore = false,
                    error = message,
                    empty = false,
                    canLoadMore = keepMore,
                )
            }
        }
    }

    fun selectSocialCard(item: Item?, playbackEpisodeId: String = "") {
        if (currentItem === item && (resolvedEpisode == playbackEpisodeId || playbackEpisodeId.isBlank())) return
        val previous = currentItem
        currentItem = item
        resolvedEpisode = playbackEpisodeId
        if (previous !== item) {
            actionJob?.cancel()
            commentJob?.cancel()
        }
        val immediate = item?.takeIf { playbackEpisodeId.isNotBlank() }?.let {
            FeedSocial(it.id, playbackEpisodeId, inlineCounts(it, playbackEpisodeId))
        }
        _state.value = _state.value.copy(currentSocial = immediate)
        scheduleSocial()
    }

    private suspend fun episodeFor(source: SourceAdapter, item: Item): String {
        if (item === currentItem && resolvedEpisode.isNotBlank()) return resolvedEpisode
        val fallback = withTimeoutOrNull(2_500L) {
            try { feedEpisodeId(source, item) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "" }
        }.orEmpty()
        return resolvedEpisode.takeIf { item === currentItem && it.isNotBlank() } ?: fallback
    }

    private fun inlineCounts(item: Item, vid: String): FeedCounts {
        val inline = FeedCounts.inline(item)
        val hinted = item.extraString("vid")
        return if (hinted.isNotBlank() && vid.isNotBlank() && hinted != vid) inline.copy(likes = null, comments = null)
            else inline
    }

    private fun scheduleSocial() {
        socialJob?.cancel()
        val source = adapter ?: return
        val item = currentItem ?: return
        val owner = account(source)
        socialJob = viewModelScope.launch {
            delay(280)
            // Playback already resolves episodes. V2 has no social state to query.
            if (!source.supports(Cap.STATS) && !source.supports(Cap.LIKE)) return@launch
            val vid = if (source.hasEpisodeContext()) episodeFor(source, item) else ""
            if (!isActive(source, owner) || !isCurrent(item) || source.hasEpisodeContext() && vid.isBlank()) return@launch
            val counts = inlineCounts(item, vid)
            val key = LikeKey(owner, item.id, vid)
            val needsCounts = counts.likes == null && source.supports(Cap.LIKE) ||
                counts.favorites == null || counts.comments == null && source.supports(Cap.COMMENTS)
            val wantStats = source.supports(Cap.STATS) && (needsCounts || owner.loggedIn && source.supports(Cap.LIKE) && key !in cloudLikes)
            // Hongguo's detail payload can report 0 comments even when the
            // review API has rows. Ask the same review endpoint the sheet uses
            // for an authoritative total, in parallel with stats.
            val wantReviewTotal = source.isHongguoSource && source.supports(Cap.COMMENTS) &&
                vid.isNotBlank() && (counts.comments == null || counts.comments == 0L)
            val (stats, reviewTotal) = if (wantStats || wantReviewTotal) coroutineScope {
                val statsJob = async { if (wantStats) episodeStats(source, item.id, vid) else null }
                val reviewJob = async {
                    if (wantReviewTotal) {
                        withTimeoutOrNull(2_500L) {
                            try {
                                source.comments(item.id, vid, "review", "", 1).total.toLong()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    } else null
                }
                statsJob.await() to reviewJob.await()
            } else null to null
            ensureActive()
            if (!isActive(source, owner) || !isCurrent(item)) return@launch
            val inlineLiked = if (item.extra?.has("liked") == true) item.extra?.optBoolean("liked") else null
            val liked = cloudLikes[key]
                ?: stats?.likedOrNull?.takeIf { owner.loggedIn && source.supports(Cap.LIKE) }
                ?: inlineLiked?.takeIf { owner.loggedIn && source.supports(Cap.LIKE) }
            val resolved = counts.withStats(stats).let { current ->
                val total = reviewTotal?.takeIf { it > 0 }
                if (total != null) current.copy(comments = maxOf(current.comments ?: 0L, total)) else current
            }
            val latest = _state.value
            if (latest.currentSocial?.itemId != item.id || latest.currentSocial?.liked == null) {
                _state.value = latest.copy(currentSocial = FeedSocial(item.id, vid, resolved, liked))
            }
        }
    }

    private suspend fun episodeStats(source: SourceAdapter, itemId: String, vid: String): ItemStats? = withTimeoutOrNull(2_500L) {
        try { source.stats(listOf(itemId), vid)[itemId] } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    // Serialize shelf refresh with writes. A swipe must not cancel a device-like
    // halfway through or apply its result to the newly selected source.
    private fun refreshLocalLikes(source: SourceAdapter) {
        if (!Cap.localFeedLikes(source.capabilities)) return
        viewModelScope.launch {
            localLikesLock.withLock {
                val ids = try { container.library.likedIds(source.record.id) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { return@withLock }
                if (source === adapter && Cap.localFeedLikes(source.capabilities)) _state.value = _state.value.copy(liked = ids)
            }
        }
    }

    private fun toggleLocalLike(source: SourceAdapter, item: Item, forceLike: Boolean) {
        viewModelScope.launch {
            localLikesLock.withLock {
                try {
                    val id = source.record.id
                    val wasLiked = container.library.isLiked(id, item.id)
                    val target = forceLike || !wasLiked
                    if (target != wasLiked) container.library.setLike(id, item, target)
                    if (source !== adapter || !Cap.localFeedLikes(source.capabilities)) return@withLock
                    val state = _state.value
                    _state.value = state.copy(liked = if (target) state.liked + item.id else state.liked - item.id)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (source === adapter && isCurrent(item)) {
                        _events.tryEmit(FeedEvent.Toast(getApplication<Application>().getString(R.string.fp_feed_like_failed)))
                    }
                }
            }
        }
    }

    fun toggleLike(item: Item, forceLike: Boolean = false) {
        val source = adapter ?: return
        if (!isCurrent(item)) return
        if (Cap.localFeedLikes(source.capabilities)) return toggleLocalLike(source, item, forceLike)
        if (!source.supports(Cap.LIKE) || actionJob?.isActive == true) return
        if (!source.account.loggedIn) pendingLoginAction = { if (source === adapter) toggleLike(item, forceLike) }
        if (!ensureLogin(source)) return
        val owner = account(source)
        actionJob = viewModelScope.launch {
            try {
                val vid = if (source.hasEpisodeContext()) episodeFor(source, item) else ""
                if (!isActive(source, owner) || !isCurrent(item)) return@launch
                if (source.hasEpisodeContext() && vid.isBlank()) { unavailable(); return@launch }
                val key = LikeKey(owner, item.id, vid)
                val rendered = _state.value.currentSocial?.takeIf { it.itemId == item.id && it.episodeId == vid }
                val wasLiked = cloudLikes[key] ?: rendered?.liked ?: if (source.supports(Cap.STATS) && owner.loggedIn) {
                    episodeStats(source, item.id, vid)?.likedOrNull ?: false
                } else if (owner.loggedIn && source.supports(Cap.LIKE) && item.extra?.has("liked") == true) {
                    item.extra?.optBoolean("liked") ?: false
                } else false
                if (!isActive(source, owner) || !isCurrent(item) || resolvedEpisode.isNotBlank() && source.hasEpisodeContext() && resolvedEpisode != vid) return@launch
                val target = forceLike || !wasLiked
                if (target == wasLiked) return@launch
                source.setLike(item.id, target, episodeId = vid)
                ensureActive()
                if (!isActive(source, owner) || !isCurrent(item) || resolvedEpisode.isNotBlank() && source.hasEpisodeContext() && resolvedEpisode != vid) return@launch
                cloudLikes[key] = target
                if (cloudLikes.size > 32) cloudLikes.remove(cloudLikes.keys.first())
                if (!source.hasEpisodeContext() && owner.loggedIn) container.library.setLike(source.record.id, item, target)
                if (!isActive(source, owner) || !isCurrent(item)) return@launch
                val counts = _state.value.currentSocial?.takeIf { it.itemId == item.id && it.episodeId == vid }?.counts ?: inlineCounts(item, vid)
                val adjusted = counts.likes?.let { if (target) it.coerceAtMost(Long.MAX_VALUE - 1) + 1 else (it - 1).coerceAtLeast(0) }
                _state.value = _state.value.copy(currentSocial = FeedSocial(item.id, vid, counts.copy(likes = adjusted), target))
                pendingLoginAction = null
                _events.tryEmit(FeedEvent.Toast(getApplication<Application>().getString(if (target) R.string.feed_liked else R.string.feed_unliked)))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive(source, owner) && isCurrent(item)) handleActionError(e) }
        }
    }

    fun toggleFavorite(item: Item) {
        val source = adapter ?: return
        if (!isCurrent(item) || favoriteJob?.isActive == true) return
        val online = source.supports(Cap.FAVORITE)
        val hongguo = source.usesHongguoCloudFavorites()
        if (hongguo && !online) return
        if (online && !source.account.loggedIn) pendingLoginAction = { if (source === adapter) toggleFavorite(item) }
        if (hongguo && !source.account.loggedIn) {
            if (!source.supports(Cap.AUTH)) return
            _events.tryEmit(FeedEvent.NeedLogin(getApplication<Application>().getString(R.string.action_login)))
            return
        }
        if (online && !ensureLogin(source)) return
        val owner = account(source)
        favoriteRead?.cancel()
        favoriteJob = viewModelScope.launch {
            try {
                if (!hongguo && online && owner.loggedIn && favoritesOwner != owner) {
                    val shelf = withTimeoutOrNull(2_500L) {
                        try { source.favoriteIdsAcrossPages(limit = 100, maxPages = 20) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                    }
                    if (!isActive(source, owner) || !isCurrent(item)) return@launch
                    if (shelf != null) {
                        favoritesOwner = owner
                        _state.value = _state.value.copy(favorited = shelf)
                    }
                }
                val before = if (hongguo) source.hongguoShowFavorite(item.id) else item.id in _state.value.favorited
                if (!isActive(source, owner) || !isCurrent(item)) return@launch
                if (online) source.setFavorite(item.id, !before)
                ensureActive()
                if (!isActive(source, owner)) return@launch
                if (!hongguo && (!online || owner.loggedIn)) container.library.setFavorite(source.record.id, item, !before)
                if (!isActive(source, owner)) return@launch
                val latest = _state.value
                _state.value = latest.copy(favorited = if (before) latest.favorited - item.id else latest.favorited + item.id)
                pendingLoginAction = null
                if (isCurrent(item)) _events.tryEmit(FeedEvent.Toast(getApplication<Application>().getString(if (before) R.string.feed_unfavorited else R.string.feed_favorited)))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive(source, owner) && isCurrent(item)) handleActionError(e) }
        }
    }

    fun comment(item: Item) {
        val source = adapter ?: return
        // Do not share actionJob with like/favorite: a slow episode lookup on
        // like used to silently drop a Comment tap.
        if (!source.supports(Cap.COMMENTS) || !isCurrent(item) || commentJob?.isActive == true) return
        val owner = account(source)
        commentJob = viewModelScope.launch {
            val episode = episodeFor(source, item)
            if (!isActive(source, owner) || !isCurrent(item)) return@launch
            if (episode.isBlank() && source.hasEpisodeContext()) unavailable()
            else _events.tryEmit(FeedEvent.OpenComments(source, item, episode))
        }
    }

    private fun unavailable() {
        _events.tryEmit(FeedEvent.Toast(getApplication<Application>().getString(R.string.episode_context_unavailable)))
    }

    private fun ensureLogin(source: SourceAdapter): Boolean {
        if (source.account.loggedIn) return true
        if (source.supports(Cap.AUTH) && (source.manifest?.auth?.required == true)) {
            _events.tryEmit(FeedEvent.NeedLogin(getApplication<Application>().getString(R.string.login_required_action)))
            return false
        }
        return true
    }

    private fun handleActionError(error: Throwable?) {
        val message = when (error) {
            is SourceException -> {
                if (error.code == 401 || error.message.contains("登录") || error.message.contains("未授权")) {
                    _events.tryEmit(FeedEvent.NeedLogin(getApplication<Application>().getString(R.string.login_required_action)))
                    return
                }
                pendingLoginAction = null
                error.message
            }
            else -> error?.message ?: getApplication<Application>().getString(R.string.action_failed)
        }
        _events.tryEmit(FeedEvent.Toast(message))
    }

    fun pageSize(): Int = PAGE_SIZE

    override fun onCleared() {
        loadingJob?.cancel()
        prefetchJob?.cancel()
        super.onCleared()
    }

    companion object {
        const val PAGE_SIZE = 12
        private const val SNAPSHOT_REFRESH_DELAY_MS = 700L
        private const val PREFETCH_DELAY_MS = 450L
    }
}