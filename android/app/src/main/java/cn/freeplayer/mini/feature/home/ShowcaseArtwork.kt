package cn.freeplayer.mini.feature.home

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.widget.ImageView
import cn.freeplayer.mini.core.model.Item
import coil.dispose
import coil.load
import coil.size.Scale

// Item.backdrop() deliberately falls back to cover. That is useful for history,
// never for the carousel: the source must supply separate landscape artwork.
internal fun Item.bannerUrl(): String = extraString("backdrop").trim().takeUnless {
    it == cover.trim() || it.equals("null", ignoreCase = true)
}.orEmpty()

// A stand-alone URL is only a candidate until the decoded drawable is verified.
internal fun isLandscapeBanner(width: Int, height: Int): Boolean = height > 0 && width > height

internal fun catalogBanners(items: List<Item>): List<Item> = items.asSequence()
    .filter { it.id.isNotBlank() && it.bannerUrl().isNotEmpty() }
    .distinctBy { it.id }
    .take(5)
    .toList()

internal fun showcaseImage(item: Item, style: ShowcaseShelf.Style): String =
    if (style == ShowcaseShelf.Style.RESUME) item.bannerUrl().ifBlank { item.cover } else item.cover

/** Use one view-sized decode. Bias vertical crop toward the top of portrait
 * artwork so that a landscape thumbnail keeps faces rather than the credits. */
internal class ShowcaseArtwork(context: Context) : ImageView(context) {
    private val crop = Matrix()

    init { scaleType = ScaleType.MATRIX }

    fun show(url: String) {
        if (url.isBlank()) {
            dispose()
            setImageDrawable(null)
        } else load(url) {
            scale(Scale.FILL)
            crossfade(false)
        }
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        adjustCrop()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        adjustCrop()
    }

    private fun adjustCrop() {
        val image = drawable ?: return
        val w = image.intrinsicWidth
        val h = image.intrinsicHeight
        if (w <= 0 || h <= 0 || width <= 0 || height <= 0) return
        val scale = maxOf(width.toFloat() / w, height.toFloat() / h)
        crop.setScale(scale, scale)
        crop.postTranslate((width - w * scale) * .5f, (height - h * scale) * if (h > w) .18f else .5f)
        imageMatrix = crop
    }
}
