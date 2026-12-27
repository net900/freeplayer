package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.storage.SourceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun liveCatalogV2EntryIsRecognizedByPackageUrl() {
        val source = recommendation("src_59ee9a9f2b6b", "local-js", SourceStore.HONGGUO_V2_URL)
        assertTrue(isHongguoV2Recommendation(source))
    }

    @Test
    fun v2UrlWithQueryStillRoutes() {
        val source = recommendation("custom", "local-js", SourceStore.HONGGUO_V2_URL + "?v=2")
        assertTrue(isHongguoV2Recommendation(source))
    }

    @Test
    fun unrelatedSourceIsNotV2() {
        val source = recommendation("src_other", "local-js", "https://example.com/source.js")
        assertFalse(isHongguoV2Recommendation(source))
    }

    @Test
    fun v2ScriptTextIsDetectedWithoutExecutingIt() {
        assertTrue(isHongguoV2Script("var __FP_SOURCE_V2 = (function () { var SOURCE_ID = 'hongguo-v2'; })();"))
        assertFalse(isHongguoV2Script("var __FP_SOURCE = { id: 'jiguang', api: 1 };"))
    }

    @Test
    fun recommendationMatchesInstalledSourcesByIdentityAndPrefersActiveRecord() {
        val hongguo = recommendation("src_59ee9a9f2b6b", "local-js", SourceStore.HONGGUO_V2_URL)
        val installed = SourceRecord(
            "hongguo-v2", "红果短剧", SourceKind.LOCAL_JS,
            packageUrl = SourceStore.HONGGUO_V2_URL,
            packageSha256 = "a".repeat(64),
            packageVersion = "1.0.2",
        )
        assertTrue(hongguo.matchesInstalled(installed))
        val inactive = installed.copy(id = "hongguo-v2_old")
        val active = installed.copy(id = "hongguo-v2_new")
        assertEquals(active, hongguo.installedRecord(listOf(inactive, active), active.id))
        assertEquals(inactive, hongguo.installedRecord(listOf(inactive), "not-installed"))

        val gateway = RecommendedSource(
            "gw1", "online", "Gateway", "https://example.com/", "", "", "", "", "",
        )
        val gwRecord = SourceRecord("gw1", "Gateway", SourceKind.PROTOCOL, baseUrl = "https://example.com")
        assertTrue(gateway.matchesInstalled(gwRecord))
        assertTrue(recommendation("other", "local-js", "https://example.com/jiguang.js")
            .matchesInstalled(SourceRecord("jiguang_1", "极光", SourceKind.LOCAL_JS, packageUrl = "https://example.com/jiguang.js")))
        assertFalse(gateway.matchesInstalled(SourceRecord("x", "Other", SourceKind.PROTOCOL, baseUrl = "https://other.example")))
    }

    @Test
    fun newerBuildComparesPinnedShaThenVersion() {
        val rec = RecommendedSource("src", "local-js", "A", "", "https://example.com/a.js", "b".repeat(64), "2.0", "", "")
        val old = SourceRecord("a", "A", SourceKind.LOCAL_JS, packageSha256 = "a".repeat(64), packageVersion = "1.0")
        assertTrue(rec.hasNewerBuildThan(old))
        assertFalse(rec.hasNewerBuildThan(old.copy(packageSha256 = "b".repeat(64))))
        val noSha = rec.copy(packageSha256 = "").copy(packageVersion = "2.0")
        assertTrue(noSha.hasNewerBuildThan(old.copy(packageSha256 = "")))
        assertFalse(noSha.hasNewerBuildThan(old.copy(packageSha256 = "", packageVersion = "2.0")))
        assertFalse(rec.copy(kind = "online").hasNewerBuildThan(old))
    }

    @Test
    fun hongguoRequiredCapabilitiesDoNotRequireUiPage() {
        assertTrue(Cap.UI_PAGE in LocalJsV2Source.V2_CAPABILITIES)
        assertFalse(Cap.UI_PAGE in LocalJsV2Source.HONGGUO_V2_REQUIRED_CAPABILITIES)
        assertTrue(LocalJsV2Source.HONGGUO_V2_REQUIRED_CAPABILITIES.containsAll(
            listOf(Cap.FEED, Cap.PLAY, Cap.DOWNLOAD, Cap.EMOJIS, Cap.REPORT),
        ))
    }

    @Test
    fun legacyLoaderRejectsV2WithActionableMessage() {
        val error = assertThrows(SourceException::class.java) {
            JsRuntime("var __FP_SOURCE_V2 = { manifest: { id: 'hongguo-v2' } };", "v2-test")
        }
        assertTrue(error.message.orEmpty().contains("V2"))
    }
}
