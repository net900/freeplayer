package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.ConsString
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.json.JsonParser

/** A compiled V2 scope reused across operations; calls are serialized by [lock]. */
internal class LocalJsV2Compiled internal constructor(
    internal val lock: Any,
    internal val scope: ScriptableObject,
    internal val source: NativeObject,
    internal val start: Function,
    internal val resume: Function,
)

/** One operation view over a compiled scope; no Java objects/functions or HTTP are exposed to JS. */
internal class LocalJsV2Runtime(
    private val limits: LocalJsV2Limits,
    private val job: Job,
    private val deadline: Long,
    private val compiled: LocalJsV2Compiled? = null,
    private val cacheKey: String = "",
) {
    private var jsStart = 0L
    private var jsRemaining = limits.jsMillis * 1_000_000L
    private var instructionsRemaining = limits.jsInstructions
    private var scope: ScriptableObject? = null
    private var source: NativeObject? = null
    private var start: Function? = null
    private var resume: Function? = null

    private val factory = object : ContextFactory() {
        override fun makeContext(): Context = super.makeContext().apply {
            optimizationLevel = -1
            languageVersion = Context.VERSION_1_8
            maximumInterpreterStackDepth = 128
            instructionObserverThreshold = 1_000
            setClassShutter(ClassShutter { false })
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            instructionsRemaining -= instructionCount
            checkJs()
        }
    }

    private fun compileAndRun(cx: Context, script: String, readManifest: Boolean): Pair<LocalJsV2Compiled, JSONObject?> {
        val (compiledScript, fromCache) = RhinoSnapshotCache.compileOrLoad(
            cx,
            script.removePrefix("\uFEFF"),
            "fp-source-v2.js",
            cacheKey,
        )
        if (fromCache) StartupTrace.markOnce("v2_script_cache_hit")
        else if (cacheKey.isNotEmpty()) StartupTrace.markOnce("v2_script_cache_saved")
        val loadedScope = cx.initSafeStandardObjects()
        compiledScript.exec(cx, loadedScope)
        val loadedSource = loadedScope.get("__FP_SOURCE_V2", loadedScope) as? NativeObject
            ?: invalidV2("Missing __FP_SOURCE_V2 object")
        val loadedStart = loadedSource.get("start", loadedSource) as? Function
            ?: invalidV2("Missing V2 start function")
        val loadedResume = loadedSource.get("resume", loadedSource) as? Function
            ?: invalidV2("Missing V2 resume function")
        scope = loadedScope; source = loadedSource; start = loadedStart; resume = loadedResume
        val manifest = if (readManifest) project(loadedSource.get("manifest", loadedSource)) else null
        return LocalJsV2Compiled(Any(), loadedScope, loadedSource, loadedStart, loadedResume) to manifest
    }

    fun load(script: String, readManifest: Boolean): JSONObject? = runJs { cx ->
        compileAndRun(cx, script, readManifest).second
    }

    fun compileScript(script: String, readManifest: Boolean): Pair<LocalJsV2Compiled, JSONObject?> =
        runJs { cx -> compileAndRun(cx, script, readManifest) }

    private fun <T> withScope(block: (Context, ScriptableObject, NativeObject, Function, Function) -> T): T {
        val active = compiled ?: LocalJsV2Compiled(
            Any(), checkNotNull(scope) { "V2 runtime is not loaded" },
            checkNotNull(source), checkNotNull(start), checkNotNull(resume),
        )
        return synchronized(active.lock) {
            runJs { cx -> block(cx, active.scope, active.source, active.start, active.resume) }
        }
    }

    fun start(operation: String, args: JSONObject): JSONObject = start(operation, args.toString())

    fun start(operation: String, argsJson: String): JSONObject =
        withScope { cx, activeScope, activeSource, activeStart, _ ->
            val scriptArgs = JsonParser(cx, activeScope).parseValue(argsJson)
            project(activeStart.call(cx, activeScope, activeSource, arrayOf(operation, scriptArgs)))
        }

    fun resume(state: JSONObject, response: LocalJsV2Response): JSONObject =
        withScope { cx, activeScope, activeSource, _, activeResume ->
            val parser = JsonParser(cx, activeScope)
            val scriptState = parser.parseValue(state.toString())
            // Hand the body to JS as a native string instead of JSON-escaping and
            // re-parsing multi-megabyte feed payloads on every resume.
            val scriptResponse = cx.newObject(activeScope)
            ScriptableObject.putProperty(scriptResponse, "status", response.status.toDouble())
            ScriptableObject.putProperty(scriptResponse, "body", response.body)
            if (response.bodyBase64 != null) {
                ScriptableObject.putProperty(scriptResponse, "body_base64", response.bodyBase64)
            }
            if (response.headers.isNotEmpty()) {
                ScriptableObject.putProperty(
                    scriptResponse,
                    "headers",
                    parser.parseValue(JSONObject(response.headers).toString()),
                )
            }
            project(activeResume.call(cx, activeScope, activeSource, arrayOf(scriptState, scriptResponse)))
        }

    fun resumeParallel(state: JSONObject, responses: List<LocalJsV2Response>): JSONObject =
        withScope { cx, activeScope, activeSource, _, activeResume ->
            val parser = JsonParser(cx, activeScope)
            val scriptState = parser.parseValue(state.toString())
            val array = cx.newArray(activeScope, responses.size)
            responses.forEachIndexed { index, response ->
                val item = cx.newObject(activeScope)
                ScriptableObject.putProperty(item, "status", response.status.toDouble())
                ScriptableObject.putProperty(item, "body", response.body)
                if (response.bodyBase64 != null) {
                    ScriptableObject.putProperty(item, "body_base64", response.bodyBase64)
                }
                if (response.headers.isNotEmpty()) {
                    ScriptableObject.putProperty(
                        item,
                        "headers",
                        parser.parseValue(JSONObject(response.headers).toString()),
                    )
                }
                ScriptableObject.putProperty(array, index, item)
            }
            val scriptResponse = cx.newObject(activeScope)
            ScriptableObject.putProperty(scriptResponse, "responses", array)
            project(activeResume.call(cx, activeScope, activeSource, arrayOf(scriptState, scriptResponse)))
        }

    // The observer cannot preempt Rhino's native built-ins; also check after they return.
    private fun checkJs() {
        job.ensureActive()
        if (System.nanoTime() - deadline >= 0L || System.nanoTime() - jsStart >= jsRemaining ||
            instructionsRemaining < 0
        ) throw BudgetExceeded()
    }

    private fun <T> runJs(block: (Context) -> T): T {
        jsStart = System.nanoTime()
        try {
            checkJs()
            val cx = factory.enterContext()
            try {
                return block(cx).also { checkJs() }
            } finally {
                Context.exit()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceException) {
            throw e
        } catch (_: BudgetExceeded) {
            throw SourceException("V2 JavaScript budget exceeded", kind = SourceException.Kind.TIMEOUT)
        } catch (_: StackOverflowError) {
            throw SourceException("V2 JavaScript stack limit exceeded", kind = SourceException.Kind.JS)
        } catch (_: Exception) {
            throw SourceException("V2 JavaScript execution failed", kind = SourceException.Kind.JS)
        } finally {
            jsRemaining -= System.nanoTime() - jsStart
        }
    }

    // Do not call a script-controlled JSON.stringify/toJSON. Copy only bounded JSON values.
    private fun project(value: Any?): JSONObject = (Projection().copy(value, 0) as? JSONObject)
        ?: invalidV2("Expected a V2 JSON object")

    private inner class Projection {
        private var chars = limits.stepChars
        private var nodes = 65_536

        private fun count(length: Int) {
            if (length < 0 || length > chars) invalidV2("V2 step exceeds the output limit")
            chars -= length
        }

        fun copy(value: Any?, depth: Int): Any {
            checkJs()
            if (--nodes < 0 || depth > 24) invalidV2("V2 step is too large or deeply nested")
            return when (value) {
                null -> JSONObject.NULL
                is Boolean -> value
                is Number -> value.toDouble().takeIf { it.isFinite() }
                    ?: invalidV2("Non-finite number in V2 step")
                is String -> value.also { count(it.length) }
                is ConsString -> { count(value.length); value.toString() }
                is NativeArray -> {
                    if (value.length > 4_096 || value.length > nodes) {
                        invalidV2("V2 step contains too many values")
                    }
                    JSONArray().also { out ->
                        for (i in 0 until value.length.toInt()) out.put(copy(value.get(i, value), depth + 1))
                    }
                }
                is NativeObject -> JSONObject().also { out ->
                    val ids = value.ids
                    if (ids.size > 4_096 || ids.size > nodes) {
                        invalidV2("V2 step contains too many values")
                    }
                    for (id in ids) {
                        val key = when (id) {
                            is String -> id
                            is Int -> id.toString()
                            else -> invalidV2("Invalid V2 object key")
                        }
                        count(key.length)
                        val field = if (id is Int) value.get(id, value) else value.get(key, value)
                        out.put(key, copy(field, depth + 1))
                    }
                }
                else -> invalidV2("V2 steps may contain only JSON values")
            }
        }
    }

    // An Error, rather than a JS exception a script could catch and continue from.
    private class BudgetExceeded : Error()
}

internal fun invalidV2(message: String): Nothing =
    throw SourceException(message, kind = SourceException.Kind.PARSE)
