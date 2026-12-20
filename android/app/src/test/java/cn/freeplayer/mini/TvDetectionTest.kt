package cn.freeplayer.mini

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land")
class TvDetectionTest {
    @Test
    fun largeScreenWithoutTouchscreenIsTv() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = Shadows.shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, false)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        org.junit.Assert.assertTrue(AppContainer.detectTv(context))
    }
}
