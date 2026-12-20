package cn.freeplayer.mini

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.freeplayer.mini.core.source.GatewayManager
import cn.freeplayer.mini.core.source.GatewayState
import cn.freeplayer.mini.core.source.SourceRegistry
import cn.freeplayer.mini.core.storage.Db
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.storage.LibraryStore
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
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Minimal on-device smoke coverage for the shell. It deliberately uses the
 * bundled Jiguang JS source so the first screen does not depend on a gateway
 * download or a live network; global screen flows still belong to manual
 * device acceptance.
 */
@RunWith(AndroidJUnit4::class)
class ShellSmokeTest {

    @Before
    fun useBundledSource() {
        val app = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as MiniApp
        app.container.settings.setChosenSource("jiguang")
        runBlocking {
            app.container.sources.select("jiguang", persist = true, chosen = true)
        }
    }

    @Test
    fun startupAndUninstallKeepGatewayOptInAndLocalLibrary() = runBlocking {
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
        val library = LibraryStore(db)
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("No network expected")
        }.build()
        fun registry(settings: SettingsStore, gateway: GatewayManager) =
            SourceRegistry(context, http, sourceStore, settings, gateway, background)
        try {
            val cleanSettings = SettingsStore(context)
            assertEquals("", cleanSettings.settings.value.activeSourceId)
            assertFalse(cleanSettings.settings.value.sourceChosen)
            val cleanGateway = GatewayManager(context, http, "source-test", scope = background)
            val fresh = registry(cleanSettings, cleanGateway)
            fresh.init()
            assertTrue(fresh.needsStartupChoice)
            assertNull(fresh.active.value)
            assertEquals(GatewayState.Idle, cleanGateway.state.value)
            assertTrue(cleanGateway.ensure().isFailure)
            assertEquals(0, requests.get())

            // Older builds could save an implicit Hongguo selection on startup.
            cleanSettings.setActiveSource("hongguo")
            val legacySettings = SettingsStore(context)
            val legacy = registry(legacySettings, cleanGateway)
            legacy.init()
            assertTrue(legacy.needsStartupChoice)
            assertEquals(GatewayState.Idle, cleanGateway.state.value)

            val gatewayDir = File(files, "gateway").apply { mkdirs() }
            val core = File(gatewayDir, "gateway-0123456789ab").apply { writeText("core") }
            val partial = File(gatewayDir, "gateway-0123456789ab.part").apply { writeText("pending") }
            val userFile = File(gatewayDir, "local-account.json").apply { writeText("keep") }
            library.upsertHistory(LibraryEntry("hongguo", "item", "History", "", positionMs = 1200))
            legacy.deleteSource("hongguo").getOrThrow()
            assertFalse(core.exists())
            assertFalse(partial.exists())
            assertEquals("keep", userFile.readText())
            assertEquals(1200L, library.historyFor("hongguo", "item")?.positionMs)
            assertFalse(cleanGateway.checkForUpdate())

            val restartedSettings = SettingsStore(context)
            val restarted = registry(restartedSettings, GatewayManager(context, http, "source-test", scope = background))
            restarted.init()
            assertFalse(restarted.sources.value.any { it.id == "hongguo" })
            assertTrue(restarted.builtins.value.any { it.id == "hongguo" && !it.enabled })
            assertTrue(restarted.sources.value.any { it.id == "jiguang" })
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