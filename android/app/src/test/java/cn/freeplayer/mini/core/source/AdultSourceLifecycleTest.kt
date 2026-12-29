package cn.freeplayer.mini.core.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.storage.Db
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AdultSourceLifecycleTest {
    private lateinit var context: Context
    private lateinit var db: Db
    private lateinit var settings: SettingsStore
    private lateinit var store: SourceStore
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Db(context, "adult-${UUID.randomUUID()}.db")
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
        settings = SettingsStore(context)
        store = SourceStore(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        File(context.filesDir, "sources").deleteRecursively()
        File(context.filesDir, "recommended_sources.json").delete()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        context.deleteDatabase(db.databaseName)
        File(context.filesDir, "sources").deleteRecursively()
        File(context.filesDir, "recommended_sources.json").delete()
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun firstRunFetchesFeaturedCatalogAndDoesNotInstallDefaults() = runBlocking {
        var calls = 0
        var path = ""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            path = chain.request().url.encodedPath + "?" + chain.request().url.encodedQuery.orEmpty()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(CATALOG.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val registry = registry(http)
        registry.init()
        assertTrue(registry.needsStartupChoice)
        assertTrue(registry.sources.value.isEmpty())
        assertNull(registry.active.value)
        assertFalse(settings.settings.value.sourceChosen)

        val catalog = registry.fetchRecommended().getOrThrow()
        assertEquals(1, calls)
        assertTrue(path.contains("featured=1"))
        assertEquals(listOf("hongguo-v2", "thisav", "marked"), catalog.map { it.id })
        assertFalse(catalog.first { it.id == "thisav" }.adult)
        assertTrue(catalog.first { it.id == "marked" }.adult)
        assertEquals(listOf("hongguo-v2", "thisav"), registry.visibleRecommended(catalog).map { it.id })
        assertTrue(registry.sources.value.isEmpty())
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun adultInstallIsBlockedUntilHiddenModeAndHideKeepsFiles() = runBlocking {
        val registry = registry(OkHttpClient())
        registry.init()
        val blocked = registry.addLocalJs(adultScript())
        assertTrue(blocked.isFailure)
        assertTrue(store.all().isEmpty())

        settings.setHiddenAdvancedMode(true)
        registry.syncAdultVisibility()
        val installed = registry.addLocalJs(adultScript()).getOrThrow()
        assertTrue(installed.isAdultSource())
        registry.select(installed.id, chosen = true)
        assertEquals(installed.id, registry.active.value?.record?.id)
        assertEquals(listOf(installed.id), registry.visibleSources.value.map { it.id })

        settings.setHiddenAdvancedMode(false)
        registry.syncAdultVisibility()
        assertEquals(1, store.all().size)
        assertEquals(installed.id, store.all().single().id)
        assertTrue(File(store.all().single().jsPath).isFile)
        assertTrue(registry.visibleSources.value.isEmpty())
        assertNull(registry.active.value)
        assertTrue(registry.needsStartupChoice)
        registry.select(installed.id, chosen = true)
        assertNull(registry.active.value)

        settings.setHiddenAdvancedMode(true)
        registry.syncAdultVisibility()
        assertEquals(listOf(installed.id), registry.visibleSources.value.map { it.id })
        registry.select(installed.id, chosen = true)
        assertEquals(installed.id, registry.active.value?.record?.id)
    }

    private fun registry(http: OkHttpClient) = SourceRegistry(
        context, http, store, settings, scope, emptyMap(),
    )

    private fun adultScript() = """
        var __FP_SOURCE = {api:1,id:'adult-demo',name:'Adult Demo',adult:true,
          upstream:'https://example.com',capabilities:['search'],
          urls:{search:function(){return '/s';}},
          parseList:function(){return {items:[]};}};
    """.trimIndent()

    private companion object {
        val CATALOG = """
            {"sources":[
              {"id":"hongguo-v2","kind":"local-js","name":"红果短剧",
               "package_url":"https://example.com/hongguo-v2.js"},
              {"id":"thisav","kind":"local-js","name":"ThisAv",
               "package_url":"https://example.com/thisav.js","tags":["adult"]},
              {"id":"marked","kind":"local-js","name":"Marked",
               "package_url":"https://example.com/marked.js","adult":true}
            ]}
        """.trimIndent()
    }
}
