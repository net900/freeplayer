package cn.freeplayer.mini.core.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.model.DanmakuLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DanmakuViewTest {

    @Test
    fun rendersScrollTopAndBottomWithoutAllocationErrors() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = DanmakuView(context)
        view.setLines(
            listOf(
                DanmakuLine("1", 0.0, "第一条", "#FFFFFF", "scroll", 0, false, ""),
                DanmakuLine("2", 0.5, "顶部", "#FFAA00", "top", 0, false, ""),
                DanmakuLine("3", 1.0, "底部", "#00CCFF", "bottom", 0, false, ""),
                DanmakuLine("4", 2.0, "广告", "#FFFFFF", "scroll", 0, false, ""),
            ),
            durationMs = 60_000,
        )
        view.blockWords = setOf("广告")
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1080, 1920)
        view.setTime(0)
        view.setPlaying(true)
        val bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        view.setTime(30_000)
        view.draw(Canvas(bitmap))
        view.setPlaying(false)
        assertEquals(1080, view.width)
    }
    @Test
    fun pauseFreezesTimelineAndLocalEchoIsRendered() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = DanmakuView(context)
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1080, 1920)
        view.setLines(listOf(DanmakuLine("1", 0.0, "existing", "#FFFFFF", "scroll", 0, false, "")), 60_000)
        view.setTime(1_000)
        view.setPlaying(true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        val playing = view.currentTimeMs()
        assertTrue(playing >= 1_400)
        view.setPlaying(false)
        val paused = view.currentTimeMs()
        ShadowSystemClock.advanceBy(Duration.ofMillis(3_000))
        assertEquals(paused, view.currentTimeMs())
        view.addLocal(DanmakuLine("local-1", 0.0, "mine", "#FFFFFF", "scroll", 0, false, "me"))
        val bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        assertTrue(activeIds(view).contains("local-1"))
        view.setPlaying(true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        assertTrue(view.currentTimeMs() > paused)
    }

    @Suppress("UNCHECKED_CAST")
    private fun activeIds(view: DanmakuView): List<String> {
        val activeField = DanmakuView::class.java.getDeclaredField("active").apply { isAccessible = true }
        val active = activeField.get(view) as List<Any>
        val result = mutableListOf<String>()
        for (entry in active) {
            val itemField = entry.javaClass.getDeclaredField("item").apply { isAccessible = true }
            val item = itemField.get(entry)
            val idField = item.javaClass.getDeclaredField("id").apply { isAccessible = true }
            result += idField.get(item) as String
        }
        return result
    }

}
