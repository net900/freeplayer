package cn.freeplayer.mini.feature.person

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.PersonProfile
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpSpacingDecoration
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.AutoGrid
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.core.ui.widget.PosterAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Actor / role home page: profile header plus the paged works grid. */
class PersonActivity : BaseActivity() {
    private lateinit var topBar: PageTopBar
    private lateinit var header: LinearLayout
    private lateinit var headerRow: LinearLayout
    private lateinit var nameView: TextView
    private lateinit var metaView: TextView
    private lateinit var descView: TextView
    private lateinit var stateView: FpStateView
    private lateinit var recycler: RecyclerView
    private lateinit var footer: FpButton
    private lateinit var posterAdapter: PosterAdapter

    private var userId: String = ""
    private var displayName: String = ""
    private var avatarUrl: String = ""
    private var profile: PersonProfile? = null
    private var boundAdapter: SourceAdapter? = null
    private var boundSourceId: String = ""
    private val items = mutableListOf<Item>()
    private var nextCursor: String = ""
    private var endReached: Boolean = false
    private var loading: Boolean = false
    private var loadingMore: Boolean = false
    private var generation: Int = 0
    private var request: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        userId = intent.getStringExtra(Router.EXTRA_ITEM_ID).orEmpty().trim()
        displayName = intent.getStringExtra(Router.EXTRA_TITLE).orEmpty().trim()
        avatarUrl = intent.getStringExtra(Router.EXTRA_COVER).orEmpty().trim()
        setContentView(buildRoot())
        observeSources()
    }

    private fun buildRoot(): View {
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = Ui.column(this)
        topBar = PageTopBar(this, displayName.ifBlank { getString(R.string.person_title) })
        column.addView(topBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        header = Ui.column(this).apply {
            setPadding(dp(if (isTv) 48 else 16), dp(4), dp(if (isTv) 48 else 16), dp(10))
            visibility = View.GONE
        }
        headerRow = Ui.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
        nameView = Ui.text(this, "", if (isTv) 24f else 20f, maxLines = 2, bold = true)
        metaView = Ui.text(this, "", if (isTv) 15f else 13f, Tokens.palette(this).textDim, maxLines = 2)
        descView = Ui.text(this, "", if (isTv) 16f else 14f, Tokens.palette(this).textDim, maxLines = 4)
        val copy = Ui.column(this)
        copy.addView(nameView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        copy.addView(metaView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(4) })
        headerRow.addView(copy, Ui.lp(0, weight = 1f))
        header.addView(headerRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        header.addView(descView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(8) })
        column.addView(header, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val content = FrameLayout(this)
        recycler = RecyclerView(this).apply {
            val gap = if (isTv) 9 else 5
            val edge = dp(if (isTv) 48 else 16)
            setPadding(edge - dp(gap), 0, edge - dp(gap), dp(20))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            AutoGrid.grid(context, this, minCardDp = when { isTv -> 172; isTablet -> 136; else -> 102 })
            addItemDecoration(FpSpacingDecoration(context, gap, 8))
        }
        posterAdapter = PosterAdapter(onClick = ::openDetail)
        recycler.adapter = posterAdapter
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || nextCursor.isBlank()) return
                val manager = rv.layoutManager as? GridLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= posterAdapter.itemCount - manager.spanCount) loadMore()
            }
        })
        content.addView(recycler, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        stateView = FpStateView(this)
        content.addView(stateView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        column.addView(content, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        footer = FpButton(this, getString(R.string.discover_load_more_failed), ButtonStyle.SECONDARY).apply {
            visibility = View.GONE
            minimumHeight = dp(48)
            setOnClickListener { loadMore() }
        }
        column.addView(footer, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(if (isTv) 48 else 16)
            marginEnd = dp(if (isTv) 48 else 16)
            bottomMargin = dp(8)
        })
        root.addView(column, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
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
                combine(container.sources.active, container.sources.status) { adapter, status ->
                    adapter to status
                }.collect { (adapter, status) -> bind(adapter, status) }
            }
        }
    }

    private fun bind(adapter: SourceAdapter?, status: SourceStatus = SourceStatus.Idle) {
        if (adapter != null && adapter === boundAdapter && adapter.record.id == boundSourceId) return
        boundAdapter = adapter
        boundSourceId = adapter?.record?.id.orEmpty()
        posterAdapter.display = adapter?.uiManifest?.display
            ?: cn.freeplayer.mini.core.model.UiDisplay()
        generation++
        request?.cancel()
        items.clear()
        posterAdapter.submitList(emptyList())
        nextCursor = ""
        endReached = false
        loading = false
        loadingMore = false
        footer.visibility = View.GONE
        header.visibility = View.GONE
        profile = null
        topBar.setTitle(displayName.ifBlank { getString(R.string.person_title) })
        topBar.setSource(adapter?.record?.name.orEmpty()) { Router.openSources(this) }
        if (adapter == null) {
            if (status is SourceStatus.Error) {
                val noRecord = container.sources.activeRecord.value == null
                stateView.showError(
                    messageText = status.message,
                    actionText = getString(if (noRecord) R.string.nav_settings else R.string.action_retry),
                ) {
                    if (noRecord) Router.openSettings(this)
                    else lifecycleScope.launch { container.sources.reloadActive() }
                }
            } else {
                stateView.showLoading()
            }
            return
        }
        val canWorks = (userId.isNotBlank() && adapter.supports(Cap.PERSON_WORKS)) ||
            (displayName.isNotBlank() && adapter.supports(Cap.SEARCH))
        if (!canWorks) {
            stateView.showEmpty(
                titleText = displayName.ifBlank { getString(R.string.person_title) },
                messageText = getString(R.string.person_no_works),
            )
            return
        }
        renderHeader()
        stateView.showLoading()
        if (userId.isNotBlank() && adapter.supports(Cap.PERSON)) {
            val gen = generation
            lifecycleScope.launch {
                val loaded = runCatching { adapter.person(userId) }.getOrNull()
                if (gen != generation || adapter !== boundAdapter) return@launch
                if (loaded != null) {
                    profile = loaded
                    if (loaded.name.isNotBlank()) displayName = loaded.name
                    if (loaded.avatar.isNotBlank()) avatarUrl = loaded.avatar
                    renderHeader()
                }
            }
        }
        loadWorks(reset = true)
    }

    private fun renderHeader() {
        val palette = Tokens.palette(this)
        val p = profile
        val name = p?.name?.takeIf { it.isNotBlank() } ?: displayName
        if (name.isNotBlank()) topBar.setTitle(name)
        if (headerRow.childCount > 1) {
            headerRow.removeViewAt(0)
        }
        if (avatarUrl.isNotBlank()) {
            val size = dp(if (isTv) 108 else 72)
            val cover = FpCover(this, 8f).apply { loadCover(avatarUrl) }
            headerRow.addView(cover, 0, Ui.lp(size, (size * 1.25f).toInt()).apply {
                marginEnd = dp(14)
            })
        }
        nameView.text = name
        val meta = ArrayList<String>()
        val tags = (p?.tags.orEmpty() + p?.labels.orEmpty()).filter { it.isNotBlank() }.distinct()
        if (tags.isNotEmpty()) meta.add(tags.joinToString(" · "))
        p?.followers?.takeIf { it > 0 }?.let { meta.add(getString(R.string.person_followers, compact(it))) }
        p?.likes?.takeIf { it > 0 }?.let { meta.add(getString(R.string.person_likes, compact(it))) }
        metaView.text = meta.joinToString("  ·  ")
        metaView.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
        val desc = p?.description.orEmpty().trim()
        descView.text = desc
        descView.visibility = if (desc.isBlank()) View.GONE else View.VISIBLE
        descView.setTextColor(palette.textDim)
        header.visibility = View.VISIBLE
    }

    private fun loadWorks(reset: Boolean) {
        val adapter = boundAdapter ?: return
        if (!reset && (loading || loadingMore || endReached || nextCursor.isBlank())) return
        val gen = generation
        val cursor = if (reset) "" else nextCursor
        if (reset) {
            request?.cancel()
            loading = true
            loadingMore = false
            nextCursor = ""
            endReached = false
            items.clear()
            posterAdapter.submitList(emptyList())
            footer.visibility = View.GONE
        } else {
            loadingMore = true
            footer.visibility = View.GONE
        }
        request = lifecycleScope.launch {
            try {
                val page = if (userId.isNotBlank() && adapter.supports(Cap.PERSON_WORKS)) {
                    adapter.personWorks(userId, cursor, 20)
                } else {
                    adapter.search(displayName, cursor, 20)
                }
                if (gen != generation || adapter !== boundAdapter) return@launch
                val known = items.mapTo(HashSet()) { it.id }
                val added = page.items.filter { it.id.isNotBlank() && it.title.isNotBlank() && known.add(it.id) }
                items.addAll(added)
                nextCursor = page.next.takeUnless { it.isBlank() || it == cursor }.orEmpty()
                if (nextCursor.isBlank() || (!reset && added.isEmpty() && items.isNotEmpty())) {
                    endReached = true
                }
                posterAdapter.submitList(items.toList())
                footer.visibility = View.GONE
                if (items.isEmpty()) {
                    stateView.showEmpty(
                        titleText = displayName.ifBlank { getString(R.string.person_title) },
                        messageText = getString(R.string.person_no_works),
                    )
                } else {
                    stateView.hideState()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != generation || adapter !== boundAdapter) return@launch
                if (reset) {
                    stateView.showError(messageText = errorText(e)) { loadWorks(reset = true) }
                } else {
                    footer.visibility = View.VISIBLE
                    FpToast.show(this@PersonActivity, errorText(e))
                }
            } finally {
                if (gen == generation) {
                    loading = false
                    loadingMore = false
                }
            }
        }
    }

    private fun loadMore() {
        if (loading || loadingMore || endReached || nextCursor.isBlank()) return
        loadWorks(reset = false)
    }

    private fun openDetail(item: Item) {
        val sourceId = boundSourceId.ifEmpty { Router.activeSourceId(this) }
        Router.openDetail(this, item, sourceId)
    }

    private fun errorText(error: Throwable): String = when (error) {
        is SourceException -> when (error.kind) {
            SourceException.Kind.NETWORK -> getString(R.string.state_network)
            SourceException.Kind.TIMEOUT -> getString(R.string.error_timeout)
            else -> error.message
        }
        else -> error.message ?: getString(R.string.error_unknown)
    }

    private fun compact(value: Long): String = when {
        value >= 100_000_000 -> getString(R.string.gallery_count_large, value / 100_000_000.0)
        value >= 10_000 -> getString(R.string.gallery_count_medium, value / 10_000.0)
        else -> value.toString()
    }
}
