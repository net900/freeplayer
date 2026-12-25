@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.feature.home

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.WindowInsetsCompat
import androidx.media3.ui.PlayerView
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.player.FeedSpeedLock
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpToast
import coil.dispose
import coil.load
import kotlin.math.abs
import kotlin.math.hypot

private val heartRed = 0xFFFF3655.toInt()
private val updateEpisodeBadge = Regex("(?:更新[至到]|连载至)\\s*(?:第\\s*)?(\\d+)\\s*集")

internal fun feedWatchLabel(context: Context, item: Item): String {
    val finished = item.extraString("finished").trim().lowercase()
    val ongoing = finished == "false" || finished == "0"
    // A source's update badge reports the released episode; the preview's vid
    // or episode_index describes only this card, not how many episodes exist.
    val updated = if (finished == "true" || finished == "1") null else {
        item.badges.firstNotNullOfOrNull { badge ->
            updateEpisodeBadge.matchEntire(badge.trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        } ?: item.episodeCount.takeIf { ongoing && it > 0 }
    }
    return when {
        updated != null -> {
            val episode = context.getString(R.string.feed_episode, updated)
            context.getString(R.string.detail_updated, episode) + "  " + context.getString(R.string.fp_feed_watch)
        }
        item.episodeCount > 0 -> context.getString(R.string.fp_feed_watch_count, item.episodeCount)
        else -> context.getString(R.string.fp_feed_watch)
    }
}

/** Presentation only. The controller owns the prepared players and their surfaces. */
class FeedPageView(context: Context) : FrameLayout(context) {
    interface Actions {
        fun onPlay(item: Item, position: Int)
        fun onDetail(item: Item, position: Int)
        fun onLike(item: Item)
        fun onFavorite(item: Item)
        fun onComment(item: Item)
        fun onRetry(position: Int)
        fun onTogglePlay(position: Int)
        fun onDoubleTapLike(item: Item)
        fun onSpeedLockChanged(locked: Boolean)
        fun onSynopsisChanged() = Unit
    }

    private val tv = Tokens.isTv(context)
    private val short = !tv && resources.configuration.screenHeightDp < 660
    private val edge = Ui.dp(context, if (tv) 48 else 18)
    val playerView = LayoutInflater.from(context).inflate(R.layout.view_fp_player, this, false) as PlayerView
    private val preview = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = GONE
    }
    private val gestureLayer = View(context)
    private val chrome = FeedChrome(context)
    private var normalTrackMargin = 0
    private val bottom = Ui.column(context)
    private val rail = Ui.column(context)
    private val railViewport = object : ScrollView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && rail.height > height) {
                parent.requestDisallowInterceptTouchEvent(true)
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        isFocusable = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(rail, Ui.frameLp())
    }
    private val title = Ui.display(context, "", when { tv -> 32f; short || resources.configuration.screenWidthDp < 360 -> 17f; else -> 18f },
        Color.WHITE, maxLines = if (!tv && resources.configuration.screenHeightDp < 400) 1 else 2)
    private val watch = Ui.text(context, "", if (tv) 18f else 14f, Color.WHITE, bold = true, maxLines = 1)
    private val detailClick = OnClickListener {
        if (current) item?.let { actions?.onDetail(it, position) }
    }
    private val playClick = OnClickListener {
        if (current) item?.let { actions?.onPlay(it, position) }
    }
    private var expanded = false
    private val synopsis = Ui.text(context, "", if (tv) 17f else 13f, Color.WHITE, maxLines = 2)
    private val expand = Ui.text(context, context.getString(R.string.fp_feed_expand), if (tv) 17f else 13f,
        Color.WHITE, bold = true, maxLines = 1)
    private val synopsisViewport = object : ScrollView(context) {
        private val limit = Ui.dp(context, if (short) 106 else 148)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, if (MeasureSpec.getSize(heightMeasureSpec) > limit) cap else heightMeasureSpec)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && expanded && synopsis.height > height) {
                parent.requestDisallowInterceptTouchEvent(true)
            }
            return super.dispatchTouchEvent(event)
        }
    }
    private val progressLine = View(context).apply {
        setBackgroundColor(Color.WHITE)
        pivotX = 0f
        scaleX = 0f
    }
    private val progressWrap = FrameLayout(context)
    private val loading = Ui.text(context, "", 13f, Color.WHITE, maxLines = 1)
    private val playBadge = FpIconView(context)
    private val errorBox = Ui.column(context)
    private val errorText = Ui.text(context, "", 14f, Color.WHITE, maxLines = 3)
    private val errorButton = HomeAction(context, FpIcons.refresh, context.getString(R.string.action_retry))
    private val likeBurst = FpIconView(context).apply {
        setIcon(FpIcons.favorite, 64, heartRed)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }
    private val speedHud = Ui.text(context, "", 13f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        homeShadow()
        setPadding(Ui.dp(context, 14), Ui.dp(context, 7), Ui.dp(context, 14), Ui.dp(context, 7))
        visibility = GONE
    }
    private val likeButton = FeedActionButton(context, FpIcons.favorite_border, R.string.fp_home_like)
    private val favoriteButton = FeedActionButton(context, FpIcons.star_border, R.string.fp_home_save)
    private val commentButton = FeedActionButton(context, FpIcons.comment, R.string.fp_home_comments)
    private var actions: Actions? = null
    private var item: Item? = null
    var itemId: String = ""
        private set
    private var pageCapabilities: Set<String> = emptySet()
    private var position = 0
    private var current = false
    private var playbackReady = false
    private var frameRendered = false
    private var canLike = false
    private var localLike = false
    private fun baseSpeed(): Float = FeedSpeedLock.speed(
        MiniApp.container(context.applicationContext as Application).settings.settings.value.defaultSpeed,
    )
    private var holdingSpeed = false
    private var speedGestureHandled = false
    private var suppressTap = false
    private var downX = 0f
    private var downY = 0f
    private val main = Handler(Looper.getMainLooper())
    private var waiting = false
    private val showLoading = Runnable {
        if (waiting && current && isAttachedToWindow) loading.visibility = VISIBLE
    }
    private val showPreview = Runnable {
        val url = item?.cover.orEmpty()
        if (!current || frameRendered || url.isBlank() || !isAttachedToWindow) return@Runnable
        // Only the settled cold card needs artwork, never the decoder look-ahead window.
        preview.visibility = VISIBLE
        preview.load(url) {
            val metrics = resources.displayMetrics
            val width = this@FeedPageView.width.takeIf { it > 0 } ?: metrics.widthPixels
            val height = this@FeedPageView.height.takeIf { it > 0 } ?: metrics.heightPixels
            size(width.coerceIn(1, 480), height.coerceIn(1, 854))
            crossfade(false)
        }
    }
    private val startHold = Runnable {
        val player = playerView.player ?: return@Runnable
        if (!player.isPlaying || holdingSpeed) return@Runnable
        player.setPlaybackSpeed(2f)
        holdingSpeed = true
        speedGestureHandled = false
        suppressTap = true
        speedHud.text = context.getString(if (FeedSpeedLock.locked) R.string.speed_locked_hint else R.string.speed_hold_hint)
        speedHud.visibility = VISIBLE
        gestureLayer.parent?.requestDisallowInterceptTouchEvent(true)
    }

    init {
        setBackgroundColor(Color.BLACK)
        addView(playerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        playerView.setShutterBackgroundColor(Color.BLACK)
        playerView.setKeepContentOnPlayerReset(false)
        addView(preview)
        addView(gestureLayer)
        addView(chrome)
        chrome.addView(View(context).apply {
            background = Ui.scrim(intArrayOf(Color.TRANSPARENT, 0x5C000000, 0x75000000))
        }, LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, if (short) 246 else 300), Gravity.BOTTOM))
        addView(likeBurst, LayoutParams(Ui.dp(context, 96), Ui.dp(context, 96), Gravity.CENTER))
        addView(speedHud, Ui.frameLp(gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        buildBottom()
        buildRail()
        buildFeedback()
        setupGestures()
        applySafeArea(0, 0, 0, 0)
        setOnApplyWindowInsetsListener { _, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            applySafeArea(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun buildBottom() {
        bottom.clipChildren = false
        title.minimumHeight = Ui.dp(context, if (tv) 56 else 48)
        title.homeShadow()
        title.homeFocus(1.02f)
        bottom.addView(title, Ui.lp(LayoutParams.MATCH_PARENT))
        synopsis.homeShadow()
        synopsisViewport.apply {
            isFocusable = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(synopsis, Ui.frameLp(LayoutParams.MATCH_PARENT))
        }
        bottom.addView(synopsisViewport, Ui.lp(LayoutParams.MATCH_PARENT, weight = 1f))
        val toggleSynopsis = OnClickListener {
            setExpanded(!expanded)
            actions?.onSynopsisChanged()
        }
        expand.apply {
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(context, if (tv) 56 else 48)
            minimumWidth = minimumHeight
            homeShadow()
            homeFocus()
            isFocusable = true
            setOnClickListener(toggleSynopsis)
        }
        synopsis.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val layout = synopsis.layout ?: return@addOnLayoutChangeListener
            val last = layout.lineCount - 1
            val clipped = layout.lineCount > 2 || (last >= 0 &&
                (layout.getEllipsisCount(last) > 0 || layout.getLineEnd(last) < synopsis.text.length))
            expand.visibility = if (expanded || clipped) VISIBLE else GONE
            synopsis.isClickable = expand.visibility == VISIBLE
        }
        synopsis.setOnClickListener(toggleSynopsis)
        watch.minimumHeight = title.minimumHeight
        watch.homeShadow()
        watch.homeFocus(1.04f)
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            watch, if (tv) 15 else 12, if (tv) 18 else 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
        )
        bottom.addView(Ui.row(context).apply {
            addView(watch, Ui.lp(0, weight = 1f))
            addView(expand, Ui.lp())
        }, Ui.lp(LayoutParams.MATCH_PARENT))
        chrome.addView(bottom, Ui.frameLp(LayoutParams.MATCH_PARENT, gravity = Gravity.BOTTOM or Gravity.START))
        progressWrap.setBackgroundColor(0x35FFFFFF)
        progressWrap.addView(progressLine)
        progressWrap.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(progressWrap, LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, .75f).coerceAtLeast(1), Gravity.BOTTOM))
    }

    private fun setExpanded(value: Boolean) {
        if (expanded == value) return
        expanded = value
        synopsis.maxLines = if (value) Int.MAX_VALUE else 2
        synopsis.ellipsize = if (value) null else android.text.TextUtils.TruncateAt.END
        synopsisViewport.scrollTo(0, 0)
        synopsisViewport.isFocusable = value
        expand.setText(if (value) R.string.fp_feed_collapse else R.string.fp_feed_expand)
    }

    private fun buildRail() {
        rail.clipChildren = false
        val rowHeight = when { tv && resources.configuration.screenHeightDp >= 600 -> 70; tv -> 56; short -> 54; else -> 64 }
        listOf(likeButton, favoriteButton, commentButton).forEach { button ->
            rail.addView(button, Ui.lp(Ui.dp(context, if (tv) 76 else 52), Ui.dp(context, rowHeight)))
        }
        likeButton.setOnClickListener { item?.let { actions?.onLike(it) } }
        favoriteButton.setOnClickListener { item?.let { actions?.onFavorite(it) } }
        commentButton.setOnClickListener { item?.let { actions?.onComment(it) } }
        chrome.addView(railViewport, Ui.frameLp(gravity = Gravity.END or Gravity.BOTTOM))
    }

    fun focusActions(returnToVideo: () -> Unit): Boolean {
        for (i in 0 until rail.childCount) {
            val button = rail.getChildAt(i)
            button.setOnKeyListener { _, key, event ->
                if (key != KeyEvent.KEYCODE_DPAD_LEFT || event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                returnToVideo()
                true
            }
        }
        return rail.requestFocus()
    }

    fun focusPlayback(): Boolean = when {
        errorBox.visibility == VISIBLE -> errorButton.requestFocus()
        watch.visibility == VISIBLE -> watch.requestFocus()
        title.isFocusable -> title.requestFocus()
        else -> false
    }

    private fun buildFeedback() {
        loading.homeShadow()
        loading.visibility = GONE
        chrome.addView(loading, Ui.frameLp(gravity = Gravity.CENTER))
        playBadge.setIcon(FpIcons.play_arrow, 30, Color.WHITE)
        playBadge.homeShadow()
        playBadge.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        playBadge.visibility = GONE
        chrome.addView(playBadge, LayoutParams(Ui.dp(context, 48), Ui.dp(context, 48), Gravity.CENTER))
        errorBox.gravity = Gravity.CENTER
        val pad = Ui.dp(context, 16)
        errorBox.setPadding(pad, pad, pad, pad)
        errorText.homeShadow()
        errorText.gravity = Gravity.CENTER
        errorButton.setOnClickListener { actions?.onRetry(position) }
        errorBox.addView(errorText)
        errorBox.addView(errorButton, Ui.lp().apply { topMargin = Ui.dp(context, 10) })
        errorBox.visibility = GONE
        chrome.addView(errorBox, Ui.frameLp(Ui.dp(context, if (short) 210 else 248), gravity = Gravity.CENTER))
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        gestureLayer.contentDescription = context.getString(R.string.fp_home_toggle)
        gestureLayer.setOnClickListener { if (current) actions?.onTogglePlay(position) }
        gestureLayer.isFocusable = false
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!suppressTap && current && gestureLayer.isClickable) gestureLayer.performClick()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!canLike || !current) return false
                item?.let { actions?.onDoubleTapLike(it) }
                burstLike()
                return true
            }
        })
        gestureLayer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    // The root restores controls only after this DOWN has been dispatched.
                    // Remember its origin until GestureDetector confirms a single (not double) tap.
                    suppressTap = chrome.hidden
                    main.removeCallbacks(startHold)
                    main.postDelayed(startHold, 300)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.y - downY
                    if (!holdingSpeed && hypot(event.x - downX, dy) > Ui.dp(context, 28)) {
                        main.removeCallbacks(startHold)
                    } else if (holdingSpeed && !speedGestureHandled && abs(dy) > Ui.dp(context, 36)) {
                        speedGestureHandled = true
                        speedHud.text = context.getString(if (FeedSpeedLock.locked) R.string.speed_release_unlock else R.string.speed_release_lock)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(startHold)
                    if (holdingSpeed && speedGestureHandled && event.actionMasked == MotionEvent.ACTION_UP) {
                        val next = !FeedSpeedLock.locked
                        FeedSpeedLock.locked = next
                        playerView.player?.setPlaybackSpeed(baseSpeed())
                        actions?.onSpeedLockChanged(next)
                        speedHud.text = context.getString(if (next) R.string.speed_locked_toast else R.string.speed_unlocked_toast)
                        FpToast.show(context, speedHud.text.toString())
                        holdingSpeed = false
                        speedGestureHandled = false
                        gestureLayer.parent?.requestDisallowInterceptTouchEvent(false)
                        main.postDelayed({ if (!holdingSpeed) speedHud.visibility = GONE }, 1_600)
                    } else {
                        restoreSpeed()
                    }
                }
            }
            detector.onTouchEvent(event)
            true
        }
    }

    private fun restoreSpeed() {
        if (holdingSpeed) {
            playerView.player?.setPlaybackSpeed(baseSpeed())
            holdingSpeed = false
            gestureLayer.parent?.requestDisallowInterceptTouchEvent(false)
        }
        speedGestureHandled = false
        speedHud.visibility = GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
        if (current && !frameRendered) schedulePreview()
        if (current && waiting) scheduleLoading()
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacksAndMessages(null)
        hidePreview()
        restoreSpeed()
        super.onDetachedFromWindow()
    }

    private fun applySafeArea(left: Int, top: Int, right: Int, nav: Int) {
        normalTrackMargin = nav + Ui.dp(context, if (tv) 48 else 76)
        val baseline = normalTrackMargin + Ui.dp(context, 6)
        (progressWrap.layoutParams as LayoutParams).apply {
            setMargins(left, 0, right, if (chrome.hidden) 0 else normalTrackMargin)
            progressWrap.layoutParams = this
        }
        (bottom.layoutParams as LayoutParams).apply {
            width = if (tv) Ui.dp(context, (resources.configuration.screenWidthDp * .42f).toInt()) else LayoutParams.MATCH_PARENT
            setMargins(left + edge, top + Ui.dp(context, if (tv) 112 else 64), right + Ui.dp(context, if (tv) 150 else 84), baseline)
            bottom.layoutParams = this
        }
        (railViewport.layoutParams as LayoutParams).apply {
            setMargins(0, top + Ui.dp(context, if (tv) 120 else 72), right + Ui.dp(context, if (tv) 48 else 10), baseline)
            railViewport.layoutParams = this
        }
        (speedHud.layoutParams as LayoutParams).apply {
            topMargin = top + Ui.dp(context, if (tv) 120 else 72)
            speedHud.layoutParams = this
        }
    }

    fun bind(item: Item, position: Int, actions: Actions, capabilities: Set<String>, liked: Boolean,
             favorited: Boolean, current: Boolean) {
        cancelGesture()
        this.item = item
        this.itemId = item.id
        this.position = position
        this.actions = actions
        pageCapabilities = capabilities
        val playable = Cap.PLAY in capabilities
        title.text = item.title
        val hasDetail = Cap.DETAIL in capabilities
        title.contentDescription = titleDescription(item, playable, hasDetail)
        watch.text = feedWatchLabel(context, item)
        watch.visibility = if (playable) VISIBLE else GONE
        title.setOnClickListener(when {
            hasDetail -> detailClick
            playable -> playClick
            else -> null
        })
        title.isClickable = hasDetail || playable
        title.isFocusable = title.isClickable
        watch.setOnClickListener(if (playable) playClick else null)
        watch.isClickable = playable
        watch.isFocusable = playable
        gestureLayer.isClickable = playable
        gestureLayer.importantForAccessibility = if (playable) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO
        setClean(false, showProgress = true, animated = false)
        setPaused(false)
        setExpanded(false)
        val description = item.description.ifBlank { item.extraString("description") }.trim()
        synopsis.text = description
        synopsisViewport.visibility = if (description.isBlank() || description == item.title) GONE else VISIBLE
        if (synopsisViewport.visibility == GONE) expand.visibility = GONE
        localLike = Cap.localFeedLikes(capabilities)
        canLike = localLike || Cap.LIKE in capabilities
        likeButton.visibility = if (canLike) VISIBLE else GONE
        commentButton.visibility = if (Cap.COMMENTS in capabilities) VISIBLE else GONE
        setLiked(liked)
        setFavorited(favorited)
        setCounts(FeedCounts.inline(item))
        playerView.player = null
        playbackReady = false
        frameRendered = false
        hidePreview()
        setError(null)
        setLoading(false)
        setLoading(playable)
        setProgress(0, 0)
        setCurrent(current)
    }

    /** Metadata refresh for the same card: keep the player, position and loading state. */
    fun updateItem(item: Item) {
        if (this.item === item) return
        val previousId = this.itemId
        this.item = item
        this.itemId = item.id
        if (previousId != item.id) return
        if (title.text.toString() != item.title) {
            title.text = item.title
            title.contentDescription = titleDescription(
                item,
                Cap.PLAY in pageCapabilities,
                Cap.DETAIL in pageCapabilities,
            )
        }
        val watchLabel = feedWatchLabel(context, item)
        if (watch.text.toString() != watchLabel) watch.text = watchLabel
        val description = item.description.ifBlank { item.extraString("description") }.trim()
        if (synopsis.text.toString() != description) {
            synopsis.text = description
            val show = description.isNotBlank() && description != item.title
            synopsisViewport.visibility = if (show) VISIBLE else GONE
            if (!show) expand.visibility = GONE
        }
        if (!localLike) setCounts(FeedCounts.inline(item))
    }

    private fun titleDescription(item: Item, playable: Boolean, hasDetail: Boolean): String = when {
        hasDetail -> context.getString(R.string.fp_home_item_details, item.title)
        playable -> context.getString(R.string.fp_feed_play_title, item.title)
        else -> item.title
    }

    fun setCurrent(selected: Boolean) {
        if (current && !selected) {
            setExpanded(false)
            cancelGesture()
            setClean(false, showProgress = true, animated = false)
        }
        val changed = current != selected
        current = selected
        if (!selected) {
            hidePreview()
            hideLoading()
        } else {
            if (!frameRendered) schedulePreview()
            if (changed && waiting) scheduleLoading()
        }
    }

    private fun schedulePreview() {
        main.removeCallbacks(showPreview)
        if (preview.visibility == VISIBLE) return
        // Cold cards request their sized poster immediately. An attached warm
        // player gets a short grace window to avoid a poster flash or request.
        main.postDelayed(showPreview, if (playerView.player == null) 0L else 180L)
    }

    private fun hidePreview() {
        main.removeCallbacks(showPreview)
        if (preview.visibility == GONE) return
        preview.dispose()
        preview.setImageDrawable(null)
        preview.visibility = GONE
    }

    internal fun canClean(): Boolean = current && playbackReady && frameRendered && !holdingSpeed && !expanded &&
        playBadge.visibility != VISIBLE && errorBox.visibility != VISIBLE && loading.visibility != VISIBLE &&
        playerView.player?.isPlaying == true

    internal fun setClean(clean: Boolean, showProgress: Boolean, animated: Boolean = true) {
        chrome.setClean(clean, animated)
        gestureLayer.contentDescription = context.getString(if (clean) R.string.fp_feed_reveal else R.string.fp_home_toggle)
        progressWrap.visibility = if (!gestureLayer.isClickable || (clean && !showProgress)) INVISIBLE else VISIBLE
        val params = progressWrap.layoutParams as LayoutParams
        val margin = if (clean) 0 else normalTrackMargin
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            progressWrap.layoutParams = params
        }
    }

    internal fun cancelGesture() {
        main.removeCallbacks(startHold)
        suppressTap = true
        restoreSpeed()
        likeBurst.animate().cancel()
        likeBurst.visibility = GONE
    }

    private fun hideLoading() {
        main.removeCallbacks(showLoading)
        loading.visibility = GONE
    }

    private fun scheduleLoading() {
        main.removeCallbacks(showLoading)
        if (current && isAttachedToWindow && loading.visibility != VISIBLE) main.postDelayed(showLoading, 450L)
    }

    fun setLoading(value: Boolean, text: String = context.getString(R.string.state_loading)) {
        if (value) {
            loading.text = text
            if (!waiting) scheduleLoading()
            playbackReady = false
            playBadge.visibility = GONE
            errorBox.visibility = GONE
        } else hideLoading()
        waiting = value
    }

    fun setError(message: String?) {
        if (message == null) {
            errorBox.visibility = GONE
        } else {
            playBadge.visibility = GONE
            errorText.text = message
            errorBox.visibility = VISIBLE
            setLoading(false)
        }
    }

    fun setReady() {
        playbackReady = true
        setError(null)
        if (frameRendered) setLoading(false)
    }

    fun setFirstFrameRendered(rendered: Boolean) {
        frameRendered = rendered
        if (rendered) {
            hidePreview()
            if (playbackReady) setLoading(false)
        } else if (current) {
            schedulePreview()
        }
    }

    fun setPlaying(value: Boolean) {
        if (value) setPaused(false)
    }

    fun setPaused(value: Boolean) {
        playBadge.visibility = if (value) VISIBLE else GONE
        if (value && playerView.player == null) {
            playbackReady = false
            setFirstFrameRendered(false)
        }
    }

    private fun burstLike() {
        if (!Ui.motionEnabled(context)) return
        likeBurst.animate().cancel()
        likeBurst.visibility = VISIBLE
        likeBurst.alpha = 0f
        likeBurst.scaleX = .55f
        likeBurst.scaleY = .55f
        likeBurst.animate().alpha(1f).scaleX(1.15f).scaleY(1.15f).setDuration(150).withEndAction {
            likeBurst.animate().alpha(0f).scaleX(1.35f).scaleY(1.35f).setDuration(190)
                .withEndAction { likeBurst.visibility = GONE }.start()
        }.start()
    }

    fun setCounts(counts: FeedCounts? = null) {
        val actual = counts ?: item?.let { FeedCounts.inline(it) } ?: FeedCounts()
        if (localLike) likeButton.setLabel(context.getString(R.string.fp_feed_local_like))
        else likeButton.setCount(actual.likes)
        favoriteButton.setCount(actual.favorites)
        // A zero here is usually a missing detail-payload metric, not proof the
        // item has no comments; hide it instead of contradicting the sheet.
        commentButton.setCount(actual.comments?.takeIf { it > 0 })
    }

    fun setLiked(value: Boolean) = likeButton.setActive(value, if (value) FpIcons.favorite else FpIcons.favorite_border)
    fun setFavoriteAvailable(available: Boolean) {
        favoriteButton.visibility = if (available) VISIBLE else GONE
    }

    fun setFavorited(value: Boolean) = favoriteButton.setActive(value, if (value) FpIcons.star else FpIcons.star_border)

    private var lastPositionMs = 0L
    val playbackPositionMs: Long get() = (playerView.player?.currentPosition ?: lastPositionMs).coerceAtLeast(0L)

    fun setProgress(positionMs: Long, durationMs: Long) {
        lastPositionMs = positionMs
        progressLine.scaleX = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }
}

