package cn.freeplayer.mini.feature.home

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvUi
import cn.freeplayer.mini.core.ui.Ui
import kotlin.math.roundToInt

internal fun continuing(entries: List<LibraryEntry>, sourceId: String): List<LibraryEntry> = entries.asSequence()
    .filter { it.sourceId == sourceId && it.itemId.isNotBlank() && it.episodeId.isNotBlank() &&
        it.positionMs > 0 && it.positionMs < it.durationMs }
    .take(12).toList()

internal class ShowcaseShelf(
    private val style: Style,
    private val open: ((Item) -> Unit)?,
) : ListAdapter<Item, ShowcaseShelf.Holder>(Diff(style)) {
    enum class Style { RESUME, POSTERS, CHART, RELEASES }

    private var history = emptyMap<String, LibraryEntry>()

    fun submitHistory(entries: List<LibraryEntry>) {
        history = entries.associateBy { it.itemId }
        submitList(entries.map { it.toItem() })
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val colors = Tokens.dark
        val tv = Tokens.isTv(context)
        val tablet = Tokens.isTablet(context)
        val chart = style == Style.CHART
        val resume = style == Style.RESUME
        val imageWidth = when {
            resume -> when { tv -> 260; tablet -> 210; else -> 156 }
            tv -> 156
            tablet -> 140
            else -> (context.resources.configuration.screenWidthDp * .32f).toInt().coerceIn(106, 144)
        }
        val imageHeight = (imageWidth * if (resume) .5625f else 1.44f).roundToInt()
        val rankWidth = if (!chart) 0 else if (tv) 80 else 62
        val gap = Ui.dp(context, if (tv) 18 else 12)
        val card = Ui.column(context).apply {
            layoutParams = RecyclerView.LayoutParams(Ui.dp(context, imageWidth + rankWidth), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = gap
            }
            if (open != null) {
                isFocusable = true
                homeFocus()
                if (tv && BuildConfig.TV_EDITION) {
                    clipChildren = false
                    foreground = TvUi.ringForeground(context, radiusDp = 10f, strokeDp = 3f)
                }
            }
        }
        val row = Ui.row(context, Gravity.BOTTOM)
        val rank = if (chart) Ui.display(context, "", if (tv) 84f else 68f, Color.WHITE, maxLines = 1).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            typeface = Typeface.create(FpType.numeric(context), Typeface.BOLD)
            row.addView(this, Ui.lp(Ui.dp(context, rankWidth), Ui.dp(context, imageHeight)))
        } else null
        val art = FrameLayout(context).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, Ui.dp(context, if (tv && BuildConfig.TV_EDITION) 10 else 7).toFloat())
                }
            }
            clipToOutline = true
        }
        val image = ShowcaseArtwork(context)
        art.addView(image)
        val progress = if (resume) View(context).apply {
            setBackgroundColor(Color.WHITE)
            pivotX = 0f
            val track = FrameLayout(context).apply { setBackgroundColor(0x77000000) }
            track.addView(this)
            art.addView(track, Ui.frameLp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 2), Gravity.BOTTOM))
        } else null
        row.addView(art, Ui.lp(Ui.dp(context, imageWidth), Ui.dp(context, imageHeight)))
        card.addView(row)
        val title = Ui.text(context, "", when { tv -> 18f; resume -> 15f; else -> 14f }, colors.text,
            bold = true, maxLines = 1)
        val subtitle = Ui.text(context, "", if (tv) 15f else 13f, colors.textDim, maxLines = 2)
        card.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 8) })
        card.addView(subtitle, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 3) })
        return Holder(card, image, title, subtitle, rank, progress)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        val entry = history[item.id]
        holder.image.show(showcaseImage(item, style))
        holder.title.text = item.title
        val release = item.updatedAt.takeIf { style == Style.RELEASES && it.isNotBlank() }
        holder.progress?.scaleX = entry?.progress ?: 0f
        holder.subtitle.text = if (entry != null) {
            context.getString(R.string.fp_home_watched, (entry.progress * 100).toInt().coerceAtMost(99))
        } else release ?: homeMetadata(context, item)
        holder.subtitle.visibility = if (holder.subtitle.text.isBlank()) View.INVISIBLE else View.VISIBLE
        holder.rank?.apply {
            text = String.format(java.util.Locale.getDefault(), "%d", position + 1)
            val size = if (Tokens.isTv(context)) 84f else 68f
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, if (position < 9) size else size * .76f)
        }
        holder.itemView.contentDescription = when {
            holder.rank != null -> context.getString(R.string.fp_home_rank, position + 1, item.title)
            entry != null -> "${item.title}, ${holder.subtitle.text}"
            else -> item.title
        }
        if (open != null) holder.itemView.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(open)
        }
    }

    class Holder(view: View, val image: ShowcaseArtwork, val title: TextView, val subtitle: TextView,
        val rank: TextView?, val progress: View?) : RecyclerView.ViewHolder(view)

    private class Diff(private val style: Style) : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Item, newItem: Item) =
            // Progress lives in the history entry and rank comes from adapter position,
            // neither is a field of Item. Refresh these two bounded rows on submission.
            if (style == Style.RESUME || style == Style.CHART) false else
                oldItem.title == newItem.title && oldItem.cover == newItem.cover &&
                    oldItem.backdrop() == newItem.backdrop() && oldItem.updatedAt == newItem.updatedAt &&
                    oldItem.episodeCount == newItem.episodeCount &&
                    sameLabels(oldItem.badges, newItem.badges, 2) && sameLabels(oldItem.tags, newItem.tags, 3)

        private fun sameLabels(old: List<String>, new: List<String>, limit: Int): Boolean {
            for (i in 0 until limit) if (old.getOrNull(i) != new.getOrNull(i)) return false
            return true
        }
    }
}
