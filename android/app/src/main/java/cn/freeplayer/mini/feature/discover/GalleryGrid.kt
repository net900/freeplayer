package cn.freeplayer.mini.feature.discover

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.BadgeStyle
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.UiDisplay
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.AspectRatioLayout
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSpacingDecoration

/** The tablet rail and system insets are outside this view. Count only usable columns. */
internal class GalleryGrid(context: Context) : RecyclerView(context) {
    private val tv = Tokens.isTv(context)
    private val grid = GridLayoutManager(context, 3)
    private val gap = if (tv) 8 else 5
    private val edge = if (tv) 48 else 16

    init {
        layoutManager = grid
        itemAnimator = null
        clipToPadding = false
        val pad = Ui.dp(context, edge - gap)
        setPadding(pad, 0, pad, Ui.dp(context, if (tv) 32 else 16))
        addItemDecoration(FpSpacingDecoration(context, gap, if (tv) 10 else 8))
    }

    val columnCount get() = grid.spanCount
    val lastVisiblePosterOrFooter get() = grid.findLastVisibleItemPosition()

    fun focusPoster(position: Int): Boolean = grid.findViewByPosition(position)?.requestFocus() == true

    fun showSections(sections: List<GallerySection>) {
        adapter = ConcatAdapter(sections)
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                var offset = position
                for (section in sections) {
                    if (offset < section.itemCount) return if (section.isPoster(offset)) 1 else grid.spanCount
                    offset -= section.itemCount
                }
                return grid.spanCount
            }
        }
        resetPosition()
    }

    fun resetPosition() {
        stopScroll()
        grid.scrollToPositionWithOffset(0, 0)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val usable = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        val count = columns((usable / resources.displayMetrics.density).toInt(), tv)
        if (grid.spanCount != count) grid.spanCount = count
        (adapter as? ConcatAdapter)?.adapters?.forEach { (it as? GallerySection)?.setColumns(count) }
        super.onMeasure(widthSpec, heightSpec)
    }

    companion object {
        fun columns(availableDp: Int, tv: Boolean): Int = when {
            availableDp < 260 -> 2
            tv -> (availableDp / 142).coerceIn(3, 10)
            else -> (availableDp / 101).coerceIn(3, 10)
        }
    }
}

/** Rank leads with one row when another collection follows. Preserve network order. */
internal fun gallerySections(caps: Set<String>): List<String> {
    val primary = listOf(Cap.RANK, Cap.NEW).filter { it in caps }
    if (primary.isNotEmpty()) return primary
    return listOfNotNull(listOf(Cap.CATEGORY, Cap.CALENDAR, Cap.FEED).firstOrNull { it in caps })
}

