package cn.freeplayer.mini.feature.discover

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChipRow
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.core.ui.widget.PosterAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One page for the three list destinations: rank, new and category. Every
 * section is driven by the active source's capabilities; a mode the source does
 * not declare shows a single actionable error instead of calling it.
 */
class ListActivity : BaseActivity() {

    private var mode: String = ""
    private var pageTitle: String = ""
    private var extraType: String = ""
    private var extraTag: String = ""

    private lateinit var topBar: PageTopBar
    private lateinit var filterArea: LinearLayout
    private lateinit var recycler: GalleryGrid
    private lateinit var stateView: FpStateView
    private lateinit var footer: FpButton
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var adapter: PosterAdapter

    private var boundAdapter: SourceAdapter? = null
    private var boundSourceId: String = ""
    private var loadJob: Job? = null
    private var metaJob: Job? = null
    private var loadToken: Int = 0

    private val items = mutableListOf<Item>()
    private var nextCursor: String = ""
    private var endReached: Boolean = false
    private var loading: Boolean = false
    private var loadingMore: Boolean = false
    private var stalledPages: Int = 0
    private var shouldFocusFirst: Boolean = true

    // rank
    private var rank = RankSelection(hongguo = false)
    private var rankMetaLoading = false
    private var rankMetaError: String? = null

    // new
    private var gender: String = GENDER_ALL

    // category
    private var categoryTag: String = ""
    private var categoryGroups: List<FilterGroup> = emptyList()
    private var categoryMetaLoading: Boolean = false
    private var categoryMetaError: String? = null
    private val categoryFilters = LinkedHashMap<String, MutableSet<String>>()

