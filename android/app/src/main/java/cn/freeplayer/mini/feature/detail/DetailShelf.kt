package cn.freeplayer.mini.feature.detail

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.ui.Ui
import coil.dispose
import coil.load
import coil.size.Scale

/** A compact poster rail for companion works. */
internal class DetailShelf(private val widthDp: Int, private val tv: Boolean, private val open: ((Item) -> Unit)?) :
    ListAdapter<Item, DetailShelf.Card>(Diff) {
    class Card(root: View, val cover: ImageView, val fallback: TextView, val title: TextView, val caption: TextView) : RecyclerView.ViewHolder(root)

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
        val title = Ui.text(context, "", if (tv) 16f else 14f, ink.text, bold = true, maxLines = 2)
        val caption = Ui.text(context, "", if (tv) 14f else 12f, ink.quiet, maxLines = 1)
        column.addView(art, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, (widthDp - 8) * 3 / 2)))
        column.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 6) })
        column.addView(caption, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Ui.dp(context, 3) })
        return Card(column, cover, fallback, title, caption)
    }

    override fun onBindViewHolder(holder: Card, position: Int) {
        val item = getItem(position)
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
        holder.caption.text = item.displaySubtitle.ifBlank { item.badges.firstOrNull().orEmpty() }
        holder.caption.visibility = if (holder.caption.text.isBlank()) View.GONE else View.VISIBLE
        if (open != null) {
            holder.itemView.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index in currentList.indices) open.invoke(getItem(index))
            }
            holder.itemView.contentDescription = listOf(item.title, holder.caption.text).filter { it.isNotBlank() }.joinToString(", ")
        }
    }

    override fun onViewRecycled(holder: Card) {
        holder.cover.dispose()
        holder.cover.tag = null
        holder.cover.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    private object Diff : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Item, newItem: Item) =
            oldItem.title == newItem.title && oldItem.cover == newItem.cover &&
                oldItem.displaySubtitle == newItem.displaySubtitle &&
                oldItem.badges.firstOrNull() == newItem.badges.firstOrNull()
    }
}
