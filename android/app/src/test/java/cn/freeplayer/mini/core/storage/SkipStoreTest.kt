package cn.freeplayer.mini.core.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SettingsTestApp::class)
class SkipStoreTest {

    private lateinit var context: Context

    @Before
    fun clearPreferences() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("fp_skip", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun seriesSettingIsScopedBySourceAndItem() {
        val store = SkipStore(context)
        assertNull(store.get("jiguang", "item-1"))
        store.set("jiguang", "item-1", SeriesSkip(enabled = true, introMs = 90_000, outroMs = 60_000))
        val saved = store.get("jiguang", "item-1")
        assertTrue(saved != null && saved.enabled)
        assertEquals(90_000L, saved?.introMs ?: -1L)
        assertEquals(60_000L, saved?.outroMs ?: -1L)
        assertNull(store.get("other", "item-1"))
        assertNull(store.get("jiguang", "item-2"))
    }

    @Test
    fun clearFallsBackToGlobal() {
        val store = SkipStore(context)
        store.set("jiguang", "item-1", SeriesSkip(enabled = true, introMs = 30_000, outroMs = 10_000))
        store.clear("jiguang", "item-1")
        assertNull(store.get("jiguang", "item-1"))
    }
}