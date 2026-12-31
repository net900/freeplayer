package cn.freeplayer.mini.core.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSidecarHashTest {
    @Test fun scriptBytesEquivalentIgnoresLineEndingsOnly() {
        val lf = "var a = 1;\nvar b = 2;\n".toByteArray()
        val crlf = "var a = 1;\r\nvar b = 2;\r\n".toByteArray()
        assertTrue(scriptBytesEquivalent(lf, crlf))
        assertTrue(scriptBytesEquivalent(lf, lf))
        assertFalse(scriptBytesEquivalent(lf, "var a = 1;\n".toByteArray()))
    }
}
