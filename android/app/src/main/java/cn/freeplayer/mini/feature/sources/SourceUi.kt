package cn.freeplayer.mini.feature.sources

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.feature.settings.styleBrowseInput
import cn.freeplayer.mini.core.ui.widget.FpChip

/** Shared labels and small widgets for the source manager and add-source page. */
object SourceUi {

    fun kindLabel(context: Context, kind: SourceKind): String = when (kind) {
        SourceKind.GATEWAY -> context.getString(R.string.src_kind_gateway)
        SourceKind.PROTOCOL -> context.getString(R.string.src_kind_protocol)
        SourceKind.LOCAL_JS -> context.getString(R.string.src_kind_local_js)
    }

    fun kindLabel(context: Context, kind: String): String = when (kind) {
        "gateway" -> context.getString(R.string.src_kind_gateway)
        "online", "protocol" -> context.getString(R.string.src_kind_protocol)
        "local-js", "js" -> context.getString(R.string.src_kind_local_js)
        else -> kind.ifBlank { context.getString(R.string.src_kind_unknown) }
    }

    fun capabilityLabel(context: Context, token: String): String = when (token.lowercase()) {
        "feed" -> context.getString(R.string.src_cap_feed)
        "search" -> context.getString(R.string.src_cap_search)
        "aggregate_search" -> context.getString(R.string.src_cap_aggregate_search)
        "detail" -> context.getString(R.string.src_cap_detail)
        "episodes" -> context.getString(R.string.src_cap_episodes)
        "play" -> context.getString(R.string.src_cap_play)
        "rank" -> context.getString(R.string.src_cap_rank)
        "rank_meta" -> context.getString(R.string.src_cap_rank_meta)
        "new" -> context.getString(R.string.src_cap_new)
        "category" -> context.getString(R.string.src_cap_category)
        "category_meta" -> context.getString(R.string.src_cap_category_meta)
        "calendar" -> context.getString(R.string.src_cap_calendar)
        "suggest" -> context.getString(R.string.src_cap_suggest)
        "stats" -> context.getString(R.string.src_cap_stats)
        "hero" -> context.getString(R.string.src_cap_hero)
        "auth" -> context.getString(R.string.src_cap_auth)
        "danmaku" -> context.getString(R.string.src_cap_danmaku)
        "danmaku_send" -> context.getString(R.string.src_cap_danmaku_send)
        "comments" -> context.getString(R.string.src_cap_comments)
        "comments_reply" -> context.getString(R.string.src_cap_comments_reply)
        "comments_like" -> context.getString(R.string.src_cap_comments_like)
        "comments_delete" -> context.getString(R.string.src_cap_comments_delete)
        "like" -> context.getString(R.string.src_cap_like)
        "favorite" -> context.getString(R.string.src_cap_favorite)
        "favorites" -> context.getString(R.string.src_cap_favorites)
        "follow" -> context.getString(R.string.src_cap_follow)
        "reserve", "reservation" -> context.getString(R.string.src_cap_reserve)
        "download" -> context.getString(R.string.src_cap_download)
        "history" -> context.getString(R.string.src_cap_history)
        "progress" -> context.getString(R.string.src_cap_progress)
        "album" -> context.getString(R.string.src_cap_album)
        "related" -> context.getString(R.string.src_cap_related)
        "multi_season" -> context.getString(R.string.src_cap_multi_season)
        "subtitle", "subtitles" -> context.getString(R.string.src_cap_subtitle)
        "quality" -> context.getString(R.string.src_cap_quality)
        "ui_manifest" -> context.getString(R.string.src_cap_ui_manifest)
        "emoticons" -> context.getString(R.string.src_cap_emoticons)
        "decryptor" -> context.getString(R.string.src_cap_decryptor)
        else -> token
    }

