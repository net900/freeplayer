package cn.freeplayer.mini.core.ui.widget

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

/**
 * Poster grid used by discover/search/library. Supports rank numbers, progress
 * overlays and long-press management without a second adapter.
 */
class PosterAdapter(
    private val onClick: (Item) -> Unit,
    private val onLongClick: ((Item) -> Unit)? = null,
    private val showRank: Boolean = false,
    private val progress: ((Item) -> Float?)? = null,
    private val subtitle: ((Item) -> String?)? = null,
    private val cardWidthDp: Int? = null,
) : ListAdapter<Item, PosterAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val palette = Tokens.palette(context)
        val isTv = Tokens.isTv(context)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(0, 0, 0, 0)
        }
        val coverWrap = AspectRatioLayout(context, 1.46f)
        coverWrap.background = Ui.rounded(context, palette.surface2, 10f)
        coverWrap.clipToOutline = true
        val cover = FpCover(context, 0f).apply { clipToOutline = false }
        coverWrap.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val rankScrim = View(context).apply {
            background = Ui.scrim(
                intArrayOf(0x00000000, 0x99000000.toInt(), 0xE6000000.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
            )
            visibility = View.GONE
        }
        coverWrap.addView(rankScrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 68), Gravity.BOTTOM))
        val rank = TextView(context).apply {
            setTextColor(Tokens.videoAccent)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (isTv) 34f else 27f)
            typeface = cn.freeplayer.mini.core.ui.FpType.display(context)
            includeFontPadding = false
            gravity = Gravity.BOTTOM
            setPadding(Ui.dp(context, 9), 0, Ui.dp(context, 9), Ui.dp(context, 3))
            visibility = View.GONE
        }
        coverWrap.addView(rank, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        })
        val badge = TextView(context).apply {
            setTextColor(palette.white)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (isTv) 12f else 10.5f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = cn.freeplayer.mini.core.ui.FpType.body(context, medium = true)
            setPadding(Ui.dp(context, 7), Ui.dp(context, 3), Ui.dp(context, 7), Ui.dp(context, 3))
            background = Ui.rounded(context, 0xC00B0F17.toInt(), 5f)
            visibility = View.GONE
        }
        coverWrap.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, Ui.dp(context, 7), Ui.dp(context, 7), 0)
        })
        val progressBar = View(context).apply {
            setBackgroundColor(Tokens.dark.accent)
            visibility = View.GONE
            scaleX = 0f
            pivotX = 0f
        }
        coverWrap.addView(progressBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 2)).apply {
            gravity = Gravity.BOTTOM
        })
        card.addView(coverWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val title = Ui.text(context, "", if (isTv) 17f else 14f, palette.text, bold = false, maxLines = 2)
        title.typeface = cn.freeplayer.mini.core.ui.FpType.body(context, medium = true)
        title.setLineSpacing(Ui.dp(context, 1).toFloat(), 1.06f)
        card.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(context, 8)
        })
        val sub = Ui.text(context, "", if (isTv) 14f else 12f, palette.textFaint, maxLines = 1)
        card.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(context, 3)
        })
        FocusHelper.attach(card, if (isTv) 1.07f else 1.02f)
        if (cardWidthDp != null) {
            card.layoutParams = RecyclerView.LayoutParams(
                Ui.dp(context, cardWidthDp),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        return Holder(card, cover, title, sub, rank, badge, progressBar, rankScrim)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        with(holder) {
            cover.loadCover(item.cover)
            title.text = item.title
            val subText = subtitle?.invoke(item) ?: item.displaySubtitle
            subtitleView.text = subText
            subtitleView.visibility = if (subText.isBlank()) View.GONE else View.VISIBLE
            rankView.visibility = if (showRank) View.VISIBLE else View.GONE
            rankScrim.visibility = if (showRank) View.VISIBLE else View.GONE
            if (showRank) {
                rankView.setTextColor(if (position < 3) Tokens.dark.accent else Tokens.dark.text)
                rankView.text = String.format(java.util.Locale.ROOT, "%02d", position + 1)
            }
            val badgeText = item.badges.firstOrNull().orEmpty()
            badge.visibility = if (badgeText.isBlank()) View.GONE else View.VISIBLE
            badge.text = badgeText
            val p = progress?.invoke(item) ?: 0f
            progressBar.visibility = if (p > 0f) View.VISIBLE else View.GONE
            progressBar.scaleX = p.coerceIn(0f, 1f)
            card.setOnClickListener { onClick(item) }
            card.setOnLongClickListener {
                if (onLongClick != null) {
                    onLongClick.invoke(item)
                    true
                } else false
            }
        }
    }

    class Holder(
        val card: LinearLayout,
        val cover: FpCover,
        val title: TextView,
        val subtitleView: TextView,
        val rankView: TextView,
        val badge: TextView,
        val progressBar: View,
        val rankScrim: View,
    ) : RecyclerView.ViewHolder(card)

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Item>() {
            override fun areItemsTheSame(oldItem: Item, newItem: Item): Boolean =
                oldItem.id == newItem.id && oldItem.title == newItem.title

            override fun areContentsTheSame(oldItem: Item, newItem: Item): Boolean =
                oldItem.id == newItem.id && oldItem.title == newItem.title &&
                    oldItem.cover == newItem.cover && oldItem.updatedAt == newItem.updatedAt &&
                    oldItem.episodeCount == newItem.episodeCount && oldItem.displaySubtitle == newItem.displaySubtitle &&
                    oldItem.badges.firstOrNull() == newItem.badges.firstOrNull()
        }
    }
}

