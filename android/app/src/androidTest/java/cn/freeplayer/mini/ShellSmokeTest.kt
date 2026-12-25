package cn.freeplayer.mini

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.source.SourceRegistry
import cn.freeplayer.mini.core.storage.Db
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal on-device smoke coverage for the shell. Source startup and update
 * logic are covered by JVM tests; this checks that legacy local-gateway state
 * is cleaned without a network request and the main shell still launches.
 */
@RunWith(AndroidJUnit4::class)
class ShellSmokeTest {

    @Test
    fun startupClearsLegacyGatewayWithoutNetwork() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val suffix = UUID.randomUUID().toString()
        val files = File(app.cacheDir, "source-lifecycle-$suffix").apply { mkdirs() }
        val dbName = "source-lifecycle-$suffix.db"
        val prefsName = "source-lifecycle-$suffix"
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(prefsName, mode)
        }
        val db = Db(context, dbName)
        val sourceStore = SourceStore(db)
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("No network expected")
        }.build()
        try {
            val settings = SettingsStore(context)
            assertEquals("", settings.settings.value.activeSourceId)
            assertFalse(settings.settings.value.sourceChosen)
            settings.setChosenSource("hongguo")
            sourceStore.upsert(SourceRecord(
                id = "hongguo", name = "红果短剧", kind = SourceKind.GATEWAY,
                builtin = true, enabled = true,
            ))
            val gatewayDir = File(files, "gateway").apply { mkdirs() }
            val core = File(gatewayDir, "gateway-0123456789ab").apply { writeText("core") }
            val registry = SourceRegistry(context, http, sourceStore, settings, background)
            registry.init()
            assertTrue(registry.needsStartupChoice)
            assertNull(registry.active.value)
            assertFalse(registry.sources.value.any { it.id == "hongguo" })
            assertFalse(core.exists())
            assertTrue(settings.settings.value.activeSourceId.isEmpty())
            assertFalse(settings.settings.value.sourceChosen)
            assertEquals(0, requests.get())
        } finally {
            background.cancel()
            db.close()
            app.deleteDatabase(dbName)
            app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
            files.deleteRecursively()
        }
    }

    @Test
    fun mainActivityLaunchesWithoutFinishing() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
                assertNotNull(activity.findViewById(android.R.id.content))
            }
        }
    }
}
