package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendedCatalogFilterTest {
    @Test fun nameAndTagMatchesAreNotAdult() {
        assertFalse(catalogMarksAdult(JSONObject().put("name", "ThisAv").put("kind", "local-js")))
        assertFalse(catalogMarksAdult(JSONObject().put("id", "onlyav").put("name", "OnlyAV")))
        assertFalse(catalogMarksAdult(JSONObject().put("name", "Catalog").put("rating", "nsfw")))
        assertFalse(catalogMarksAdult(JSONObject().put("name", "Catalog").put("tags", "adult")))
        val named = RecommendedSource("x", "local-js", "ThisAV", "", "https://example.com/thisav.js", "", "", "", "")
        assertFalse(named.adult)
        assertEquals(listOf(named), listOf(named).visibleRecommendations(hiddenAdvancedMode = false))
    }

    @Test fun keepsHongguoAndJiguangWithoutAdultMark() {
        assertFalse(catalogMarksAdult(JSONObject().put("name", "红果短剧").put("package_url", "https://example.com/hongguo-v2.js")))
        assertFalse(catalogMarksAdult(JSONObject().put("name", "极光影视").put("package_url", "https://example.com/jiguang.js")))
    }

    @Test fun onlyBooleanTrueMarksAdult() {
        assertTrue(catalogMarksAdult(JSONObject().put("name", "Catalog").put("adult", true)))
        assertFalse(catalogMarksAdult(JSONObject().put("name", "Catalog")))
        assertFalse(catalogMarksAdult(JSONObject().put("name", "Catalog").put("adult", false)))
        assertFalse(catalogMarksAdult(JSONObject().put("name", "Catalog").put("adult", "true")))
        val adult = RecommendedSource("a", "local-js", "Marked", "", "https://example.com/a.js", "", "", "", "", adult = true)
        val plain = RecommendedSource("b", "local-js", "Plain", "", "https://example.com/b.js", "", "", "", "")
        assertEquals(listOf(plain), listOf(adult, plain).visibleRecommendations(false))
        assertEquals(listOf(adult, plain), listOf(adult, plain).visibleRecommendations(true))
    }

    @Test fun manifestAndCacheHonorAdultTrueOnly() {
        assertTrue(SourceManifest.from(JSONObject().put("id", "x").put("name", "X").put("adult", true)).adult)
        assertFalse(SourceManifest.from(JSONObject().put("id", "x").put("name", "X")).adult)
        assertTrue(manifestJsonMarksAdult("""{"adult":true}"""))
        assertTrue(manifestJsonMarksAdult("""{"v1_cache":1,"meta":{"id":"x","adult":true}}"""))
        assertTrue(manifestJsonMarksAdult("""{"v2_cache":1,"manifest":{"id":"x","adult":true}}"""))
        assertFalse(manifestJsonMarksAdult("""{"v1_cache":1,"meta":{"id":"x"}}"""))
        val hidden = SourceRecord("adult", "Adult", SourceKind.LOCAL_JS, manifestJson = """{"adult":true}""")
        val shown = SourceRecord("plain", "Plain", SourceKind.LOCAL_JS, manifestJson = """{"id":"plain"}""")
        assertTrue(hidden.isAdultSource())
        assertFalse(hidden.isVisibleWhen(false))
        assertTrue(hidden.isVisibleWhen(true))
        assertTrue(shown.isVisibleWhen(false))
        assertEquals("plain", startupSource("adult", chosen = true, records = listOf(hidden, shown), hiddenAdvancedMode = false))
        assertEquals("adult", startupSource("adult", chosen = true, records = listOf(hidden, shown), hiddenAdvancedMode = true))
        assertEquals(null, startupSource("", chosen = false, records = listOf(shown), hiddenAdvancedMode = false))
    }

    @Test fun versionTapsHintThenEnable() {
        val taps = HiddenModeTaps()
        assertEquals(HiddenModeTaps.Event.None, taps.tap(1_000, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.Hint, taps.tap(1_100, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.None, taps.tap(1_200, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.None, taps.tap(1_300, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.Enabled, taps.tap(1_400, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.None, taps.tap(1_500, alreadyEnabled = true))
    }

    @Test fun versionTapTrailReportsRemainingAndDecaysAfterWindow() {
        val taps = HiddenModeTaps(windowMs = 1_000)
        assertEquals(HiddenModeTaps.TARGET_TAPS, taps.remaining)
        assertFalse(taps.active)
        assertEquals(HiddenModeTaps.Event.None, taps.tap(1_000, alreadyEnabled = false))
        assertTrue(taps.active)
        assertEquals(4, taps.remaining)
        assertEquals(HiddenModeTaps.Event.Hint, taps.tap(1_050, alreadyEnabled = false))
        assertEquals(3, taps.remaining)
        assertFalse(taps.expire(2_050))
        assertTrue(taps.active)
        assertTrue(taps.expire(2_051))
        assertFalse(taps.active)
        assertEquals(HiddenModeTaps.TARGET_TAPS, taps.remaining)
        assertEquals(HiddenModeTaps.Event.None, taps.tap(3_000, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.Hint, taps.tap(3_100, alreadyEnabled = false))
    }

    @Test fun versionTapsNeedContinuousSequenceAndIgnoreRepeatsAfterEnable() {
        val taps = HiddenModeTaps(windowMs = 2_500)
        taps.tap(0, alreadyEnabled = false)
        taps.tap(100, alreadyEnabled = false)
        taps.tap(200, alreadyEnabled = false)
        taps.reset()
        assertEquals(HiddenModeTaps.Event.None, taps.tap(300, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.Hint, taps.tap(400, alreadyEnabled = false))
        taps.expire(3_000)
        assertEquals(HiddenModeTaps.Event.None, taps.tap(3_100, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.Hint, taps.tap(3_200, alreadyEnabled = false))
        taps.tap(3_300, alreadyEnabled = false)
        taps.tap(3_400, alreadyEnabled = false)
        assertEquals(HiddenModeTaps.Event.Enabled, taps.tap(3_500, alreadyEnabled = false))
        assertEquals(HiddenModeTaps.Event.None, taps.tap(3_600, alreadyEnabled = false))
        assertEquals(1, taps.taps)
    }
}
