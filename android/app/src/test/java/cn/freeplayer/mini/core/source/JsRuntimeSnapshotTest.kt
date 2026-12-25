package cn.freeplayer.mini.core.source

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class JsRuntimeSnapshotTest {
    private lateinit var dir: File
    private val key = "c".repeat(64)

    private val script = """
        var __FP_SOURCE = {
          api:1, id:'unit', name:'Unit', version:'1.0.0', description:'', upstream:'https://example.invalid',
          direct_media:false, capabilities:['feed'],
          urls:{ feed:function(ctx){ return '/feed?page=' + ctx.page; } },
          parseList:function(text,ctx){ return {items:[], next:''}; },
          headers:function(){ return {'X-Test':'1'}; }
        };
    """.trimIndent()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("fp-v1-snap-").toFile()
        RhinoSnapshotCache.configureForTests(dir)
    }

    @After
    fun tearDown() {
        RhinoSnapshotCache.clearConfigurationForTests()
        dir.deleteRecursively()
    }

    @Test
    fun restoresInitializedV1ScopeWithoutParsingSource() = runBlocking {
        val first = JsRuntime(script, "unit", key)
        assertEquals("unit", first.meta.id)
        first.close()
        assertEquals(1, dir.listFiles()?.count { it.name.endsWith(".snap") })

        val second = JsRuntime("this is not valid javascript !!!", "unit", key)
        try {
            assertEquals("unit", second.meta.id)
            val request = second.url("feed", JSONObject().put("page", 3).toString())
            assertEquals("/feed?page=3", request.url)
        } finally {
            second.close()
        }
    }

    @Test
    fun hardWallTimeoutPoisonsRuntimeAndReturnsTimeoutError() = runBlocking {
        val loop = """
            var __FP_SOURCE = {
              api:1, id:'slow', name:'Slow', version:'1',
              urls:{ feed:function(){ while(true){} } }
            };
        """.trimIndent()
        val runtime = JsRuntime(loop, "slow", "", hardCallTimeoutMs = 120L)
        val started = System.nanoTime()
        val error = runCatching { runtime.url("feed", "{}") }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(error is cn.freeplayer.mini.core.model.SourceException)
        assertEquals(cn.freeplayer.mini.core.model.SourceException.Kind.TIMEOUT,
            (error as cn.freeplayer.mini.core.model.SourceException).kind)
        assertTrue(runtime.isClosed)
        assertTrue(elapsedMs < 1_500)
        runtime.close()
    }

    @Test
    fun hardInitTimeoutStopsCatchingTopLevelLoop() {
        val loop = """
            var __FP_SOURCE = {
              api:1, id:'slow-init', name:'SlowInit', version:'1',
              urls:{ feed:function(){ return '/x'; } }
            };
            while (true) { try { for (;;) {} } catch (e) {} }
        """.trimIndent()
        val started = System.nanoTime()
        val error = runCatching { JsRuntime(loop, "init-slow", "", initTimeoutMs = 150L) }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(error is cn.freeplayer.mini.core.model.SourceException)
        assertEquals(cn.freeplayer.mini.core.model.SourceException.Kind.TIMEOUT,
            (error as cn.freeplayer.mini.core.model.SourceException).kind)
        assertTrue(elapsedMs < 1_500)
    }
}
