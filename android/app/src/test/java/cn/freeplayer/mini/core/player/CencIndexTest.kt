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

    @Test
    fun rejectsHostileStszCountsWithoutAllocating() {
        val moov = hostileMoov(stsz = fullBox("stsz", byteArrayOf(0, 0, 0, 0, 0x7f, 0xff.toByte(), 0xff.toByte(), 0xff.toByte())))
        assertThrows(CencError::class.java) {
            CencIndex.parse(moov, 0, moov.size.toLong(), "00112233445566778899aabbccddeeff")
        }
    }

    @Test
    fun rejectsHugeStscEntriesAndDeepBoxNesting() {
        val stsz = fullBox("stsz", byteArrayOf(0, 0, 0, 4, 0, 0, 0, 1))
        val stsc = fullBox(
            "stsc",
            byteArrayOf(
                0, 0, 0, 1,
                0, 0, 0, 1,
                0x7f, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(),
            ),
        )
        val moov = hostileMoov(stsz = stsz, stsc = stsc)
        assertThrows(CencError::class.java) {
            CencIndex.parse(moov, 0, moov.size.toLong(), "00112233445566778899aabbccddeeff")
        }

        var nested = box("trak", ByteArray(0))
        repeat(70) { nested = box("trak", nested) }
        val deep = box("moov", nested)
        assertThrows(CencError::class.java) {
            CencIndex.parse(deep, 0, deep.size.toLong(), "00112233445566778899aabbccddeeff")
        }
    }

    private fun hostileMoov(stsz: ByteArray, stsc: ByteArray? = null): ByteArray {
        val stco = fullBox("stco", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 100))
        val stblBody = if (stsc != null) stsz + stsc + stco + box("encv", ByteArray(78))
        else stsz + fullBox("stsc", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1)) + stco + box("encv", ByteArray(78))
        return box("moov", box("trak", box("mdia", box("minf", box("stbl", stblBody)))))
    }

    private fun fullBox(type: String, body: ByteArray): ByteArray =
        box(type, ByteArray(4) + body)

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        val size = out.size
        out[0] = (size ushr 24).toByte()
        out[1] = (size ushr 16).toByte()
        out[2] = (size ushr 8).toByte()
        out[3] = size.toByte()
        type.toByteArray(Charsets.ISO_8859_1).copyInto(out, 4)
        payload.copyInto(out, 8)
        return out
    }
}