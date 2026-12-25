package cn.freeplayer.mini.core.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.storage.Db
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RecommendedSourcesCacheTest {
    private lateinit var context: Context
    private lateinit var db: Db
    private lateinit var settings: SettingsStore
    private lateinit var store: SourceStore
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Db(context, "rec-${UUID.randomUUID()}.db")
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
        settings = SettingsStore(context)
        store = SourceStore(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        File(context.filesDir, "recommended_sources.json").delete()
        File(context.filesDir, "recommended_sources.json.tmp").delete()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        context.deleteDatabase(db.databaseName)
        File(context.filesDir, "recommended_sources.json").delete()
        File(context.filesDir, "recommended_sources.json.tmp").delete()
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun offlineRestartUsesDiskCatalogWithoutHttp() = runBlocking {
        var calls = 0
        val online = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(CATALOG.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val first = registry(online)
        assertNull(first.cachedRecommended())
        val loaded = first.fetchRecommended().getOrThrow()
        assertEquals(listOf("hongguo-v2"), loaded.map { it.id })
        assertEquals("红果短剧", loaded.single().name)
        assertEquals(1, calls)

        val offline = OkHttpClient.Builder().addInterceptor {
            throw IOException("restart must not need the network")
        }.build()
        val second = registry(offline)
        val cached = second.cachedRecommended()
        assertNotNull(cached)
        assertEquals("红果短剧", cached!!.single().name)
        val returned = second.fetchRecommended().getOrThrow()
        assertEquals("hongguo-v2", returned.single().id)
        assertEquals(1, calls)
    }

    @Test
    fun staleCatalogSurvivesFailedRefreshAndCorruptFileIsIgnored() = runBlocking {
        var calls = 0
        val online = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(CATALOG.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val first = registry(online)
        first.fetchRecommended().getOrThrow()

        // Aged beyond 12h: default fetch tries network, failure keeps the snapshot.
        val file = File(context.filesDir, "recommended_sources.json")
        file.writeText(file.readText().replace("\"saved_at\":", "\"saved_at\":0,\"old\":"), Charsets.UTF_8)
        val failing = registry(OkHttpClient.Builder().addInterceptor {
            throw IOException("offline")
        }.build())
        assertTrue(failing.fetchRecommended().isFailure)
        assertEquals("hongguo-v2", failing.cachedRecommended()!!.single().id)

        file.writeText("not json")
        val corrupt = registry(OkHttpClient.Builder().addInterceptor {
            throw IOException("offline")
        }.build())
        assertNull(corrupt.cachedRecommended())
        assertEquals(1, calls)
    }

    @Test
    fun concurrentStartupFetchHitsNetworkOnce() = runBlocking {
        var calls = 0
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(CATALOG.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val registry = registry(http)
        val first = async(Dispatchers.IO) { registry.fetchRecommended() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) { registry.fetchRecommended() }
        // Give the second caller time to queue on the single-flight lock.
        Thread.sleep(100)
        release.countDown()
        val a = first.await().getOrThrow()
        val b = second.await().getOrThrow()
        assertEquals("hongguo-v2", a.single().id)
        assertEquals("hongguo-v2", b.single().id)
        assertEquals(1, calls)
    }

    private fun registry(http: OkHttpClient) = SourceRegistry(
        context, http, store, settings, scope, emptyMap(),
    )

    private companion object {
        val CATALOG = """
            {"sources":[
              {"id":"old-core","kind":"gateway","name":"旧核心"},
              {"id":"hongguo-v2","kind":"local-js","name":"红果短剧",
               "package_url":"https://example.com/hongguo-v2.js","package_version":"1.0.1"}
            ]}
        """.trimIndent()
    }
}
