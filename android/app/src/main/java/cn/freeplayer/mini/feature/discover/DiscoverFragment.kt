package cn.freeplayer.mini.feature.discover

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.PageTypes
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.awaitingSourceChoice
import cn.freeplayer.mini.core.ui.showNeedSource
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.feature.home.isShortDramaHome
import cn.freeplayer.mini.feature.together.TogetherJoinActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiscoverFragment : Fragment() {
    private val container get() = MiniApp.container(requireActivity().application)
    private lateinit var root: LinearLayout
    private lateinit var header: DiscoverHeader
    private lateinit var nav: LinearLayout
    private lateinit var navScroll: HorizontalScrollView
    private lateinit var rankControls: LinearLayout
    private lateinit var rankPanel: ScrollView
    private lateinit var gallery: GalleryGrid
    private lateinit var stateView: FpStateView
    private var catalogPager: CatalogPager? = null
    private var catalogSection: GallerySection? = null
    private var selectedRoute: CatalogRoute? = null
    private var selectCatalogRoute: ((CatalogRoute) -> Unit)? = null
    private var catalogState: CatalogPageState? = null
    private var selectedManually = false
    private var awaitUsefulContent = false
    private var firstCollection: GallerySection? = null
    private var rankSelection = RankSelection(hongguo = false)
    private var rankMetaJob: Job? = null
    private var rankMetaLoaded = false
    private var rankMetaFailed = false
    private var probeJob: Job? = null
    private var displayedSource: SourceAdapter? = null
    private var displayedCaps = emptySet<String>()
    private var displayedUi: UIManifest? = null
    private var displayedTabs = emptyList<CatalogTab>()
    private val catalogButtons = mutableMapOf<CatalogRoute, TextView>()
    private val sectionJobs = mutableMapOf<String, Job>()

    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        val edge = Ui.dp(context, if (tv) 48 else 16)
        root = Ui.column(context).apply { background = Ui.atmosphere(context) }
        header = DiscoverHeader(context)
        root.addView(header, Ui.lp(MATCH_PARENT))
        nav = Ui.row(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(edge, 0, edge, 0)
        }
        navScroll = HorizontalScrollView(context).apply {
            visibility = View.GONE
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipChildren = false
            clipToPadding = false
            addView(nav)
        }
        root.addView(navScroll, Ui.lp(MATCH_PARENT))
        rankControls = Ui.column(context)
        // On shallow windows keep the last filter rows reachable without pushing the grid offscreen.
        rankPanel = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val remaining = MeasureSpec.getSize(heightMeasureSpec)
                val limit = (remaining / 2).coerceAtLeast(Ui.dp(context, 56))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            isFocusable = false
            visibility = View.GONE
            addView(rankControls, Ui.frameLp(MATCH_PARENT))
        }
        root.addView(rankPanel, Ui.lp(MATCH_PARENT))
        val body = FrameLayout(context)
        root.addView(body, Ui.lp(MATCH_PARENT, 0, 1f))
        gallery = GalleryGrid(context)
        body.addView(gallery, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
        stateView = FpStateView(context)
        body.addView(stateView, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
        stateView.showLoading()
        val bottom = Ui.dp(context, if (tv || Tokens.isTablet(context)) 32 else 24)
        gallery.setPadding(gallery.paddingLeft, 0, gallery.paddingRight, bottom)
        gallery.clipToPadding = true
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets)
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            root.setPadding(bars.left, if (tv) 0 else bars.top + Ui.dp(context, 4), bars.right, 0)
            val extraBottom = if (tv || Tokens.isTablet(context)) bars.bottom else 0
            gallery.setPadding(gallery.paddingLeft, 0, gallery.paddingRight, bottom + extraBottom)
            insets
        }
        root.requestApplyInsets()
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        catalogPager = CatalogPager(viewLifecycleOwner.lifecycleScope, ::isCurrentSource, publish = { state ->
            catalogState = state
            catalogSection?.renderCatalog(state)
            if (state.items.isNotEmpty() || state.status != CatalogStatus.LOADING) finishTopReset()
        })
        // TV scroll is often caused by D-pad focus entering the footer. Load only
        // on OK there, so moving to the button never takes focus away from it.
        if (!Tokens.isTv(requireContext())) gallery.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val section = catalogSection ?: return
                // A layout-only callback (0, 0) must not auto-walk every page.
                if (dy <= 0 || section.posterCount == 0 || catalogPager?.canLoadMore != true ||
                    gallery.lastVisiblePosterOrFooter < section.posterCount - gallery.columnCount) return
                recyclerView.post {
                    if (!isHidden && section === catalogSection &&
                        gallery.lastVisiblePosterOrFooter >= section.posterCount - gallery.columnCount) {
                        catalogPager?.loadMore()
                    }
                }
            }
        })
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val sources = container.sources
                combine(sources.active, sources.status, sources.account) { active, status, account ->
                    Triple(active.takeUnless { status == SourceStatus.Loading }, status, account.loggedIn)
                }.collect { (active, status, loggedIn) ->
                    displaySource(active, loggedIn)
                    if (status == SourceStatus.Ready) maybeProbeRank()
                    if (active == null && status is SourceStatus.Error) {
                        if (sources.activeRecord.value == null) {
                            stateView.showError(messageText = status.message, actionText = getString(R.string.nav_settings)) {
                                Router.openSettings(requireContext())
                            }
                        } else stateView.showError(messageText = status.message) {
                            viewLifecycleOwner.lifecycleScope.launch { sources.reloadActive() }
                        }
                    } else if (active == null && sources.awaitingSourceChoice()) {
                        stateView.showNeedSource(requireContext())
                    } else if (active == null) {
                        stateView.setSecondaryAction(null, null)
                        stateView.showLoading()
                    }
                }
            }
        }
    }

    private fun displaySource(active: SourceAdapter?, loggedIn: Boolean, rankEvidence: Boolean = false) {
        val currentCaps = active?.capabilities.orEmpty().toSet()
        val currentUi = active?.uiManifest
        val short = active?.isShortDramaHome() == true || active?.usesHongguoRank == true
        val currentTabs = if (short && currentUi != null) catalogTabs(currentCaps, currentUi, loggedIn) else emptyList()
        if (displayedSource === active && displayedCaps == currentCaps && displayedUi === currentUi && displayedTabs == currentTabs) return
        val keepManualBrowse = rankEvidence && selectedManually && selectedRoute?.kind != Cap.RANK &&
            catalogSection != null && currentTabs.any { it.route == selectedRoute }
        if (displayedSource !== active) {
            selectedRoute = null
            selectedManually = false
            rankSelection = RankSelection(active?.usesHongguoRank == true)
            rankMetaLoaded = false
            rankMetaFailed = false
            probeJob?.cancel()
            probeJob = null
        } else if (rankEvidence && Cap.RANK !in displayedCaps && !selectedManually) {
            selectedRoute = null
        }
        displayedSource = active
        displayedCaps = currentCaps
        displayedUi = currentUi
        displayedTabs = currentTabs
        reload(active, short, currentTabs, keepManualBrowse)
    }

    private fun maybeProbeRank() {
        val source = displayedSource ?: return
        if (view == null || isHidden || !viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            !source.usesHongguoRank || !isCurrentSource(source) || container.sources.status.value != SourceStatus.Ready ||
            (source.supports(Cap.RANK) && source.supports(Cap.RANK_META)) ||
            probeJob?.isActive == true) return
        probeJob = viewLifecycleOwner.lifecycleScope.launch {
            val before = source.capabilities.toSet()
            try {
                source.confirmRankAvailability()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch // Keep the currently available browse sections usable.
            }
            ensureActive()
            if (!isHidden && isCurrentSource(source) && container.sources.status.value == SourceStatus.Ready) {
                if (source.capabilities.any { it !in before && (it == Cap.RANK || it == Cap.RANK_META) }) {
                    displaySource(source, container.sources.account.value.loggedIn, rankEvidence = true)
                }
            }
        }
    }

    private fun isCurrentSource(source: SourceAdapter): Boolean = container.sources.let {
        it.active.value === source && it.status.value != SourceStatus.Loading
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            probeJob?.cancel()
            probeJob = null
        } else onDiscoverSelected()
    }

    override fun onStop() {
        probeJob?.cancel()
        probeJob = null
        super.onStop()
    }

    /** Main tab reselect and Fragment show are explicit navigation, not detail Back. */
    internal fun onDiscoverSelected() {
        if (view == null || isHidden) return
        selectedManually = false
        val first = displayedTabs.firstOrNull()?.route
        if (first?.kind == Cap.RANK && selectedRoute != first) {
            selectCatalogRoute?.invoke(first)
        } else {
            anchorTop()
            selectedRoute?.let(::revealCatalogTab)
            resetTop()
        }
        maybeProbeRank()
    }

    private fun anchorTop(route: CatalogRoute? = selectedRoute) {
        if (!isHidden && Tokens.isTv(requireContext())) {
            val anchor = catalogButtons[route] ?: nav.getChildAt(0) ?: header.firstAction
            if (!anchor.requestFocus()) root.post {
                // Fragment show effects may not have restored the root's visibility yet.
                if (view === root && !isHidden && (route == null || route == selectedRoute)) anchor.requestFocus()
            }
        }
    }

    private fun resetTop() {
        awaitUsefulContent = if (catalogSection != null) {
            val state = catalogState
            state == null || (state.items.isEmpty() && state.status == CatalogStatus.LOADING)
        } else firstCollection?.hasResult == false
        gallery.resetPosition()
    }

    private fun finishTopReset() {
        if (!awaitUsefulContent) return
        awaitUsefulContent = false
        gallery.resetPosition()
    }

    private fun reload(source: SourceAdapter?, short: Boolean, tabs: List<CatalogTab>, keepCatalog: Boolean) {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        val restoreTvFocus = tv && !isHidden && (nav.hasFocus() || header.hasFocus() ||
            !keepCatalog && (gallery.hasFocus() || rankControls.hasFocus()))
        if (!keepCatalog) {
            sectionJobs.values.forEach { it.cancel() }
            sectionJobs.clear()
            rankMetaJob?.cancel()
            catalogPager?.clear()
            catalogSection = null
            catalogState = null
            firstCollection = null
            selectCatalogRoute = null
            rankControls.removeAllViews()
            rankPanel.visibility = View.GONE
        }
        catalogButtons.clear()
        nav.removeAllViews()
        navScroll.scrollTo(0, 0)
        navScroll.visibility = View.GONE
        header.bind(source, short)
        if (!keepCatalog) gallery.adapter = null
        if (source == null) {
            stateView.showLoading()
            return
        }
        stateView.visibility = View.GONE
        if (short) {
            showCatalog(source, tabs, CatalogColors.forTheme(Tokens.palette(context).isLight), restoreTvFocus, keepCatalog)
            return
        }
        // JS-defined pages declared in the manifest navigation open as generic pages.
        source.uiManifest.navigation.flatMap { it.items }
            .filter { it.page == "page" || it.page == "list" }
            .filter { it.title.isNotBlank() }
            .forEach { entry ->
                channel(entry.title) {
                    if (isCurrentSource(source)) Router.openV2PageFromNav(context, entry)
                }
            }
        // Only real, tagged channels scroll. Collection titles open the full lists.
        if (source.supports(Cap.CATEGORY)) {
            source.uiManifest.navigation.flatMap { it.items }
                .filter { it.page == PageTypes.LIST_CATEGORY && it.title.isNotBlank() }
                .mapNotNull { entry ->
                    val tag = entry.params["tags"] ?: entry.params["tag"] ?: entry.params["type"]
                    tag?.takeIf { it.isNotBlank() }?.let { entry.title to it }
                }.distinctBy { it.second }.forEach { (label, tag) ->
                    channel(label) {
                        if (isCurrentSource(source)) Router.openCategory(context, label, tag)
                    }
                }
        }
        navScroll.visibility = if (nav.childCount == 0) View.GONE else View.VISIBLE
        if (restoreTvFocus) anchorTop()
        val kinds = gallerySections(source.capabilities)
        if (kinds.isEmpty()) {
            if (source.supports(Cap.SEARCH)) {
                stateView.showEmpty(getString(R.string.gallery_search_only), actionText = getString(R.string.nav_search)) {
                    Router.openSearch(context)
                }
            } else {
                stateView.showEmpty(getString(R.string.discover_unsupported), actionText = getString(R.string.nav_settings)) {
                    Router.openSettings(context)
                }
            }
            return
        }
        val sections = kinds.map { kind ->
            lateinit var section: GallerySection
            section = GallerySection(
                kind = kind,
                singleRow = kind == Cap.RANK && kinds.size > 1,
                heading = when {
                    kind == Cap.RANK -> R.string.rank_title
                    kind == Cap.NEW -> R.string.new_title
                    kind == Cap.FEED -> R.string.discover_hot
                    else -> null
                },
                openCollection = when (kind) {
                    Cap.RANK -> { { if (isCurrentSource(source)) Router.openRank(context, getString(R.string.rank_title)) } }
                    Cap.NEW -> { { if (isCurrentSource(source)) Router.openNew(context, getString(R.string.new_title)) } }
                    else -> null
                },
                retry = { if (isCurrentSource(source)) load(source, kind, section) },
                open = { if (isCurrentSource(source)) Router.openDetail(context, it, source.record.id) },
            )
            section.display = source.uiManifest.display
            section
        }
        firstCollection = sections.first()
        gallery.showSections(sections)
        resetTop()
        sections.forEachIndexed { index, section -> load(source, kinds[index], section) }
    }

    private fun channel(label: String, action: () -> Unit): TextView {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        val palette = Tokens.palette(context)
        return Ui.text(context, label, if (tv) 19f else 16f, maxLines = 1).apply {
            minimumWidth = Ui.dp(context, 48)
            minimumHeight = Ui.dp(context, if (tv) 54 else 48)
            maxWidth = Ui.dp(context, if (tv) 240 else 164)
            gravity = Gravity.CENTER
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(palette.accent, palette.text, palette.textDim),
            ))
            isFocusable = true
            contentDescription = label
            setOnClickListener { action() }
            FocusHelper.attach(this, 1.06f)
            nav.addView(this, Ui.lp().apply { marginEnd = Ui.dp(context, if (tv) 28 else 18) })
        }
    }

    private fun TextView.markChannel(chosen: Boolean) {
        isSelected = chosen
        typeface = if (chosen) FpType.display(context) else FpType.body(context)
        foreground = if (chosen) Ui.selectionMark(context, Tokens.palette(context).accent) else null
    }

    private fun showCatalog(
        source: SourceAdapter, tabs: List<CatalogTab>, colors: CatalogColors, restoreTvFocus: Boolean, keepCatalog: Boolean,
    ) {
        val context = requireContext()
        navScroll.visibility = if (tabs.isEmpty()) View.GONE else View.VISIBLE
        tabs.forEach { tab ->
            val label = if (tab.label != 0) getString(tab.label) else tab.sourceTitle
            catalogButtons[tab.route] = channel(label) {
                if (isCurrentSource(source)) {
                    selectedManually = true
                    if (selectedRoute != tab.route) openCatalogRoute(source, tab.route, colors, restoreTvFocus = true)
                    else {
                        anchorTop(tab.route)
                        resetTop()
                    }
                }
            }
        }
        val initial = tabs.firstOrNull { it.route == selectedRoute } ?: tabs.firstOrNull()
        if (initial == null) {
            if (restoreTvFocus) anchorTop()
            if (source.supports(Cap.SEARCH)) stateView.showEmpty(getString(R.string.gallery_search_only),
                actionText = getString(R.string.nav_search)) { Router.openSearch(context) }
            else stateView.showEmpty(getString(R.string.catalog_empty))
            return
        }
        selectCatalogRoute = { openCatalogRoute(source, it, colors, restoreTvFocus = true) }
        if (keepCatalog) {
            catalogButtons[initial.route]?.markChannel(true)
            revealCatalogTab(initial.route)
            if (restoreTvFocus) anchorTop(initial.route)
        } else openCatalogRoute(source, initial.route, colors, restoreTvFocus)
    }

    private fun revealCatalogTab(route: CatalogRoute) {
        val button = catalogButtons[route] ?: return
        navScroll.doOnLayout { scroll ->
            if (catalogButtons[route] !== button || selectedRoute != route) return@doOnLayout
            if (route.kind == Cap.RANK) scroll.scrollTo(0, 0)
            else button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
        }
    }

    private fun openCatalogRoute(
        source: SourceAdapter,
        route: CatalogRoute,
        colors: CatalogColors,
        restoreTvFocus: Boolean = gallery.hasFocus(),
        refreshRankMeta: Boolean = false,
    ) {
        rankMetaJob?.cancel()
        catalogPager?.clear()
        catalogState = null
        selectedRoute = route
        catalogButtons.forEach { (key, button) ->
            val chosen = key == route
            if (chosen && !button.isSelected && button.isLaidOut) Ui.reveal(button, 4)
            button.markChannel(chosen)
        }
        val context = requireContext()
        // RecyclerView can restore a previously focused child after layout and
        // scroll it back into view. Anchor TV focus to the new route before replacing the grid.
        if (restoreTvFocus) anchorTop(route)
        revealCatalogTab(route)
        val section = GallerySection(
            kind = route.kind,
            singleRow = false,
            heading = null,
            retry = {
                leaveCatalogFooter()
                if (route.kind == Cap.RANK && rankMetaFailed) openCatalogRoute(source, route, colors, refreshRankMeta = true)
                else catalogPager?.retry()
            },
            catalogColors = colors,
            more = { leaveCatalogFooter(); catalogPager?.loadMore() },
            open = { if (isCurrentSource(source)) Router.openDetail(context, it, source.record.id) },
        )
        catalogSection = section
        renderRankControls(source, route, colors)
        gallery.showSections(listOf(section))
        resetTop()
        gallery.doOnLayout {
            if (catalogSection !== section || !isCurrentSource(source)) return@doOnLayout
            val query = rankSelection.query()
            // Fetch the first page immediately; the filter panel arrives in
            // parallel and only triggers a reload if its defaults differ.
            catalogPager?.select(source, route, gallery.columnCount, query)
            if (route.kind == Cap.RANK && source.hasRankMeta && (!rankMetaLoaded || refreshRankMeta)) {
                val before = query
                rankMetaJob = viewLifecycleOwner.lifecycleScope.launch {
                    var changed = false
                    try {
                        val meta = withContext(Dispatchers.IO) { source.rankMeta(query.type, query.sub) }
                        ensureActive()
                        if (catalogSection !== section || !isCurrentSource(source)) return@launch
                        rankSelection.apply(meta)
                        rankMetaLoaded = true
                        rankMetaFailed = false
                        changed = rankSelection.query() != before
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ensureActive()
                        if (catalogSection !== section || !isCurrentSource(source)) return@launch
                        rankMetaFailed = true
                    }
                    renderRankControls(source, route, colors)
                    if (changed && catalogSection === section && isCurrentSource(source)) {
                        catalogPager?.select(source, route, gallery.columnCount, rankSelection.query())
                    }
                }
            }
        }
    }

    private fun renderRankControls(source: SourceAdapter, route: CatalogRoute, colors: CatalogColors) {
        val focused = rankControls.findFocus()?.tag
        rankControls.removeAllViews()
        if (route.kind == Cap.RANK && source.hasRankMeta) {
            val edge = Ui.dp(requireContext(), if (Tokens.isTv(requireContext())) 48 else 16)
            rankControls.addRankControls(rankSelection, focused, {
                Ui.lp(MATCH_PARENT).apply { marginStart = edge; marginEnd = edge }
            }) { scopeChanged ->
                selectedManually = true
                openCatalogRoute(source, route, colors, restoreTvFocus = false,
                    refreshRankMeta = scopeChanged && source.usesHongguoRank)
            }
            if (rankMetaFailed) rankControls.addView(FpButton(requireContext(),
                getString(R.string.discover_filter_meta_failed), ButtonStyle.GHOST).apply {
                setOnClickListener { openCatalogRoute(source, route, colors, restoreTvFocus = true, refreshRankMeta = true) }
            }, Ui.lp().apply { marginStart = edge })
        }
        if (focused == null) rankPanel.scrollTo(0, 0)
        rankPanel.visibility = if (rankControls.childCount > 0) View.VISIBLE else View.GONE
        if (focused != null && !rankControls.hasFocus()) anchorTop(route)
    }

    private fun leaveCatalogFooter() {
        if (!Tokens.isTv(requireContext())) return
        val count = catalogSection?.posterCount ?: return
        val focused = gallery.focusedChild ?: return
        if (gallery.getChildAdapterPosition(focused) != count) return
        // The footer temporarily loses its action in Loading; keep D-pad focus inside Discover.
        if (count == 0 || !gallery.focusPoster(count - 1)) catalogButtons[selectedRoute]?.requestFocus()
    }

    private fun load(source: SourceAdapter, kind: String, section: GallerySection) {
        sectionJobs[kind]?.cancel()
        section.loading()
        sectionJobs[kind] = viewLifecycleOwner.lifecycleScope.launch {
            val items = try {
                withContext(Dispatchers.IO) {
                    when (kind) {
                        Cap.RANK -> source.rank(limit = if (source.supports(Cap.NEW)) 10 else 24).items
                        Cap.NEW -> source.newItems(limit = 24).items
                        Cap.CATEGORY -> source.category(emptyMap(), limit = 24).items
                        Cap.CALENDAR -> source.calendar().items
                        else -> source.feed("", "", 24, false).items
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                if (isCurrentSource(source)) {
                    section.failed()
                    if (section === firstCollection) finishTopReset()
                }
                return@launch
            }
            ensureActive()
            if (isCurrentSource(source)) {
                section.loaded(items.take(24))
                if (section === firstCollection) finishTopReset()
            }
        }
    }

    override fun onDestroyView() {
        catalogPager?.clear()
        catalogPager = null
        catalogSection = null
        selectCatalogRoute = null
        catalogState = null
        firstCollection = null
        awaitUsefulContent = false
        displayedSource = null
        displayedCaps = emptySet()
        displayedUi = null
        displayedTabs = emptyList()
        rankMetaJob?.cancel()
        rankMetaJob = null
        probeJob?.cancel()
        probeJob = null
        selectedRoute = null
        catalogButtons.clear()
        gallery.clearOnScrollListeners()
        gallery.adapter = null
        sectionJobs.values.forEach { it.cancel() }
        sectionJobs.clear()
        super.onDestroyView()
    }
}

internal data class CatalogColors(val text: Int, val muted: Int, val accent: Int) {
    companion object {
        fun forTheme(light: Boolean) = (if (light) Tokens.light else Tokens.dark).let {
            CatalogColors(it.text, it.textDim, it.accent)
        }
    }
}

/** The tools stay outside both scroll axes. Wrap only when translated text or font scale needs it. */
internal class DiscoverHeader(context: Context) : LinearLayout(context) {
    private val tv = Tokens.isTv(context)
    private val palette = Tokens.palette(context)
    private val title = Ui.display(context, context.getString(R.string.nav_discover), if (tv) 26f else 23f, maxLines = 1)
    private val actions = Ui.row(context)
    private val category = tool(R.string.nav_category) {
        Router.openCategory(context, context.getString(R.string.nav_category))
    }
    private val calendar = tool(R.string.gallery_calendar) { Router.openCalendar(context) }
    private val together = icon(FpIcons.group, R.string.together_title) { TogetherJoinActivity.open(context) }
    private val search = if (tv) null else icon(FpIcons.search, R.string.nav_search) { Router.openSearch(context) }
    val firstAction: View get() = when {
        category.visibility == VISIBLE -> category
        calendar.visibility == VISIBLE -> calendar
        else -> together
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        val edge = Ui.dp(context, if (tv) 48 else 16)
        setPadding(edge, Ui.dp(context, if (tv) 0 else 4), if (tv) edge else Ui.dp(context, 8), 0)
        ViewCompat.setAccessibilityHeading(title, true)
        addView(title, Ui.lp(0, weight = 1f))
        addView(actions, Ui.lp())
        bind(null, false)
    }

    fun bind(source: SourceAdapter?, short: Boolean) {
        title.setText(if (short) R.string.catalog_title else R.string.nav_discover)
        category.visibility = if (source?.supports(Cap.CATEGORY) == true) VISIBLE else GONE
        calendar.visibility = if (source?.supports(Cap.CALENDAR) == true) VISIBLE else GONE
        search?.visibility = if (source?.supports(Cap.SEARCH) == true) VISIBLE else GONE
    }

    private fun tool(label: Int, open: () -> Unit) = Ui.text(context, context.getString(label),
        if (tv) 18f else 15f, palette.text, bold = true, maxLines = 1).apply {
        gravity = Gravity.CENTER
        minimumWidth = Ui.dp(context, 48)
        minimumHeight = Ui.dp(context, if (tv) 54 else 48)
        val inset = Ui.dp(context, if (tv) 16 else 8)
        setPadding(inset, 0, inset, 0)
        isFocusable = true
        contentDescription = text
        setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(palette.accent, palette.text)))
        setOnClickListener { open() }
        FocusHelper.attach(this)
        actions.addView(this, Ui.lp())
    }

    private fun icon(glyph: String, label: Int, open: () -> Unit) = FpIconButton(context, glyph).apply {
        contentDescription = context.getString(label)
        setOnClickListener { open() }
        val size = Ui.dp(context, if (tv) 54 else 48)
        actions.addView(this, Ui.lp(size, size))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val icons = 1 + if (search?.visibility == VISIBLE) 1 else 0
        val tools = (if (category.visibility == VISIBLE) 1 else 0) + (if (calendar.visibility == VISIBLE) 1 else 0)
        if (tools > 0) {
            val cap = ((width - icons * Ui.dp(context, if (tv) 54 else 48)) / tools).coerceAtLeast(0)
            if (category.maxWidth != cap) {
                category.maxWidth = cap
                calendar.maxWidth = cap
            }
        }
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        actions.measure(free, free)
        val stack = title.paint.measureText(title.text.toString()) + actions.measuredWidth + Ui.dp(context, 12) > width
        val direction = if (stack) VERTICAL else HORIZONTAL
        if (orientation != direction) {
            orientation = direction
            title.layoutParams = if (stack) Ui.lp(MATCH_PARENT) else Ui.lp(0, weight = 1f)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
