package cn.freeplayer.mini.core.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import cn.freeplayer.mini.core.model.DanmakuLine
import cn.freeplayer.mini.core.ui.HongguoEmoji
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Time-driven danmaku renderer. The playback clock is interpolated between
 * position callbacks (and follows the current playback rate), while lanes are
 * assigned from each bullet's scheduled timestamp with a fixed crossing time
 * and collision spacing. That matches the behaviour of Douyin-style engines:
 * comments move continuously, never stack mid-lane, and do not jump when a
 * 400 ms player position tick arrives.
 */
class DanmakuView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private class Item(
        val id: String,
        val timeMs: Long,
        val text: String,
        val color: Int,
        val mode: String,
        val userName: String,
        val segments: List<HongguoEmoji.Segment>,
        var width: Float = -1f,
        var segmentWidths: FloatArray? = null,
        var measuredTextSize: Float = -1f,
    )

    private class Active(
        val item: Item,
        val lane: Int,
        val width: Float,
        var spawnTimeMs: Long,
        val laneHeight: Float,
        val segments: List<HongguoEmoji.Segment>,
        val segmentWidths: FloatArray,
        val fixed: Boolean,
        val bottom: Boolean,
        val bitmaps: Array<Bitmap?>?,
    )

    private var emojiMap: Map<String, String> = emptyMap()
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
    private val emojiRect = android.graphics.RectF()
    private val emojiLoading = HashSet<String>()
    private val emojiFailed = HashSet<String>()
    private var sourceLines: List<DanmakuLine> = emptyList()

    fun setEmojiMap(value: Map<String, String>) {
        if (emojiMap == value) return
        emojiMap = value
        emojiLoading.clear()
        emojiFailed.clear()
        rebuildLines()
    }

    var showDanmaku: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            visibility = if (value) VISIBLE else GONE
            if (!value) {
                active.clear()
                removeCallbacks(wake)
            } else if (playing) {
                active.clear()
                nextIndex = firstAtOrAfter(currentTimeMs())
                scheduleNextFrame()
            }
            invalidate()
        }
    var fontSp: Int = 15
        set(value) {
            val next = value.coerceIn(10, 28)
            if (field == next) return
            field = next
            textPaint.textSize = next * resources.displayMetrics.scaledDensity
            rebuildLines()
        }
    var opacityPercent: Int = 90
        set(value) {
            val next = value.coerceIn(20, 100)
            if (field == next) return
            field = next
            invalidate()
        }
    var speedPercent: Int = 100
        set(value) {
            val next = value.coerceIn(50, 200)
            if (field == next) return
            val oldFlight = flightSeconds()
            val oldFixed = fixedSeconds()
            val now = currentTimeMs()
            field = next
            rescaleActive(now, now, oldFlight, flightSeconds(), oldFixed, fixedSeconds())
            invalidate()
        }
    var areaPercent: Int = 100
        set(value) {
            val next = value.coerceIn(25, 100)
            if (field == next) return
            field = next
            active.clear()
            invalidate()
        }
    var topInsetPx: Int = 0
        set(value) {
            val next = value.coerceAtLeast(0)
            if (field == next) return
            field = next
            invalidate()
        }
    var showUser: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuildLines()
        }
    var blockWords: Set<String> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            rebuildLines()
        }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textSize = fontSp * resources.displayMetrics.scaledDensity
        setShadowLayer(3f, 0f, 1f, 0xCC000000.toInt())
    }
    private val items = ArrayList<Item>()
    private val active = ArrayList<Active>(160)
    private var nextIndex = 0
    private var anchorPositionMs = 0L
    private var anchorRealtime = 0L
    private var playbackRate = 1f
    private var playing = false
    private var lastSetMs = 0L
    private var lastDuplicateText = ""
    private var lastDuplicateAt = 0L
    private val wake = Runnable { invalidate() }

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setLines(lines: List<DanmakuLine>, durationMs: Long) {
        if (sameLines(sourceLines, lines)) return
        sourceLines = lines
        lastSetMs = 0
        rebuildLines()
    }

    private fun sameLines(a: List<DanmakuLine>, b: List<DanmakuLine>): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x.id != y.id || x.time != y.time || x.text != y.text ||
                x.color != y.color || x.mode != y.mode || x.userName != y.userName) return false
        }
        return true
    }

    private fun rebuildLines() {
        items.clear()
        active.clear()
        nextIndex = 0
        val seenRows = HashSet<String>()
        for (line in sourceLines) {
            val raw = if (showUser && line.userName.isNotEmpty()) "${line.userName}: ${line.text}" else line.text
            if (raw.isBlank()) continue
            if (blocked(raw)) continue
            val text = if (raw.length > MAX_CHARS) raw.take(MAX_CHARS - 1) + "…" else raw
            val timeMs = (line.time * 1000).toLong().coerceAtLeast(0)
            if (!line.id.startsWith("local-") && !seenRows.add("$timeMs|$text")) continue
            val color = runCatching { Color.parseColor(line.color) }.getOrDefault(Color.WHITE)
            val mode = line.mode.lowercase().let { if (it == "top" || it == "bottom") it else "scroll" }
            items.add(
                Item(
                    id = line.id,
                    timeMs = (line.time * 1000).toLong().coerceAtLeast(0),
                    text = text,
                    color = color,
                    mode = mode,
                    userName = line.userName,
                    segments = HongguoEmoji.segments(text, emojiMap),
                )
            )
        }
        items.sortBy { it.timeMs }
        val now = currentTimeMs()
        nextIndex = firstAtOrAfter(now)
        lastDuplicateText = ""
        lastDuplicateAt = 0
        removeCallbacks(wake)
        if (playing) scheduleNextFrame() else invalidate()
    }

    private fun firstAtOrAfter(timeMs: Long): Int {
        var low = 0
        var high = items.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (items[mid].timeMs < timeMs) low = mid + 1 else high = mid
        }
        return low
    }

    fun addLocal(line: DanmakuLine) {
        val raw = if (showUser && line.userName.isNotEmpty()) "${line.userName}: ${line.text}" else line.text
        if (raw.isBlank()) return
        val text = if (raw.length > MAX_CHARS) raw.take(MAX_CHARS - 1) + "…" else raw
        val color = runCatching { Color.parseColor(line.color) }.getOrDefault(Color.WHITE)
        val now = currentTimeMs()
        val mode = line.mode.lowercase().let { if (it == "top" || it == "bottom") it else "scroll" }
        val item = Item(
            line.id,
            now,
            text,
            color,
            mode,
            line.userName,
            HongguoEmoji.segments(text, emojiMap),
        )
        // Keep chronological order without re-sorting unrelated entries.
        var insertAt = items.size
        while (insertAt > 0 && items[insertAt - 1].timeMs > now) insertAt--
        items.add(insertAt, item)
        if (insertAt < nextIndex) nextIndex = insertAt
        removeCallbacks(wake)
        if (playing) scheduleNextFrame() else invalidate()
    }

    fun setTime(positionMs: Long) {
        setTime(positionMs, playbackRate)
    }

    /**
     * Resynchronises against the player position. Small callbacks do not reset
     * the interpolated clock; only real drift or seeks adjust it, carrying the
     * on-screen comments so they do not pop or teleport.
     */
    fun setTime(positionMs: Long, rate: Float) {
        if (positionMs < 0) return
        val nowReal = SystemClock.elapsedRealtime()
        val nextRate = rate.coerceIn(0.25f, 4f)
        if (!playing) {
            val jumped = abs(positionMs - lastSetMs) > 800L || positionMs < lastSetMs - 100L
            playbackRate = nextRate
            anchorPositionMs = positionMs
            anchorRealtime = nowReal
            lastSetMs = positionMs
            if (jumped) {
                active.clear()
                nextIndex = firstAtOrAfter(positionMs)
                lastDuplicateText = ""
                lastDuplicateAt = 0
            }
            if (showDanmaku) invalidate()
            return
        }
        val expected = currentTimeMs()
        val delta = positionMs - expected
        val oldFlight = flightSeconds()
        val oldFixed = fixedSeconds()
        val rateChanged = abs(nextRate - playbackRate) > 0.001f
        val lastJump = (positionMs - lastSetMs).let { it > 1800L || it < -800L }
        playbackRate = nextRate
        val newFlight = flightSeconds()
        val newFixed = fixedSeconds()
        lastSetMs = positionMs
        if (lastJump || abs(delta) > 160L || rateChanged) {
            rescaleActive(expected, positionMs, oldFlight, newFlight, oldFixed, newFixed)
            anchorPositionMs = positionMs
            anchorRealtime = nowReal
            if (lastJump) {
                nextIndex = firstAtOrAfter(positionMs)
                lastDuplicateText = ""
                lastDuplicateAt = 0
            } else if (delta > 0L) {
                // Do not replay every skipped bullet after a buffering stall.
                while (nextIndex < items.size && items[nextIndex].timeMs < positionMs - CATCH_UP_MS) nextIndex++
            }
        }
        if (!showDanmaku) return
        if (active.isNotEmpty() || nextIndex < items.size) scheduleNextFrame() else invalidate()
    }

    private fun rescaleActive(
        expected: Long,
        target: Long,
        oldFlight: Float,
        newFlight: Float,
        oldFixed: Float,
        newFixed: Float,
    ) {
        var index = 0
        while (index < active.size) {
            val entry = active[index]
            val oldLife = if (entry.fixed) oldFixed else oldFlight
            val newLife = if (entry.fixed) newFixed else newFlight
            val progress = (expected - entry.spawnTimeMs) / 1000f / oldLife
            if (progress < -0.05f || progress > 1f) {
                active.removeAt(index)
                continue
            }
            entry.spawnTimeMs = target - (progress.coerceAtLeast(0f) * newLife * 1000f).toLong()
            index++
        }
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        val position = currentTimeMs()
        playing = value
        anchorPositionMs = position
        anchorRealtime = SystemClock.elapsedRealtime()
        removeCallbacks(wake)
        if (value) scheduleNextFrame() else invalidate()
    }

    fun currentTimeMs(): Long {
        if (!playing) return anchorPositionMs
        return anchorPositionMs + ((SystemClock.elapsedRealtime() - anchorRealtime) * playbackRate).toLong()
    }

    fun clear() {
        items.clear()
        active.clear()
        nextIndex = 0
        lastDuplicateText = ""
        lastDuplicateAt = 0
        removeCallbacks(wake)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (playing) scheduleNextFrame()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(wake)
        super.onDetachedFromWindow()
    }

    private fun scheduleNextFrame() {
        removeCallbacks(wake)
        if (!playing || !showDanmaku || !isAttachedToWindow) return
        if (active.isNotEmpty()) {
            postInvalidateOnAnimation()
            return
        }
        if (nextIndex >= items.size) return
        val waitMs = (items[nextIndex].timeMs - currentTimeMs()).coerceAtLeast(0L)
        if (waitMs <= 16L) postInvalidateOnAnimation() else postDelayed(wake, waitMs)
    }

    private fun blocked(text: String): Boolean = blockWords.any { it.isNotBlank() && text.contains(it, true) }

    // Flight time is measured in media seconds. When the player changes speed
    // the comment simply advances faster with the media clock; it is never
    // rescaled or replayed as if the old timestamp window were new.
    private fun flightSeconds(): Float =
        (8.0f * 100f / speedPercent.coerceIn(50, 200)).coerceIn(1.0f, 60.0f)

    private fun fixedSeconds(): Float = 4.0f

    private fun ensureMeasured(item: Item) {
        val size = textPaint.textSize
        if (item.segmentWidths != null && abs(item.measuredTextSize - size) < 0.01f) return
        val emojiSize = size * 1.12f
        val widths = FloatArray(item.segments.size)
        var total = 0f
        for (i in item.segments.indices) {
            val segment = item.segments[i]
            val url = segment.url
            val width = if (url != null && url !in emojiFailed) emojiSize else textPaint.measureText(segment.text)
            widths[i] = width
            total += width
        }
        item.segmentWidths = widths
        item.width = max(1f, total)
        item.measuredTextSize = size
    }

    override fun onDraw(canvas: Canvas) {
        if (!showDanmaku || items.isEmpty()) return
        val time = currentTimeMs()
        val viewWidth = width.toFloat()
        if (viewWidth <= 0f || height <= 0) return
        val top = topInsetPx.coerceIn(0, height / 2).toFloat()
        val available = (height - top).coerceAtLeast(1f)
        // Keep the danmaku band at the top half of the player, like Douyin /
        // MyDouyin: "显示区域" scales that band without pushing rows downward.
        val usableHeight = available * (areaPercent / 100f) * 0.5f
        val lineHeight = textPaint.textSize * 1.45f
        val lanes = max(1, (usableHeight / lineHeight).toInt()).coerceAtMost(MAX_LANES)
        val densityAlpha = (opacityPercent / 100f * 255).toInt().coerceIn(0, 255)

        // Spawn every comment whose scheduled timestamp has passed. The lane
        // collision maths uses item.timeMs, not the current frame time, so a
        // late frame never changes spacing or speed.
        while (nextIndex < items.size && items[nextIndex].timeMs <= time) {
            val item = items[nextIndex++]
            if (active.size >= MAX_ACTIVE) continue
            if (time - item.timeMs > CATCH_UP_MS) continue // stale after a stall/seek
            if (!item.id.startsWith("local-") && lastDuplicateText == item.text &&
                item.timeMs - lastDuplicateAt < DUPLICATE_WINDOW_MS
            ) continue
            lastDuplicateText = item.text
            lastDuplicateAt = item.timeMs
            spawn(item, time, viewWidth, lanes, lineHeight)
        }

        textPaint.alpha = densityAlpha
        val flight = flightSeconds()
        val fixed = fixedSeconds()
        var index = 0
        while (index < active.size) {
            val entry = active[index]
            val elapsed = (time - entry.spawnTimeMs) / 1000f
            if (elapsed > (if (entry.fixed) fixed else flight) || elapsed < 0f) {
                active.removeAt(index)
                continue
            }
            val baseline = top + (entry.lane + 1) * entry.laneHeight
            textPaint.color = entry.item.color
            if (entry.fixed) {
                drawSegments(canvas, entry, (viewWidth - entry.width) / 2f, baseline)
            } else {
                val span = viewWidth + entry.width
                val x = viewWidth - (elapsed / flight) * span
                drawSegments(canvas, entry, x, baseline)
            }
            index++
        }
        scheduleNextFrame()
    }

    private fun spawn(
        item: Item,
        frameTime: Long,
        viewWidth: Float,
        lanes: Int,
        lineHeight: Float,
    ) {
        ensureMeasured(item)
        val width = item.width
        val widths = item.segmentWidths ?: FloatArray(0)
        val bitmaps = if (item.segments.any { it.url != null }) arrayOfNulls<Bitmap>(item.segments.size) else null
        val start = item.timeMs
        if (item.mode == "top" || item.mode == "bottom") {
            val bottom = item.mode == "bottom"
            val lane = findFixedLane(bottom, start, lanes)
            if (lane < 0) return
            active.add(
                Active(item, lane, width, start, lineHeight, item.segments, widths, fixed = true, bottom = bottom, bitmaps)
            )
            return
        }
        val lane = findScrollLane(start, width, viewWidth, lanes)
        if (lane < 0) return
        active.add(
            Active(item, lane, width, start, lineHeight, item.segments, widths, fixed = false, bottom = false, bitmaps)
        )
    }

    private fun findScrollLane(startMs: Long, width: Float, viewWidth: Float, lanes: Int): Int {
        val gap = textPaint.textSize * 0.75f
        val flight = flightSeconds()
        for (lane in 0 until lanes) {
            var newest: Active? = null
            for (i in 0 until active.size) {
                val entry = active[i]
                if (entry.lane != lane || entry.fixed) continue
                if (newest == null || entry.spawnTimeMs > newest.spawnTimeMs) newest = entry
            }
            if (newest == null) return lane
            if (keepsClear(newest, startMs, width, viewWidth, flight, gap)) return lane
        }
        return -1
    }

    /**
     * Port of MyDouyin's lane invariant: the new bullet starts at the right
     * edge with enough gap from the tail, and a wider/faster bullet cannot
     * catch the previous one before it has completely left the screen.
     */
    private fun keepsClear(
        tail: Active,
        startMs: Long,
        width: Float,
        viewWidth: Float,
        flightSeconds: Float,
        gap: Float,
    ): Boolean {
        val dt = (startMs - tail.spawnTimeMs) / 1000f
        if (dt < 0f) return false
        val v0 = (viewWidth + tail.width) / flightSeconds
        val v = (viewWidth + width) / flightSeconds
        if (dt * v0 < tail.width + gap) return false
        if (v > v0 && (flightSeconds - dt) * v > viewWidth - gap) return false
        return true
    }

    private fun findFixedLane(bottom: Boolean, startMs: Long, lanes: Int): Int {
        val fixedMs = (fixedSeconds() * 1000f).toLong()
        for (offset in 0 until lanes) {
            val lane = if (bottom) lanes - 1 - offset else offset
            var busy = false
            for (i in 0 until active.size) {
                val entry = active[i]
                if (entry.lane == lane && entry.fixed && entry.bottom == bottom &&
                    startMs - entry.spawnTimeMs < fixedMs
                ) {
                    busy = true
                    break
                }
            }
            if (!busy) return lane
        }
        return -1
    }

    private fun drawSegments(canvas: Canvas, entry: Active, x: Float, baseline: Float) {
        val emojiSize = textPaint.textSize * 1.12f
        var cx = x
        emojiPaint.alpha = textPaint.alpha
        for (i in entry.segments.indices) {
            val segment = entry.segments[i]
            val url = segment.url
            val segmentWidth = entry.segmentWidths.getOrElse(i) { 0f }
            if (url == null) {
                canvas.drawText(segment.text, cx, baseline, textPaint)
                cx += segmentWidth
                continue
            }
            var bitmap = entry.bitmaps?.get(i)
            if (bitmap == null) {
                bitmap = HongguoEmoji.bitmap(url)
                if (bitmap != null) entry.bitmaps?.set(i, bitmap)
            }
            if (bitmap != null) {
                val top = baseline - textPaint.textSize * 1.05f
                emojiRect.set(cx, top, cx + emojiSize, top + emojiSize)
                canvas.drawBitmap(bitmap, null, emojiRect, emojiPaint)
                cx += emojiSize
            } else {
                if (url !in emojiLoading && url !in emojiFailed) {
                    emojiLoading.add(url)
                    HongguoEmoji.load(context, url) { loaded ->
                        emojiLoading.remove(url)
                        if (loaded == null) emojiFailed.add(url)
                        postInvalidate()
                    }
                }
                canvas.drawText(segment.text, cx, baseline, textPaint)
                cx += segmentWidth
            }
        }
    }

    companion object {
        private const val MAX_ACTIVE = 140
        private const val MAX_CHARS = 60
        private const val MAX_LANES = 96
        private const val CATCH_UP_MS = 1000L
        private const val DUPLICATE_WINDOW_MS = 1500L
    }
}
