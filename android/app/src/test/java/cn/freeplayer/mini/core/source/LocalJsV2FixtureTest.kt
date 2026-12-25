package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.EpisodePage
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class LocalJsV2FixtureTest {
    @Test
    fun canonicalCatalogCasesThroughSourceAdapter() {
        val dir = System.getenv("FP_SOURCE_V2_FIXTURE_DIR")
        assumeTrue("Set FP_SOURCE_V2_FIXTURE_DIR to the shared protocol-v2 directory", !dir.isNullOrBlank())
        runBlocking {
            val script = File(dir, "hongguo-catalog.js").readText()
            val cases = JSONObject(File(dir, "catalog-fixtures.json").readText()).getJSONArray("cases").objects()
            assertTrue("The fixture must cover all three catalog operations", cases.map { it.getString("operation") }.toSet()
                .containsAll(setOf("search", "detail", "episodes")))
            for (case in cases) verify(script, case)
        }
    }

    @Test
    fun canonicalDirectPlayCasesThroughSourceAdapter() {
        val dir = System.getenv("FP_SOURCE_V2_FIXTURE_DIR")
        assumeTrue("Set FP_SOURCE_V2_FIXTURE_DIR to the shared protocol-v2 directory", !dir.isNullOrBlank())
        runBlocking {
            val script = File(dir, "direct-play.js").readText()
            val cases = JSONObject(File(dir, "direct-fixtures.json").readText()).getJSONArray("cases").objects()
            assertTrue(cases.size >= 3 && cases.all { it.getString("operation") == "play" })
            for (case in cases) verify(script, case, direct = true)
        }
    }

    private suspend fun verify(script: String, case: JSONObject, direct: Boolean = false) {
        val name = case.getString("name")
        val exchanges = ArrayDeque(case.getJSONArray("exchanges").objects())
        val transport = LocalJsV2Transport { request, _, _ ->
            val exchange = checkNotNull(exchanges.removeFirstOrNull()) { "$name: unexpected request ${request.url}" }
            val expected = exchange.getJSONObject("request")
            assertEquals(name, expected.getString("method"), request.method)
            assertEquals(name, expected.getString("url"), request.url.toString())
            assertEquals(name, expected.opt("body"), request.body)
            val response = exchange.getJSONObject("response")
            LocalJsV2Response(response.getInt("status"), response.getString("body"))
        }
        val sourceId = if (direct) "direct-v2-pilot" else "hongguo-v2-pilot"
        val host = if (direct) "direct-fixture.invalid" else "hongguo-fixture.invalid"
        val record = SourceRecord(sourceId, "V2 fixture", SourceKind.LOCAL_JS, credentialJson = "{\"token\":\"forbidden\"}")
        val adapter = createLocalJsAdapter(
            record, LocalJsV2Plugin(script, setOf("https://$host"), transport), OkHttpClient(),
            loadLegacy = { error("$name: an opted-in V2 record must not load legacy JS") },
            onRecordChanged = { error("$name: the fixture source must not persist metadata or credentials") },
        )
        adapter.init().getOrThrow()
        assertEquals(name, "2", adapter.manifest?.protocol)
        assertEquals(name, if (direct) setOf("play") else setOf("search", "detail", "episodes"), adapter.capabilities)
        assertEquals(name, "", adapter.record.credentialJson)
        val args = case.getJSONObject("args")
        val operation = case.getString("operation")
        val expected = case.getJSONObject("expected")
        val outcome = runCatching {
            when (operation) {
                "search" -> adapter.search(args.getString("q"), args.getString("cursor"), args.getInt("limit"))
                "detail" -> adapter.detail(args.getString("item_id"))
                "episodes" -> adapter.episodes(args.getString("item_id"), args.getString("cursor"))
                "play" -> adapter.play(PlayRequest(
                    itemId = args.getString("item_id"), episodeId = args.getString("episode_id"),
                    quality = args.getString("quality"), maxHeight = args.getInt("max_height"),
                    prewarm = args.getBoolean("prewarm"), skipWarm = args.getBoolean("skip_warm"),
                    preview = args.getBoolean("preview"),
                ))
                else -> error("Unexpected fixture operation $operation")
            }
        }
        when (expected.getString("type")) {
            "error" -> {
                val error = outcome.exceptionOrNull() as? SourceException ?: error("$name: expected a SourceException: $outcome")
                assertEquals(name, expected.getString("code"), error.protocolCode)
                assertEquals(name, expected.getString("message"), error.message)
            }
            "result" -> verifyResult(name, expected.getJSONObject("data"), outcome.getOrThrow())
            else -> error("$name: unexpected expected-result type")
        }
        assertTrue("$name: unconsumed HTTP exchanges", exchanges.isEmpty())
    }

    private fun verifyResult(name: String, expected: JSONObject, actual: Any) {
        when (actual) {
            is MediaPlan -> {
                assertEquals(name, expected.getString("source"), actual.directPlayback?.sourceId)
                assertEquals(name, expected.getString("item_id"), actual.itemId)
                assertEquals(name, expected.getString("episode_id"), actual.episodeId)
                assertEquals(name, expected.getLong("expires_at") * 1000L, actual.expiryEpochMs())
                assertEquals(name, "none", actual.decryption.location)
                assertEquals(name, "none", actual.decryption.algorithm)
                assertEquals(name, false, actual.decryption.required)
                val expectedStream = expected.getJSONArray("streams").getJSONObject(0)
                val stream = actual.streams.single()
                assertEquals(name, expectedStream.getString("id"), stream.id)
                assertEquals(name, expectedStream.getString("url"), stream.url)
                assertEquals(name, expectedStream.getString("codec"), stream.codec)
                assertEquals(name, expectedStream.getString("container"), stream.container)
                assertEquals(name, expectedStream.getString("mime_type"), stream.mimeType)
                assertEquals(name, expectedStream.getString("quality"), stream.label)
                assertEquals(name, expectedStream.getInt("width"), stream.width)
                assertEquals(name, expectedStream.getInt("height"), stream.height)
            }
            is Item -> verifyItem(name, expected, actual)
            is ItemPage -> {
                val items = expected.getJSONArray("items").objects()
                assertEquals(name, items.size, actual.items.size)
                items.zip(actual.items).forEach { (want, got) -> verifyItem(name, want, got) }
                assertEquals(name, expected.optString("next_cursor"), actual.next)
                assertEquals(name, expected.getBoolean("has_more"), actual.hasMore)
            }
            is EpisodePage -> {
                val episodes = expected.getJSONArray("items").objects()
                assertEquals(name, episodes.size, actual.episodes.size)
                episodes.zip(actual.episodes).forEach { (want, got) ->
                    assertEquals(name, want.getString("id"), got.id)
                    assertEquals(name, want.getInt("index"), got.index)
                    assertEquals(name, want.getString("title"), got.title)
                    assertEquals(name, want.getInt("duration_sec"), got.durationSec)
                }
                assertEquals(name, expected.optString("next_cursor"), actual.next)
                assertEquals(name, expected.getBoolean("has_more"), actual.hasMore)
            }
            else -> error("$name: unexpected Android DTO")
        }
    }

    private fun verifyItem(name: String, expected: JSONObject, actual: Item) {
        assertEquals(name, expected.getString("id"), actual.id)
        assertEquals(name, expected.getString("title"), actual.title)
        assertEquals(name, expected.getString("type"), actual.type)
        assertEquals(name, expected.getString("description"), actual.description)
        assertEquals(name, expected.getString("cover"), actual.cover)
        assertEquals(name, expected.getInt("episode_count"), actual.episodeCount)
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
}
