package cn.freeplayer.mini.core.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.storage.Db
import cn.freeplayer.mini.core.storage.SettingsStore
import cn.freeplayer.mini.core.storage.SourceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.security.MessageDigest
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LocalSourceLifecycleTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var db: Db
    private lateinit var settings: SettingsStore
    private lateinit var store: SourceStore
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer().also { it.start() }
        db = Db(context, "src-${UUID.randomUUID()}.db")
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
        settings = SettingsStore(context)
        store = SourceStore(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        File(context.filesDir, "sources").deleteRecursively()
        File(context.filesDir, "gateway").deleteRecursively()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
        db.close()
        context.deleteDatabase(db.databaseName)
        File(context.filesDir, "sources").deleteRecursively()
        File(context.filesDir, "gateway").deleteRecursively()
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun genericV2UpdateDoesNotUseOrMutateHongguoPluginPolicy() = runBlocking {
        val hongguoPlugin = LocalJsV2Plugin(
            loadScript = { error("unused") },
            allowedOrigins = setOf("https://hongguo.example"),
            transport = LocalJsV2Transport { _, _, _ -> error("unexpected HTTP") },
        )
        val registry = SourceRegistry(
            context, OkHttpClient(), store, settings, scope,
            mapOf("hongguo-v2" to hongguoPlugin),
        )
        registry.init()
        fun genericScript(version: String) = """
            var SOURCE_ID = 'generic-test';
            var __FP_SOURCE_V2 = {
              manifest: { id: SOURCE_ID, name: 'Generic', protocol: '2', version: '$version',
                capabilities: ['feed'],
                policy: { origins: ['https://generic.example'] } },
              start: function () { return { type: 'result', data: {} }; },
              resume: function () { return { type: 'result', data: {} }; }
            };
        """.trimIndent()
        val record = registry.addLocalJs(genericScript("1.0.0"), packageUrl = server.url("/generic-test.js").toString())
            .getOrThrow()
        val updatedScript = genericScript("1.0.1")
        server.enqueue(MockResponse().setBody(share(updatedScript)))
        server.enqueue(MockResponse().setBody(updatedScript))
        assertTrue(registry.updateLocalJsSource(record))
        assertEquals("1.0.1", store.find(record.id)?.packageVersion)
        assertTrue(hongguoPlugin.policy.hostAllowed("hongguo.example"))
        assertFalse(hongguoPlugin.policy.hostAllowed("generic.example"))
    }

    @Test
    fun genericV2WithoutSourceIdConstantInstallsUsingManifestId() = runBlocking {
        val registry = registry(OkHttpClient())
        registry.init()
        val script = """
            var __FP_SOURCE_V2 = {
              manifest: { id: "literal-id", name: "Literal", protocol: "2",
                version: "1.0.0", capabilities: ["feed"] },
              start: function () { return { type: "result", data: {} }; },
              resume: function () { return { type: "result", data: {} }; }
            };
        """.trimIndent()
        val record = registry.addLocalJs(script).getOrThrow()
        assertEquals("literal-id", record.id)
        registry.select(record.id, chosen = true)
        assertEquals(SourceStatus.Ready, registry.status.value)
    }

    @Test
    fun legacyLocalGatewayAndDllSourcesAreRemoved() = runBlocking {
        store.upsert(SourceRecord("old-v1", "红果本地网关", SourceKind.PROTOCOL, baseUrl = "http://127.0.0.1:64517"))
        store.upsert(SourceRecord("old-gw", "旧网关", SourceKind.GATEWAY))
        store.upsert(SourceRecord("old-dll", "红果完整版", SourceKind.LOCAL_JS, jsPath = "C:/old/freeplayer_core.dll"))
        store.upsert(SourceRecord("keep", "正常源", SourceKind.LOCAL_JS))
        settings.setChosenSource("old-v1")
        val registry = registry(OkHttpClient())
        registry.init()
        assertEquals(listOf("keep"), store.all().map { it.id })
        assertEquals(listOf("keep"), registry.sources.value.map { it.id })
        assertTrue(registry.needsStartupChoice)
        assertFalse(settings.settings.value.sourceChosen)
    }

    @Test
    fun legacyGatewayIsRemovedWithoutNetwork() = runBlocking {
        settings.setChosenSource("hongguo")
        store.upsert(SourceRecord("hongguo", "红果完整版", SourceKind.GATEWAY, builtin = true, enabled = true))
        val core = File(context.filesDir, "gateway/gateway-0123456789ab").apply {
            parentFile?.mkdirs()
            writeText("old core")
        }
        val registry = registry(OkHttpClient())
        registry.init()
        assertTrue(registry.needsStartupChoice)
        assertNull(registry.active.value)
        assertFalse(registry.sources.value.any { it.id == "hongguo" })
        assertFalse(core.exists())
        assertTrue(settings.settings.value.activeSourceId.isEmpty())
        assertFalse(settings.settings.value.sourceChosen)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun cachedScriptLoadsOnRestartWithoutNetwork() = runBlocking {
        val script = v2Script("1.0.0")
        enqueueInstall(script)
        val first = registry(OkHttpClient())
        first.init()
        val record = first.installRecommended(recommendation()).getOrThrow()
        assertEquals("hongguo-v2", record.id)
        assertEquals("1.0.0", record.packageVersion)
        val cached = File(record.jsPath)
        assertTrue(cached.isFile)
        first.select(record.id, chosen = true)
        assertEquals(SourceStatus.Ready, first.status.value)
        assertEquals(2, server.requestCount)

        val offlineHttp = OkHttpClient.Builder().addInterceptor {
            throw IOException("startup must not hit the cloud")
        }.build()
        val second = registry(offlineHttp)
        second.init()
        assertEquals(SourceStatus.Ready, second.status.value)
        assertEquals(record.id, second.active.value?.record?.id)
        assertNotNull(second.active.value?.manifest)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun syncUpdatesOnlyChangedValidScript() = runBlocking {
        val v1 = v2Script("1.0.0")
        enqueueInstall(v1)
        val registry = registry(OkHttpClient())
        registry.init()
        val record = registry.installRecommended(recommendation()).getOrThrow()
        registry.select(record.id, chosen = true)
        val path = File(record.jsPath)
        assertEquals("/hongguo-v2.js", server.takeRequest().path)
        assertEquals("/hongguo-v2.js.sha256", server.takeRequest().path)

        // Unchanged: only the small sidecar is requested, never the whole script.
        server.enqueue(MockResponse().setBody(share(v1) + "  hongguo-v2.js\n"))
        val beforeUnchanged = server.requestCount
        assertEquals(emptyList<String>(), registry.syncInstalledLocalSources())
        assertEquals(v1, path.readText())
        assertEquals(share(v1), registry.active.value?.record?.packageSha256)
        assertEquals(beforeUnchanged + 1, server.requestCount)
        assertEquals("/hongguo-v2.js.sha256", server.takeRequest().path)

        val v2 = v2Script("1.0.1")
        server.enqueue(MockResponse().setBody(share(v2)))
        server.enqueue(MockResponse().setBody(v2))
        assertEquals(listOf(record.id), registry.syncInstalledLocalSources())
        val updated = checkNotNull(store.find(record.id))
        assertEquals(v2, File(updated.jsPath).readText())
        assertEquals(share(v2), updated.packageSha256)
        assertEquals("1.0.1", updated.packageVersion)
        assertEquals(SourceStatus.Ready, registry.status.value)
        assertEquals("1.0.1", registry.active.value?.manifest?.version)

        val invalid = v2Script("2.0.0").replace("id:'hongguo-v2'", "id:'not-hongguo'")
        server.enqueue(MockResponse().setBody(share(invalid)))
        server.enqueue(MockResponse().setBody(invalid))
        assertEquals(emptyList<String>(), registry.syncInstalledLocalSources())
        assertEquals(v2, File(updated.jsPath).readText())
        assertEquals("1.0.1", store.find(record.id)?.packageVersion)
    }

    @Test
    fun sidecarChecksumMismatchKeepsInstalledScript() = runBlocking {
        val v1 = v2Script("1.0.0")
        enqueueInstall(v1)
        val registry = registry(OkHttpClient())
        registry.init()
        val record = registry.installRecommended(recommendation()).getOrThrow()
        registry.select(record.id, chosen = true)
        val path = File(record.jsPath)

        val tampered = v2Script("9.9.9")
        server.enqueue(MockResponse().setBody(share(tampered)))
        server.enqueue(MockResponse().setBody(v1)) // hash does not match announced sidecar
        assertEquals(emptyList<String>(), registry.syncInstalledLocalSources())
        assertEquals(v1, path.readText())
        assertEquals("1.0.0", store.find(record.id)?.packageVersion)
        assertEquals(share(v1), store.find(record.id)?.packageSha256)
    }

    @Test
    fun missingSidecarFallsBackToFullScriptCheck() = runBlocking {
        val v1 = v2Script("1.0.0")
        enqueueInstall(v1)
        val registry = registry(OkHttpClient())
        registry.init()
        val record = registry.installRecommended(recommendation()).getOrThrow()
        registry.select(record.id, chosen = true)
        val path = File(record.jsPath)

        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody(v1))
        assertEquals(emptyList<String>(), registry.syncInstalledLocalSources())
        assertEquals(v1, path.readText())
    }

    @Test
    fun sidecarParserAcceptsBareAndSha256SumFormats() {
        val digest = share("hello")
        assertEquals(digest, parseSha256Sidecar(digest))
        assertEquals(digest, parseSha256Sidecar(digest.uppercase() + "  hongguo-v2.js\n"))
        assertEquals(null, parseSha256Sidecar("not a hash"))
        assertEquals(null, parseSha256Sidecar(digest + "0"))
    }

    @Test
    fun importingChangedScriptWithSameIdCreatesNewRecord() = runBlocking {
        val first = registry(OkHttpClient())
        first.init()
        val old = first.addLocalJs(v2Script("1.0.0")).getOrThrow()
        val updated = first.addLocalJs(v2Script("1.0.1")).getOrThrow()
        assertTrue(updated.id != old.id)
        assertEquals("1.0.1", updated.packageVersion)
        assertEquals(2, store.all().count { it.kind == SourceKind.LOCAL_JS })
        // A suffixed duplicate package is a first-class selectable source.
        first.select(updated.id, chosen = true)
        assertEquals(updated.id, first.active.value?.record?.id)
        assertEquals(SourceStatus.Ready, first.status.value)
        assertEquals("1.0.1", first.active.value?.manifest?.version)
    }

    @Test
    fun missingLocalFileIsRestoredBySidecarUpdate() = runBlocking {
        val script = v2Script("1.0.0")
        enqueueInstall(script)
        val registry = registry(OkHttpClient())
        registry.init()
        val record = registry.installRecommended(recommendation()).getOrThrow()
        registry.select(record.id, chosen = true)
        val path = File(record.jsPath)
        assertTrue(path.delete())
        assertFalse(path.exists())

        server.enqueue(MockResponse().setBody(share(script)))
        server.enqueue(MockResponse().setBody(script))
        assertEquals(listOf(record.id), registry.syncInstalledLocalSources())
        val restored = File(checkNotNull(store.find(record.id)).jsPath)
        assertTrue(restored.isFile)
        assertEquals(script, restored.readText())
        assertEquals(share(script), store.find(record.id)?.packageSha256)
    }

    @Test
    fun restartUsesCachedManifestAndCompilesScriptOnFirstOperation() = runBlocking {
        val script = v2Script("1.0.0")
        val scriptSha = share(script)
        assertFalse(LocalJsV2Source.hasCompiledCache(scriptSha))
        enqueueInstall(script)
        val first = registry(OkHttpClient())
        first.init()
        val record = first.installRecommended(recommendation()).getOrThrow()
        assertTrue(record.manifestJson.contains("\"v2_cache\":1"))
        // Install validation compiled the script once; selecting the source
        // reuses that compiled sandbox instead of compiling a second time.
        assertTrue(LocalJsV2Source.hasCompiledCache(scriptSha))
        first.select(record.id, chosen = true)
        assertEquals(SourceStatus.Ready, first.status.value)
        val stored = checkNotNull(store.find(record.id))
        assertTrue(stored.manifestJson.contains("\"script_sha\""))
        // Simulate an older cached manifest for the same validated script. If the
        // restart compiled Rhino during init(), the file's real "1.0.0" would
        // overwrite this marker before init returns.
        val tampered = stored.copy(
            manifestJson = stored.manifestJson.replace("\"version\":\"1.0.0\"", "\"version\":\"cached-9.9\""),
        )
        store.upsert(tampered)

        val offlineHttp = OkHttpClient.Builder().addInterceptor {
            throw IOException("startup must not hit the cloud")
        }.build()
        val second = registry(offlineHttp)
        second.init()
        val active = checkNotNull(second.active.value)
        assertEquals("cached-9.9", active.manifest?.version)
        assertEquals(2, server.requestCount)

        // First real operation runs the deferred compile and reveals the script's
        // actual manifest version (the operation itself fails on the fixture data).
        runCatching { active.feed("", "", 10, false) }
        assertEquals("1.0.0", active.manifest?.version)
    }

    @Test
    fun reinstallingRecommendationReplacesSameRecordInsteadOfDuplicating() = runBlocking {
        val v1 = v2Script("1.0.0")
        val v2 = v2Script("1.0.1")
        enqueueInstall(v1)
        enqueueInstall(v2)
        val registry = registry(OkHttpClient())
        registry.init()
        val first = registry.installRecommended(recommendation()).getOrThrow()
        val second = registry.installRecommended(recommendation()).getOrThrow()
        assertEquals(first.id, second.id)
        assertEquals("1.0.1", second.packageVersion)
        assertEquals(1, store.all().count { it.enabled && it.kind == SourceKind.LOCAL_JS })
        assertEquals(share(v2), store.find(first.id)?.packageSha256)
    }

    @Test
    fun missingLocalFileFailsWithoutNetwork() = runBlocking {
        val script = v2Script("1.0.0")
        enqueueInstall(script)
        val first = registry(OkHttpClient())
        first.init()
        val record = first.installRecommended(recommendation()).getOrThrow()
        first.select(record.id, chosen = true)
        File(record.jsPath).delete()

        val offlineHttp = OkHttpClient.Builder().addInterceptor {
            throw IOException("startup must not hit the cloud")
        }.build()
        val second = registry(offlineHttp)
        second.init()
        assertTrue(second.status.value is SourceStatus.Error)
        assertNull(second.active.value)
        assertTrue((second.status.value as SourceStatus.Error).message.contains("重新下载"))
        assertEquals(2, server.requestCount)
    }

    private fun registry(http: OkHttpClient): SourceRegistry {
        val plugin = LocalJsV2Plugin(
            loadScript = { error("the startup path must read the cached script") },
            allowedOrigins = emptySet(),
            transport = LocalJsV2Transport { _, _, _ -> error("unexpected HTTP") },
        )
        return SourceRegistry(context, http, store, settings, scope, mapOf("hongguo-v2" to plugin))
    }

    private fun recommendation() = RecommendedSource(
        id = "src_59ee9a9f2b6b",
        kind = "local-js",
        name = "红果短剧",
        url = "",
        packageUrl = server.url("/hongguo-v2.js").toString(),
        packageSha256 = "",
        packageVersion = "",
        summary = "",
        description = "",
    )

    private fun enqueueInstall(script: String) {
        server.enqueue(MockResponse().setBody(script))
        // The installer also tries the adjacent .sha256 sidecar; 404 means
        // "no sidecar" and falls back to accepting the downloaded script.
        server.enqueue(MockResponse().setResponseCode(404))
    }

    private fun v2Script(version: String): String {
        val caps = LocalJsV2Source.HONGGUO_V2_REQUIRED_CAPABILITIES.joinToString(",") { "'$it'" }
        return """
            var __FP_SOURCE_V2 = {
              manifest:{id:'hongguo-v2',name:'红果短剧',version:'$version',protocol:'2',capabilities:[$caps],
                ui:{home_tabs:[
                  {key:'all',title:'全部',channel:'',requires_auth:false,category_tag:''},
                  {key:'live',title:'真人剧',channel:'live',requires_auth:false,category_tag:''},
                  {key:'comic',title:'漫剧',channel:'comic',requires_auth:false,category_tag:''}
                ]}},
              start:function(op,args){ return {type:'result',data:{version:'$version'}}; },
              resume:function(state,response){ return {type:'result',data:{version:'$version'}}; }
            };
        """.trimIndent()
    }

    private fun share(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
}
