package cn.freeplayer.mini.feature.home

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.view.WindowInsetsCompat
import androidx.viewpager2.widget.ViewPager2
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.net.NetworkChangeWatcher
import cn.freeplayer.mini.core.net.NetworkState
import cn.freeplayer.mini.core.player.FeedPlaybackController
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.awaitingSourceChoice
import cn.freeplayer.mini.core.ui.showNeedSource
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.feature.comment.CommentsSheet
import kotlinx.coroutines.launch

/**
 * The short-drama home: vertical feed, three-player preload window and a
 * capability-gated action rail. Player setup lives in FeedPlaybackController so
 * the page itself stays a pure view.
 */
class HomeFeedFragment : Fragment(), FeedPageView.Actions {

    private val container get() = MiniApp.container(requireActivity().application)
    private val vm: VideoFeedViewModel by viewModels()
    private var loginReturned = false
    private val loginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            loginReturned = true
            if (isResumed && !isHidden) applyLoginResult()
        }
    }
    private lateinit var pager: ViewPager2
    private lateinit var stateView: FpStateView
    private lateinit var topChrome: FeedChrome
    private var idle: FeedCleanController? = null
    private lateinit var masthead: FeedMasthead
    private var renderedCapabilities: Set<String> = emptySet()
    private val canPlay get() = Cap.PLAY in renderedCapabilities
    private var renderedSource: SourceAdapter? = null
    private var adapter: FeedAdapter? = null
    private var controller: FeedPlaybackController? = null
    private val selection = FeedSelection()
    private var replacingItems = false
    private var lastItems: List<Item> = emptyList()
    private var lastError: String? = null
    private var dataSaverHintShown = false
    private var restoredPosition: Int? = null
    private var restoredSourceId: String? = null
    private var feedTailTouchInstalled = false
    private var feedTailDownY = 0f
    private var feedTailHintAt = 0L
    private var networkWatcher: NetworkChangeWatcher? = null
    private var networkKey: String? = null

    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, state: Bundle?): View {
        restoredPosition = state?.getInt(STATE_POSITION, -1)?.takeIf { it >= 0 }
        restoredSourceId = state?.getString(STATE_SOURCE)
        val context = requireContext()
        val root = FeedRoot(context).apply { setBackgroundColor(Tokens.palette(context).bg) }
        if (activity is cn.freeplayer.mini.MainActivity && !Tokens.isTv(context) && !Tokens.isTablet(context)) {
            idle = FeedCleanController(
                eligible = {
                    isResumed && !isHidden && root.allowsClean() && container.settings.settings.value.feedAutoClean &&
                        pager.visibility == View.VISIBLE && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
                        !vm.state.value.loading && controller?.isPlaying() == true &&
                        selection.position?.let { adapter?.pageAt(it)?.canClean() } == true
                },
                schedule = { task, delay -> root.postDelayed(task, delay) },
                cancel = { root.removeCallbacks(it) },
                render = { clean ->
                    val animate = isResumed && !isHidden && root.allowsClean()
                    topChrome.setClean(clean, animate)
                    selection.position?.let { adapter?.pageAt(it)?.setClean(clean, container.settings.settings.value.feedCleanProgress, animate) }
                    (activity as? cn.freeplayer.mini.MainActivity)?.setFeedClean(clean)
                },
            )
            root.idle = idle
        }
        pager = ViewPager2(context).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            offscreenPageLimit = 2
            isUserInputEnabled = true
            setBackgroundColor(Tokens.palette(context).bg)
        }
        root.addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stateView = FpStateView(context)
        root.addView(stateView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val host = parentFragment as? HomeHostFragment
        val browse: (() -> Unit)? = if (host != null && !Tokens.isTv(context)) ({ host.showCatalog(true); Unit }) else null
        masthead = FeedMasthead(context, { Router.openSearch(context) }, browse) { index ->
            if (index == vm.state.value.tabIndex) vm.refresh() else vm.selectTab(index)
        }.apply { visibility = View.GONE }
        topChrome = FeedChrome(context).apply {
            background = Ui.scrim(intArrayOf(0x85000000.toInt(), 0x54000000, 0x30000000, Color.TRANSPARENT))
            addView(masthead, Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT).apply { bottomMargin = Ui.dp(context, 12) })
        }
        root.addView(topChrome, Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT))
        val tvInput = Tokens.isTv(context)
        root.onTopGuardChanged = { blocked ->
            pager.isUserInputEnabled = if (blocked) false else !tvInput
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val safe = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            masthead.applySafeArea(safe.left, safe.top, safe.right)
            // Leave the status-bar/notch band to the system shade pull-down so
            // it cannot scroll the vertical feed to the adjacent episode.
            root.topGuardPx = (maxOf(safe.top, Ui.dp(context, 24)) + Ui.dp(context, 12)).toFloat()
            insets
        }
        root.requestApplyInsets()
        return root
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::pager.isInitialized) outState.putInt(STATE_POSITION, pager.currentItem)
        outState.putString(STATE_SOURCE, container.sources.active.value?.record?.id.orEmpty())
    }

    private fun startNetworkWatch() {
        val context = context ?: return
        val key = NetworkState.key(context)
        if (networkKey != null && networkKey != key) controller?.onNetworkChanged()
        networkKey = key
        networkWatcher?.stop()
        networkWatcher = NetworkChangeWatcher(context) {
            networkKey = NetworkState.key(context)
            controller?.onNetworkChanged()
        }.also { it.start() }
    }

    private fun stopNetworkWatch() {
        networkWatcher?.stop()
        networkWatcher = null
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireContext()
        adapter = FeedAdapter(
            actions = this,
            capabilitiesProvider = { renderedCapabilities },
            likedProvider = { id -> vm.state.value.liked.contains(id) },
            favoritedProvider = { id -> vm.state.value.favorited.contains(id) },
            showFavorite = { vm.state.value.showFavorite },
            currentPosition = { selection.position },
            socialProvider = { vm.state.value.currentSocial },
            onViewBound = { position, item, playerView ->
                if (position == selection.position) idle?.reveal()
                if (canPlay) controller?.registerView(position, item, playerView)
            },
            onViewRecycled = { position, playerView ->
                controller?.unregisterView(position, playerView)
            },
        )
        controller = FeedPlaybackController(
            context = context,
            environment = container.playback,
            settings = container.settings,
            scope = viewLifecycleOwner.lifecycleScope,
            adapterProvider = { container.sources.active.value },
            listener = object : FeedPlaybackController.Listener {
                override fun onInitialPlanSettled() {
                    if (isResumed && !isHidden && selection.position == 0 &&
                        renderedSource === container.sources.active.value && lastItems.size in 2..3) vm.loadMore()
                }

                override fun onSlotState(position: Int, state: FeedPlaybackController.SlotState, message: String) {
                    val page = adapter?.pageAt(position) ?: return
                    when (state) {
                        FeedPlaybackController.SlotState.RESOLVING -> page.setLoading(true, context.getString(R.string.fp_home_prepare))
                        FeedPlaybackController.SlotState.BUFFERING -> page.setLoading(true, context.getString(R.string.player_buffering))
                        FeedPlaybackController.SlotState.READY -> page.setReady()
                        FeedPlaybackController.SlotState.PAUSED -> {
                            page.setLoading(false)
                            page.setError(null)
                            page.setPaused(true)
                        }
                        FeedPlaybackController.SlotState.ERROR -> page.setError(message.ifBlank { context.getString(R.string.feed_prepare_failed) })
                        FeedPlaybackController.SlotState.IDLE -> Unit
                    }
                    if (position == selection.position) {
                        syncSocialCard()
                        if (state == FeedPlaybackController.SlotState.READY) idle?.refresh() else idle?.reveal()
                    }
                }

                override fun onFirstFrameChanged(position: Int, view: androidx.media3.ui.PlayerView, rendered: Boolean) {
                    val page = adapter?.pageAt(position)?.takeIf { it.playerView === view } ?: return
                    page.setFirstFrameRendered(rendered)
                    if (position == selection.position) {
                        if (rendered) idle?.refresh() else idle?.reveal()
                    }
                }

                override fun onPlayingChanged(position: Int, playing: Boolean) {
                    adapter?.pageAt(position)?.setPlaying(playing)
                    if (position == selection.position) {
                        if (playing) idle?.refresh() else idle?.reveal()
                    }
                }

                override fun onPositionChanged(position: Int, positionMs: Long, durationMs: Long, bufferedMs: Long) {
                    adapter?.pageAt(position)?.setProgress(positionMs, durationMs)
                }
            },
        )
        pager.adapter = adapter
        installFeedTailTouchHint()
        val tv = Tokens.isTv(context)
        if (tv) setupTvKeys()
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                // Immediate programmatic selection emits no scroll-state transition.
                // TV key navigation remains immediate even with its scroll animation.
                commitSelection(position, immediate = tv)
            }

            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                if (tv || replacingItems || !isResumed || isHidden || pager.scrollState != ViewPager2.SCROLL_STATE_SETTLING) return
                val target = pager.currentItem
                if (target != selection.position && kotlin.math.abs(position + positionOffset - target) < .08f) {
                    controller?.startSettling(target)
                }
            }

            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) controller?.cancelSettling()
                if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    commitSelection(pager.currentItem)
                    if (!replacingItems && isResumed && !isHidden && renderedSource === container.sources.active.value) {
                        controller?.setScrollSuspended(false)
                    }
                    idle?.refresh()
                } else {
                    if (!tv && isResumed && !isHidden) controller?.setScrollSuspended(true)
                    selection.position?.let { adapter?.pageAt(it)?.cancelGesture() }
                    idle?.reveal()
                }
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { vm.state.collect(::render) }
                launch {
                    vm.events.collect { event ->
                        when (event) {
                            is FeedEvent.Toast -> cn.freeplayer.mini.core.ui.widget.FpToast.show(context, event.message)
                            is FeedEvent.NeedLogin -> loginLauncher.launch(Router.loginIntent(context))
                            is FeedEvent.OpenComments -> {
                                val source = container.sources.active.value ?: return@collect
                                if (source !== event.source || !isResumed || isHidden ||
                                    selection.position?.let { vm.state.value.items.getOrNull(it) } !== event.item) return@collect
                                CommentsSheet.show(
                                    childFragmentManager,
                                    source,
                                    event.item,
                                    event.episodeId,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 10-foot feed: D-pad up/down switches the full-screen card, centre
     * toggles playback. Once focus moves onto the side action rail, let the
     * default focus search handle it instead of hijacking every key.
     */
    private fun setupTvKeys() {
        pager.isUserInputEnabled = false
        masthead.channels.focusVideo = { pager.visibility == View.VISIBLE && pager.requestFocus() }
        pager.isFocusable = true
        pager.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        pager.requestFocus()
        pager.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN || pager.findFocus() !== pager) {
                return@setOnKeyListener false
            }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val last = (adapter?.itemCount ?: 0) - 1
                    if (last >= 0) {
                        if (pager.currentItem < last) {
                            pager.setCurrentItem(pager.currentItem + 1, Ui.motionEnabled(requireContext()))
                        } else {
                            showFeedTailHint()
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (pager.currentItem > 0) {
                        pager.setCurrentItem(pager.currentItem - 1, Ui.motionEnabled(requireContext()))
                    } else {
                        masthead.channels.focusSelected()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> adapter?.pageAt(pager.currentItem)?.focusPlayback() == true
                KeyEvent.KEYCODE_DPAD_RIGHT -> adapter?.pageAt(pager.currentItem)?.focusActions { pager.requestFocus() } == true
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    onTogglePlay(pager.currentItem)
                    true
                }
                else -> false
            }
        }
    }

    /**
     * ViewPager2 snaps back when the user drags past the last card. Watch the
     * internal RecyclerView so that pull explains whether more is loading,
     * failed, or the feed really ended instead of feeling like a dead end.
     */
    private fun installFeedTailTouchHint() {
        if (feedTailTouchInstalled) return
        val list = pager.getChildAt(0) as? RecyclerView
        if (list == null) {
            pager.post { installFeedTailTouchHint() }
            return
        }
        feedTailTouchInstalled = true
        list.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> feedTailDownY = e.rawY
                    MotionEvent.ACTION_MOVE -> {
                        val ctx = context ?: return false
                        val threshold = Ui.dp(ctx, 48).toFloat()
                        if (lastItems.isNotEmpty() &&
                            feedTailDownY - e.rawY > threshold &&
                            !rv.canScrollVertically(1)) {
                            feedTailDownY = e.rawY
                            showFeedTailHint()
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> feedTailDownY = 0f
                }
                return false
            }

            override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) = Unit
            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
        })
    }

    private fun showFeedTailHint() {
        if (!isResumed || isHidden || lastItems.isEmpty()) return
        val ctx = context ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - feedTailHintAt < 1_200L) return
        feedTailHintAt = now
        val state = vm.state.value
        val message = if (state.loading || state.loadingMore || state.canLoadMore) {
            if (!state.loading && !state.loadingMore) vm.loadMore()
            ctx.getString(R.string.feed_loading_next)
        } else {
            ctx.getString(R.string.state_no_more)
        }
        cn.freeplayer.mini.core.ui.widget.FpToast.show(ctx, message)
    }

    private fun sameCards(a: List<Item>, b: List<Item>): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for (i in a.indices) if (!sameCard(a[i], b[i])) return false
        return true
    }

    private fun sameCard(a: Item, b: Item): Boolean =
        a === b || a.id == b.id && a.extraString("vid") == b.extraString("vid")

    private fun render(state: FeedUiState) {
        val context = context ?: return
        val items = state.items
        val source = container.sources.active.value?.takeIf { it.record.id == state.sourceId }
        val sourceChanged = source !== renderedSource
        renderedSource = source
        val wasPlayable = canPlay
        val capabilitiesChanged = renderedCapabilities != state.capabilities
        renderedCapabilities = state.capabilities
        masthead.bind(state)
        if (items.isNotEmpty()) {
            StartupTrace.markOnce("first_content", "surface=video items=${items.size}")
            stateView.hideState()
            val entering = pager.visibility != View.VISIBLE
            pager.visibility = View.VISIBLE
            (activity as? cn.freeplayer.mini.MainActivity)?.setHomeFeedStateVisible(false)
            if (entering && Tokens.isTv(context) && !masthead.hasFocus()) pager.requestFocus()
            if (canPlay && !dataSaverHintShown && container.settings.dataSaverActive()) {
                dataSaverHintShown = true
                cn.freeplayer.mini.core.ui.widget.FpToast.show(
                    context,
                    context.getString(R.string.data_saver_feed_hint),
                )
            }
            // Item has identity equality, so a stale-while-revalidate refresh
            // with new instances used to look like a brand-new list and yank
            // the viewer back to card 0. Compare card identity (id + vid).
            val same = sameCards(items, lastItems)
            val appended = lastItems.isNotEmpty() && items.size > lastItems.size &&
                lastItems.indices.all { sameCard(items[it], lastItems[it]) }
            val resetPosition = !same && !appended
            val shouldReselect = resetPosition || wasPlayable != canPlay || sourceChanged
            if (shouldReselect) {
                idle?.reveal()
                selection.clear()
                adapter?.onSelected(null)
            }
            if (same && !shouldReselect && items !== lastItems) {
                lastItems = items
                adapter?.replaceItems(items)
                controller?.setItems(if (canPlay && source != null) items else emptyList(), pager.currentItem,
                    startPlayback = false)
                // ReplaceItems swaps in new Item instances; re-bind the social
                // target so Like/Favorite/Comment keep targeting this card.
                syncSocialCard()
            }
            if (capabilitiesChanged && (same || appended)) adapter?.notifyItemRangeChanged(0, lastItems.size)
            if (!same || shouldReselect) {
                replacingItems = true
                try {
                    if (appended) {
                        adapter?.submit(items.subList(lastItems.size, items.size), reset = false)
                    } else if (resetPosition) {
                        val restore = if (lastItems.isEmpty() && restoredSourceId == source?.record?.id &&
                            restoredPosition?.let { it in items.indices } == true
                        ) restoredPosition ?: 0 else 0
                        restoredPosition = null
                        adapter?.submit(items, reset = true)
                        pager.setCurrentItem(restore, false)
                    }
                    lastItems = items
                    // Appending expands look-ahead, not the active page. A reset starts
                    // only after both the adapter and controller hold the new list.
                    controller?.setItems(if (canPlay && source != null) items else emptyList(), pager.currentItem,
                        startPlayback = appended && !shouldReselect && selection.position != null && isResumed && !isHidden)
                } finally {
                    replacingItems = false
                }
                commitSelection(pager.currentItem, immediate = resetPosition)
            }
            adapter?.syncInteractions()
            syncSocialCard()
            idle?.refresh()
            if (state.error == null) {
                lastError = null
            } else if (state.error != lastError) {
                lastError = state.error
                cn.freeplayer.mini.core.ui.widget.FpToast.show(context, state.error)
            }
        } else {
            idle?.stop()
            if (lastItems.isNotEmpty()) {
                selection.clear()
                lastItems = emptyList()
                controller?.setItems(emptyList(), 0)
                adapter?.submit(emptyList(), reset = true)
            }
            pager.visibility = View.GONE
            stateView.visibility = View.VISIBLE
            (activity as? cn.freeplayer.mini.MainActivity)?.setHomeFeedStateVisible(true)
            if (state.error == null) stateView.setSecondaryAction(null, null)
            when {
                container.sources.awaitingSourceChoice() -> {
                    stateView.showNeedSource(context)
                }
                state.error != null -> {
                    val coreMissing = state.error.contains("核心") ||
                        state.error.contains("core", ignoreCase = true) ||
                        state.error.contains("Hongguo is not ready", ignoreCase = true)
                    stateView.showError(
                        titleText = if (coreMissing) context.getString(R.string.fp_home_core_error) else context.getString(R.string.state_error),
                        messageText = state.error,
                        actionText = context.getString(R.string.action_retry),
                        onAction = { retrySource() },
                    )
                    stateView.setSecondaryAction(context.getString(R.string.nav_settings)) { Router.openSettings(context) }
                }
                state.loading -> stateView.showLoading(context.getString(R.string.state_loading))
                state.empty -> {
                    stateView.showEmpty(
                        context.getString(R.string.state_empty),
                        "",
                        context.getString(R.string.action_refresh),
                        { vm.refresh() },
                    )
                }
                else -> stateView.showLoading(context.getString(R.string.state_loading))
            }
        }
    }

    private fun retrySource() {
        val source = container.sources.active.value
        if (source == null) {
            viewLifecycleOwner.lifecycleScope.launch { container.sources.reloadActive() }
        } else {
            vm.retry()
        }
    }

    override fun onSynopsisChanged() {
        idle?.refresh()
    }

    override fun onDetail(item: Item, position: Int) {
        val source = container.sources.active.value ?: return
        if (source !== renderedSource || !source.supports(Cap.DETAIL) || position != selection.position) return
        val state = vm.state.value
        if (state.sourceId != source.record.id || state.items.getOrNull(position) !== item) return
        Router.openDetail(requireContext(), item, state.sourceId)
    }

    override fun onPlay(item: Item, position: Int) {
        val source = container.sources.active.value ?: return
        if (source !== renderedSource || !source.supports(Cap.PLAY) || position != selection.position) return
        val state = vm.state.value
        if (state.sourceId != source.record.id || state.items.getOrNull(position)?.id != item.id) return
        val page = adapter?.pageAt(position) ?: return
        page.openFullPlayer(item, state.sourceId, controller?.episodeIdAt(position).orEmpty())
    }

    override fun onLike(item: Item) {
        vm.toggleLike(item)
    }

    override fun onFavorite(item: Item) {
        vm.toggleFavorite(item)
    }

    override fun onComment(item: Item) {
        vm.comment(item)
    }

    override fun onSpeedLockChanged(locked: Boolean) {
        controller?.setSpeedLocked(locked)
    }

    override fun onRetry(position: Int) {
        if (position == selection.position) controller?.retry(position)
    }

    override fun onTogglePlay(position: Int) {
        if (!canPlay || position != selection.position) return
        if (pager.isUserInputEnabled && pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
        val wasPlaying = controller?.isPlaying() == true
        controller?.togglePlayPause()
        adapter?.pageAt(position)?.setPaused(wasPlaying)
    }

    override fun onDoubleTapLike(item: Item) {
        vm.toggleLike(item, forceLike = true)
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) {
            startNetworkWatch()
            resumeFeed()
        }
    }

    private fun commitSelection(position: Int, immediate: Boolean = false) {
        if (replacingItems || !isResumed || isHidden || position !in lastItems.indices ||
            renderedSource !== container.sources.active.value) return
        if (!selection.commit(position, settled = pager.scrollState == ViewPager2.SCROLL_STATE_IDLE, immediate = immediate)) return
        idle?.reveal()
        adapter?.onSelected(position)
        if (canPlay && renderedSource != null) {
            controller?.onSelected(position)
            controller?.setScrollSuspended(false)
        }
        syncSocialCard()
        idle?.refresh()
        // A single card needs a swipe target immediately. With two or three in hand,
        // let the first play request start before competing with a large continuation.
        if (position >= lastItems.size - 3 && (lastItems.size == 1 || controller?.awaitingFirstPlan != true)) vm.loadMore()
    }

    private fun syncSocialCard() {
        if (!isResumed || isHidden || renderedSource !== container.sources.active.value) return
        val position = selection.position ?: return
        vm.selectSocialCard(vm.state.value.items.getOrNull(position), controller?.episodeIdAt(position).orEmpty())
    }

    private fun resumeFeed() {
        vm.syncChannels()
        applyLoginResult()
        vm.refreshHongguoFavoriteStatus()
        commitSelection(pager.currentItem, immediate = true)
        syncSocialCard()
        idle?.refresh()
    }

    private fun applyLoginResult() {
        if (!loginReturned) return
        loginReturned = false
        vm.retryAfterLogin()
    }

    private fun leaveFeed() {
        vm.selectSocialCard(null)
        idle?.stop()
        selection.position?.let { adapter?.pageAt(it)?.cancelGesture() }
        selection.clear()
        adapter?.onSelected(null)
        (activity as? cn.freeplayer.mini.MainActivity)?.setFeedClean(false)
        // Pause is not enough: prepared/preloading players can keep filling
        // their network buffers in the background. Release them.
        controller?.pause()
        controller?.releaseSlots()
    }

    override fun onPause() {
        stopNetworkWatch()
        leaveFeed()
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (view == null) return
        if (hidden) {
            stopNetworkWatch()
            leaveFeed()
        } else if (isResumed) {
            startNetworkWatch()
            resumeFeed()
        }
    }

    override fun onDestroyView() {
        stopNetworkWatch()
        idle?.stop()
        idle = null
        (view as? FeedRoot)?.idle = null
        controller?.release()
        controller = null
        selection.clear()
        lastItems = emptyList()
        renderedSource = null
        renderedCapabilities = emptySet()
        pager.adapter = null
        adapter = null
        (activity as? cn.freeplayer.mini.MainActivity)?.setHomeFeedStateVisible(false)
        super.onDestroyView()
    }

    private companion object {
        const val STATE_POSITION = "fp_feed_position"
        const val STATE_SOURCE = "fp_feed_source"
    }
}

/** A scroll can report multiple provisional positions; commit only its final destination. */
internal class FeedSelection {
    var position: Int? = null
        private set

    fun commit(position: Int, settled: Boolean, immediate: Boolean = false): Boolean {
        if ((!settled && !immediate) || this.position == position) return false
        this.position = position
        return true
    }

    fun clear() {
        position = null
    }
}

/** A prepared preview can resolve to a different episode than the feed hint. */
internal fun FeedPageView.openFullPlayer(item: Item, sourceId: String, resolvedEpisodeId: String) {
    if (item.id != itemId) return
    val episodeId = resolvedEpisodeId.ifBlank { item.extraString("vid") }
    Router.openPlayer(
        context, item.id, episodeId,
        title = item.title, cover = item.cover, sourceId = sourceId,
        positionMs = if (episodeId.isNotBlank()) playbackPositionMs else 0L,
        albumId = item.extraString("album_id"),
        contentType = item.extraString("content_type"),
    )
}

