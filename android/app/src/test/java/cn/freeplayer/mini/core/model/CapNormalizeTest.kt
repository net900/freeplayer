package cn.freeplayer.mini.core.model

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapNormalizeTest {
    @Test
    fun gatewayPluralAndExtensionAliasesBecomeCanonicalTokens() {
        val caps = Cap.normalize(
            listOf("feed", "likes", "favorites", "subscribe", "comments", "danmaku", "ui", "subtitles", "auth"),
        )
        assertTrue(caps.contains(Cap.LIKE))
        assertTrue(caps.contains(Cap.FAVORITE))
        assertTrue(caps.contains(Cap.FOLLOW))
        assertTrue(caps.contains(Cap.COMMENTS))
        assertTrue(caps.contains(Cap.DANMAKU))
        assertTrue(caps.contains(Cap.UI_MANIFEST))
        assertTrue(caps.contains(Cap.SUBTITLE))
        assertTrue(caps.contains(Cap.AUTH))
        assertFalse(caps.contains("likes"))
    }

    @Test
    fun manifestParsingNormalizesBeforeUiGating() {
        val manifest = SourceManifest.from(
            JSONObject(
                """{"id":"hongguo","name":"红果","capabilities":
                   ["feed","play","likes","favorites","subscribe","comments","danmaku","auth"]}""",
            ),
        )
        assertTrue(manifest.supports(Cap.LIKE))
        assertTrue(manifest.supports(Cap.FAVORITE))
        assertTrue(manifest.supports(Cap.FOLLOW))
        assertTrue(manifest.supports(Cap.COMMENTS))
        assertTrue(manifest.supports(Cap.DANMAKU))
        assertTrue(manifest.supports(Cap.AUTH))
    }
}
