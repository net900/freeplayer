package cn.freeplayer.mini.core.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R

/**
 * Applies the user font scale before inflation, keeps system bars consistent
 * with the palette, and owns phone/TV orientation rules.
 */
open class BaseActivity : FragmentActivity() {

    protected val container: cn.freeplayer.mini.AppContainer
        get() = (application as MiniApp).container

    protected val isTv: Boolean get() = container.isTv
    protected val isTablet: Boolean get() = container.isTablet

    private var appliedFontScale = 100
    private var appliedTheme = "dark"
    private var appliedNight = Configuration.UI_MODE_NIGHT_UNDEFINED

    private fun currentNight(): Int = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    override fun attachBaseContext(newBase: Context) {
        val prefs = newBase.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
        val config = Configuration(newBase.resources.configuration)
        config.fontScale = combinedFontScale(
            newBase.resources.configuration.fontScale,
            prefs.getInt("font_scale", 100),
        )
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        view?.let(TvFocus::prime)
    }

    override fun setContentView(layoutResID: Int) {
        super.setContentView(layoutResID)
        TvFocus.prime(window.decorView)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val isDpad = keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER
        if (isTv && currentFocus == null && isDpad) {
            val first = TvFocus.findFirst(window.decorView)
            if (first != null) {
                first.requestFocus()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
        appliedFontScale = prefs.getInt("font_scale", 100)
        appliedTheme = prefs.getString("theme_mode", "dark") ?: "dark"
        appliedNight = currentNight()
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        applyBars()
        val windowBg = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.windowBackground, windowBg, true)
        if (windowBg.resourceId != R.color.fp_black) {
            window.setBackgroundDrawable(ColorDrawable(Tokens.palette(this).bg))
        }
        if (!Ui.motionEnabled(this)) window.setWindowAnimations(0)
        when {
            // Tablets must stay resizable and follow the user's rotation. A
            // runtime portrait lock here makes Android 12L+ paint the app in a
            // centered compatibility window with dead space on both sides.
            isTablet -> requestedOrientation =
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            !isTv -> requestedOrientation =
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> {
                requestedOrientation =
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    protected open fun applyBars() {
        val palette = Tokens.palette(this)
        window.statusBarColor = palette.bg
        window.navigationBarColor = palette.bg
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = palette.isLight
        controller.isAppearanceLightNavigationBars = palette.isLight
        // OEMs (and Android 10+ three-button navigation) otherwise paint a
        // white contrast scrim behind a transparent navigation bar. That scrim
        // is independent of the page and showed up as a bottom white strip.
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.navigationBarDividerColor = Color.TRANSPARENT
        }
    }

    /** Let a browse drawable paint behind the bars; the page insets its content. */
    protected fun extendBrowseBackground() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        // The real page replaces this on the first draw; don't expose the default
        // window color around a cutout during launch or an appearance change.
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Tokens.palette(this).bg))
    }

    protected fun setFullscreen(fullscreen: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    protected fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    protected fun sp(value: Int): Float = value * resources.displayMetrics.scaledDensity

    protected fun applyTopInset(view: View) {
        val initial = view.paddingTop
        view.setOnApplyWindowInsetsListener { v, insets ->
            val top = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, initial + top, v.paddingRight, v.paddingBottom)
            insets
        }
    }

    protected fun recreateForSettings() = recreate()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Activities opt into uiMode configChanges; without this an open page
        // keeps old palette views while dialogs/system bars use the new theme.
        if (appliedTheme == "system") {
            val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (appliedNight != Configuration.UI_MODE_NIGHT_UNDEFINED && night != appliedNight) {
                appliedNight = night
                recreate()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
        val scale = prefs.getInt("font_scale", 100)
        val theme = prefs.getString("theme_mode", "dark") ?: "dark"
        val night = currentNight()
        if (scale != appliedFontScale || theme != appliedTheme ||
            (theme == "system" && appliedNight != Configuration.UI_MODE_NIGHT_UNDEFINED && night != appliedNight)
        ) {
            recreate()
        }
    }
}

/** Preserve the system accessibility font scale and apply the app multiplier on top. */
internal fun combinedFontScale(systemScale: Float, preferencePercent: Int): Float {
    val system = if (systemScale.isFinite() && systemScale > 0f) systemScale else 1f
    val app = preferencePercent.coerceIn(85, 135) / 100f
    return (system * app).coerceIn(0.5f, 3f)
}
