package cn.freeplayer.mini.feature.player

import cn.freeplayer.mini.core.ui.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeCrossfadeTest {
    @Test
    fun crossfadeCollapsesToImmediateSwapUnderReducedMotion() {
        assertEquals(0L, episodeCrossfadeMs(seamless = true, motionEnabled = false))
        assertEquals(0L, episodeCrossfadeMs(seamless = false, motionEnabled = false))
        assertEquals(Tokens.motionQuickMs, episodeCrossfadeMs(seamless = true, motionEnabled = true))
        assertEquals(Tokens.motionCrossfadeMs, episodeCrossfadeMs(seamless = false, motionEnabled = true))
    }

    @Test
    fun motionTokensStayInsideDesignRange() {
        assertTrue(Tokens.motionMicroMs in 100L..240L)
        assertTrue(Tokens.motionQuickMs in 100L..240L)
        assertTrue(Tokens.motionSheetMs in 100L..300L)
        assertTrue(Tokens.motionPressDownMs < Tokens.motionPressUpMs)
    }
}
