package cn.freeplayer.mini.feature.library

import cn.freeplayer.mini.core.source.isHongguoV2Package
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.normalizeEpochMs
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.source.CloudFavoriteGroup
import cn.freeplayer.mini.core.source.FavoriteEpisode
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.favoriteEpisodeVid
import cn.freeplayer.mini.core.source.hongguoFavoriteGroups
import cn.freeplayer.mini.core.source.isFavoriteAuthError
import cn.freeplayer.mini.core.source.usesHongguoCloudFavorites
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.core.ui.widget.AutoGrid
import cn.freeplayer.mini.core.ui.widget.PosterAdapter
import cn.freeplayer.mini.feature.download.DownloadsActivity
import cn.freeplayer.mini.feature.player.PlayerOptionSheet
import cn.freeplayer.mini.core.ui.widget.FpToast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

/**
 * Device shelves are isolated per source; Hongguo favorites are account-only.
 */
class LibraryFragment : Fragment() {

    private val container get() = MiniApp.container(requireActivity().application)

    private lateinit var recycler: RecyclerView
    private lateinit var stateView: FpStateView
    private var topBar: PageTopBar? = null
    private var searchAction: View? = null
    private lateinit var chipRow: LinearLayout
    private lateinit var resumeRow: ResumeRow
    private lateinit var shortcuts: LinearLayout
    private var accountRow: LinearLayout? = null
    private var downloadsRow: LinearLayout? = null
    private lateinit var clearButton: FpIconButton
    private lateinit var adapter: PosterAdapter
    private lateinit var historyTools: LinearLayout
    private lateinit var historySummary: android.widget.TextView
    private val historyFilterChips = ArrayList<FpChip>()
    private var historyFilter = 0
    private var shelfItems: List<Item> = emptyList()
    private var historyLead: LibraryEntry? = null
    private var tabKeys: List<TabKey> = emptyList()
    private var selected = 0
    private var loadJob: Job? = null
    private var entries: List<LibraryEntry> = emptyList()
    private var cloudFavorites: Map<String, CloudFavoriteGroup> = emptyMap()
    private var cloudItems: Map<String, Item> = emptyMap()
    private var cloudGroups: Map<String, List<Item>> = emptyMap()
    private var cloudOwner: CloudOwner? = null
    private var cloudAction: Job? = null
    private var lastSourceId = ""
    private var lastRemoteSyncAt = 0L
    private var lastRemoteSyncSource = ""
    private var remoteSyncJob: Job? = null

