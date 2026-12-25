package cn.freeplayer.mini

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageCacheTest {
    @Test
    fun imageLoaderEnablesBoundedDiskCache() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        val loader = app.newImageLoader()
        try {
            val cache = loader.diskCache
            assertNotNull(cache)
            assert(cache!!.maxSize > 0L)
        } finally {
            loader.shutdown()
        }
    }
}
