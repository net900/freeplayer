package cn.freeplayer.mini.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HongguoEmojiTest {
    @Test
    fun segmentsResolveCanonicalAndAliasShortcodes() {
        val map = mapOf("[吃瓜群众]" to "https://x/guache", "[吃瓜]" to "https://x/guache", "[微笑]" to "https://x/weixiao")
        val segs = HongguoEmoji.segments("前排[吃瓜]围观[微笑]!", map)
        assertEquals("前排", segs[0].text)
        assertNull(segs[0].url)
        assertEquals("[吃瓜]", segs[1].text)
        assertEquals("https://x/guache", segs[1].url)
        assertEquals("围观", segs[2].text)
        assertEquals("https://x/weixiao", segs[3].url)
        assertEquals("!", segs[4].text)
    }

    @Test
    fun commentParsesImagesAndAcceptsImageOnlyComments() {
        val json = org.json.JSONObject("""{"id":"c1","text":"","user_name":"u","images":[{"url":"https://x/a.heic","thumb_url":"https://x/a-thumb.heic","width":410,"height":410}]}""")
        val comment = cn.freeplayer.mini.core.model.Comment.from(json)
        assertEquals("c1", comment.id)
        assertEquals(1, comment.images.size)
        assertEquals("https://x/a.heic", comment.images[0].url)
        assertEquals("https://x/a-thumb.heic", comment.images[0].thumbUrl)
        assertEquals(410, comment.images[0].width)
        assertEquals("https://x/a.heic", comment.copy(liked = true).images[0].url)
    }

    @Test
    fun unknownAndOverlongTokensStayPlainText() {
        val map = mapOf("[微笑]" to "https://x/weixiao")
        val unknown = HongguoEmoji.segments("a[不存在]b", map)
        assertEquals(1, unknown.size)
        assertEquals("a[不存在]b", unknown[0].text)
        assertNull(unknown[0].url)
        val overlong = HongguoEmoji.segments("[1234567890123][微笑]", map)
        assertTrue(overlong.any { it.url == "https://x/weixiao" })
        assertTrue(overlong.any { it.text.contains("[1234567890123]") })
    }
}
