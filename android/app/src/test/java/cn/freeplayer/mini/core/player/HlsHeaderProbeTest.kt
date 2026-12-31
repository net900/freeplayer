package cn.freeplayer.mini.core.player

import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.source.LocalJsV2Plugin
import cn.freeplayer.mini.core.source.LocalJsV2Response
import cn.freeplayer.mini.core.source.LocalJsV2Source
import cn.freeplayer.mini.core.source.LocalJsV2Transport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HlsHeaderProbeTest {
    @Test
    fun manifestPolicyMediaHeadersReachPlayPlan() = runBlocking {
        val js = """
            var __FP_SOURCE_V2 = {
              manifest:{id:'thisav2-v2',name:'ThisAv2',protocol:'2',
                capabilities:['play'],
                policy:{origins:['https://thisav2.com'],media_domains:['surrit.com'],
                  headers:['user-agent','accept','accept-language','referer','origin','content-type','accept-encoding'],
                  media_headers:{'Referer':'https://thisav2.com/','Origin':'https://thisav2.com','User-Agent':'Browser/1.0'}}},
              start:function(op,args){
                return {type:'http',request:{method:'GET',url:'https://thisav2.com/cn/x',headers:{'User-Agent':'Browser/1.0'}},state:{}};
              },
              resume:function(state,response){
                return {type:'result',data:{
                  source:'thisav2-v2',item_id:'item',episode_id:'ep',expires_at:4102444800,
                  decryption:{location:'none',scheme:'none',required:false},
                  streams:[{id:'hls-720',protocol:'hls',container:'hls',codec:'h264',
                    mime_type:'application/vnd.apple.mpegurl',url:'https://c.surrit.com/x/720p/video.m3u8',
                    quality:'720p',width:1280.0,height:720,
                    decryption:{location:'none',scheme:'none',required:false}}]
                }};
              }
            };
        """.trimIndent()
        val record = SourceRecord(id = "thisav2-v2", name = "ThisAv2", kind = SourceKind.LOCAL_JS)
        val plugin = LocalJsV2Plugin(
            loadScript = { js },
            allowedOrigins = emptySet(),
            transport = LocalJsV2Transport { _, _, _ -> LocalJsV2Response(200, "{}") },
        )
        val adapter = LocalJsV2Source(record, plugin).also { it.init().getOrThrow() }
        val plan = adapter.play(PlayRequest("item", "ep"))
        assertEquals("https://thisav2.com/", plan.mediaHeaders["Referer"])
        assertEquals("https://thisav2.com", plan.mediaHeaders["Origin"])
        assertEquals("Browser/1.0", plan.mediaHeaders["User-Agent"])
        assertFalse(plan.mediaHeaders.isEmpty())
    }

    @Test
    fun previewPolicySendsHeadersOnlyToDeclaredMediaDomains() {
        MediaRequestPolicy.configure(
            mapOf(
                "Referer" to "https://thisav2.com/",
                "Origin" to "https://thisav2.com",
                "User-Agent" to "Browser/1.0",
            ),
            listOf("surrit.com", "thisav2.com"),
        )
        try {
            val headers = MediaRequestPolicy.headersFor("https://d.surrit.com/clip/preview.mp4")
            assertEquals("https://thisav2.com/", headers["Referer"])
            assertEquals("https://thisav2.com", headers["Origin"])
            assertTrue(MediaRequestPolicy.headersFor("https://example.com/a.mp4").isEmpty())
        } finally {
            MediaRequestPolicy.clear()
        }
    }
}
