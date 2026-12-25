package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.storage.SourceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BundledV2ScriptTest {

    @Test
    fun hongguoScriptIsDownloadedFromTheGatewayNotPackaged() {
        assertNull(
            "APK must not bundle Hongguo JavaScript; it is served from the deployed gateway URL",
            javaClass.classLoader?.getResource("sources_hongguo_v2.js"),
        )
        assertEquals(
            "https://freeplayer.8a5.cn/sources/hongguo-v2.js",
            SourceStore.HONGGUO_V2_URL,
        )
    }
}