internal class GallerySection(
    private val kind: String,
    private val singleRow: Boolean,
    private val heading: Int?,
    private val retry: () -> Unit,
    private val catalogColors: CatalogColors? = null,
    private val more: (() -> Unit)? = null,
    private val openCollection: (() -> Unit)? = null,
    private val open: (Item) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var display: UiDisplay = UiDisplay()
    private val ranked = kind == Cap.RANK
    private val start = if (heading == null) 0 else 1
    private var columns = 3
    private var items = emptyList<Item>()
    private var status = R.string.state_loading
    private var tail = true
    val hasResult get() = status != R.string.state_loading || items.isNotEmpty()
    val posterCount get() = if (singleRow) minOf(items.size, columns) else items.size
    override fun getItemCount() = start + posterCount + if (tail) 1 else 0
    fun isPoster(position: Int) = position >= start && position - start < posterCount

    fun setColumns(value: Int) {
        if (value == columns) return
        val old = posterCount
        columns = value
        val new = posterCount
        if (new > old) notifyItemRangeInserted(start + old, new - old)
        if (new < old) notifyItemRangeRemoved(start + new, old - new)
    }

    fun loading() = replace(emptyList(), R.string.state_loading)
    fun failed() = replace(emptyList(), R.string.state_error)
    fun loaded(result: List<Item>) = replace(result, when (kind) {
        Cap.RANK -> R.string.discover_empty_rank
        Cap.NEW -> R.string.discover_empty_new
        else -> R.string.state_empty
    })

    private fun replace(result: List<Item>, label: Int) {
        val previous = itemCount - start
        items = result
        status = label
        tail = items.isEmpty()
        notifyItemRangeRemoved(start, previous)
        notifyItemRangeInserted(start, itemCount - start)
    }

    // The pager only appends within a route. Keep existing holders (and D-pad focus) intact.
    fun renderCatalog(state: CatalogPageState) {
        val oldCount = posterCount
        val oldTail = tail
        val oldStatus = status
        items = state.items
        status = when (state.status) {
            CatalogStatus.LOADING -> R.string.state_loading
            CatalogStatus.FAILED -> when {
                items.isNotEmpty() -> R.string.catalog_more_failed
                ranked -> R.string.catalog_rank_failed
                else -> R.string.state_error
            }
            CatalogStatus.READY -> when {
                items.isNotEmpty() -> R.string.catalog_more
                ranked -> R.string.discover_empty_rank
                else -> R.string.catalog_empty
            }
        }
        tail = items.isEmpty() || state.hasMore || state.status != CatalogStatus.READY
        val posters = posterCount
        if (posters > oldCount) notifyItemRangeInserted(start + oldCount, posters - oldCount)
        if (oldTail && !tail) notifyItemRemoved(start + posters)
        if (!oldTail && tail) notifyItemInserted(start + posters)
        if (oldTail && tail && oldStatus != status) notifyItemChanged(start + posters)
    }

    override fun getItemViewType(position: Int) = when {
        position < start -> HEADER
        isPoster(position) -> POSTER
        else -> STATUS
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val context = parent.context
        val tv = Tokens.isTv(context)
        return when (viewType) {
            POSTER -> Film(context, ranked, tv, catalogColors, display)
            HEADER -> object : RecyclerView.ViewHolder(Ui.row(context).apply {
                val label = context.getString(requireNotNull(heading))
                val title = Ui.display(context, label, if (tv) 22f else 19f, maxLines = 1)
                addView(title, Ui.lp())
                ViewCompat.setAccessibilityHeading(this, true)
                if (openCollection != null) {
                    minimumHeight = Ui.dp(context, 48)
                    contentDescription = label
                    isFocusable = true
                    addView(FpIconView(context).apply {
                        setIcon(FpIcons.chevron_right, if (tv) 26 else 22, Tokens.palette(context).accent)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, Ui.lp().apply { marginStart = Ui.dp(context, 4) })
                    setOnClickListener { openCollection.invoke() }
                    FocusHelper.attach(this, 1.025f)
                }
            }) {}
            else -> Status(context, tv, catalogColors) { if (status == R.string.catalog_more) more?.invoke() else retry() }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is Film -> holder.bind(items[position - start], position - start + 1, open)
            is Status -> holder.bind(status)
        }
    }

    private class Status(context: Context, tv: Boolean, colors: CatalogColors?, click: () -> Unit) :
        RecyclerView.ViewHolder(Ui.row(context)) {
        private val label = Ui.text(context, "", if (tv) 17f else 14f, colors?.muted ?: Tokens.palette(context).textDim).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val action = Ui.text(context, "", if (tv) 18f else 15f, colors?.accent ?: Tokens.palette(context).text,
            bold = true).apply {
            gravity = Gravity.CENTER
            minimumWidth = Ui.dp(context, 64)
            minimumHeight = Ui.dp(context, 48)
            setPadding(Ui.dp(context, 8), 0, Ui.dp(context, 8), 0)
            isFocusable = true
            setOnClickListener { click() }
            FocusHelper.attach(this)
        }
        init {
            (itemView as LinearLayout).apply {
                minimumHeight = Ui.dp(context, if (colors != null) 64 else 92)
                addView(label, Ui.lp(0, weight = 1f))
                addView(action)
            }
        }
        fun bind(status: Int) {
            val continuation = status == R.string.catalog_more
            if (continuation) label.text = "" else label.setText(status)
            action.setText(if (continuation) R.string.catalog_more else R.string.action_retry)
            action.visibility = if (status == R.string.state_loading) View.GONE else View.VISIBLE
        }
    }

    private class Film(
        private val context: Context,
        ranked: Boolean,
        private val tv: Boolean,
        colors: CatalogColors?,
        private val display: UiDisplay,
    ) : RecyclerView.ViewHolder(Ui.column(context)) {
        private val cover = FpCover(context, 6f)
        private val badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        private val durationView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (tv) 12f else 10f)
            maxLines = 1
            setPadding(Ui.dp(context, 5), Ui.dp(context, 1), Ui.dp(context, 5), Ui.dp(context, 1))
            background = Ui.rounded(context, 0xB8111318.toInt(), 4f)
            visibility = View.GONE
        }
        private val video = VideoView(context).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        private val previewLoading = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            visibility = View.GONE
        }
        private val previewHint = Ui.text(context, "预览加载中…", 9.5f, Color.WHITE, maxLines = 1).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(context, 0xA60B0F17.toInt(), 4f)
            setPadding(Ui.dp(context, 6), Ui.dp(context, 2), Ui.dp(context, 6), Ui.dp(context, 2))
            visibility = View.GONE
        }
        private var previewing = false
        private var boundId = ""
        private val number = if (ranked) Ui.display(context, "", if (tv) 36f else 27f,
            Tokens.dark.text, maxLines = 1).apply {
            setShadowLayer(Ui.dp(context, 3).toFloat(), 0f, 1f, Color.BLACK)
        } else null
        private val title = Ui.text(context, "", if (tv) 17f else 14f, colors?.text ?: Tokens.palette(context).text,
            bold = ranked, maxLines = 2)
        private val caption = Ui.text(context, "", if (tv) 14f else 12f,
            colors?.muted ?: Tokens.palette(context).textDim, maxLines = 1)
        init {
            val image = AspectRatioLayout(
                context,
                if (display.landscape()) 9f / 16f else if (ranked) 1.27f else 1.5f,
            )
            image.addView(cover, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
            image.addView(video, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
            image.addView(previewLoading, Ui.frameLp(gravity = Gravity.CENTER).apply {
                width = Ui.dp(context, 28)
                height = Ui.dp(context, 28)
            })
            image.addView(previewHint, Ui.frameLp(gravity = Gravity.CENTER).apply {
                topMargin = Ui.dp(context, 38)
            })
            image.addView(badgeRow, Ui.frameLp(gravity = Gravity.BOTTOM or Gravity.START).apply {
                marginStart = Ui.dp(context, 6)
                bottomMargin = Ui.dp(context, 6)
            })
            image.addView(durationView, Ui.frameLp(gravity = Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = Ui.dp(context, 6)
                bottomMargin = Ui.dp(context, 6)
            })
            if (number != null) {
                cover.foreground = Ui.scrim(intArrayOf(Color.TRANSPARENT, 0xE60B0F17.toInt()), floatArrayOf(.45f, 1f))
                image.addView(number, Ui.frameLp(gravity = Gravity.BOTTOM or Gravity.START).apply {
                    marginStart = Ui.dp(context, 7)
                    bottomMargin = Ui.dp(context, 4)
                })
            }
            (itemView as LinearLayout).apply {
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                isFocusable = true
                addView(image, Ui.lp(MATCH_PARENT))
                addView(title, Ui.lp(MATCH_PARENT).apply { topMargin = Ui.dp(context, 7) })
                addView(caption, Ui.lp(MATCH_PARENT).apply { topMargin = Ui.dp(context, 3) })
                FocusHelper.attach(this, 1.065f)
            }
            itemView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    if (previewing) stopPreview()
                }
            })
        }

        private fun stopPreview() {
            previewing = false
            video.stopPlayback()
            video.visibility = View.GONE
            previewLoading.visibility = View.GONE
            previewHint.visibility = View.GONE
        }

        fun bind(item: Item, rank: Int, open: (Item) -> Unit) {
            if (boundId != item.id) {
                boundId = item.id
                stopPreview()
            }
            cover.loadCover(item.cover.ifBlank { item.backdrop() })
            number?.apply {
                text = String.format(java.util.Locale.getDefault(), "%02d", rank)
                setTextColor(if (rank <= 3) Tokens.dark.accent else Tokens.dark.text)
            }
            title.text = item.title
            badgeRow.removeAllViews()
            if (display.showBadges) {
                item.badges.take(3).forEach { label ->
                    val style: BadgeStyle? = display.badgeStyles[label]
                    val bg = runCatching { Color.parseColor(style?.bg?.trim()) }.getOrDefault(defaultBadgeColor(label))
                    val fg = runCatching { Color.parseColor(style?.fg?.trim()) }.getOrDefault(Color.WHITE)
                    val chip = TextView(context).apply {
                        text = label
                        setTextColor(fg)
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (tv) 11f else 9.5f)
                        maxLines = 1
                        setPadding(Ui.dp(context, 5), Ui.dp(context, 1), Ui.dp(context, 5), Ui.dp(context, 1))
                        background = Ui.rounded(context, bg, 4f)
                    }
                    badgeRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = Ui.dp(context, 3)
                    })
                }
            }
            badgeRow.visibility = if (badgeRow.childCount > 0) View.VISIBLE else View.GONE
            val seconds = item.durationSec()
            durationView.visibility = if (display.showDuration && seconds > 0) View.VISIBLE else View.GONE
            if (display.showDuration && seconds > 0) {
                val h = seconds / 3600
                val m = (seconds % 3600) / 60
                val sec = seconds % 60
                durationView.text = if (h > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                else String.format(java.util.Locale.ROOT, "%d:%02d", m, sec)
            }
            caption.apply {
                text = item.badges.firstOrNull { it.isNotBlank() && it != item.title }.orEmpty().ifBlank { item.updatedAt }.ifBlank {
                    if (item.episodeCount > 0) context.getString(R.string.detail_episode_count, item.episodeCount)
                    else item.tags.take(2).joinToString(" / ")
                }
                visibility = if (text.isBlank()) View.GONE else View.VISIBLE
            }
            val preview = item.previewUrl()
            itemView.setOnClickListener {
                if (display.hoverPreview && preview.isNotBlank()) {
                    if (previewing) {
                        stopPreview()
                        open(item)
                    } else {
                        stopPreview()
                        previewing = true
                        video.visibility = View.VISIBLE
                        previewLoading.visibility = View.VISIBLE
                        previewHint.visibility = View.VISIBLE
                        video.setOnPreparedListener { mp ->
                            mp.setVolume(0f, 0f)
                            mp.isLooping = true
                            mp.start()
                            previewLoading.visibility = View.GONE
                            previewHint.visibility = View.GONE
                        }
                        video.setOnErrorListener { _, _, _ ->
                            stopPreview()
                            open(item)
                            true
                        }
                        video.setVideoURI(Uri.parse(preview), cn.freeplayer.mini.core.player.MediaRequestPolicy.headersFor(preview))
                    }
                } else open(item)
            }
        }

        private fun defaultBadgeColor(label: String): Int = when {
            label.contains("中文字幕") || label.contains("英文字幕") -> 0xFFB91C1C.toInt()
            label.contains("无码") -> 0xFF1D4ED8.toInt()
            else -> 0xFF334155.toInt()
        }
    }

    private companion object {
        const val HEADER = 0
        const val STATUS = 1
        const val POSTER = 2
    }
}
