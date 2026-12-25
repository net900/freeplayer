package cn.freeplayer.mini.core.ui

import cn.freeplayer.mini.core.ui.ShellLayout.Navigation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellLayoutTest {

    @Test
    fun tvAlwaysUsesTopNavigation() {
        assertTrue(ShellLayout.navigation(isTv = true, isTablet = false, screenWidthDp = 300, screenHeightDp = 300) == Navigation.TOP)
    }

    @Test
    fun wideTabletUsesRail() {
        assertTrue(ShellLayout.navigation(isTv = false, isTablet = true, screenWidthDp = 700, screenHeightDp = 900) == Navigation.SIDE)
    }

    @Test
    fun tabletSplitScreenFallsBackToBottomTabs() {
        assertFalse(ShellLayout.navigation(isTv = false, isTablet = true, screenWidthDp = 520, screenHeightDp = 900) == Navigation.SIDE)
        assertFalse(ShellLayout.navigation(isTv = false, isTablet = true, screenWidthDp = 700, screenHeightDp = 420) == Navigation.SIDE)
    }

    @Test
    fun phoneNeverUsesRailEvenInLandscape() {
        assertFalse(ShellLayout.navigation(isTv = false, isTablet = false, screenWidthDp = 900, screenHeightDp = 400) == Navigation.SIDE)
    }
}