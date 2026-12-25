package cn.freeplayer.mini.feature.home

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView

internal fun homeMetadata(context: Context, item: Item): String = buildList {
    if (item.episodeCount > 0) add(context.getString(R.string.feed_episode_count, item.episodeCount))
    addAll(item.badges.take(2))
    addAll(item.tags.take(3))
}.filter { it.isNotBlank() && it != item.title }.distinct().take(3).joinToString("  ·  ")
    .ifBlank { item.updatedAt.takeUnless { it == item.title }.orEmpty() }

internal fun TextView.homeShadow() {
    val density = resources.displayMetrics.density
    setShadowLayer(2f * density, 0f, density, 0x55000000)
}

internal fun View.homeFocus(scale: Float = 1.06f) = FocusHelper.attach(this, scale)

internal open class HomeMasthead(context: Context) : LinearLayout(context) {
    private val tv = Tokens.isTv(context)
    private val edge = Ui.dp(context, when { tv -> 48; Tokens.isTablet(context) -> 18; else -> 10 })
    private val target = Ui.dp(context, if (tv) 56 else 48)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        clipChildren = false
        applySafeArea(0, 0, 0)
    }

    fun applySafeArea(left: Int, top: Int, right: Int) {
        setPadding(edge + left, Ui.dp(context, if (tv) 48 else 8) + top, edge + right, 0)
    }

    fun addAction(icon: String, label: String, onClick: () -> Unit): FpIconButton {
        val button = FpIconButton(context, icon, if (tv) 56 else 48).apply {
            background = null
            setTint(Color.WHITE)
            this.icon.homeShadow()
            contentDescription = label
            setOnClickListener { onClick() }
            if (tv) homeFocus(1.16f)
        }
        addView(button, Ui.lp(target, target))
        return button
    }
}

/** The hit area is independent of the glyph and the label. */
internal class HomeAction(context: Context, icon: String, label: String) : LinearLayout(context) {
    private val tv = Tokens.isTv(context)
    private val glyphSize = if (tv) 28 else 24
    private val glyph = FpIconView(context).apply { homeShadow() }
    private val caption = Ui.text(context, label, if (tv) 19f else 16f, Color.WHITE, bold = true, maxLines = 1)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        isFocusable = true
        minimumHeight = Ui.dp(context, if (tv) 56 else 48)
        minimumWidth = minimumHeight
        caption.homeShadow()
        addView(glyph, Ui.lp(Ui.dp(context, glyphSize), Ui.dp(context, glyphSize)))
        addView(caption, Ui.lp().apply { leftMargin = Ui.dp(context, 5) })
        setAction(icon, label)
        homeFocus(1.12f)
    }

    fun setAction(icon: String, label: String) {
        glyph.setIcon(icon, glyphSize, Color.WHITE)
        caption.text = label
        contentDescription = label
    }
}
