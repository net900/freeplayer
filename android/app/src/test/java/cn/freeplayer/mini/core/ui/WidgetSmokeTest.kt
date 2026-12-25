package cn.freeplayer.mini.core.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import android.view.View
import androidx.core.view.ViewCompat
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSeekBar
import cn.freeplayer.mini.core.ui.widget.FpStateView
import org.junit.Assert.assertEquals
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

    @Test
    fun touchTargetsKeep48DpAndDecorativeIconsAreHiddenFromAccessibility() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val density = context.resources.displayMetrics.density
        val minPx = (48 * density).toInt()
        val button = FpButton(context, "播放")
        button.setMinimumHeight(8)
        button.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertTrue(button.measuredHeight >= minPx)

        val iconButton = FpIconButton(context, FpIcons.play_arrow)
        iconButton.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertTrue(iconButton.measuredWidth >= minPx)
        assertTrue(iconButton.measuredHeight >= minPx)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, iconButton.icon.importantForAccessibility)

        val icon = FpIconView(context)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility)
    }

    @Test
    fun loadingButtonAnnouncesBusyStateAndSeekBarMeets48Dp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val density = context.resources.displayMetrics.density
        val button = FpButton(context, "保存")
        button.setLoading(true)
        assertEquals("保存", button.contentDescription)
        assertEquals(context.getString(R.string.state_loading), ViewCompat.getStateDescription(button))
        button.setLoading(false)
        assertEquals(null, ViewCompat.getStateDescription(button))

        val seek = FpSeekBar(context)
        seek.measure(
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertTrue(seek.measuredHeight >= (48 * density).toInt())
        assertTrue(seek.performClick())
    }

    @Test
    fun stateViewClearsStaleSecondaryActionAndSelectedChipKeepsStateFeedback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = FpStateView(context)
        state.setSecondaryAction("设置") {}
        val buttons = (0 until state.childCount).map { state.getChildAt(it) }.filterIsInstance<FpButton>()
        assertEquals(2, buttons.size)
        assertEquals(View.VISIBLE, buttons[1].visibility)
        state.showLoading()
        assertEquals(View.GONE, buttons[1].visibility)

        val chip = FpChip(context, "全部")
        chip.setSelectedChip(true)
        assertTrue(chip.isSelected)
        assertTrue(chip.background is android.graphics.drawable.LayerDrawable)
    }
}