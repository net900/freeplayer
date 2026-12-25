package cn.freeplayer.mini.feature.search

import android.content.Context
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.HotSearchResult
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SuggestResult
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvFocus
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.AutoGrid
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSpacingDecoration
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PosterAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The editor stays mounted across local history, source suggestions and paged search. */
class SearchActivity : BaseActivity() {
    private val palette by lazy { Tokens.palette(this) }
    private val edge by lazy { dp(searchEdgeDp(this)) }
    private lateinit var bar: SearchBar
    private lateinit var panel: ScrollView
    private lateinit var terms: LinearLayout
    private lateinit var filters: SearchFilters
    private lateinit var state: FpStateView
    private lateinit var grid: RecyclerView
    private lateinit var resultHeader: LinearLayout
    private lateinit var resultCount: TextView
    private lateinit var footer: FpButton
    private val posters = PosterAdapter(onClick = ::openDetail)
    private var source: SourceAdapter? = null
    private var submitted = false
    private var recordInitial = false
    private var results = SearchResults()
    private var request: Job? = null
    private val historyLock = Mutex()
    private var firstTerm: View? = null
    private var pendingFilter: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extendBrowseBackground()
        val query = savedInstanceState?.getString(QUERY) ?: intent.getStringExtra(Router.EXTRA_QUERY).orEmpty().trim()
        submitted = savedInstanceState?.getBoolean(SUBMITTED) ?: query.isNotEmpty()
        pendingFilter = savedInstanceState?.getString(FILTER)
        recordInitial = savedInstanceState == null && submitted
        val page = buildPage()
        setContentView(page)
        page.requestApplyInsets()
        bar.setQuery(query)
        bar.setAvailable(false)
        showState { showLoading() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val registry = container.sources
                combine(registry.active, registry.status) { adapter, status -> adapter to status }
                    .collect { (adapter, status) -> bind(adapter, status) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(QUERY, bar.query)
        outState.putBoolean(SUBMITTED, submitted)
        if (::filters.isInitialized) outState.putString(FILTER, filters.value)
        super.onSaveInstanceState(outState)
    }

    private fun buildPage(): View {
        val page = Ui.column(this).apply { background = Ui.atmosphere(context) }
        bar = SearchBar(this, ::finish, ::edit, { submit(it) }) { filters.focusSelection() || focusContent() }
        page.addView(bar, Ui.lp(MATCH_PARENT))
        page.addView(View(this).apply { setBackgroundColor(palette.line) }, Ui.lp(MATCH_PARENT, dp(1)).apply {
            marginStart = edge
            marginEnd = edge
        })
        filters = SearchFilters(this, bar.editorId, ::focusContent) {
            if (submitted && bar.query.isNotEmpty()) submit(bar.query, record = false)
        }
        page.addView(filters, Ui.lp(MATCH_PARENT))
        state = FpStateView(this, compact = !isTv)
        terms = Ui.column(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(edge, dp(8), edge, dp(24))
        }
        panel = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFocusable = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(Ui.column(context).apply {
                addView(terms, Ui.lp(MATCH_PARENT))
                addView(state, Ui.lp(MATCH_PARENT))
            }, Ui.frameLp(MATCH_PARENT))
        }
        page.addView(panel, Ui.lp(MATCH_PARENT, 0, 1f))
        resultCount = Ui.text(this, "", if (isTv) 16f else 12f, palette.textDim, maxLines = 1).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            maxWidth = dp(if (isTv) 240 else 132)
        }
        resultHeader = Ui.row(this).apply {
            setPadding(edge, dp(if (isTv) 20 else 14), edge, dp(4))
            addView(Ui.display(context, getString(R.string.search_result), if (isTv) 24f else 19f, maxLines = 2).apply {
                ViewCompat.setAccessibilityHeading(this, true)
            }, Ui.lp(0, weight = 1f).apply { marginEnd = dp(8) })
            addView(resultCount, Ui.lp())
        }
        page.addView(resultHeader, Ui.lp(MATCH_PARENT))
        grid = RecyclerView(this).apply {
            val gap = if (isTv) 9 else 5
            val inset = edge - dp(gap)
            setPadding(inset, 0, inset, dp(24))
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            itemAnimator = null
            adapter = posters
            AutoGrid.grid(context, this, minCardDp = when { isTv -> 172; isTablet -> 136; else -> 94 })
            addItemDecoration(FpSpacingDecoration(context, gap, 8))
            if (isTv) addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener { child, key, event ->
                        val columns = (grid.layoutManager as? GridLayoutManager)?.spanCount ?: 0
                        key == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN &&
                            event.repeatCount == 0 && grid.getChildAdapterPosition(child) in 0 until columns &&
                            (filters.focusSelection() || bar.requestEditorFocus())
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) {
                    view.setOnKeyListener(null)
                }
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0 || footer.visibility == View.VISIBLE) return
                    val manager = rv.layoutManager as? GridLayoutManager ?: return
                    if (manager.findLastVisibleItemPosition() >= posters.itemCount - manager.spanCount) loadMore()
                }
            })
        }
        page.addView(grid, Ui.lp(MATCH_PARENT, 0, 1f))
        footer = FpButton(this, getString(R.string.discover_load_more_failed), ButtonStyle.GHOST).apply {
            minimumHeight = dp(if (isTv) 56 else 48)
            applySearchFocus(10f)
            setOnClickListener { loadMore() }
        }
        page.addView(footer, Ui.lp(MATCH_PARENT).apply { marginStart = edge; marginEnd = edge })
        page.setOnApplyWindowInsetsListener { _, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            page.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return page
    }

    private fun bind(adapter: SourceAdapter?, status: SourceStatus) {
        if (adapter != null && adapter === source) return
        request?.cancel()
        source = adapter
        val filterEnabled = adapter?.supports(Cap.SEARCH) == true && adapter.supports(Cap.SEARCH_FILTER)
        filters.reset(filterEnabled)
        if (filterEnabled) {
            val restoredFilter = pendingFilter
            pendingFilter = null
            if (!restoredFilter.isNullOrEmpty()) filters.selectValue(restoredFilter)
        } else if (adapter != null) {
            pendingFilter = null
        }
        bar.setSource(adapter?.record?.name)
        results = SearchResults()
        posters.submitList(null)
        if (adapter == null) {
            bar.setAvailable(false)
            if (status is SourceStatus.Error) {
                showState {
                    if (container.sources.activeRecord.value == null) {
                        showError(messageText = status.message, actionText = getString(R.string.nav_settings)) {
                            Router.openSettings(this@SearchActivity)
                        }
                    } else showError(messageText = status.message) {
                        lifecycleScope.launch { container.sources.reloadActive() }
                    }
                }
            } else showState { showLoading() }
            return
        }
        val enabled = adapter.supports(Cap.SEARCH)
        bar.setAvailable(enabled)
        if (!enabled) {
            showState {
                showEmpty(getString(R.string.search_no_support), actionText = getString(R.string.nav_settings)) {
                    Router.openSettings(this@SearchActivity)
                }
            }
            return
        }
        if (submitted && bar.query.isNotEmpty()) {
            submit(bar.query, recordInitial)
        } else {
            edit(bar.query)
            bar.edit(showKeyboard = !isTv)
        }
        recordInitial = false
    }

    private fun edit(query: String) {
        submitted = false
        request?.cancel()
        results = SearchResults()
        posters.submitList(null)
        val adapter = source ?: return
        if (!adapter.supports(Cap.SEARCH)) return
        if (query.isEmpty()) {
            showHistory(adapter)
            return
        }
        showTerms()
        val exact = termRow(getString(R.string.browse_search_exact, query), FpIcons.search, primary = true) { submit(query) }
        terms.addView(exact, Ui.lp(MATCH_PARENT).apply { topMargin = dp(6) })
        rememberFirstTerm(exact)
        if (!adapter.supports(Cap.SUGGEST)) return
        request = lifecycleScope.launch {
            delay(250)
            try {
                val suggestions = adapter.suggest(query).forQuery(query)
                ensureActive()
                renderSuggestions(query, suggestions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (e is SourceException && (e.kind == SourceException.Kind.UNSUPPORTED || e.code == 50100)) return@launch
                val retry = termRow(getString(R.string.browse_suggest_retry), FpIcons.refresh) { edit(query) }
                terms.addView(retry, Ui.lp(MATCH_PARENT))
            }
        }
    }

    private fun renderSuggestions(query: String, suggestions: SuggestResult) {
        if (suggestions.items.isNotEmpty()) terms.addView(heading(R.string.browse_matching_titles))
        for (item in suggestions.items) {
            val row = Ui.row(this).apply {
                isFocusable = true
                minimumHeight = dp(56)
                setPaddingRelative(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { bar.dismissKeyboard(); openDetail(item) }
                applySearchFocus(8f)
            }
            if (item.cover.isNotBlank()) {
                val coverWidth = dp(if (isTv) 54 else 40)
                row.addView(FpCover(this, 4f).apply { loadCover(item.cover) }, Ui.lp(coverWidth, (coverWidth * 1.45f).toInt())
                    .apply { marginEnd = dp(12) })
            }
            val copy = Ui.column(this)
            copy.addView(Ui.text(this, highlight(item.title, query), if (isTv) 19f else 16f, bold = true, maxLines = 2))
            val sub = item.displaySubtitle
            if (sub.isNotBlank()) copy.addView(Ui.text(this, sub, if (isTv) 16f else 13f, palette.textDim, maxLines = 1),
                Ui.lp(MATCH_PARENT).apply { topMargin = dp(4) })
            row.addView(copy, Ui.lp(0, weight = 1f))
            row.addView(icon(FpIcons.chevron_right), Ui.lp(dp(24), dp(24)))
            terms.addView(row, Ui.lp(MATCH_PARENT))
        }
        if (suggestions.words.isNotEmpty()) {
            terms.addView(heading(R.string.search_suggest))
            suggestions.words.forEach { word ->
                terms.addView(termRow(highlight(word, query), FpIcons.search) { submit(word) }, Ui.lp(MATCH_PARENT))
            }
        }
    }

    private fun highlight(value: String, query: String): CharSequence {
        val start = value.indexOf(query, ignoreCase = true)
        if (start < 0) return value
        return SpannableString(value).apply {
            setSpan(ForegroundColorSpan(palette.accent), start, start + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun showHistory(adapter: SourceAdapter, focusIndex: Int? = null) {
        request?.cancel()
        if (focusIndex == null) showTerms()
        request = lifecycleScope.launch {
            val history = try {
                historyLock.withLock { container.library.searchHistory(adapter.record.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                showState { showError(messageText = getString(R.string.browse_history_failed)) { showHistory(adapter) } }
                return@launch
            }
            ensureActive()
            if (source !== adapter || submitted || bar.query.isNotEmpty()) return@launch
            renderHistory(adapter, history, focusIndex, null)
            if (!adapter.supports(Cap.HOT_SEARCH)) return@launch
            val hot = try {
                adapter.hotSearch()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            ensureActive()
            if (hot == null || source !== adapter || submitted || bar.query.isNotEmpty()) return@launch
            // Do not steal focus or rebuild while the viewer is already
            // interacting with the local history rows.
            if (terms.findFocus() == null) renderHistory(adapter, history, focusIndex, hot)
        }
    }

    private fun renderHistory(
        adapter: SourceAdapter,
        history: List<String>,
        focusIndex: Int?,
        hot: HotSearchResult? = null,
    ) {
        showTerms()
        if (history.isEmpty()) {
            terms.addView(heading(R.string.search_history))
            terms.addView(Ui.text(this, getString(R.string.search_history_empty), if (isTv) 18f else 15f, palette.textDim))
            if (focusIndex != null) bar.edit(showKeyboard = false)
            // Trending searches stay below the history block so local history
            // sits directly under the search box instead of being pushed down.
            if (hot != null) renderHotSearch(hot)
            return
        }
        val header = Ui.row(this)
        header.addView(heading(R.string.search_history), Ui.lp(0, weight = 1f))
        header.addView(FpButton(this, getString(R.string.action_clear), ButtonStyle.GHOST).apply {
            id = View.generateViewId()
            nextFocusUpId = bar.editorId
            minimumHeight = dp(48)
            applySearchFocus(8f)
            setOnClickListener {
                FpDialog.confirm(this@SearchActivity, getString(R.string.search_clear_history),
                    getString(R.string.search_clear_history_confirm), getString(R.string.action_clear), danger = true) {
                    removeHistory(adapter, null, 0)
                }
            }
        }, Ui.lp())
        terms.addView(header, Ui.lp(MATCH_PARENT))
        val availableDp = resources.configuration.screenWidthDp - 2 * searchEdgeDp(this)
        val columns = (availableDp / if (isTv) 350 else 300).coerceIn(1, 2)
        var restore: View? = null
        history.chunked(columns).forEachIndexed { rowIndex, group ->
            val row = Ui.row(this)
            repeat(columns) { col ->
                val entry = Ui.row(this)
                row.addView(entry, Ui.lp(0, weight = 1f).apply { if (col > 0) marginStart = dp(18) })
                val query = group.getOrNull(col) ?: return@repeat
                val index = rowIndex * columns + col
                val word = termRow(query, FpIcons.history) { submit(query) }
                if (index == 0 && firstTerm == null) rememberFirstTerm(word)
                entry.addView(word, Ui.lp(0, weight = 1f))
                val delete = FpIconButton(this, FpIcons.close).apply {
                    setTint(palette.textFaint)
                    applySearchFocus(8f)
                    contentDescription = getString(R.string.search_delete_history, query)
                    setOnClickListener { removeHistory(adapter, query, index) }
                }
                entry.addView(delete, Ui.lp(dp(48), dp(if (isTv) 56 else 48)))
                if (focusIndex != null && index == focusIndex.coerceAtMost(history.lastIndex)) restore = delete
            }
            terms.addView(row, Ui.lp(MATCH_PARENT))
        }
        restore?.requestFocus()
        if (hot != null) renderHotSearch(hot)
    }

    private fun removeHistory(adapter: SourceAdapter, query: String?, index: Int) {
        lifecycleScope.launch {
            try {
                historyLock.withLock {
                    if (query == null) container.library.clearSearchHistory(adapter.record.id)
                    else container.library.deleteSearchQuery(adapter.record.id, query)
                }
                if (source !== adapter || submitted || bar.query.isNotEmpty()) return@launch
                FpToast.show(this@SearchActivity, getString(if (query == null) R.string.search_history_cleared else R.string.search_history_deleted))
                showHistory(adapter, if (isTv && !bar.editing) index else null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FpToast.show(this@SearchActivity, getString(R.string.browse_history_failed))
            }
        }
    }

    private fun heading(label: Int) = headingText(getString(label))

    private fun headingText(text: String) = Ui.display(this, text, if (isTv) 22f else 18f).apply {
        setPadding(0, dp(16), 0, dp(8))
        ViewCompat.setAccessibilityHeading(this, true)
    }

    private fun renderHotSearch(hot: HotSearchResult) {
        if (hot.guesses.isNotEmpty()) {
            terms.addView(heading(R.string.search_hot))
            for (entry in hot.guesses.take(10)) {
                if (entry.word.isBlank()) continue
                val row = termRow(hotLabel(entry.word, entry.score), FpIcons.whatshot) { submit(entry.word) }
                if (firstTerm == null) rememberFirstTerm(row)
                terms.addView(row, Ui.lp(MATCH_PARENT))
            }
        }
        for (board in hot.boards) {
            if (board.items.isEmpty()) continue
            terms.addView(headingText(board.name.ifBlank { getString(R.string.search_hot) }))
            board.items.take(10).forEachIndexed { index, entry ->
                if (entry.word.isBlank()) return@forEachIndexed
                val row = Ui.row(this).apply {
                    isFocusable = true
                    minimumHeight = dp(if (isTv) 56 else 48)
                    applySearchFocus(10f)
                    setOnClickListener { submit(entry.word) }
                    val ink = if (index < 3) palette.accent else palette.textFaint
                    addView(Ui.display(context, (index + 1).toString().padStart(2, '0'), if (isTv) 21f else 17f, ink), Ui.lp(dp(42)))
                    addView(Ui.text(context, entry.word, if (isTv) 19f else 16f, maxLines = 2), Ui.lp(0, weight = 1f))
                    if (entry.score.isNotBlank()) addView(Ui.text(context, entry.score, if (isTv) 16f else 13f, ink, maxLines = 1).apply {
                        maxWidth = dp(if (isTv) 144 else 84)
                    }, Ui.lp().apply { marginStart = dp(12) })
                }
                if (firstTerm == null) rememberFirstTerm(row)
                terms.addView(row, Ui.lp(MATCH_PARENT))
            }
        }
    }

    private fun hotLabel(word: String, score: String): String =
        if (score.isBlank()) word else "$word  ·  $score"

    private fun icon(code: String) = FpIconView(this).apply {
        setIcon(code, if (isTv) 22 else 18, palette.textFaint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun termRow(value: CharSequence, code: String, primary: Boolean = false, choose: () -> Unit) = Ui.row(this).apply {
        isFocusable = true
        minimumHeight = dp(if (isTv) 56 else 48)
        setPaddingRelative(dp(10), dp(4), dp(10), dp(4))
        setOnClickListener { choose() }
        if (primary) applySearchFocus(8f, palette.surface) else applySearchFocus(8f)
        addView(icon(code), Ui.lp(dp(24), dp(24)).apply { marginEnd = dp(10) })
        addView(Ui.text(context, value, if (isTv) 19f else 16f, bold = primary, maxLines = 2), Ui.lp(0, weight = 1f))
        if (primary) addView(icon(FpIcons.chevron_right), Ui.lp(dp(24), dp(24)))
    }

    private fun submit(raw: String, record: Boolean = true) {
        val query = raw.trim()
        if (query.isEmpty()) return
        val adapter = source ?: return
        if (!adapter.supports(Cap.SEARCH)) return
        request?.cancel()
        submitted = true
        bar.setQuery(query)
        bar.dismissKeyboard()
        if (isTv && !filters.hasFocus()) bar.parkFocus()
        results = SearchResults()
        posters.submitList(null)
        showState { showLoading() }
        if (record) lifecycleScope.launch {
            try {
                historyLock.withLock { container.library.addSearchQuery(adapter.record.id, query) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FpToast.show(this@SearchActivity, getString(R.string.browse_history_failed))
            }
        }
        load(adapter, query, first = true)
    }

    private fun loadMore() {
        if (request?.isActive == true || results.next.isEmpty() || !submitted) return
        load(source ?: return, bar.query, first = false)
    }

    private fun load(adapter: SourceAdapter, query: String, first: Boolean) {
        val current = results
        val searchFilter = filters.value
        if (!first && isTv && footer.hasFocus()) focusContent()
        footer.visibility = View.GONE
        request = lifecycleScope.launch {
            try {
                // A duplicate-only page cannot trigger another scroll. Bound retries even for broken cursors.
                var attempts = 0
                do {
                    val page = if (searchFilter.isNotEmpty() && adapter.supports(Cap.SEARCH_FILTER)) {
                        adapter.searchFiltered(query, current.next, 20, searchFilter)
                    } else adapter.search(query, current.next, 20)
                    ensureActive()
                    val added = current.append(page)
                    attempts++
                } while (!added && current.next.isNotEmpty() && attempts < 3)
                val items = current.items
                if (items.isEmpty()) {
                    showState {
                        showEmpty(getString(R.string.search_no_result, query), getString(R.string.search_result_empty_hint),
                            getString(R.string.search_edit_query)) { bar.edit(showKeyboard = true, selectAll = true) }
                        setSecondaryAction(getString(R.string.action_retry)) { submit(query, record = false) }
                    }
                    focusAfterSubmit()
                    return@launch
                }
                panel.visibility = View.GONE
                grid.visibility = View.VISIBLE
                resultHeader.visibility = View.VISIBLE
                resultCount.text = getString(R.string.search_results_count, items.size)
                posters.submitList(items) {
                    if (current !== results || !submitted) return@submitList
                    if (first) grid.scrollToPosition(0)
                    // Wait for the committed list to lay out before moving TV focus or testing scrollability.
                    grid.doOnPreDraw {
                        if (current !== results || !submitted) return@doOnPreDraw
                        if (first && isTv && bar.focusParked) focusContent()
                        if (current.next.isNotEmpty() && (!grid.canScrollVertically(1) || attempts == 3)) {
                            footer.setLabel(getString(R.string.browse_more_results))
                            footer.visibility = View.VISIBLE
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (first) {
                    showState { showError(messageText = errorText(e)) { submit(query, record = false) } }
                    focusAfterSubmit()
                } else {
                    footer.setLabel(getString(R.string.discover_load_more_failed))
                    footer.visibility = View.VISIBLE
                    FpToast.show(this@SearchActivity, errorText(e))
                }
            }
        }
    }

    private fun showTerms() {
        showPanel()
        state.visibility = View.GONE
        terms.visibility = View.VISIBLE
    }

    private fun showState(render: FpStateView.() -> Unit) {
        showPanel()
        terms.visibility = View.GONE
        state.setSecondaryAction(null, null)
        state.render()
    }

    private fun showPanel() {
        grid.visibility = View.GONE
        resultHeader.visibility = View.GONE
        footer.visibility = View.GONE
        panel.visibility = View.VISIBLE
        panel.scrollTo(0, 0)
        terms.removeAllViews()
        firstTerm = null
    }

    private fun focusAfterSubmit() {
        if (isTv && bar.focusParked) panel.doOnPreDraw {
            if (bar.focusParked && submitted) focusContent()
        }
    }

    private fun focusContent(): Boolean {
        if (grid.visibility != View.VISIBLE) {
            val first = firstTerm ?: TvFocus.findFirst(state)
            return first?.requestFocus() ?: false
        }
        val manager = grid.layoutManager as? GridLayoutManager ?: return false
        val first = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
        return manager.findViewByPosition(first)?.requestFocus() ?: false
    }

    private fun rememberFirstTerm(view: View) {
        firstTerm = view
        if (isTv && filters.visibility != View.VISIBLE) view.nextFocusUpId = bar.editorId
    }

    private fun openDetail(item: Item) {
        val adapter = source ?: return
        if (adapter === container.sources.active.value) Router.openDetail(this, item, adapter.record.id)
    }

    private fun errorText(error: Exception): String = when (error) {
        is SourceException -> when (error.kind) {
            SourceException.Kind.NETWORK -> getString(R.string.state_network)
            SourceException.Kind.TIMEOUT -> getString(R.string.error_timeout)
            SourceException.Kind.UNSUPPORTED -> getString(R.string.search_no_support)
            else -> error.message
        }
        else -> error.message ?: getString(R.string.error_unknown)
    }

    private companion object {
        const val QUERY = "query"
        const val SUBMITTED = "submitted"
        const val FILTER = "filter"
    }
}

/** Keep the same targets while the query reloads, including the remote's current focus. */
internal class SearchFilters(
    context: Context,
    private val editorId: Int,
    private val focusContent: () -> Boolean,
    private val changed: () -> Unit,
) : HorizontalScrollView(context) {
    private val row = Ui.row(context)
    private var selectedIndex = 0
    val value get() = SEARCH_FILTERS[selectedIndex].first

    init {
        isFocusable = false
        isHorizontalScrollBarEnabled = false
        visibility = GONE
        val edge = Ui.dp(context, searchEdgeDp(context))
        row.setPadding(edge, Ui.dp(context, 4), edge, Ui.dp(context, 4))
        addView(row, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    fun reset(enabled: Boolean) {
        visibility = if (enabled) VISIBLE else GONE
        if (enabled && row.childCount == 0) {
            SEARCH_FILTERS.forEachIndexed { index, (_, label) ->
                val chip = FpChip(context, context.getString(label)).apply {
                    minWidth = Ui.dp(context, 48)
                    setSingleLine()
                    if (Tokens.isTv(context)) {
                        nextFocusUpId = editorId
                        setOnKeyListener { _, key, event ->
                            key == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN &&
                                event.repeatCount == 0 && focusContent()
                        }
                    }
                    setOnClickListener {
                        if (index != selectedIndex) {
                            select(index)
                            changed()
                        }
                    }
                }
                row.addView(chip, Ui.lp().apply { marginEnd = Ui.dp(context, 6) })
            }
        }
        select(0)
        scrollTo(0, 0)
    }

    private fun select(index: Int) {
        selectedIndex = index
        for (i in 0 until row.childCount) (row.getChildAt(i) as FpChip).setSelectedChip(i == index)
    }

    fun selectValue(value: String) {
        val index = SEARCH_FILTERS.indexOfFirst { it.first == value }
        if (index >= 0) select(index)
    }

    fun focusSelection() = visibility == VISIBLE && row.getChildAt(selectedIndex).requestFocus()

    private companion object {
        val SEARCH_FILTERS = listOf(
            "" to R.string.search_filter_all,
            "short_play" to R.string.search_filter_short_play,
            "comic" to R.string.search_filter_comic,
            "ai_comic" to R.string.search_filter_ai,
            "film" to R.string.search_filter_film,
        )
    }
}
