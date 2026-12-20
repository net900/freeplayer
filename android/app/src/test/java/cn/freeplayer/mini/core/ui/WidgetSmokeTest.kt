package cn.freeplayer.mini.core.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetSmokeTest {
    @Test
    fun iconFontLoads() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val icon = FpIconView(context)
        icon.setIcon(FpIcons.play_arrow, 24)
        assertTrue(icon.text.isNotEmpty())
        assertNotNull(icon.typeface)
    }

    @Test
    fun buttonStylesAndLoadingDoNotCrash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val button = FpButton(context, "播放", ButtonStyle.PRIMARY, FpIcons.play_arrow)
        button.setLoading(true)
        button.setLoading(false)
        button.setFpStyle(ButtonStyle.GHOST)
        button.setFpStyle(ButtonStyle.DANGER)
        button.setLabel("重试")
        assertTrue(button.isClickable)
    }
}