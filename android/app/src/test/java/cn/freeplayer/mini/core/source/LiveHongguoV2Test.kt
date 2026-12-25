@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.source

import androidx.media3.datasource.DataSpec
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.player.DirectMedia
import cn.freeplayer.mini.core.player.directMediaHttpClient

import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.storage.SourceStore
import okhttp3.Request
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Manual live check for the bundled V2 script and host policy:
 * set FP_LIVE_V2=1 and run this single test against the real upstream.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveHongguoV2Test {

    @Test
    fun feedEpisodesAndPlayThroughBundledScript() = runBlocking {
        assumeTrue("Set FP_LIVE_V2=1 to run the live Hongguo V2 check", System.getenv("FP_LIVE_V2") == "1")
        val http = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(35, TimeUnit.SECONDS)
            .callTimeout(50, TimeUnit.SECONDS)
            .build()
        val script = http.newCall(Request.Builder().url(SourceStore.HONGGUO_V2_URL).build()).execute().use { response ->
            assertTrue("fetch gateway script HTTP ${response.code}", response.isSuccessful)
            response.body?.string().orEmpty()
        }
        assertTrue("gateway script is not Hongguo V2", script.contains("__FP_SOURCE_V2") && script.contains("hongguo-v2"))
        val realTransport = OkHttpLocalJsV2Transport(http)
        val transport = LocalJsV2Transport { request, timeoutNanos, maxBytes ->
            val started = System.nanoTime()
            val response = try {
                realTransport.execute(request, timeoutNanos, maxBytes)
            } finally {
                println("LIVE ${request.url.encodedPath} ms=${(System.nanoTime() - started) / 1_000_000}")
            }
            println(
                "LIVE http ${request.method} ${request.url.encodedPath} -> " +
                    "${response.status} body=${response.body.length} budget=$maxBytes",
            )
            response
        }
        val plugin = LocalJsV2Plugin(
            loadScript = { script },
            allowedOrigins = setOf(
                "https://log5-applog-lq.fqnovel.com",
                "https://api5-normal-lq.fqnovel.com",
                "https://api5-normal-lf.fqnovel.com",
                "https://api5-normal-hl.fqnovel.com",
                "https://api3-normal-lq.fqnovel.com",
                "https://reading.snssdk.com",
                "https://api5-normal-sinfonlinea.fqnovel.com",
                "https://api5-normal-sinfonlineb.fqnovel.com",
                "https://api5-normal-sinfonlinec.fqnovel.com",
            ),
            allowedHeaders = setOf(
                "user-agent", "cookie", "accept", "accept-encoding", "x-helios", "x-medusa",
                "content-type", "content-encoding", "log-encode-type", "sdk-version",
                "passport-sdk-version", "x-vc-bdturing-sdk-version", "x-ss-dp", "x-ss-stub",
                "x-xs-from-web", "x-ss-req-ticket", "comment-source", "server-channel",
                "x-gorgon", "x-argus", "x-ladon", "x-khronos",
            ),
            mediaDomains = setOf("qznovelvod.com"),
            requestDomains = setOf(
                "snssdk.com", "fqnovel.com", "bytedance.com", "bytevcloudapi.com", "toutiaoapi.com",
            ),
            transport = transport,
        )
        val record = SourceRecord("hongguo-v2", "红果 V2", SourceKind.LOCAL_JS)
        val adapter = LocalJsV2Source(record, plugin)
        try {
            adapter.init().getOrThrow()
            assertTrue("feed capability", adapter.capabilities.contains("feed"))
            val t0 = System.currentTimeMillis()
            val page = adapter.feed("", "", 12, true)
            println("LIVE feed items=${page.items.size} hasNext=${page.next.isNotEmpty()} ms=${System.currentTimeMillis() - t0}")
            assertTrue("feed returned no items", page.items.isNotEmpty())
            val item = page.items.first()
            val detailStart = System.currentTimeMillis()
            val detail = adapter.detail(item.id)
            println(
                "LIVE detail title=${detail.title.isNotBlank()} coverSame=${detail.cover == item.cover} " +
                    "tags=${detail.tags.size} ms=${System.currentTimeMillis() - detailStart}",
            )
            val relatedStart = System.currentTimeMillis()
            val related = adapter.relatedWorks(detail)
            if (related != null) {
                println(
                    "LIVE related novel=${related.novel != null} adaptations=${related.adaptations.size} " +
                        "kinds=${related.adaptations.joinToString(",") { it.kind }} " +
                        "comics=${related.comics.size} recommends=${related.recommends.size} " +
                        "ms=${System.currentTimeMillis() - relatedStart}",
                )
            }
            val episodeStart = System.currentTimeMillis()
            val episodes = adapter.episodes(item.id, "")
            println("LIVE episodes=${episodes.episodes.size} ms=${System.currentTimeMillis() - episodeStart}")
            assertTrue("episodes returned none", episodes.episodes.isNotEmpty())
            val previewStart = System.currentTimeMillis()
            val plan = adapter.play(
                PlayRequest(
                    itemId = item.id,
                    episodeId = episodes.episodes.first().id,
                    maxHeight = 1080,
                    preview = true,
                ),
            )
            println(
                "LIVE preview ms=${System.currentTimeMillis() - previewStart} streams=" + plan.streams.joinToString(",") {
                    "${it.codec}:${it.quality}:${it.height}p"
                } + " dec=" + plan.decryption.algorithm,
            )
            assertTrue("play returned no streams", plan.streams.isNotEmpty())
            val first = runCatching { firstRange(plan, "preview") }
            val t1 = System.currentTimeMillis()
            val full = adapter.play(
                PlayRequest(
                    itemId = item.id,
                    episodeId = episodes.episodes.first().id,
                    maxHeight = 1080,
                    preview = false,
                ),
            )
            println(
                "LIVE full streams=" + full.streams.joinToString(",") {
                    "${it.codec}:${it.id}/${it.quality}:${it.height}p"
                } + " dec=" + full.decryption.algorithm + " ms=${System.currentTimeMillis() - t1}",
            )
            assertTrue("full play returned no decodable streams", full.streams.isNotEmpty())
            firstRange(full, "full")
            first.getOrThrow()
            if (page.next.isNotEmpty()) {
                val moreStart = System.currentTimeMillis()
                val more = adapter.feed("", page.next, 12, false)
                println("LIVE more items=${more.items.size} ms=${System.currentTimeMillis() - moreStart}")
            }
            for (tab in adapter.uiManifest.homeTabs.filter { it.channel.isNotEmpty() && it.channel != "follow" }) {
                val start = System.currentTimeMillis()
                val channel = adapter.feed(tab.channel, "", 12, true)
                println("LIVE ${tab.channel} items=${channel.items.size} ms=${System.currentTimeMillis() - start}")
                assertTrue("Empty channel ${tab.channel}", channel.items.isNotEmpty())
            }
            Unit
        } finally {
            adapter.close()
            http.dispatcher.executorService.shutdown()
        }
    }

    // Exercise the production data source (including CENC) only. Never log the media URL or key material.
    private fun firstRange(plan: MediaPlan, stage: String) {
        val stream = plan.streams.firstOrNull { it.codec.contains("hevc", true) } ?: plan.streams.first()
        val client = directMediaHttpClient()
        val source = DirectMedia(plan, stream, "live|$stage", client, System::currentTimeMillis).dataSource()
        val start = System.nanoTime()
        val buffer = ByteArray(64 * 1024)
        var count = 0
        try {
            source.open(DataSpec.Builder().setUri(stream.url).setLength(buffer.size.toLong()).build())
            while (count < buffer.size) {
                val read = source.read(buffer, count, buffer.size - count)
                if (read <= 0) break
                count += read
            }
            assertTrue("Incomplete MP4 prefix", count == buffer.size && String(buffer, 4, 4, Charsets.US_ASCII) == "ftyp")
        } finally {
            println("LIVE $stage ${stream.codec} ${stream.height}p bytes=$count ms=${(System.nanoTime() - start) / 1_000_000}")
            source.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
