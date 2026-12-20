package cn.freeplayer.mini

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp-port")
class TabletDetectionTest {
    @Test
    fun touchLargeScreenIsTabletNotTv() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = Shadows.shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        pm.setSystemFeature(PackageManager.FEATURE_TELEVISION, false)
        assertFalse(AppContainer.detectTv(context))
        assertTrue(AppContainer.detectTablet(context))
    }
}