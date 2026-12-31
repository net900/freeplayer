package cn.freeplayer.mini.feature.detail

import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.model.BadgeStyle
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.UiDisplay
import cn.freeplayer.mini.core.ui.Ui
import coil.dispose
import coil.load
import coil.size.Scale

/** A compact poster rail for companion works. */
internal class DetailShelf(private val widthDp: Int, private val tv: Boolean, private val open: ((Item) -> Unit)?, private val landscape: Boolean = false, private val showDuration: Boolean = false, private val previewEnabled: Boolean = false, private val display: UiDisplay = UiDisplay()) :
    ListAdapter<Item, DetailShelf.Card>(Diff) {
    class Card(root: View, val art: FrameLayout, val cover: ImageView, val fallback: TextView, val title: TextView, val caption: TextView, val video: VideoView, val previewLoading: ProgressBar, val previewHint: TextView, val badgeRow: LinearLayout, val durationView: TextView) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Card {
        val context = parent.context
        val ink = DetailInk(context)
        val column = Ui.column(context).apply {
            gravity = Gravity.TOP
            layoutParams = RecyclerView.LayoutParams(Ui.dp(context, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT)
            if (open != null) {
                isFocusable = true
                ink.focus(this)
            }
            val pad = Ui.dp(context, 4)
            setPadding(pad, pad, pad, pad)
        }
        val art = FrameLayout(context).apply {
            background = Ui.rounded(context, ink.surface, 8f)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val cover = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val fallback = Ui.display(context, "", if (tv) 21f else 17f, ink.sand, maxLines = 4).apply {
            gravity = Gravity.START or Gravity.BOTTOM
            val pad = Ui.dp(context, 10)
            setPadding(pad, pad, pad, pad)
        }
        art.addView(fallback)
        art.addView(cover)
        val video = VideoView(context).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        art.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val previewLoading = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            visibility = View.GONE
        }
        art.addView(previewLoading, FrameLayout.LayoutParams(Ui.dp(context, 26), Ui.dp(context, 26), Gravity.CENTER))
        val previewHint = Ui.text(context, "预览加载中…", 9.5f, android.graphics.Color.WHITE, maxLines = 1).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(context, 0xA60B0F17.toInt(), 4f)
            setPadding(Ui.dp(context, 5), Ui.dp(context, 2), Ui.dp(context, 5), Ui.dp(context, 2))
            visibility = View.GONE
        }
        art.addView(previewHint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            topMargin = Ui.dp(context, 34)
        })
        val badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        art.addView(badgeRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = Ui.dp(context, 5)
            bottomMargin = Ui.dp(context, 5)
        })
        val durationView = Ui.text(context, "", 9.5f, android.graphics.Color.WHITE, maxLines = 1).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(context, 0xB8111318.toInt(), 4f)
            setPadding(Ui.dp(context, 5), Ui.dp(context, 1), Ui.dp(context, 5), Ui.dp(context, 1))
            visibility = View.GONE
        }
        art.addView(durationView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = Ui.dp(context, 5)
            bottomMargin = Ui.dp(context, 5)
        })
        val title = Ui.text(context, "", if (tv) 16f else 14f, ink.text, bold = true, maxLines = 2)
        val caption = Ui.text(context, "", if (tv) 14f else 12f, ink.quiet, maxLines = 1)
        val artHeight = if (landscape) (widthDp - 8) * 9 / 16 else (widthDp - 8) * 3 / 2
        column.addView(art, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, artHeight)))
        column.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 6) })
        column.addView(caption, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 3) })
        return Card(column, art, cover, fallback, title, caption, video, previewLoading, previewHint, badgeRow, durationView)
    }

    override fun onBindViewHolder(holder: Card, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        // Reused holders must never keep showing the previous card's cover while
        // the new request loads (or if it fails); clear and tag before loading.
        holder.cover.dispose()
        holder.cover.setImageDrawable(null)
        holder.cover.tag = item.cover
        holder.fallback.text = item.title
        holder.fallback.visibility = View.VISIBLE
        if (!item.cover.isBlank() && !item.cover.equals("null", ignoreCase = true)) {
            holder.cover.load(item.cover) {
                scale(Scale.FILL)
                crossfade(false)
                listener(
                    onSuccess = { _, _ ->
                        if (holder.cover.tag == item.cover) holder.fallback.visibility = View.GONE
                    },
                    onError = { _, _ ->
                        if (holder.cover.tag == item.cover) {
                            holder.cover.setImageDrawable(null)
                            holder.fallback.visibility = View.VISIBLE
                        }
                    },
                )
            }
        }
        holder.title.text = item.title
        val seconds = item.durationSec()
        val duration = if (showDuration && seconds > 0) {
            val h = seconds / 3600
            val m = (seconds % 3600) / 60
            val sec = seconds % 60
            if (h > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, sec)
            else String.format(java.util.Locale.ROOT, "%d:%02d", m, sec)
        } else ""
        holder.caption.text = listOf(
            item.displaySubtitle.ifBlank { item.badges.take(2).joinToString(" · ") },
            duration,
        ).filter { it.isNotBlank() }.joinToString(" · ")
        holder.caption.visibility = if (holder.caption.text.isBlank()) View.GONE else View.VISIBLE
        holder.badgeRow.removeAllViews()
        if (display.showBadges) {
            item.badges.take(2).forEach { label ->
                val style: BadgeStyle? = display.badgeStyles[label]
                val bg = runCatching { android.graphics.Color.parseColor(style?.bg?.trim()) }.getOrDefault(defaultBadgeColor(label))
                val fg = runCatching { android.graphics.Color.parseColor(style?.fg?.trim()) }.getOrDefault(android.graphics.Color.WHITE)
                val chip = TextView(context).apply {
                    text = label
                    setTextColor(fg)
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(Ui.dp(context, 5), Ui.dp(context, 1), Ui.dp(context, 5), Ui.dp(context, 1))
                    background = Ui.rounded(context, bg, 4f)
                }
                holder.badgeRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = Ui.dp(context, 3)
                })
            }
        }
        holder.badgeRow.visibility = if (holder.badgeRow.childCount > 0) View.VISIBLE else View.GONE
        holder.durationView.visibility = if (showDuration && seconds > 0) View.VISIBLE else View.GONE
        if (showDuration && seconds > 0) holder.durationView.text = duration
        if (open != null) {
            val preview = item.previewUrl()
            holder.itemView.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index !in currentList.indices) return@setOnClickListener
                if (previewEnabled && preview.isNotBlank()) {
                    if (holder.video.visibility == View.VISIBLE) {
                        holder.video.stopPlayback()
                        holder.video.visibility = View.GONE
                        holder.previewLoading.visibility = View.GONE
                        holder.previewHint.visibility = View.GONE
                        open.invoke(getItem(index))
                    } else {
                        holder.video.visibility = View.VISIBLE
                        holder.previewLoading.visibility = View.VISIBLE
                        holder.previewHint.visibility = View.VISIBLE
                        holder.video.setOnPreparedListener { mp ->
                            mp.setVolume(0f, 0f)
                            mp.isLooping = true
                            mp.start()
                            holder.previewLoading.visibility = View.GONE
                            holder.previewHint.visibility = View.GONE
                        }
                        holder.video.setOnErrorListener { _, _, _ ->
                            holder.video.stopPlayback()
                            holder.video.visibility = View.GONE
                            holder.previewLoading.visibility = View.GONE
                            holder.previewHint.visibility = View.GONE
                            open.invoke(getItem(index))
                            true
                        }
                        holder.video.setVideoURI(Uri.parse(preview), cn.freeplayer.mini.core.player.MediaRequestPolicy.headersFor(preview))
                    }
                } else {
                    open.invoke(getItem(index))
                }
            }
            holder.itemView.contentDescription = listOf(item.title, holder.caption.text).filter { it.isNotBlank() }.joinToString(", ")
        }
    }

    override fun onViewRecycled(holder: Card) {
        holder.video.stopPlayback()
        holder.video.visibility = View.GONE
        holder.previewLoading.visibility = View.GONE
        holder.previewHint.visibility = View.GONE
        holder.cover.dispose()
        holder.cover.tag = null
        holder.cover.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    private fun defaultBadgeColor(label: String): Int = when {
        label.contains("中文字幕") || label.contains("英文字幕") -> 0xFFB91C1C.toInt()
        label.contains("无码") -> 0xFF1D4ED8.toInt()
        else -> 0xFF334155.toInt()
    }

    private object Diff : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Item, newItem: Item) =
            oldItem.title == newItem.title && oldItem.cover == newItem.cover &&
                oldItem.displaySubtitle == newItem.displaySubtitle &&
                oldItem.badges.firstOrNull() == newItem.badges.firstOrNull()
    }
}
