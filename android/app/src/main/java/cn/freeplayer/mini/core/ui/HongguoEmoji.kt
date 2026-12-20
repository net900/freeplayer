package cn.freeplayer.mini.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.util.LruCache
import android.widget.TextView
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hongguo/Douyin shortcode emoji map and async image loader. Tokens such as
 * [吃瓜] or its alias [笑哭] are replaced with inline images in comments and
 * danmaku while the token itself remains the accessible label/fallback.
 */
object HongguoEmoji {
    data class Segment(val text: String, val url: String? = null)

    private val token = Regex("\\[[^\\[\\]]{1,12}\\]")
    private val lock = Any()
    private val drawables = LruCache<String, Drawable>(96)
    private val loading = HashSet<String>()
    private val waiters = HashMap<String, MutableList<(Drawable?) -> Unit>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var map: Map<String, String> = emptyMap()
        private set

    fun setMap(value: Map<String, String>) {
        if (value.isEmpty()) return
        synchronized(lock) { map = value }
    }

    fun drawable(url: String): Drawable? = synchronized(lock) { drawables.get(url) }

    fun bitmap(url: String): Bitmap? = (drawable(url) as? BitmapDrawable)?.bitmap

    fun load(context: Context, url: String, onReady: (Drawable?) -> Unit = {}) {
        val app = context.applicationContext
        val cached = synchronized(lock) { drawables.get(url) }
        if (cached != null) {
            onReady(cached)
            return
        }
        synchronized(lock) {
            val list = waiters.getOrPut(url) { mutableListOf() }
            list.add(onReady)
            if (!loading.add(url)) return
        }
        scope.launch {
            val result = runCatching {
                val request = ImageRequest.Builder(app)
                    .data(url)
                    .size(96)
                    .allowHardware(false)
                    .build()
                app.imageLoader.execute(request).drawable
            }.getOrNull()
            val callbacks = synchronized(lock) {
                loading.remove(url)
                if (result != null) drawables.put(url, result)
                waiters.remove(url).orEmpty()
            }
            withContext(Dispatchers.Main.immediate) {
                callbacks.forEach { it(result) }
            }
        }
    }

    fun segments(text: String, mapping: Map<String, String> = map): List<Segment> {
        if (mapping.isEmpty() || text.indexOf('[') < 0) return listOf(Segment(text))
        val out = ArrayList<Segment>()
        var last = 0
        for (match in token.findAll(text)) {
            val name = match.value
            val url = mapping[name] ?: continue
            if (match.range.first > last) out.add(Segment(text.substring(last, match.range.first)))
            out.add(Segment(name, url))
            last = match.range.last + 1
        }
        if (last < text.length) out.add(Segment(text.substring(last)))
        if (out.isEmpty() || out.none { it.url != null }) return listOf(Segment(text))
        return out
    }

    fun apply(view: TextView, text: String) {
        val segs = segments(text, map)
        if (segs.size == 1 && segs[0].url == null) {
            view.text = text
            return
        }
        val size = (view.textSize * 1.12f).toInt().coerceAtLeast(12)
        val color = view.currentTextColor
        val sb = SpannableStringBuilder()
        for (seg in segs) {
            val url = seg.url
            if (url == null) {
                sb.append(seg.text)
                continue
            }
            val start = sb.length
            sb.append("\uFFFC")
            val image = drawable(url)
            val span = EmojiSpan(seg.text, size, image, color)
            sb.setSpan(span, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (image == null) {
                load(view.context, url) { loaded ->
                    if (loaded != null) {
                        span.setImage(loaded)
                        view.requestLayout()
                        view.invalidate()
                    }
                }
            }
        }
        view.text = sb
    }

    private class EmojiSpan(
        private val token: String,
        private val size: Int,
        @Volatile private var image: Drawable?,
        private val color: Int,
    ) : ReplacementSpan() {
        fun setImage(value: Drawable) {
            image = value
        }

        override fun getSize(
            paint: Paint,
            text: CharSequence,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?,
        ): Int {
            val value = image
            if (value == null) {
                if (fm != null) {
                    val metrics = paint.fontMetricsInt
                    fm.ascent = metrics.ascent
                    fm.descent = metrics.descent
                    fm.top = metrics.top
                    fm.bottom = metrics.bottom
                    fm.leading = metrics.leading
                }
                return paint.measureText(token).toInt().coerceAtLeast(size)
            }
            return size
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint,
        ) {
            val value = image
            if (value == null) {
                val previous = paint.color
                paint.color = color
                canvas.drawText(token, x, y.toFloat(), paint)
                paint.color = previous
                return
            }
            val metrics = paint.fontMetricsInt
            val glyphHeight = metrics.descent - metrics.ascent
            val topY = y + metrics.ascent + (glyphHeight - size) / 2
            val save = canvas.save()
            canvas.translate(x, topY.toFloat())
            value.setBounds(0, 0, size, size)
            value.draw(canvas)
            canvas.restoreToCount(save)
        }
    }
}
