package cn.freeplayer.mini.feature.sources

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SourcesPageTest {
    private lateinit var app: MiniApp
    private val installedId = "hongguo-v2"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "recommended_sources.json").delete()
        app.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking {
            app.container.sources.initialized.first { it }
            app.container.sourceStore.delete(installedId)
            app.container.sources.refreshList()
        }
    }

    @After
    fun tearDown() {
        File(app.filesDir, "recommended_sources.json").delete()
        File(app.filesDir, "recommended_sources.json.tmp").delete()
        runBlocking {
            app.container.sourceStore.delete(installedId)
            app.container.sources.refreshList()
        }
        app.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun texts(root: View): List<String> {
        val out = ArrayList<String>()
        fun walk(view: View) {
            if (view is TextView) view.text?.toString()?.let(out::add)
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun waitForText(activity: android.app.Activity, value: String, timeoutMs: Long = 2_500): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (texts(activity.window.decorView).any { it == value }) return true
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return texts(activity.window.decorView).any { it == value }
    }

    @Test
    fun sourcesPageDoesNotFetchRecommendationsAndOpensOfficialOnTap() {
        val controller = Robolectric.buildActivity(
            SourcesActivity::class.java,
            Intent(app, SourcesActivity::class.java),
        ).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val all = texts(activity.window.decorView)
        assertFalse(all.any { it.contains(app.getString(R.string.src_recommended_loading)) })
        assertFalse(all.any { it == app.getString(R.string.src_install_and_use) })
        val label = app.getString(R.string.src_official_open)
        assertTrue(all.contains(label))

        var target: View? = null
        fun find(view: View) {
            if (target != null) return
            if (view is TextView && view.text?.toString() == label) target = view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))
        }
        find(activity.window.decorView)
        var clickable: View? = target
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent as? View
        assertNotNull(clickable)
        clickable!!.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val started = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(AddSourceActivity::class.java.name, started.component?.className)
        assertTrue(started.getBooleanExtra(AddSourceActivity.EXTRA_OFFICIAL, false))
        controller.pause().stop().destroy()
    }

    private fun clickableForText(root: View, value: String, last: Boolean = false): View? {
        val matches = ArrayList<View>()
        fun walk(view: View) {
            if (view is TextView && view.text?.toString() == value) {
                var clickable: View? = view
                while (clickable != null && !clickable.isClickable) clickable = clickable.parent as? View
                if (clickable != null && !matches.contains(clickable)) matches.add(clickable)
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root)
        return if (last) matches.lastOrNull() else matches.firstOrNull()
    }

    @Test
    fun officialPageShowsInstalledStateAndUninstallInsteadOfInstallAndUse() {
        val now = System.currentTimeMillis()
        val catalog = JSONObject().put("saved_at", now).put("sources", JSONArray().put(JSONObject()
            .put("id", "src_59ee9a9f2b6b")
            .put("kind", "local-js")
            .put("name", "红果短剧")
            .put("url", "")
            .put("package_url", SourceStore.HONGGUO_V2_URL)
            .put("package_sha256", "a".repeat(64))
            .put("package_version", "1.0.0")
            .put("summary", "精选短剧源")
            .put("description", "")))
        File(app.filesDir, "recommended_sources.json").writeText(catalog.toString(), Charsets.UTF_8)
        runBlocking {
            app.container.sourceStore.upsert(SourceRecord(
                installedId, "红果短剧", SourceKind.LOCAL_JS,
                packageUrl = SourceStore.HONGGUO_V2_URL,
                packageSha256 = "a".repeat(64),
                packageVersion = "1.0.0",
                order = 2,
            ))
            app.container.sources.refreshList()
        }

        val controller = Robolectric.buildActivity(
            AddSourceActivity::class.java,
            Intent(app, AddSourceActivity::class.java).putExtra(AddSourceActivity.EXTRA_OFFICIAL, true),
        ).setup()
        val activity = controller.get()
        assertTrue(waitForText(activity, app.getString(R.string.src_installed_badge)))
        val all = texts(activity.window.decorView)
        assertTrue(all.contains(app.getString(R.string.src_use)))
        assertTrue(all.contains(app.getString(R.string.src_delete)))
        assertFalse(all.contains(app.getString(R.string.src_install_and_use)))

        // Uninstalling asks for confirmation and really removes the record,
        // after which the row falls back to the install action.
        val uninstall = clickableForText(activity.window.decorView, app.getString(R.string.src_delete))
        assertNotNull(uninstall)
        uninstall!!.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        val confirm = clickableForText(dialog.window!!.decorView, app.getString(R.string.src_delete), last = true)
        assertNotNull(confirm)
        confirm!!.performClick()
        assertTrue(waitForText(activity, app.getString(R.string.src_install_and_use)))
        runBlocking { assertNull(app.container.sourceStore.find(installedId)) }

    }
}
