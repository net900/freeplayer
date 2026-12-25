package cn.freeplayer.mini.core.source

import kotlinx.coroutines.Job
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mozilla.javascript.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class RhinoSnapshotCacheTest {
    private lateinit var dir: File
    private val key = "b".repeat(64)
    private val limits = LocalJsV2Limits()

    private val script = """
        var __FP_SOURCE_V2 = {
          manifest:{id:'unit',name:'Unit',version:'1.0.0',protocol:'2',capabilities:['feed']},
          helper:(function(){ var n=40; var re=/a+/g; var t=`x${'$'}{n}`; return function(){ return n+2; }; })(),
          start:function(op,args){ var n=JSON.parse(JSON.stringify(this.helper())); return {type:'result', data:{op:op, x:args.x, answer:n}}; },
          resume:function(state,response){ return {type:'result', data:{ok:true}}; }
        };
    """.trimIndent()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("fp-snap-").toFile()
        RhinoSnapshotCache.configureForTests(dir)
    }

    @After
    fun tearDown() {
        RhinoSnapshotCache.clearConfigurationForTests()
        dir.deleteRecursively()
    }

    private fun runtime(compiled: LocalJsV2Compiled? = null) = LocalJsV2Runtime(
        limits, Job(), System.nanoTime() + 10_000_000_000L, compiled, key,
    )

    private fun start(compiled: LocalJsV2Compiled, x: Int): JSONObject =
        runtime(compiled).start("op", JSONObject().put("x", x)).optJSONObject("data")!!
            .let { JSONObject(it.toString()) }

    @Test
    fun restoresInitializedScopeAndClosuresWithoutParsingSource() {
        val (compiled, manifest) = runtime().compileScript(script, readManifest = true)
        assertEquals("unit", manifest!!.optString("id"))
        assertEquals(42, start(compiled, 1).optInt("answer"))
        assertEquals(1, dir.listFiles()?.count { it.name.endsWith(".snap") })

        // Invalid source is never parsed when the disk snapshot for this SHA exists.
        val (restored, cachedManifest) = runtime().compileScript("this is not valid js !!!", readManifest = true)
        assertEquals("unit", cachedManifest!!.optString("id"))
        val data = start(restored, 7)
        assertEquals(7, data.optInt("x"))
        assertEquals(42, data.optInt("answer"))
    }

    @Test
    fun corruptSnapshotFallsBackToCompilingLocalSource() {
        val (compiled, _) = runtime().compileScript(script, readManifest = true)
        assertEquals(42, start(compiled, 1).optInt("answer"))
        val file = dir.listFiles()!!.single { it.name.endsWith(".snap") }
        file.writeBytes(byteArrayOf(1, 2, 3, 4))

        val (fresh, manifest) = runtime().compileScript(script, readManifest = true)
        assertEquals("unit", manifest!!.optString("id"))
        assertEquals(42, start(fresh, 2).optInt("answer"))
        val (restored, _) = runtime().compileScript("broken", readManifest = true)
        assertEquals(42, start(restored, 3).optInt("answer"))
    }

    @Test
    fun restoredSnapshotStillEnforcesInstructionBudget() {
        val looping = """
            var __FP_SOURCE_V2 = {
              manifest:{id:'unit',name:'Unit',version:'1.0.0',protocol:'2',capabilities:['feed']},
              start:function(){ while(true){} },
              resume:function(state,response){ return {type:'result', data:{}}; }
            };
        """.trimIndent()
        val tight = LocalJsV2Limits(totalMillis = 2_000, jsMillis = 500, jsInstructions = 50_000)
        val first = LocalJsV2Runtime(tight, Job(), System.nanoTime() + 5_000_000_000L, null, key)
            .compileScript(looping, readManifest = true)
        assertTrue(first.second != null)
        val restored = LocalJsV2Runtime(tight, Job(), System.nanoTime() + 5_000_000_000L, null, key)
            .compileScript("invalid", readManifest = true).first
        val failure = runCatching {
            LocalJsV2Runtime(tight, Job(), System.nanoTime() + 5_000_000_000L, restored, key)
                .start("op", JSONObject())
        }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull() is cn.freeplayer.mini.core.model.SourceException)
    }

    @Test
    fun disallowedSerializedClassIsRejectedAndFallsBackToSource() {
        val file = File(dir, "v1_$key.snap")
        FileOutputStream(file).use { fos ->
            fos.write(byteArrayOf(70, 80, 74, 83, 66, 67, 49, 10))
            GZIPOutputStream(fos).use { gz ->
                java.io.ObjectOutputStream(gz).use { out ->
                    out.writeObject(java.util.ArrayList<String>().apply { add("not-rhino") })
                }
            }
        }
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            val script = "var __FP_SOURCE_V2 = {manifest:{id:'unit',name:'Unit',version:'1',protocol:'2'}};"
            val (compiled, fromCache) = RhinoSnapshotCache.compileOrLoad(cx, script, "test.js", key)
            assertTrue(!fromCache)
            assertTrue(compiled != null)
        } finally {
            Context.exit()
        }
    }
}
