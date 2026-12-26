package cn.freeplayer.mini.feature.detail

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.ViewCompat
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.BadgeStyle
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpIconView
import coil.dispose
import coil.load
import coil.size.Scale
import java.util.Locale

/** One programme spread: in-frame with a still, side by side with a poster, or copy alone. */
internal class TitleSpread(context: Context, private val tv: Boolean, play: () -> Unit) : FrameLayout(context) {
    private fun dp(value: Int) = Ui.dp(context, value)
    private val ink = DetailInk(context)
    private val scrim = DetailStageScrim(context).apply { visibility = GONE }
    internal val backdrop = ImageView(context).apply {
        visibility = GONE
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    internal val poster = ImageView(context).apply {
        visibility = GONE
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = Ui.rounded(context, ink.surface, 12f)
        clipToOutline = true
        elevation = dp(8).toFloat()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    internal val ambient = ImageView(context).apply {
        visibility = GONE
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = 0.34f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    internal val title = Ui.display(context, "", if (tv) 30f else 24f, ink.text).also {
        ViewCompat.setAccessibilityHeading(it, true)
    }
    internal val facts = Ui.text(context, "", if (tv) 17f else 14f, ink.quiet, maxLines = 2).apply { setLineSpacing(dp(3).toFloat(), 1f) }
    internal val playButton = Ui.column(context).apply {
        gravity = Gravity.CENTER
        isFocusable = true
        minimumHeight = dp(if (tv) 58 else 52)
        setPaddingRelative(dp(12), dp(9), dp(12), dp(9))
        setOnClickListener { play() }
        ink.focus(this, primary = true)
    }
    private val playLabel = Ui.display(context, "", if (tv) 20f else 17f, ink.onSand)
    private val resume = Ui.text(context, "", if (tv) 15f else 13f, ink.onSand).apply {
        // The action already announces this caption with its label.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val progress = View(context).apply {
        setBackgroundColor(Ui.withAlpha(ink.onSand, 54))
        foreground = ClipDrawable(ColorDrawable(ink.onSand), Gravity.START, ClipDrawable.HORIZONTAL)
    }
    var landscapeCover = false
    var badgeStyles: Map<String, BadgeStyle> = emptyMap()
    private var stillUrl = ""
    private var coverUrl = ""
    private var failedStill = ""
    private var failedCover = ""
    private var artworkRevision = 0
    private val hasStill get() = stillUrl.isNotEmpty() && stillUrl != failedStill
    private val hasCover get() = coverUrl.isNotEmpty() && coverUrl != failedCover
    private var inset = 0
    private var compact = false
    private var stageHeight = 0
    private var compactCopyTop = 0
    private var playBelowPoster = false
    private var copyHeight = 0
    private val factsGap get() = if (facts.visibility == VISIBLE) dp(7) else 0
    private val playGap get() = if (playButton.visibility == VISIBLE) dp(if (tv) 20 else 16) else 0
    private val stageFoot get() = dp(if (tv) 30 else 20)

    init {
        background = ColorDrawable(android.graphics.Color.TRANSPARENT)
        addView(backdrop)
        addView(ambient)
        addView(scrim)
        // Keep the title in programme coordinates for the collapsing toolbar.
        addView(title)
        addView(facts)
        addView(poster)
        val glyph = FpIconView(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setIcon(FpIcons.play_arrow, if (tv) 28 else 24, ink.onSand)
        }
        playLabel.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val content = Ui.row(context, Gravity.CENTER)
        content.addView(glyph, Ui.lp(dp(if (tv) 32 else 26), dp(28)).apply { marginEnd = dp(5) })
        val copy = Ui.column(context)
        copy.addView(playLabel)
        copy.addView(resume, Ui.lp().apply { topMargin = dp(2) })
        content.addView(copy, Ui.lp())
        playButton.addView(content, Ui.lp())
        playButton.addView(progress, Ui.lp(MATCH_PARENT, dp(3)).apply { topMargin = dp(6) })
        addView(playButton)
        playback(false, null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val nowCompact = !tv && width < dp(600)
        if (nowCompact != compact) {
            compact = nowCompact
            applyArtworkVisibility()
        }
        inset = dp(programmeInsetDp(tv, width >= dp(600)))
        val inner = (width - 2 * inset).coerceAtLeast(0)
        if (compact) {
            measureCompact(width, inner, heightMeasureSpec)
            return
        }
        stageHeight = 0
        val posterWidth = if (poster.visibility == VISIBLE) {
            if (landscapeCover) {
                minOf(inner * 46 / 100, dp(if (tv) 260 else 220))
            } else {
                // Give narrow large-font windows more room for the title and localised action.
                val ratio = if (resources.configuration.fontScale >= 1.5f) 4 else 3
                minOf(if (ratio == 4) inner / 4 else inner * 36 / 100, dp(if (tv) 160 else 144))
            }
        } else 0
        val posterHeight = if (landscapeCover) posterWidth * 9 / 16 else posterWidth * 3 / 2
        if (posterWidth > 0) poster.measure(exact(posterWidth), exact(posterHeight))
        val artSpace = if (posterWidth > 0) posterWidth + dp(if (tv) 24 else 14) else 0
        val copyWidth = (inner - artSpace).coerceAtLeast(0).let {
            if (hasStill && width >= dp(600)) minOf(it, width * 3 / 5, dp(640)) else it
        }
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val typeSize = when {
            tv -> if (copyWidth >= dp(360)) 40f else 32f
            copyWidth < dp(210) -> 24f
            copyWidth < dp(300) -> 28f
            else -> 32f
        }
        title.textSize = typeSize
        title.setLineSpacing(0f, 1.06f)
        facts.maxLines = 2
        facts.setLineSpacing(dp(3).toFloat(), 1f)
        title.measure(exact(copyWidth), unbounded)
        if (facts.visibility == VISIBLE) facts.measure(exact(copyWidth), unbounded)
        val hasPlay = playButton.visibility == VISIBLE
        playBelowPoster = hasPlay && posterWidth > 0 && copyWidth < dp(156) * resources.configuration.fontScale.coerceAtLeast(1f)
        if (hasPlay) {
            val controlWidth = if (playBelowPoster) inner else copyWidth
            playButton.measure(exact(minOf(controlWidth, dp(if (tv) 320 else 360))), unbounded)
        }
        val textHeight = title.measuredHeight + factsGap + if (facts.visibility == VISIBLE) facts.measuredHeight else 0
        val topHeight = if (playBelowPoster) maxOf(textHeight, posterHeight) else textHeight
        copyHeight = topHeight + playGap + if (hasPlay) playButton.measuredHeight else 0
        val desiredHeight = when {
            hasStill -> maxOf(minOf(width * 11 / 16, dp(if (tv) 340 else 304)),
                dp(if (tv) 78 else 70) + copyHeight + stageFoot)
            posterWidth > 0 -> dp(28) + maxOf(posterHeight, copyHeight)
            else -> dp(16) + copyHeight
        }
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        scrim.visibility = if (hasStill) VISIBLE else GONE
        if (hasStill) {
            backdrop.measure(exact(width), exact(height))
            scrim.measure(exact(width), exact(height))
        }
        setMeasuredDimension(width, height)
    }

    private fun measureCompact(width: Int, inner: Int, heightMeasureSpec: Int) {
        val still = hasStill
        val cover = hasCover
        val fullBleed = still || (landscapeCover && cover)
        val portraitStage = !fullBleed && cover
        val posterWidth: Int
        val posterHeight: Int
        if (portraitStage) {
            posterWidth = minOf(inner * 34 / 100, dp(124)).coerceAtLeast(dp(84))
            posterHeight = posterWidth * 3 / 2
            stageHeight = dp(60) + posterHeight + dp(24)
            poster.measure(exact(posterWidth), exact(posterHeight))
        } else if (fullBleed) {
            stageHeight = (width * 9 / 16).coerceIn(dp(168), dp(300))
            posterWidth = 0
            posterHeight = 0
        } else {
            stageHeight = 0
            posterWidth = 0
            posterHeight = 0
        }
        if (stageHeight > 0) {
            backdrop.measure(exact(width), exact(stageHeight))
            ambient.measure(exact(width), exact(stageHeight))
            scrim.measure(exact(width), exact(stageHeight))
        }
        scrim.visibility = if (stageHeight > 0 && (still || landscapeCover || portraitStage)) VISIBLE else GONE
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
        title.textSize = when {
            fontScale >= 1.6f -> 21f
            inner < dp(250) -> 21f
            width < dp(380) -> 23f
            else -> 26f
        }
        title.setLineSpacing(dp(2).toFloat(), 1.14f)
        facts.maxLines = 3
        facts.setLineSpacing(dp(3).toFloat(), 1.1f)
        title.measure(exact(inner), unbounded)
        if (facts.visibility == VISIBLE) facts.measure(exact(inner), unbounded)
        val hasPlay = playButton.visibility == VISIBLE
        if (hasPlay) playButton.measure(exact(inner), unbounded)
        compactCopyTop = stageHeight + dp(if (stageHeight > 0) 14 else 8)
        copyHeight = title.measuredHeight + factsGap +
            (if (facts.visibility == VISIBLE) facts.measuredHeight else 0) +
            (if (hasPlay) playGap + playButton.measuredHeight else 0)
        val desiredHeight = compactCopyTop + copyHeight + dp(18)
        setMeasuredDimension(width, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (compact) {
            if (stageHeight > 0) {
                backdrop.layout(0, 0, width, stageHeight)
                ambient.layout(0, 0, width, stageHeight)
                scrim.layout(0, 0, width, stageHeight)
                scrim.place(width, stageHeight, stageHeight / 3, layoutDirection == LAYOUT_DIRECTION_RTL)
            }
            if (poster.visibility == VISIBLE && stageHeight > 0) {
                val pLeft = (width - poster.measuredWidth) / 2
                val pTop = dp(60)
                poster.layout(pLeft, pTop, pLeft + poster.measuredWidth, pTop + poster.measuredHeight)
            }
            var y = compactCopyTop
            place(title, inset, y)
            y += title.measuredHeight
            if (facts.visibility == VISIBLE) {
                y += factsGap
                place(facts, inset, y)
                y += facts.measuredHeight
            }
            if (playButton.visibility == VISIBLE) place(playButton, inset, y + playGap)
            return
        }
        val copyTop = when {
            hasStill -> (height - stageFoot - copyHeight).coerceAtLeast(0)
            poster.visibility == VISIBLE -> dp(12) + (poster.measuredHeight - copyHeight).coerceAtLeast(0) / 2
            else -> dp(4)
        }
        if (hasStill) {
            backdrop.layout(0, 0, width, height)
            scrim.layout(0, 0, width, height)
            scrim.place(width, height, copyTop, layoutDirection == LAYOUT_DIRECTION_RTL)
        }
        if (poster.visibility == VISIBLE) {
            val offset = if (playBelowPoster) 0 else (copyHeight - poster.measuredHeight).coerceAtLeast(0) / 2
            place(poster, width - inset - poster.measuredWidth, dp(12) + offset)
        }
        var y = copyTop
        place(title, inset, y)
        y += title.measuredHeight
        if (facts.visibility == VISIBLE) {
            y += factsGap
            place(facts, inset, y)
            y += facts.measuredHeight
        }
        if (playButton.visibility == VISIBLE) {
            if (playBelowPoster) y = maxOf(y, poster.bottom)
            place(playButton, inset, y + playGap)
        }
    }

    private fun place(child: View, start: Int, top: Int) {
        val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - start - child.measuredWidth else start
        child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
    }

    private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)

    fun bind(item: Item, initial: Item?, fallbackTitle: String, fallbackCover: String, popularity: String) {
        title.text = item.title.ifBlank { initial?.title.orEmpty() }.ifBlank { fallbackTitle }
        val covers = listOf(item.cover, initial?.cover.orEmpty(), fallbackCover).map(this::usable)
        val cover = covers.firstOrNull(String::isNotEmpty).orEmpty()
        val still = sequenceOf(item.extraString("backdrop"), initial?.extraString("backdrop").orEmpty())
            .map(this::usable).firstOrNull { it.isNotEmpty() && it !in covers }.orEmpty()
        if (coverUrl != cover || stillUrl != still) {
            artworkRevision++
            coverUrl = cover
            stillUrl = still
            failedStill = ""
            failedCover = ""
            bindArtwork()
        }
        val score = usable(item.extraString("score"))
        val builder = SpannableStringBuilder()
        fun addFact(value: String, color: Int? = null) {
            if (value.isBlank()) return
            if (builder.isNotEmpty()) builder.append("   ")
            val start = builder.length
            builder.append(value)
            if (color != null) {
                builder.setSpan(ForegroundColorSpan(color), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (score.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true) {
            addFact(context.getString(R.string.detail_score, score), ink.sand)
        }
        addFact(usable(item.extraString("year")))
        addFact(usable(item.extraString("area")))
        item.tags.map(this@TitleSpread::usable).filter(String::isNotEmpty).distinct().take(3)
            .forEach { addFact(it) }
        item.badges.map(this@TitleSpread::usable).filter(String::isNotEmpty).distinct().take(2)
            .forEach { badge ->
                val color = badgeStyles[badge]?.bg?.let { raw ->
                    runCatching { android.graphics.Color.parseColor(raw) }.getOrNull()
                }
                addFact(badge, color)
            }
        addFact(popularity)
        facts.text = builder
        facts.visibility = if (facts.text.isBlank()) GONE else VISIBLE
    }

    private fun usable(value: String): String = value.trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()

    private fun applyArtworkVisibility() {
        val still = hasStill
        val cover = hasCover
        val showBackdrop = still || (compact && landscapeCover && cover)
        val showAmbient = compact && !still && !landscapeCover && cover
        val showPoster = cover && !still && (!compact || !landscapeCover)
        backdrop.visibility = if (showBackdrop) VISIBLE else GONE
        ambient.visibility = if (showAmbient) VISIBLE else GONE
        poster.visibility = if (showPoster) VISIBLE else GONE
        if (!compact) scrim.visibility = if (still) VISIBLE else GONE
    }

    private fun bindArtwork() {
        val revision = artworkRevision
        val still = hasStill
        val cover = hasCover
        val backdropUrl = when {
            still -> stillUrl
            landscapeCover && cover -> coverUrl
            else -> ""
        }
        if (backdropUrl.isNotEmpty()) {
            backdrop.dispose()
            backdrop.load(backdropUrl) {
                scale(Scale.FILL)
                crossfade(false)
                listener(
                    onError = { _, _ -> rejectArtwork(revision, backdropUrl, still = backdropUrl == stillUrl) },
                    onSuccess = { _, result ->
                        if (backdropUrl == stillUrl) {
                            val image = result.drawable
                            if (image.intrinsicHeight <= 0 || image.intrinsicWidth <= image.intrinsicHeight) {
                                if (artworkRevision == revision) backdrop.setImageDrawable(null)
                                rejectArtwork(revision, backdropUrl, still = true)
                            }
                        }
                    },
                )
            }
        } else {
            backdrop.dispose()
            backdrop.setImageDrawable(null)
        }
        if (cover) {
            val url = coverUrl
            poster.dispose()
            poster.load(url) {
                scale(Scale.FILL)
                crossfade(false)
                listener(onError = { _, _ -> rejectArtwork(revision, url, still = false) })
            }
            if (!landscapeCover) {
                ambient.dispose()
                ambient.load(url) {
                    scale(Scale.FILL)
                    crossfade(false)
                    listener(onError = { _, _ -> rejectArtwork(revision, url, still = false) })
                }
            } else {
                ambient.dispose()
                ambient.setImageDrawable(null)
            }
        } else {
            poster.dispose()
            poster.setImageDrawable(null)
            ambient.dispose()
            ambient.setImageDrawable(null)
        }
        applyArtworkVisibility()
    }

    private fun rejectArtwork(revision: Int, url: String, still: Boolean) {
        post {
            if (artworkRevision != revision) return@post
            if (still) {
                if (!hasStill) return@post
                failedStill = url
            } else {
                if (failedCover == url || hasStill) return@post
                failedCover = url
            }
            bindArtwork()
        }
    }

    fun playback(available: Boolean, history: LibraryEntry?) {
        val h = history?.takeIf { available && it.episodeId.isNotBlank() }
        playButton.visibility = if (available) VISIBLE else GONE
        playLabel.setText(if (h == null) R.string.action_play else R.string.detail_resume_short)
        resume.visibility = if (h != null) VISIBLE else GONE
        if (h != null) {
            val seconds = h.positionMs.coerceAtLeast(0) / 1000
            val time = String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
            resume.text = if (h.episodeIndex > 0) context.getString(R.string.library_episode_progress, h.episodeIndex, time) else time
        }
        playButton.contentDescription = if (h != null) "${playLabel.text} ${resume.text}" else playLabel.text
        val level = if (h != null && h.durationMs > 0) {
            (h.positionMs.toDouble() / h.durationMs * 10000).toInt().coerceIn(0, 10000)
        } else 0
        progress.foreground?.level = level
        progress.visibility = if (level > 0) VISIBLE else GONE
    }
}

/** Layout-derived shading, never sampled from the artwork. The image remains clear above and to the end. */
private class DetailStageScrim(context: Context) : View(context) {
    private val base = DetailInk(context).canvas
    private val floor = Paint()
    private val edge = Paint()
    private var oldWidth = 0
    private var oldHeight = 0
    private var oldCopyTop = 0
    private var oldRtl = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun place(width: Int, height: Int, copyTop: Int, rtl: Boolean) {
        if (width <= 0 || height <= 0 ||
            (width == oldWidth && height == oldHeight && copyTop == oldCopyTop && rtl == oldRtl)) return
        oldWidth = width
        oldHeight = height
        oldCopyTop = copyTop
        oldRtl = rtl
        val clear = Ui.withAlpha(base, 0)
        val copyLine = copyTop.toFloat() / height
        floor.shader = LinearGradient(0f, 0f, 0f, height.toFloat(),
            intArrayOf(clear, Ui.withAlpha(base, 202), base),
            floatArrayOf(0f, copyLine, 1f), Shader.TileMode.CLAMP)
        val span = width.toFloat()
        edge.shader = LinearGradient(if (rtl) span else 0f, 0f, if (rtl) 0f else span, 0f,
            intArrayOf(Ui.withAlpha(base, 134), Ui.withAlpha(base, 42), clear),
            floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), edge)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), floor)
    }
}

internal fun programmeInsetDp(tv: Boolean, wide: Boolean): Int = when {
    tv -> 48
    wide -> 32
    else -> 16
}
