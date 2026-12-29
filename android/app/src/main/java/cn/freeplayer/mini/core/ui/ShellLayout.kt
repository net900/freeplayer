package cn.freeplayer.mini.core.ui

/** A split tablet window can lose its sidebar without recreating the feed. */
object ShellLayout {
    enum class Navigation { BOTTOM, SIDE, TOP }

    fun navigation(isTv: Boolean, isTablet: Boolean, screenWidthDp: Int, screenHeightDp: Int) = when {
        isTv -> Navigation.TOP
        isTablet && screenWidthDp >= 600 && screenHeightDp >= 480 -> Navigation.SIDE
        else -> Navigation.BOTTOM
    }

    /** Phone browse pages sit above the text dock; the short-drama feed still draws under it. */
    fun browseDockInset(bottomNav: Boolean, overlayVideo: Boolean, dockHeight: Int, fallback: Int): Int =
        if (!bottomNav || overlayVideo) 0 else dockHeight.takeIf { it > 0 } ?: fallback
}
