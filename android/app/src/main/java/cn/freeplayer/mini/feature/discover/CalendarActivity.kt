package cn.freeplayer.mini.feature.discover

import cn.freeplayer.mini.core.source.isHongguoV2Package
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.CalendarResult
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.core.ui.widget.PosterAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Release calendar: a source-provided date strip plus the poster grid for the
 * selected day. Reservations are only built when the source declares the
 * capability, and are mirrored into the local library so they survive without
 * a login.
 */
class CalendarActivity : BaseActivity() {

    private lateinit var topBar: PageTopBar
    private lateinit var dateStrip: DiscoverDateStrip
    private lateinit var reserveButton: FpButton
    private lateinit var recycler: RecyclerView
    private lateinit var stateView: FpStateView
    private lateinit var footer: FpButton
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var adapter: PosterAdapter

    private var boundAdapter: SourceAdapter? = null
    private var boundSourceId: String = ""
    private var loadJob: Job? = null
    private var loadToken: Int = 0

    private val items = mutableListOf<Item>()
    private var dates: List<String> = emptyList()
    private var selectedDate: String = ""
    private var nextCursor: String = ""
    private var endReached: Boolean = false
    private var loading: Boolean = false
    private var loadingMore: Boolean = false
    private var stalledPages: Int = 0
    private var shouldFocusFirst: Boolean = true

    private var reservedIds: Set<String> = emptySet()
    private var focusedItem: Item? = null
    private var pendingReservation: Item? = null
    private val reservationInFlight = mutableSetOf<String>()

    private val focusListener = object : ViewTreeObserver.OnGlobalFocusChangeListener {
        override fun onGlobalFocusChanged(oldFocus: View?, newFocus: View?) {
            if (newFocus == null) return
            var node: View? = newFocus
            while (node != null) {
                if (node.parent === recycler) {
                    val position = recycler.getChildAdapterPosition(node)
                    focusedItem = adapter.currentList.getOrNull(position)
                    return
                }
                node = node.parent as? View
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRoot())
        showLoadingState()
        recycler.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        observeSources()
    }

    private fun buildRoot(): View {
        val context = this
        val palette = Tokens.palette(context)
        val root = FrameLayout(context).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        topBar = PageTopBar(context, getString(R.string.calendar_title))
        column.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        val stripRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(context, 2), 0, Ui.dp(context, 2))
        }
        dateStrip = DiscoverDateStrip(context).apply {
            visibility = View.GONE
            onDateSelected = { date -> onDatePicked(date) }
        }
        stripRow.addView(dateStrip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        reserveButton = FpButton(context, getString(R.string.calendar_reserve), ButtonStyle.SECONDARY).apply {
            visibility = View.GONE
            minimumHeight = Ui.dp(context, 48)
            setOnClickListener { reserveFocusedItem() }
        }
        stripRow.addView(reserveButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            leftMargin = Ui.dp(context, 12)
            rightMargin = Ui.dp(context, if (isTv) 48 else 16)
        })
        column.addView(stripRow, LinearLayout.LayoutParams(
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
            onClick = { item ->
                focusedItem = item
                updateReserveButton()
                openDetail(item)
            },
            onLongClick = { item -> toggleReservation(item) },
            subtitle = { item ->
                if (reservedIds.contains(item.id)) getString(R.string.calendar_reserved) else item.displaySubtitle
            },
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
        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
            val nav = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            val ime = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(nav.left, 0, nav.right, maxOf(nav.bottom, ime))
            insets
        }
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
        items.clear()
        adapter.submitList(emptyList())
        dates = emptyList()
        selectedDate = ""
        nextCursor = ""
        endReached = false
        loading = false
        loadingMore = false
        stalledPages = 0
        swipe.isRefreshing = false
        footer.visibility = View.GONE
        swipe.visibility = View.GONE
        shouldFocusFirst = true
        dateStrip.setDates(emptyList(), "")
        dateStrip.visibility = View.GONE
        reservedIds = emptySet()
        focusedItem = null
        pendingReservation = null
        reservationInFlight.clear()
        reserveButton.visibility = if (source != null && supportsReserve(source)) View.VISIBLE else View.GONE

        if (source == null) {
            showLoadingState()
            return
        }
        if (!source.supports(Cap.CALENDAR)) {
            showUnsupportedState()
            return
        }
        showLoadingState()
        loadCalendar(reset = true, date = "")
        loadReservedIds(source)
    }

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

