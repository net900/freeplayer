package cn.freeplayer.mini.core.ui

/** A split tablet window can lose its sidebar without recreating the feed. */
object ShellLayout {
    enum class Navigation { BOTTOM, SIDE, TOP }

    fun navigation(isTv: Boolean, isTablet: Boolean, screenWidthDp: Int, screenHeightDp: Int) = when {
        isTv -> Navigation.TOP
        isTablet && screenWidthDp >= 600 && screenHeightDp >= 480 -> Navigation.SIDE
        else -> Navigation.BOTTOM
    }
}
