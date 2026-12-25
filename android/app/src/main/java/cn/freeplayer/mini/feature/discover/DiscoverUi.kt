package cn.freeplayer.mini.feature.discover

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.FilterOption
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpChipRow
import cn.freeplayer.mini.core.ui.widget.FpSheet
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** One panel row because the wire contract accepts only one panel across all panel groups. */
internal fun LinearLayout.addRankControls(
    rank: RankSelection,
    focused: Any?,
    params: () -> LinearLayout.LayoutParams,
    onChanged: (scopeChanged: Boolean) -> Unit,
) {
    fun row(key: String, options: List<FilterOption>, selected: String, pick: (String) -> Unit) {
        if (options.isEmpty()) return
        val selectedIndex = options.indexOfFirst { it.id == selected }
        val chips = FpChipRow(context).apply {
            isFocusable = false
            setChips(options.map { it.label.ifEmpty { it.id } }, selectedIndex) { pick(options[it].id) }
        }
        addView(chips, params())
        val children = chips.getChildAt(0) as LinearLayout
        options.forEachIndexed { index, option ->
            val tag = RankChipFocus(key, option.id, index)
            children.getChildAt(index).apply {
                this.tag = tag
                if (tag == focused) requestFocus()
            }
        }
    }
    row("outer", rank.outerGroup?.options.orEmpty(), rank.type) { if (rank.chooseType(it)) onChanged(true) }
    row("sub", rank.subOptions, rank.sub) { if (rank.chooseSub(it)) onChanged(true) }
    row("time", rank.timeOptions, rank.time) { if (rank.chooseTime(it)) onChanged(false) }
    val panels = rank.panelGroups.flatMap { group -> rank.panelOptions(group).map { group to it } }
    // A synthetic key identifies the control only; RankSelection forwards the exact option ID.
    val options = panels.mapIndexed { index, (_, option) -> FilterOption(index.toString(), option.label.ifEmpty { option.id }, "") }
    val selected = panels.indexOfFirst { (group, option) -> rank.selectedPanel(group) == option.id }
    row("panel", options, selected.toString()) { index ->
        val (group, option) = panels[index.toInt()]
        rank.choosePanel(group, option.id)
        onChanged(false)
    }
}

private data class RankChipFocus(val key: String, val id: String, val index: Int)

/**
 * A wrapping chip container. Android has no flow layout in the platform, and a
 * horizontal scroll row is a poor fit for a filter panel on a 10-foot screen,
 * so this lays chips out in rows without adding a dependency.
 */
class DiscoverChipWrap(context: Context) : ViewGroup(context) {

    private val gap = Ui.dp(context, 8)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        var rowWidth = 0
        var totalHeight = 0
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            child.measure(
                MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val childWidth = child.measuredWidth
            val childHeight = child.measuredHeight
            if (rowWidth > 0 && rowWidth + gap + childWidth > available) {
                totalHeight += rowHeight + gap
                rowWidth = 0
                rowHeight = 0
            }
            rowWidth += (if (rowWidth > 0) gap else 0) + childWidth
            rowHeight = maxOf(rowHeight, childHeight)
        }
        totalHeight += rowHeight
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            totalHeight + paddingTop + paddingBottom,
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val available = right - left - paddingLeft - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val childWidth = child.measuredWidth
            if (x > paddingLeft && x + gap + childWidth > available + paddingLeft) {
                x = paddingLeft
                y += rowHeight + gap
                rowHeight = 0
            }
            if (x > paddingLeft) x += gap
            child.layout(x, y, x + childWidth, y + child.measuredHeight)
            x += childWidth
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
    }
}

/** Local formatting for YYYYMMDD dates returned by /calendar. */
object DiscoverDates {

    fun weekdayLabel(context: Context, date: String): String {
        val calendar = parse(date) ?: return date
        if (sameDay(calendar, Calendar.getInstance())) {
            return context.getString(R.string.calendar_today)
        }
        return when (calendar.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> context.getString(R.string.discover_weekday_mon)
            Calendar.TUESDAY -> context.getString(R.string.discover_weekday_tue)
            Calendar.WEDNESDAY -> context.getString(R.string.discover_weekday_wed)
            Calendar.THURSDAY -> context.getString(R.string.discover_weekday_thu)
            Calendar.FRIDAY -> context.getString(R.string.discover_weekday_fri)
            Calendar.SATURDAY -> context.getString(R.string.discover_weekday_sat)
            Calendar.SUNDAY -> context.getString(R.string.discover_weekday_sun)
            else -> date
        }
    }

    fun shortLabel(context: Context, date: String): String {
        val calendar = parse(date) ?: return ""
        return context.getString(
            R.string.discover_date_short,
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
        )
    }

