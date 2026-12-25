package cn.freeplayer.mini.feature.comment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentsPagingTest {
    @Test
    fun blankOrRepeatedNextCursorTerminatesPaging() {
        assertTrue(commentHasMore(true, "next", ""))
        assertFalse(commentHasMore(true, "", ""))
        assertFalse(commentHasMore(true, "same", "same"))
        assertFalse(commentHasMore(false, "next", ""))
    }
}
