package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.ItemPage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JiguangJsTest {

    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader?.getResource(name)) { "missing $name" }.readText()

    @Test
    fun metaAndUrlContract() = runBlocking {
        val js = JsRuntime(resource("sources_jiguang.js"), "test")
        try {
            assertEquals("jiguang", js.meta.id)
            assertEquals("极光影视", js.meta.name)
            assertTrue(js.meta.capabilities.contains("feed"))
            assertTrue(js.meta.capabilities.contains("play"))
            val ctx = JSONObject().put("channel", "home").put("page", 1).put("limit", 12).toString()
            val request = js.url("feed", ctx)
            assertTrue(request.url.contains("/anonymous/v1/home/all/list"))
            val headers = js.headers(JSONObject().put("url", "https://hellociqryx6e.com" + request.url).toString())
            assertEquals(40, headers["sign"].orEmpty().length)
            assertTrue(headers["User-Agent"].orEmpty().isNotEmpty())
        } finally {
            js.close()
        }
    }

    @Test
    fun parsePlayKeepsLoginRequirement() = runBlocking {
        val js = JsRuntime(resource("sources_jiguang.js"), "test")
        try {
            val ctx = JSONObject().put("item_id", "148717").put("nid", "1337353").toString()
            val raw = js.parse("parsePlay", resource("fixtures/jiguang_play.json"), ctx)
            assertNotNull(raw)
            val streams = JSONObject(raw!!).optJSONArray("streams")
            assertNotNull(streams)
            val extra = streams!!.optJSONObject(0)!!.optJSONObject("extra")
            assertNotNull(extra)
            assertTrue(extra!!.has("need_login"))
        } finally {
            js.close()
        }
    }

    @Test
    fun signatureMatchesReferenceHasher() = runBlocking {
        // The script implements MD5/SHA-1 by hand; ES engines must produce the
        // exact same bits (Math.sin is used for MD5 constants).
        val script = "Date.now = function () { return 1700000000000; };\n" + resource("sources_jiguang.js")
        val js = JsRuntime(script, "signature")
        try {
            val headers = js.headers(
                JSONObject().put(
                    "url",
                    "https://hellociqryx6e.com/api/mw-movie/anonymous/v1/home/all/list?clientType=1&pageNum=1",
                ).toString()
            )
            assertEquals("1700000000000", headers["t"])
            assertEquals("feffbe0a2ab73a08badbe1d0497c279a7746e297", headers["sign"])
        } finally {
            js.close()
        }
    }

    @Test
    fun parsesListDetailAndPlay() = runBlocking {
        val js = JsRuntime(resource("sources_jiguang.js"), "test")
        try {
            val listCtx = JSONObject().put("channel", "home").put("page", 1).put("limit", 12).toString()
            val listRaw = js.parse("parseList", resource("fixtures/jiguang_feed.json"), listCtx)
            assertNotNull(listRaw)
            val page = ItemPage.from(JSONObject(listRaw!!))
            assertTrue(page.items.size >= 10)
            assertTrue(page.items.first().title.isNotEmpty())
            assertTrue(page.items.first().id.isNotEmpty())

            val detailCtx = JSONObject().put("id", page.items.first().id).toString()
            val detailRaw = js.parse("parseDetail", resource("fixtures/jiguang_detail.json"), detailCtx)
            assertNotNull(detailRaw)
            val detail = JSONObject(detailRaw!!)
            assertNotNull(detail.optJSONObject("item"))
            val lines = detail.optJSONArray("lines")
            assertNotNull(lines)
            assertTrue(lines!!.length() > 0)
            val episodes = lines.optJSONObject(0)!!.optJSONArray("episodes")!!
            assertTrue(episodes.length() > 0)
            assertTrue(episodes.optJSONObject(0)!!.optString("nid").isNotEmpty())

            val playCtx = JSONObject().put("item_id", page.items.first().id)
                .put("nid", episodes.optJSONObject(0)!!.optString("nid")).toString()
            val playRaw = js.parse("parsePlay", resource("fixtures/jiguang_play.json"), playCtx)
            assertNotNull(playRaw)
            val play = JSONObject(playRaw!!)
            val streams = play.optJSONArray("streams")
            assertNotNull(streams)
            assertTrue(streams!!.length() > 0)
            assertTrue(streams.optJSONObject(0)!!.optString("url").startsWith("http"))
        } finally {
            js.close()
        }
    }
}
