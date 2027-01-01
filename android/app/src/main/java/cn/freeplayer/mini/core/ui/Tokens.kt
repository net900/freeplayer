package cn.freeplayer.mini.core.ui

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.ColorInt
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R

/**
 * Neutral ink hosts the imagery; warm brass is reserved for selection. Video ink is fixed;
 * browsing surfaces adapt to ambient light.
 *
 * Single source of truth for colors. XML resources mirror the dark palette;
 * screens that support the light browse theme read [Palette] at bind time.
 */
data class Palette(
    @ColorInt val bg: Int,
    @ColorInt val surface: Int,
    @ColorInt val surface2: Int,
    @ColorInt val surface3: Int,
    @ColorInt val line: Int,
    @ColorInt val text: Int,
    @ColorInt val textDim: Int,
    @ColorInt val textFaint: Int,
    @ColorInt val accent: Int,
    @ColorInt val accentPressed: Int,
    @ColorInt val accentSoft: Int,
    @ColorInt val onAccent: Int,
    @ColorInt val gold: Int,
    @ColorInt val green: Int,
    @ColorInt val danger: Int,
    /** Text/icon foreground for destructive copy; `danger` stays a fill colour. */
    @ColorInt val dangerText: Int,
    @ColorInt val black: Int,
    @ColorInt val white: Int,
    val isLight: Boolean,
)

object Tokens {

    /** Fixed bright accents for chrome over video, independent of theme. */
    const val videoAccent = 0xFFFFFFFF.toInt()
    const val videoAccentSoft = 0xFFE5E5E5.toInt()
    /** Toasts stay dark ink in both themes for guaranteed contrast. */
    const val toastBg = 0xFF181818.toInt()
    const val toastText = 0xFFFFFFFF.toInt()

    /** Motion tokens mirror docs/02-design-system.md; every duration collapses to 0 under reduced motion. */
    const val motionPressDownMs = 80L
    const val motionPressUpMs = 140L
    const val motionFocusMs = 150L
    const val motionMicroMs = 120L
    const val motionCrossfadeMs = 150L
    const val motionQuickMs = 180L
    const val motionSheetMs = 240L

    /** TV edition palette: charcoal cinema surfaces with crisp white focus/selection. */
    val tvDark = Palette(
        bg = 0xFF0D0F14.toInt(),
        surface = 0xFF161C26.toInt(),
        surface2 = 0xFF1B222E.toInt(),
        surface3 = 0xFF242D3B.toInt(),
        line = 0xFF2C3748.toInt(),
        text = 0xFFF5F5F7.toInt(),
        textDim = 0xFFA9B2BE.toInt(),
        textFaint = 0xFF8E99AB.toInt(),
        accent = 0xFFF5F5F7.toInt(),
        accentPressed = 0xFFDDE2EA.toInt(),
        accentSoft = 0x26F5F5F7,
        onAccent = 0xFF0D0F14.toInt(),
        gold = 0xFFF5F5F7.toInt(),
        green = 0xFF7AD6A2.toInt(),
        danger = 0xFFCC3F3F.toInt(),
        dangerText = 0xFFFF7D7D.toInt(),
        black = 0xFF000000.toInt(),
        white = 0xFFFFFFFF.toInt(),
        isLight = false,
    )

    val dark: Palette = if (cn.freeplayer.mini.BuildConfig.TV_EDITION) tvDark else Palette(
        bg = 0xFF0B0F17.toInt(),
        surface = 0xFF171D28.toInt(),
        surface2 = 0xFF202734.toInt(),
        surface3 = 0xFF2A3240.toInt(),
        line = 0xFF3C4656.toInt(),
        text = 0xFFF8F3EA.toInt(),
        textDim = 0xFFC5C0B7.toInt(),
        textFaint = 0xFFAAA9AA.toInt(),
        accent = 0xFFE9C18E.toInt(),
        accentPressed = 0xFFD6A975.toInt(),
        accentSoft = 0x26E9C18E,
        onAccent = 0xFF0B0F17.toInt(),
        gold = 0xFFF1D8B5.toInt(),
        green = 0xFF9FE2BD.toInt(),
        danger = 0xFFB62333.toInt(),
        dangerText = 0xFFFF787D.toInt(),
        black = 0xFF000000.toInt(),
        white = 0xFFFFFFFF.toInt(),
        isLight = false,
    )

    /** Daylight browsing reverses text polarity without changing video overlays. */
    val light = Palette(
        bg = 0xFFF6F8FB.toInt(),
        surface = 0xFFFFFFFF.toInt(),
        surface2 = 0xFFEAF0F5.toInt(),
        surface3 = 0xFFE2EAF1.toInt(),
        line = 0xFFCAD6DF.toInt(),
        text = 0xFF131C25.toInt(),
        textDim = 0xFF3E4F5C.toInt(),
        textFaint = 0xFF4C5D6B.toInt(),
        accent = 0xFF85552D.toInt(),
        accentPressed = 0xFF6D4525.toInt(),
        accentSoft = 0x1885552D,
        onAccent = 0xFFFFFFFF.toInt(),
        gold = 0xFF76502F.toInt(),
        green = 0xFF246346.toInt(),
        danger = 0xFFAA1B2B.toInt(),
        dangerText = 0xFFAA1B2B.toInt(),
        black = 0xFF000000.toInt(),
        white = 0xFFFFFFFF.toInt(),
        isLight = true,
    )

    fun palette(context: Context): Palette {
        if (cn.freeplayer.mini.BuildConfig.TV_EDITION) return tvDark
        val mode = runCatching {
            context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
                .getString("theme_mode", "dark")
        }.getOrNull() ?: "dark"
        return when (mode) {
            "light" -> light
            "system" -> {
                val night = (context.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                if (night) dark else light
            }
            else -> dark
        }
    }

    fun spacing(context: Context, index: Int): Int {
        val res = context.resources
        return when (index) {
            1 -> res.getDimensionPixelSize(R.dimen.fp_space_1)
            2 -> res.getDimensionPixelSize(R.dimen.fp_space_2)
            3 -> res.getDimensionPixelSize(R.dimen.fp_space_3)
            4 -> res.getDimensionPixelSize(R.dimen.fp_space_4)
            5 -> res.getDimensionPixelSize(R.dimen.fp_space_5)
            6 -> res.getDimensionPixelSize(R.dimen.fp_space_6)
            8 -> res.getDimensionPixelSize(R.dimen.fp_space_8)
            10 -> res.getDimensionPixelSize(R.dimen.fp_space_10)
            12 -> res.getDimensionPixelSize(R.dimen.fp_space_12)
            else -> res.getDimensionPixelSize(R.dimen.fp_space_4)
        }
    }

    fun radius(context: Context, dp: Int): Float = dp * context.resources.displayMetrics.density

    fun isTv(context: Context): Boolean = MiniApp.container(context.applicationContext as android.app.Application).isTv

    fun isTablet(context: Context): Boolean =
        MiniApp.container(context.applicationContext as android.app.Application).isTablet
}