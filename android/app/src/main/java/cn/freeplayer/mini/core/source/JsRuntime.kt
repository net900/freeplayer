package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.EvaluatorException
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.io.Closeable
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Tiny QuickJS-like sandbox on top of Rhino. The script can only see standard
 * ECMAScript built-ins and `__FP_SOURCE`; no Java classes, files or sockets.
 * All calls are serialized on one daemon thread and bounded by a wall clock
 * deadline plus an instruction-count guard.
 */
class JsRuntime(
    script: String,
    private val label: String,
    private val cacheKey: String = "",
    private val hardCallTimeoutMs: Long = CALL_HARD_TIMEOUT_MS,
    private val initTimeoutMs: Long = INIT_HARD_TIMEOUT_MS,
) : Closeable {

    private val factory = object : ContextFactory() {
        override fun makeContext(): Context {
            val cx = super.makeContext()
            cx.optimizationLevel = -1
            cx.maximumInterpreterStackDepth = 128
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = 10_000
            cx.setClassShutter(ClassShutter { _ -> false })
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            // A Java Error is not catchable by script try/catch and stops a
            // script that otherwise catches the deadline exception forever.
            if (closed) throw JsAbortedError
            val deadline = deadlineNanos
            if (deadline != 0L && System.nanoTime() > deadline) {
                throw EvaluatorException("JS 执行超时")
            }
        }
    }

    @Volatile
    private var deadlineNanos: Long = 0L
    @Volatile
    private var closed = false
    val isClosed: Boolean get() = closed
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "fp-js-$label").apply { isDaemon = true }
    }
    private lateinit var scope: ScriptableObject

    val meta: JsMeta

    init {
        if (script.length > MAX_SCRIPT_CHARS) {
            throw SourceException(message = "JS 源过大", kind = SourceException.Kind.JS)
        }
        // V2 uses a different host contract (`__FP_SOURCE_V2`) and must never
        // enter the legacy Rhino loader; give a direct message instead of the
        // raw "ReferenceError: __FP_SOURCE is not defined".
        if (V2_GLOBAL.containsMatchIn(script) && !LEGACY_GLOBAL.containsMatchIn(script)) {
            throw SourceException(
                message = "这是 SourceProtocol V2 源，不能按普通 JS 源加载；请直接使用内置红果短剧 V2",
                kind = SourceException.Kind.JS,
            )
        }
        val future = try {
            executor.submit(Callable { initialize(script) })
        } catch (_: RuntimeException) {
            throw SourceException(message = "JS 初始化失败", kind = SourceException.Kind.JS)
        }
        val initialized = try {
            future.get(initTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            abandon()
            throw SourceException(message = "JS 初始化超时", kind = SourceException.Kind.TIMEOUT)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is SourceException) throw cause
            if (cause is RhinoException) {
                throw SourceException(
                    message = cause.details() ?: cause.message ?: "JS 解析失败",
                    kind = SourceException.Kind.JS,
                    cause = cause,
                )
            }
            if (cause is StackOverflowError) {
                throw SourceException(message = "JS 初始化栈溢出", kind = SourceException.Kind.JS, cause = cause)
            }
            throw SourceException(message = cause?.message ?: "JS 初始化失败", kind = SourceException.Kind.JS, cause = cause)
        } catch (e: InterruptedException) {
            future.cancel(true)
            abandon()
            throw SourceException(message = "JS 初始化已取消", kind = SourceException.Kind.JS, cause = e)
        }
        meta = initialized
    }

    private fun initialize(script: String): JsMeta {
        val sourceText = if (script.startsWith("\uFEFF")) script.substring(1) else script
        val cx = factory.enterContext()
        try {
            deadlineNanos = System.nanoTime() + INIT_TIMEOUT_NANOS
            val (compiledScript, fromCache) = RhinoSnapshotCache.compileOrLoad(
                cx, sourceText, "source-$label.js", cacheKey,
            )
            if (fromCache) StartupTrace.markOnce("v1_script_cache_hit")
            else if (cacheKey.isNotEmpty()) StartupTrace.markOnce("v1_script_cache_saved")
            scope = cx.initSafeStandardObjects()
            stripDangerousGlobals()
            compiledScript.exec(cx, scope)
            val raw = evalChecked(
                """
                JSON.stringify((function () {
                  var s = __FP_SOURCE;
                  if (!s || typeof s !== 'object') return null;
                  return {
                    api: s.api || 0,
                    id: s.id || '',
                    name: s.name || '',
                    version: s.version || '',
                    description: s.description || '',
                    upstream: s.upstream || '',
                    direct_media: !!s.direct_media,
                    capabilities: s.capabilities || [],
                    has_hero: !!(s.urls && typeof s.urls.hero === 'function' && typeof s.parseHero === 'function'),
                    brand: s.brand || null,
                    ui: s.ui || null,
                    auth: s.auth || null
                  };
                })())
                """.trimIndent(),
            ) ?: throw SourceException(message = "脚本没有声明 __FP_SOURCE", kind = SourceException.Kind.JS)
            val parsed = JsMeta.from(JSONObject(raw))
            if (parsed.api != 0 && parsed.api != 1) {
                throw SourceException(message = "不支持的 JS 源 API 版本 ${parsed.api}", kind = SourceException.Kind.JS)
            }
            if (parsed.id.isEmpty() || parsed.name.isEmpty()) {
                throw SourceException(message = "脚本缺少 id 或 name", kind = SourceException.Kind.JS)
            }
            return parsed
        } catch (e: SourceException) {
            throw e
        } catch (e: RhinoException) {
            throw SourceException(message = e.details() ?: e.message ?: "JS 解析失败", kind = SourceException.Kind.JS, cause = e)
        } catch (e: StackOverflowError) {
            throw SourceException(message = "JS 初始化栈溢出", kind = SourceException.Kind.JS, cause = e)
        } catch (e: JsAbortedError) {
            throw SourceException(message = "JS 初始化已中止", kind = SourceException.Kind.TIMEOUT, cause = e)
        } catch (e: Throwable) {
            throw SourceException(message = e.message ?: "JS 初始化失败", kind = SourceException.Kind.JS, cause = e)
        } finally {
            deadlineNanos = 0L
            Context.exit()
        }
    }

    suspend fun url(action: String, ctxJson: String): JsRequest = bounded {
        val literal = JSONObject.quote(action)
        val script = """
            (function () {
              var f = __FP_SOURCE && __FP_SOURCE.urls && __FP_SOURCE.urls[$literal];
              if (typeof f !== 'function') return null;
              var r = f(JSON.parse(__fp_ctx));
              if (r == null) return null;
              if (typeof r === 'string') return JSON.stringify({url: r});
              return JSON.stringify(r);
            })()
        """.trimIndent()
        val value = call(script, ctxJson) ?: return@bounded JsRequest("", null, null, emptyMap())
        val json = JSONObject(value)
        JsRequest(
            url = json.optString("url", ""),
            method = json.optString("method", "GET").uppercase(),
            body = if (json.has("body")) json.opt("body")?.toString() else null,
            headers = headerMap(json.optJSONObject("headers")),
        )
    }

    suspend fun rankMeta(ctxJson: String): String? = bounded {
        call(
            """
            (function () {
              var f = __FP_SOURCE && __FP_SOURCE.rankMeta;
              if (typeof f !== 'function') return null;
              return JSON.stringify(f(JSON.parse(__fp_ctx)) || null);
            })()
            """.trimIndent(),
            ctxJson,
        )
    }

    suspend fun headers(ctxJson: String): Map<String, String> = bounded {
        val value = call(
            """
            (function () {
              var f = __FP_SOURCE && __FP_SOURCE.headers;
              if (typeof f !== 'function') return '{}';
              return JSON.stringify(f(JSON.parse(__fp_ctx)) || {});
            })()
            """.trimIndent(),
            ctxJson,
        )
        if (value.isNullOrBlank()) emptyMap() else headerMap(runCatching { JSONObject(value) }.getOrNull())
    }

    suspend fun parse(function: String, text: String, ctxJson: String): String? = bounded {
        val literal = JSONObject.quote(function)
        val script = """
            (function () {
              var f = __FP_SOURCE && __FP_SOURCE[$literal];
              if (typeof f !== 'function') return null;
              var result = f(__fp_text, JSON.parse(__fp_ctx));
              return JSON.stringify(result == null ? null : result);
            })()
        """.trimIndent()
        call(script, ctxJson, text)
    }

    /**
     * Rhino's instruction observer cannot interrupt native built-ins such as a
     * pathological RegExp. A hard wall-clock wrapper keeps callers responsive
     * and poisons this runtime; LocalJsSource recreates it on the next call.
     */
    private suspend fun <T> bounded(block: () -> T): T = withContext(Dispatchers.IO) {
        val future = try {
            executor.submit(Callable { block() })
        } catch (_: RuntimeException) {
            throw SourceException(message = "JS 执行器已关闭", kind = SourceException.Kind.JS)
        }
        try {
            future.get(hardCallTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            abandon()
            throw SourceException(message = "JS 执行超时", kind = SourceException.Kind.TIMEOUT)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is SourceException) throw cause
            throw SourceException(
                message = cause?.message ?: "JS 执行失败",
                kind = SourceException.Kind.JS,
                cause = cause ?: e,
            )
        } catch (e: InterruptedException) {
            future.cancel(true)
            throw CancellationException("JS 调用已取消").also { it.initCause(e) }
        }
    }

    private class Bounded<T>(val value: T)

    private fun abandon() {
        closed = true
        deadlineNanos = 0L
        runCatching { executor.shutdownNow() }
    }

    private fun call(script: String, ctxJson: String, text: String? = null): String? {
        val cx = factory.enterContext()
        deadlineNanos = System.nanoTime() + CALL_TIMEOUT_NANOS
        try {
            ScriptableObject.putProperty(scope, "__fp_ctx", ctxJson)
            if (text != null) ScriptableObject.putProperty(scope, "__fp_text", text)
            val result = cx.evaluateString(scope, script, "fp-call.js", 1, null)
            if (result == null || result === Undefined.instance) return null
            val value = Context.toString(result)
            return if (value == "null" || value == "undefined") null else value
        } catch (e: RhinoException) {
            throw SourceException(message = e.details() ?: e.message ?: "JS 执行失败", kind = SourceException.Kind.JS, cause = e)
        } catch (e: StackOverflowError) {
            throw SourceException(message = "JS 执行栈溢出", kind = SourceException.Kind.JS, cause = e)
        } finally {
            deadlineNanos = 0L
            Context.exit()
        }
    }

    private fun evalChecked(script: String): String? {
        deadlineNanos = System.nanoTime() + INIT_TIMEOUT_NANOS
        try {
            val cx = Context.getCurrentContext() ?: factory.enterContext()
            val result = cx.evaluateString(scope, script, "fp-meta.js", 1, null)
            if (result == null || result === Undefined.instance) return null
            return Context.toString(result).takeIf { it != "null" && it != "undefined" }
        } finally {
            deadlineNanos = 0L
        }
    }

    private fun stripDangerousGlobals() {
        val banned = listOf(
            "Packages", "java", "javax", "org", "com", "edu", "net", "getClass",
            "load", "loadClass", "quit", "exit", "spawn", "sync", "readFile", "writeFile",
            "readLine", "importPackage", "importClass", "JavaAdapter", "JavaImporter",
        )
        for (name in banned) {
            if (ScriptableObject.hasProperty(scope, name)) {
                ScriptableObject.deleteProperty(scope, name)
            }
        }
    }

    override fun close() {
        closed = true
        executor.shutdownNow()
        runCatching { executor.awaitTermination(200, TimeUnit.MILLISECONDS) }
    }

    private fun headerMap(json: JSONObject?): Map<String, String> {
        if (json == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = json.opt(key)
            if (value != null && value != JSONObject.NULL && value.toString().isNotEmpty()) {
                out[key] = value.toString()
            }
        }
        return out
    }


    companion object {
        private const val MAX_SCRIPT_CHARS = 2 * 1024 * 1024
        private const val CALL_TIMEOUT_NANOS = 3_000_000_000L
        internal const val CALL_HARD_TIMEOUT_MS = 4_000L
        private const val INIT_HARD_TIMEOUT_MS = 6_000L
        private const val INIT_TIMEOUT_NANOS = 4_000_000_000L
        private val LEGACY_GLOBAL = Regex("""\b__FP_SOURCE\b""")
        private val V2_GLOBAL = Regex("""\b__FP_SOURCE_V2\b""")
    }
}

