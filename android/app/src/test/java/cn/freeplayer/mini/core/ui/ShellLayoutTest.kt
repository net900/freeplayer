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

    @Test
    fun browsePagesReserveTheDockWhileTheFeedOverlaysIt() {
        assertTrue(ShellLayout.browseDockInset(bottomNav = true, overlayVideo = false, dockHeight = 116, fallback = 72) == 116)
        assertTrue(ShellLayout.browseDockInset(bottomNav = true, overlayVideo = false, dockHeight = 0, fallback = 72) == 72)
        assertTrue(ShellLayout.browseDockInset(bottomNav = true, overlayVideo = true, dockHeight = 116, fallback = 72) == 0)
        assertTrue(ShellLayout.browseDockInset(bottomNav = false, overlayVideo = false, dockHeight = 116, fallback = 72) == 0)
    }

    @Test
    fun homeScrolledContentClearsStatusBarAndCutout() {
        assertTrue(cn.freeplayer.mini.feature.home.homeScrolledTopInset(false, 0, 8, 136, 8) == 0)
        assertTrue(cn.freeplayer.mini.feature.home.homeScrolledTopInset(false, 9, 8, 136, 8) == 144)
        assertTrue(cn.freeplayer.mini.feature.home.homeScrolledTopInset(true, 40, 8, 136, 8) == 0)
    }
}