    private fun loadCalendar(reset: Boolean, date: String, fromSwipe: Boolean = false) {
        val source = boundAdapter ?: return
        if (!source.supports(Cap.CALENDAR)) {
            showUnsupportedState()
            return
        }
        if (!reset && (loading || loadingMore || endReached || nextCursor.isEmpty())) return
        val token = ++loadToken
        val cursor = if (reset) "" else nextCursor
        val requestDate = if (reset) date else selectedDate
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
                recycler.scrollToPosition(0)
                showLoadingState()
            } else if (items.isEmpty()) {
                showLoadingState()
            }
        } else {
            loadingMore = true
            footer.visibility = View.GONE
        }

        loadJob = lifecycleScope.launch {
            try {
                val result = source.calendar(requestDate, cursor)
                if (token != loadToken || source !== boundAdapter) return@launch
                applyCalendar(result, reset, cursor, requestDate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (token != loadToken || source !== boundAdapter) return@launch
                loading = false
                loadingMore = false
                swipe.isRefreshing = false
                if (!reset) {
                    footer.visibility = View.VISIBLE
                    FpToast.show(this@CalendarActivity, errorText(e))
                } else if (fromSwipe && items.isNotEmpty()) {
                    recycler.visibility = View.VISIBLE
                    swipe.visibility = View.VISIBLE
                    stateView.hideState()
                    FpToast.show(this@CalendarActivity, errorText(e))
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

    private fun applyCalendar(
        result: CalendarResult,
        reset: Boolean,
        requestCursor: String,
        requestedDate: String,
    ) {
        val previousDates = dates
        val incomingDates = result.dates.asSequence()
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        if (incomingDates.isNotEmpty()) {
            dates = incomingDates
        } else if (dates.isEmpty() && result.targetDate.isNotBlank()) {
            dates = listOf(result.targetDate)
        }

        if (reset) {
            selectedDate = when {
                requestedDate.isNotBlank() -> requestedDate
                else -> pickDefaultDate(result, dates)
            }
        }

        val datesChanged = dates != previousDates
        if (dates.isNotEmpty()) {
            dateStrip.visibility = View.VISIBLE
            if (datesChanged) {
                dateStrip.setDates(dates, selectedDate)
            } else if (reset) {
                dateStrip.select(selectedDate)
            }
        } else {
            dateStrip.visibility = View.GONE
        }

        var added = 0
        if (reset) {
            items.clear()
            result.items.forEach { item ->
                if (item.id.isNotEmpty() && items.none { it.id == item.id }) {
                    items.add(item)
                    added++
                }
            }
        } else {
            val known = items.mapTo(HashSet()) { it.id }
            result.items.forEach { item ->
                if (item.id.isNotEmpty() && known.add(item.id)) {
                    items.add(item)
                    added++
                }
            }
        }
        if (!reset) {
            if (added == 0) stalledPages++ else stalledPages = 0
        }
        nextCursor = result.next
        if (result.next.isEmpty() || result.next == requestCursor || stalledPages >= 3) {
            endReached = true
        }
        adapter.submitList(items.toList())
        if (reset || focusedItem == null || items.none { it.id == focusedItem?.id }) {
            focusedItem = items.firstOrNull()
        }
        updateReserveButton()
        if (reset) recycler.scrollToPosition(0)
        footer.visibility = View.GONE
        if (items.isEmpty()) {
            showEmptyState()
        } else {
            stateView.setSecondaryAction(null, null)
            stateView.hideState()
            swipe.visibility = View.VISIBLE
            recycler.visibility = View.VISIBLE
            if (reset && isTv && shouldFocusFirst) {
                shouldFocusFirst = false
                focusFirstCard()
            }
        }
    }

    private fun pickDefaultDate(result: CalendarResult, available: List<String>): String {
        val candidates = listOf(result.targetDate, result.defaultDate, result.currentDate)
        for (candidate in candidates) {
            if (candidate.isNotBlank() && (available.isEmpty() || available.contains(candidate))) {
                return candidate
            }
        }
        return available.firstOrNull().orEmpty()
    }

    private fun onDatePicked(date: String) {
        if (date.isBlank() || date == selectedDate) return
        selectedDate = date
        dateStrip.select(date)
        footer.visibility = View.GONE
        loadCalendar(reset = true, date = date)
    }

    private fun loadMore() {
        if (loading || loadingMore || endReached || nextCursor.isEmpty()) return
        loadCalendar(reset = false, date = selectedDate)
    }

    private fun currentDate(): String = selectedDate.ifEmpty { dates.firstOrNull().orEmpty() }

    private fun onPullRefresh() {
        val source = boundAdapter
        if (source == null) {
            swipe.isRefreshing = false
            retry()
            return
        }
        if (!source.supports(Cap.CALENDAR)) {
            swipe.isRefreshing = false
            showUnsupportedState()
            return
        }
        loadCalendar(reset = true, date = currentDate(), fromSwipe = true)
    }

    private fun retry() {
        val source = boundAdapter
        if (source == null || container.sources.status.value is SourceStatus.Error) {
            lifecycleScope.launch { container.sources.reloadActive() }
            return
        }
        if (!source.supports(Cap.CALENDAR)) {
            showUnsupportedState()
            return
        }
        loadCalendar(reset = true, date = currentDate())
    }

    // ------------------------------------------------------------ reservation

    private fun supportsReserve(source: SourceAdapter): Boolean =
        source.supports(Cap.RESERVE) || source.supports(Cap.RESERVATION_ALIAS) ||
            source.record.kind == cn.freeplayer.mini.core.model.SourceKind.LOCAL_JS

    private fun loadReservedIds(source: SourceAdapter) {
        lifecycleScope.launch {
            val ids = runCatching {
                if (source.record.isHongguoV2Package() && source.account.loggedIn && supportsReserve(source)) {
                    source.reservations(limit = 100).items.map { it.id }.toSet()
                } else {
                    container.library.reservations()
                        .filter { it.sourceId == source.record.id }
                        .map { it.itemId }
                        .toSet()
                }
            }.getOrDefault(emptySet())
            if (source !== boundAdapter) return@launch
            reservedIds = ids
            if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
    }

    private fun reserveFocusedItem() {
        val item = focusedItem ?: adapter.currentList.firstOrNull()
        if (item == null) {
            FpToast.show(this, getString(R.string.calendar_reserve_focus_hint))
            return
        }
        focusedItem = item
        updateReserveButton()
        toggleReservation(item)
    }

    private fun updateReserveButton() {
        val item = focusedItem
        reserveButton.setLabel(
            if (item != null) "${getString(R.string.calendar_reserve)} · ${item.title.take(10)}"
            else getString(R.string.calendar_reserve),
        )
        reserveButton.contentDescription = if (item != null) {
            "${getString(R.string.calendar_reserve)} ${item.title}"
        } else getString(R.string.calendar_reserve)
    }

    private fun toggleReservation(item: Item) {
        val source = boundAdapter ?: return
        if (!supportsReserve(source)) return
        focusedItem = item
        if (!reservationInFlight.add(item.id)) return
        val cloudReserve = source.supports(Cap.RESERVE) || source.supports(Cap.RESERVATION_ALIAS)
        if (cloudReserve && source.supports(Cap.AUTH) && !source.account.loggedIn) {
            reservationInFlight.remove(item.id)
            pendingReservation = item
            FpToast.show(this, getString(R.string.calendar_login_required))
            Router.openLogin(this)
            return
        }
        lifecycleScope.launch {
            try {
                val sourceId = source.record.id
                val reserved = runCatching {
                    if (source.record.isHongguoV2Package() && source.account.loggedIn && cloudReserve) {
                        source.reservations(limit = 100).items.any { it.id == item.id }
                    } else {
                        container.library.isReserved(sourceId, item.id)
                    }
                }.getOrDefault(false)
                val target = !reserved
                if (source.supports(Cap.RESERVE) || source.supports(Cap.RESERVATION_ALIAS)) {
                    source.setReservation(item.id, target)
                }
                runCatching {
                    container.library.setReservation(sourceId, item, target, selectedDate)
                }
                FpToast.show(
                    this@CalendarActivity,
                    getString(if (target) R.string.calendar_reserve_done else R.string.calendar_reserve_cancelled),
                )
                loadReservedIds(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isAuthError(e) && source.supports(Cap.AUTH)) {
                    pendingReservation = item
                    Router.openLogin(this@CalendarActivity)
                } else {
                    FpToast.show(
                        this@CalendarActivity,
                        getString(R.string.calendar_reserve_failed, errorText(e)),
                    )
                }
            } finally {
                reservationInFlight.remove(item.id)
            }
        }
    }

    private fun isAuthError(error: Throwable): Boolean {
        if (error !is SourceException) return false
        return error.code == 40100 || error.code == 401 ||
            error.message.contains("登录") || error.message.contains("未授权") ||
            error.message.contains("401")
    }

    override fun onResume() {
        super.onResume()
        val pending = pendingReservation
        if (pending != null) {
            val source = boundAdapter
            if (source != null && source.account.loggedIn) {
                pendingReservation = null
                toggleReservation(pending)
            } else {
                pendingReservation = null
            }
        }
        boundAdapter?.let { source -> loadReservedIds(source) }
    }

    // ----------------------------------------------------------------- states

    private fun showLoadingState() {
        swipe.visibility = View.GONE
        footer.visibility = View.GONE
        stateView.setSecondaryAction(null, null)
        stateView.showLoading()
    }

    private fun showEmptyState() {
        swipe.visibility = View.GONE
        footer.visibility = View.GONE
        stateView.setSecondaryAction(null, null)
        stateView.showEmpty(
            titleText = getString(R.string.calendar_empty),
            messageText = getString(R.string.calendar_empty_hint),
            actionText = getString(R.string.action_refresh),
        ) {
            loadCalendar(reset = true, date = currentDate())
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
        dateStrip.visibility = View.GONE
        reserveButton.visibility = View.GONE
        stateView.setSecondaryAction(null, null)
        stateView.showError(
            titleText = getString(R.string.calendar_no_support),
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
            SourceException.Kind.UNSUPPORTED -> getString(R.string.calendar_no_support)
            else -> error.message
        }
        else -> error.message ?: getString(R.string.error_unknown)
    }

    // --------------------------------------------------------------- helpers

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
        if (::recycler.isInitialized && recycler.viewTreeObserver.isAlive) {
            recycler.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        }
        super.onDestroy()
    }
}