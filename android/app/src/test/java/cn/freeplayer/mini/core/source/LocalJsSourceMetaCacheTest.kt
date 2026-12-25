package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class LocalJsSourceMetaCacheTest {
    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader?.getResource(name)) { "missing $name" }.readText()

    private fun share(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun cachedMetaSkipsCompilationUntilFirstOperation() = runBlocking {
        val script = resource("sources_jiguang.js")
        val sha = share(script)
        val base = SourceRecord(id = "jiguang", name = "极光", kind = SourceKind.LOCAL_JS, packageSha256 = sha)
        val probe = LocalJsSource(base, script, OkHttpClient()) {}
        val cache = try { probe.metaCacheJson(sha) } finally { probe.close() }
        assertNotNull(cache)
        assertTrue(cache!!.contains("\"v1_cache\":1"))
        val record = base.copy(manifestJson = cache)
        val decoded = LocalJsSource.decodeMetaCache(record)
        assertNotNull(decoded)
        assertEquals("jiguang", decoded!!.id)

        // Construction succeeds with an intentionally invalid script: the
        // cached metadata is used until an operation actually needs Rhino.
        val lazySource = LocalJsSource(record, "this is not valid javascript !!!", OkHttpClient()) {}
        try {
            assertEquals("jiguang", lazySource.manifest?.id)
            assertEquals("极光影视", lazySource.manifest?.name)
            val failure = runCatching { lazySource.feed("home", "", 12, false) }
            assertTrue(failure.isFailure)
            assertTrue(failure.exceptionOrNull() is SourceException)
        } finally {
            lazySource.close()
        }
    }

    @Test
    fun cacheRequiresMatchingScriptShaAndValidMeta() {
        val script = resource("sources_jiguang.js")
        val sha = share(script)
        val base = SourceRecord(id = "jiguang", name = "极光", kind = SourceKind.LOCAL_JS, packageSha256 = sha)
        val probe = LocalJsSource(base, script, OkHttpClient()) {}
        val cache = try { probe.metaCacheJson(sha) } finally { probe.close() }
        assertNotNull(cache)
        val json = cache ?: error("missing cache")
        assertNull(LocalJsSource.decodeMetaCache(base.copy(manifestJson = json, packageSha256 = "other")))
        assertNull(LocalJsSource.decodeMetaCache(base.copy(manifestJson = "{bad")))
        assertNull(LocalJsSource.decodeMetaCache(base))
    }
}
