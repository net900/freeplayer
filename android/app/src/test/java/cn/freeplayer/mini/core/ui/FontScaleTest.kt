package cn.freeplayer.mini.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FontScaleTest {
    @Test
    fun combinesSystemAccessibilityScaleWithAppPreference() {
        assertEquals(1f, combinedFontScale(1f, 100), 0.0001f)
        assertEquals(1.3f, combinedFontScale(1.3f, 100), 0.0001f)
        assertEquals(1.35f, combinedFontScale(1f, 135), 0.0001f)
        assertEquals(1.8f, combinedFontScale(1.5f, 120), 0.0001f)
        assertEquals(1f, combinedFontScale(Float.NaN, 100), 0.0001f)
        assertEquals(1f, combinedFontScale(0f, 100), 0.0001f)
        assertEquals(3f, combinedFontScale(4f, 135), 0.0001f)
    }
}
