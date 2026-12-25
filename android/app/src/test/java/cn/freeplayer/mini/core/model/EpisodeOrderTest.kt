package cn.freeplayer.mini.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeOrderTest {

    private fun ep(id: String, index: Int) = Episode(id, index, "第 $index 集", 0, null)

    @Test
    fun nextAndPreviousFollowEpisodeNumbersNotWireOrder() {
        val episodes = listOf(ep("e3", 3), ep("e1", 1), ep("e2", 2))
        assertEquals("e2", EpisodeOrder.next(episodes, "e1", 1, "")?.id)
        assertEquals("e3", EpisodeOrder.next(episodes, "e2", 2, "")?.id)
        assertEquals("e2", EpisodeOrder.previous(episodes, "e3", 3)?.id)
        assertEquals("e1", EpisodeOrder.previous(episodes, "e2", 2)?.id)
        assertNull(EpisodeOrder.previous(episodes, "e1", 1))
        assertNull(EpisodeOrder.next(episodes, "e3", 3, ""))
    }

    @Test
    fun stalePlanNextDoesNotMovePlaybackBackwards() {
        val episodes = listOf(ep("e1", 1), ep("e2", 2), ep("e3", 3))
        // The plan still carries e1 while e2 is playing; the list must win.
        assertEquals("e3", EpisodeOrder.next(episodes, "e2", 2, "e1")?.id)
    }

    @Test
    fun planOnlyIdKeepsChainingWhenListIsExhausted() {
        val episodes = listOf(ep("e1", 1), ep("e2", 2))
        val next = EpisodeOrder.next(episodes, "e2", 2, "e9")
        assertEquals("e9", next?.id)
        assertEquals(3, next?.index)
    }

    @Test
    fun missingIndexesKeepSourceOrder() {
        val episodes = listOf(ep("a", 0), ep("b", 0), ep("c", 0))
        assertEquals("b", EpisodeOrder.next(episodes, "a", 0, "")?.id)
        assertEquals("a", EpisodeOrder.previous(episodes, "b", 0)?.id)
    }
}