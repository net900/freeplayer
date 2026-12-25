package cn.freeplayer.mini.feature.home

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.HomeTab
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

/** Observe touches without intercepting the pager, gesture detector, channel strip or action rail. */
internal class FeedRoot(context: Context) : FrameLayout(context) {
    var idle: FeedCleanController? = null
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val exploration = AccessibilityManager.TouchExplorationStateChangeListener { idle?.refresh() }
    /** Top status-bar/cutout band reserved for the system pull-down gesture. */
    var topGuardPx: Float = 0f
    var onTopGuardChanged: ((Boolean) -> Unit)? = null
    private var guardingTop = false

    fun allowsClean() = hasWindowFocus() && accessibility?.isTouchExplorationEnabled != true

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (topGuardPx > 0f && event.y < topGuardPx) {
                    guardingTop = true
                    onTopGuardChanged?.invoke(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (guardingTop) {
                    guardingTop = false
                    onTopGuardChanged?.invoke(false)
                }
            }
        }
        // Hit-test first: never reveal a live control under the finger that wakes the screen.
        val handled = super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> idle?.touch(handled)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> idle?.touch(false)
        }
        return handled
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) idle?.reveal()
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) idle?.refresh()
        return handled
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) idle?.refresh() else idle?.stop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        accessibility?.addTouchExplorationStateChangeListener(exploration)
    }

    override fun onDetachedFromWindow() {
        if (guardingTop) {
            guardingTop = false
            onTopGuardChanged?.invoke(false)
        }
        accessibility?.removeTouchExplorationStateChangeListener(exploration)
        idle?.stop()
        super.onDetachedFromWindow()
    }
}

/** Center the channels on the screen, not in the space left by Search. */
internal class FeedMasthead(
    context: Context,
    onSearch: () -> Unit,
    onBrowse: (() -> Unit)? = null,
    select: (Int) -> Unit,
) : HomeMasthead(context) {
    private val browse = onBrowse?.let { addAction(FpIcons.grid_view, context.getString(R.string.catalog_browse), it) }
    val channels = FeedChannels(context, select).also { addView(it, Ui.lp(0, weight = 1f)) }
    private val search = addAction(FpIcons.search, context.getString(R.string.nav_search), onSearch)

    fun bind(state: FeedUiState) {
        channels.bind(state)
        val hasItems = state.items.isNotEmpty()
        val showBrowse = browse != null && Cap.FEED in state.capabilities
        browse?.visibility = if (showBrowse) VISIBLE else GONE
        visibility = if (hasItems || channels.visibility == VISIBLE || showBrowse || Cap.SEARCH in state.capabilities) VISIBLE else GONE
        val showSearch = Cap.SEARCH in state.capabilities
        search.visibility = if (showSearch) VISIBLE else GONE
        val inset = if (showSearch && !showBrowse) search.layoutParams.width else 0
        val params = channels.layoutParams as LinearLayout.LayoutParams
        val end = if (!showSearch && showBrowse) search.layoutParams.width else 0
        if (params.marginStart != inset || params.marginEnd != end) {
            params.marginEnd = end
            params.marginStart = inset
            channels.layoutParams = params
        }
    }
}

/** Channels belong to the source, not the current result page. An empty channel must remain escapable. */
internal class FeedChannels(context: Context, private val select: (Int) -> Unit) : HorizontalScrollView(context) {
    private val tv = Tokens.isTv(context)
    private val row = Ui.row(context, Gravity.CENTER).apply { clipChildren = false }
    private var tabs = emptyList<HomeTab>()
    private var selectedIndex = -1

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        isFocusable = false
        addView(row, Ui.frameLp())
        visibility = GONE
    }

    var focusVideo: (() -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
            focusVideo?.invoke() == true) return true
        return super.dispatchKeyEvent(event)
    }

    fun focusSelected(): Boolean = row.getChildAt(selectedIndex)?.requestFocus() == true

    fun bind(state: FeedUiState) {
        val next = if (Cap.FEED in state.capabilities) state.tabs else emptyList()
        if (next == tabs && state.tabIndex == selectedIndex) return
        val restoreFocus = row.hasFocus()
        tabs = next
        selectedIndex = state.tabIndex
        visibility = if (tabs.isEmpty()) GONE else VISIBLE
        row.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            val selected = index == selectedIndex
            val text = Ui.text(context, tab.title, if (tv) 17f else 15f,
                Color.WHITE, bold = selected, maxLines = 1).apply {
                gravity = Gravity.CENTER
                minimumHeight = Ui.dp(context, if (tv) 56 else 48)
                minimumWidth = minimumHeight
                val pad = Ui.dp(context, if (tv) 16 else 10)
                setPadding(pad, 0, pad, 0)
                isFocusable = true
                isSelected = selected
                if (selected) background = Ui.selectionMark(context, Tokens.dark.accent)
                homeShadow()
                setOnClickListener { select(index) }
                homeFocus(1.08f)
            }
            row.addView(text, Ui.lp())
            if (selected) text.post {
                if (text.parent !== row) return@post
                if (restoreFocus) text.requestFocus()
                text.requestRectangleOnScreen(Rect(0, 0, text.width, text.height), true)
            }
        }
    }
}

/** Fade only the controls, never the player surface. Drop hit targets from the first fade frame. */
internal class FeedChrome(context: Context) : FrameLayout(context) {
    var hidden = false
        private set

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = !hidden && super.dispatchTouchEvent(event)

    fun setClean(clean: Boolean, animated: Boolean) {
        if (hidden == clean && animated) return
        hidden = clean
        animate().cancel()
        importantForAccessibility = if (clean) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        val target = if (clean) 0f else 1f
        if (animated && isAttachedToWindow && Ui.motionEnabled(context)) {
            visibility = VISIBLE
            animate().alpha(target).setDuration(if (clean) 240L else 160L).withEndAction {
                if (hidden) visibility = INVISIBLE
            }.start()
        } else {
            alpha = target
            visibility = if (clean) INVISIBLE else VISIBLE
        }
    }
}
