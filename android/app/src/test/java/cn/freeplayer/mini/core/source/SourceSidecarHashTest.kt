package cn.freeplayer.mini.core.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class SourceSidecarHashTest {
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    @Test fun sidecarHashAcceptsDeployedCrlfBytesAndLfSidecar() {
        val lf = "var a = 1;\nvar b = 2;\n".toByteArray()
        val crlf = "var a = 1;\r\nvar b = 2;\r\n".toByteArray()
        assertTrue(scriptSha256Matches(lf, sha(lf)))
        assertTrue(scriptSha256Matches(crlf, sha(crlf)))
        assertTrue(scriptSha256Matches(crlf, sha(lf)))
        assertTrue(scriptSha256Matches(lf, sha(crlf)))
        assertTrue(scriptSha256Matches(crlf, sha(lf).uppercase()))
        assertFalse(scriptSha256Matches(crlf, "not-a-sha"))
        assertFalse(scriptSha256Matches(crlf, sha("var a = 1;\r\n".toByteArray())))
        assertTrue(scriptBytesEquivalent(lf, crlf))
        assertFalse(scriptBytesEquivalent(lf, "var a = 1;\n".toByteArray()))
    }
}