private object JsAbortedError : Error("JS aborted")

data class JsRequest(
    val url: String,
    val method: String?,
    val body: String?,
    val headers: Map<String, String>,
)

class JsMeta(
    val api: Int,
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val upstream: String,
    val directMedia: Boolean,
    val capabilities: Set<String>,
    val brandJson: JSONObject?,
    val uiJson: JSONObject?,
    val authJson: JSONObject?,
) {
    companion object {
        fun from(json: JSONObject): JsMeta {
            val capabilities = LinkedHashSet<String>()
            json.optJSONArray("capabilities")?.let { array ->
                for (i in 0 until array.length()) {
                    array.optString(i).takeIf { it.isNotEmpty() }?.let(capabilities::add)
                }
            }
            // Old JS manifests (including the bundled Jiguang source) omit the token.
            // The URL factory and parser must both exist before exposing the action.
            val available = Cap.normalize(capabilities).toMutableSet()
            if (json.optBoolean("has_hero")) available.add(Cap.HERO) else available.remove(Cap.HERO)
            return JsMeta(
                api = json.optInt("api", 0),
                id = json.optString("id"),
                name = json.optString("name"),
                version = json.optString("version"),
                description = json.optString("description"),
                upstream = json.optString("upstream").trimEnd('/'),
                directMedia = json.optBoolean("direct_media", false),
                capabilities = available,
                brandJson = json.optJSONObject("brand"),
                uiJson = json.optJSONObject("ui"),
                authJson = json.optJSONObject("auth"),
            )
        }
    }
}