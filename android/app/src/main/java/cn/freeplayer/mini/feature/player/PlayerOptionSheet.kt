package cn.freeplayer.mini.feature.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Stream
import cn.freeplayer.mini.core.model.isDimensionResolutionLabel
import cn.freeplayer.mini.core.model.qualityResolutionLabel
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.EpisodeAdapter
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.FpSpacingDecoration

/** Playback-specific contents; the shared sheet still owns placement, dismissal and backdrop. */
internal class PlayerOptionSheet(private val context: Context, private val tv: Boolean) {
    private val palette = Tokens.palette(context)
    private val inset = dp(if (tv) 24 else 16)

    fun episodes(
        sheet: FpSheet,
        episodesAdapter: EpisodeAdapter,
        currentId: () -> String,
        currentTitle: () -> String,
        onNearEnd: (Int) -> Unit,
        showSeries: Boolean,
        onSeries: () -> Unit,
        onDismiss: () -> Unit,
    ): (Boolean) -> Unit {
        val column = body()
        val summary = Ui.row(context).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = shape(palette.accentSoft, 10)
        }
        val current = Ui.column(context)
        current.addView(Ui.text(context, context.getString(R.string.player_sheet_current_episode),
            if (tv) 14f else 12f, palette.accent, bold = true))
        val episodeTitle = Ui.text(context, "", if (tv) 21f else 17f, palette.text, bold = true, maxLines = 2)
        current.addView(episodeTitle, Ui.lp(MATCH).apply { topMargin = dp(3) })
        summary.addView(current, Ui.lp(MATCH))
        column.addView(summary, Ui.lp(MATCH).apply { bottomMargin = dp(8) })
        var series: View? = null
        fun updateSeries(available: Boolean) {
            if (!available) {
                series?.let { column.removeView(it) }
                series = null
                return
            }
            if (series != null) return
            val label = context.getString(R.string.detail_seasons)
            val row = Ui.row(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (tv) 56 else 48)
                setPadding(dp(12), 0, dp(12), 0)
            }
            bindChoice(row, label, selected = false, onClick = onSeries)
            row.addView(Ui.text(context, label, if (tv) 20f else 16f, palette.text, bold = true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, Ui.lp(0, weight = 1f))
            row.addView(FpIconView(context).apply {
                setIcon(FpIcons.chevron_right, if (tv) 22 else 18, palette.textDim)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, Ui.lp(dp(24), dp(24)))
            column.addView(row, 1, Ui.lp(MATCH))
            series = row
        }
        updateSeries(showSeries)

        fun updateSummary() {
            val playing = episodesAdapter.currentList.firstOrNull { it.id == currentId() }
            val title = when {
                playing == null -> currentTitle()
                playing.index > 0 && (playing.title.isBlank() || playing.title.all(Char::isDigit)) ->
                    context.getString(R.string.player_episode_title, playing.index)
                else -> playing.displayTitle
            }
            episodeTitle.text = title
            summary.visibility = if (title.isBlank()) View.GONE else View.VISIBLE
        }
        val summaryObserver = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = updateSummary()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = updateSummary()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = updateSummary()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) = updateSummary()
        }
        updateSummary()
        episodesAdapter.registerAdapterDataObserver(summaryObserver)

        val grid = GridLayoutManager(context, 2)
        val recycler = object : RecyclerView(context) {
            private var located = false
            private var pendingFocus = RecyclerView.NO_POSITION

            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val space = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
                val textScale = resources.configuration.fontScale.coerceIn(1f, 1.5f)
                val spans = (space / (dp(if (tv) 94 else 76) * textScale)).toInt().coerceIn(2, 8)
                if (grid.spanCount != spans) grid.spanCount = spans
                // The diff may arrive after the dialog. Locate once and never override user scroll.
                if (!located) {
                    val index = episodesAdapter.currentList.indexOfFirst { it.id == currentId() }
                    if (index >= 0) {
                        located = true
                        grid.scrollToPositionWithOffset(index, 0)
                        if (tv) pendingFocus = index
                    }
                }
                super.onMeasure(widthSpec, cappedHeight(heightSpec, if (tv) .53f else .47f, if (tv) 340 else 324))
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                if (pendingFocus != RecyclerView.NO_POSITION) {
                    val target = grid.findViewByPosition(pendingFocus) ?: return
                    pendingFocus = RecyclerView.NO_POSITION
                    post { if (sheet.isShowing && target.isSelected) target.requestFocus() }
                }
            }
        }.apply {
            layoutManager = grid
            itemAnimator = null // Toggling the current episode must not cross-fade the remote's focus target.
            addItemDecoration(FpSpacingDecoration(context, 3, 3))
            isVerticalScrollBarEnabled = true
            adapter = episodesAdapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) = onNearEnd(grid.findLastVisibleItemPosition())
            })
        }
        column.addView(recycler, Ui.lp(MATCH))
        sheet.setBody(column)
        sheet.setOnDismissListener {
            episodesAdapter.unregisterAdapterDataObserver(summaryObserver)
            recycler.adapter = null
            onDismiss()
        }
        if (showSeries && episodesAdapter.currentList.isEmpty()) sheet.showAt(series) else sheet.show()
        return ::updateSeries
    }

    fun speed(
        title: String,
        labels: List<String>,
        selected: Int,
        onCommit: (Int) -> Unit = {},
        onPick: (Int) -> Unit,
    ): FpSheet {
        require(labels.isNotEmpty())
        val sheet = FpSheet(context, title)
        val column = body()
        val readout = Ui.text(context, "", if (tv) 29f else 24f, palette.accent, bold = true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // The slider announces its own value.
        }
        column.addView(readout, Ui.lp(MATCH))
        var picked = selected.coerceIn(labels.indices)
        var saved = picked
        var dragging = false
        val slider = SeekBar(context).apply {
            max = labels.lastIndex
            progress = picked
            keyProgressIncrement = 1
            minimumHeight = dp(if (tv) 60 else 48)
            setPadding(dp(12), 0, dp(12), 0)
            isFocusable = true
            contentDescription = title
            progressTintList = ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(palette.textFaint)
            thumbTintList = ColorStateList.valueOf(palette.accent)
            tickMark = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(dp(4), dp(4))
                setColor(palette.textDim)
            }
            FocusHelper.attach(this, 1f)
            if (tv && android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = true
        }
        fun render() {
            readout.text = labels[picked]
            ViewCompat.setStateDescription(slider, labels[picked])
        }
        fun commit() {
            if (picked == saved) return
            saved = picked
            onCommit(picked)
        }
        render()
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(seekBar: SeekBar) { dragging = false; commit() }
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || progress == picked) return
                picked = progress
                render()
                onPick(progress)
                if (!dragging) commit() // DPAD and accessibility don't send touch tracking callbacks.
            }
        })
        column.addView(slider, Ui.lp(MATCH, dp(if (tv) 60 else 48)))
        column.addView(Ui.row(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setPadding(dp(12), 0, dp(12), 0)
            addView(Ui.text(context, labels.first(), if (tv) 15f else 12f, palette.textDim), Ui.lp(0, weight = 1f))
            addView(Ui.text(context, labels.last(), if (tv) 15f else 12f, palette.textDim))
        }, Ui.lp(MATCH))
        sheet.setOnDismissListener { commit() }
        sheet.setOptionsBody(column)
        sheet.showAt(slider)
        return sheet
    }

    fun streamChoices(streams: List<Stream>): List<Choice> = distinguish(streams.map { stream ->
        val primary = stream.displayLabel
        Choice(primary, details(primary, stream.quality, bitrateLabel(stream.bandwidth), stream.codec), prominent = true)
    }, R.string.player_sheet_line)

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun videoChoices(tracks: List<PlayerVideoTrack>): List<Choice> = distinguish(tracks.mapIndexed { index, track ->
        val format = track.format
        val primary = if (format.height > 0) context.getString(R.string.player_sheet_resolution, format.height)
            else context.getString(R.string.player_sheet_video_track, index + 1)
        Choice(primary, details(primary, format.label.orEmpty(), bitrateLabel(format.bitrate), format.codecs.orEmpty()), prominent = true)
    }, R.string.player_sheet_video_track)

    private fun bitrateLabel(bitsPerSecond: Int) = if (bitsPerSecond > 0) {
        context.getString(R.string.player_sheet_bitrate, (bitsPerSecond / 1000).coerceAtLeast(1))
    } else ""

    private fun details(primary: String, vararg labels: String) = labels.map(String::trim)
        .filter {
            it.isNotEmpty() && !it.equals(primary, ignoreCase = true) &&
                !isDimensionResolutionLabel(it) &&
                !(qualityResolutionLabel(it) != null && qualityResolutionLabel(primary) != null)
        }.distinct()
        .joinToString(context.getString(R.string.player_sheet_detail_separator))

    private fun distinguish(choices: List<Choice>, label: Int): List<Choice> {
        val counts = choices.groupingBy { it }.eachCount()
        return choices.mapIndexed { index, choice ->
            if (counts.getValue(choice) == 1) choice else choice.copy(
                secondary = details(choice.primary, choice.secondary, context.getString(label, index + 1)),
            )
        }
    }

    fun choices(title: String, labels: List<String>, selected: Int, onPick: (Int) -> Unit): FpSheet =
        rows(title, labels.map { Choice(it) }, selected, onPick)

    data class Choice(val primary: String, val secondary: String = "", val prominent: Boolean = false)

    fun rows(title: String, choices: List<Choice>, selected: Int, onPick: (Int) -> Unit): FpSheet {
        val sheet = FpSheet(context, title)
        val column = body()
        val options = choices.mapIndexed { index, choice ->
            val checked = index == selected
            val row = Ui.row(context).apply {
                minimumHeight = dp(if (tv) 58 else 48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            bindChoice(row, listOf(choice.primary, choice.secondary).filter { it.isNotEmpty() }.joinToString(", "), checked) {
                sheet.dismiss()
                onPick(index)
            }
            val labels = Ui.column(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            labels.addView(Ui.text(context, choice.primary,
                if (choice.prominent) { if (tv) 25f else 21f } else { if (tv) 20f else 16f },
                if (checked) palette.accent else palette.text, bold = checked || choice.prominent, maxLines = 2))
            if (choice.secondary.isNotEmpty()) {
                labels.addView(Ui.text(context, choice.secondary, if (tv) 16f else 13f, palette.textDim, maxLines = 2),
                    Ui.lp(MATCH).apply { topMargin = dp(3) })
            }
            row.addView(labels, Ui.lp(0, weight = 1f))
            if (checked) row.addView(FpIconView(context).apply {
                setIcon(FpIcons.check, if (tv) 22 else 18, palette.accent)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, Ui.lp(dp(24), dp(24)).apply { marginStart = dp(8) })
            column.addView(row, Ui.lp(MATCH).apply { bottomMargin = dp(3) })
            row
        }
        sheet.setOptionsBody(column)
        sheet.showAt(options.getOrNull(selected))
        return sheet
    }

    private fun bindChoice(view: View, label: String, selected: Boolean, onClick: () -> Unit) {
        view.contentDescription = label
        view.isFocusable = true
        view.isSelected = selected
        view.defaultFocusHighlightEnabledCompat()
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(
                if (selected) palette.accentSoft else palette.surface2, 8, palette.text))
            addState(intArrayOf(android.R.attr.state_pressed), shape(palette.surface3, 8))
            addState(intArrayOf(), shape(if (selected) palette.accentSoft else Color.TRANSPARENT, 8))
        }
        view.setOnClickListener { onClick() }
    }

    fun menu(sheet: FpSheet, column: View, focus: View?) {
        sheet.setOptionsBody(column)
        sheet.showAt(focus)
    }

    private fun FpSheet.setOptionsBody(view: View) {
        val scroll = object : ScrollView(this@PlayerOptionSheet.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, cappedHeight(heightMeasureSpec, .62f, 396))
            }
        }.apply {
            isFocusable = false
            addView(view, ViewGroup.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setBody(scroll)
    }

    private fun cappedHeight(spec: Int, fraction: Float, maxDp: Int): Int {
        val resources = context.resources
        val height = resources.configuration.screenHeightDp.takeIf { it > 0 }?.let(::dp)
            ?: resources.displayMetrics.heightPixels
        val limit = (height * fraction).toInt().coerceAtMost(dp(maxDp))
        val available = if (View.MeasureSpec.getMode(spec) == View.MeasureSpec.UNSPECIFIED) limit
            else minOf(View.MeasureSpec.getSize(spec), limit)
        return View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST)
    }

    private fun FpSheet.showAt(target: View?) {
        show()
        target?.doOnLayout { choice ->
            choice.post {
                if (isShowing) {
                    if (tv) choice.requestFocus()
                    choice.requestRectangleOnScreen(Rect(0, 0, choice.width, choice.height), true)
                }
            }
        }
    }

    private fun body(): LinearLayout = Ui.column(context).apply { setPadding(inset, 0, inset, dp(12)) }
    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(2), stroke)
    }
    private fun dp(value: Int) = Ui.dp(context, value)

    private companion object { const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT }
}

private fun View.defaultFocusHighlightEnabledCompat() {
    if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
}