/** Episode grid: compact, focusable, marks the current and in-progress episode. */
class EpisodeAdapter(
    private val includeIndex: Boolean = true,
    private val onClick: (Episode) -> Unit,
) : ListAdapter<Episode, EpisodeAdapter.Holder>(DIFF) {

    private var currentId: String = ""

    fun setCurrent(id: String) {
        if (id == currentId) return
        val old = currentId
        currentId = id
        val oldIndex = currentList.indexOfFirst { it.id == old }
        val newIndex = currentList.indexOfFirst { it.id == id }
        if (oldIndex >= 0) notifyItemChanged(oldIndex)
        if (newIndex >= 0) notifyItemChanged(newIndex)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val palette = Tokens.palette(context)
        val tv = Tokens.isTv(context)
        fun tile(fill: Int, outline: Int? = null) = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = Ui.dp(context, 7).toFloat()
            if (outline != null) setStroke(Ui.dp(context, 2), outline)
        }
        val cell = FrameLayout(context).apply {
            isFocusable = true
            isClickable = true
            minimumHeight = Ui.dp(context, if (tv) 58 else 48)
            if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            setPadding(Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 10))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_selected), tile(palette.accentSoft, palette.text))
                addState(intArrayOf(android.R.attr.state_focused), tile(palette.surface3, palette.text))
                addState(intArrayOf(android.R.attr.state_pressed), tile(palette.surface3))
                addState(intArrayOf(android.R.attr.state_selected), tile(palette.accentSoft, palette.accent))
                addState(intArrayOf(), tile(palette.surface2))
            }
        }
        val label = Ui.text(context, "", if (tv) 18f else 15f, palette.text, maxLines = 2).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        cell.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return Holder(cell, label)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val episode = getItem(position)
        val palette = Tokens.palette(holder.itemView.context)
        val current = episode.id == currentId
        val label = if (includeIndex) episode.displayTitle else episode.title
        val numeric = includeIndex && episode.index > 0 && (episode.title.isBlank() || episode.title.all(Char::isDigit))
        holder.label.text = if (numeric) episode.index.toString() else label
        holder.cell.contentDescription = if (numeric) {
            holder.cell.context.getString(cn.freeplayer.mini.R.string.player_episode_title, episode.index)
        } else label
        holder.label.setTextColor(if (current) palette.accent else palette.text)
        holder.cell.isSelected = current
        holder.label.typeface = if (current) cn.freeplayer.mini.core.ui.FpType.display(holder.cell.context)
            else cn.freeplayer.mini.core.ui.FpType.body(holder.cell.context)
        holder.cell.setOnClickListener { onClick(episode) }
    }

    class Holder(val cell: FrameLayout, val label: TextView) : RecyclerView.ViewHolder(cell)

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Episode>() {
            override fun areItemsTheSame(oldItem: Episode, newItem: Episode): Boolean = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Episode, newItem: Episode): Boolean =
                oldItem.id == newItem.id && oldItem.title == newItem.title && oldItem.index == newItem.index
        }
    }
}