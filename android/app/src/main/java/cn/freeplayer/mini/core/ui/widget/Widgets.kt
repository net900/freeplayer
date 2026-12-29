package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.graphics.Outline
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

/** Loading / empty / error in one full-size view. Never show a dead blank screen. */
class FpStateView @JvmOverloads constructor(
    context: Context,
    private val compact: Boolean = false,
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val icon = FpIconView(context)
    private val title = Ui.display(context, "", if (compact) 17f else 20f, palette.text, maxLines = 2)
    private val message = Ui.text(context, "", if (compact) 13f else 14f, palette.textDim)
    private val progress = android.widget.ProgressBar(context)
    private val action = FpButton(context, context.getString(R.string.action_retry), ButtonStyle.PRIMARY)
    private val secondary = FpButton(context, "", ButtonStyle.GHOST)
    private var actionListener: (() -> Unit)? = null
    private var secondaryListener: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(Ui.dp(context, 24), Ui.dp(context, 24), Ui.dp(context, 24), Ui.dp(context, 24))
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        title.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        title.gravity = Gravity.CENTER
        message.gravity = Gravity.CENTER
        message.setLineSpacing(Ui.dp(context, 2).toFloat(), 1.15f)
        val side = Ui.dp(context, if (compact) 46 else 62)
        addView(icon, Ui.lp(side, side, gravity = Gravity.CENTER))
        addView(title, Ui.lp(gravity = Gravity.CENTER).apply { topMargin = Ui.dp(context, 12) })
        addView(message, Ui.lp(gravity = Gravity.CENTER).apply {
            topMargin = Ui.dp(context, 6)
            leftMargin = Ui.dp(context, 8)
            rightMargin = Ui.dp(context, 8)
        })
        progress.indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.accent)
        addView(progress, Ui.lp(Ui.dp(context, 26), Ui.dp(context, 26), gravity = Gravity.CENTER).apply {
            topMargin = Ui.dp(context, 14)
        })
        action.visibility = GONE
        action.setOnClickListener { actionListener?.invoke() }
        addView(action, Ui.lp(gravity = Gravity.CENTER).apply { topMargin = Ui.dp(context, 16) })
        secondary.visibility = GONE
        secondary.setOnClickListener { secondaryListener?.invoke() }
        addView(secondary, Ui.lp(gravity = Gravity.CENTER).apply { topMargin = Ui.dp(context, 4) })
    }

    fun setSecondaryAction(text: String?, onAction: (() -> Unit)?) {
        if (text.isNullOrBlank() || onAction == null) {
            secondary.visibility = GONE
            secondaryListener = null
        } else {
            secondary.visibility = VISIBLE
            secondary.setLabel(text)
            secondaryListener = onAction
        }
    }

    fun showLoading(text: String = context.getString(R.string.state_loading)) {
        setSecondaryAction(null, null)
        reveal()
        icon.visibility = GONE
        progress.visibility = VISIBLE
        title.text = text
        message.visibility = GONE
        action.visibility = GONE
    }

    fun showEmpty(titleText: String, messageText: String = "", actionText: String? = null, onAction: (() -> Unit)? = null) {
        setSecondaryAction(null, null)
        reveal()
        icon.visibility = VISIBLE
        icon.setIcon(FpIcons.info, if (compact) 24 else 30, palette.accent)
        progress.visibility = GONE
        title.text = titleText
        message.text = messageText
        message.visibility = if (messageText.isBlank()) GONE else VISIBLE
        bindAction(actionText, onAction)
    }

    fun showError(
        titleText: String = context.getString(R.string.state_error),
        messageText: String = "",
        actionText: String = context.getString(R.string.action_retry),
        onAction: (() -> Unit)? = null,
    ) {
        setSecondaryAction(null, null)
        reveal()
        icon.visibility = VISIBLE
        icon.setIcon(FpIcons.error_outline, if (compact) 24 else 30, palette.text)
        progress.visibility = GONE
        title.text = titleText
        message.text = messageText
        message.visibility = if (messageText.isBlank()) GONE else VISIBLE
        bindAction(actionText, onAction)
    }

    fun hideState() {
        if (visibility != VISIBLE) {
            visibility = GONE
            return
        }
        animate().cancel()
        if (!Ui.motionEnabled(context)) {
            visibility = GONE
            alpha = 1f
            return
        }
        animate().alpha(0f).setDuration(Tokens.motionPressUpMs).withEndAction {
            visibility = GONE
            alpha = 1f
        }.start()
    }

    private fun reveal() {
        animate().cancel()
        if (!Ui.motionEnabled(context)) {
            visibility = VISIBLE
            alpha = 1f
            return
        }
        if (visibility != VISIBLE) {
            alpha = 0f
            visibility = VISIBLE
        }
        animate().alpha(1f).setDuration(Tokens.motionQuickMs).start()
    }

    private fun bindAction(text: String?, onAction: (() -> Unit)?) {
        if (text.isNullOrBlank() || onAction == null) {
            action.visibility = GONE
            actionListener = null
        } else {
            action.visibility = VISIBLE
            action.setLabel(text)
            actionListener = onAction
        }
    }
}

