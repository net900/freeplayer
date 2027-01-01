package cn.freeplayer.mini.feature.home

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.MainActivity
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.PageTypes
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.isHongguoV2Source
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.source.hongguoFavoriteGroups
import cn.freeplayer.mini.core.source.hongguoShowFavorite
import cn.freeplayer.mini.core.source.isFavoriteAuthError
import cn.freeplayer.mini.core.source.usesHongguoCloudFavorites
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.awaitingSourceChoice
import cn.freeplayer.mini.core.ui.showNeedSource
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvUi
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal fun SourceAdapter.hasCatalogHero(): Boolean = supports(Cap.HERO) && (!isShortDramaHome() || isHongguoV2Source)

/** After the hero scrolls away, keep posters below the status bar, cutout, and a small gap. */
internal fun homeScrolledTopInset(tv: Boolean, scrollY: Int, threshold: Int, safeTop: Int, extra: Int): Int {
    if (tv || scrollY <= threshold) return 0
    return (safeTop + extra).coerceAtLeast(extra)
}

/** The feed owns all recommendations; the stage, rank and releases have separate endpoints. */
open class ShowcaseHomeFragment : Fragment() {

    private val container get() = MiniApp.container(requireActivity().application)
    private val vm: FeedViewModel by viewModels()
    private val snapshots by lazy {
        ShowcaseSnapshotStore(java.io.File(requireContext().filesDir, "home_snapshots"))
    }

    private lateinit var chrome: LinearLayout
    private lateinit var channelLane: LinearLayout
    private lateinit var stage: ShowcaseStage
    private lateinit var channels: HorizontalScrollView
    private var safeTop = 0
    private var historyHost: LinearLayout? = null
    private var historyAdapter: ShowcaseShelf? = null
    private var history: List<LibraryEntry> = emptyList()
    private var libraryJob: Job? = null
    private var playJob: Job? = null
    private var favoriteJob: Job? = null
    private var savedIds = emptySet<String>()
    private lateinit var body: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private var heroItems: List<Item> = emptyList()
    private lateinit var hero: ShowcaseHeroView
    private lateinit var noticeBar: LinearLayout
    private lateinit var noticeText: TextView
    private lateinit var sections: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var footerMore: FpButton
    private lateinit var footerNoMore: TextView
    private lateinit var stateView: FpStateView

    private var feedRowHost: LinearLayout? = null
    private var feedRowAdapter: ShowcaseShelf? = null
    private var rankRowHost: LinearLayout? = null
    private var rankRowAdapter: ShowcaseShelf? = null
    private var newRowHost: LinearLayout? = null
    private var newRowAdapter: ShowcaseShelf? = null

    private var feedState: FeedUiState = FeedUiState()
    private var feedStateReceived = false
    private var rankItems: List<Item> = emptyList()
    private var newItems: List<Item> = emptyList()

    private var sourceStatus: SourceStatus = SourceStatus.Idle
    private var boundAdapter: SourceAdapter? = null

    private var sectionsKey = ""
    private var sectionsBatch = 0
    private var sectionsLoading = 0
    private var sectionsLoaded = false
    private var sectionError: String? = null
    private var searchAction: View? = null
    private val sectionJobs = mutableListOf<Job>()

    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        val root = Ui.column(context).apply { background = Ui.atmosphere(context, Tokens.dark) }