    /** Wrapping capability chips; deliberately not focusable (pure information). */
    fun capabilityChips(context: Context, caps: Set<String>, max: Int = 12): View {
        val flow = ChipFlowLayout(context)
        val unique = LinkedHashSet<String>()
        caps.filterNotTo(unique) { it.equals("share", ignoreCase = true) }
        val shown = unique.take(max)
        shown.forEach { token ->
            flow.addView(chip(context, capabilityLabel(context, token)))
        }
        if (unique.size > shown.size) {
            flow.addView(chip(context, context.getString(R.string.src_caps_more, unique.size - shown.size)))
        }
        return flow
    }

    private fun chip(context: Context, label: String): TextView {
        val palette = Tokens.palette(context)
        return Ui.text(context, label, if (Tokens.isTv(context)) 13f else 11f, palette.textDim, maxLines = 1).apply {
            setPadding(Ui.dp(context, 8), Ui.dp(context, 3), Ui.dp(context, 8), Ui.dp(context, 3))
            isFocusable = false
            isClickable = false
        }
    }

    fun input(
        context: Context,
        hint: String,
        multiline: Boolean = false,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
    ): EditText {
        val palette = Tokens.palette(context)
        return EditText(cn.freeplayer.mini.core.ui.Ui.editorContext(context)).apply {
            this.hint = hint
            setTextColor(palette.text)
            setHintTextColor(palette.textFaint)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (Tokens.isTv(context)) 17f else 15f)
            includeFontPadding = false
            setSingleLine(!multiline)
            this.inputType = if (multiline) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                inputType
            }
            gravity = if (multiline) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 14), Ui.dp(context, if (multiline) 12 else 0), Ui.dp(context, 14), Ui.dp(context, if (multiline) 12 else 0))
            minHeight = Ui.dp(context, if (multiline) 170 else 50)
            if (multiline) {
                setLineSpacing(Ui.dp(context, 2).toFloat(), 1.12f)
            }
            styleBrowseInput()
            isFocusable = true
            isFocusableInTouchMode = true
        }
    }
}

/** Small wrapping layout for chips so every capability stays visible. */
class ChipFlowLayout(context: Context) : ViewGroup(context) {

    private val hGap = Ui.dp(context, 6)
    private val vGap = Ui.dp(context, 6)

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        var x = 0
        var y = 0
        var lineHeight = 0
        var maxLineWidth = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            child.measure(
                View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val width = child.measuredWidth
            if (x > 0 && x + hGap + width > available) {
                maxLineWidth = maxOf(maxLineWidth, x)
                x = 0
                y += lineHeight + vGap
                lineHeight = 0
            }
            if (x > 0) x += hGap
            x += width
            lineHeight = maxOf(lineHeight, child.measuredHeight)
        }
        maxLineWidth = maxOf(maxLineWidth, x)
        val height = y + lineHeight + paddingTop + paddingBottom
        setMeasuredDimension(
            View.resolveSize(maxLineWidth + paddingLeft + paddingRight, widthMeasureSpec),
            View.resolveSize(height, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        var x = paddingLeft
        var y = paddingTop
        var lineHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            val width = child.measuredWidth
            val height = child.measuredHeight
            if (x > paddingLeft && x + width > paddingLeft + available) {
                x = paddingLeft
                y += lineHeight + vGap
                lineHeight = 0
            }
            child.layout(x, y, x + width, y + height)
            x += width + hGap
            lineHeight = maxOf(lineHeight, height)
        }
    }
}

/** Single-select chip row that keeps focus on the clicked chip (no rebuild). */
class SelectableChips(
    context: Context,
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) : LinearLayout(context) {

    private val chips = ArrayList<FpChip>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        labels.forEachIndexed { index, label ->
            val chip = FpChip(context, label)
            chip.setSelectedChip(index == selectedIndex)
            chip.setOnClickListener {
                setSelected(index)
                onSelect(index)
            }
            addView(chip, Ui.lp().apply {
                rightMargin = Ui.dp(context, 8)
                topMargin = Ui.dp(context, 4)
                bottomMargin = Ui.dp(context, 4)
            })
            chips.add(chip)
        }
    }

    fun setSelected(index: Int) {
        chips.forEachIndexed { position, chip ->
            chip.setSelectedChip(position == index)
        }
    }
}