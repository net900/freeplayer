@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CDN edges misbehave around Range in several ways. The logical clear MP4
 * view must still open and read byte-for-byte identically.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CencMediaDataSourceTest {
    private val encrypted = resource("enc.mp4")
    private val plain = resource("plain.mp4")
    private val key = resource("key.hex").toString(Charsets.UTF_8).trim()
    private val uri = "https://cdn-fixture.invalid/media/enc.mp4"

    private enum class Mode { HONOR_RANGE, IGNORE_RANGE, UNKNOWN_TOTAL, CHUNKED_FULL, CAPPED_RANGE }

    private fun openUnder(mode: Mode, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): Pair<ByteArray, Long> {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            when (mode) {
                Mode.HONOR_RANGE -> {
                    val range = request.header("Range")
                    if (range == null) reply(request, 200, encrypted, headerLength = true)
                    else {
                        val (start, end) = parseRange(range)
                        val last = minOf(end, encrypted.size - 1L).toInt()
                        reply(
                            request, 206, encrypted.copyOfRange(start.toInt(), last + 1),
                            contentRange = "bytes $start-$last/${encrypted.size}", headerLength = true,
                        )
                    }
                }
                Mode.IGNORE_RANGE -> reply(request, 200, encrypted, headerLength = true)
                Mode.CAPPED_RANGE -> {
                    val range = request.header("Range")
                    if (range == null) {
                        reply(request, 200, encrypted, headerLength = true)
                    } else {
                        val (start, requestedEnd) = parseRange(range)
                        val last = minOf(requestedEnd, start + 63, encrypted.size - 1L).toInt()
                        reply(
                            request, 206, encrypted.copyOfRange(start.toInt(), last + 1),
                            contentRange = "bytes $start-$last/${encrypted.size}", headerLength = true,
                        )
                    }
                }
                Mode.UNKNOWN_TOTAL -> {
                    if (request.method == "HEAD") {
                        reply(request, 200, ByteArray(0), headerLength = true)
                    } else {
                        val range = request.header("Range")
                        if (range == null || range.startsWith("bytes=0-4294967295")) {
                            reply(request, 200, encrypted, headerLength = true)
                        } else {
                            val (start, end) = parseRange(range)
                            val last = minOf(end, encrypted.size - 1L).toInt()
                            reply(
                                request, 206, encrypted.copyOfRange(start.toInt(), last + 1),
                                contentRange = "bytes $start-$last/*",
                            )
                        }
                    }
                }
                Mode.CHUNKED_FULL -> {
                    if (request.method == "HEAD") reply(request, 200, ByteArray(0))
                    else reply(request, 200, encrypted)
                }
            }
        }.build()
        val source = CencMediaDataSource(uri, NOW + 60_000, client, { NOW }, key)
        try {
            val spec = DataSpec.Builder().setUri(uri).setPosition(position)
                .apply { if (length != C.LENGTH_UNSET.toLong()) setLength(length) }
                .build()
            val announced = source.open(spec)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(37)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray() to announced
        } finally {
            source.close()
        }
    }

    @Test fun honoredRangeReadsTheClearFixture() {
        val (bytes, announced) = openUnder(Mode.HONOR_RANGE)
        assertArrayEquals(plain, bytes)
        org.junit.Assert.assertEquals(plain.size.toLong(), announced)
    }

    @Test fun ignoredRangeFallsBackToSlicingTheFullBody() {
        val (bytes, announced) = openUnder(Mode.IGNORE_RANGE)
        assertArrayEquals(plain, bytes)
        org.junit.Assert.assertEquals(plain.size.toLong(), announced)
    }

    @Test fun unknownTotalIsRecoveredWithAProbe() {
        val (bytes, announced) = openUnder(Mode.UNKNOWN_TOTAL)
        assertArrayEquals(plain, bytes)
        org.junit.Assert.assertEquals(plain.size.toLong(), announced)
    }

    @Test fun chunkedFullBodyStillYieldsTheClearFixture() {
        val (bytes, announced) = openUnder(Mode.CHUNKED_FULL)
        assertArrayEquals(plain, bytes)
        org.junit.Assert.assertEquals(plain.size.toLong(), announced)
    }

    @Test fun cappedRangeResponsesAreFetchedInPieces() {
        val (bytes, announced) = openUnder(Mode.CAPPED_RANGE)
        assertArrayEquals(plain, bytes)
        org.junit.Assert.assertEquals(plain.size.toLong(), announced)
    }

    @Test fun midFileRangeWorksWhenTheOriginIgnoresRange() {
        val (all, _) = openUnder(Mode.IGNORE_RANGE, position = 17, length = 40)
        assertArrayEquals(plain.copyOfRange(17, 57), all)
        val (capped, _) = openUnder(Mode.CAPPED_RANGE, position = 17, length = 40)
        assertArrayEquals(plain.copyOfRange(17, 57), capped)
    }

    private fun parseRange(value: String): Pair<Long, Long> {
        val m = Regex("bytes=([0-9]+)-([0-9]*)").matchEntire(value) ?: error("bad range")
        val start = m.groupValues[1].toLong()
        val end = m.groupValues[2].toLongOrNull() ?: Long.MAX_VALUE
        return start to end
    }

    private fun reply(
        request: Request, status: Int, bytes: ByteArray,
        contentRange: String? = null, headerLength: Boolean = false,
    ): Response {
        val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message("fake")
            .header("Content-Type", "video/mp4")
            .body(bytes.toResponseBody("video/mp4".toMediaType()))
        if (contentRange != null) builder.header("Content-Range", contentRange)
        if (headerLength) builder.header("Content-Length", bytes.size.toString())
        return builder.build()
    }

    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("cenc/$name")) { "missing $name" }.readBytes()

    private companion object {
        const val NOW = 4_000_000_000_000L
    }
}
