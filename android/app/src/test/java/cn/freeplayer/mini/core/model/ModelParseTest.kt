package cn.freeplayer.mini.core.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelParseTest {

    @Test
    fun commentRepliesAndAlbumSeasonsParse() {
        val comment = Comment.from(
            JSONObject(
                """{"id":"c1","text":"hi","reply_count":2,
                   "replies":[{"id":"r1","text":"a"},{"id":"r2","text":"b"}]}"""
            ),
        )
        assertEquals(2, comment.replies.size)
        assertEquals("r2", comment.replies[1].id)

        val seasons = ItemPage.from(
            JSONObject("""{"seasons":[{"id":"s1","title":"第一季"},{"id":"s2","title":"第二季"}]}"""),
        )
        assertEquals(2, seasons.items.size)
        assertEquals("s2", seasons.items[1].id)
    }

    @Test
    fun itemPageAndEpisodeParse() {
        val page = ItemPage.from(
            JSONObject(
                """{"items":[{"id":"1","title":"A","cover":"c","extra":{"episode_cnt":10,"vid":"v1"},"episode_count":0}],
                   "next":"2","total":99}"""
            )
        )
        assertEquals(1, page.items.size)
        assertTrue(page.hasMore)
        assertEquals(10, page.items[0].episodeCount)
        assertEquals("v1", page.items[0].extraString("vid"))
        val episodes = EpisodePage.from(
            JSONObject("""{"episodes":[{"id":"e1","index":1,"title":"第1集"}],"next":"n"}""")
        )
        assertEquals("e1", episodes.episodes[0].id)
        assertTrue(episodes.hasMore)
    }

    @Test
    fun itemHandoffKeepsFeedVidForDetailFallback() {
        val item = Item.from(
            JSONObject(
                """{"id":"rec-1","title":"红果短剧","cover":"c","description":"d",
                   "episode_count":80,"tags":["短剧"],
                   "extra":{"vid":"ep-1","episode_cnt":80}}"""
            )
        )
        val restored = Item.from(JSONObject(item.toJson().toString()))
        assertEquals(item.id, restored.id)
        assertEquals("ep-1", restored.extraString("vid"))
        assertEquals(80, restored.episodeCount)
        assertEquals(listOf("短剧"), restored.tags)
    }

    @Test
    fun mediaPlanExpiryHandlesEpochAndIso() {
        val future = MediaPlan.from(
            JSONObject("""{"expires_at":"4102444800","streams":[]}""")
        )
        assertFalse(future.isExpired())
        assertEquals(4_102_444_800_000L, future.expiryEpochMs())

        val past = MediaPlan.from(
            JSONObject("""{"expires_at":"2000-01-01T00:00:00Z","streams":[]}""")
        )
        assertTrue(past.isExpired())
        assertTrue(past.expiryEpochMs() > 0)
    }

    @Test
    fun mediaPlanParsesSkipSegments() {
        val plan = MediaPlan.from(
            JSONObject(
                """{"item_id":"i","episode_id":"e","streams":[],
                   "skips":[
                     {"type":"opening","start":0,"end":90000},
                     {"type":"middle","start":600000,"end":660000},
                     {"type":"ending","start":2600000}
                   ]}"""
            )
        )
        assertEquals(3, plan.skipSegments.size)
        val opening = plan.skipSegments[0]
        assertTrue(opening.isOpening)
        assertTrue(opening.contains(30_000))
        assertEquals(90_000, opening.endMs)
        val ending = plan.skipSegments[2]
        assertTrue(ending.isEnding)
        assertTrue(ending.isToEnd)
        assertTrue(ending.contains(2_700_000))
    }

    @Test
    fun introOutroObjectAliasesAreAccepted() {
        val plan = MediaPlan.from(
            JSONObject(
                """{"streams":[],"intro":{"start":0,"end":30000},
                   "outro":{"start":5900000,"end":6000000}}"""
            )
        )
        assertEquals(2, plan.skipSegments.size)
        assertTrue(plan.skipSegments[0].isOpening)
        assertTrue(plan.skipSegments[1].isEnding)
    }

    @Test
    fun mediaPlanPicksHighestWithinBudget() {
        val plan = MediaPlan.from(
            JSONObject(
                """{"item_id":"i","episode_id":"e","streams":[
                   {"id":"a","quality":"480P","height":480,"url":"u480"},
                   {"id":"b","quality":"720P","height":720,"url":"u720"},
                   {"id":"c","quality":"1080P","height":1080,"url":"u1080"}],
                   "decryption":{"required":true,"algorithm":"cenc-aes-ctr","location":"server"},
                   "duration_ms":120000}"""
            )
        )
        assertEquals("u720", plan.pickStream(720)?.url)
        assertEquals("u1080", plan.pickStream(0)?.url)
        assertTrue(plan.decryption.required)
        assertEquals(120000, plan.durationMs)
    }

    @Test
    fun statsAndLoginStatusParse() {
        val stats = ItemStats.from(
            JSONObject("""{"episode_cnt":12,"episode_index":3,"like_count":1200,"multi_season":true,"liked":true}""")
        )
        assertNotNull(stats)
        assertEquals(12, stats!!.episodeCount)
        assertTrue(stats.multiSeason)
        assertTrue(stats.liked)
        val login = LoginStatus.from(
            JSONObject("""{"status":"confirmed","logged_in":true,"user":{"user_name":"小明","avatar":"a"}}""")
        )
        assertTrue(login.confirmed)
        assertEquals("小明", login.user?.userName)
        assertFalse(LoginStatus.from(JSONObject("""{"status":"waiting"}""")).confirmed)
    }

    @Test
    fun manifestCapabilitiesAndRoutes() {
        val manifest = SourceManifest.from(
            JSONObject(
                """{"id":"x","name":"X","capabilities":["feed","play","danmaku"],
                    "endpoints":{"feed":"/v1/{source_id}/feed"},
                    "auth":{"required":true,"methods":["qrcode"]}}"""
            )
        )
        assertTrue(manifest.supports("feed"))
        assertFalse(manifest.supports("rank"))
        assertEquals("/v1/{source_id}/feed", manifest.endpoints["feed"])
        assertTrue(manifest.auth?.required == true)
        assertEquals(listOf("qrcode"), manifest.auth?.methods)
    }
}