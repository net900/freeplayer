package cn.freeplayer.mini.core.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import cn.freeplayer.mini.core.model.DanmakuLine
import cn.freeplayer.mini.core.ui.HongguoEmoji
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Minimal danmaku renderer. One canvas, no per-frame allocations, bounded
 * tracks and active count. Time follows the player with interpolation so the
 * text scrolls smoothly between 500 ms position callbacks.
 */
class DanmakuView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private data class Item(
        val id: String,
        val timeMs: Long,
        val text: String,
        val color: Int,
        val mode: String,
        val userName: String,
        val segments: List<HongguoEmoji.Segment> = listOf(HongguoEmoji.Segment(text)),
    )

    private class Active(
        val item: Item,
        var lane: Int,
        val width: Float,
        val spawnTimeMs: Long,
        val laneHeight: Float,
        val segments: List<HongguoEmoji.Segment>,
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
            field = value
            visibility = if (value) VISIBLE else GONE
            if (!value) {
                active.clear()
                removeCallbacks(wake)
            } else if (playing) scheduleNextFrame()
            invalidate()
        }

    var fontSp: Int = 15
        set(value) {
            field = value.coerceIn(10, 28)
            textPaint.textSize = value * resources.displayMetrics.scaledDensity
            invalidate()
        }
    var opacityPercent: Int = 90
        set(value) {
            field = value.coerceIn(20, 100)
            invalidate()
        }
    var speedPercent: Int = 100
        set(value) {
            field = value.coerceIn(50, 200)
            invalidate()
        }
    var areaPercent: Int = 100
        set(value) {
            field = value.coerceIn(25, 100)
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
    private val laneFreeAt = LongArray(32)
    private var nextIndex = 0
    private var anchorPositionMs = 0L
    private var anchorRealtime = 0L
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
        sourceLines = lines
        lastSetMs = 0
        rebuildLines()
    }

    private fun rebuildLines() {
        items.clear()
        active.clear()
        nextIndex = 0
        for (line in sourceLines) {
            val text = if (showUser && line.userName.isNotEmpty()) "${line.userName}: ${line.text}" else line.text
            if (text.isBlank()) continue
            if (blocked(text)) continue
            val color = runCatching { Color.parseColor(line.color) }.getOrDefault(Color.WHITE)
            items.add(
                Item(
                    id = line.id,
                    timeMs = (line.time * 1000).toLong().coerceAtLeast(0),
                    text = text,
                    color = color,
                    mode = line.mode,
                    userName = line.userName,
                    segments = HongguoEmoji.segments(text, emojiMap),
                )
            )
        }
        items.sortBy { it.timeMs }
        val now = currentTimeMs()
        nextIndex = items.indexOfFirst { it.timeMs > now }.let { if (it < 0) items.size else it }
        removeCallbacks(wake)
        if (playing) scheduleNextFrame() else invalidate()
    }

    fun addLocal(line: DanmakuLine) {
        val text = if (showUser && line.userName.isNotEmpty()) "${line.userName}: ${line.text}" else line.text
        if (text.isBlank()) return
        val color = runCatching { Color.parseColor(line.color) }.getOrDefault(Color.WHITE)
        val now = currentTimeMs()
        val item = Item(
            line.id,
            now,
            text,
            color,
            line.mode,
            line.userName,
            HongguoEmoji.segments(text, emojiMap),
        )
        items.add(item)
        items.sortBy { it.timeMs }
        val index = items.indexOf(item)
        if (index >= 0 && index < nextIndex) nextIndex = index
        removeCallbacks(wake)
        if (playing) scheduleNextFrame() else invalidate()
    }

    fun setTime(positionMs: Long) {
        if (positionMs < 0) return
        if (abs(positionMs - lastSetMs) > 1800 || positionMs < lastSetMs - 800) {
            // Seek: clear the screen and advance the cursor without replaying
            // every missed comment.
            active.clear()
            laneFreeAt.fill(0)
            nextIndex = items.indexOfFirst { it.timeMs > positionMs }.let { if (it < 0) items.size else it }
        }
        lastSetMs = positionMs
        anchorPositionMs = positionMs
        anchorRealtime = SystemClock.elapsedRealtime()
        if (!showDanmaku) return
        if (playing) {
            removeCallbacks(wake)
            if (active.isNotEmpty() || nextIndex < items.size) scheduleNextFrame()
        } else {
            invalidate()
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
        return anchorPositionMs + (SystemClock.elapsedRealtime() - anchorRealtime)
    }

    fun clear() {
        items.clear()
        active.clear()
        nextIndex = 0
        removeCallbacks(wake)
        invalidate()
    }

    private fun rebuildFilter() {
        rebuildLines()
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

    override fun onDraw(canvas: Canvas) {
        if (!showDanmaku || items.isEmpty()) return
        val time = currentTimeMs()
        val width = width.toFloat()
        val usableHeight = height * (areaPercent / 100f)
        val lineHeight = textPaint.textSize * 1.45f
        val lanes = max(1, (usableHeight / lineHeight).toInt()).coerceAtMost(24)
        if (laneFreeAt.size < lanes) {
            // Fixed-size array is enough for 32 lanes; 24 is the hard ceiling.
        }
        val densityAlpha = (opacityPercent / 100f * 255).toInt().coerceIn(0, 255)

        // Spawn everything whose timestamp has passed since the previous frame.
        while (nextIndex < items.size && items[nextIndex].timeMs <= time) {
            val item = items[nextIndex++]
            if (active.size >= MAX_ACTIVE) continue
            if (time - item.timeMs > 2500) continue // don't dump stale items after a seek
            if (!item.id.startsWith("local-") && lastDuplicateText == item.text && time - lastDuplicateAt < 1500) continue
            lastDuplicateText = item.text
            lastDuplicateAt = time
            spawn(canvas, item, time, width, lanes, lineHeight)
        }

        textPaint.alpha = densityAlpha
        val iterator = active.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val y = (entry.lane + 1) * entry.laneHeight
            textPaint.color = entry.item.color
            if (entry.item.mode == "top" || entry.item.mode == "bottom") {
                val elapsed = (time - entry.spawnTimeMs) / 1000f
                if (elapsed > FIXED_SECONDS || elapsed < 0f) {
                    iterator.remove()
                    continue
                }
                drawSegments(canvas, entry.segments, (width - entry.width) / 2f, y)
            } else {
                val elapsed = (time - entry.spawnTimeMs) / 1000f
                if (elapsed < 0f) continue
                val span = width + entry.width
                val seconds = scrollSeconds(span)
                if (elapsed > seconds) {
                    iterator.remove()
                    continue
                }
                val x = width - (elapsed / seconds) * span
                drawSegments(canvas, entry.segments, x, y)
            }
        }
        scheduleNextFrame()
    }

    private fun spawn(
        canvas: Canvas,
        item: Item,
        time: Long,
        width: Float,
        lanes: Int,
        lineHeight: Float,
    ) {
        val raw = if (item.text.length > MAX_CHARS) item.text.take(MAX_CHARS - 1) + "…" else item.text
        val segments = if (raw == item.text) item.segments else HongguoEmoji.segments(raw, emojiMap)
        textPaint.alpha = 255
        textPaint.color = item.color
        val textWidth = measureSegments(segments)
        val mode = item.mode.lowercase()
        var lane: Int
        if (mode == "top" || mode == "bottom") {
            lane = findFixedLane(mode, time, lanes)
            if (lane < 0) return
            active.add(Active(item, lane, textWidth, time, lineHeight, segments))
            return
        }
        lane = findScrollLane(width, textWidth, time)
        if (lane < 0) return
        active.add(Active(item, lane, textWidth, time, lineHeight, segments))
    }

    private fun findScrollLane(width: Float, textWidth: Float, time: Long): Int {
        val gap = textPaint.textSize * 0.8f
        for (lane in 0 until min(laneCount(), 24)) {
            var newest: Active? = null
            for (entry in active) {
                if (entry.lane == lane && entry.item.mode != "top" && entry.item.mode != "bottom") {
                    if (newest == null || entry.spawnTimeMs > newest.spawnTimeMs) newest = entry
                }
            }
            if (newest == null) return lane
            val elapsed = ((time - newest.spawnTimeMs) / 1000f).coerceAtLeast(0f)
            val span = width + newest.width
            val seconds = scrollSeconds(span)
            val x = width - (elapsed / seconds) * span
            if (x + newest.width + gap < width) return lane
        }
        return -1
    }

    private fun findFixedLane(mode: String, time: Long, lanes: Int): Int {
        val start = ((time / 1000) % lanes).toInt()
        for (offset in 0 until lanes) {
            val lane = (start + offset) % lanes
            var busy = false
            for (entry in active) {
                if (entry.lane == lane && (entry.item.mode == "top" || entry.item.mode == "bottom")) {
                    if ((time - entry.spawnTimeMs) / 1000f < FIXED_SECONDS) {
                        busy = true
                        break
                    }
                }
            }
            if (!busy) return lane
        }
        return -1
    }

    private fun laneCount(): Int {
        val usable = height * (areaPercent / 100f)
        return max(1, (usable / (textPaint.textSize * 1.45f)).toInt())
    }

    private fun scrollSeconds(span: Float): Float {
        val base = 8.0f / (speedPercent / 100f)
        val distanceFactor = span / max(1f, width.toFloat())
        return (base * (0.65f + 0.35f * distanceFactor)).coerceIn(3.5f, 16f)
    }

    private fun measureSegments(segments: List<HongguoEmoji.Segment>): Float {
        var total = 0f
        val emojiSize = textPaint.textSize * 1.12f
        for (segment in segments) {
            val url = segment.url
            total += if (url != null && url !in emojiFailed) emojiSize else textPaint.measureText(segment.text)
        }
        return total
    }

    private fun drawSegments(canvas: Canvas, segments: List<HongguoEmoji.Segment>, x: Float, baseline: Float) {
        val emojiSize = textPaint.textSize * 1.12f
        var cx = x
        emojiPaint.alpha = textPaint.alpha
        for (segment in segments) {
            val url = segment.url
            if (url == null) {
                canvas.drawText(segment.text, cx, baseline, textPaint)
                cx += textPaint.measureText(segment.text)
                continue
            }
            val bitmap = HongguoEmoji.bitmap(url)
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
                cx += textPaint.measureText(segment.text)
            }
        }
    }

    private fun textFor(item: Item): String =
        if (item.text.length > MAX_CHARS) item.text.take(MAX_CHARS - 1) + "…" else item.text

    companion object {
        private const val MAX_ACTIVE = 140
        private const val MAX_CHARS = 60
        private const val FIXED_SECONDS = 4.0f
    }
}