    private fun parse(date: String): Calendar? {
        if (date.isBlank()) return null
        val patterns = if (date.length == 8) {
            arrayOf("yyyyMMdd")
        } else {
            arrayOf("yyyy-MM-dd", "yyyy/MM/dd", "yyyyMMdd")
        }
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.CHINA).apply { isLenient = false }.parse(date)
            }.getOrNull()
            if (parsed != null) {
                return Calendar.getInstance().apply { time = parsed }
            }
        }
        return null
    }

    private fun sameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

/** Horizontal date strip with a two-line chip and an accent underline. */
class DiscoverDateStrip(context: Context) : HorizontalScrollView(context) {

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val edge = Ui.dp(context, if (Tokens.isTv(context)) 48 else 16)
        setPadding(edge, Ui.dp(context, 6), edge, Ui.dp(context, 6))
    }
    private val chips = ArrayList<Pair<String, DiscoverDateChip>>()
    private var selected = ""

    var onDateSelected: ((String) -> Unit)? = null

    init {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        addView(row, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }

    fun setDates(dates: List<String>, selectedDate: String) {
        row.removeAllViews()
        chips.clear()
        selected = selectedDate
        dates.asSequence().filter { it.isNotBlank() }.distinct().forEach { date ->
            val chip = DiscoverDateChip(context, date)
            chip.setSelectedState(date == selected)
            chip.setOnClickListener {
                if (date == selected) return@setOnClickListener
                select(date)
                onDateSelected?.invoke(date)
            }
            row.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = Ui.dp(context, 8) })
            chips.add(date to chip)
        }
        scrollToSelected()
    }

    fun select(date: String) {
        selected = date
        chips.forEach { (value, chip) -> chip.setSelectedState(value == date) }
        scrollToSelected()
    }

    private fun scrollToSelected() {
        post {
            val index = chips.indexOfFirst { it.first == selected }
            if (index < 0) return@post
            val chip = chips[index].second
            val target = (chip.left - row.paddingLeft).coerceAtLeast(0)
            if (cn.freeplayer.mini.core.ui.Ui.motionEnabled(context)) smoothScrollTo(target, 0)
            else scrollTo(target, 0)
        }
    }
}

private class DiscoverDateChip(context: Context, dateValue: String) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val weekday = Ui.text(context, "", if (Tokens.isTv(context)) 15f else 12f, palette.textDim, maxLines = 1)
    private val day = Ui.text(context, "", if (Tokens.isTv(context)) 19f else 16f, palette.text, bold = true, maxLines = 1)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        minimumWidth = Ui.dp(context, 64)
        minimumHeight = Ui.dp(context, 58)
        setPadding(Ui.dp(context, 8), Ui.dp(context, 6), Ui.dp(context, 8), Ui.dp(context, 6))
        weekday.gravity = Gravity.CENTER
        day.gravity = Gravity.CENTER
        addView(weekday, Ui.lp(gravity = Gravity.CENTER))
        addView(day, Ui.lp(gravity = Gravity.CENTER).apply { topMargin = Ui.dp(context, 2) })
        weekday.text = DiscoverDates.weekdayLabel(context, dateValue)
        day.text = DiscoverDates.shortLabel(context, dateValue)
        isFocusable = true
        isClickable = true
        FocusHelper.attach(this, 1.04f)
        setSelectedState(false)
    }

    fun setSelectedState(value: Boolean) {
        weekday.setTextColor(if (value) palette.accent else palette.textDim)
        day.setTextColor(if (value) palette.text else palette.textDim)
        day.typeface = cn.freeplayer.mini.core.ui.FpType.display(context, bold = value)
        isSelected = value
        background = if (value) Ui.selectionMark(context, palette.text) else null
    }
}

/** One active filter value, used by the removable chip row above a grid. */
data class DiscoverFilterEntry(
    val groupKey: String,
    val groupTitle: String,
    val optionId: String,
    val optionLabel: String,
)

object DiscoverFilterValues {

    fun entries(
        groups: List<FilterGroup>,
        selections: Map<String, Set<String>>,
    ): List<DiscoverFilterEntry> {
        val out = ArrayList<DiscoverFilterEntry>()
        groups.forEach { group ->
            val selected = selections[group.key].orEmpty()
            if (selected.isEmpty()) return@forEach
            group.options.forEach { option ->
                if (option.id.isNotEmpty() && selected.contains(option.id)) {
                    out.add(
                        DiscoverFilterEntry(
                            groupKey = group.key,
                            groupTitle = group.title,
                            optionId = option.id,
                            optionLabel = option.label.ifEmpty { option.id },
                        )
                    )
                }
            }
        }
        return out
    }

    fun normalized(
        groups: List<FilterGroup>,
        selections: Map<String, Set<String>>,
    ): LinkedHashMap<String, MutableSet<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        groups.forEach { group ->
            val values = LinkedHashSet<String>()
            selections[group.key].orEmpty().forEach { if (it.isNotEmpty()) values.add(it) }
            if (values.isNotEmpty()) out[group.key] = values
        }
        return out
    }
}