/** Selectable capsule used for home channels and filter rows. */
class FpChip @JvmOverloads constructor(
    context: Context,
    label: String = "",
) : TextView(context) {
    private val palette = Tokens.palette(context)

    init {
        text = label
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (Tokens.isTv(context)) 16f else 13.5f)
        includeFontPadding = false
        typeface = cn.freeplayer.mini.core.ui.FpType.body(context, medium = true)
        letterSpacing = 0.03f
        gravity = Gravity.CENTER
        minHeight = Ui.dp(context, 48)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
        isFocusable = true
        isClickable = true
        paint()
        FocusHelper.attach(this, 1.06f)
    }

    fun setSelectedChip(value: Boolean) {
        isSelected = value
        ViewCompat.setStateDescription(
            this,
            context.getString(if (value) R.string.state_selected else R.string.state_not_selected),
        )
        paint()
    }

    private fun paint() {
        typeface = if (isSelected) cn.freeplayer.mini.core.ui.FpType.display(context)
            else cn.freeplayer.mini.core.ui.FpType.body(context)
        setTextColor(if (isSelected) palette.accent else palette.textDim)
        background = if (isSelected) selectedSurface() else Ui.controlSurface(context, colors = palette)
    }

    private fun selectedSurface(): android.graphics.drawable.Drawable {
        fun pill(fill: Int, stroke: Int? = null) = Ui.rounded(context, fill, 10f).apply {
            if (stroke != null) setStroke(Ui.dp(context, 2), stroke)
        }
        val fills = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pill(Ui.withAlpha(palette.accent, 0x38)))
            addState(intArrayOf(android.R.attr.state_focused), pill(Ui.withAlpha(palette.accent, 0x26), palette.accent))
            addState(intArrayOf(), pill(Ui.withAlpha(palette.accent, 0x14)))
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(fills, Ui.selectionMark(context, palette.accent)))
    }
}

/** Horizontally scrolling chip row with a single-selection contract. */
class FpChipRow(context: Context) : android.widget.HorizontalScrollView(context) {
    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun setChips(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
        val focused = row.findFocus()?.let { it as? TextView }?.text?.toString()
        row.removeAllViews()
        labels.forEachIndexed { index, label ->
            val chip = FpChip(context, label)
            chip.setSelectedChip(index == selectedIndex)
            chip.setOnClickListener { onSelect(index) }
            row.addView(chip, Ui.lp().apply {
                rightMargin = Ui.dp(context, 8)
                topMargin = Ui.dp(context, 4)
                bottomMargin = Ui.dp(context, 4)
            })
        }
        if (focused != null) {
            if (labels.isEmpty()) return
            val target = (0 until row.childCount).firstOrNull {
                (row.getChildAt(it) as? TextView)?.text?.toString() == focused
            } ?: selectedIndex.takeIf { it in labels.indices } ?: 0
            val targetView = row.getChildAt(target)
            if (!targetView.requestFocus()) {
                row.post { if (targetView.parent === row) targetView.requestFocus() }
            }
        }
    }
}

/** Rounded, recycled cover with a stable placeholder and no full-size decode. */
class FpCover @JvmOverloads constructor(
    context: Context,
    private val radiusDp: Float = 10f,
) : ImageView(context) {
    private val palette = Tokens.palette(context)

    init {
        scaleType = ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = Ui.dp(context, radiusDp).toFloat()
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        setBackgroundColor(palette.surface2)
    }

    fun loadCover(url: String) {
        if (url.isBlank()) {
            dispose()
            setImageDrawable(null)
            return
        }
        load(url) {
            if (Ui.motionEnabled(context)) crossfade(140)
            placeholder(android.graphics.drawable.ColorDrawable(palette.surface2))
            error(android.graphics.drawable.ColorDrawable(palette.surface2))
            allowHardware(true)
        }
    }
}

