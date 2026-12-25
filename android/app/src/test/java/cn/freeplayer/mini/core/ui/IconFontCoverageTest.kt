package cn.freeplayer.mini.core.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IconFontCoverageTest {
    @Test
    fun everyIconConstantExistsInBundledFont() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = context.assets.open("fonts/MaterialIcons-Regular.ttf").use { it.readBytes() }
        fun u16(offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
        fun u32(offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)

        val numTables = u16(4)
        var cmapOffset = -1
        for (i in 0 until numTables) {
            val record = 12 + i * 16
            val tag = String(bytes, record, 4, Charsets.US_ASCII)
            if (tag == "cmap") {
                cmapOffset = u32(record + 8)
                break
            }
        }
        assertTrue("cmap table missing", cmapOffset >= 0)
        val subTables = u16(cmapOffset + 2)
        var format4 = -1
        for (i in 0 until subTables) {
            val record = cmapOffset + 4 + i * 8
            val sub = cmapOffset + u32(record + 4)
            if (u16(sub) == 4) {
                format4 = sub
                break
            }
        }
        assertTrue("format 4 cmap missing", format4 >= 0)

        val segCount = u16(format4 + 6) / 2
        val endCodes = format4 + 14
        val startCodes = endCodes + segCount * 2 + 2
        val idDeltas = startCodes + segCount * 2
        val idRangeOffsets = idDeltas + segCount * 2
        fun hasGlyph(cp: Int): Boolean {
            for (i in 0 until segCount) {
                val end = u16(endCodes + i * 2)
                if (cp > end) continue
                val start = u16(startCodes + i * 2)
                if (cp < start) return false
                val rangeOffsetPos = idRangeOffsets + i * 2
                val rangeOffset = u16(rangeOffsetPos)
                if (rangeOffset == 0) {
                    val delta = u16(idDeltas + i * 2).toShort().toInt()
                    return ((cp + delta) and 0xffff) != 0
                }
                val glyphPos = rangeOffsetPos + rangeOffset + (cp - start) * 2
                if (glyphPos + 1 >= bytes.size) return false
                return u16(glyphPos) != 0
            }
            return false
        }

        val fields = FpIcons::class.java.declaredFields.filter { it.type == String::class.java }
        assertTrue(fields.isNotEmpty())
        for (field in fields) {
            field.isAccessible = true
            val code = field.get(FpIcons) as String
            val cp = code.codePointAt(0)
            assertTrue(
                "${field.name} (U+${Integer.toHexString(cp)}) is missing from MaterialIcons-Regular.ttf",
                hasGlyph(cp),
            )
        }
    }
}