        safeTop = 0
        chrome = Ui.row(context, Gravity.CENTER_VERTICAL or Gravity.END).apply { visibility = View.GONE }
        channelLane = Ui.row(context).apply { visibility = View.GONE }
        val host = parentFragment as? HomeHostFragment
        if (!Tokens.isTv(context) && host?.inCatalog == true) {
            // Separate from the banner search action; it must also work when hero loading fails.
            channelLane.addView(FpIconButton(context, FpIcons.play_arrow).apply {
                setTint(Tokens.dark.accent)
                contentDescription = getString(R.string.nav_short_feed)
                setOnClickListener { host.showCatalog(false) }
            }, Ui.lp(Ui.dp(context, 48), Ui.dp(context, 48)))
        }
        channels = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            visibility = View.GONE
        }
        if (!tv) root.addView(chrome, rowWrapperLp())
        body = FrameLayout(context)
        scroll = (if (tv) TvCatalogScroll(context) else ScrollView(context)).apply {
            isFocusable = false
            isFillViewport = true
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
        }
        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(context, when {
                Tokens.isTv(context) -> 48
                Tokens.isTablet(context) -> 32
                else -> 24
            }))
        }
        scroll.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        hero = ShowcaseHeroView(context, ::openDetail)
        hero.onArtworkFailure = { failed ->
            if (view != null && heroItems.any { it === failed } && boundAdapter === container.sources.active.value) {
                heroItems = heroItems.filterNot { it === failed }
                renderHero()
                if (hero.visibility == View.GONE) sectionError = getString(R.string.state_error)
                renderNotice()
                renderState()
            }
        }
        stage = ShowcaseStage(context, hero)
        content.addView(stage, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        content.addView(channelLane, rowWrapperLp())
        body.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, _, oldRight, _ ->
            // Use the whole opening, including the temporary no-banner chrome, to avoid
            // resizing the artwork just because that row moved into the scroll content.
            val widthChanged = right - left != oldRight - oldLeft
            val target = bannerHeight(right - left, bottom - top + chrome.height)
            if (target > 0 && (stage.layoutParams.height <= 0 || widthChanged)) {
                stage.layoutParams = stage.layoutParams.apply { height = target }
            }
            scroll.post { fitFirstShelf() }
        }
        noticeBar = buildNoticeBar()
        content.addView(noticeBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = sidePadding()
            rightMargin = sidePadding()
            topMargin = Ui.dp(context, 8)
        })

        sections = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(sections, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sections.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitFirstShelf() }

        if (tv) {
            (scroll as TvCatalogScroll).also {
                it.hero = hero
                it.channels = channelLane
                it.notice = noticeBar
                it.sections = sections
            }
        }
        footer = buildFooter()
        content.addView(footer, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        body.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stateView = FpStateView(context).apply {
            useCinemaInk()
            visibility = View.GONE
        }
        body.addView(stateView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(body, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight = 1f))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val base = when { tv -> 48; Tokens.isTablet(context) -> 32; else -> 24 }
            safeTop = if (tv) 0 else bars.top
            val scrolledTop = homeScrolledTopInset(
                tv = tv,
                scrollY = scroll.scrollY,
                threshold = Ui.dp(context, 8),
                safeTop = safeTop,
                extra = Ui.dp(context, 8),
            )
            root.setPadding(bars.left, scrolledTop, bars.right, 0)
            root.clipToPadding = true
            root.clipChildren = true
            renderOpening()
            val extraBottom = if (tv || Tokens.isTablet(context)) bars.bottom else 0
            content.setPadding(0, 0, 0, Ui.dp(context, base) + extraBottom)
            applyScrolledStatusInset(scroll.scrollY)
            insets
        }
        root.requestApplyInsets()
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext()
        sourceStatus = container.sources.status.value

        val threshold = Ui.dp(context, 420)
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            hero.updateExposure()
            applyScrolledStatusInset(scrollY)
            if (scrollY + scroll.height >= content.height - threshold) maybeLoadMore()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { container.sources.active.collect { onActive(it) } }
                launch {
                    container.sources.status.collect { status ->
                        sourceStatus = status
                        if (status is SourceStatus.Ready) onActive(container.sources.active.value)
                        else if (!hasContent()) renderState()
                    }
                }
                launch { vm.state.collect { onFeedState(it) } }
                launch {
                    combine(container.sources.account, container.sources.loginEpoch) { _, _ -> Unit }.collect {
                        if (boundAdapter?.usesHongguoCloudFavorites() == true && !isHidden) {
                            refreshLibrary()
                            renderHero()
                        }
                    }
                }
            }
        }
        // Build the current source immediately; the collectors above will
        // re-emit the same values and become no-ops if nothing changed.
        onActive(container.sources.active.value)
        renderState()
    }

    override fun onResume() {
        super.onResume()
        if (::hero.isInitialized) {
            refreshLibrary()
            renderHero()
            hero.setResumed(!isHidden)
        }
    }

    override fun onPause() {
        playJob?.cancel()
        if (::hero.isInitialized) hero.setResumed(false)
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) playJob?.cancel()
        if (!hidden && isResumed && view != null) {
            refreshLibrary()
            renderHero()
        }
        if (::hero.isInitialized) {
            hero.setResumed(!hidden && isResumed && view != null)
            if (view != null) reportHeroVisibility(!hidden && hero.visibility == View.VISIBLE)
        }
    }

    override fun onDestroyView() {
        reportHeroVisibility(false)
        hero.setResumed(false)
        hero.onArtworkFailure = null
        resetSourceContent()
        boundAdapter = null
        searchAction = null
        libraryJob = null
        playJob = null
        favoriteJob = null
        super.onDestroyView()
    }

    // ------------------------------------------------------------------ source

    private fun onActive(adapter: SourceAdapter?) {
        if (!isAdded || view == null) return
        if (adapter !== container.sources.active.value) return
        if (adapter !== boundAdapter) {
            // FeedViewModel may retain a same-id feed without emitting it again. All
            // independently fetched sections must still bind to the new adapter.
            val keepFeed = adapter != null && adapter.record.id == boundAdapter?.record?.id
            resetSourceContent(keepFeed)
            boundAdapter = adapter
        }
        ensureSearchAction(adapter)
        if (adapter == null) {
            renderAll()
            return
        }
        val rebuilt = ensureSections(adapter)
        // The feed can arrive before active while the TV Home tab is stopped.
        if (rebuilt && adapter.supports(Cap.FEED) && vm.state.value.sourceId == adapter.record.id) {
            onFeedState(vm.state.value)
        }
        renderAll()
        if (rebuilt) {
            if (isResumed) refreshLibrary()
            val sourceId = adapter.record.id
            viewLifecycleOwner.lifecycleScope.launch {
                val snapshot = withContext(Dispatchers.IO) { snapshots.load(sourceId) }
                if (!isActive(adapter)) return@launch
                var restored = false
                if (snapshot != null) {
                    val snappedHero = if (adapter.hasCatalogHero()) snapshot.hero else emptyList()
                    val snappedRank = if (adapter.supports(Cap.RANK)) snapshot.rank else emptyList()
                    val snappedNew = if (adapter.supports(Cap.NEW)) snapshot.fresh else emptyList()
                    if (snappedHero.isNotEmpty() || snappedRank.isNotEmpty() || snappedNew.isNotEmpty()) {
                        heroItems = snappedHero
                        rankItems = snappedRank
                        newItems = snappedNew
                        renderAll()
                        StartupTrace.markOnce(
                            "showcase_snapshot_restored",
                            "hero=${snappedHero.size} rank=${snappedRank.size} new=${snappedNew.size}",
                        )
                        StartupTrace.markOnce("first_content", "surface=showcase snapshot=1")
                        if (adapter.usesHongguoCloudFavorites() && snappedHero.isNotEmpty()) refreshLibrary()
                        restored = true
                    }
                }
                // Give the first feed/playback plan a head start on the JS
                // sandbox before refreshing sections in the background.
                if (restored) delay(SNAPSHOT_REFRESH_DELAY_MS)
                if (isActive(adapter) && sectionJobs.isEmpty() && !sectionsLoaded) loadSections(adapter)
            }
        }
    }

    private fun ensureSearchAction(adapter: SourceAdapter?) {
        val context = requireContext()
        if (Tokens.isTv(context)) return // TV navigation already owns search.
        if (adapter?.supports(Cap.SEARCH) != true) {
            searchAction?.let { (it.parent as? ViewGroup)?.removeView(it) }
            searchAction = null
            return
        }
        if (searchAction == null) {
            searchAction = FpIconButton(context, FpIcons.search).apply {
                contentDescription = getString(R.string.nav_search)
                setTint(Tokens.dark.text)
                icon.homeShadow()
                setOnClickListener { Router.openSearch(context) }
            }
        }
    }

    private fun reportHeroVisibility(visible: Boolean) {
        if (Tokens.isTv(requireContext())) (activity as? MainActivity)?.setCatalogHeroVisible(visible)
    }

    /** No catalogue masthead over real artwork. Channels move beneath it; search sits on the still. */
    private fun renderOpening() {
        val tv = Tokens.isTv(requireContext())
        val hasBanner = hero.visibility == View.VISIBLE
        stage.visibility = if (hasBanner) View.VISIBLE else View.GONE
        val lane = if (tv || hasBanner || (parentFragment as? HomeHostFragment)?.inCatalog == true) channelLane else chrome
        if (channels.parent !== lane) {
            (channels.parent as? ViewGroup)?.removeView(channels)
            lane.addView(channels, 0, Ui.lp(0, weight = 1f))
        }
        channelLane.visibility = if (lane === channelLane && (channels.visibility == View.VISIBLE || channelLane.childCount > 1)) View.VISIBLE else View.GONE
        if (tv) return

        val search = searchAction
        val edge = sidePadding() - Ui.dp(requireContext(), 10)
        if (hasBanner) {
            stage.placeSearch(search, safeTop, edge)
        } else if (search != null && search.parent !== chrome) {
            (search.parent as? ViewGroup)?.removeView(search)
            val size = Ui.dp(requireContext(), 48)
            chrome.addView(search, Ui.lp(size, size).apply { marginEnd = edge })
        }
        chrome.setPadding(0, safeTop, 0, 0)
        chrome.visibility = if (!hasBanner && (safeTop > 0 || channels.visibility == View.VISIBLE || search != null)) View.VISIBLE else View.GONE
    }

    /** After the hero leaves, keep scrolled rows below the status bar. */
    private fun applyScrolledStatusInset(scrollY: Int) {
        if (Tokens.isTv(requireContext()) || !::scroll.isInitialized) return
        if (safeTop <= 0) {
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(scroll)
            safeTop = insets?.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout(),
            )?.top ?: 0
            if (safeTop <= 0) safeTop = Ui.dp(requireContext(), 28)
        }
        val top = homeScrolledTopInset(
            tv = false,
            scrollY = scrollY,
            threshold = Ui.dp(requireContext(), 8),
            safeTop = safeTop,
            extra = Ui.dp(requireContext(), 8),
        )
        val root = view as? ViewGroup
        if (root != null && root.paddingTop != top) {
            root.setPadding(root.paddingLeft, top, root.paddingRight, root.paddingBottom)
        }
        root?.clipToPadding = true
        root?.clipChildren = true
        if (scroll.paddingTop != 0) {
            scroll.setPadding(scroll.paddingLeft, 0, scroll.paddingRight, scroll.paddingBottom)
        }
        scroll.clipToPadding = true
        scroll.clipChildren = true
    }

    /** Keep the first poster shelf, including titles, fully above the dock. */
    private fun fitFirstShelf() {
        if (!isAdded || Tokens.isTv(requireContext()) || Tokens.isTablet(requireContext())) return
        if (!::scroll.isInitialized || scroll.scrollY > 0 || stage.visibility != View.VISIBLE) return
        val viewport = scroll.height
        if (viewport <= 0 || body.width <= 0) return
        var shelfBottom = 0
        val sectionsTop = sections.top
        for (i in 0 until sections.childCount) {
            val child = sections.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.height <= 0) continue
            val top = sectionsTop + child.top
            if (top < viewport) shelfBottom = maxOf(shelfBottom, sectionsTop + child.bottom)
        }
        if (shelfBottom <= 0 && feedRowHost?.visibility == View.VISIBLE) {
            shelfBottom = (feedRowHost?.bottom ?: 0) + sectionsTop
        }
        if (shelfBottom <= 0) return
        val maxHero = bannerHeight(body.width, viewport + chrome.height)
        val minHero = Ui.dp(requireContext(), 148)
        val gap = Ui.dp(requireContext(), 44)
        val current = stage.layoutParams.height.takeIf { it > 0 } ?: maxHero
        val overflow = shelfBottom + gap - viewport
        val target = if (overflow > 0) {
            (current - overflow).coerceIn(minHero, maxHero)
        } else {
            current.coerceAtMost(maxHero)
        }
        if (target > 0 && stage.layoutParams.height != target) {
            stage.layoutParams = stage.layoutParams.apply { height = target }
        }
    }

    private fun resetSourceContent(keepFeed: Boolean = false) {
        playJob?.cancel()
        sectionsBatch++
        sectionJobs.forEach { it.cancel() }
        sectionJobs.clear()
        if (!keepFeed) {
            feedState = FeedUiState()
            feedStateReceived = false
        }
        heroItems = emptyList()
        sectionsLoading = 0
        sectionsLoaded = false
        sectionError = null
        sectionsKey = ""
        libraryJob?.cancel()
        favoriteJob?.cancel()
        history = emptyList()
        historyAdapter = null
        historyHost = null
        savedIds = emptySet()
        hero.setSaved(savedIds)
        channels.removeAllViews()
        channels.visibility = View.GONE
        rankItems = emptyList()
        newItems = emptyList()
        feedRowHost = null
        feedRowAdapter = null
        rankRowHost = null
        rankRowAdapter = null
        newRowHost = null
        newRowAdapter = null
        sections.removeAllViews()
        hero.setItems(emptyList(), false)
        scroll.scrollTo(0, 0)
        channels.scrollTo(0, 0)
    }

    // ------------------------------------------------------------------ feed

    private fun onFeedState(state: FeedUiState) {
        if (!isAdded || view == null) return
        val adapter = boundAdapter ?: return
        if (!isActive(adapter) || !adapter.supports(Cap.FEED) || state.sourceId != adapter.record.id) return
        if (state.items.isEmpty() && !state.loading && !state.empty && state.error == null) return
        feedState = state
        feedStateReceived = true
        renderFeedRow()
        if (state.items.isNotEmpty()) StartupTrace.markOnce("first_content", "surface=showcase feed_items=${state.items.size}")
        renderFooter()
        renderNotice()
        renderState()
    }

    private fun feedVisibleItems(): List<Item> {
        val adapter = boundAdapter ?: return emptyList()
        return if (adapter.supports(Cap.FEED)) feedState.items else emptyList()
    }

    private fun hasContent(): Boolean {
        val adapter = boundAdapter ?: return false
        val posterContent = feedVisibleItems().isNotEmpty() ||
            (adapter.supports(Cap.RANK) && rankItems.isNotEmpty()) ||
            (adapter.supports(Cap.NEW) && newItems.isNotEmpty())
        if (posterContent || hero.visibility == View.VISIBLE || historyHost?.visibility == View.VISIBLE) return true
        // A source may expose only category shortcuts or the calendar. Those
        // are still a usable directory, so do not cover them with an empty
        // state just because it has no feed/rank/new rows.
        val hasStreamRows = adapter.supports(Cap.FEED) ||
            adapter.supports(Cap.RANK) ||
            adapter.supports(Cap.NEW)
        return !hasStreamRows && hasStructuralSections(adapter)
    }

    private fun hasStructuralSections(adapter: SourceAdapter): Boolean =
        adapter.supports(Cap.CALENDAR) ||
            adapter.supports(Cap.CATEGORY)

    private fun categoryShortcuts(adapter: SourceAdapter): List<CategoryShortcut> =
        adapter.uiManifest.navigation
            .flatMap { it.items }
            .filter { it.page == PageTypes.LIST_CATEGORY }
            .mapNotNull { item ->
                val title = item.title
                if (title.isBlank()) return@mapNotNull null
                val tag = item.params["tags"] ?: item.params["tag"] ?: item.params["type"] ?: ""
                CategoryShortcut(title, tag)
            }
            .distinctBy { it.title + "|" + it.tag }

    private fun maybeLoadMore() {
        val adapter = boundAdapter ?: return
        if (!adapter.supports(Cap.FEED)) return
        val state = feedState
        if (state.next.isEmpty() || state.loading || state.loadingMore) return
        vm.loadMore()
    }

    // --------------------------------------------------------------- sections

    private fun ensureSections(adapter: SourceAdapter): Boolean {
        val key = buildString {
            append(adapter.record.id)
            append('#')
            append(adapter.capabilities.sorted().joinToString(","))
            append('#')
            adapter.uiManifest.homeTabs.forEach { tab -> append(tab.title).append(':').append(tab.channel).append(';') }
            adapter.uiManifest.navigation.forEach { group ->
                group.items.forEach { item ->
                    append(item.page).append(':').append(item.title).append(':')
                    item.params.entries.forEach { entry ->
                        append(entry.key).append('=').append(entry.value).append('&')
                    }
                    append(';')
                }
            }
        }
        if (key == sectionsKey) return false
        sectionsKey = key
        heroItems = emptyList()
        rankItems = emptyList()
        newItems = emptyList()
        sections.removeAllViews()
        feedRowHost = null
        feedRowAdapter = null
        rankRowHost = null
        rankRowAdapter = null
        newRowHost = null
        newRowAdapter = null

        buildChannels(adapter)
        historyHost = null
        historyAdapter = null
        if (adapter.supports(Cap.PLAY)) {
            val (host, rowAdapter) = buildPosterRow(
                getString(R.string.action_continue_watch), ShowcaseShelf.Style.RESUME, null,
            )
            sections.addView(host, rowWrapperLp())
            historyHost = host
            historyAdapter = rowAdapter
            renderHistory()
        }
        if (adapter.supports(Cap.FEED)) {
            val more: (() -> Unit)? = if (adapter.supports(Cap.CATEGORY)) {
                { Router.openCategory(requireContext(), getString(R.string.feed_all)) }
            } else {
                null
            }
            val (host, rowAdapter) = buildPosterRow(
                title = getString(R.string.fp_home_picks),
                style = ShowcaseShelf.Style.POSTERS,
                more = more,
            )
            sections.addView(host, rowWrapperLp())
            feedRowHost = host
            feedRowAdapter = rowAdapter
        }
        if (adapter.supports(Cap.RANK)) {
            val (host, rowAdapter) = buildPosterRow(
                title = getString(R.string.nav_rank),
                style = ShowcaseShelf.Style.CHART,
                more = { Router.openRank(requireContext(), getString(R.string.nav_rank)) },
            )
            sections.addView(host, rowWrapperLp())
            rankRowHost = host
            rankRowAdapter = rowAdapter
        }
        if (adapter.supports(Cap.NEW)) {
            val (host, rowAdapter) = buildPosterRow(
                title = getString(R.string.nav_new),
                style = ShowcaseShelf.Style.RELEASES,
                more = { Router.openNew(requireContext(), getString(R.string.nav_new)) },
            )
            sections.addView(host, rowWrapperLp())
            newRowHost = host
            newRowAdapter = rowAdapter
        }
        return true
    }

    private fun buildPosterRow(
        title: String,
        style: ShowcaseShelf.Style,
        more: (() -> Unit)?,
    ): Pair<LinearLayout, ShowcaseShelf> {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        val palette = Tokens.dark
        val host = Ui.column(context).apply { visibility = View.GONE }
        val header = Ui.row(context).apply {
            minimumHeight = Ui.dp(context, if (tv) 56 else 48)
            clipChildren = false
        }
        header.addView(Ui.display(context, title, if (tv) 27f else 21f, palette.text, maxLines = 1), Ui.lp(0, weight = 1f))
        if (more != null) {
            val browse = Ui.text(context, getString(R.string.action_view_all), if (tv) 17f else 14f, palette.accent, bold = true).apply {
                isFocusable = true
                minimumHeight = header.minimumHeight
                gravity = Gravity.CENTER
                setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0)
                setOnClickListener { more() }
                homeFocus(1.1f)
            }
            header.addView(browse)
        }
        host.addView(header, rowWrapperLp().apply {
            leftMargin = sidePadding()
            rightMargin = sidePadding() - Ui.dp(context, 10)
            topMargin = Ui.dp(context, if (tv) 20 else 16)
        })
        val edge = sidePadding()
        val recycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            isFocusable = false
            isHorizontalScrollBarEnabled = false
            if (BuildConfig.TV_EDITION) {
                clipChildren = false
                clipToPadding = false
            }
            val gap = Ui.dp(context, if (tv) 10 else 6)
            setPadding(edge, gap, edge, gap)
            clipToPadding = false
            isNestedScrollingEnabled = false
            itemAnimator = null
        }
        val open: ((Item) -> Unit)? = when {
            style == ShowcaseShelf.Style.RESUME -> ::resumeItem
            boundAdapter?.supports(Cap.DETAIL) == true -> ::openDetail
            canPlay() -> ::playItem
            else -> null
        }
        val rowAdapter = ShowcaseShelf(style, open)
        recycler.adapter = rowAdapter
        host.addView(recycler, rowWrapperLp())
        return host to rowAdapter
    }

    /** Filter entries from the manifest rather than inventing a fixed genre list. */
    private fun buildChannels(adapter: SourceAdapter) {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        val inset = Ui.dp(context, if (tv) 16 else 10)
        val row = Ui.row(context).apply {
            setPadding(sidePadding() - inset, 0, sidePadding() - inset, 0)
            clipToPadding = false
            clipChildren = false
        }
        fun channel(label: String, onClick: () -> Unit) {
            if (label.isBlank()) return
            val tvEdition = BuildConfig.TV_EDITION && tv
            row.addView(Ui.text(context, label, if (tv) 18f else 15f, Tokens.dark.text, bold = true, maxLines = 1).apply {
                gravity = Gravity.CENTER
                minimumWidth = Ui.dp(context, 48)
                minimumHeight = Ui.dp(context, if (tv) 56 else 48)
                if (tvEdition) {
                    setPadding(Ui.dp(context, 18), 0, Ui.dp(context, 18), 0)
                    background = TvUi.pillBackground(context)
                    setTextColor(TvUi.pillTextColors(context))
                } else {
                    setPadding(inset, 0, inset, 0)
                    homeShadow()
                }
                isFocusable = true
                if (tvEdition) FocusHelper.attach(this, 1.05f) else homeFocus(1.1f)
                setOnClickListener { onClick() }
            }, Ui.lp())
        }
        if (adapter.supports(Cap.CATEGORY)) {
            val shortcuts = categoryShortcuts(adapter).filter { it.tag.isNotBlank() }
            shortcuts.forEach { shortcut ->
                channel(shortcut.title) { Router.openCategory(context, shortcut.title, shortcut.tag) }
            }
            // Keep the catch-all Categories chip off a source-language genre row.
            if (shortcuts.isEmpty()) {
                val all = getString(R.string.nav_category)
                channel(all) { Router.openCategory(context, all) }
            }
        } else if (adapter.supports(Cap.FEED)) {
            val tabs = adapter.feedTabs(getString(R.string.fp_home_picks))
            if (tabs.size > 1) tabs.forEachIndexed { index, tab ->
                channel(tab.title) {
                    if (tab.requiresAuth && !adapter.account.loggedIn) Router.openLogin(context)
                    else vm.selectTab(index)
                }
            }
        }
        channels.removeAllViews()
        channels.addView(row, Ui.frameLp())
        channels.visibility = if (row.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun rowWrapperLp(): LinearLayout.LayoutParams =
        Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun sidePadding(): Int =
        Ui.dp(requireContext(), when {
            Tokens.isTv(requireContext()) -> 48
            Tokens.isTablet(requireContext()) -> 28
            else -> 20
        })

    // ---------------------------------------------------------------- sections

    private fun loadSections(adapter: SourceAdapter) {
        if (!isAdded || view == null) return
        val batch = ++sectionsBatch
        sectionJobs.forEach { it.cancel() }
        sectionJobs.clear()
        sectionsLoading = 0
        sectionsLoaded = false
        sectionError = null

        fun current() = batch == sectionsBatch && isActive(adapter)

        fun launchSection(fetch: suspend () -> List<Item>, apply: (List<Item>) -> Unit) {
            sectionsLoading++
            sectionJobs += viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val items = withContext(Dispatchers.IO) { fetch() }
                    if (current()) apply(items)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (current()) sectionError = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.state_error)
                } finally {
                    if (current()) {
                        sectionsLoading--
                        sectionsLoaded = sectionsLoading == 0
                        // Serialize/write the combined snapshot once all shelves settle
                        // instead of rewriting the whole file after each shelf.
                        if (sectionsLoaded) persistSections(adapter)
                        renderNotice()
                        renderState()
                    }
                }
            }
        }

        if (adapter.hasCatalogHero()) {
            launchSection({ adapter.hero() }) {
                heroItems = it
                renderHero()
                if (it.isNotEmpty()) StartupTrace.markOnce("first_content", "surface=showcase hero_items=${it.size}")
                if (adapter.usesHongguoCloudFavorites() && it.isNotEmpty()) refreshLibrary()
            }
        }
        if (adapter.supports(Cap.RANK)) {
            launchSection({ adapter.rank(limit = 12).items }) {
                rankItems = it; renderRankRow()
                if (it.isNotEmpty()) StartupTrace.markOnce("first_content", "surface=showcase rank_items=${it.size}")
            }
        }
        if (adapter.supports(Cap.NEW)) {
            launchSection({ adapter.newItems(gender = "2", cursor = "", limit = 12).items }) {
                newItems = it; renderNewRow()
                if (it.isNotEmpty()) StartupTrace.markOnce("first_content", "surface=showcase new_items=${it.size}")
            }
        }
        sectionsLoaded = sectionsLoading == 0
        renderNotice()
        renderState()
    }

    private fun persistSections(adapter: SourceAdapter) {
        if (!isActive(adapter)) return
        val sourceId = adapter.record.id
        val hero = heroItems
        val rank = rankItems
        val fresh = newItems
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            runCatching { snapshots.save(sourceId, hero, rank, fresh) }
        }
    }

    // ----------------------------------------------------------------- render

    private fun renderAll() {
        if (!isAdded || view == null) return
        renderFeedRow()
        renderRankRow()
        renderNewRow()
        renderHero()
        renderFooter()
        renderNotice()
        renderState()
    }

    private fun renderFeedRow() {
        val items = feedVisibleItems()
        feedRowAdapter?.submitList(items)
        feedRowHost?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun renderRankRow() {
        val items = rankItems.take(MAX_ROW_ITEMS)
        rankRowAdapter?.submitList(items)
        rankRowHost?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun renderNewRow() {
        val items = newItems.take(MAX_ROW_ITEMS)
        newRowAdapter?.submitList(items)
        newRowHost?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun renderHero() {
        val adapter = boundAdapter
        val items = if (adapter?.hasCatalogHero() == true) heroItems else emptyList()
        val canOpenDetail = adapter?.supports(Cap.DETAIL) == true
        val focused = hero.hasFocus()
        val showFavorite = adapter != null && (!adapter.usesHongguoCloudFavorites() ||
            adapter.supports(Cap.FAVORITE) && (adapter.account.loggedIn || adapter.supports(Cap.AUTH)))
        hero.setItems(items, canOpenDetail, container.settings.dataSaverActive(),
            onPlay = if (canPlay()) ::playItem else null,
            onFavorite = if (showFavorite && (canOpenDetail || canPlay())) ::toggleFavorite else null)
        renderOpening()
        if (!isHidden) reportHeroVisibility(hero.visibility == View.VISIBLE)
        if (focused && !hero.hasFocus()) (scroll as? TvCatalogScroll)?.recoverFocus()
    }

    private fun renderFooter() {
        val adapter = boundAdapter
        val show = adapter?.supports(Cap.FEED) == true && feedVisibleItems().isNotEmpty()
        footer.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) {
            footerMore.setLoading(false)
            return
        }
        footerMore.setLoading(feedState.loadingMore)
        footerMore.visibility = if (feedState.next.isNotEmpty()) View.VISIBLE else View.GONE
        footerNoMore.visibility = if (feedState.next.isEmpty() && !feedState.loading) View.VISIBLE else View.GONE
    }

    private fun renderNotice() {
        val message = if (hasContent()) noticeMessage() else null
        if (message == null) {
            if (noticeBar.hasFocus()) (scroll as? TvCatalogScroll)?.recoverFocus()
            noticeBar.visibility = View.GONE
            return
        }
        noticeText.text = message
        noticeBar.visibility = View.VISIBLE
    }

    private fun noticeMessage(): String? {
        val adapter = boundAdapter ?: return null
        val feedError = feedState.error
        if (adapter.supports(Cap.FEED) && feedError != null) return feedError
        return sectionError
    }

    private fun renderState() {
        if (!isAdded || view == null) return
        val has = hasContent()
        scroll.visibility = if (has) View.VISIBLE else View.GONE
        if (has) {
            stateView.hideState()
            return
        }
        stateView.visibility = View.VISIBLE

        val adapter = boundAdapter
        if (adapter == null) {
            val status = sourceStatus
            if (status is SourceStatus.Error) {
                showErrorState(status.message)
            } else if (container.sources.awaitingSourceChoice()) {
                stateView.showNeedSource(requireContext())
                stateView.setSecondaryAction(null, null)
            } else {
                showLoadingState()
            }
            return
        }

        if (sourceStatus == SourceStatus.Loading) {
            showLoadingState()
            return
        }
        val statusFailure = sourceStatus
        if (statusFailure is SourceStatus.Error) {
            showErrorState(statusFailure.message)
            return
        }

        val feedCapable = adapter.supports(Cap.FEED)
        val rankCapable = adapter.supports(Cap.RANK)
        val newCapable = adapter.supports(Cap.NEW)
        val feedError = feedState.error
        val sectionFailure = sectionError
        when {
            !feedCapable && !rankCapable && !newCapable && !adapter.hasCatalogHero() -> showNoHomeState()
            sectionsLoading > 0 || (feedCapable && feedState.loading) -> showLoadingState()
            feedCapable && feedError != null -> showErrorState(feedError)
            sectionFailure != null -> showErrorState(sectionFailure)
            feedCapable && feedState.empty -> showEmptyState()
            sectionsLoaded && (!feedCapable || feedStateReceived) -> showEmptyState()
            else -> showLoadingState()
        }
    }

    private fun showLoadingState() {
        stateView.showLoading(loadingText())
        stateView.setSecondaryAction(null, null)
    }

    private fun showErrorState(message: String) {
        stateView.showError(
            messageText = message,
            actionText = getString(R.string.action_retry),
            onAction = { retryAll() },
        )
        stateView.setSecondaryAction(getString(R.string.nav_settings)) {
            Router.openSettings(requireContext())
        }
    }

    private fun showEmptyState() {
        stateView.showEmpty(
            getString(R.string.state_empty),
            "",
            getString(R.string.action_refresh),
            { retryAll() },
        )
        stateView.setSecondaryAction(getString(R.string.nav_settings)) {
            Router.openSettings(requireContext())
        }
    }

    private fun showNoHomeState() {
        stateView.showEmpty(
            getString(R.string.showcase_no_home_content),
            "",
            getString(R.string.nav_settings),
            { Router.openSettings(requireContext()) },
        )
        stateView.setSecondaryAction(null, null)
    }

    private fun loadingText(): String = getString(R.string.state_loading)

    // ---------------------------------------------------------------- actions

    private fun isActive(source: SourceAdapter): Boolean = isAdded && view != null &&
        boundAdapter === source && container.sources.active.value === source

    private fun canPlay(): Boolean {
        val adapter = boundAdapter ?: return false
        // PlayerActivity resolves the first episode when no episode id is supplied.
        return adapter.supports(Cap.PLAY) && adapter.supports(Cap.EPISODES)
    }

    private fun playItem(item: Item) {
        if (!canPlay()) return
        val source = boundAdapter ?: return
        if (!isActive(source)) return
        // The visible shelf is limited to twelve titles, not the user's full history.
        playJob?.cancel()
        playJob = viewLifecycleOwner.lifecycleScope.launch {
            val entry = try {
                container.library.historyFor(source.record.id, item.id)?.takeIf {
                    it.episodeId.isNotBlank() && it.positionMs > 0 && (it.durationMs <= 0 || it.positionMs < it.durationMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                history.firstOrNull { it.itemId == item.id && it.sourceId == source.record.id }
            }
            if (!isResumed || isHidden || !isActive(source)) return@launch
            Router.openPlayer(requireContext(), item.id, entry?.episodeId ?: item.extraString("vid"),
                entry?.episodeIndex ?: 0, item.title, item.cover, source.record.id, entry?.positionMs ?: 0L,
                contentType = item.extraString("content_type"))
        }
    }

    private fun resumeItem(item: Item) {
        val source = boundAdapter ?: return
        if (!source.supports(Cap.PLAY) || !isActive(source)) return
        val entry = history.firstOrNull { it.itemId == item.id && it.sourceId == source.record.id } ?: return
        Router.openPlayer(requireContext(), entry.itemId, entry.episodeId, entry.episodeIndex,
            entry.title, entry.cover, entry.sourceId, entry.positionMs,
            contentType = item.extraString("content_type"))
    }

    private fun renderHistory() {
        historyAdapter?.submitHistory(history)
        historyHost?.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun refreshLibrary() {
        val source = boundAdapter ?: return
        val id = source.record.id
        val library = container.library
        val epoch = container.sources.loginEpoch.value
        val user = source.account.userId
        val hongguo = source.usesHongguoCloudFavorites()
        if (hongguo) {
            savedIds = emptySet()
            hero.setSaved(savedIds)
        }
        libraryJob?.cancel()
        libraryJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val recent = withContext(Dispatchers.IO) {
                    if (source.supports(Cap.PLAY)) continuing(library.history(), id) else emptyList()
                }
                if (!isActive(source)) return@launch
                if (history != recent) {
                    history = recent
                    renderHistory()
                    renderNotice()
                    renderState()
                }
                val ids = if (hongguo) {
                    if (!source.account.loggedIn || !source.supports(Cap.FAVORITE) || heroItems.isEmpty() || favoriteJob?.isActive == true) return@launch
                    source.hongguoFavoriteGroups().filter { it.hasShowFavorite }.mapTo(mutableSetOf()) { it.item.id }
                } else withContext(Dispatchers.IO) {
                    library.favorites().asSequence().filter { it.sourceId == id }.map { it.itemId }.toSet()
                }
                if (isActive(source) && (!hongguo || (source.account.loggedIn && user == source.account.userId &&
                        epoch == container.sources.loginEpoch.value))) {
                    savedIds = ids
                    hero.setSaved(ids)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed local read must not block the source or its retry action.
            }
        }
    }

    private fun toggleFavorite(item: Item) {
        val source = boundAdapter ?: return
        val id = source.record.id
        if (!isActive(source) || favoriteJob?.isActive == true) return
        val cloud = source.supports(Cap.FAVORITE)
        val hongguo = source.usesHongguoCloudFavorites()
        if (hongguo && !cloud) return
        if (cloud && source.supports(Cap.AUTH) && (hongguo || source.manifest?.auth?.required == true) && !source.account.loggedIn) {
            Router.openLogin(requireContext())
            return
        }
        if (hongguo && !source.account.loggedIn) return
        val epoch = container.sources.loginEpoch.value
        val user = source.account.userId
        fun owns() = isActive(source) && (!hongguo || (source.account.loggedIn && user == source.account.userId &&
            epoch == container.sources.loginEpoch.value))
        val library = container.library
        if (hongguo) libraryJob?.cancel()
        favoriteJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                // The feed's favorite ids are not namespaced. Read the actual source/item pair.
                val target = if (hongguo) {
                    val save = !source.hongguoShowFavorite(item.id)
                    if (!owns()) return@launch
                    source.setFavorite(item.id, save)
                    save
                } else withContext(Dispatchers.IO) {
                    val save = !library.isFavorite(id, item.id)
                    if (cloud) source.setFavorite(item.id, save)
                    library.setFavorite(id, item, save)
                    save
                }
                if (!owns()) return@launch
                savedIds = if (target) savedIds + item.id else savedIds - item.id
                hero.setSaved(savedIds)
                if (!hongguo) refreshLibrary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (owns()) {
                    if (hongguo && e.isFavoriteAuthError() && source.supports(Cap.AUTH)) Router.openLogin(requireContext())
                    else FpToast.show(requireContext(), getString(R.string.fp_home_save_error))
                }
            }
        }
    }

    private fun openDetail(item: Item) {
        val context = context ?: return
        val source = boundAdapter ?: return
        if (!isActive(source) || !source.supports(Cap.DETAIL)) return
        Router.openDetail(context, item, source.record.id)
    }

    private fun retryAll() {
        val adapter = boundAdapter
        val sources = container.sources
        if (sources.status.value == SourceStatus.Loading || sources.active.value !== adapter) return
        if (adapter != null) {
            if (adapter.supports(Cap.FEED) && (feedState.error != null || feedState.items.isEmpty())) vm.refresh()
            if (sectionError != null || !hasContent()) loadSections(adapter)
            return
        }
        val record = sources.activeRecord.value ?: return
        showLoadingState()
        viewLifecycleOwner.lifecycleScope.launch {
            if (sources.active.value == null && sources.activeRecord.value?.id == record.id &&
                sources.status.value != SourceStatus.Loading) sources.reloadActive()
        }
    }

    private fun buildNoticeBar(): LinearLayout {
        val context = requireContext()
        val palette = Tokens.dark
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8))
        }
        val icon = FpIconView(context)
        icon.setIcon(FpIcons.error_outline, 18, palette.accent)
        bar.addView(icon, Ui.lp(Ui.dp(context, 20), Ui.dp(context, 20)).apply {
            rightMargin = Ui.dp(context, 8)
        })
        noticeText = Ui.text(context, "", if (Tokens.isTv(context)) 15f else 13f, palette.textDim, maxLines = 2)
        bar.addView(noticeText, Ui.lp(weight = 1f))
        val retry = Ui.text(context, getString(R.string.action_retry), if (Tokens.isTv(context)) 15f else 13f, palette.accent, bold = true)
        retry.isFocusable = true
        retry.isClickable = true
        retry.setPadding(Ui.dp(context, 12), Ui.dp(context, 6), 0, Ui.dp(context, 6))
        retry.setOnClickListener { retryAll() }
        retry.minimumHeight = Ui.dp(context, 48)
        retry.homeFocus(1.1f)
        bar.addView(retry)
        return bar
    }

    /** State and footer widgets normally inherit the browse theme. This stage is always dark. */
    private fun View.useCinemaInk() {
        if (!Tokens.palette(context).isLight) return
        fun visit(view: View) {
            when (view) {
                is FpButton -> view.applyPalette(Tokens.dark)
                is TextView -> view.setTextColor(Tokens.dark.text)
                is android.widget.ProgressBar ->
                    view.indeterminateTintList = android.content.res.ColorStateList.valueOf(Tokens.dark.text)
            }
            if (view is ViewGroup && view !is FpButton) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
        }
        visit(this)
    }

    private fun buildFooter(): LinearLayout {
        val context = requireContext()
        val palette = Tokens.dark
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, Ui.dp(context, 16), 0, Ui.dp(context, 8))
        }
        footerMore = FpButton(context, getString(R.string.showcase_load_more), ButtonStyle.SECONDARY)
        footerMore.useCinemaInk()
        footerMore.setOnClickListener { maybeLoadMore() }
        wrap.addView(footerMore, Ui.lp(gravity = Gravity.CENTER))
        footerNoMore = Ui.text(context, getString(R.string.showcase_no_more), 13f, palette.textFaint).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        wrap.addView(footerNoMore, Ui.lp(gravity = Gravity.CENTER).apply {
            topMargin = Ui.dp(context, 6)
        })
        return wrap
    }

    private data class CategoryShortcut(val title: String, val tag: String)

    private companion object {
        const val MAX_ROW_ITEMS = 20
        const val SNAPSHOT_REFRESH_DELAY_MS = 700L
    }
}