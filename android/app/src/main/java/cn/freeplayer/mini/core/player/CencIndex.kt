@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A range-friendly ISO CENC (`cenc-aes-ctr`) index, ported from the Rust
 * `fp-cenc` crate. Media3's extractor cannot decrypt the upstream files
 * themselves: Hongguo ships `tenc`/`senc` without a `pssh`, so the host serves
 * a logical clear MP4 view instead of handing encrypted samples to MediaCodec.
 */
internal class CencIndex private constructor(
    val size: Long,
    private val samples: List<CencSample>,
    private val rewrites: List<CencRewrite>,
    private val key: ByteArray,
) {
    data class CencSample(val offset: Long, val size: Long, val iv: ByteArray)
    data class CencRewrite(val offset: Long, val value: String)

    /** Widens a logical range so it contains whole samples; AES-CTR starts per sample. */
    fun spanFor(start: Long, end: Long): LongRange {
        var lo = start
        var hi = end
        for (sample in samples) {
            if (sample.offset + sample.size <= start || sample.offset > end) continue
            if (sample.offset < lo) lo = sample.offset
            if (sample.offset + sample.size - 1 > hi) hi = sample.offset + sample.size - 1
        }
        if (lo < 0) lo = 0
        if (size > 0 && hi >= size) hi = size - 1
        return lo..hi
    }

    /** Decrypts every sample fully contained in [buf], which starts at absolute [start]. */
    fun decryptWindow(buf: ByteArray, start: Long) {
        val end = start + buf.size
        for (sample in samples) {
            if (sample.offset < start || sample.offset + sample.size > end) continue
            val off = (sample.offset - start).toInt()
            val len = sample.size.toInt()
            val chunk = buf.copyOfRange(off, off + len)
            decryptStream(sample.iv, chunk)
            chunk.copyInto(buf, off)
        }
    }

    /** Rewrites protection box types in a `moov` window. */
    fun applyRewrites(buf: ByteArray, start: Long) {
        val end = start + buf.size
        for (rewrite in rewrites) {
            val rewriteEnd = rewrite.offset + rewrite.value.length
            if (rewrite.offset < start || rewriteEnd > end) continue
            val off = (rewrite.offset - start).toInt()
            for (i in rewrite.value.indices) buf[off + i] = rewrite.value[i].code.toByte()
        }
    }

    private fun decryptStream(iv: ByteArray, data: ByteArray) {
        val counter = ByteArray(16)
        iv.copyInto(counter, 0, 0, minOf(iv.size, 16))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter))
        val out = cipher.doFinal(data)
        out.copyInto(data)
    }

    companion object {
        private const val MOOV_WINDOW = 4 * 1024 * 1024L

        fun parse(window: ByteArray, base: Long, fileSize: Long, keyHex: String): CencIndex {
            val key = hex(keyHex)
            if (key.size != 16) throw CencError("CENC key must be 16 bytes")
            val moovAt = findMoov(window) ?: throw CencError("moov not found")
            val boxes = ArrayList<BoxSpan>()
            parseBoxes(window, moovAt, window.size, 0, boxes)
            val moov = boxes.firstOrNull { it.type == "moov" && it.depth == 0 }
                ?: throw CencError("moov header is incomplete")
            val samples = ArrayList<CencSample>()
            val rewrites = ArrayList<CencRewrite>()
            val protection = setOf("encv", "enca", "sinf", "senc", "tenc")
            for (trak in boxes.filter { it.type == "trak" && it.depth == 1 }) {
                val encrypted = boxes.any {
                    it.type in protection && it.start > trak.start && it.end <= trak.end
                }
                if (!encrypted) continue // A clear track stays untouched.
                samples += trackSamples(window, boxes, trak)
                for (entry in boxes.filter {
                    (it.type == "encv" || it.type == "enca") && it.start > trak.start && it.end <= trak.end
                }) {
                    originalFormat(window, entry)?.let { format ->
                        rewrites += CencRewrite(base + entry.start + 4, format)
                    }
                }
                for (name in listOf("sinf", "senc", "saiz", "saio")) {
                    for (box in boxes.filter { it.type == name && it.start > trak.start && it.end <= trak.end }) {
                        rewrites += CencRewrite(base + box.start + 4, "free")
                    }
                }
            }
            if (moov.end > window.size) throw CencError("moov is truncated")
            return CencIndex(fileSize, samples, rewrites, key)
        }

        private fun findMoov(data: ByteArray): Int? {
            val boxes = ArrayList<BoxSpan>()
            parseBoxes(data, 0, data.size, 0, boxes)
            boxes.firstOrNull { it.type == "moov" && it.depth == 0 }?.let { return it.start }
            var i = 0
            while (i + 8 <= data.size) {
                if (String(data, i + 4, 4, Charsets.ISO_8859_1) != "moov") { i++; continue }
                var length = be32(data, i).toLong()
                if (length == 1L) {
                    if (i + 16 > data.size) { i++; continue }
                    length = be64(data, i + 8)
                }
                if (length >= 8 && i + length <= data.size) return i
                i++
            }
            return null
        }

        private fun parseBoxes(data: ByteArray, start: Int, end: Int, depth: Int, out: MutableList<BoxSpan>) {
            var i = start
            while (i + 8 <= end) {
                var size = be32(data, i).toLong()
                val type = String(data, i + 4, 4, Charsets.ISO_8859_1)
                var header = 8
                if (size == 1L) {
                    if (i + 16 > data.size) return
                    size = be64(data, i + 8)
                    header = 16
                }
                if (size == 0L) size = (end - i).toLong()
                if (size < header || i + size > data.size || i + size > end) return
                out += BoxSpan(type, i, i + header, (i + size).toInt(), depth)
                if (type in CONTAINERS) {
                    val skip = when (type) {
                        "stsd" -> 8
                        "encv" -> 78
                        "enca" -> 28
                        else -> 0
                    }
                    parseBoxes(data, i + header + skip, (i + size).toInt(), depth + 1, out)
                }
                i = (i + size).toInt()
            }
        }

        private fun trackSamples(data: ByteArray, boxes: List<BoxSpan>, trak: BoxSpan): List<CencSample> {
            val stsz = child(boxes, trak, "stsz") ?: return emptyList()
            val stsc = child(boxes, trak, "stsc") ?: return emptyList()
            val stco = child(boxes, trak, "stco")
            val co64 = child(boxes, trak, "co64")
            if (stco == null && co64 == null) return emptyList()

            val uniform = be32(data, stsz.payload + 4)
            val count = be32(data, stsz.payload + 8)
            val sizes = LongArray(count) { i ->
                if (uniform != 0) uniform.toLong()
                else be32(data, stsz.payload + 12 + i * 4).toLong()
            }
            val chunks = if (stco != null) {
                val n = be32(data, stco.payload + 4)
                LongArray(n) { i -> be32(data, stco.payload + 8 + i * 4).toLong() }
            } else {
                val n = be32(data, co64!!.payload + 4)
                LongArray(n) { i -> be64(data, co64.payload + 8 + i * 8) }
            }
            val nEntries = be32(data, stsc.payload + 4)
            val entries = ArrayList<Pair<Int, Int>>()
            for (i in 0 until nEntries) {
                val at = stsc.payload + 8 + i * 12
                entries += be32(data, at) to be32(data, at + 4)
            }
            val out = ArrayList<CencSample>(count)
            var si = 0
            for ((ci, chunkOffset) in chunks.withIndex()) {
                var perChunk = 0
                for ((j, entry) in entries.withIndex()) {
                    if (ci + 1 >= entry.first) {
                        val next = entries.getOrNull(j + 1)?.first ?: (1 shl 30)
                        if (ci + 1 < next) { perChunk = entry.second; break }
                    }
                }
                var pos = chunkOffset
                repeat(perChunk) {
                    if (si >= count) return@repeat
                    val size = sizes[si]
                    out += CencSample(pos, size, ByteArray(0))
                    pos += size
                    si++
                }
                if (si >= count) break
            }
            var sampleBase = 0
            val sencs = boxes.filter { it.type == "senc" && it.start > trak.start && it.end <= trak.end }
            for (senc in sencs) {
                if (senc.payload + 8 > senc.end) break
                val scount = be32(data, senc.payload + 4).coerceAtLeast(0)
                if (scount <= 0) continue
                val per = (senc.end - (senc.payload + 8)) / scount
                for (i in 0 until minOf(scount, out.size - sampleBase)) {
                    val start = senc.payload + 8 + i * per
                    if (start + per > senc.end) break
                    val at = sampleBase + i
                    out[at] = out[at].copy(iv = data.copyOfRange(start, start + per))
                }
                sampleBase += scount
                if (sampleBase >= out.size) break
            }
            return out
        }

        private fun child(boxes: List<BoxSpan>, parent: BoxSpan, type: String): BoxSpan? =
            boxes.firstOrNull { it.type == type && it.start > parent.start && it.end <= parent.end }

        private fun originalFormat(data: ByteArray, entry: BoxSpan): String? {
            val end = minOf(entry.end, data.size)
            var i = entry.start
            while (i + 8 <= end) {
                if (String(data, i, 4, Charsets.ISO_8859_1) == "frma") {
                    return String(data, i + 4, 4, Charsets.ISO_8859_1)
                }
                i++
            }
            return null
        }

        private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "stsd", "encv", "enca", "sinf", "schi")

        private fun be32(data: ByteArray, at: Int): Int {
            if (at < 0 || at + 4 > data.size) throw CencError("truncated box")
            return ((data[at].toInt() and 0xff) shl 24) or
                ((data[at + 1].toInt() and 0xff) shl 16) or
                ((data[at + 2].toInt() and 0xff) shl 8) or
                (data[at + 3].toInt() and 0xff)
        }

        private fun be64(data: ByteArray, at: Int): Long {
            if (at < 0 || at + 8 > data.size) throw CencError("truncated box")
            var value = 0L
            for (i in 0 until 8) value = (value shl 8) or (data[at + i].toLong() and 0xff)
            return value
        }

        private fun hex(text: String): ByteArray {
            if (text.length % 2 != 0) throw CencError("invalid hex")
            return ByteArray(text.length / 2) { i ->
                text.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: throw CencError("invalid hex")
            }
        }
    }

    private data class BoxSpan(val type: String, val start: Int, val payload: Int, val end: Int, val depth: Int)
}