class SectionHeader @JvmOverloads constructor(
    context: Context,
    title: String,
    moreText: String? = null,
    onMore: (() -> Unit)? = null,
) : LinearLayout(context) {
    private val supporting = Ui.label(context, "", 12f)

    init {
        orientation = VERTICAL
        val palette = Tokens.palette(context)
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = Ui.display(
            context,
            title,
            if (Tokens.isTv(context)) 25f else 20f,
            palette.text,
            maxLines = 1,
        )
        row.addView(titleView, Ui.lp(0, weight = 1f))
        if (moreText != null && onMore != null) {
            val more = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                minimumHeight = Ui.dp(context, 48)
                setPadding(Ui.dp(context, 11), Ui.dp(context, 6), Ui.dp(context, 8), Ui.dp(context, 6))
                setOnClickListener { onMore() }
            }
            more.addView(Ui.text(context, moreText, if (Tokens.isTv(context)) 14f else 12f, palette.textDim))
            val arrow = FpIconView(context)
            arrow.setIcon(FpIcons.chevron_right, 18, palette.accent)
            more.addView(arrow, Ui.lp(Ui.dp(context, 18), Ui.dp(context, 18)).apply {
                leftMargin = Ui.dp(context, 2)
            })
            FocusHelper.attach(more, 1.05f)
            row.addView(more)
        }
        addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        supporting.visibility = GONE
        addView(supporting)
    }

    fun setKicker(text: String) {
        supporting.text = text
        supporting.visibility = if (text.isBlank()) GONE else VISIBLE
    }
}

object FpToast {
    fun show(context: Context, text: String) {
        // A toast is an interruption, not a page surface: keep it dark in both
        // themes so light-mode paper never produces white-on-white text.
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 14), Ui.dp(context, 10), Ui.dp(context, 18), Ui.dp(context, 10))
            setBackgroundColor(Ui.withAlpha(Tokens.toastBg, 0xEE))
        }
        val label = TextView(context).apply {
            this.text = text
            setTextColor(Tokens.toastText)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            includeFontPadding = false
            maxLines = 3
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.78f).toInt()
            setLineSpacing(Ui.dp(context, 2).toFloat(), 1.08f)
        }
        view.addView(label, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        val toast = Toast(context.applicationContext)
        toast.duration = Toast.LENGTH_SHORT
        toast.view = view
        toast.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, Ui.dp(context, 96))
        toast.show()
    }
}

/** Span count chosen from the available width so posters stay a consistent size. */
object AutoGrid {
    private fun defaultMinCard(context: Context): Int = when {
        Tokens.isTv(context) -> 200
        Tokens.isTablet(context) -> 140
        else -> 104
    }

    fun spanCount(
        context: Context,
        availableWidthDp: Int,
        minCardDp: Int = defaultMinCard(context),
        minSpans: Int = if (Tokens.isTv(context) || Tokens.isTablet(context)) 3 else 2,
        maxSpans: Int = 8,
    ): Int = (availableWidthDp / minCardDp.coerceAtLeast(1))
        .coerceIn(minSpans, maxSpans)

    /**
     * Grid span count from the RecyclerView's measured width, not the whole
     * display: the tablet side rail steals width and split-screen changes it.
     */
    fun grid(
        context: Context,
        recycler: RecyclerView,
        minCardDp: Int = defaultMinCard(context),
        minSpans: Int = if (Tokens.isTv(context) || Tokens.isTablet(context)) 3 else 2,
        maxSpans: Int = 8,
    ) {
        fun apply() {
            val width = recycler.width
            if (width <= 0) return
            val density = recycler.resources.displayMetrics.density
            val widthDp = ((width - recycler.paddingLeft - recycler.paddingRight) / density).toInt()
            if (widthDp <= 0) return
            val spans = spanCount(context, widthDp, minCardDp, minSpans, maxSpans)
            val manager = recycler.layoutManager as? GridLayoutManager
            if (manager == null) {
                recycler.layoutManager = GridLayoutManager(context, spans)
            } else if (manager.spanCount != spans) {
                manager.spanCount = spans
            }
        }
        recycler.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
        recycler.post { apply() }
    }
}

class FpSpacingDecoration(
    context: Context,
    private val horizontalDp: Int = 6,
    private val verticalDp: Int = 8,
) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(
        outRect: android.graphics.Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        val h = Ui.dp(view.context, horizontalDp)
        val v = Ui.dp(view.context, verticalDp)
        outRect.set(h, v, h, v)
    }
}