package cn.freeplayer.mini.feature.detail

import cn.freeplayer.mini.core.source.isHongguoV2Package
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.descendants
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.CrashLogger
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.EpisodePage
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.ItemStats
import cn.freeplayer.mini.core.model.RelatedWorks
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.normalizeEpochMs
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.hongguoShowFavorite
import cn.freeplayer.mini.core.source.isFavoriteAuthError
import cn.freeplayer.mini.core.source.usesHongguoCloudFavorites
import cn.freeplayer.mini.core.source.isHongguoSource
import cn.freeplayer.mini.core.source.otherWorks
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpChipRow
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpSpacingDecoration
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.source.followedAcrossPages
import cn.freeplayer.mini.core.source.likedAcrossPages
import cn.freeplayer.mini.core.source.reservedAcrossPages
import cn.freeplayer.mini.feature.comment.CommentsSheet
import cn.freeplayer.mini.feature.download.MobileDownloadNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import org.json.JSONObject

/** Playable episodes only: drop blank ids and duplicate ids in wire order. */
internal fun validEpisodeList(episodes: List<Episode>): MutableList<Episode> =
    episodes.filter { it.id.isNotBlank() }.distinctBy { it.id }.toMutableList()

/** Reject blank/repeated/cyclic episode cursors while allowing pages with new cursors. */
internal fun advanceEpisodeCursor(current: String, next: String, visited: MutableSet<String>): String {
    val cursor = next.trim()
    if (cursor.isEmpty() || cursor == current) return ""
    return if (visited.add(cursor)) cursor else ""
}

private data class DetailSeasonTab(
    val id: String,
    val label: String,
    val current: Boolean,
    val upcoming: Boolean,
    val statusText: String,
    val episodeCount: Int,
)

/**
 * Series detail with capability-gated actions. Social writes are optimistic,
 * persisted locally and rolled back on failure; login is requested only when
 * the source declares it as required (or returns unauthorized).
 */
class DetailActivity : BaseActivity() {

