package cn.freeplayer.mini.feature.settings

import android.os.Looper
import android.widget.EditText
import android.widget.TextView
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.net.MAX_FEEDBACK_CHARS
import cn.freeplayer.mini.core.ui.widget.FpButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedbackActivityTest {
    @Test fun limitsTheNativeDraftWithoutSplittingUnicodeAndRestoresItOnRecreation() {
        val controller = Robolectric.buildActivity(FeedbackActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        val editor = activity.findViewById<EditText>(R.id.feedback_message)
        val send = activity.findViewById<FpButton>(R.id.feedback_send)
        assertFalse(send.isEnabled)
        val limit = "剧".repeat(MAX_FEEDBACK_CHARS - 1) + "🎬"
        editor.setText(limit + "附")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(limit, editor.text.toString())
        assertEquals("2000 / 2000", activity.findViewById<TextView>(R.id.feedback_count).text.toString())
        assertTrue(send.isEnabled)
        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(limit, controller.get().findViewById<EditText>(R.id.feedback_message).text.toString())
        controller.pause().stop().destroy()
    }
}
