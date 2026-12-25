@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.feature.home

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.model.Item

class FeedAdapter(
    private val actions: FeedPageView.Actions,
    private val capabilitiesProvider: () -> Set<String>,
    private val likedProvider: (String) -> Boolean,
    private val favoritedProvider: (String) -> Boolean,
    private val showFavorite: () -> Boolean,
    private val currentPosition: () -> Int?,
    private val socialProvider: () -> FeedSocial?,
    private val onViewBound: (Int, Item, androidx.media3.ui.PlayerView) -> Unit,
    private val onViewRecycled: (Int, androidx.media3.ui.PlayerView) -> Unit,
) : RecyclerView.Adapter<FeedAdapter.Holder>() {

    private val items = ArrayList<Item>()
    private val holders = HashMap<Int, Holder>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val page = FeedPageView(parent.context)
        page.layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        return Holder(page)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val page = holder.page
        unregister(holder)
        holder.holderPosition = position
        holder.item = item
        page.bind(
            item = item,
            position = position,
            actions = actions,
            capabilities = capabilitiesProvider(),
            liked = likedProvider(item.id),
            favorited = favoritedProvider(item.id),
            current = position == currentPosition(),
        )
        syncPage(position, page)
        if (page.isAttachedToWindow) register(holder)
    }

    override fun onViewRecycled(holder: Holder) {
        unregister(holder)
        holder.holderPosition = RecyclerView.NO_POSITION
        holder.item = null
        super.onViewRecycled(holder)
    }

    override fun onViewAttachedToWindow(holder: Holder) {
        super.onViewAttachedToWindow(holder)
        register(holder)
    }

    override fun onViewDetachedFromWindow(holder: Holder) {
        unregister(holder)
        super.onViewDetachedFromWindow(holder)
    }

    private fun register(holder: Holder) {
        val position = holder.holderPosition
        val expected = items.getOrNull(position) ?: return
        val bound = holder.item ?: return
        if (expected !== bound) {
            // A SWR refresh may replace Item instances while this holder was
            // detached/cached. Same card id+vid is still the same page.
            if (expected.id != bound.id || expected.extraString("vid") != bound.extraString("vid")) return
            holder.item = expected
            holder.page.updateItem(expected)
        }
        val page = holder.page
        holders[position] = holder
        page.setCurrent(position == currentPosition())
        syncPage(position, page)
        onViewBound(position, expected, page.playerView)
    }

    private fun unregister(holder: Holder) {
        val position = holder.holderPosition
        if (position == RecyclerView.NO_POSITION) return
        val page = holder.page
        page.setCurrent(false)
        onViewRecycled(position, page.playerView)
        if (holders[position] === holder) holders.remove(position)
    }

    fun submit(newItems: List<Item>, reset: Boolean) {
        if (reset) {
            holders.forEach { (position, holder) ->
                holder.page.setCurrent(false)
                onViewRecycled(position, holder.page.playerView)
            }
            holders.clear()
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        } else {
            val start = items.size
            items.addAll(newItems)
            if (newItems.isNotEmpty()) notifyItemRangeInserted(start, newItems.size)
        }
    }

    /** Stale-while-revalidate refresh: same cards with new Item instances, no rebind/reset. */
    fun replaceItems(newItems: List<Item>) {
        if (newItems.size != items.size) return
        items.clear()
        items.addAll(newItems)
        holders.forEach { (position, holder) ->
            val item = newItems.getOrNull(position) ?: return@forEach
            holder.item = item
            holder.page.updateItem(item)
        }
        syncInteractions()
    }

    fun pageAt(position: Int): FeedPageView? = holders[position]?.page

    fun onSelected(position: Int?) {
        holders.forEach { (index, holder) -> holder.page.setCurrent(index == position) }
    }

    fun syncInteractions() = holders.forEach { (position, holder) -> syncPage(position, holder.page) }

    private fun syncPage(position: Int, page: FeedPageView) {
        val social = socialProvider()?.takeIf { position == currentPosition() && it.itemId == page.itemId }
        page.setCounts(social?.counts)
        page.setLiked(social?.liked ?: likedProvider(page.itemId))
        page.setFavoriteAvailable(showFavorite())
        page.setFavorited(favoritedProvider(page.itemId))
    }

    class Holder(val page: FeedPageView) : RecyclerView.ViewHolder(page) {
        var holderPosition: Int = RecyclerView.NO_POSITION
        var item: Item? = null
    }
}