package cn.freeplayer.mini.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceForbiddenTest {
    @Test
    fun recognizesIpBoundForbiddenBodiesOnly() {
        assertTrue(OkHttpMediaDataSource.isIpBoundForbidden("the source ip is forbidden".toByteArray()))
        assertTrue(OkHttpMediaDataSource.isIpBoundForbidden("The Source IP is forbidden\n".toByteArray()))
        assertFalse(OkHttpMediaDataSource.isIpBoundForbidden("Forbidden".toByteArray()))
        assertFalse(OkHttpMediaDataSource.isIpBoundForbidden(ByteArray(0)))
    }

    @Test
    fun detectsIpBoundUrlsAndHlsContainers() {
        assertTrue(isIpBoundMediaUrl("https://cdn.test/a.m3u8?whip=202.104.23.125&sign=x"))
        assertFalse(isIpBoundMediaUrl("https://cdn.test/a.m3u8?auth_key=1-2-0-3"))
        assertFalse(isIpBoundMediaUrl("https://cdn.test/a.m3u8?whip="))
        fun stream(url: String, mime: String) = cn.freeplayer.mini.core.model.Stream(
            id = "1", quality = "720P", height = 720, width = 1280, bandwidth = 0,
            codec = "", container = "", url = url, mimeType = mime, extra = null,
        )
        assertTrue(stream("https://cdn.test/index.m3u8?x=1", "").isHlsContainer())
        assertFalse(stream("https://cdn.test/index.mp4", "video/mp4").isHlsContainer())
    }
}
