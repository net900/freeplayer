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
    fun firstRunWithoutExplicitChoiceNeverInventsASource() {
        val records = listOf(hongguo, jiguang)
        assertNull(startupSource("", chosen = false, records))
        assertNull(startupSource("hongguo", chosen = false, records))
        assertNull(startupSource("jiguang", chosen = false, records))
        assertEquals("hongguo", startupSource("hongguo", chosen = true, records))
        assertEquals("jiguang", startupSource("jiguang", chosen = true, records))
    }

    @Test
    fun explicitChoiceRestoresItsInstalledSource() {
        val sourceA = SourceRecord("src_a", "A", SourceKind.LOCAL_JS)
        val sourceB = SourceRecord("src_b", "B", SourceKind.LOCAL_JS)
        val records = listOf(sourceA, sourceB)
        assertEquals("src_a", startupSource("src_a", true, records))
        assertEquals("src_b", startupSource("src_b", true, records))
        assertEquals("src_a", startupSource("missing", true, records))
    }

    @Test
    fun removedAndMissingSelectionsFallBackWithoutInstallingAnything() {
        val removed = hongguo.copy(enabled = false)
        assertEquals("jiguang", startupSource("hongguo", chosen = true, listOf(removed, jiguang)))
        assertNull(startupSource("hongguo", chosen = true, listOf(removed)))
        assertNull(startupSource("jiguang", chosen = true, listOf(hongguo.copy(enabled = false))))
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
        assertNull(ownedSourceScript(dir, external.absolutePath))
        assertNull(ownedSourceScript(dir, nested.absolutePath))
        assertNull(ownedSourceScript(dir, "import.js"))
        assertNull(ownedSourceScript(File(dir, "missing"), appScript.absolutePath))
        assertEquals(appScript.canonicalFile, ownedSourceScript(dir, appScript.absolutePath))
    }
}
