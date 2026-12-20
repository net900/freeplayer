package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.storage.SourceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceInstallRoutingTest {

    private fun recommendation(
        id: String,
        kind: String,
        packageUrl: String = "",
        url: String = "",
    ) = RecommendedSource(
        id = id,
        kind = kind,
        name = "红果短剧",
        url = url,
        packageUrl = packageUrl,
        packageSha256 = "",
        packageVersion = "",
        summary = "",
        description = "",
    )

    @Test
    fun liveCatalogV2EntryRoutesToBuiltInRecord() {
        // Mirrors https://freeplayer.8a5.cn/api/sources?featured=1 (src_59ee9a9f2b6b).
        val source = recommendation("src_59ee9a9f2b6b", "local-js", SourceStore.HONGGUO_V2_URL)
        assertTrue(isHongguoV2Recommendation(source))
        assertEquals("hongguo-v2", builtinRecommendedId(source))
    }

    @Test
    fun v2UrlWithQueryStillRoutes() {
        val source = recommendation("custom", "local-js", SourceStore.HONGGUO_V2_URL + "?v=2")
        assertTrue(isHongguoV2Recommendation(source))
        assertEquals("hongguo-v2", builtinRecommendedId(source))
    }

    @Test
    fun jiguangStaysOnItsOwnBuiltIn() {
        val source = recommendation("src_555", "local-js", SourceStore.JIGUANG_URL)
        assertFalse(isHongguoV2Recommendation(source))
        assertEquals("jiguang", builtinRecommendedId(source))
    }

    @Test
    fun officialCatalogEntryUsesFullLocalGateway() {
        val source = recommendation("src_hongguo", "online", url = "http://free-hg.8a5.cn")
        assertEquals("hongguo", builtinRecommendedId(source))
    }

    @Test
    fun unrelatedSourceHasNoBuiltInMapping() {
        val source = recommendation("src_other", "local-js", "https://example.com/source.js")
        assertFalse(isHongguoV2Recommendation(source))
        assertNull(builtinRecommendedId(source))
    }

    @Test
    fun v2ScriptTextIsDetectedWithoutExecutingIt() {
        assertTrue(isHongguoV2Script("var __FP_SOURCE_V2 = (function () { var SOURCE_ID = 'hongguo-v2'; })();"))
        assertFalse(isHongguoV2Script("var __FP_SOURCE = { id: 'jiguang', api: 1 };"))
    }

    @Test
    fun legacyLoaderRejectsV2WithActionableMessage() {
        val error = assertThrows(SourceException::class.java) {
            JsRuntime("var __FP_SOURCE_V2 = { manifest: { id: 'hongguo-v2' } };", "v2-test")
        }
        assertTrue(error.message.orEmpty().contains("V2"))
        assertTrue(error.message.orEmpty().contains("内置红果"))
    }
}