package cn.freeplayer.mini.feature.search

import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.SuggestResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultsTest {
    @Test fun exactQueryIsNotDuplicatedAndRealTitleHitsKeepTheirIds() {
        val hits = SuggestResult(
            listOf("  Sun ", "Sunrise", " sunrise ", "", "日落"),
            listOf(Item.minimal("11", "Sun"), Item.minimal("11", "Sun"), Item.minimal("12", "Sun"),
                Item.minimal("", "Missing ID"), Item.minimal("13", "  ")),
        ).forQuery("sun")
        assertEquals(listOf("Sunrise", "日落"), hits.words)
        assertEquals(listOf("11", "12"), hits.items.map { it.id })
    }

    @Test fun duplicateOnlyPageCanAdvanceButCyclicCursorsStop() {
        val pages = SearchResults()
        val first = Item.minimal("1", "First")
        assertTrue(pages.append(ItemPage(listOf(first, first), "a", 0)))
        assertFalse(pages.append(ItemPage(listOf(first, Item.minimal(" ", "Bad ID")), "b", 0)))
        assertEquals("b", pages.next)
        assertTrue(pages.append(ItemPage(listOf(Item.minimal("2", "Second")), "a", 0)))
        assertEquals("", pages.next)
        assertEquals(listOf("1", "2"), pages.items.map { it.id })
    }
}
