package cn.freeplayer.mini.core.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CencIndexTest {
    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("cenc/$name")) { "missing $name" }.readBytes()

    @Test
    fun decryptsTheSharedCencFixtureByteForByte() {
        val encrypted = resource("enc.mp4")
        val plain = resource("plain.mp4")
        val key = resource("key.hex").toString(Charsets.UTF_8).trim()
        val index = CencIndex.parse(encrypted, 0, encrypted.size.toLong(), key)
        val out = encrypted.copyOf()
        index.decryptWindow(out, 0)
        index.applyRewrites(out, 0)
        assertArrayEquals(plain, out)
    }

    @Test
    fun rejectsAMalformedKey() {
        val encrypted = resource("enc.mp4")
        assertThrows(CencError::class.java) {
            CencIndex.parse(encrypted, 0, encrypted.size.toLong(), "00")
        }
    }
}