/**
 * Shared filter panel for rank and category. It supports single/multi groups,
 * depends_on filtering and a reset that only takes effect on "确定".
 */
object DiscoverFilterSheet {

    fun show(
        context: Context,
        groups: List<FilterGroup>,
        initial: Map<String, Set<String>>,
        onApply: (Map<String, Set<String>>) -> Unit,
    ): FpSheet {
        val palette = Tokens.palette(context)
        val sheet = FpSheet(context, context.getString(R.string.discover_filter_title))
        val selections = LinkedHashMap<String, MutableSet<String>>()
        groups.forEach { group ->
            selections[group.key] = LinkedHashSet(initial[group.key].orEmpty())
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 4), Ui.dp(context, 16), Ui.dp(context, 8))
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            addView(body, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val ratio = if (Tokens.isTv(context)) 0.62f else 0.5f
        val height = (context.resources.displayMetrics.heightPixels * ratio)
            .toInt()
            .coerceAtLeast(Ui.dp(context, 240))
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 16))
        }
        val reset = FpButton(context, context.getString(R.string.filter_reset), ButtonStyle.GHOST)
        val apply = FpButton(context, context.getString(R.string.filter_apply), ButtonStyle.PRIMARY)
        actions.addView(reset, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = Ui.dp(context, 8)
        })
        actions.addView(apply, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        sheet.setBody(column)

        val chipRefs = LinkedHashMap<String, FpChip>()
        var focusKey: String? = null

        fun visibleOptions(group: FilterGroup): List<FilterOption> {
            if (group.dependsOn.isEmpty()) return group.options
            val parents = selections[group.dependsOn].orEmpty()
            if (parents.isEmpty()) return group.options
            return group.options.filter { it.parent.isEmpty() || parents.contains(it.parent) }
        }

        fun pruneSelections() {
            groups.forEach { group ->
                if (group.dependsOn.isEmpty()) return@forEach
                val parents = selections[group.dependsOn].orEmpty()
                if (parents.isEmpty()) return@forEach
                val valid = group.options.asSequence()
                    .filter { it.parent.isEmpty() || parents.contains(it.parent) }
                    .map { it.id }
                    .toSet()
                selections[group.key]?.retainAll(valid)
            }
        }

        fun render() {
            chipRefs.clear()
            body.removeAllViews()
            groups.forEach { group ->
                val options = visibleOptions(group)
                if (options.isEmpty()) return@forEach
                if (group.title.isNotBlank()) {
                    val title = Ui.text(context, group.title, 14f, palette.text, bold = true)
                    body.addView(title, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = Ui.dp(context, 12)
                        bottomMargin = Ui.dp(context, 6)
                    })
                }
                val wrap = DiscoverChipWrap(context)
                val hasAllOption = options.any { it.id.isEmpty() }
                val display = if (hasAllOption) {
                    options
                } else {
                    listOf(FilterOption("", context.getString(R.string.filter_all), "")) + options
                }
                display.forEach { option ->
                    val label = if (option.id.isEmpty()) {
                        context.getString(R.string.filter_all)
                    } else {
                        option.label.ifEmpty { option.id }
                    }
                    val chip = FpChip(context, label)
                    chip.setSelectedChip(selections[group.key].orEmpty().contains(option.id))
                    val key = group.key + "\u0000" + option.id
                    chipRefs[key] = chip
                    chip.setOnClickListener {
                        val current = selections.getOrPut(group.key) { LinkedHashSet() }
                        when {
                            option.id.isEmpty() -> current.clear()
                            group.multi -> if (!current.add(option.id)) current.remove(option.id)
                            current.contains(option.id) -> current.clear()
                            else -> {
                                current.clear()
                                current.add(option.id)
                            }
                        }
                        pruneSelections()
                        focusKey = key
                        render()
                    }
                    wrap.addView(chip, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        rightMargin = Ui.dp(context, 6)
                        topMargin = Ui.dp(context, 3)
                        bottomMargin = Ui.dp(context, 3)
                    })
                }
                body.addView(wrap, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(context, 4) })
            }
            if (body.childCount == 0) {
                val empty = Ui.text(context, context.getString(R.string.discover_filter_no_options), 14f, palette.textDim)
                body.addView(empty, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Ui.dp(context, 16) })
            }
            val target = focusKey
            focusKey = null
            if (target != null) {
                chipRefs[target]?.let { chip -> chip.post { chip.requestFocus() } }
            }
        }

        reset.setOnClickListener {
            selections.values.forEach { it.clear() }
            render()
        }
        apply.setOnClickListener {
            val result = LinkedHashMap<String, Set<String>>()
            groups.forEach { group -> result[group.key] = selections[group.key].orEmpty().toSet() }
            sheet.dismiss()
            onApply(result)
        }
        render()
        sheet.show()
        return sheet
    }
}