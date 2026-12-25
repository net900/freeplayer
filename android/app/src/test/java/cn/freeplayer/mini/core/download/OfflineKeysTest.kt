package cn.freeplayer.mini.core.download

import cn.freeplayer.mini.core.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineKeysTest {

    private fun stream(height: Int, id: String = "s$height", codec: String = "avc") = Stream(
        id = id,
        quality = "${height}P",
        height = height,
        width = height * 16 / 9,
        bandwidth = 0,
        codec = codec,
        container = "mp4",
        url = "https://example.com/$height.m3u8",
        mimeType = "application/x-mpegURL",
        extra = null,
    )

    @Test
    fun tagAndExplicitKeysMatch() {
        val s = stream(720)
        assertEquals(
            OfflineKeys.key("hongguo", "item", "ep", s),
            OfflineKeys.key("hongguo|item|ep", s),
        )
    }

    @Test
    fun qualityIsPartOfTheKey() {
        assertNotEquals(
            OfflineKeys.key("s", "i", "e", stream(720)),
            OfflineKeys.key("s", "i", "e", stream(1080)),
        )
    }

    @Test
    fun sameHeightDifferentCodecDoesNotCollide() {
        val avc = stream(1080, id = "a", codec = "avc1.640028")
        val hevc = stream(1080, id = "h", codec = "hevc")
        assertNotEquals(OfflineKeys.key("s", "i", "e", avc), OfflineKeys.key("s", "i", "e", hevc))
        // Legacy H.264 downloads keep their existing key after upgrading.
        assertEquals("s|i|e|1080P", OfflineKeys.key("s", "i", "e", avc))
    }

    @Test
    fun metadataRoundTripsAndFallsBackToEpisodeNumber() {
        val meta = OfflineMeta(
            id = "s|i|e|720P",
            sourceId = "s",
            itemId = "i",
            episodeId = "e",
            episodeIndex = 3,
            seriesTitle = "剧名",
            episodeTitle = "",
            cover = "https://example.com/c.jpg",
            quality = "720P",
            createdAt = 123L,
        )
        val decoded = OfflineMeta.fromJson(meta.toJson())!!
        assertEquals(meta, decoded)
        assertEquals("第 3 集", decoded.episodeLabel)
    }

    @Test
    fun requestFallbackHasReadableTitle() {
        val meta = OfflineMeta.fromRequest("id", "https://cdn.example.com/show/ep01.mp4?token=x")
        assertEquals("ep01.mp4", meta.seriesTitle)
        assertTrue(meta.episodeLabel.isNotEmpty())
    }
}