    // filter chrome
    private var genderRow: FpChipRow? = null
    private var filterButton: FpButton? = null
    private var activeRow: FpChipRow? = null
    private var clearButton: FpButton? = null
    private var activeEntries: List<DiscoverFilterEntry> = emptyList()
    private var openSheet: FpSheet? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra(Router.EXTRA_MODE).orEmpty()
        extraType = intent.getStringExtra(Router.EXTRA_TYPE).orEmpty()
        extraTag = intent.getStringExtra(Router.EXTRA_TAG).orEmpty()
        pageTitle = intent.getStringExtra(Router.EXTRA_TITLE).orEmpty().ifBlank { defaultTitle() }
        categoryTag = extraTag
        setContentView(buildRoot())
        showLoadingState()
        observeSources()
    }

    private fun defaultTitle(): String = when (mode) {
        Router.MODE_RANK -> getString(R.string.rank_title)
        Router.MODE_NEW -> getString(R.string.new_title)
        Router.MODE_CATEGORY -> getString(R.string.category_title)
        else -> getString(R.string.discover_title)
    }

    private fun buildRoot(): View {
        val context = this
        val palette = Tokens.palette(context)
        val root = FrameLayout(context).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        topBar = PageTopBar(context, pageTitle)
        column.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        filterArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        column.addView(filterArea, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        val contentFrame = FrameLayout(context)
        swipe = SwipeRefreshLayout(context).apply {
            isEnabled = !isTv
            setColorSchemeColors(palette.accent)
            setProgressBackgroundColorSchemeColor(palette.surface)
            setOnRefreshListener { onPullRefresh() }
        }
        recycler = GalleryGrid(context)
        adapter = PosterAdapter(
            onClick = { item -> openDetail(item) },
            showRank = mode == Router.MODE_RANK,
        )
        recycler.adapter = adapter
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val manager = rv.layoutManager as? GridLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 4) loadMore()
            }
        })
        swipe.addView(recycler, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        contentFrame.addView(swipe, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        stateView = FpStateView(context)
        contentFrame.addView(stateView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        column.addView(contentFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))

        footer = FpButton(context, getString(R.string.discover_load_more_failed), ButtonStyle.SECONDARY).apply {
            visibility = View.GONE
            minimumHeight = Ui.dp(context, 48)
            setOnClickListener { loadMore() }
        }
        column.addView(footer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = Ui.dp(context, if (isTv) 48 else 16)
            rightMargin = Ui.dp(context, if (isTv) 48 else 16)
            topMargin = Ui.dp(context, 4)
            bottomMargin = Ui.dp(context, 8)
        })

        root.addView(column, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        return root
    }

    private fun observeSources() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    container.sources.active.collect { source -> bindSource(source) }
                }
                launch {
                    container.sources.status.collect { status -> onSourceStatus(status) }
                }
            }
        }
    }

    private fun bindSource(source: SourceAdapter?) {
        if (source != null && source === boundAdapter && source.record.id == boundSourceId) return
        boundAdapter = source
        boundSourceId = source?.record?.id.orEmpty()

        loadToken++
        loadJob?.cancel()
        metaJob?.cancel()
        items.clear()
        adapter.submitList(emptyList())
        nextCursor = ""
        endReached = false
        loading = false
        loadingMore = false
        stalledPages = 0
        swipe.isRefreshing = false
        footer.visibility = View.GONE
        swipe.visibility = View.GONE
        shouldFocusFirst = true

        rank = RankSelection(source?.usesHongguoRank == true, extraType)
        rankMetaLoading = false
        rankMetaError = null

        gender = GENDER_ALL

        categoryGroups = emptyList()
        categoryFilters.clear()
        categoryMetaLoading = false
        categoryMetaError = null
        categoryTag = extraTag

        openSheet?.dismiss()
        openSheet = null
        renderFilters()

        if (source == null) {
            showLoadingState()
            return
        }
        if (!supportsMode(source)) {
            showUnsupportedState()
            return
        }
        showLoadingState()
        when (mode) {
            Router.MODE_RANK -> if (source.hasRankMeta) startRankMeta(source) else load(reset = true)
            Router.MODE_NEW -> load(reset = true)
            Router.MODE_CATEGORY -> {
                startCategoryMeta(source)
                load(reset = true)
            }
            else -> showUnsupportedState()
        }
    }

    private fun modeCapability(): String? = when (mode) {
        Router.MODE_RANK -> Cap.RANK
        Router.MODE_NEW -> Cap.NEW
        Router.MODE_CATEGORY -> Cap.CATEGORY
        else -> null
    }

    private fun supportsMode(source: SourceAdapter): Boolean =
        modeCapability()?.let { source.supports(it) } == true

    private fun onSourceStatus(status: SourceStatus) {
        when (status) {
            is SourceStatus.Error -> {
                swipe.isRefreshing = false
                if (boundAdapter == null || items.isEmpty()) {
                    showErrorState(status.message)
                } else {
                    FpToast.show(this, status.message)
                }
            }
            SourceStatus.Loading -> {
                if (boundAdapter == null && items.isEmpty()) showLoadingState()
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ load

    private fun load(reset: Boolean, fromSwipe: Boolean = false) {
        val source = boundAdapter ?: return
        if (!supportsMode(source)) {
            showUnsupportedState()
            return
        }
        if (mode == Router.MODE_RANK && rankMetaLoading) return
        if (loading && !reset) return
        if (!reset && (loadingMore || endReached || nextCursor.isEmpty())) return

        val token = ++loadToken
        if (reset) {
            loadJob?.cancel()
            loading = true
            loadingMore = false
            nextCursor = ""
            endReached = false
            stalledPages = 0
            if (!fromSwipe) {
                items.clear()
                adapter.submitList(emptyList())
                showLoadingState()
            } else if (items.isEmpty()) {
                showLoadingState()
            }
        } else {
            loadingMore = true
            footer.visibility = View.GONE
        }

        val cursor = if (reset) "" else nextCursor
        val rankQuery = rank.query()
        loadJob = lifecycleScope.launch {
            try {
                val page = when (mode) {
                    Router.MODE_RANK -> withContext(Dispatchers.IO) { rankQuery.page(source, cursor, PAGE_SIZE) }
                    Router.MODE_NEW -> source.newItems(
                        gender = gender,
                        cursor = cursor,
                        limit = PAGE_SIZE,
                    )
                    Router.MODE_CATEGORY -> source.category(
                        params = categoryParams(),
                        cursor = cursor,
                        limit = PAGE_SIZE,
                    )
                    else -> return@launch
                }
                if (token != loadToken || source !== boundAdapter) return@launch
                applyPage(page, reset, cursor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (token != loadToken || source !== boundAdapter) return@launch
                loading = false
                loadingMore = false
                swipe.isRefreshing = false
                if (!reset) {
                    footer.visibility = View.VISIBLE
                    FpToast.show(this@ListActivity, errorText(e))
                } else if (fromSwipe && items.isNotEmpty()) {
                    recycler.visibility = View.VISIBLE
                    swipe.visibility = View.VISIBLE
                    stateView.hideState()
                    FpToast.show(this@ListActivity, errorText(e))
                } else {
                    showErrorState(errorText(e))
                }
            } finally {
                if (token == loadToken) {
                    loading = false
                    loadingMore = false
                    swipe.isRefreshing = false
                }
            }
        }
    }

    private fun applyPage(page: ItemPage, reset: Boolean, requestCursor: String) {
        var added = 0
        if (reset) {
            items.clear()
            page.items.forEach { item ->
                if (item.id.isNotEmpty() && items.none { it.id == item.id }) {
                    items.add(item)
                    added++
                }
            }
        } else {
            val known = items.mapTo(HashSet()) { it.id }
            page.items.forEach { item ->
                if (item.id.isNotEmpty() && known.add(item.id)) {
                    items.add(item)
                    added++
                }
            }
        }
        if (!reset) {
            if (added == 0) stalledPages++ else stalledPages = 0
        }
        nextCursor = page.next
        if (page.next.isEmpty() || page.next == requestCursor || stalledPages >= 3) {
            endReached = true
        }
        footer.visibility = View.GONE
        if (items.isEmpty()) {
            adapter.submitList(emptyList())
            showEmptyState()
        } else {
            stateView.setSecondaryAction(null, null)
            stateView.hideState()
            swipe.visibility = View.VISIBLE
            recycler.visibility = View.VISIBLE
            val token = loadToken
            adapter.submitList(items.toList()) {
                if (token == loadToken && reset) {
                    recycler.resetPosition()
                    if (isTv && shouldFocusFirst) {
                        shouldFocusFirst = false
                        recycler.doOnNextLayout { if (token == loadToken) focusFirstCard() }
                    }
                }
            }
        }
    }

    private fun loadMore() {
        if (loading || loadingMore || endReached || nextCursor.isEmpty()) return
        load(reset = false)
    }

    private fun onPullRefresh() {
        val source = boundAdapter
        if (source == null) {
            swipe.isRefreshing = false
            retry()
            return
        }
        if (!supportsMode(source)) {
            swipe.isRefreshing = false
            showUnsupportedState()
            return
        }
        if (mode == Router.MODE_RANK && rankMetaError != null) startRankMeta(source, fromSwipe = true)
        else load(reset = true, fromSwipe = true)
    }

    private fun retry() {
        val source = boundAdapter
        if (source == null || container.sources.status.value is SourceStatus.Error) {
            lifecycleScope.launch { container.sources.reloadActive() }
            return
        }
        if (mode == Router.MODE_RANK && rankMetaError != null) startRankMeta(source)
        else load(reset = true)
    }

    // ------------------------------------------------------------- meta/filter

    private fun startRankMeta(source: SourceAdapter, fromSwipe: Boolean = false) {
        if (!source.hasRankMeta) return
        metaJob?.cancel()
        loadJob?.cancel()
        loadToken++
        rankMetaLoading = true
        val selection = rank
        val type = selection.type
        val sub = selection.sub
        if (!fromSwipe) showLoadingState()
        metaJob = lifecycleScope.launch {
            try {
                val meta = withContext(Dispatchers.IO) { source.rankMeta(type, sub) }
                ensureActive()
                if (source !== boundAdapter || rank !== selection) return@launch
                selection.apply(meta)
                rankMetaError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (source !== boundAdapter || rank !== selection) return@launch
                rankMetaError = if (isUnsupportedSourceError(e)) null else errorText(e)
            }
            rankMetaLoading = false
            renderFilters()
            load(reset = true, fromSwipe = fromSwipe)
        }
    }

    private fun startCategoryMeta(source: SourceAdapter) {
        metaJob?.cancel()
        categoryMetaLoading = true
        categoryMetaError = null
        renderFilters()
        metaJob = lifecycleScope.launch {
            try {
                val groups = source.categoryMeta(categoryTag)
                if (source !== boundAdapter) return@launch
                categoryGroups = groups
                categoryMetaLoading = false
                categoryMetaError = null
                renderFilters()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (source !== boundAdapter) return@launch
                categoryGroups = emptyList()
                categoryMetaLoading = false
                categoryMetaError = if (isUnsupportedSourceError(e)) {
                    null
                } else {
                    errorText(e)
                }
                renderFilters()
            }
        }
    }

    private fun renderFilters() {
        val focused = if (isTv) filterArea.findFocus()?.tag else null
        filterArea.removeAllViews()
        genderRow = null
        filterButton = null
        activeRow = null
        clearButton = null
        activeEntries = emptyList()
        when (mode) {
            Router.MODE_NEW -> renderGenderFilters()
            Router.MODE_RANK -> renderRankFilters(focused)
            Router.MODE_CATEGORY -> renderCategoryFilters()
            else -> Unit
        }
        filterArea.visibility = if (filterArea.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun renderGenderFilters() {
        val source = boundAdapter ?: return
        if (!source.supports(Cap.NEW) || !source.uiManifest.newGenderTabs) return
        val labels = listOf(
            getString(R.string.new_male),
            getString(R.string.new_female),
            getString(R.string.action_all),
        )
        val values = listOf(GENDER_MALE, GENDER_FEMALE, GENDER_ALL)
        var selectedIndex = values.indexOf(gender)
        if (selectedIndex < 0) selectedIndex = values.lastIndex
        val row = FpChipRow(this)
        genderRow = row
        row.setChips(labels, selectedIndex) { index ->
            val value = values.getOrNull(index)
            if (value != null) {
                gender = value
                renderFilters()
                val refreshed = genderRow
                if (refreshed != null) focusChipRow(refreshed, index)
                load(reset = true)
            }
        }
        filterArea.addView(row, filterRowParams())
    }

    private fun renderRankFilters(focused: Any?) {
        val source = boundAdapter ?: return
        filterArea.addRankControls(rank, focused, ::filterRowParams) { scopeChanged ->
            if (scopeChanged && source.usesHongguoRank && source.hasRankMeta) {
                startRankMeta(source)
            } else {
                renderFilters()
                load(reset = true)
            }
        }
        if (rank.filterGroups.isNotEmpty()) addFilterToolbar(rank.filterGroups)
        if (rankMetaError != null) addMetaErrorRow(rank = true)
    }

    private fun renderCategoryFilters() {
        if (categoryMetaLoading) return
        if (categoryGroups.isNotEmpty()) addFilterToolbar(categoryGroups)
        if (categoryMetaError != null) addMetaErrorRow(rank = false)
    }

    private fun addFilterToolbar(groups: List<FilterGroup>) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val edge = dp(if (isTv) 48 else 16)
            setPadding(edge, dp(4), edge, dp(8))
        }
        val button = FpButton(this, getString(R.string.discover_filter_button), ButtonStyle.SECONDARY).apply {
            minimumHeight = Ui.dp(this@ListActivity, 48)
            setOnClickListener { openFilterSheet(groups) }
        }
        filterButton = button
        row.addView(button, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { rightMargin = Ui.dp(this@ListActivity, 8) })

        val chips = FpChipRow(this)
        activeRow = chips
        row.addView(chips, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val clear = FpButton(this, getString(R.string.action_clear), ButtonStyle.GHOST).apply {
            minimumHeight = Ui.dp(this@ListActivity, 48)
            setOnClickListener {
                selectionMap().clear()
                renderFilters()
                load(reset = true)
            }
        }
        clearButton = clear
        row.addView(clear, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = Ui.dp(this@ListActivity, 8) })

        filterArea.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        renderActiveChips(groups)
    }

    private fun renderActiveChips(groups: List<FilterGroup>) {
        val row = activeRow ?: return
        val entries = DiscoverFilterValues.entries(groups, selectionMap())
        activeEntries = entries
        if (entries.isEmpty()) {
            row.visibility = View.GONE
            clearButton?.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        clearButton?.visibility = View.VISIBLE
        row.setChips(entries.map { activeLabel(it) }, -1) { index ->
            val entry = activeEntries.getOrNull(index)
            if (entry != null) {
                selectionMap()[entry.groupKey]?.remove(entry.optionId)
                renderFilters()
                if (isTv) filterButton?.post { filterButton?.requestFocus() }
                load(reset = true)
            }
        }
    }

    private fun activeLabel(entry: DiscoverFilterEntry): String {
        val option = entry.optionLabel.ifBlank { entry.optionId }
        return if (entry.groupTitle.isBlank()) {
            getString(R.string.discover_active_filter_single, option)
        } else {
            getString(R.string.discover_active_filter_chip, entry.groupTitle, option)
        }
    }

    private fun addMetaErrorRow(rank: Boolean) {
        val button = FpButton(this, getString(R.string.discover_filter_meta_failed), ButtonStyle.GHOST).apply {
            minimumHeight = Ui.dp(this@ListActivity, 38)
            setOnClickListener {
                val source = boundAdapter
                if (source != null) {
                    if (rank) startRankMeta(source) else startCategoryMeta(source)
                }
            }
        }
        filterArea.addView(button, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = Ui.dp(this@ListActivity, 16)
            rightMargin = Ui.dp(this@ListActivity, 16)
            topMargin = Ui.dp(this@ListActivity, 2)
            bottomMargin = Ui.dp(this@ListActivity, 2)
        })
    }

    private fun openFilterSheet(groups: List<FilterGroup>) {
        val current = selectionMap().mapValues { entry -> entry.value.toSet() }
        openSheet?.dismiss()
        val sheet = DiscoverFilterSheet.show(this, groups, current) { picked ->
            val normalized = DiscoverFilterValues.normalized(groups, picked)
            val target = selectionMap()
            target.clear()
            target.putAll(normalized)
            openSheet = null
            renderFilters()
            load(reset = true)
        }
        openSheet = sheet
        sheet.setOnDismissListener {
            if (openSheet === sheet) openSheet = null
        }
    }

    private fun selectionMap(): MutableMap<String, MutableSet<String>> =
        if (mode == Router.MODE_RANK) rank.filters else categoryFilters

    private fun categoryParams(): Map<String, String> = buildMap {
        if (categoryTag.isNotBlank()) put("tag", categoryTag)
        categoryGroups.forEach { group ->
            val values = categoryFilters[group.key].orEmpty()
            if (values.isNotEmpty()) put(group.key, values.joinToString(","))
        }
    }

    // ----------------------------------------------------------------- states

    private fun showLoadingState() {
        swipe.visibility = View.GONE
        stateView.setSecondaryAction(null, null)
        stateView.showLoading()
    }

    private fun showEmptyState() {
        swipe.visibility = View.GONE
        footer.visibility = View.GONE
        stateView.setSecondaryAction(null, null)
        val title = when (mode) {
            Router.MODE_RANK -> R.string.discover_empty_rank
            Router.MODE_NEW -> R.string.discover_empty_new
            Router.MODE_CATEGORY -> R.string.discover_empty_category
            else -> R.string.state_empty
        }
        val filtered = mode == Router.MODE_CATEGORY && DiscoverFilterValues.entries(categoryGroups, categoryFilters).isNotEmpty()
        val action = if (filtered) R.string.discover_filter_clear else R.string.action_retry
        stateView.showEmpty(getString(title), actionText = getString(action)) {
            if (filtered) {
                categoryFilters.clear()
                renderFilters()
            }
            retry()
        }
    }

    private fun showErrorState(message: String) {
        swipe.visibility = View.GONE
        val noRecord = boundAdapter == null && container.sources.activeRecord.value == null
        stateView.showError(
            messageText = message,
            actionText = getString(if (noRecord) R.string.nav_settings else R.string.action_retry),
        ) { if (noRecord) Router.openSettings(this) else retry() }
    }

    private fun showUnsupportedState() {
        swipe.visibility = View.GONE
        footer.visibility = View.GONE
        stateView.setSecondaryAction(null, null)
        stateView.showError(
            titleText = getString(R.string.discover_unsupported),
            messageText = "",
            actionText = getString(R.string.nav_settings),
        ) {
            Router.openSettings(this)
        }
    }

    private fun errorText(error: Throwable): String = when (error) {
        is SourceException -> when (error.kind) {
            SourceException.Kind.NETWORK -> getString(R.string.state_network)
            SourceException.Kind.TIMEOUT -> getString(R.string.error_timeout)
            SourceException.Kind.UNSUPPORTED -> getString(R.string.discover_unsupported)
            else -> error.message
        }
        else -> error.message ?: getString(R.string.error_unknown)
    }

    /** Protocol 50100 means the endpoint is not implemented; filters are simply hidden. */
    private fun isUnsupportedSourceError(error: Throwable): Boolean =
        error is SourceException &&
            (error.kind == SourceException.Kind.UNSUPPORTED || error.code == 50100)

    // --------------------------------------------------------------- helpers

    private fun filterRowParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply {
        leftMargin = dp(if (isTv) 48 else 16)
        rightMargin = leftMargin
    }

    private fun focusChipRow(row: FpChipRow, index: Int) {
        if (!isTv) return
        row.post {
            val inner = row.getChildAt(0) as? ViewGroup ?: return@post
            inner.getChildAt(index)?.requestFocus()
        }
    }

    private fun focusFirstCard(attempt: Int = 0) {
        if (!isTv) return
        recycler.post {
            val view = recycler.layoutManager?.findViewByPosition(0)
            if (view != null) {
                view.requestFocus()
            } else if (attempt < 2) {
                focusFirstCard(attempt + 1)
            }
        }
    }

    private fun openDetail(item: Item) {
        val sourceId = boundSourceId.ifEmpty { Router.activeSourceId(this) }
        Router.openDetail(this, item, sourceId)
    }

    override fun onDestroy() {
        loadToken++
        loadJob?.cancel()
        metaJob?.cancel()
        openSheet?.dismiss()
        openSheet = null
        super.onDestroy()
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val GENDER_MALE = "1"
        const val GENDER_FEMALE = "0"
        const val GENDER_ALL = "2"
    }
}