package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GatewayAbiTest {

    @Test
    fun arm64UsesLinker64() {
        val target = gatewayTarget("arm64-v8a", hasLinker64 = true, hasLinker = false)
        assertEquals("android-arm64", target?.platform)
        assertEquals("/system/bin/linker64", target?.linker)
    }

    @Test
    fun armv7Uses32BitLinker() {
        val target = gatewayTarget("armeabi-v7a", hasLinker64 = false, hasLinker = true)
        assertEquals("android-armeabi-v7a", target?.platform)
        assertEquals("/system/bin/linker", target?.linker)
    }

    @get:Rule val temp = TemporaryFolder()

    private val hongguo = SourceRecord(id = "hongguo", name = "Hongguo", kind = SourceKind.GATEWAY)
    private val jiguang = SourceRecord(id = "jiguang", name = "Jiguang", kind = SourceKind.LOCAL_JS)

    @Test
    fun startupNeverTreatsCleanOrLegacyImplicitHongguoAsConsent() {
        val records = listOf(hongguo, jiguang)
        assertNull(startupSource("", chosen = false, records))
        assertNull(startupSource("hongguo", chosen = false, records))
        assertEquals("jiguang", startupSource("jiguang", chosen = false, records))
        assertEquals("hongguo", startupSource("hongguo", chosen = true, records))
    }

    @Test
    fun restorePickerOnlyForImplicitV2AndKeepExplicitChoices() {
        val v2 = SourceRecord("hongguo-v2", "V2", SourceKind.LOCAL_JS, builtin = true)
        val records = listOf(hongguo, v2, jiguang)
        assertNull(startupSource("", false, records))
        assertNull(startupSource(v2.id, false, records))
        assertEquals(v2.id, startupSource(v2.id, true, records))
        assertEquals(jiguang.id, startupSource(jiguang.id, true, records))
        assertEquals(v2.id, startupSource(v2.id, false, listOf(v2, jiguang)))
        assertEquals(v2.id, startupSource(hongguo.id, true, listOf(v2, jiguang)))
    }

    @Test
    fun removedAndMissingSelectionsFallBackWithoutInstallingTheCore() {
        val removed = hongguo.copy(enabled = false)
        assertEquals("jiguang", startupSource("hongguo", chosen = true, listOf(removed, jiguang)))
        assertNull(startupSource("hongguo", chosen = true, listOf(removed)))
        assertNull(startupSource("jiguang", chosen = true, listOf(hongguo)))
    }

    @Test
    fun cleanupOnlyRecognizesKnownGatewayArtifacts() {
        for (name in listOf("current.json", "running.json", "gateway.addr.tmp", "gateway.log.1",
            "gateway-0123456789ab", "gateway-0123456789ab.part")) {
            assertTrue(name, GatewayManager.isGatewayCacheArtifact(name))
        }
        for (name in listOf("account.json", "gateway-library.db", "../current.json", "gateway-0123.part")) {
            assertFalse(name, GatewayManager.isGatewayCacheArtifact(name))
        }
    }

    @Test
    fun importedScriptCleanupCannotFollowAnExternalOrNestedPath() {
        val dir = temp.newFolder("sources").canonicalFile
        val appScript = File(dir, "import.js").apply { writeText("app-owned") }
        val external = temp.newFile("external.js")
        val nested = File(dir, "nested/other.js")
        assertEquals(appScript, ownedSourceScript(dir, appScript.path))
        assertNull(ownedSourceScript(dir, external.path))
        assertNull(ownedSourceScript(dir, nested.path))
        assertNull(ownedSourceScript(dir, File(dir, "../external.js").path))
        assertNull(ownedSourceScript(dir, File(dir, "library.db").path))
    }

    @Test
    fun unsupportedAbiOrMissingLinkerHasNoTarget() {
        assertNull(gatewayTarget("x86_64", hasLinker64 = true, hasLinker = true))
        assertNull(gatewayTarget("arm64-v8a", hasLinker64 = false, hasLinker = true))
        assertNull(gatewayTarget("armeabi-v7a", hasLinker64 = false, hasLinker = false))
    }
}