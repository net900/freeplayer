package cn.freeplayer.mini.feature.search

import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.SuggestResult

/** A query has one ordered set of real items. Ignore repeated rows and cyclic cursors. */
internal class SearchResults {
    private val byId = linkedMapOf<String, Item>()
    private val visited = mutableSetOf<String>()
    val items get() = byId.values.toList()
    var next: String = ""
        private set

    fun append(page: ItemPage): Boolean {
        visited.add(next)
        val before = byId.size
        for (item in page.items) {
            if (item.id.isNotBlank() && item.title.isNotBlank()) byId.putIfAbsent(item.id, item)
        }
        next = page.next.takeUnless { it.isBlank() || it in visited }.orEmpty()
        return byId.size > before
    }
}

/** The exact query has its own submit action. Source words are searches; item hits open details. */
internal fun SuggestResult.forQuery(query: String): SuggestResult = SuggestResult(
    words.asSequence().map(String::trim).filter { it.isNotEmpty() && !it.equals(query, ignoreCase = true) }
        .distinctBy { it.lowercase() }.take(8).toList(),
    items.asSequence().filter { it.id.isNotBlank() && it.title.isNotBlank() }
        .distinctBy { it.id }.take(6).toList(),
)