private class FeedActionButton(context: Context, icon: String, private val label: Int) : LinearLayout(context) {
    private val tv = Tokens.isTv(context)
    private val size = if (tv) 30 else 28
    private val glyph = FpIconView(context).apply {
        homeShadow()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val caption = Ui.text(context, context.getString(label), if (tv) 14f else 12f, Color.WHITE,
        maxLines = 1).apply {
        gravity = Gravity.CENTER
        homeShadow()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            this, if (tv) 11 else 9, if (tv) 14 else 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
        )
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isFocusable = true
        contentDescription = context.getString(label)
        val box = Ui.dp(context, size + 4)
        addView(glyph, Ui.lp(box, box))
        addView(caption, Ui.lp(LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 2) })
        setActive(false, icon)
        homeFocus(1.12f)
    }

    fun setActive(value: Boolean, icon: String) {
        isSelected = value
        glyph.setIcon(icon, size, if (value && icon == FpIcons.favorite) heartRed else Color.WHITE)
    }

    fun setLabel(text: String) {
        caption.text = text
        contentDescription = if (text == context.getString(label)) text else "${context.getString(label)} $text"
    }

    fun setCount(count: Long?) {
        val chinese = resources.configuration.locales[0].language == "zh"
        val small = if (chinese) 10_000 else 1_000
        val large = if (chinese) 100_000_000 else 1_000_000
        setLabel(when {
            count == null -> context.getString(label)
            count >= large -> context.getString(R.string.fp_home_count_large, count.toDouble() / large)
            count >= small -> context.getString(R.string.fp_home_count_small, count.toDouble() / small)
            else -> count.toString()
        })
    }
}