    private val ink by lazy { DetailInk(this) }
    private val sourceId: String get() = intent.getStringExtra(Router.EXTRA_SOURCE_ID).orEmpty()
    private var activeItemId: String? = null
    private val itemId: String
        get() = activeItemId ?: intent.getStringExtra(Router.EXTRA_ITEM_ID).orEmpty()
    private var item: Item? = null
    private var source: SourceAdapter? = null
    private var stats: ItemStats? = null
    private var history: LibraryEntry? = null
    private var episodeProgress: Map<String, cn.freeplayer.mini.core.storage.EpisodeProgress> = emptyMap()
    private var episodes = mutableListOf<Episode>()
    private var nextCursor = ""
    private val visitedEpisodeCursors = HashSet<String>()
    private var episodesFailed = false
    private var sortedDesc = false
    private var liked = false
    private var favorited = false
    private var followed = false
    private var reserved = false
    private var likeCount = 0L
    private var favoriteCount = 0L
    private var commentCount = 0L
    private var commentCountAuthoritative = false
    private var progressRefreshJob: Job? = null
    private var descriptionExpanded = false
    private var loaded = false
    private var pendingLoginAction: (() -> Unit)? = null
    private val loginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val action = pendingLoginAction
            pendingLoginAction = null
            action?.invoke()
        }
    }

    /** Feed/list data handed over by Router; keeps vid when /detail rejects an id. */
    private val initialItem: Item? by lazy {
        intent.getStringExtra(Router.EXTRA_ITEM_JSON)
            ?.let { raw -> runCatching { Item.from(JSONObject(raw)) }.getOrNull() }
    }

    private lateinit var stateView: FpStateView
    private lateinit var scroll: ScrollView
    private lateinit var spread: TitleSpread
    private lateinit var descView: TextView
    private lateinit var expandButton: TextView
    private var favoriteButton: DetailAction? = null
    private var cloudFavoriteRead: Job? = null
    private var cloudFavoriteWrite: Job? = null
    private var cloudFavoriteOwner: Pair<Int, String>? = null
    private var downloadButton: DetailAction? = null
    private lateinit var toolbarTitle: TextView
    private lateinit var synopsis: LinearLayout
    private lateinit var episodeSlot: LinearLayout
    private lateinit var episodeSection: LinearLayout
    private lateinit var episodeCount: TextView
    private lateinit var socialRow: DetailActionGrid
    private lateinit var episodeSort: TextView
    private lateinit var episodePages: EpisodePages
    private lateinit var episodeMore: FpButton
    private lateinit var episodeError: TextView
    private lateinit var extraSections: LinearLayout
    private var seasonSlot: LinearLayout? = null
    private var detailSeasons: List<DetailSeasonTab> = emptyList()
    private var novelSection: View? = null
    private var metaSection: View? = null
    private var extraRelatedSection: View? = null
    private var peopleSection: View? = null
    private var detailJob: Job? = null
    private var moreEpisodesJob: Job? = null
    private var cloudSocialJob: Job? = null
    private var commentCountJob: Job? = null
    private var cloudHistoryJob: Job? = null
    private var likeEdits = 0
    private var favoriteEdits = 0
    private var followEdits = 0
    private var reserveEdits = 0
    private var likePending = false
    private var favoritePending = false
    private var followPending = false
    private var reservePending = false
    private var socialVersion = 0
    private var socialOwner: Pair<Int, String>? = null
    private var reviewEpisodeId = ""
    private var episodesLoading = false
    private var relatedErrorView: View? = null
    private var reviewAction: DetailAction? = null
    private var likeAction: DetailAction? = null
    private var followAction: DetailAction? = null
    private var reserveAction: DetailAction? = null

    /**
     * Never let a malformed source/detail payload kill the activity: surface
     * the real message, keep the page, and persist the stack for sharing from
     * About on a phone that is not connected to adb.
     */
    private val loadGuard = CoroutineExceptionHandler { _, error ->
        android.util.Log.e("FPDetail", "detail load/render failed", error)
        CrashLogger.record(this, error)
        if (::stateView.isInitialized) {
            scroll.visibility = View.GONE
            stateView.showError(
                messageText = error.message ?: getString(R.string.state_error),
                actionText = getString(R.string.action_retry),
            ) { load() }
            stateView.setSecondaryAction(getString(R.string.action_back)) { finish() }
        }
    }

    override fun applyBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = ink.light
        controller.isAppearanceLightNavigationBars = ink.light
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = layoutInflater.inflate(R.layout.activity_detail_programme, null).apply {
            setBackgroundColor(ink.canvas)
        }
        lifecycleScope.launch {
            combine(container.sources.account, container.sources.loginEpoch) { _, _ -> Unit }.collect {
                source?.takeIf { loaded }?.let { adapter ->
                    if (cloudFavoriteOwner != cloudFavoriteAccount(adapter) || !adapter.account.loggedIn) renderFavorite()
                    refreshCloudFavorite(adapter)
                    val current = item
                    if (adapter.record.isHongguoV2Package()) {
                        val owner = cloudFavoriteAccount(adapter)
                        val ownerChanged = socialOwner != owner
                        if (ownerChanged) {
                            socialOwner = owner
                            socialVersion++
                            likePending = false
                            favoritePending = false
                            followPending = false
                            reservePending = false
                            likeEdits = 0
                            followEdits = 0
                            reserveEdits = 0
                            if (!adapter.account.loggedIn) {
                                liked = false
                                followed = false
                                reserved = false
                                likeAction?.setActive(false)
                                followAction?.setActive(false)
                                reserveAction?.setActive(false)
                            }
                        }
                        cloudSocialJob?.cancel()
                        cloudHistoryJob?.cancel()
                        if (adapter.account.loggedIn && current != null) {
                            cloudSocialJob = lifecycleScope.launch { loadCloudSocial(adapter, current) }
                            if (adapter.supports(Cap.HISTORY)) {
                                cloudHistoryJob = lifecycleScope.launch { loadCloudHistory(adapter, current.id) }
                            }
                        }
                    }
                }
            }
        }
        val toolbar = root.findViewById<LinearLayout>(R.id.detail_toolbar)
        bindTopBar(toolbar)
        scroll = root.findViewById(R.id.detail_scroll)
        val content = root.findViewById<LinearLayout>(R.id.detail_programme)
        spread = TitleSpread(this, isTv) { playPrimary() }
        val titleSlot = root.findViewById<FrameLayout>(R.id.detail_title_slot)
        titleSlot.addView(spread, Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT))
        bindDescription(root.findViewById(R.id.detail_synopsis_slot))
        root.findViewById<FrameLayout>(R.id.detail_actions_slot).addView(buildSocialPanel(), Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT))
        episodeSlot = root.findViewById(R.id.detail_episode_slot)
        episodeSlot.visibility = View.GONE
        seasonSlot = Ui.column(this).apply { visibility = View.GONE }
        episodeSlot.addView(seasonSlot, 0)
        // Wide windows can keep the side-by-side title/programme opening; all
        // other sizes use reading order: hero -> actions -> episodes -> synopsis.
        val splitOpening = resources.configuration.screenWidthDp >=
            (1000f * resources.configuration.fontScale.coerceAtLeast(1f))
        if (splitOpening) {
            // Keep the shared resource intact; recompose just the opening on this screen.
            content.removeView(titleSlot)
            content.removeView(episodeSlot)
            content.addView(ProgrammeOpening(this, isTv, titleSlot, episodeSlot), 0, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            episodeSlot.setPaddingRelative(dp(hpad()), 0, dp(hpad()), 0)
        }
        extraSections = root.findViewById(R.id.detail_shelf_slot)
        stateView = FpStateView(this).apply {
            descendants.forEach { view ->
                when (view) {
                    is android.widget.ProgressBar -> view.indeterminateTintList = android.content.res.ColorStateList.valueOf(ink.sand)
                    is FpButton -> ink.focus(view)
                    is TextView -> view.setTextColor(ink.text)
                }
            }
        }
        val body = root.findViewById<FrameLayout>(R.id.detail_body)
        body.addView(stateView, Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            toolbarTitle.alpha = ((y - titleSlot.top - spread.title.top).toFloat() / spread.title.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets)
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            root.setPadding(bars.left, 0, bars.right, 0)
            body.setPadding(0, if (isTv) bars.top + dp(26) else 0, 0, bars.bottom)
            content.setPadding(0, 0, 0, dp(48) + bars.bottom)
            val pad = dp((hpad() - 12).coerceAtLeast(4))
            toolbar.setPaddingRelative(pad, bars.top, pad, dp(4))
            insets
        }
        setContentView(root)
        supportFragmentManager.setFragmentResultListener(CommentsSheet.RESULT_TOTAL, this) { _, bundle ->
            if (bundle.getString(CommentsSheet.RESULT_ITEM_ID) != itemId) return@setFragmentResultListener
            val expectedKind = if (source?.isHongguoSource == true) "review" else "comment"
            if (bundle.getString(CommentsSheet.RESULT_KIND) != expectedKind) return@setFragmentResultListener
            val total = bundle.getLong(CommentsSheet.RESULT_COUNT, -1L)
            if (total >= 0L) {
                commentCount = total
                commentCountAuthoritative = true
                reviewAction?.setCount(total)
            }
        }
        root.requestApplyInsets()
        load()
    }

    private fun heroIcon(icon: String, description: Int, action: () -> Unit) =
        FpIconButton(this, icon, if (isTv) 60 else 48).apply {
            setTint(ink.text)
            ink.focus(this)
            contentDescription = getString(description)
            if (Build.VERSION.SDK_INT >= 26) tooltipText = contentDescription
            setOnClickListener { action() }
        }

    private fun bindTopBar(bar: LinearLayout) {
        bar.setBackgroundColor(Color.TRANSPARENT)
        if (isTv) bar.visibility = View.GONE
        else bar.addView(heroIcon(FpIcons.arrow_back, R.string.action_back) { finish() })
        toolbarTitle = Ui.display(this, "", if (isTv) 21f else 17f, ink.text, maxLines = 1).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bar.addView(toolbarTitle, Ui.lp(0, weight = 1f).apply {
            marginStart = dp(10)
            marginEnd = marginStart
        })
    }

    private fun hpad(): Int = programmeInsetDp(isTv, resources.configuration.screenWidthDp >= 600)

    private fun buildSocialPanel(): View {
        val wrapper = FrameLayout(this).apply {
            setPaddingRelative(dp(hpad()), if (isTv) dp(6) else dp(10), dp(hpad()), dp(4))
        }
        socialRow = DetailActionGrid(this).apply {
            if (isTv) {
                background = Ui.rounded(this@DetailActivity, ink.surface, 16f).apply {
                    setStroke(dp(1), ink.line)
                }
                setPaddingRelative(dp(4), dp(4), dp(4), dp(4))
            }
        }
        wrapper.addView(socialRow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        return wrapper
    }

    private fun addAction(action: DetailAction, at: Int = -1) {
        socialRow.addAction(action, if (at < 0) socialRow.actionCount else at)
    }

    private fun sectionHeader(text: CharSequence): View {
        val row = Ui.row(this)
        val bar = View(this).apply {
            background = Ui.rounded(this@DetailActivity, ink.sand, 2f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(bar, Ui.lp(dp(3), dp(if (isTv) 20 else 15)).apply { marginEnd = dp(if (isTv) 10 else 8) })
        row.addView(Ui.display(this, text, if (isTv) 25f else 16.5f, ink.text).apply {
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })
        return row
    }

    private fun sectionTitle(text: Int): View = sectionHeader(getString(text))

    private fun sectionTitleText(text: String): View = sectionHeader(text)

    private fun bindDescription(column: LinearLayout) {
        synopsis = column
        synopsis.setPaddingRelative(dp(hpad()), dp(if (isTv) 24 else 22), dp(hpad()), dp(if (isTv) 28 else 20))
        val heading = Ui.row(this)
        heading.addView(sectionTitle(R.string.detail_synopsis_heading), Ui.lp(0, weight = 1f))
        synopsis.addView(heading, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { bottomMargin = dp(10) })
        descView = Ui.text(this, "", if (isTv) 19f else 14.5f, ink.quiet, maxLines = 3)
        descView.maxWidth = dp(if (isTv) 760 else 624)
        descView.setLineSpacing(Ui.dp(this, 4).toFloat(), 1.3f)
        synopsis.addView(descView, Ui.lp())
        expandButton = Ui.text(this, getString(R.string.detail_expand), if (isTv) 16f else 13.5f, ink.sand, bold = true).apply {
            minimumHeight = dp(if (isTv) 54 else 48)
            minimumWidth = dp(48)
            gravity = Gravity.CENTER
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
            isFocusable = true
            visibility = View.GONE
            ink.focus(this, radiusDp = 10)
            setOnClickListener {
                descriptionExpanded = !descriptionExpanded
                Ui.reveal(descView, 4)
                descView.maxLines = if (descriptionExpanded) Int.MAX_VALUE else 3
                descView.ellipsize = if (descriptionExpanded) null else android.text.TextUtils.TruncateAt.END
                setText(if (descriptionExpanded) R.string.detail_collapse else R.string.detail_expand)
                if (descriptionExpanded) {
                    synopsis.post {
                        val target = (synopsis.top - dp(12)).coerceAtLeast(0)
                        scroll.smoothScrollTo(0, target)
                    }
                }
            }
        }
        descView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val layout = descView.layout ?: return@addOnLayoutChangeListener
            val clipped = layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) != 0
            expandButton.visibility = if (descriptionExpanded || clipped) View.VISIBLE else View.GONE
        }
        heading.addView(expandButton)
    }

    private fun buildEpisodes(): View {
        val column = Ui.column(this)
        episodeSection = column
        column.setPaddingRelative(0, dp(6), 0, dp(6))
        val headerRow = Ui.row(this).apply { clipChildren = false }
        val heading = Ui.row(this)
        heading.addView(sectionTitle(R.string.detail_episodes))
        episodeCount = Ui.text(this, "", if (isTv) 15f else 13f, ink.quiet)
        heading.addView(episodeCount, Ui.lp(0, weight = 1f).apply { marginStart = dp(10) })
        headerRow.addView(heading, Ui.lp(0, weight = 1f).apply { topMargin = dp(10); bottomMargin = dp(10) })
        episodeSort = Ui.text(this, getString(R.string.prism_reverse), if (isTv) 16f else 13f, ink.sand)
        episodeSort.maxWidth = dp((resources.configuration.screenWidthDp / 3).coerceIn(80, 200))
        episodeSort.minimumHeight = dp(if (isTv) 54 else 48)
        episodeSort.gravity = Gravity.CENTER
        episodeSort.setPadding(dp(12), 0, dp(12), 0)
        episodeSort.isFocusable = true
        episodeSort.minimumWidth = dp(48)
        ink.focus(episodeSort)
        episodeSort.setOnClickListener {
            sortedDesc = !sortedDesc
            episodeSort.setText(if (sortedDesc) R.string.prism_forward else R.string.prism_reverse)
            renderEpisodes()
        }
        headerRow.addView(episodeSort, Ui.lp())
        column.addView(headerRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        episodePages = EpisodePages(this, isTv) { openEpisode(it) }
        column.addView(episodePages, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        episodeError = Ui.text(this, getString(R.string.state_error), if (isTv) 17f else 14f, ink.quiet).apply {
            visibility = View.GONE
        }
        column.addView(episodeError, Ui.lp())
        episodeMore = FpButton(this, getString(R.string.prism_more_episodes), ButtonStyle.SECONDARY)
        episodeMore.descendants.filterIsInstance<TextView>().forEach { it.setTextColor(ink.sand) }
        ink.focus(episodeMore)
        episodeMore.visibility = View.GONE
        episodeMore.setOnClickListener { loadMoreEpisodes() }
        column.addView(episodeMore, Ui.lp(gravity = Gravity.START).apply { topMargin = dp(8) })
        return column
    }

    private fun shelfSlot(): LinearLayout = Ui.column(this).apply {
        setPadding(dp(hpad()), dp(if (isTv) 24 else 22), dp(hpad()), 0)
        visibility = View.GONE
        extraSections.addView(this, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Wide landscape cards need more width than portrait posters to stay readable on a phone. */
    private fun shelfCardWidth(adapter: SourceAdapter, large: Boolean = false): Int {
        val landscape = adapter.uiManifest.display.landscape()
        return when {
            isTv && landscape -> if (large) 220 else 190
            isTv -> if (large) 156 else 132
            landscape -> if (large) 164 else 148
            large -> 118
            else -> 104
        }
    }

    private fun showShelf(column: LinearLayout, title: Int, items: List<Item>, cardWidth: Int, adapter: SourceAdapter) {
        showShelfTitle(column, sectionTitle(title), items, cardWidth, adapter)
    }

    private fun showShelfTitle(column: LinearLayout, titleView: View, items: List<Item>, cardWidth: Int, adapter: SourceAdapter) {
        val open: ((Item) -> Unit)? = if (adapter.supports(Cap.DETAIL)) ({
            if (isCurrentDetail(adapter)) Router.openDetail(this, it, adapter.record.id)
        }) else null
        val shelf = DetailShelf(
            cardWidth,
            isTv,
            open,
            landscape = adapter.uiManifest.display.landscape(),
            showDuration = adapter.uiManifest.display.showDuration,
            previewEnabled = adapter.uiManifest.display.hoverPreview,
            display = adapter.uiManifest.display,
        )
        column.removeAllViews()
        column.visibility = View.VISIBLE
        column.addView(titleView, Ui.lp().apply { bottomMargin = dp(10) })
        val recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DetailActivity, LinearLayoutManager.HORIZONTAL, false)
            isFocusable = false
            isNestedScrollingEnabled = false
            clipToPadding = false
            addItemDecoration(FpSpacingDecoration(this@DetailActivity, 4, 4))
            this.adapter = shelf
        }
        column.addView(recycler, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        shelf.submitList(items)
    }

    private fun isCurrentDetail(adapter: SourceAdapter) = !isFinishing && source === adapter &&
        container.sources.active.value === adapter

    private suspend fun loadRelatedWorks(adapter: SourceAdapter, detail: Item) {
        val placeholder = if (isCurrentDetail(adapter)) {
            DetailShelfSkeleton(
                this, isTv, hpad(),
                landscape = adapter.uiManifest.display.landscape(),
                cardWidthDp = shelfCardWidth(adapter),
            ).also {
                extraSections.addView(it, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            }
        } else null
        val works = (try {
            try {
                adapter.relatedWorks(detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                placeholder?.let { if (it.parent === extraSections) extraSections.removeView(it) }
                if (isCurrentDetail(adapter) && !(e is SourceException && e.kind == SourceException.Kind.UNSUPPORTED)) {
                    relatedErrorView?.let { if (it.parent === extraSections) extraSections.removeView(it) }
                    val slot = shelfSlot()
                    relatedErrorView = slot
                    slot.visibility = View.VISIBLE
                    slot.addView(sectionTitle(R.string.detail_related))
                    slot.addView(FpButton(this, getString(R.string.action_retry), ButtonStyle.SECONDARY).apply {
                        setOnClickListener {
                            setLoading(true)
                            lifecycleScope.launch { loadRelatedWorks(adapter, detail) }
                        }
                    })
                }
                null
            }
        } finally {
            placeholder?.let { if (it.parent === extraSections) extraSections.removeView(it) }
        }) ?: return
        relatedErrorView?.let { if (it.parent === extraSections) extraSections.removeView(it) }
        relatedErrorView = null
        if (!isCurrentDetail(adapter)) return
        detailSeasons = buildDetailSeasons(works, itemId)
        renderSeasonTabs()
        val shown = hashSetOf(itemId)
        val seasons = works.adaptations
            .filter { it.kind == "season" && !it.current && it.item.id.isNotBlank() && shown.add(it.item.id) }
            .map { it.item }.distinctBy { it.id }
        val adaptations = works.adaptations
            .filter { it.kind != "season" && !it.current && it.item.id.isNotBlank() && shown.add(it.item.id) }
            .map { it.item }.distinctBy { it.id }
        val comics = works.comics.filter { it.id.isNotBlank() && shown.add(it.id) }.distinctBy { it.id }
        val recommends = works.recommends.filter { it.id.isNotBlank() && shown.add(it.id) }.distinctBy { it.id }
        if (seasons.isNotEmpty()) {
            val slot = shelfSlot()
            showShelf(slot, R.string.detail_seasons, seasons, shelfCardWidth(adapter, large = true), adapter)
        }
        if (adaptations.isNotEmpty()) {
            val slot = shelfSlot()
            showShelf(
                slot,
                if (works.novel != null) R.string.detail_adaptations else R.string.detail_works,
                adaptations,
                shelfCardWidth(adapter, large = true),
                adapter,
            )
        }
        if (comics.isNotEmpty()) {
            val slot = shelfSlot()
            showShelf(slot, R.string.detail_comic_recs, comics, shelfCardWidth(adapter), adapter)
        }
        if (recommends.isNotEmpty()) {
            val slot = shelfSlot()
            showShelf(slot, R.string.detail_related, recommends, shelfCardWidth(adapter), adapter)
        }
    }

    private fun buildDetailSeasons(works: RelatedWorks, currentId: String): List<DetailSeasonTab> {
        val rows = works.adaptations
            .filter { it.kind == "season" && it.item.id.isNotBlank() }
            .distinctBy { it.item.id }
            .sortedBy { ad ->
                val idx = ad.item.extraInt("season_index")
                if (idx > 0) idx else Int.MAX_VALUE
            }
        val out = ArrayList<DetailSeasonTab>(rows.size)
        rows.forEachIndexed { index, ad ->
            val item = ad.item
            val label = ad.label.trim().ifBlank {
                val idx = item.extraInt("season_index")
                if (idx > 0) "第${idx}季" else item.title.ifBlank { "第${index + 1}季" }
            }
            val status = item.extraString("status_text").trim().ifEmpty {
                item.badges.firstOrNull {
                    it.contains("上线") || it.contains("完结") || it.contains("更新")
                }.orEmpty()
            }
            val release = item.extraString("release_status").lowercase()
            val upcoming = item.extraBool("upcoming") || release == "upcoming" ||
                status.contains("未上线") || status.contains("待上线")
            out.add(
                DetailSeasonTab(
                    id = item.id,
                    label = label,
                    current = ad.current || item.id == currentId,
                    upcoming = upcoming,
                    statusText = status,
                    episodeCount = item.episodeCount,
                ),
            )
        }
        return out
    }

    private fun renderSeasonTabs() {
        val slot = seasonSlot ?: return
        val tabs = detailSeasons
        if (tabs.size <= 1) {
            slot.visibility = View.GONE
            slot.removeAllViews()
            return
        }
        val focused = slot.findFocus()?.let { it as? TextView }?.text?.toString()
        slot.removeAllViews()
        slot.visibility = View.VISIBLE
        episodeSlot.visibility = View.VISIBLE
        val heading = Ui.row(this)
        heading.addView(sectionHeader(getString(R.string.detail_series_seasons)), Ui.lp(0, weight = 1f))
        slot.addView(heading, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
            topMargin = dp(if (isTv) 12 else 10)
            bottomMargin = dp(4)
        })
        val chips = FpChipRow(this)
        val labels = tabs.map { tab ->
            buildString {
                append(tab.label)
                if (tab.upcoming) {
                    append(" · ")
                    append(tab.statusText.trim().ifEmpty { "待上线" })
                } else if (tab.episodeCount > 0) {
                    append(" · ")
                    append(tab.episodeCount)
                    append("集")
                }
            }
        }
        val selected = tabs.indexOfFirst { it.id == itemId }.let { hit ->
            if (hit >= 0) hit else tabs.indexOfFirst { it.current }.coerceAtLeast(0)
        }
        chips.setChips(labels, selected) { index ->
            val tab = detailSeasons.getOrNull(index) ?: return@setChips
            switchSeason(tab)
        }
        slot.addView(chips, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply {
            bottomMargin = dp(8)
        })
        if (!focused.isNullOrEmpty()) {
            chips.post {
                val match = chips.descendants.filterIsInstance<TextView>()
                    .firstOrNull { it.text?.toString() == focused }
                if (match != null && !match.isFocused) {
                    if (!match.requestFocus()) chips.post { match.requestFocus() }
                }
            }
        }
    }

    private fun switchSeason(tab: DetailSeasonTab) {
        if (tab.id == itemId) return
        activeItemId = tab.id
        detailSeasons = detailSeasons.map {
            it.copy(current = it.id == tab.id)
        }
        renderSeasonTabs()
        moreEpisodesJob?.cancel()
        cloudHistoryJob?.cancel()
        load()
    }

    private suspend fun loadShelf(
        slot: LinearLayout,
        title: Int,
        width: Int,
        adapter: SourceAdapter,
        fetch: suspend () -> ItemPage,
    ) {
        fun ownsShelf() = slot.parent === extraSections && isCurrentDetail(adapter)
        if (!ownsShelf()) return
        val items = try {
            fetch().otherWorks(itemId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!ownsShelf()) return
            if (e is SourceException && (e.kind == SourceException.Kind.UNSUPPORTED || e.code in listOf(404, 40400, 501, 50100))) {
                slot.visibility = View.GONE
                return
            }
            slot.removeAllViews()
            slot.visibility = View.VISIBLE
            slot.addView(sectionTitle(title))
            slot.addView(FpButton(this, getString(R.string.action_retry), ButtonStyle.SECONDARY).apply {
                setOnClickListener {
                    setLoading(true)
                    lifecycleScope.launch { loadShelf(slot, title, width, adapter, fetch) }
                }
            })
            return
        }
        if (!ownsShelf()) return
        if (items.isEmpty()) slot.visibility = View.GONE else showShelf(slot, title, items, width, adapter)
    }

    private fun renderMetaFields(item: Item) {
        metaSection?.let { extraSections.removeView(it) }
        metaSection = null
        val rows = item.extra?.optJSONArray("meta_fields") ?: return
        if (rows.length() == 0) return
        val panel = Ui.column(this).apply {
            background = Ui.rounded(this@DetailActivity, ink.surface, 14f).apply {
                setStroke(dp(1), Ui.withAlpha(ink.line, 96))
            }
            setPaddingRelative(dp(if (isTv) 18 else 14), dp(4), dp(if (isTv) 18 else 14), dp(4))
        }
        var addedRows = 0
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val label = row.optString("label").trim()
            val values = row.optJSONArray("values") ?: continue
            if (label.isEmpty()) continue
            val builder = SpannableStringBuilder()
            val tvValues = ArrayList<Pair<String, JSONObject?>>()
            var added = false
            for (vi in 0 until values.length()) {
                val value = values.optJSONObject(vi) ?: continue
                val text = value.optString("text").trim()
                if (text.isEmpty()) continue
                if (added) builder.append("   ")
                val start = builder.length
                builder.append(text)
                val target = value.optJSONObject("target")
                tvValues.add(text to target)
                if (target != null) {
                    builder.setSpan(
                        object : ClickableSpan() {
                            override fun onClick(widget: View) {
                                Router.openTarget(this@DetailActivity, target)
                            }

                            override fun updateDrawState(ds: TextPaint) {
                                ds.color = ink.sand
                                ds.isUnderlineText = false
                            }
                        },
                        start,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                added = true
            }
            if (!added) continue
            if (addedRows > 0) {
                panel.addView(
                    View(this).apply { setBackgroundColor(Ui.withAlpha(ink.line, 86)) },
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)),
                )
            }
            val metaRow = Ui.row(this).apply {
                gravity = Gravity.TOP
                setPaddingRelative(0, dp(if (isTv) 11 else 10), 0, dp(if (isTv) 11 else 10))
            }
            metaRow.addView(
                Ui.text(this, label, if (isTv) 15f else 12.5f, ink.quiet, maxLines = 2).apply {
                    setLineSpacing(dp(2).toFloat(), 1.12f)
                    setPadding(0, dp(1), 0, 0)
                },
                Ui.lp(dp(if (isTv) 104 else 66), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(if (isTv) 16 else 10)
                },
            )
            if (isTv && tvValues.any { it.second != null }) {
                val valueColumn = Ui.column(this)
                for ((text, target) in tvValues) {
                    val item = if (target != null) {
                        Ui.text(this, text, 17f, ink.text, bold = true).apply {
                            isFocusable = true
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = dp(44)
                            setPaddingRelative(dp(12), 0, dp(12), 0)
                            ink.focus(this, surfaceAtRest = true, radiusDp = 10)
                            setOnClickListener { Router.openTarget(this@DetailActivity, target) }
                        }
                    } else {
                        Ui.text(this, text, 17f, ink.text).apply {
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = dp(44)
                            setPaddingRelative(dp(4), 0, dp(4), 0)
                        }
                    }
                    valueColumn.addView(item, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(2)
                    })
                }
                metaRow.addView(valueColumn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            } else {
                metaRow.addView(
                    Ui.text(this, "", if (isTv) 17f else 14f, ink.text).apply {
                        text = builder
                        movementMethod = LinkMovementMethod.getInstance()
                        highlightColor = Color.TRANSPARENT
                        setLineSpacing(dp(2).toFloat(), 1.18f)
                    },
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            panel.addView(metaRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addedRows++
        }
        if (addedRows == 0) return
        val column = Ui.column(this)
        column.setPaddingRelative(dp(hpad()), dp(if (isTv) 24 else 22), dp(hpad()), 0)
        column.addView(sectionTitleText("详细信息"), Ui.lp().apply { bottomMargin = dp(10) })
        column.addView(panel, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        extraSections.addView(column, 0, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        metaSection = column
    }

    private fun renderExtraRelated(item: Item, adapter: SourceAdapter) {
        extraRelatedSection?.let { extraSections.removeView(it) }
        extraRelatedSection = null
        val groups = ArrayList<Pair<String, List<Item>>>()
        val rawGroups = item.extra?.optJSONArray("related_groups")
        if (rawGroups != null) {
            for (gi in 0 until rawGroups.length()) {
                val group = rawGroups.optJSONObject(gi) ?: continue
                val array = group.optJSONArray("items") ?: continue
                val entries = (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { Item.from(it) }
                }.filter { it.id.isNotBlank() && it.id != item.id }.distinctBy { it.id }
                if (entries.isNotEmpty()) {
                    groups.add(group.optString("title").ifBlank { getString(R.string.detail_related) } to entries)
                }
            }
        }
        if (groups.isEmpty()) {
            val array = item.extra?.optJSONArray("related") ?: return
            val entries = (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { Item.from(it) }
            }.filter { it.id.isNotBlank() && it.id != item.id }.distinctBy { it.id }
            if (entries.isNotEmpty()) groups.add(getString(R.string.detail_related) to entries)
        }
        if (groups.isEmpty()) return
        val wrapper = Ui.column(this)
        for ((title, entries) in groups) {
            val column = Ui.column(this).apply {
                setPadding(dp(hpad()), dp(if (isTv) 24 else 22), dp(hpad()), 0)
            }
            wrapper.addView(column, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            showShelfTitle(column, sectionTitleText(title), entries, shelfCardWidth(adapter, large = true), adapter)
        }
        extraSections.addView(wrapper, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        extraRelatedSection = wrapper
    }

    private fun renderPeople(item: Item) {
        peopleSection?.let { extraSections.removeView(it) }
        peopleSection = null
        val extra = item.extra ?: return
        fun names(key: String): List<String> {
            val array = extra.optJSONArray(key) ?: return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                array.optString(index).trim().takeIf { it.isNotEmpty() }
            }.distinct()
        }
        // The dossier table already lists performers as clickable metadata; do
        // not repeat the same names in a second credit row above it.
        val metaNames = HashSet<String>()
        item.extra?.optJSONArray("meta_fields")?.let { rows ->
            for (ri in 0 until rows.length()) {
                val row = rows.optJSONObject(ri) ?: continue
                val values = row.optJSONArray("values") ?: continue
                for (vi in 0 until values.length()) {
                    values.optJSONObject(vi)?.optString("text")?.trim()
                        ?.takeIf { it.isNotEmpty() }?.let(metaNames::add)
                }
            }
        }
        val actors = names("actors").filter { it !in metaNames }
        val roles = names("roles")
        if (actors.isEmpty() && roles.isEmpty()) return
        val column = Ui.column(this)
        column.setPaddingRelative(dp(hpad()), dp(if (isTv) 24 else 22), dp(hpad()), 0)
        fun addRow(title: Int, values: List<String>) {
            if (values.isEmpty()) return
            val credits = Ui.row(this).apply { gravity = Gravity.TOP }
            credits.addView(Ui.text(this, getString(title), if (isTv) 15f else 12.5f, ink.quiet, maxLines = 2).apply {
                setPadding(0, dp(13), 0, 0)
            }, Ui.lp(dp(if (isTv) 104 else 66), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(if (isTv) 16 else 10)
            })
            val scroll = HorizontalScrollView(this).apply {
                isFocusable = false
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
            }
            val row = Ui.row(this)
            for (name in values) {
                val chip = Ui.text(this, name, if (isTv) 18f else 14f, ink.text, bold = true).apply {
                    minimumHeight = dp(if (isTv) 54 else 48)
                    minimumWidth = dp(48)
                    gravity = Gravity.CENTER
                    setPaddingRelative(dp(if (isTv) 12 else 10), 0, dp(if (isTv) 12 else 10), 0)
                    isFocusable = true
                    ink.focus(this, surfaceAtRest = true, radiusDp = 12)
                    setOnClickListener { Router.openPerson(this@DetailActivity, "", name, "") }
                }
                row.addView(chip, Ui.lp().apply { marginEnd = dp(8) })
            }
            scroll.addView(row, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            credits.addView(scroll, Ui.lp(0, weight = 1f))
            column.addView(credits, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { bottomMargin = dp(6) })
        }
        addRow(R.string.detail_actors, actors)
        addRow(R.string.detail_roles, roles)
        extraSections.addView(column, 0, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        peopleSection = column
    }

    private fun renderRelatedNovel(item: Item) {
        novelSection?.let { extraSections.removeView(it) }
        novelSection = null
        val novel = item.extra?.opt("related_novel") as? JSONObject ?: return
        val title = novel.optString("title").ifBlank { novel.optString("short_title") }
        if (title.isBlank()) return
        val column = Ui.column(this)
        column.setPaddingRelative(dp(hpad()), dp(if (isTv) 24 else 22), dp(hpad()), 0)
        column.addView(sectionTitle(R.string.detail_original_novel), Ui.lp().apply { bottomMargin = dp(10) })
        column.addView(Ui.text(this, title, if (isTv) 19f else 15.5f, ink.text, bold = true))
        val meta = ArrayList<String>()
        val reads = novel.optLong("reads", 0L)
        if (reads > 0) meta.add(getString(R.string.detail_original_reads, reads))
        when (novel.optInt("status", -1)) {
            0 -> meta.add(getString(R.string.detail_original_finished))
            1 -> meta.add(getString(R.string.detail_original_ongoing))
            3 -> meta.add(getString(R.string.detail_original_updated))
        }
        val tags = novel.optJSONArray("tags")
        if (tags != null && tags.length() > 0) {
            val words = ArrayList<String>()
            for (i in 0 until minOf(tags.length(), 4)) tags.optString(i).takeIf { it.isNotBlank() }?.let(words::add)
            if (words.isNotEmpty()) meta.add(words.joinToString(" / "))
        }
        if (meta.isNotEmpty()) {
            column.addView(Ui.text(this, meta.joinToString(" · "), if (isTv) 15f else 13f, ink.quiet),
                Ui.lp().apply { topMargin = dp(4) })
        }
        extraSections.addView(column, 0, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        novelSection = column
    }

    private fun albumHint(detail: Item) = detail.extraString("album_id")
        .ifBlank { initialItem?.extraString("album_id").orEmpty() }

    /**
     * A fresh install has no local resume row. Fetch the account's cloud
     * history in the background so the detail page still shows "continue"
     * and fills the episode grid, then seed the local cache for next time.
     */
    private suspend fun loadCloudHistory(adapter: SourceAdapter, itemId: String) {
        val owner = cloudFavoriteAccount(adapter)
        var row: Item? = null
        var cursor = ""
        val seenCursors = HashSet<String>()
        var pages = 0
        while (pages < 50) {
            val page = try {
                adapter.history(cursor, 100)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            pages++
            row = page.items.firstOrNull { it.id == itemId }
            if (row != null) break
            val next = page.next.trim()
            if (next.isEmpty() || next == cursor || !seenCursors.add(next)) break
            cursor = next
        }
        val cloudRow = row ?: return
        if (!isCurrentDetail(adapter) || this@DetailActivity.item?.id != itemId ||
            owner != cloudFavoriteAccount(adapter)) return
        val existing = this@DetailActivity.history
        val remoteAt = cloudUpdatedAt(cloudRow)
        if (existing != null && existing.updatedAt > 0 && (remoteAt <= 0 || remoteAt < existing.updatedAt)) return
        val entry = cloudHistoryEntry(adapter.record.id, cloudRow)
        if (entry.episodeId.isBlank() && entry.episodeIndex <= 0) return
        val merged = runCatching { container.library.mergeHistory(entry) }.getOrDefault(false)
        if (isCurrentDetail(adapter) && this@DetailActivity.item?.id == itemId) {
            history = if (merged) {
                container.library.historyFor(adapter.record.id, itemId) ?: entry
            } else {
                this@DetailActivity.history ?: entry
            }
            renderEpisodes()
        }
    }

    private fun cloudHistoryEntry(sourceId: String, item: Item): LibraryEntry {
        val episodeId = item.extraString("episode_id").ifBlank { item.extraString("vid") }
        val index = item.extraInt("episode_index").takeIf { it > 0 } ?: item.extraInt("vid_index")
        val positionMs = item.extraLong("position_ms").takeIf { it > 0 }
            ?: (item.extraLong("position_sec") * 1000L)
        val durationMs = item.extraLong("duration_ms").takeIf { it > 0 }
            ?: (item.extraLong("duration_sec") * 1000L)
        val updatedAt = cloudUpdatedAt(item)
        return LibraryEntry(
            sourceId = sourceId, itemId = item.id, title = item.title, cover = item.cover,
            episodeId = episodeId, episodeIndex = index, positionMs = positionMs,
            durationMs = durationMs, updatedAt = updatedAt, episodeCount = item.episodeCount,
        )
    }

    private fun cloudUpdatedAt(item: Item): Long {
        val raw = item.extraLong("updated_at").takeIf { it > 0 } ?: item.extraLong("read_timestamp_ms")
        return normalizeEpochMs(raw)
    }

    private suspend fun loadCloudSocial(adapter: SourceAdapter, detail: Item) = coroutineScope {
        val id = detail.id
        val vid = reviewEpisodeId
        // Never query "liked on any episode" while the episode list is still
        // loading; that produced a false positive for a different episode.
        if (adapter.record.isHongguoV2Package() && vid.isBlank()) return@coroutineScope
        val owner = cloudFavoriteAccount(adapter)
        val version = socialVersion
        val likedJob = if (adapter.supports(Cap.LIKE)) async {
            try { adapter.likedAcrossPages(id, vid) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } else null
        val followedJob = if (adapter.supports(Cap.FOLLOW)) async {
            try { adapter.followedAcrossPages(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } else null
        val reservedJob = if (adapter.supports(Cap.RESERVE)) async {
            try { adapter.reservedAcrossPages(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } else null
        val cloudLiked = likedJob?.await()
        val cloudFollowed = followedJob?.await()
        val cloudReserved = reservedJob?.await()
        if (!isCurrentDetail(adapter) || this@DetailActivity.item?.id != id ||
            !adapter.account.loggedIn || owner != cloudFavoriteAccount(adapter) || version != socialVersion) {
            return@coroutineScope
        }
        if (cloudLiked != null && likeEdits == 0) {
            liked = cloudLiked
            likeAction?.setActive(liked)
        }
        if (cloudFollowed != null && followEdits == 0) {
            followed = cloudFollowed
            followAction?.setActive(followed)
        }
        if (cloudReserved != null && reserveEdits == 0) {
            reserved = cloudReserved
            reserveAction?.setActive(reserved)
        }
    }

    private fun load() {
        detailJob?.cancel()
        moreEpisodesJob?.cancel()
        loaded = false
        stats = null
        reviewEpisodeId = ""
        visitedEpisodeCursors.clear()
        likeEdits = 0
        favoriteEdits = 0
        followEdits = 0
        reserveEdits = 0
        socialVersion++
        socialOwner = null
        likePending = false
        favoritePending = false
        followPending = false
        reservePending = false
        cloudSocialJob?.cancel()
        cloudHistoryJob?.cancel()
        cloudFavoriteRead?.cancel()
        cloudFavoriteOwner = null
        scroll.visibility = View.GONE
        scroll.scrollTo(0, 0)
        extraSections.removeAllViews()
        novelSection = null
        peopleSection = null
        stateView.setSecondaryAction(null, null)
        stateView.showLoading()
        detailJob = lifecycleScope.launch(loadGuard) {
            val adapter = ensureSource()
            if (adapter == null) {
                stateView.showError(messageText = getString(R.string.state_source_unavailable), actionText = getString(R.string.action_retry)) { load() }
                stateView.setSecondaryAction(getString(R.string.nav_settings)) { Router.openSettings(this@DetailActivity) }
                return@launch
            }
            source = adapter
            // Some gateway manifests omit `detail` although /detail exists.
            // Always try the endpoint; the failure path falls back to feed data.
            val detailDeferred = async { capture { adapter.detail(itemId) } }
            val statsDeferred = async {
                if (adapter.supports(Cap.STATS)) capture { adapter.stats(listOf(itemId)) }.getOrNull()?.get(itemId) else null
            }
            val localHistory = async { container.library.historyFor(adapter.record.id, itemId) }
            val localEpisodeProgress = async {
                container.library.episodeProgressFor(adapter.record.id, itemId)
            }
            val localFav = async {
                !adapter.usesHongguoCloudFavorites() && container.library.isFavorite(adapter.record.id, itemId)
            }
            val localLike = async { container.library.isLiked(adapter.record.id, itemId) }
            val localFollow = async { container.library.isFollowed(adapter.record.id, itemId) }
            val localReserve = async { container.library.isReserved(adapter.record.id, itemId) }

            val response = detailDeferred.await()
            val detail = response.getOrNull()
                ?: initialItem?.takeIf { it.id == itemId && it.title.isNotBlank() }
            if (detail == null) {
                stateView.showError(messageText = response.exceptionOrNull()?.message ?: getString(R.string.detail_not_available)) { load() }
                return@launch
            }
            item = detail
            history = localHistory.await()
            episodeProgress = localEpisodeProgress.await()
            favorited = localFav.await()
            liked = localLike.await()
            followed = localFollow.await()
            reserved = localReserve.await()
            likeCount = detail.extra?.optLong("like_count", 0) ?: 0
            favoriteCount = detail.extra?.optLong("favorite_count", 0) ?: 0
            commentCount = detail.extra?.optLong("comment_count", 0) ?: 0
            commentCountAuthoritative = false
            if (!isCurrentDetail(adapter)) return@launch
            loaded = true
            episodesLoading = true
            episodesFailed = false
            episodes.clear()
            nextCursor = ""
            stateView.hideState()
            scroll.visibility = View.VISIBLE
            render(detail)
            Ui.reveal(scroll)
            refreshCloudFavorite(adapter)
            if (adapter.record.isHongguoV2Package() && adapter.account.loggedIn && adapter.supports(Cap.HISTORY)) {
                cloudHistoryJob?.cancel()
                cloudHistoryJob = lifecycleScope.launch {
                    loadCloudHistory(adapter, itemId)
                }
            }
            if (response.isFailure) FpToast.show(this@DetailActivity, getString(R.string.detail_fallback_notice))
            if (adapter.supports(Cap.RELATED_WORKS)) {
                launch { loadRelatedWorks(adapter, detail) }
            } else {
                val albumId = albumHint(detail)
                if (adapter.canLoadWorkShelf(Cap.ALBUM)) {
                    val slot = shelfSlot()
                    launch { loadShelf(slot, R.string.detail_seasons, shelfCardWidth(adapter, large = true), adapter) { adapter.album(itemId, albumId) } }
                }
                if (adapter.canLoadWorkShelf(Cap.RELATED)) {
                    val slot = shelfSlot()
                    launch { loadShelf(slot, R.string.detail_related, shelfCardWidth(adapter), adapter) { adapter.related(itemId) } }
                }
            }
            val episodeResult = if (adapter.supports(Cap.EPISODES)) {
                capture { adapter.episodes(itemId) }
            } else {
                Result.success(EpisodePage(emptyList(), ""))
            }
            if (!isCurrentDetail(adapter)) return@launch
            episodesLoading = false
            bindEpisodePage(detail, episodeResult)
            bindTitle(detail)
            render(detail)
            if (Cap.COMMENTS in adapter.capabilities) {
                commentCountJob?.cancel()
                commentCountJob = lifecycleScope.launch { loadCommentCount(adapter) }
            }
            // Social liking is per review episode; only read it after the
            // first episode id is known so it matches what toggleLike writes.
            if (adapter.record.isHongguoV2Package() && adapter.account.loggedIn &&
                (adapter.supports(Cap.LIKE) || adapter.supports(Cap.FOLLOW) || adapter.supports(Cap.RESERVE))) {
                socialOwner = cloudFavoriteAccount(adapter)
                cloudSocialJob?.cancel()
                cloudSocialJob = lifecycleScope.launch {
                    loadCloudSocial(adapter, detail)
                }
            }
            val online = statsDeferred.await()
            if (online != null && isCurrentDetail(adapter)) {
                stats = online
                if (likeEdits == 0) {
                    online.likeCountOrNull?.let { likeCount = it }
                    online.likedOrNull?.takeIf {
                        adapter.account.loggedIn && !adapter.record.isHongguoV2Package()
                    }?.let { liked = it }
                    likeAction?.setActive(liked)
                    likeAction?.setCount(likeCount)
                }
                if (favoriteEdits == 0) {
                    online.favoriteCountOrNull?.let { favoriteCount = it }
                    renderFavorite()
                }
                if (!commentCountAuthoritative) {
                    online.commentCountOrNull?.let { commentCount = it; reviewAction?.setCount(it) }
                }
                bindTitle(detail)
            }
        }
    }

    /**
     * The detail payload's comment_count is the episode/all-comments metric and
     * is often absent (0) or different from the review total the comment icon
     * opens. Read the review page's authoritative total with count=1 so the
     * action tile never says 0 while comments exist.
     */
    private suspend fun loadCommentCount(adapter: SourceAdapter) {
        val id = itemId
        if (!isCurrentDetail(adapter)) return
        val hongguo = adapter.isHongguoSource
        val kind = if (hongguo) "review" else "comment"
        val episode = reviewEpisodeId
        if (hongguo && episode.isBlank()) return
        val page = try {
            adapter.comments(id, episode, kind, "", 1)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (!isCurrentDetail(adapter) || itemId != id) return
        val total = maxOf(page.total.toLong(), page.items.size.toLong())
        commentCountAuthoritative = true
        if (total > 0L || commentCount == 0L) {
            commentCount = total
            reviewAction?.setCount(total)
        }
    }

    private suspend fun ensureSource(): SourceAdapter? {
        val active = container.sources.active.value
        if (active != null && (sourceId.isEmpty() || active.record.id == sourceId)) return active
        // A stale detail intent must not replace the active source.
        if (active != null) return null
        val record = container.sources.activeRecord.value ?: return null
        if (sourceId.isNotEmpty() && record.id != sourceId) return null
        container.sources.reloadActive()
        return container.sources.active.value?.takeIf { sourceId.isEmpty() || it.record.id == sourceId }
    }

    /**
     * A gateway feed item normally carries `extra.vid`; if /episodes fails we
     * can still offer one playable episode instead of a dead detail page.
     */
    private fun bindEpisodePage(item: Item, result: Result<EpisodePage>) {
        val page = result.getOrNull()
        val validEpisodes = validEpisodeList(page?.episodes.orEmpty())
        episodes = validEpisodes.takeIf { it.isNotEmpty() } ?: fallbackEpisodes(item)
        reviewEpisodeId = episodes.filter { it.id.isNotBlank() }
            .minByOrNull { if (it.index > 0) it.index else Int.MAX_VALUE }?.id.orEmpty()
        visitedEpisodeCursors.clear()
        nextCursor = page?.next?.trim().orEmpty().also { if (it.isNotBlank()) visitedEpisodeCursors.add(it) }
        episodesFailed = result.isFailure && source?.supports(Cap.EPISODES) == true
    }

    private fun fallbackEpisodes(item: Item): MutableList<Episode> {
        val vid = item.extraString("vid").ifBlank { initialItem?.extraString("vid").orEmpty() }
        if (vid.isEmpty()) return mutableListOf()
        return mutableListOf(Episode(vid, 1, "", 0, item.extra))
    }

    private fun bindTitle(item: Item) {
        val popularity = stats?.playCount?.takeIf { it > 0 }?.let { getString(R.string.detail_hot, compactCount(it)) }.orEmpty()
        val display = source?.uiManifest?.display
        spread.landscapeCover = display?.landscape() == true
        spread.badgeStyles = display?.badgeStyles ?: emptyMap()
        spread.bind(item, initialItem, intent.getStringExtra(Router.EXTRA_TITLE).orEmpty(),
            intent.getStringExtra(Router.EXTRA_COVER).orEmpty(), popularity)
        toolbarTitle.text = spread.title.text
    }

    private fun render(item: Item) {
        bindTitle(item)
        renderPeople(item)
        renderRelatedNovel(item)
        renderMetaFields(item)
        descView.text = item.description.ifBlank { initialItem?.description.orEmpty() }.trim()
        synopsis.visibility = if (descView.text.isBlank()) View.GONE else View.VISIBLE
        socialRow.clearActions()
        downloadButton = null
        val adapter = source
        if (adapter != null) renderExtraRelated(item, adapter)
        favoriteButton = if (adapter == null || adapter.usesHongguoCloudFavorites() &&
            (!adapter.supports(Cap.FAVORITE) || !adapter.account.loggedIn && !adapter.supports(Cap.AUTH))) null else
            DetailAction(this, FpIcons.star_border, getString(R.string.detail_favorite), favoriteCount).apply {
                setOnClickListener { toggleFavorite() }
                addAction(this)
            }
        likeAction = null
        followAction = null
        reserveAction = null
        val caps = source?.capabilities.orEmpty()
        reviewAction = null
        val hongguo = source?.isHongguoSource == true
        if (Cap.COMMENTS in caps && (!hongguo || reviewEpisodeId.isNotBlank())) {
            val action = DetailAction(this, FpIcons.comment, getString(R.string.detail_comment), commentCount)
            action.setOnClickListener {
                val adapter = source ?: return@setOnClickListener
                CommentsSheet.show(supportFragmentManager, adapter, item, reviewEpisodeId,
                    kind = if (hongguo) "review" else "comment")
            }
            addAction(action)
            reviewAction = action
        }
        if (caps.contains(Cap.LIKE) && (!hongguo || reviewEpisodeId.isNotBlank())) {
            val action = DetailAction(this, FpIcons.favorite_border, getString(R.string.detail_like), likeCount)
            action.setActive(liked)
            action.setOnClickListener { toggleLike() }
            addAction(action)
            likeAction = action
        }
        renderFavorite()
        if (caps.contains(Cap.FOLLOW)) {
            val action = DetailAction(this, FpIcons.notifications_active, getString(R.string.detail_follow), 0)
            action.setActive(followed)
            action.setOnClickListener { toggleFollow() }
            addAction(action)
            followAction = action
        }
        if (caps.contains(Cap.RESERVE) || caps.contains(Cap.RESERVATION_ALIAS)) {
            val action = DetailAction(this, FpIcons.event_available, getString(R.string.detail_reserve), 0)
            action.setActive(reserved)
            action.setOnClickListener { toggleReserve() }
            addAction(action)
            reserveAction = action
        }
        if (caps.contains(Cap.SHARE)) {
            val action = DetailAction(this, FpIcons.share, getString(R.string.detail_share), 0)
            action.setOnClickListener { shareSeries() }
            addAction(action)
        }
        renderEpisodes()
        if (isTv) scroll.post {
            if (spread.playButton.visibility == View.VISIBLE && spread.playButton.requestFocus()) return@post
            if (::episodePages.isInitialized && episodePages.isShown && episodePages.focusEpisode()) return@post
            if (::episodeMore.isInitialized && episodeMore.isShown && episodeMore.requestFocus()) return@post
            socialRow.firstAction()?.requestFocus() ?: expandButton.requestFocus()
        }
    }

    private fun renderEpisodes() {
        val caps = source?.capabilities.orEmpty()
        val canPlay = Cap.PLAY in caps
        val canResume = !history?.episodeId.isNullOrBlank()
        val loadingEpisodes = episodesLoading && episodes.isEmpty() && !episodesFailed
        val ready = canPlay && (episodes.isNotEmpty() || canResume || Cap.EPISODES !in caps)
        spread.playback(ready, history)
        val ordered = if (sortedDesc) episodes.sortedByDescending { it.index } else episodes.sortedBy { it.index }
        val showGrid = canPlay && Cap.EPISODES in caps && (episodes.size > 1 || (episodes.isNotEmpty() && nextCursor.isNotBlank()))
        val empty = episodes.isEmpty() && Cap.EPISODES in caps && !canResume && !loadingEpisodes
        val retry = episodesFailed || empty
        val canDownload = Cap.DOWNLOAD in caps && episodes.isNotEmpty()
        if (canDownload && downloadButton == null) {
            val action = DetailAction(this, FpIcons.download, getString(R.string.download_whole_series), 0).apply {
                setOnClickListener { downloadSeries() }
            }
            downloadButton = action
            addAction(action, at = 1)
        } else if (!canDownload) {
            downloadButton?.let(socialRow::removeAction)
            downloadButton = null
        }
        (socialRow.parent as View).visibility = if (socialRow.actionCount == 0) View.GONE else View.VISIBLE
        val canBrowseEpisodes = Cap.EPISODES in caps && (canPlay || Cap.DOWNLOAD in caps)
        val showEpisodes = showGrid || canBrowseEpisodes && (retry || loadingEpisodes || nextCursor.isNotBlank())
        episodeSlot.visibility = if (showEpisodes || detailSeasons.size > 1) View.VISIBLE else View.GONE
        if (!showEpisodes) {
            if (::episodeSection.isInitialized) episodeSection.visibility = View.GONE
            return
        }
        if (!::episodeSection.isInitialized) episodeSlot.addView(buildEpisodes(), Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        episodeSection.visibility = View.VISIBLE
        episodeError.setText(
            when {
                loadingEpisodes -> R.string.state_loading
                episodesFailed -> R.string.gallery_episode_error
                else -> R.string.gallery_episodes_empty
            }
        )
        episodeError.visibility = if (retry || loadingEpisodes) View.VISIBLE else View.GONE
        episodeMore.setLabel(getString(if (retry) R.string.action_retry else R.string.prism_more_episodes))
        val count = maxOf(item?.episodeCount ?: 0, episodes.size)
        episodeCount.text = if (count < 2) "" else getString(R.string.detail_episode_count, count)
        episodeCount.visibility = if (count < 2) View.GONE else View.VISIBLE
        episodeSort.visibility = if (showGrid) View.VISIBLE else View.GONE
        episodePages.visibility = if (showGrid) View.VISIBLE else View.GONE
        episodeMore.visibility = if (!loadingEpisodes && (retry || nextCursor.isNotEmpty())) View.VISIBLE else View.GONE
        val currentEpisode = history?.episodeId.orEmpty()
        val currentSaved = episodeProgress[currentEpisode]
        val fraction = when {
            currentSaved != null && currentSaved.durationMs > 0 -> currentSaved.progress
            history?.let { it.durationMs > 0 } == true -> history!!.positionMs.toFloat() / history!!.durationMs
            else -> 0f
        }
        episodePages.bind(ordered, currentEpisode, history?.episodeIndex ?: 0, fraction, episodeProgress)
    }

    private fun playPrimary() {
        val source = source ?: return
        val item = item ?: return
        val h = history
        if (h != null && h.episodeId.isNotEmpty()) {
            openEpisodeById(h.episodeId, h.episodeIndex, h.positionMs)
            return
        }
        val first = episodes.minByOrNull { it.index } ?: episodes.firstOrNull()
        if (first != null) {
            openEpisode(first)
        } else {
            Router.openPlayer(
                this,
                itemId = item.id,
                episodeId = item.extraString("vid"),
                episodeIndex = 1,
                title = item.title,
                cover = item.cover,
                sourceId = source.record.id,
                albumId = albumHint(item),
                contentType = item.extraString("content_type"),
            )
        }
    }

    private fun downloadSeries() {
        val adapter = source ?: return
        val current = item ?: return
        val playable = validEpisodeList(episodes)
        if (!adapter.supports(Cap.DOWNLOAD) || playable.isEmpty()) return
        MobileDownloadNotice.run(this, container.settings) {
            showSeriesEpisodePicker(adapter, current, playable)
        }
    }

    /** Pick any subset of episodes (all by default) before choosing a resolution cap. */
    private fun showSeriesEpisodePicker(adapter: SourceAdapter, current: Item, playable: List<Episode>) {
        if (playable.size <= 1) {
            showSeriesQuality(adapter, current, playable.map { it.id }.toSet())
            return
        }
        val palette = Tokens.palette(this)
        val selected = LinkedHashSet(playable.map { it.id })
        val sheet = FpSheet(this, getString(R.string.download_select_episodes))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 16))
        val count = Ui.text(this, "", 13f, palette.textDim).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun updateCount() {
            count.text = getString(R.string.download_selected_count, selected.size, playable.size)
        }
        updateCount()
        column.addView(count, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        val flow = cn.freeplayer.mini.feature.sources.ChipFlowLayout(this)
        val chips = ArrayList<Pair<String, FpChip>>()
        playable.forEach { ep ->
            val chip = FpChip(this, ep.displayTitle).apply {
                minimumHeight = Ui.dp(this@DetailActivity, 48)
                setSelectedChip(ep.id in selected)
                setOnClickListener {
                    if (selected.remove(ep.id)) setSelectedChip(false)
                    else if (selected.add(ep.id)) setSelectedChip(true)
                    updateCount()
                }
            }
            chips += ep.id to chip
            flow.addView(chip)
        }
        column.addView(flow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@DetailActivity, 8)
        })
        val actions = Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@DetailActivity, 12), 0, 0)
        }
        val toggleAll = FpButton(this, getString(R.string.filter_reset), ButtonStyle.GHOST).apply {
            setOnClickListener {
                val selectAll = selected.size < playable.size
                selected.clear()
                if (selectAll) selected.addAll(playable.map { it.id })
                chips.forEach { (id, chip) -> chip.setSelectedChip(id in selected) }
                updateCount()
            }
        }
        val next = FpButton(this, getString(R.string.action_next), ButtonStyle.PRIMARY).apply {
            setOnClickListener {
                if (selected.isEmpty()) {
                    FpToast.show(this@DetailActivity, getString(R.string.download_select_episodes_empty))
                } else {
                    val picked = selected.toSet()
                    sheet.dismiss()
                    showSeriesQuality(adapter, current, picked)
                }
            }
        }
        actions.addView(toggleAll, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@DetailActivity, 8)
        })
        actions.addView(next, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(actions, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sheet.setBodyScrollable(column)
        sheet.show()
    }

    /** Choose the resolution once; every episode uses the same cap. */
    private fun showSeriesQuality(adapter: SourceAdapter, current: Item, onlyEpisodeIds: Set<String>? = null) {
        val heights = listOf(0, 1080, 720, 480)
        val labels = listOf(
            getString(R.string.st_quality_auto),
            getString(R.string.st_quality_1080),
            getString(R.string.st_quality_720),
            getString(R.string.st_quality_480),
        )
        val sheet = FpSheet(this, getString(R.string.download_quality_title))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 16))
        labels.forEachIndexed { index, label ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(this@DetailActivity, 14), 0, Ui.dp(this@DetailActivity, 14), 0)
                minimumHeight = Ui.dp(this@DetailActivity, 48)
                isClickable = true
                isFocusable = true
                FocusHelper.attach(this, 1.04f)
            }
            row.addView(Ui.text(this, label, 15f, Tokens.palette(this).text), Ui.lp(weight = 1f))
            row.setOnClickListener {
                sheet.dismiss()
                container.downloads.startForegroundHost()
                container.downloads.enqueueSeries(
                    adapter = adapter,
                    item = current,
                    initialEpisodes = episodes,
                    nextCursor = nextCursor,
                    maxHeight = heights[index],
                    onlyEpisodeIds = onlyEpisodeIds,
                ) { result ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when {
                            result.added == 0 && (result.failed > 0 || result.incomplete) ->
                                FpToast.show(this, getString(R.string.download_series_failed))
                            result.failed > 0 -> FpToast.show(
                                this,
                                getString(R.string.download_series_partial, result.added, result.failed),
                            )
                            result.incomplete -> FpToast.show(
                                this,
                                getString(R.string.download_series_incomplete, result.added),
                            )
                        }
                    }
                }
                FpToast.show(this, getString(R.string.download_series_started))
            }
            column.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)))
        }
        sheet.setBodyScrollable(column)
        sheet.show()
    }

    private fun openEpisode(episode: Episode) {
        val item = item ?: return
        val source = source ?: return
        val saved = episodeProgress[episode.id]
        val position = when {
            saved != null -> if (saved.done) 0L else saved.positionMs
            history?.episodeId == episode.id -> history?.positionMs ?: 0L
            else -> 0L
        }
        Router.openPlayer(
            this,
            itemId = item.id,
            episodeId = episode.id,
            episodeIndex = episode.index,
            title = item.title,
            cover = item.cover,
            sourceId = source.record.id,
            positionMs = position,
            albumId = albumHint(item),
            contentType = item.extraString("content_type"),
        )
    }

    private fun openEpisodeById(episodeId: String, index: Int, position: Long) {
        val item = item ?: return
        val source = source ?: return
        val saved = episodeProgress[episodeId]
        val resumeAt = when {
            saved != null -> if (saved.done) 0L else saved.positionMs
            else -> position
        }
        Router.openPlayer(
            this,
            itemId = item.id,
            episodeId = episodeId,
            episodeIndex = index,
            title = item.title,
            cover = item.cover,
            sourceId = source.record.id,
            positionMs = resumeAt,
            albumId = albumHint(item),
            contentType = item.extraString("content_type"),
        )
    }

    private fun loadMoreEpisodes() {
        val source = source ?: return
        val currentItemId = item?.id ?: return
        if (moreEpisodesJob?.isActive == true) return
        if (!source.supports(Cap.EPISODES) || nextCursor.isEmpty() && !episodesFailed && episodes.isNotEmpty()) return
        val requestCursor = nextCursor
        val restoreFocus = isTv && episodeMore.isFocused
        episodeMore.setLoading(true)
        episodeMore.descendants.filterIsInstance<android.widget.ProgressBar>().forEach {
            it.indeterminateTintList = android.content.res.ColorStateList.valueOf(ink.sand)
        }
        moreEpisodesJob = lifecycleScope.launch {
            val job = coroutineContext[Job]
            try {
                val page = source.episodes(itemId, requestCursor)
                if (!isCurrentDetail(source) || this@DetailActivity.item?.id != currentItemId) return@launch
                if (requestCursor.isEmpty()) {
                    item?.let { bindEpisodePage(it, Result.success(page)) }
                } else {
                    val seen = episodes.mapTo(hashSetOf()) { it.id }
                    episodes.addAll(validEpisodeList(page.episodes).filter { seen.add(it.id) })
                    // Reject immediate repeats and longer cursor cycles (A->B->A).
                    nextCursor = advanceEpisodeCursor(requestCursor, page.next, visitedEpisodeCursors)
                    episodesFailed = false
                }
                renderEpisodes()
                if (restoreFocus && episodeMore.visibility != View.VISIBLE) {
                    episodePages.post { if (!episodePages.focusEpisode()) spread.playButton.requestFocus() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isCurrentDetail(source) || this@DetailActivity.item?.id != currentItemId) return@launch
                episodesFailed = true
                renderEpisodes()
                if (restoreFocus) episodeMore.requestFocus()
            } finally {
                if (moreEpisodesJob === job || moreEpisodesJob?.isActive != true) {
                    episodeMore.setLoading(false)
                }
            }
        }
    }

    private fun shareSeries() {
        val adapter = source ?: return
        val current = item ?: return
        val episodeId = history?.episodeId?.takeIf { it.isNotBlank() } ?: reviewEpisodeId
        lifecycleScope.launch {
            runCatching { adapter.shareLink(current.id, episodeId) }
                .onSuccess { link ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("share", link))
                    FpToast.show(this@DetailActivity, getString(R.string.detail_share_copied))
                }
                .onFailure { handleError(it) }
        }
    }

    private fun toggleLike() {
        val source = source ?: return
        val item = item ?: return
        if (likePending) return
        if (!source.account.loggedIn) pendingLoginAction = { toggleLike() }
        if (!ensureLogin(source) { toggleLike() }) return
        val version = socialVersion
        val target = !liked
        likePending = true
        likeEdits++
        liked = target
        likeCount = (likeCount + if (target) 1 else -1).coerceAtLeast(0)
        likeAction?.setActive(target)
        likeAction?.setCount(likeCount)
        lifecycleScope.launch {
            try {
                val result = try {
                    Result.success(source.setLike(item.id, target, reviewEpisodeId))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (version != socialVersion || this@DetailActivity.item?.id != item.id || this@DetailActivity.source !== source) {
                    return@launch
                }
                if (result.isFailure) {
                    liked = !target
                    likeCount = (likeCount + if (target) -1 else 1).coerceAtLeast(0)
                    likeAction?.setActive(!target)
                    likeAction?.setCount(likeCount)
                    handleError(result.exceptionOrNull()) { toggleLike() }
                } else {
                    pendingLoginAction = null
                    try { container.library.setLike(source.record.id, item, target) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
                }
            } finally {
                if (version == socialVersion) likePending = false
            }
        }
    }

    private fun renderFavorite() {
        val adapter = source
        val valid = adapter?.usesHongguoCloudFavorites() != true ||
            (adapter.account.loggedIn && cloudFavoriteOwner == cloudFavoriteAccount(adapter))
        favoriteButton?.setActive(valid && favorited)
        favoriteButton?.setCount(favoriteCount)
    }

    private fun cloudFavoriteAccount(adapter: SourceAdapter) = container.sources.loginEpoch.value to adapter.account.userId

    private fun refreshCloudFavorite(adapter: SourceAdapter) {
        if (!adapter.usesHongguoCloudFavorites() || !isCurrentDetail(adapter) || cloudFavoriteWrite?.isActive == true) return
        cloudFavoriteRead?.cancel()
        val owner = cloudFavoriteAccount(adapter)
        if (cloudFavoriteOwner != owner) {
            favorited = false
            cloudFavoriteOwner = null
            renderFavorite()
        }
        if (!adapter.account.loggedIn || !adapter.supports(Cap.FAVORITE)) return
        cloudFavoriteRead = lifecycleScope.launch {
            try {
                val saved = adapter.hongguoShowFavorite(itemId)
                if (isCurrentDetail(adapter) && adapter.account.loggedIn && owner == cloudFavoriteAccount(adapter)) {
                    cloudFavoriteOwner = owner
                    favorited = saved
                    renderFavorite()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* No local fallback for the account shelf. */ }
        }
    }

    private fun toggleCloudFavorite(adapter: SourceAdapter) {
        if (!isCurrentDetail(adapter) || !adapter.supports(Cap.FAVORITE) || cloudFavoriteWrite?.isActive == true) return
        if (!adapter.account.loggedIn) {
            if (adapter.supports(Cap.AUTH)) {
                pendingLoginAction = { toggleCloudFavorite(adapter) }
                loginLauncher.launch(Router.loginIntent(this))
            }
            return
        }
        cloudFavoriteRead?.cancel()
        val owner = cloudFavoriteAccount(adapter)
        val version = socialVersion
        fun owns() = isCurrentDetail(adapter) && adapter.account.loggedIn &&
            owner == cloudFavoriteAccount(adapter) && version == socialVersion
        cloudFavoriteWrite = lifecycleScope.launch {
            try {
                val target = !adapter.hongguoShowFavorite(itemId)
                if (!owns()) return@launch
                adapter.setFavorite(itemId, target)
                if (!owns()) return@launch
                favorited = target
                cloudFavoriteOwner = owner
                favoriteEdits++
                favoriteCount = (favoriteCount + if (target) 1 else -1).coerceAtLeast(0)
                renderFavorite()
                FpToast.show(this@DetailActivity, getString(if (target) R.string.detail_favorited else R.string.gallery_unfavorited))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (owns()) {
                    if (e.isFavoriteAuthError() && adapter.supports(Cap.AUTH)) {
                        pendingLoginAction = { toggleCloudFavorite(adapter) }
                        loginLauncher.launch(Router.loginIntent(this@DetailActivity))
                    } else FpToast.show(this@DetailActivity, e.message ?: getString(R.string.state_error))
                }
            }
        }
    }

    private fun toggleFavorite() {
        val source = source ?: return
        val item = item ?: return
        if (source.usesHongguoCloudFavorites()) {
            toggleCloudFavorite(source)
            return
        }
        if (favoritePending) return
        val version = socialVersion
        val target = !favorited
        if (!source.supports(Cap.FAVORITE)) {
            // Local-only favorite for sources without a cloud endpoint.
            favoritePending = true
            favorited = target
            renderFavorite()
            lifecycleScope.launch {
                try {
                    container.library.setFavorite(source.record.id, item, target)
                    if (version == socialVersion && this@DetailActivity.item?.id == item.id) {
                        pendingLoginAction = null
                        FpToast.show(this@DetailActivity, getString(if (target) R.string.detail_favorited else R.string.gallery_unfavorited))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (version == socialVersion && this@DetailActivity.item?.id == item.id) {
                        favorited = !target
                        renderFavorite()
                        FpToast.show(this@DetailActivity, e.message ?: getString(R.string.state_error))
                    }
                } finally {
                    if (version == socialVersion) favoritePending = false
                }
            }
            return
        }
        if (!source.account.loggedIn) pendingLoginAction = { toggleFavorite() }
        if (!ensureLogin(source) { toggleFavorite() }) return
        favoritePending = true
        favoriteEdits++
        favorited = target
        favoriteCount = (favoriteCount + if (target) 1 else -1).coerceAtLeast(0)
        renderFavorite()
        lifecycleScope.launch {
            try {
                val result = try {
                    Result.success(source.setFavorite(item.id, target))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (version != socialVersion || this@DetailActivity.item?.id != item.id || this@DetailActivity.source !== source) {
                    return@launch
                }
                if (result.isFailure) {
                    favorited = !target
                    favoriteCount = (favoriteCount + if (target) -1 else 1).coerceAtLeast(0)
                    renderFavorite()
                    handleError(result.exceptionOrNull()) { toggleFavorite() }
                } else {
                    pendingLoginAction = null
                    try { container.library.setFavorite(source.record.id, item, target) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
                }
            } finally {
                if (version == socialVersion) favoritePending = false
            }
        }
    }

    private fun toggleFollow() {
        val source = source ?: return
        val item = item ?: return
        if (followPending) return
        val version = socialVersion
        if (!source.supports(Cap.FOLLOW)) {
            followPending = true
            val target = !followed
            followed = target
            followAction?.setActive(target)
            lifecycleScope.launch {
                try {
                    container.library.setFollow(source.record.id, item, target)
                    if (version == socialVersion && this@DetailActivity.item?.id == item.id) {
                        FpToast.show(this@DetailActivity, getString(if (target) R.string.detail_followed else R.string.gallery_unfollowed))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (version == socialVersion && this@DetailActivity.item?.id == item.id) {
                        followed = !target
                        followAction?.setActive(!target)
                        FpToast.show(this@DetailActivity, e.message ?: getString(R.string.state_error))
                    }
                } finally {
                    if (version == socialVersion) followPending = false
                }
            }
            return
        }
        if (!source.account.loggedIn) pendingLoginAction = { toggleFollow() }
        if (!ensureLogin(source) { toggleFollow() }) return
        val target = !followed
        followPending = true
        followEdits++
        followed = target
        followAction?.setActive(target)
        lifecycleScope.launch {
            try {
                val result = try {
                    Result.success(source.setFollow(item.id, target))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (version != socialVersion || this@DetailActivity.item?.id != item.id || this@DetailActivity.source !== source) {
                    return@launch
                }
                if (result.isFailure) {
                    followed = !target
                    followAction?.setActive(!target)
                    handleError(result.exceptionOrNull()) { toggleFollow() }
                } else {
                    pendingLoginAction = null
                    try { container.library.setFollow(source.record.id, item, target) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    FpToast.show(this@DetailActivity, getString(if (target) R.string.detail_followed else R.string.gallery_unfollowed))
                }
            } finally {
                if (version == socialVersion) followPending = false
            }
        }
    }

    private fun toggleReserve() {
        val source = source ?: return
        val item = item ?: return
        if (reservePending) return
        val version = socialVersion
        if (!source.supports(Cap.RESERVE) && !source.supports(Cap.RESERVATION_ALIAS)) {
            reservePending = true
            val target = !reserved
            reserved = target
            reserveAction?.setActive(target)
            lifecycleScope.launch {
                try {
                    container.library.setReservation(source.record.id, item, target)
                    if (version == socialVersion && this@DetailActivity.item?.id == item.id) {
                        FpToast.show(this@DetailActivity, getString(if (target) R.string.detail_reserved else R.string.gallery_unreserved))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (version == socialVersion && this@DetailActivity.item?.id == item.id) {
                        reserved = !target
                        reserveAction?.setActive(!target)
                        FpToast.show(this@DetailActivity, e.message ?: getString(R.string.state_error))
                    }
                } finally {
                    if (version == socialVersion) reservePending = false
                }
            }
            return
        }
        if (!source.account.loggedIn) pendingLoginAction = { toggleReserve() }
        if (!ensureLogin(source) { toggleReserve() }) return
        val target = !reserved
        reservePending = true
        reserveEdits++
        reserved = target
        reserveAction?.setActive(target)
        lifecycleScope.launch {
            try {
                val result = try {
                    Result.success(source.setReservation(item.id, target))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (version != socialVersion || this@DetailActivity.item?.id != item.id || this@DetailActivity.source !== source) {
                    return@launch
                }
                if (result.isFailure) {
                    reserved = !target
                    reserveAction?.setActive(!target)
                    handleError(result.exceptionOrNull()) { toggleReserve() }
                } else {
                    pendingLoginAction = null
                    try { container.library.setReservation(source.record.id, item, target) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    FpToast.show(this@DetailActivity, getString(if (target) R.string.detail_reserved else R.string.gallery_unreserved))
                }
            } finally {
                if (version == socialVersion) reservePending = false
            }
        }
    }

    private fun ensureLogin(source: SourceAdapter, action: (() -> Unit)? = null): Boolean {
        if (source.account.loggedIn || !source.supports(Cap.AUTH)) return true
        if (action != null) pendingLoginAction = action
        if (source.manifest?.auth?.required == true) {
            loginLauncher.launch(Router.loginIntent(this))
            return false
        }
        return true
    }

    private suspend fun <T> capture(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun handleError(error: Throwable?, retry: (() -> Unit)? = null) {
        val message = error?.message ?: getString(R.string.state_error)
        if (source?.supports(Cap.AUTH) == true && error is SourceException &&
            (error.code == 401 || error.code == 403 || message.contains("登录"))) {
            // A stale cookie on a locally "logged in" account also needs to
            // replay the action after the user signs in again.
            if (retry != null) pendingLoginAction = retry
            loginLauncher.launch(Router.loginIntent(this))
        } else {
            pendingLoginAction = null
            FpToast.show(this, message)
        }
    }

    override fun onResume() {
        super.onResume()
        applyBars()
        val source = source ?: return
        if (!loaded) return
        refreshCloudFavorite(source)
        progressRefreshJob?.cancel()
        progressRefreshJob = lifecycleScope.launch {
            val id = itemId
            suspend fun refreshLocal(): Boolean {
                val nextHistory = container.library.historyFor(source.record.id, id)
                val nextProgress = container.library.episodeProgressFor(source.record.id, id)
                if (!isCurrentDetail(source) || itemId != id) return false
                if (nextHistory == history && nextProgress == episodeProgress) return false
                history = nextHistory
                episodeProgress = nextProgress
                renderEpisodes()
                return true
            }
            refreshLocal()
            if (source.record.isHongguoV2Package() && source.account.loggedIn && source.supports(Cap.HISTORY)) {
                cloudHistoryJob?.cancel()
                cloudHistoryJob = lifecycleScope.launch { loadCloudHistory(source, itemId) }
            }
            // PlayerActivity persists progress on an application-scoped IO
            // writer; catch a late local commit so the selected episode and
            // its progress line reflect the episode just watched.
            kotlinx.coroutines.delay(350)
            if (!isFinishing && !isDestroyed) refreshLocal()
        }
    }

}

private class DetailAction(context: android.content.Context, private val iconCode: String, private val label: String, count: Long) : LinearLayout(context) {
    private val ink = DetailInk(context)
    private val tv = Tokens.isTv(context)
    private val iconView = FpIconView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val labelView = Ui.text(context, label, if (tv) 16f else 13.5f, ink.text, maxLines = 2).apply {
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val countView = Ui.text(context, "", if (tv) 14f else 11.5f, ink.quiet, maxLines = 1).apply {
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var count = count

    init {
        isFocusable = true
        isClickable = true
        if (tv) {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPaddingRelative(Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8))
            minimumHeight = Ui.dp(context, 88)
            ink.focus(this)
            addView(iconView, Ui.lp(Ui.dp(context, 26), Ui.dp(context, 26), gravity = Gravity.CENTER))
            addView(labelView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(context, 4)
            })
            addView(countView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(context, 1)
            })
        } else {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPaddingRelative(Ui.dp(context, 14), Ui.dp(context, 8), Ui.dp(context, 14), Ui.dp(context, 8))
            minimumHeight = Ui.dp(context, 48)
            ink.focus(this, surfaceAtRest = true, radiusDp = 12)
            addView(iconView, Ui.lp(Ui.dp(context, 20), Ui.dp(context, 20), gravity = Gravity.CENTER).apply {
                marginEnd = Ui.dp(context, 6)
            })
            addView(labelView, Ui.lp().apply { gravity = Gravity.CENTER })
            addView(countView, Ui.lp().apply {
                gravity = Gravity.CENTER
                marginStart = Ui.dp(context, 5)
            })
        }
        syncLabel()
    }

    fun setActive(value: Boolean) {
        isSelected = value
        syncLabel()
    }

    fun setCount(value: Long) {
        count = value
        syncLabel()
    }

    private fun syncLabel() {
        val selectedLabel = when (iconCode) {
            FpIcons.star_border -> R.string.detail_favorited
            FpIcons.favorite_border -> R.string.detail_liked
            FpIcons.notifications_active -> R.string.detail_followed
            FpIcons.event_available -> R.string.detail_reserved
            else -> null
        }
        val selectedIcon = when (iconCode) {
            FpIcons.star_border -> FpIcons.star
            FpIcons.favorite_border -> FpIcons.favorite
            else -> FpIcons.check
        }
        val inkColor = if (isSelected) ink.sand else ink.text
        val actionLabel = if (isSelected && selectedLabel != null) context.getString(selectedLabel) else label
        val compact = if (count > 0) context.compactCount(count) else ""
        iconView.setIcon(if (isSelected) selectedIcon else iconCode, if (tv) 25 else 20, inkColor)
        labelView.text = actionLabel
        labelView.setTextColor(inkColor)
        if (tv) {
            // Keep the count line in layout (invisible when empty) so every tile
            // in a row shares the same internal rhythm.
            countView.text = compact.ifEmpty { " " }
            countView.visibility = if (compact.isNotEmpty()) View.VISIBLE else View.INVISIBLE
        } else {
            countView.text = compact
            countView.visibility = if (compact.isNotEmpty()) View.VISIBLE else View.GONE
        }
        countView.setTextColor(if (isSelected) ink.sand else ink.quiet)
        val combined = if (compact.isNotEmpty()) "$actionLabel  $compact" else actionLabel
        contentDescription = combined
        if (Build.VERSION.SDK_INT >= 26) tooltipText = combined
        if (!tv) requestLayout()
    }
}
private fun android.content.Context.compactCount(value: Long): String {
    val zh = resources.configuration.locales[0].language == "zh"
    val large = if (zh) 100_000_000 else 1_000_000
    val medium = if (zh) 10_000 else 1_000
    return when {
        value >= large -> getString(R.string.gallery_count_large, value.toDouble() / large)
        value >= medium -> getString(R.string.gallery_count_medium, value.toDouble() / medium)
        else -> value.toString()
    }
}