    private data class TabKey(val table: String, val label: String)
    private data class CloudOwner(val source: SourceAdapter, val epoch: Int, val userId: String)

    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val column = Ui.column(context).apply { background = Ui.atmosphere(context) }
        val tv = Tokens.isTv(context)
        val edge = Ui.dp(context, if (tv) 48 else 20)
        val gap = Ui.dp(context, 6)
        val gridEdge = edge - gap
        val bottom = Ui.dp(context, if (tv || Tokens.isTablet(context)) 32 else 88)
        topBar = PageTopBar(context, getString(R.string.library_title), showBack = false).also {
            if (tv) it.setPadding(edge, 0, edge, gap)
            it.setSource(getString(R.string.action_switch_source)) { Router.openSources(context) }
            column.addView(it, Ui.lp(MATCH_PARENT))
        }
        val header = Ui.column(context).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            clipChildren = false
        }
        fun inset(top: Int = 0) = Ui.lp(MATCH_PARENT).apply {
            leftMargin = gap
            rightMargin = gap
            topMargin = Ui.dp(context, top)
        }
        resumeRow = ResumeRow(context, ::resumeEntry) { confirmRemove(it.toItem(), "history") }
        header.addView(resumeRow, inset())
        accountRow = null
        downloadsRow = null
        shortcuts = Ui.row(context)
        shortcuts.addView(shortcut(FpIcons.forum, getString(R.string.feedback_title)).apply {
            contentDescription = getString(R.string.feedback_title)
            setOnClickListener { Router.openFeedback(context) }
        }, Ui.lp(0, WRAP_CONTENT, 1f))
        header.addView(shortcuts, inset(8))
        val shelves = Ui.row(context)
        chipRow = Ui.row(context)
        shelves.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            addView(chipRow)
        }, Ui.lp(0, WRAP_CONTENT, 1f))
        clearButton = FpIconButton(context, FpIcons.delete).apply {
            contentDescription = getString(R.string.profile_clear_history)
            visibility = View.GONE
        }
        shelves.addView(clearButton, Ui.lp(Ui.dp(context, 48), Ui.dp(context, 48)))
        header.addView(shelves, inset(12))
        historyTools = Ui.column(context).apply {
            visibility = View.GONE
            setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), Ui.dp(context, 6))
        }
        historySummary = Ui.text(context, "", if (tv) 17f else 13f, Tokens.palette(context).textDim).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        historyTools.addView(historySummary, Ui.lp(MATCH_PARENT))
        val filterRow = Ui.row(context).apply { setPadding(0, Ui.dp(context, 6), 0, 0) }
        listOf(
            R.string.library_history_all,
            R.string.library_history_unfinished,
            R.string.library_history_finished,
        ).forEachIndexed { index, label ->
            val chip = FpChip(context, getString(label)).apply {
                textSize = if (tv) 16f else 13f
                setOnClickListener {
                    historyFilter = index
                    submitShelf(shelfItems, historyLead)
                }
            }
            historyFilterChips += chip
            filterRow.addView(chip, Ui.lp().apply { rightMargin = Ui.dp(context, 8) })
        }
        historyTools.addView(filterRow, Ui.lp(MATCH_PARENT))
        header.addView(historyTools, inset())
        stateView = FpStateView(context, compact = true)
        header.addView(stateView, Ui.lp(MATCH_PARENT))

        // Keep the header in the same scroll as the grid, including on short TV windows.
        recycler = RecyclerView(context).apply {
            clipToPadding = false
            setPadding(gridEdge, gap, gridEdge, bottom)
            itemAnimator = null
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(outRect: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    if (parent.getChildAdapterPosition(view) > 0) outRect.set(gap, gap, gap, gap * 2)
                }
            })
        }
        adapter = PosterAdapter(
            onClick = { item ->
                when (tabKeys.getOrNull(selected)?.table) {
                    "history" -> entryFor(item)?.let(::resumeEntry)
                    "favorites" -> {
                        if (container.sources.active.value?.usesHongguoCloudFavorites() == true) openCloudFavorite(item)
                        else Router.openDetail(context, item, lastSourceId)
                    }
                    else -> Router.openDetail(context, item, lastSourceId)
                }
            },
            onLongClick = { item -> tabKeys.getOrNull(selected)?.let { confirmRemove(item, it.table) } },
            progress = { item -> entryFor(item)?.progress?.takeIf { it > 0f } },
            subtitle = { item -> subtitleFor(item) },
        )
        val grid = GridLayoutManager(context, 2)
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (position == 0) grid.spanCount else 1
        }
        recycler.layoutManager = grid
        AutoGrid.grid(context, recycler)
        val intro = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = 1
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(header) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        }
        recycler.adapter = ConcatAdapter(intro, adapter)
        column.addView(recycler, Ui.lp(MATCH_PARENT, 0, 1f))
        column.setOnApplyWindowInsetsListener { _, insets ->
            val nav = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            recycler.setPadding(gridEdge, gap, gridEdge, bottom + nav)
            insets
        }
        column.requestApplyInsets()
        return column
    }

    private fun shortcut(icon: String, label: String): LinearLayout {
        val context = requireContext()
        val tv = Tokens.isTv(context)
        return Ui.row(context).apply {
            minimumHeight = Ui.dp(context, if (tv) 60 else 52)
            isFocusable = true
            FocusHelper.attach(this, 1.04f)
            val glyph = FpIconView(context).apply { setIcon(icon, if (tv) 26 else 22, Tokens.palette(context).text) }
            addView(glyph, Ui.lp(Ui.dp(context, 28), Ui.dp(context, 28)))
            addView(Ui.text(context, label, if (tv) 18f else 15f, maxLines = 2),
                Ui.lp(0, WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(context, 6) })
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        searchAction = null
        topBar?.addAction(FpIcons.settings, getString(R.string.nav_settings)) { Router.openSettings(requireContext()) }
        clearButton.setOnClickListener { clearCurrent() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch {
                    container.sources.active.collect { source ->
                        if (source?.supports(Cap.SEARCH) == true && searchAction == null) {
                            searchAction = topBar?.addAction(FpIcons.search, getString(R.string.nav_search)) {
                                Router.openSearch(requireContext())
                            }
                        } else if (source?.supports(Cap.SEARCH) != true) {
                            searchAction?.let { (it.parent as? ViewGroup)?.removeView(it) }
                            searchAction = null
                        }
                        val id = source?.record?.id.orEmpty()
                        if (id != lastSourceId) {
                            remoteSyncJob?.cancel()
                            lastSourceId = id
                            selected = 0
                            historyFilter = 0
                            clearShelfRows()
                            resumeRow.bind(null)
                            adapter.submitList(emptyList())
                            recycler.scrollToPosition(0)
                        }
                        rebuildTabs()
                        renderAccount()
                        renderDownloads()
                        if (!isHidden) loadEntries()
                    }
                }
                launch { container.sources.activeRecord.collect { topBar?.setKicker(it?.name.orEmpty()) } }
                launch {
                    combine(container.sources.account, container.sources.loginEpoch) { _, _ -> Unit }.collect {
                        renderAccount()
                        val current = container.sources.active.value
                        if (!isHidden && (isCloudShelfSelected() ||
                                current?.record?.isHongguoV2Package() == true)) loadEntries()
                    }
                }
                launch {
                    container.downloads.state.collect { renderDownloads() }
                }
                launch {
                    container.sources.status.collect { status ->
                        if (status is cn.freeplayer.mini.core.source.SourceStatus.Error) {
                            val noRecord = container.sources.activeRecord.value == null
                            val action = if (noRecord) R.string.nav_settings else R.string.action_retry
                            stateView.showError(messageText = status.message, actionText = getString(action)) {
                                if (noRecord) Router.openSettings(requireContext())
                                else viewLifecycleOwner.lifecycleScope.launch { container.sources.reloadActive() }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun renderDownloads() {
        val state = container.downloads.state.value
        val available = state.hasDownloads || container.sources.supports(Cap.DOWNLOAD)
        if (!available) {
            downloadsRow?.let(shortcuts::removeView)
            downloadsRow = null
            return
        }
        val row = downloadsRow ?: shortcut(FpIcons.download, getString(R.string.download_library_entry)).also {
            it.setOnClickListener { Router.openDownloads(requireContext()) }
            shortcuts.addView(it, Ui.lp(0, WRAP_CONTENT, 1f))
            downloadsRow = it
        }
        val label = getString(R.string.download_library_entry)
        (row.getChildAt(1) as android.widget.TextView).text = if (state.hasDownloads) "$label · ${state.items.size}" else label
        row.contentDescription = if (state.hasDownloads) {
            getString(R.string.download_library_entry) + ", " + getString(
                R.string.download_library_summary, state.items.size, DownloadsActivity.formatBytes(state.cacheBytes),
            )
        } else getString(R.string.download_library_entry)
    }

    override fun onResume() {
        super.onResume()
        container.downloads.refreshRequirements()
        if (!isHidden) loadEntries()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && view != null) loadEntries()
    }

    private fun rebuildTabs() {
        val source = container.sources.active.value
        val caps = source?.capabilities.orEmpty()
        val keys = mutableListOf<TabKey>()
        val hongguo = source?.usesHongguoCloudFavorites() == true
        val localJs = source?.record?.kind == cn.freeplayer.mini.core.model.SourceKind.LOCAL_JS
        if (source != null && (!hongguo || Cap.FAVORITE in caps)) keys.add(TabKey("favorites", getString(R.string.nav_favorites)))
        keys.add(TabKey("history", getString(R.string.nav_history)))
        if (Cap.LIKE in caps || Cap.localFeedLikes(caps)) keys.add(TabKey("likes", getString(R.string.nav_likes)))
        if (caps.contains(Cap.FOLLOW) || localJs) keys.add(TabKey("follows", getString(R.string.nav_follow)))
        if (caps.contains(Cap.RESERVE) || caps.contains(Cap.RESERVATION_ALIAS) || localJs) {
            keys.add(TabKey("reservations_offline", getString(R.string.nav_reservations_offline)))
            keys.add(TabKey("reservations_online", getString(R.string.nav_reservations_online)))
        }
        val previous = tabKeys.getOrNull(selected)?.table
        tabKeys = keys
        selected = keys.indexOfFirst { it.table == previous }.coerceAtLeast(0)
        if (::historyTools.isInitialized) updateHistoryTools(historyLead)
        chipRow.removeAllViews()
        keys.forEachIndexed { index, key ->
            val chip = FpChip(requireContext(), key.label).apply {
                setSelectedChip(selected == index)
                textSize = if (Tokens.isTv(context)) 22f else 18f
                setPadding(0, 0, 0, 0)
                minWidth = Ui.dp(context, 48)
                minimumHeight = Ui.dp(context, 48)
                setOnClickListener {
                    if (selected != index) {
                        (chipRow.getChildAt(selected) as FpChip).setSelectedChip(false)
                        selected = index
                        if (key.table != "history") historyFilter = 0
                        clearButton.visibility = View.GONE
                        clearShelfRows()
                        setSelectedChip(true)
                        loadEntries()
                    }
                }
            }
            chipRow.addView(chip, Ui.lp().apply { rightMargin = Ui.dp(requireContext(), 14) })
        }
    }

    private fun renderAccount() {
        val source = container.sources.active.value
        if (source == null || !source.supports(Cap.AUTH)) {
            accountRow?.let(shortcuts::removeView)
            accountRow = null
            return
        }
        val account = source.account
        val label = if (account.loggedIn) account.userName.ifBlank { getString(R.string.login_account) }
            else getString(R.string.action_login)
        val row = accountRow ?: shortcut(FpIcons.person, label).also {
            shortcuts.addView(it, 0, Ui.lp(0, WRAP_CONTENT, 1f))
            accountRow = it
        }
        (row.getChildAt(1) as android.widget.TextView).text = label
        val photo = account.avatar.takeIf { account.loggedIn && it.isNotBlank() }
        if (row.tag != photo) {
            row.tag = photo
            row.removeViewAt(0)
            val context = requireContext()
            val portrait = if (photo != null) FpCover(context, 14f).apply { loadCover(photo) }
                else FpIconView(context).apply { setIcon(FpIcons.person, 22, Tokens.palette(context).text) }
            row.addView(portrait, 0, Ui.lp(Ui.dp(context, 28), Ui.dp(context, 28)))
        }
        if (!account.loggedIn) {
            row.contentDescription = label
            row.setOnClickListener { Router.openLogin(requireContext()) }
            return
        }
        row.contentDescription = "$label, ${getString(R.string.action_logout)}"
        row.setOnClickListener {
            FpDialog.confirm(requireContext(), getString(R.string.action_logout), getString(R.string.profile_logout_confirm),
                getString(R.string.action_logout), danger = true) {
                viewLifecycleOwner.lifecycleScope.launch {
                    runCatching { source.logout() }
                    container.sources.onLoggedOut()
                    renderAccount()
                }
            }
        }
    }

    private fun clearShelfRows() {
        entries = emptyList()
        shelfItems = emptyList()
        historyLead = null
        cloudFavorites = emptyMap()
        cloudItems = emptyMap()
        cloudGroups = emptyMap()
        cloudOwner = null
        cloudAction?.cancel()
        adapter.submitList(emptyList())
        if (::historyTools.isInitialized) updateHistoryTools(null)
    }

    private fun isHistoryFinished(entry: LibraryEntry): Boolean {
        if (entry.durationMs > 0 && entry.positionMs > 0 &&
            entry.positionMs >= (entry.durationMs - 5_000L).coerceAtLeast(1L)
        ) return true
        return entry.episodeCount > 0 && entry.episodeIndex >= entry.episodeCount && entry.progress >= 0.98f
    }

    private fun updateHistoryTools(lead: LibraryEntry?) {
        val history = tabKeys.getOrNull(selected)?.table == "history"
        if (!history) {
            historyTools.visibility = View.GONE
            return
        }
        val all = ArrayList<LibraryEntry>()
        if (lead != null && lead.itemId.isNotBlank() && entries.none { it.itemId == lead.itemId }) all += lead
        all += entries
        if (all.isEmpty()) {
            historyTools.visibility = View.GONE
            return
        }
        historyTools.visibility = View.VISIBLE
        val finished = all.count(::isHistoryFinished)
        val totalEpisodes = all.sumOf { if (it.episodeCount in 1..100_000) it.episodeCount else 0 }
        historySummary.text = if (totalEpisodes > 0) {
            getString(R.string.library_history_summary, finished, totalEpisodes)
        } else {
            getString(R.string.library_history_summary_no_total, finished, all.size)
        }
        historyFilterChips.forEachIndexed { index, chip -> chip.setSelectedChip(index == historyFilter) }
    }

    private fun submitShelf(items: List<Item>, lead: LibraryEntry? = null) {
        shelfItems = items
        historyLead = lead
        val table = tabKeys.getOrNull(selected)?.table
        val visible = if (table == "history" && historyFilter != 0) {
            items.filter { item ->
                val entry = entries.firstOrNull { it.itemId == item.id } ?: return@filter false
                val finished = isHistoryFinished(entry)
                if (historyFilter == 2) finished else !finished
            }
        } else items
        adapter.submitList(visible)
        updateHistoryTools(lead)
    }

    private fun isCloudShelfSelected(): Boolean {
        val source = container.sources.active.value ?: return false
        val table = tabKeys.getOrNull(selected)?.table ?: return false
        if (source.record.isHongguoV2Package()) {
            return source.account.loggedIn && table in setOf(
                "favorites", "history", "likes", "follows",
                "reservations", "reservations_offline", "reservations_online",
            )
        }
        return table == "favorites" && source.usesHongguoCloudFavorites()
    }

    private fun ownsCloudShelf(owner: CloudOwner) = isAdded && view != null && isCloudShelfSelected() &&
        owner.source === container.sources.active.value && owner.epoch == container.sources.loginEpoch.value &&
        owner.source.account.loggedIn && owner.source.account.userId == owner.userId

    private suspend fun loadCloudFavorites(source: SourceAdapter) {
        if (!source.account.loggedIn) {
            val canLogin = source.supports(Cap.AUTH)
            stateView.showEmpty(getString(R.string.cloud_favorites_login),
                actionText = if (canLogin) getString(R.string.action_login) else null,
                onAction = if (canLogin) ({ Router.openLogin(requireContext()) }) else null)
            return
        }
        val owner = CloudOwner(source, container.sources.loginEpoch.value, source.account.userId)
        try {
            val groups = source.hongguoFavoriteGroups()
            if (!ownsCloudShelf(owner)) return
            cloudOwner = owner
            cloudFavorites = groups.associateBy { it.item.id }
            adapter.submitList(groups.map { it.item })
            if (groups.isEmpty()) stateView.showEmpty(getString(R.string.state_empty_favorite))
            else stateView.hideState()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!ownsCloudShelf(owner)) return
            val login = e.isFavoriteAuthError() && source.supports(Cap.AUTH)
            stateView.showError(messageText = e.message.orEmpty(),
                actionText = getString(if (login) R.string.action_login else R.string.action_retry)) {
                if (login) Router.openLogin(requireContext()) else loadEntries()
            }
        }
    }

    private fun cloudEntry(sourceId: String, item: Item): LibraryEntry {
        val index = item.extraInt("episode_index").takeIf { it > 0 } ?: item.extraInt("vid_index")
        val positionMs = item.extraLong("position_ms").takeIf { it > 0 }
            ?: (item.extraLong("position_sec") * 1000L)
        val durationMs = item.extraLong("duration_ms").takeIf { it > 0 }
            ?: (item.extraLong("duration_sec") * 1000L)
        val updatedAt = normalizeEpochMs(
            item.extraLong("updated_at").takeIf { it > 0 }
                ?: item.extraLong("read_timestamp_ms"),
        )
        return LibraryEntry(
            sourceId = sourceId,
            itemId = item.id,
            title = item.title,
            cover = item.cover,
            episodeId = item.extraString("episode_id").ifBlank { item.extraString("vid") },
            episodeIndex = index,
            positionMs = positionMs,
            durationMs = durationMs,
            updatedAt = updatedAt,
            episodeCount = item.episodeCount,
        )
    }

    private suspend fun fetchCloudShelfPage(source: SourceAdapter, table: String, cursor: String): ItemPage? =
        when (table) {
            "history" -> source.history(cursor, limit = 100)
            "likes" -> source.likes(cursor, limit = 100)
            "follows" -> source.follows(cursor, limit = 100)
            "reservations" -> source.reservations(cursor, limit = 100)
            "reservations_offline" -> source.reservationsByState(false, cursor, limit = 100)
            "reservations_online" -> source.reservationsByState(true, cursor, limit = 100)
            else -> null
        }

    private suspend fun loadCloudShelf(source: SourceAdapter, table: String) {
        val owner = CloudOwner(source, container.sources.loginEpoch.value, source.account.userId)
        try {
            var page = fetchCloudShelfPage(source, table, "") ?: return
            if (!ownsCloudShelf(owner)) return
            val collected = ArrayList<Item>()
            var cursor = ""
            var pages = 0
            var mergedCount = 0
            var anyError: Exception? = null
            val seenCursors = HashSet<String>()
            while (true) {
                pages++
                collected += page.items
                if (!ownsCloudShelf(owner)) return
                val valid = collected.filter { it.id.isNotBlank() }
                val groups = if (table == "likes") valid.groupBy { it.id } else emptyMap()
                val unique = if (table == "likes") {
                    groups.values.map { list ->
                        list.firstOrNull { it.extraString("vid").isNotBlank() } ?: list.first()
                    }
                } else valid.distinctBy { it.id }
                cloudOwner = owner
                cloudGroups = groups
                cloudItems = unique.associateBy { it.id }
                entries = unique.map { cloudEntry(source.record.id, it) }
                submitShelf(unique)
                if (table == "history" && entries.isNotEmpty()) {
                    resumeRow.bind(entries.firstOrNull { it.episodeId.isNotBlank() } ?: entries.first())
                    if (entries.size > mergedCount) {
                        val slice = entries.subList(mergedCount, entries.size).toList()
                        mergedCount = entries.size
                        lifecycleScope.launch(Dispatchers.IO) {
                            slice.forEach { runCatching { container.library.mergeHistory(it) } }
                        }
                    }
                }
                if (unique.isNotEmpty()) stateView.hideState()
                val next = page.next
                if (next.isBlank() || next == cursor || !seenCursors.add(next) || pages >= 400) break
                cursor = next
                val nextPage = try {
                    fetchCloudShelfPage(source, table, cursor)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    anyError = e
                    null
                } ?: break
                if (!ownsCloudShelf(owner)) return
                page = nextPage
                if (page.items.isEmpty() && page.next == cursor) break
            }
            if (entries.isEmpty()) {
                if (anyError != null) throw anyError!!
                stateView.showEmpty(getString(when (table) {
                    "history" -> R.string.state_empty_history
                    "likes" -> R.string.state_empty_like
                    "follows" -> R.string.state_empty_follow
                    else -> R.string.state_empty_reservation
                }), if (table == "history") "" else getString(R.string.library_add_hint))
            } else {
                stateView.hideState()
                if (anyError != null) {
                    FpToast.show(
                        requireContext(),
                        getString(R.string.library_partial_load, entries.size, anyError.message ?: getString(R.string.state_error)),
                    )
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!ownsCloudShelf(owner)) return
            val login = e.isFavoriteAuthError() && source.supports(Cap.AUTH)
            stateView.showError(messageText = e.message.orEmpty(),
                actionText = getString(if (login) R.string.action_login else R.string.action_retry)) {
                if (login) Router.openLogin(requireContext()) else loadEntries()
            }
        }
    }

    private fun loadEntries() {
        loadJob?.cancel()
        val source = container.sources.active.value
        if (source == null) {
            clearButton.visibility = View.GONE
            resumeRow.bind(null)
            if (container.sources.status.value !is cn.freeplayer.mini.core.source.SourceStatus.Error) stateView.showLoading()
            return
        }
        val table = tabKeys.getOrNull(selected)?.table ?: return
        val cloudFavoritesSelected = table == "favorites" && source.usesHongguoCloudFavorites()
        val v2Cloud = source.record.isHongguoV2Package() && source.account.loggedIn &&
            table in setOf(
                "favorites", "history", "likes", "follows",
                "reservations", "reservations_offline", "reservations_online",
            )
        val cloud = cloudFavoritesSelected || v2Cloud
        if (cloud) clearShelfRows()
        if (entries.isEmpty()) stateView.showLoading()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val recent = runCatching { container.library.history(200) }.getOrDefault(emptyList())
                .filter { it.sourceId == source.record.id }
            if (!isActive || source !== container.sources.active.value) return@launch
            val lead = recent.resumeCandidate()
            resumeRow.bind(lead)
            val cloudHistory = source.record.isHongguoV2Package() && source.account.loggedIn && table == "history"
            clearButton.visibility = if (table == "history" && recent.isNotEmpty() && !cloudHistory) View.VISIBLE else View.GONE
            if (cloudFavoritesSelected) {
                loadCloudFavorites(source)
                return@launch
            }
            if (v2Cloud) {
                loadCloudShelf(source, table)
                return@launch
            }
            val rows = runCatching {
                when (table) {
                    "history" -> recent.filterNot { it.itemId == lead?.itemId }
                    "favorites" -> container.library.favorites()
                    "likes" -> container.library.likes()
                    "follows" -> container.library.follows()
                    "reservations", "reservations_offline" -> container.library.reservations()
                    else -> emptyList()
                }
            }.getOrDefault(emptyList()).filter { it.sourceId == source.record.id }
            if (!isActive || source !== container.sources.active.value) return@launch
            entries = rows
            submitShelf(rows.map { it.toItem() }, lead)
            if (rows.isEmpty() && (table != "history" || lead == null)) {
                stateView.showEmpty(
                    getString(when {
                        table == "history" -> R.string.state_empty_history
                        table == "favorites" -> R.string.state_empty_favorite
                        table == "likes" -> R.string.state_empty_like
                        table == "follows" -> R.string.state_empty_follow
                        else -> R.string.state_empty_reservation
                    }),
                    if (table == "history") "" else getString(R.string.library_add_hint),
                )
            } else {
                stateView.visibility = View.GONE
            }
            // Local shelf is already visible. Merge the remote shelf in the
            // background and only re-render when a page was returned, so a
            // slow gateway never blocks opening 我的.
            if (source.account.loggedIn && remoteSyncJob?.isActive != true) {
                remoteSyncJob = viewLifecycleOwner.lifecycleScope.launch {
                    val changed = try {
                        syncRemoteLibrary(source)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    if (changed && source === container.sources.active.value && isAdded && view != null) {
                        loadEntries()
                    }
                }
            }
        }
    }

    /**
     * Remote library is a merge source, never a replacement: local entries are
     * kept when a source request fails or when an item only exists on-device.
     * Cached for 60 s per source so tab switching does not hammer the gateway.
     */
    private suspend fun syncRemoteLibrary(source: cn.freeplayer.mini.core.source.SourceAdapter): Boolean {
        if (!source.account.loggedIn) return false
        val sourceId = source.record.id
        val now = System.currentTimeMillis()
        if (sourceId == lastRemoteSyncSource && now - lastRemoteSyncAt < 60_000L) return false
        lastRemoteSyncSource = sourceId
        lastRemoteSyncAt = now
        var changed = false
        if (source.supports(Cap.HISTORY)) {
            remoteOrNull { source.history(limit = 100) }?.let { page ->
                page.items.forEach { item ->
                    val entry = remoteHistoryEntry(sourceId, item)
                    if (container.library.mergeHistory(entry)) changed = true
                }
            }
        }
        if (!source.usesHongguoCloudFavorites() && source.supports(Cap.FAVORITE)) {
            remoteOrNull { source.favorites(limit = 100) }?.let { page ->
                changed = true
                page.items.forEach { container.library.setFavorite(sourceId, it, true) }
            }
        }
        if (source.supports(Cap.LIKE)) {
            remoteOrNull { source.likes(limit = 100) }?.let { page ->
                changed = true
                page.items.forEach { container.library.setLike(sourceId, it, true) }
            }
        }
        if (source.supports(Cap.FOLLOW)) {
            remoteOrNull { source.follows(limit = 100) }?.let { page ->
                changed = true
                page.items.forEach { container.library.setFollow(sourceId, it, true, it.episodeCount) }
            }
        }
        if (source.supports(Cap.RESERVE) || source.supports(Cap.RESERVATION_ALIAS)) {
            remoteOrNull { source.reservations(limit = 100) }?.let { page ->
                changed = true
                page.items.forEach { container.library.setReservation(sourceId, it, true) }
            }
        }
        return changed
    }

    private suspend fun <T> remoteOrNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun remoteHistoryEntry(sourceId: String, item: Item): LibraryEntry {
        val episodeId = item.extraString("episode_id")
            .ifEmpty { item.extraString("last_episode_id") }
            .ifEmpty { item.extraString("vid") }
        val episodeIndex = item.extraInt("episode_index").takeIf { it > 0 }
            ?: item.extraInt("last_episode")
        val positionMs = listOf(
            item.extraLong("position_ms"),
            item.extraLong("progress_ms"),
            item.extraLong("position_sec") * 1000L,
            item.extraLong("progress_sec") * 1000L,
        ).firstOrNull { it > 0 } ?: 0L
        val durationMs = listOf(
            item.extraLong("duration_ms"),
            item.extraLong("duration_sec") * 1000L,
        ).firstOrNull { it > 0 } ?: 0L
        val rawUpdated = listOf(
            item.extraLong("updated_at"),
            item.extraLong("update_time"),
            item.extraLong("read_timestamp_ms"),
        ).firstOrNull { it > 0 }
        val updatedAt = rawUpdated?.let(::normalizeEpochMs)
        return LibraryEntry(
            sourceId = sourceId,
            itemId = item.id,
            title = item.title,
            cover = item.cover,
            episodeId = episodeId,
            episodeIndex = episodeIndex,
            positionMs = positionMs,
            durationMs = durationMs,
            updatedAt = updatedAt ?: 0L,
            episodeCount = item.episodeCount,
        )
    }

    private fun entryFor(item: Item): LibraryEntry? = entries.firstOrNull { it.itemId == item.id }

    private fun subtitleFor(item: Item): String {
        val table = tabKeys.getOrNull(selected)?.table.orEmpty()
        if (isCloudShelfSelected()) {
            val group = cloudFavorites[item.id]
            if (group != null && group.episodes.isNotEmpty()) {
                return if (group.episodes.size == 1) favoriteEpisodeLabel(group.episodes.single())
                else resources.getQuantityString(R.plurals.cloud_favorites_episodes, group.episodes.size, group.episodes.size)
            }
            if (table == "likes") {
                val liked = cloudGroups[item.id].orEmpty()
                if (liked.size > 1) return getString(R.string.library_liked_episodes, liked.size)
                if (liked.size == 1) {
                    val idx = liked[0].extraInt("vid_index")
                    if (idx > 0) return getString(R.string.player_episode_title, idx)
                }
            }
            if (table == "follows") {
                val raw = cloudItems[item.id]
                if (raw != null) {
                    if (raw.extra?.optBoolean("up_to_date") == true) {
                        return getString(R.string.library_follow_up_to_date)
                    }
                    val idx = raw.extraInt("vid_index")
                    if (idx > 0) return getString(R.string.library_follow_progress, idx)
                }
            }
            if (table == "reservations_offline") return getString(R.string.library_reservation_offline)
            if (table == "reservations_online") return getString(R.string.library_reservation_online)
        }
        val entry = entryFor(item) ?: return item.displaySubtitle
        return when (table) {
            "history" -> entry.resumePosition(requireContext())
            "reservations", "reservations_offline" ->
                entry.reserveDate.ifBlank { getString(R.string.profile_reserved) }
            "reservations_online" -> getString(R.string.library_reservation_online)
            else -> item.displaySubtitle
        }
    }

    private fun resumeEntry(entry: LibraryEntry) {
        if (entry.sourceId != container.sources.active.value?.record?.id) return
        if (entry.episodeId.isNotEmpty()) {
            Router.openPlayer(
                requireContext(),
                itemId = entry.itemId,
                episodeId = entry.episodeId,
                episodeIndex = entry.episodeIndex,
                title = entry.title,
                cover = entry.cover,
                sourceId = entry.sourceId,
                positionMs = entry.positionMs,
            )
        } else {
            Router.openDetail(requireContext(), entry.toItem(), entry.sourceId)
        }
    }

    private fun favoriteEpisodeLabel(episode: FavoriteEpisode) = if (episode.index > 0) {
        getString(R.string.player_episode_title, episode.index)
    } else getString(R.string.cloud_favorite_video, episode.vid)

    private fun openCloudFavorite(item: Item) {
        val owner = cloudOwner?.takeIf(::ownsCloudShelf) ?: return
        val group = cloudFavorites[item.id] ?: return
        val episodes = group.episodes
        val source = owner.source
        fun openShow() {
            if (ownsCloudShelf(owner) && source.supports(Cap.DETAIL)) {
                Router.openDetail(requireContext(), group.item, source.record.id)
            }
        }
        if (episodes.isEmpty() || !source.supports(Cap.PLAY)) {
            openShow()
            return
        }
        if (episodes.size == 1 && !group.hasShowFavorite) {
            playCloudFavorite(owner, group.item, episodes.single())
            return
        }
        val show = group.hasShowFavorite && source.supports(Cap.DETAIL)
        val labels = (if (show) listOf(getString(R.string.cloud_favorite_show)) else emptyList()) + episodes.map(::favoriteEpisodeLabel)
        PlayerOptionSheet(requireContext(), Tokens.isTv(requireContext())).choices(item.title, labels, -1) { index ->
            if (show && index == 0) openShow()
            else episodes.getOrNull(index - (if (show) 1 else 0))?.let { playCloudFavorite(owner, group.item, it) }
        }
    }

    private fun playCloudFavorite(owner: CloudOwner, item: Item, episode: FavoriteEpisode) {
        if (!ownsCloudShelf(owner) || cloudAction?.isActive == true) return
        val source = owner.source
        cloudAction = viewLifecycleOwner.lifecycleScope.launch {
            val vid = try { source.favoriteEpisodeVid(item.id, episode) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (!ownsCloudShelf(owner)) return@launch
            if (vid == null) FpToast.show(requireContext(), getString(R.string.episode_context_unavailable))
            else Router.openPlayer(requireContext(), itemId = item.id, episodeId = vid, episodeIndex = episode.index,
                title = item.title, cover = item.cover, sourceId = source.record.id,
                contentType = item.extraString("content_type"))
        }
    }

    private fun confirmCloudRemove(item: Item) {
        val owner = cloudOwner?.takeIf(::ownsCloudShelf) ?: return
        val group = cloudFavorites[item.id] ?: return
        // /favorite documents a show-level write only. Never translate an episode row into a deletion.
        if (!group.hasShowFavorite || group.episodes.isNotEmpty() || cloudAction?.isActive == true) return
        FpDialog.confirm(requireContext(), getString(R.string.library_remove), getString(R.string.cloud_favorite_remove_confirm, item.title),
            getString(R.string.library_remove), danger = true) {
            if (!ownsCloudShelf(owner) || cloudAction?.isActive == true) return@confirm
            cloudAction = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    owner.source.setFavorite(group.item.id, false)
                    if (ownsCloudShelf(owner)) {
                        cloudAction = null
                        loadEntries()
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (ownsCloudShelf(owner)) FpToast.show(requireContext(), e.message ?: getString(R.string.state_error))
                }
            }
        }
    }

    private fun confirmRemove(item: Item, table: String) {
        val source = container.sources.active.value ?: return
        if (source.record.isHongguoV2Package() && source.account.loggedIn && isCloudShelfSelected()) {
            confirmV2CloudRemove(source, item, table)
            return
        }
        if (source.usesHongguoCloudFavorites() && table == "favorites") {
            confirmCloudRemove(item)
            return
        }
        val sourceId = source.record.id
        remoteSyncJob?.cancel()
        FpDialog.confirm(requireContext(), getString(R.string.library_remove), getString(R.string.profile_remove_confirm, item.title), getString(R.string.library_remove), danger = true) {
            viewLifecycleOwner.lifecycleScope.launch {
                val dbTable = if (table.startsWith("reservations")) "reservations" else table
                val existing = entryFor(item)
                container.library.removeFrom(sourceId, item.id, dbTable)
                var failure: Throwable? = null
                if (source === container.sources.active.value && source.account.loggedIn) {
                    try {
                        when (table) {
                            "favorites" -> if (source.supports(Cap.FAVORITE)) source.setFavorite(item.id, false)
                            "likes" -> if (source.supports(Cap.LIKE)) source.setLike(item.id, false)
                            "follows" -> if (source.supports(Cap.FOLLOW)) source.setFollow(item.id, false)
                            "reservations", "reservations_offline", "reservations_online" ->
                                if (source.supports(Cap.RESERVE) || source.supports(Cap.RESERVATION_ALIAS)) {
                                    source.deleteReservations(
                                        listOf(item.id),
                                        online = table == "reservations_online",
                                    )
                                }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = e
                    }
                }
                if (failure != null) {
                    // Keep the local row when the server rejected the removal;
                    // otherwise the next remote sync would silently resurrect it.
                    restoreLocalEntry(sourceId, dbTable, item, existing)
                    FpToast.show(
                        requireContext(),
                        failure?.message ?: getString(R.string.state_error),
                    )
                }
                loadEntries()
            }
        }
    }

    private suspend fun restoreLocalEntry(sourceId: String, dbTable: String, item: Item, existing: LibraryEntry?) {
        when (dbTable) {
            "favorites" -> container.library.setFavorite(sourceId, item, true)
            "likes" -> container.library.setLike(sourceId, item, true)
            "follows" -> container.library.setFollow(sourceId, item, true, existing?.episodeCount ?: item.episodeCount)
            "reservations" -> container.library.setReservation(sourceId, item, true, existing?.reserveDate.orEmpty())
        }
    }

    private fun confirmV2CloudRemove(source: SourceAdapter, item: Item, table: String) {
        if (table == "history") return
        val raw = cloudItems[item.id]
        FpDialog.confirm(requireContext(), getString(R.string.library_remove),
            getString(R.string.profile_remove_confirm, item.title),
            getString(R.string.library_remove), danger = true) {
            val allowed = table in setOf(
                "favorites", "likes", "follows",
                "reservations", "reservations_offline", "reservations_online",
            )
            if (!allowed) return@confirm
            if (cloudAction?.isActive == true) return@confirm
            cloudAction = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    when (table) {
                        "favorites" -> source.setFavorite(item.id, false)
                        "likes" -> {
                            val episodes = cloudGroups[item.id].orEmpty()
                                .ifEmpty { listOfNotNull(raw) }
                            val vids = episodes.map {
                                it.extraString("vid").ifBlank { it.extraString("episode_id") }
                            }.filter { it.isNotBlank() }.distinct()
                            if (vids.isEmpty()) source.setLike(item.id, false, "")
                            else vids.forEach { source.setLike(item.id, false, it) }
                        }
                        "follows" -> source.setFollow(item.id, false)
                        "reservations", "reservations_offline", "reservations_online" -> {
                            val reserveId = raw?.extraString("reserve_id").orEmpty().ifBlank { item.id }
                            val online = table == "reservations_online" ||
                                (raw?.extra?.optBoolean("is_online", false) ?: false)
                            source.deleteReservations(listOf(reserveId), online)
                        }
                    }
                    if (isAdded && view != null) loadEntries()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    FpToast.show(requireContext(), e.message ?: getString(R.string.state_error))
                } finally {
                    cloudAction = null
                }
            }
        }
    }

    private fun clearCurrent() {
        val sourceId = container.sources.active.value?.record?.id ?: return
        FpDialog.confirm(requireContext(), getString(R.string.profile_clear_history), getString(R.string.library_clear_confirm), getString(R.string.action_clear), danger = true) {
            viewLifecycleOwner.lifecycleScope.launch {
                remoteSyncJob?.cancel()
                container.library.clearHistory(sourceId)
                loadEntries()
            }
        }
    }
}