internal class CencError(message: String) : Exception(message)

private data class ContentRange(val start: Long, val end: Long, val total: Long?)

/**
 * Serves the clear logical view of an encrypted MP4. Each open fetches only the
 * upstream span covering the requested samples, decrypts it, and exposes the
 * requested slice.
 */
internal class CencMediaDataSource(
    private val url: String,
    private val validUntil: Long,
    private val calls: okhttp3.Call.Factory,
    private val now: () -> Long,
    private val keyHex: String,
) : androidx.media3.datasource.BaseDataSource(true) {
    private var index: CencIndex? = null
    private var fileSize = -1L
    private var whole: ByteArray? = null
    private var input: InputStream? = null
    private var remaining = 0L
    private var opened = false

    /** Plaintext length after parsing the moov index; used by offline downloads. */
    fun contentLength(): Long {
        if (now() >= validUntil) throw DirectMediaExpired()
        ensureIndex()
        return fileSize
    }

    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        if (now() >= validUntil) throw DirectMediaExpired()
        if (dataSpec.uri.toString() != url || dataSpec.httpMethod != androidx.media3.datasource.DataSpec.HTTP_METHOD_GET ||
            dataSpec.httpBody != null || sensitiveDataSpecHeaders(dataSpec.httpRequestHeaders)) {
            throw DirectMediaRejected("V2 media load is outside the validated GET")
        }
        transferInitializing(dataSpec)
        val idx = ensureIndex()
        val logicalEnd = when {
            dataSpec.length == androidx.media3.common.C.LENGTH_UNSET.toLong() -> idx.size - 1
            else -> minOf(idx.size - 1, dataSpec.position + dataSpec.length - 1)
        }
        if (logicalEnd < dataSpec.position) throw DirectMediaRejected("V2 media range is outside the file")
        // Bound one open; Media3 reopens for the next chunk. Keep the very
        // first hop small so playback starts without downloading megabytes.
        val maxOpen = if (dataSpec.position == 0L) FIRST_OPEN_BYTES else MAX_OPEN_BYTES
        val servedEnd = minOf(logicalEnd, dataSpec.position + maxOpen - 1)
        val span = idx.spanFor(dataSpec.position, servedEnd)
        val raw = fetch(span.first, span.last)
        idx.decryptWindow(raw, span.first)
        idx.applyRewrites(raw, span.first)
        val from = (dataSpec.position - span.first).toInt()
        val to = (servedEnd - span.first + 1).toInt()
        val slice = raw.copyOfRange(from, to)
        input = ByteArrayInputStream(slice)
        remaining = slice.size.toLong()
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    private fun ensureIndex(): CencIndex {
        if (now() >= validUntil) throw DirectMediaExpired()
        index?.let { return it }
        val probe = fetchRange(0, INITIAL_PROBE - 1)
        val size = probe.second
        if (size <= 0) throw DirectMediaRejected("V2 media has no length")
        fileSize = size
        var parsed = runCatching { CencIndex.parse(probe.first, 0, size, keyHex) }.getOrNull()
        if (parsed == null) {
            val moovEnd = declaredMoovEnd(probe.first, size)
            val headEnd = (moovEnd ?: minOf(size, HEAD_WINDOW)).coerceAtMost(minOf(size, MAX_HEAD_FETCH))
            if (headEnd > probe.first.size && headEnd > 0) {
                val head = fetchRange(0, headEnd - 1).first
                parsed = runCatching { CencIndex.parse(head, 0, size, keyHex) }.getOrNull()
            }
        }
        if (parsed == null) {
            var tail = minOf(size, TAIL_WINDOW)
            while (parsed == null) {
                val base = size - tail
                val data = if (base == 0L && tail == probe.first.size.toLong()) {
                    probe.first
                } else {
                    fetchRange(base, size - 1).first
                }
                parsed = runCatching { CencIndex.parse(data, base, size, keyHex) }.getOrNull()
                if (parsed != null || tail >= minOf(size, MAX_TAIL_FETCH)) break
                tail = minOf(size, tail * 2)
            }
        }
        val found = parsed ?: throw DirectMediaRejected("V2 CENC index is invalid")
        index = found
        return found
    }

    private fun box32(data: ByteArray, at: Int): Int {
        if (at < 0 || at + 4 > data.size) throw CencError("truncated box")
        return ((data[at].toInt() and 0xff) shl 24) or
            ((data[at + 1].toInt() and 0xff) shl 16) or
            ((data[at + 2].toInt() and 0xff) shl 8) or
            (data[at + 3].toInt() and 0xff)
    }

    private fun box64(data: ByteArray, at: Int): Long {
        if (at < 0 || at + 8 > data.size) throw CencError("truncated box")
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (data[at + i].toLong() and 0xff)
        return value
    }

    /** Finds a faststart moov's end without downloading a huge head window. */
    private fun declaredMoovEnd(data: ByteArray, total: Long): Long? {
        var i = 0
        while (i + 8 <= data.size) {
            var size = box32(data, i).toLong()
            val type = String(data, i + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) {
                if (i + 16 > data.size) return null
                size = box64(data, i + 8)
                header = 16
            }
            if (size == 0L) {
                if (type == "moov") return total.coerceAtMost(MAX_HEAD_FETCH)
                return null
            }
            if (size < header || size > total - i) return null
            if (type == "moov") return (i + size).coerceAtMost(MAX_HEAD_FETCH)
            if (i + size > data.size) return null
            i += size.toInt()
        }
        return null
    }

    private fun fetch(from: Long, to: Long): ByteArray = fetchRange(from, to).first

    /**
     * Range GET only: some CDN edges reject HEAD on signed media URLs. An edge
     * may clamp the range, answer 416 for an end past EOF, ignore Range and
     * stream the full body, return a smaller range than requested, or omit
     * the total in Content-Range; handle all of those without buffering more
     * than the requested span or the 64 MiB whole-file fallback cache.
     */
    private fun fetchRange(from: Long, to: Long): Pair<ByteArray, Long> {
        if (now() >= validUntil) throw DirectMediaExpired()
        if (from < 0 || to < from) throw DirectMediaRejected("Invalid V2 media range")
        whole?.let { data ->
            val total = data.size.toLong()
            if (from >= total) throw DirectMediaRejected("V2 media range is outside the file")
            val end = minOf(to, total - 1)
            return data.copyOfRange(from.toInt(), (end + 1).toInt()) to total
        }
        var cursor = from
        var total = fileSize.takeIf { it > 0 } ?: 0L
        val out = ByteArrayOutputStream()
        var rounds = 0
        while (true) {
            if (now() >= validUntil) throw DirectMediaExpired()
            val limitEnd = if (total > 0) minOf(to, total - 1) else to
            if (cursor > limitEnd) break
            if (++rounds > 512) throw DirectMediaRejected("V2 media range is too large")
            val request = okhttp3.Request.Builder().url(url).get()
                .header("User-Agent", MEDIA_USER_AGENT)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=$cursor-$limitEnd")
                .build()
            var nextCursor = -1L
            calls.newCall(request).execute().use { response ->
                val code = response.code
                if (code == 416) {
                    val unsatisfied = parseUnsatisfiedTotal(response.header("Content-Range"))
                    if (unsatisfied > 0 && cursor < unsatisfied) {
                        total = unsatisfied
                        nextCursor = cursor
                        return@use
                    }
                    throw mediaHttpError(response, request)
                }
                if (code != 200 && code != 206) throw mediaHttpError(response, request)
                val encoding = response.header("Content-Encoding")
                if (encoding != null && !encoding.equals("identity", true)) {
                    throw DirectMediaRejected("V2 media must be uncompressed")
                }
                val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                if (!mediaContentTypeAllowed(type)) {
                    throw DirectMediaRejected("V2 media is not an MP4 response")
                }
                val body = response.body ?: throw DirectMediaRejected("V2 media response has no body")
                val headerLength = response.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
                val parsed = parseContentRange(response.header("Content-Range"))
                val parsedTotal = parsed?.total
                if (parsedTotal != null) total = parsedTotal
                if (code == 200 && parsed == null) {
                    val known = total.takeIf { it > 0 } ?: headerLength?.takeIf { it > 0 }
                        ?: probeTotal(url, calls)?.takeIf { it > 0 }
                    if (known == null) {
                        val collected = collectSlice(body.byteStream(), cursor, limitEnd)
                        out.write(collected.first)
                        total = collected.second
                        nextCursor = minOf(limitEnd, total - 1) + 1
                    } else {
                        total = known
                        if (cursor >= total) throw DirectMediaRejected("V2 media range is outside the file")
                        val wantEnd = minOf(limitEnd, total - 1)
                        val startsAtCursor = headerLength != null && headerLength > 0 && headerLength != total
                        if (!startsAtCursor && total <= WHOLE_MAX && (headerLength == null || headerLength == total)) {
                            val all = readUpTo(body.byteStream(), total.toInt())
                            if (all.size.toLong() == total) {
                                whole = all
                                out.write(all.copyOfRange(cursor.toInt(), (wantEnd + 1).toInt()))
                                nextCursor = wantEnd + 1
                            } else if (all.size.toLong() == wantEnd - cursor + 1) {
                                out.write(all)
                                nextCursor = wantEnd + 1
                            } else if (all.size.toLong() > cursor) {
                                val stop = minOf(all.size.toLong() - 1, wantEnd)
                                out.write(all.copyOfRange(cursor.toInt(), (stop + 1).toInt()))
                                nextCursor = stop + 1
                            } else {
                                throw java.io.IOException("V2 media range response truncated")
                            }
                        } else {
                            val bodyStart = if (startsAtCursor) cursor else 0L
                            val bytes = readResponseSlice(body, bodyStart, cursor, wantEnd)
                            out.write(bytes)
                            nextCursor = wantEnd + 1
                        }
                    }
                } else {
                    val bodyStart = parsed?.start ?: cursor
                    var rangeEnd = parsed?.end
                    if (rangeEnd == null && headerLength != null) rangeEnd = cursor + headerLength - 1
                    if (parsed != null && (parsed.start > cursor || parsed.end < cursor)) {
                        throw DirectMediaRejected("V2 media range mismatch")
                    }
                    if (total <= 0) {
                        total = probeTotal(url, calls)?.takeIf { it > 0 } ?: 0L
                    }
                    if (total <= 0) total = (rangeEnd ?: cursor) + 1
                    if (cursor >= total) throw DirectMediaRejected("V2 media range is outside the file")
                    val wantEnd = minOf(limitEnd, total - 1)
                    val availEnd = if (rangeEnd != null) minOf(rangeEnd, wantEnd) else wantEnd
                    if (availEnd < cursor) throw DirectMediaRejected("V2 media range mismatch")
                    val bytes = readResponseSlice(body, bodyStart, cursor, availEnd)
                    out.write(bytes)
                    nextCursor = availEnd + 1
                }
            }
            if (nextCursor < 0) throw DirectMediaRejected("V2 media response is empty")
            cursor = nextCursor
        }
        if (total <= 0) throw DirectMediaRejected("V2 media has no length")
        val expectedEnd = minOf(to, total - 1)
        val expected = expectedEnd - from + 1
        val bytes = out.toByteArray()
        if (bytes.size.toLong() < expected) throw java.io.IOException("V2 media range response truncated")
        return (if (bytes.size.toLong() > expected) bytes.copyOf(expected.toInt()) else bytes) to total
    }

    private fun parseContentRange(header: String?): ContentRange? {
        val match = CONTENT_RANGE.find(header.orEmpty().trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        if (start < 0 || end < start || end == Long.MAX_VALUE) return null
        val total = match.groupValues[3].toLongOrNull()?.takeIf { it > 0 }
        return ContentRange(start, end, total)
    }

    private fun readResponseSlice(
        body: okhttp3.ResponseBody, bodyStart: Long, wantStart: Long, wantEnd: Long,
    ): ByteArray {
        if (wantEnd < wantStart || wantStart < bodyStart) {
            throw DirectMediaRejected("V2 media range mismatch")
        }
        val skip = wantStart - bodyStart
        val want = wantEnd - wantStart + 1
        if (want > MAX_FETCH_BYTES) throw DirectMediaRejected("V2 media range is too large")
        val stream = body.byteStream()
        if (skip > 0) skipFully(stream, skip)
        val bytes = readUpTo(stream, want.toInt())
        if (bytes.size.toLong() < want) throw java.io.IOException("V2 media range response truncated")
        return bytes
    }

    private fun probeTotal(target: String, calls: okhttp3.Call.Factory): Long? {
        if (now() >= validUntil) throw DirectMediaExpired()
        fun totalFrom(response: okhttp3.Response): Long? {
            val m = parseContentRange(response.header("Content-Range")) ?: return null
            return m.total ?: (m.end + 1)
        }
        val head = okhttp3.Request.Builder().url(target).head()
            .header("User-Agent", MEDIA_USER_AGENT)
            .header("Accept-Encoding", "identity")
            .build()
        if (now() >= validUntil) throw DirectMediaExpired()
        runCatching {
            calls.newCall(head).execute().use { response ->
                if (response.code == 200) {
                    response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }?.let { return it }
                }
                totalFrom(response)?.let { return it }
            }
        }
        if (now() >= validUntil) throw DirectMediaExpired()
        val probe = okhttp3.Request.Builder().url(target).get()
            .header("User-Agent", MEDIA_USER_AGENT)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-4294967295")
            .build()
        return runCatching {
            calls.newCall(probe).execute().use { response ->
                totalFrom(response)
                    ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 && response.code == 200 }
            }
        }.getOrNull()
    }

    private fun collectSlice(stream: InputStream, from: Long, to: Long): Pair<ByteArray, Long> {
        var total = 0L
        val keep = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            val chunkStart = total
            val chunkEnd = total + read - 1
            if (chunkEnd >= from && chunkStart <= to) {
                val lo = maxOf(0L, from - chunkStart).toInt()
                val hi = minOf(read.toLong(), to - chunkStart + 1).toInt()
                if (hi > lo) {
                    if (keep.size() + (hi - lo) > MAX_FETCH_BYTES) {
                        throw DirectMediaRejected("V2 media range is too large")
                    }
                    keep.write(buffer, lo, hi - lo)
                }
            }
            total += read
            if (total > 1024L * 1024L * 1024L) throw DirectMediaRejected("V2 media range is too large")
        }
        if (total <= 0) throw DirectMediaRejected("V2 media has no length")
        if (from >= total) throw DirectMediaRejected("V2 media range is outside the file")
        val expected = minOf(to, total - 1) - from + 1
        val bytes = keep.toByteArray()
        if (bytes.size.toLong() < expected) throw java.io.IOException("V2 media range response truncated")
        return bytes to total
    }

    private fun mediaHttpError(response: okhttp3.Response, request: okhttp3.Request): java.io.IOException {
        val spec = androidx.media3.datasource.DataSpec.Builder().setUri(url).build()
        return androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
            response.code, response.message, null, response.headers.toMultimap(), spec, ByteArray(0),
        )
    }

    private fun parseUnsatisfiedTotal(header: String?): Long =
        Regex("(?i)bytes\\s*/\\s*([0-9]+)").find(header.orEmpty())?.groupValues?.get(1)?.toLongOrNull() ?: -1L

    private fun skipFully(stream: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = stream.skip(left)
            if (skipped > 0) {
                left -= skipped
            } else if (stream.read() >= 0) {
                left--
            } else {
                throw DirectMediaRejected("V2 media origin did not honor Range")
            }
        }
    }

    private fun readUpTo(stream: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 1 shl 20))
        val buffer = ByteArray(64 * 1024)
        var left = limit
        while (left > 0) {
            val read = stream.read(buffer, 0, minOf(left, buffer.size))
            if (read < 0) break
            if (read == 0) {
                val one = stream.read()
                if (one < 0) break
                out.write(one)
                left--
                continue
            }
            out.write(buffer, 0, read)
            left -= read
        }
        return out.toByteArray()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0L) return androidx.media3.common.C.RESULT_END_OF_INPUT
        val read = input?.read(buffer, offset, minOf(length.toLong(), remaining).toInt()) ?: -1
        if (read < 0) return androidx.media3.common.C.RESULT_END_OF_INPUT
        remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): android.net.Uri? = android.net.Uri.parse(url)
    override fun close() {
        input = null
        remaining = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private companion object {
        const val INITIAL_PROBE = 256 * 1024L
        const val HEAD_WINDOW = 4 * 1024 * 1024L
        const val MAX_HEAD_FETCH = 16 * 1024 * 1024L
        const val TAIL_WINDOW = 4 * 1024 * 1024L
        const val MAX_TAIL_FETCH = 16 * 1024 * 1024L
        const val FIRST_OPEN_BYTES = 512L * 1024L
        const val MAX_OPEN_BYTES = 2L * 1024 * 1024L
        const val MAX_FETCH_BYTES = 16 * 1024 * 1024
        const val WHOLE_MAX = 64L * 1024 * 1024L
        val CONTENT_RANGE = Regex("(?i)bytes\\s+([0-9]+)\\s*-\\s*([0-9]+)\\s*/\\s*([0-9]+|\\*)")
    }
}