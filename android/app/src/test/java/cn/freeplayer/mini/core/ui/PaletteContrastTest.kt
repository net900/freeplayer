package cn.freeplayer.mini.core.ui

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG contrast guard for both themes. UI review is not only a screenshot:
 * small labels, primary buttons and destructive actions must stay readable in
 * dark and light mode.
 */
class PaletteContrastTest {

    @Test
    fun darkAndLightPalettesMeetContrast() {
        for ((name, palette) in listOf("dark" to Tokens.dark, "light" to Tokens.light)) {
            atLeast(name, "text/bg", palette.text, palette.bg, 4.5)
            atLeast(name, "text/surface", palette.text, palette.surface, 4.5)
            atLeast(name, "dim/bg", palette.textDim, palette.bg, 4.5)
            atLeast(name, "faint/bg", palette.textFaint, palette.bg, 4.5)
            atLeast(name, "onAccent/accent", palette.onAccent, palette.accent, 4.5)
            atLeast(name, "onAccent/gold", palette.onAccent, palette.gold, 4.5)
            atLeast(name, "white/danger", palette.white, palette.danger, 4.5)
            atLeast(name, "dangerText/bg", palette.dangerText, palette.bg, 4.5)
            atLeast(name, "dangerText/surface", palette.dangerText, palette.surface, 4.5)
            for ((label, fg) in listOf(
                "text" to palette.text,
                "dim" to palette.textDim,
                "faint" to palette.textFaint,
                "accent" to palette.accent,
            )) {
                for ((surfaceName, surfaceColor) in listOf(
                    "surface" to palette.surface,
                    "surface2" to palette.surface2,
                    "surface3" to palette.surface3,
                )) {
                    atLeast(name, "$label/$surfaceName", fg, surfaceColor, 4.5)
                }
            }
            atLeast(name, "onAccent/accentPressed", palette.onAccent, palette.accentPressed, 4.5)
            atLeast(name, "accent/bg", palette.accent, palette.bg, 3.0)
            atLeast(name, "gold/bg", palette.gold, palette.bg, 3.0)
            atLeast(name, "green/bg", palette.green, palette.bg, 3.0)
        }
        atLeast("toast", "text/bg", Tokens.toastText, Tokens.toastBg, 4.5)
    }

    private fun atLeast(theme: String, pair: String, fg: Int, bg: Int, minimum: Double) {
        val actual = contrast(fg, bg)
        assertTrue(
            "$theme $pair contrast %.2f < %.1f".format(actual, minimum),
            actual >= minimum,
        )
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val r = channel((color shr 16) and 0xFF)
        val g = channel((color shr 8) and 0xFF)
        val b = channel(color and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}