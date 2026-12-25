package cn.freeplayer.mini.feature.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import coil.dispose
import coil.load
import coil.size.Scale

/** Size against the content viewport, not the physical screen behind the tablet rail/TV menu. */
internal fun bannerHeight(width: Int, viewport: Int): Int = if (width < viewport) {
    minOf(width * 15 / 16, viewport * 5 / 8)
} else {
    minOf(width * 5 / 8, viewport * 3 / 4)
}

/** The stage starts at the window edge; only its action observes the top safe inset. */
internal class ShowcaseStage(context: Context, hero: ShowcaseHeroView) : FrameLayout(context) {
    init {
        visibility = GONE
        addView(hero, Ui.frameLp(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun placeSearch(search: View?, safeTop: Int, edge: Int) {
        if (search == null) return
        if (search.parent !== this) {
            (search.parent as? ViewGroup)?.removeView(search)
            val size = Ui.dp(context, 48)
            addView(search, Ui.frameLp(size, size, Gravity.TOP or Gravity.END).apply {
                topMargin = safeTop
                marginEnd = edge
            })
        } else {
            val lp = search.layoutParams as LayoutParams
            if (lp.topMargin != safeTop || lp.marginEnd != edge) {
                search.layoutParams = lp.apply { topMargin = safeTop; marginEnd = edge }
            }
        }
    }
}

/** The current photograph can move without taking the remote's focus with it. */
class ShowcaseHeroView(context: Context, private val onOpenDetail: (Item) -> Unit) : FrameLayout(context) {
    private val tv = Tokens.isTv(context)
    private val edge = Ui.dp(context, when { tv -> 48; Tokens.isTablet(context) -> 28; else -> 20 })
    private val target = Ui.dp(context, if (tv) 56 else 48)
    private var sourceItems: List<Item>? = null
    private var items: List<Item> = emptyList()
    private val itemsAdapter = HeroAdapter()
    private val pager = ViewPager2(context).apply {
        adapter = itemsAdapter
        isUserInputEnabled = !tv
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        isFocusable = false
        getChildAt(0)?.isFocusable = false
    }
    private val action = button(FpIcons.info)
    private val details = button(FpIcons.info)
    private val save = button(FpIcons.bookmark_border)
    private val strip = FrameStrip(context)
    private val arrows = Ui.row(context, Gravity.CENTER_VERTICAL or Gravity.END)
    private var resumed = false
    private var exposed = false
    private var tickPosted = false
    private var touching = false
    private var allowDetail = false
    private var play: ((Item) -> Unit)? = null
    private var favorite: ((Item) -> Unit)? = null
    private var savedIds: Set<String> = emptySet()
    private var dataSaver = false
    private val visibleArea = Rect()
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    internal var onArtworkFailure: ((Item) -> Unit)? = null
    private val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> schedule() }
    private val tick = Runnable {
        tickPosted = false
        if (canRotate()) step(1)
        schedule()
    }

    init {
        visibility = GONE
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val controls = Ui.row(context, Gravity.CENTER_VERTICAL or Gravity.START).apply {
            clipChildren = false
            clipToPadding = false
            setPaddingRelative(edge - Ui.dp(context, if (tv) 0 else 10), 0, edge,
                Ui.dp(context, if (tv) 20 else 10))
        }
        action.setOnClickListener {
            val item = items.getOrNull(pager.currentItem) ?: return@setOnClickListener
            val open = play
            if (open != null) open(item) else if (allowDetail) onOpenDetail(item)
        }
        save.setOnClickListener { items.getOrNull(pager.currentItem)?.let { item -> favorite?.invoke(item) } }
        controls.addView(action, Ui.lp(target, target))
        details.setOnClickListener {
            if (allowDetail) items.getOrNull(pager.currentItem)?.let(onOpenDetail)
        }
        controls.addView(details, Ui.lp(target, target))
        controls.addView(save, Ui.lp(target, target))
        if (tv) {
            arrows.clipChildren = false
            for (delta in intArrayOf(-1, 1)) arrows.addView(arrow(delta), Ui.lp(target, target))
            controls.addView(arrows, Ui.lp(0, weight = 1f))
        }
        addView(controls, Ui.frameLp(LayoutParams.MATCH_PARENT, gravity = Gravity.BOTTOM))
        addView(strip, Ui.frameLp(Ui.dp(context, if (tv) 94 else 68), Ui.dp(context, 3),
            Gravity.BOTTOM or (if (tv) Gravity.START else Gravity.END)).apply {
            bottomMargin = Ui.dp(context, if (tv) 15 else 32)
            if (tv) marginStart = edge else marginEnd = edge
        })
        syncControls(0)
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateExposure() }
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                syncControls(position)
                schedule()
            }
            override fun onPageScrollStateChanged(state: Int) {
                schedule()
            }
        })
    }

    private fun button(code: String) = FpIconButton(context, code, if (tv) 56 else 48).apply {
        background = null
        setTint(Color.WHITE)
        icon.homeShadow()
        if (tv) homeFocus(1.2f)
    }

    private fun arrow(direction: Int) = button(if (direction < 0) FpIcons.arrow_back else FpIcons.arrow_forward).apply {
        contentDescription = context.getString(if (direction < 0) R.string.showcase_prev else R.string.showcase_next)
        setOnClickListener { step(direction) }
    }

    fun setItems(
        sourceItems: List<Item>, canOpenDetail: Boolean, savingData: Boolean = false,
        onPlay: ((Item) -> Unit)? = null, onFavorite: ((Item) -> Unit)? = null,
    ) {
        val next = if (this.sourceItems === sourceItems) items else catalogBanners(sourceItems)
        this.sourceItems = sourceItems
        val artworkChanged = items != next
        val detailChanged = allowDetail != canOpenDetail
        val changed = artworkChanged || detailChanged || (play == null) != (onPlay == null) ||
            (favorite == null) != (onFavorite == null)
        val selectedId = items.getOrNull(pager.currentItem)?.id
        items = next
        allowDetail = canOpenDetail
        play = onPlay
        favorite = onFavorite
        visibility = if (next.isEmpty()) GONE else VISIBLE
        pager.isUserInputEnabled = !tv && next.size > 1
        if (dataSaver != savingData) {
            dataSaver = savingData
            (pager.getChildAt(0) as RecyclerView).layoutManager?.isItemPrefetchEnabled = !savingData
        }
        if (artworkChanged || detailChanged) {
            itemsAdapter.notifyDataSetChanged()
            val position = next.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
            if (next.isNotEmpty()) pager.setCurrentItem(position, false)
        }
        if (changed) syncControls(pager.currentItem)
        updateExposure()
    }

    fun setSaved(ids: Set<String>) {
        if (savedIds == ids) return
        savedIds = ids
        syncControls(pager.currentItem)
    }

    private fun syncControls(position: Int) {
        val item = items.getOrNull(position)
        val playable = play != null
        action.visibility = if ((playable || allowDetail) && item != null) VISIBLE else GONE
        details.visibility = if (playable && allowDetail && item != null) VISIBLE else GONE
        save.visibility = if (item != null && favorite != null) VISIBLE else GONE
        strip.visibility = if (items.size > 1) VISIBLE else GONE
        arrows.visibility = strip.visibility
        if (item == null) return
        action.setIcon(if (playable) FpIcons.play_arrow else FpIcons.info)
        action.contentDescription = context.getString(
            if (playable) R.string.showcase_play_item else R.string.fp_home_item_details, item.title)
        details.contentDescription = context.getString(R.string.fp_home_item_details, item.title)
        val saved = item.id in savedIds
        save.isSelected = saved
        save.setIcon(if (saved) FpIcons.bookmark else FpIcons.bookmark_border)
        save.contentDescription = context.getString(if (saved) R.string.detail_favorited else R.string.fp_home_save)
        if (items.size > 1) {
            strip.contentDescription = context.getString(R.string.showcase_page_indicator, position + 1, items.size)
            strip.select(position, items.size)
        }
    }

    fun setResumed(value: Boolean) {
        resumed = value
        if (!value) touching = false
        updateExposure()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touching = true
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> touching = false
        }
        val handled = super.dispatchTouchEvent(event)
        if (!handled) touching = false
        if (event.actionMasked != MotionEvent.ACTION_MOVE) schedule()
        return handled
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        updateExposure()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        touching = false
        exposed = false
        schedule()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        schedule()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateExposure()
    }

    internal fun updateExposure() {
        val visible = resumed && items.size > 1 && !dataSaver && isShown && height > 0 &&
            getLocalVisibleRect(visibleArea) && visibleArea.height() * 10 >= height * 7
        if (exposed == visible) return
        exposed = visible
        schedule()
    }

    private fun canRotate() = exposed && !touching && isAttachedToWindow && hasWindowFocus() && !hasFocus() &&
        pager.scrollState == ViewPager2.SCROLL_STATE_IDLE && accessibility?.isTouchExplorationEnabled != true &&
        Ui.motionEnabled(context)

    private fun schedule() {
        if (canRotate()) {
            if (!tickPosted) tickPosted = postDelayed(tick, 6_000L)
        } else if (tickPosted) {
            removeCallbacks(tick)
            tickPosted = false
        }
    }

    private fun step(delta: Int) {
        if (items.size < 2 || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
        val target = (pager.currentItem + delta + items.size) % items.size
        val adjacent = kotlin.math.abs(target - pager.currentItem) == 1
        pager.setCurrentItem(target, adjacent && Ui.motionEnabled(context))
    }

    private inner class HeroAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(HeroPage(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        })
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.page.bind(item, if (allowDetail) onOpenDetail else null) {
                // Coil may complete synchronously during RecyclerView layout. Don't mutate its adapter there.
                post { if (isAttachedToWindow && items.any { it === item }) onArtworkFailure?.invoke(item) }
            }
        }
        override fun onViewRecycled(holder: Holder) = holder.page.clear()
    }

    private class Holder(val page: HeroPage) : RecyclerView.ViewHolder(page)
}

private class FrameStrip(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var selected = 0
    private var count = 0

    fun select(index: Int, size: Int) {
        if (count == size && selected == index) return
        count = size
        selected = index
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val unit = (width - h * (count - 1)) / (count + 1)
        var x = 0f
        for (i in 0 until count) {
            val end = x + if (i == selected) unit * 2 else unit
            paint.color = if (i == selected) Tokens.dark.accent else 0x55FFFFFF
            canvas.drawRoundRect(x, 0f, end, h, h / 2, h / 2, paint)
            x = end + h
        }
    }
}

private class HeroPage(context: Context) : FrameLayout(context) {
    private val tv = Tokens.isTv(context)
    private val edge = Ui.dp(context, when { tv -> 48; Tokens.isTablet(context) -> 28; else -> 20 })
    private val artwork = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        contentDescription = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val scrim = CinemaFade(context)
    private val copy = Ui.column(context)
    private val title = Ui.display(context, "", when { tv -> 34f; Tokens.isTablet(context) -> 29f; else -> 27f },
        Tokens.dark.text, maxLines = 2).apply { homeShadow() }
    private val meta = Ui.text(context, "", if (tv) 17f else 14f, Tokens.dark.textDim, maxLines = 1)

    init {
        background = Ui.atmosphere(context, Tokens.dark)
        addView(artwork, Ui.frameLp(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.TOP))
        addView(scrim)
        copy.addView(title, Ui.lp(LayoutParams.MATCH_PARENT))
        copy.addView(meta, Ui.lp(LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 5) })
        addView(copy, Ui.frameLp(LayoutParams.MATCH_PARENT, gravity = Gravity.BOTTOM or Gravity.START).apply {
            marginStart = edge
            marginEnd = edge
            bottomMargin = Ui.dp(context, if (tv) 84 else 62)
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val showMeta = h >= Ui.dp(context, if (tv) 220 else 240) && meta.text.isNotBlank()
        meta.visibility = if (showMeta) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(item: Item, onOpen: ((Item) -> Unit)?, unavailable: () -> Unit) {
        artwork.load(item.bannerUrl()) {
            scale(Scale.FILL)
            crossfade(false)
            listener(
                onError = { _, _ -> unavailable() },
                onSuccess = { _, result ->
                    val image = result.drawable
                    if (!isLandscapeBanner(image.intrinsicWidth, image.intrinsicHeight)) {
                        artwork.setImageDrawable(null)
                        unavailable()
                    }
                },
            )
        }
        title.text = item.title
        meta.text = homeMetadata(context, item)
        setOnClickListener(if (onOpen == null) null else OnClickListener { onOpen(item) })
        isClickable = onOpen != null
        isFocusable = false
    }

    fun clear() {
        artwork.dispose()
        artwork.setImageDrawable(null)
    }
}

/** Edge gradients are rebuilt on a layout change, never while the pager is moving. */
private class CinemaFade(context: Context) : View(context) {
    private val depth = Paint()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        val ink = Tokens.dark.bg
        val clear = Ui.withAlpha(ink, 0)
        // Keep the middle of the frame clear. Anchor controls at the top and programme
        // copy at the bottom without introducing a padded strip or sampling the still.
        depth.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(Ui.withAlpha(ink, 144), clear, clear, Ui.withAlpha(ink, 174), ink),
            floatArrayOf(0f, .22f, .40f, .74f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), depth)
    }
}
