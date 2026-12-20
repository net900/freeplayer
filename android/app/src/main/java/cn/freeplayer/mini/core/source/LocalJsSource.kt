package cn.freeplayer.mini.core.source

import androidx.media3.common.MimeTypes
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.EpisodePage
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.SourceRecord
import cn.freeplayer.mini.core.model.SourceTheme
import cn.freeplayer.mini.core.model.Stream
import cn.freeplayer.mini.core.model.SuggestResult
import cn.freeplayer.mini.core.model.UIManifest
import cn.freeplayer.mini.core.model.arr
import cn.freeplayer.mini.core.model.dbl
import cn.freeplayer.mini.core.model.int
import cn.freeplayer.mini.core.model.obj
import cn.freeplayer.mini.core.model.objects
import cn.freeplayer.mini.core.model.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.Closeable
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Local `__FP_SOURCE` script adapter. The script only builds URLs and parses
 * JSON; networking, caching and threading stay in Kotlin. One instance is a
 * serialized sandbox; a broken script is isolated to its own source.
 */
class LocalJsSource(
    override val record: SourceRecord,
    script: String,
    http: OkHttpClient,
    private val onRecordChanged: (SourceRecord) -> Unit,
) : SourceAdapter, Closeable {

    private val js = JsRuntime(script, record.id)
    private val meta: JsMeta = js.meta
    private var upgradeUrl: String = meta.upstream
    private var ui: UIManifest = meta.uiJson?.let(UIManifest::from) ?: UIManifest.EMPTY
    override var account: AccountUser = AccountUser.GUEST
        private set
    private val cookieJar = MemoryCookieJar()
    private val client = http.newBuilder()
        .cookieJar(cookieJar)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    private val detailCache: MutableMap<String, CachedDetail> =
        java.util.Collections.synchronizedMap(object : LinkedHashMap<String, CachedDetail>(12, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDetail>?): Boolean =
                size > 12
        })

    override var manifest: SourceManifest? = buildManifest()
        private set

    override val capabilities: Set<String> get() = capabilitiesOf(meta)
    override val uiManifest: UIManifest get() = ui

    override suspend fun init(): Result<Unit> = runCatching {
        onRecordChanged(
            record.copy(
                name = meta.name,
                packageVersion = meta.version,
                jsAsset = record.jsAsset,
            )
        )
    }

    private fun capabilitiesOf(meta: JsMeta): Set<String> = buildSet {
        addAll(meta.capabilities)
        // The online Jiguang package predates client-side downloads; a source
        // update must not remove an on-device feature. The actual media URL is
        // still resolved on this device by /play. Its parsePlay returns one
        // stream per resolution, so the quality picker is a real capability
        // even though the legacy package does not declare the token.
        if (meta.id == "jiguang") {
            add(Cap.DOWNLOAD)
            add(Cap.QUALITY)
        }
    }

    private fun buildManifest(): SourceManifest {
        val theme = meta.brandJson?.obj("theme")?.let { SourceTheme.from(it) }
        val auth = meta.authJson?.let { cn.freeplayer.mini.core.model.AuthInfo.from(it) }
        return SourceManifest(
            id = meta.id,
            name = meta.name,
            version = meta.version,
            protocol = "1",
            description = meta.description,
            icon = "",
            capabilities = capabilitiesOf(meta),
            auth = auth,
            endpoints = emptyMap(),
            theme = theme,
            raw = null,
        )
    }

    override suspend fun feed(channel: String, cursor: String, limit: Int, refresh: Boolean): ItemPage {
        val ctx = baseCtx(cursor, limit).apply {
            put("channel", channel)
            put("refresh", refresh)
        }
        val text = fetch("feed", ctx)
        return ItemPage.from(parseJson("parseList", text, ctx) ?: JSONObject())
    }

    override suspend fun hero(): List<Item> = withContext(Dispatchers.IO) {
        if (!supports(Cap.HERO)) return@withContext emptyList()
        val ctx = JSONObject()
        val raw = parseJson("parseHero", fetch("hero", ctx), ctx) ?: return@withContext emptyList()
        ItemPage.from(raw).items
    }

    override suspend fun suggest(q: String): SuggestResult {
        val ctx = baseCtx("", 10).put("q", q)
        val text = fetch("suggest", ctx)
        return SuggestResult.from(parseJson("parseSuggest", text, ctx) ?: JSONObject())
    }

    override suspend fun search(q: String, cursor: String, limit: Int): ItemPage {
        val ctx = baseCtx(cursor, limit).put("q", q)
        val text = fetch("search", ctx)
        return ItemPage.from(parseJson("parseList", text, ctx) ?: JSONObject())
    }

    override suspend fun detail(id: String): Item {
        val cached = detailOf(id)
        return cached.item
    }

    override suspend fun episodes(id: String, cursor: String): EpisodePage {
        val cached = detailOf(id)
        return EpisodePage(cached.episodes, "")
    }

    override suspend fun play(request: PlayRequest): MediaPlan = withContext(Dispatchers.IO) {
        var episodeId = request.episodeId
        var cached: CachedDetail? = detailCache[request.itemId]
        if (cached == null || (episodeId.isEmpty() && cached.episodes.isEmpty())) {
            cached = try {
                detailOf(request.itemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                if (e.kind == SourceException.Kind.HTTP && e.code in setOf(401, 403)) throw e
                null
            }
        }
        if (episodeId.isEmpty()) episodeId = cached?.episodes?.firstOrNull()?.id.orEmpty()
        val ctx = JSONObject().apply {
            put("item_id", request.itemId)
            put("id", request.itemId)
            put("episode_id", episodeId)
            put("nid", episodeId)
            put("max_height", request.maxHeight)
            put("quality", request.quality)
            put("preview", request.preview)
        }
        val text = fetch("play", ctx)
        // Check the response before parsePlay can discard an error envelope or a locked row without a URL.
        val upstream = runCatching { JSONObject(text) }.getOrNull()
        upstream?.checkPlayAccess()
        val upstreamData = upstream?.obj("data")
        upstreamData?.checkPlayAccess()
        val jiguangRows = if (meta.id == "jiguang") upstreamData?.arr("list")?.objects() else null
        val jiguangByUrl = jiguangRows?.groupBy { directMediaKey(it.str("url")) }
        val raw = parseJson("parsePlay", text, ctx)
        raw?.checkPlayAccess()
        if (raw == null) {
            if (jiguangRows.orEmpty().let { rows -> rows.isNotEmpty() && rows.all { it.playAccess() == PlayAccess.LOCKED } }) {
                playAccessDenied(40100)
            }
            throw SourceException(message = "源没有返回播放地址", kind = SourceException.Kind.BUSINESS)
        }
        val entries = raw.arr("streams")?.objects().orEmpty().ifEmpty { listOf(raw) }
        val parsedAccess = entries.groupBy { directMediaKey(it.str("url").ifEmpty { it.str("play_url") }) }
            .mapValues { (_, rows) -> rows.playAccess() }
        val upstreamAccess = jiguangByUrl?.mapValues { (_, rows) -> rows.playAccess() }
        val seen = HashSet<HttpUrl>()
        val streams = entries.mapIndexedNotNull { index, entry ->
            val url = entry.str("url").ifEmpty { entry.str("play_url") }
            val key = directMediaKey(url) ?: return@mapIndexedNotNull null
            val parsed = parsedAccess.getValue(key)
            if (parsed == PlayAccess.MALFORMED) return@mapIndexedNotNull null
            // Match original URLs and classify every alias. Locked streams stay in the
            // plan with need_login=true so the quality sheet can explain why they need
            // an account, while playback/cast/download still prefer public streams.
            val access = if (upstreamAccess != null) upstreamAccess[key] ?: return@mapIndexedNotNull null else parsed
            if (access == PlayAccess.MALFORMED || !seen.add(key)) return@mapIndexedNotNull null
            val upstreamRow = jiguangByUrl?.get(key)?.firstOrNull { it.str("url") == url }
            val container = entry.str("container").ifEmpty { upstreamRow?.str("container").orEmpty() }
            val mime = entry.str("mime_type").ifEmpty { upstreamRow?.str("mime_type").orEmpty() }
            val height = entry.int("height").takeIf { it > 0 }
                ?: entry.str("name").filter { it.isDigit() }.toIntOrNull()
                ?: 0
            val extra = entry.obj("extra") ?: JSONObject()
            when (access) {
                PlayAccess.PUBLIC -> extra.put("need_login", false)
                PlayAccess.LOCKED -> extra.put("need_login", true)
                else -> extra.remove("need_login")
            }
            Stream(
                id = index.toString(),
                quality = entry.str("name").ifEmpty { if (height > 0) "${height}P" else "自动" },
                height = height,
                width = entry.int("width"),
                bandwidth = entry.int("bandwidth"),
                codec = entry.str("codec").ifEmpty { upstreamRow?.str("codec").orEmpty() },
                container = container,
                url = url,
                mimeType = directMediaMime(mime, container, key),
                extra = extra,
            )
        }.sortedWith(compareBy<Stream> { it.extra?.opt("need_login") == true }.thenByDescending { it.height })
        if (streams.isNotEmpty() && streams.all { it.extra?.opt("need_login") == true }) {
            playAccessDenied(40100)
        }
        if (streams.isEmpty()) {
            val allLocked = (jiguangRows ?: entries).let { rows ->
                rows.isNotEmpty() && rows.all { it.playAccess() == PlayAccess.LOCKED }
            }
            if (allLocked) playAccessDenied(40100)
            throw SourceException(message = "源没有返回可用清晰度", kind = SourceException.Kind.BUSINESS)
        }
        val next = cached?.episodes?.let { list ->
            val index = list.indexOfFirst { it.id == episodeId }
            if (index >= 0 && index + 1 < list.size) list[index + 1].id else ""
        }.orEmpty()
        MediaPlan(
            itemId = request.itemId,
            episodeId = episodeId,
            streams = streams,
            decryption = cn.freeplayer.mini.core.model.DecryptionSpec.NONE,
            expiresAt = "",
            nextEpisodeId = next,
            downgraded = false,
            durationMs = raw.dbl("duration_ms").toLong(),
            extra = null,
            skipSegments = cn.freeplayer.mini.core.model.SkipSegment.listFrom(raw),
        )
    }

    private enum class PlayAccess {
        PUBLIC, UNMARKED, LOCKED, MALFORMED;

        val blocked get() = this == LOCKED || this == MALFORMED
    }

    private fun JSONObject.playAccess(): PlayAccess {
        val flags = listOfNotNull(opt("need_login"), opt("needLogin"), obj("extra")?.opt("need_login"))
            .filterNot { it === JSONObject.NULL }
        return when {
            flags.any { it == true } -> PlayAccess.LOCKED
            flags.any { it !is Boolean } -> PlayAccess.MALFORMED
            flags.any { it == false } -> PlayAccess.PUBLIC
            else -> PlayAccess.UNMARKED
        }
    }

    private fun List<JSONObject>.playAccess(): PlayAccess {
        val flags = map { it.playAccess() }
        return when {
            PlayAccess.LOCKED in flags -> PlayAccess.LOCKED
            PlayAccess.MALFORMED in flags -> PlayAccess.MALFORMED
            flags.all { it == PlayAccess.PUBLIC } -> PlayAccess.PUBLIC
            else -> PlayAccess.UNMARKED
        }
    }

    // Keep the exact playback URL (including its query) while merging aliases of the same request.
    private fun directMediaKey(url: String): HttpUrl? = url.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()

    private fun directMediaMime(mime: String, container: String, url: HttpUrl): String {
        val type = mime.substringBefore(';').trim()
        val hls = type.lowercase() in setOf(
            "application/vnd.apple.mpegurl", "application/x-mpegurl", "application/mpegurl",
            "audio/mpegurl", "audio/x-mpegurl",
        ) || (type.isEmpty() && (container.trim().lowercase() in setOf("hls", "m3u8") ||
            url.pathSegments.lastOrNull().orEmpty().endsWith(".m3u8", ignoreCase = true)))
        return if (hls) MimeTypes.APPLICATION_M3U8 else type
    }

    private fun JSONObject.checkPlayAccess() {
        when (val code = int("code")) {
            401, 403, 40100, 40300 -> playAccessDenied(code)
        }
        if (opt("need_login") == true || opt("needLogin") == true || obj("extra")?.opt("need_login") == true) {
            playAccessDenied(40100)
        }
    }

    private fun playAccessDenied(code: Int): Nothing = throw SourceException(
        message = if (code == 403 || code == 40300) "视频访问受限" else "此视频需要登录",
        code = code,
        kind = SourceException.Kind.BUSINESS,
    )

    override suspend fun rank(
        type: String,
        sub: String,
        panel: String,
        time: String,
        filter: String,
        cursor: String,
        limit: Int,
    ): ItemPage {
        val ctx = baseCtx(cursor, limit).apply {
            put("type", type.ifEmpty { sub })
            put("sub", sub)
            put("panel", panel)
            put("time", time)
            put("filter", filter)
            put("page", 1)
        }
        val text = fetch("rank", ctx)
        return ItemPage.from(parseJson("parseRank", text, ctx) ?: JSONObject())
    }

    override suspend fun rankMeta(type: String, sub: String): RankMeta {
        val ctx = JSONObject().put("type", type.ifEmpty { sub })
        val raw = js.rankMeta(ctx.toString()) ?: return RankMeta(emptyList(), emptyMap())
        return RankMeta.from(JSONObject(raw))
    }

    override suspend fun newItems(gender: String, cursor: String, limit: Int): ItemPage {
        val ctx = baseCtx(cursor, limit).put("gender", gender)
        val text = fetch("new", ctx)
        return ItemPage.from(parseJson("parseList", text, ctx) ?: JSONObject())
    }

    override suspend fun category(params: Map<String, String>, cursor: String, limit: Int): ItemPage {
        val ctx = baseCtx(cursor, limit).apply {
            params.forEach { (key, value) -> put(key, value) }
            put("type", params["tag"].orEmpty().ifEmpty { params["type"].orEmpty() })
            put("genre", params["genre"].orEmpty())
            put("area", params["area"].orEmpty().ifEmpty { params["category_dim_theme"].orEmpty() })
            put("year", params["year"].orEmpty().ifEmpty { params["category_dim_epoch"].orEmpty() })
            put("role", params["role"].orEmpty().ifEmpty { params["category_dim_role"].orEmpty() })
            put("sort", params["sort"].orEmpty())
        }
        val text = fetch("category", ctx)
        return ItemPage.from(parseJson("parseList", text, ctx) ?: JSONObject())
    }

    override suspend fun categoryMeta(tag: String): List<FilterGroup> {
        val ctx = JSONObject().put("type", tag)
        val text = fetch("categoryMeta", ctx)
        val raw = parseJson("parseCategoryMeta", text, ctx) ?: return emptyList()
        return raw.arr("groups")?.objects()?.map(FilterGroup::from).orEmpty()
    }

    override suspend fun deleteReservations(itemIds: List<String>, online: Boolean) =
        unsupported("reserve")

    override fun close() {
        js.close()
    }

    // ---------------------------------------------------------------- internals

    private fun baseCtx(cursor: String, limit: Int): JSONObject {
        val page = cursor.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return JSONObject().apply {
            put("page", page)
            put("cursor", cursor)
            put("limit", limit)
        }
    }

    private suspend fun detailOf(id: String): CachedDetail {
        detailCache[id]?.let { if (System.currentTimeMillis() - it.at < DETAIL_TTL_MS) return it }
        val ctx = JSONObject().apply {
            put("id", id)
            put("item_id", id)
        }
        val text = fetch("detail", ctx)
        val raw = parseJson("parseDetail", text, ctx)
            ?: throw SourceException(message = "详情解析失败", kind = SourceException.Kind.PARSE)
        val itemJson = raw.obj("item") ?: raw.obj("detail") ?: raw
        val item = Item.from(itemJson)
        val lines = raw.arr("lines")
        val first = lines?.objects()?.firstOrNull { (it.arr("episodes")?.length() ?: 0) > 0 }
        val episodes = first?.arr("episodes")?.objects()?.mapIndexed { index, episode ->
            Episode(
                id = episode.str("nid").ifEmpty { episode.str("id") },
                index = episode.int("index").takeIf { it > 0 } ?: (index + 1),
                title = episode.str("title").ifEmpty { episode.str("name") },
                durationSec = episode.int("duration_sec"),
                extra = episode.obj("extra"),
            )
        }.orEmpty() ?: emptyList()
        val cached = CachedDetail(item, episodes, System.currentTimeMillis())
        detailCache[id] = cached
        return cached
    }

    private suspend fun fetch(action: String, ctx: JSONObject): String {
        val spec = js.url(action, ctx.toString())
        if (spec.url.isBlank()) {
            throw SourceException(message = "源没有配置 $action 地址", kind = SourceException.Kind.UNSUPPORTED)
        }
        val fullUrl = resolve(spec.url)
        val headerCtx = JSONObject(ctx.toString()).put("url", fullUrl)
        val scriptHeaders = runCatching { js.headers(headerCtx.toString()) }.getOrDefault(emptyMap())
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = DEFAULT_UA
        headers["Accept"] = "application/json, text/plain, */*"
        if (upgradeUrl.isNotEmpty()) headers["Referer"] = "$upgradeUrl/"
        // A source that returns explicit headers wins over safe defaults.
        scriptHeaders.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank() && value.all { it.code in 0x20..0x7e }) {
                headers[key] = value
            }
        }
        val request = Request.Builder().url(fullUrl)
        headers.forEach { (key, value) -> runCatching { request.header(key, value) } }
        val method = spec.method?.uppercase() ?: "GET"
        if (method == "POST") {
            val body = spec.body ?: ""
            request.post(body.toRequestBody(JSON_MEDIA))
        } else {
            request.get()
        }
        return withContext(Dispatchers.IO) {
            try {
                val call = client.newCall(request.build())
                val response = call.execute()
                ensureActive()
                response.use { res ->
                    if (!res.isSuccessful) {
                        throw SourceException(
                            message = "HTTP ${res.code}",
                            code = res.code,
                            kind = SourceException.Kind.HTTP,
                        )
                    }
                    val body = res.body ?: return@withContext ""
                    val length = body.contentLength()
                    if (length > MAX_BODY) {
                        throw SourceException(message = "响应过大", kind = SourceException.Kind.PARSE)
                    }
                    val bytes = body.byteStream().use { input ->
                        val out = java.io.ByteArrayOutputStream(if (length > 0) length.toInt() else 32 * 1024)
                        val chunk = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(chunk)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_BODY) {
                                throw SourceException(message = "响应过大", kind = SourceException.Kind.PARSE)
                            }
                            out.write(chunk, 0, read)
                        }
                        out.toByteArray()
                    }
                    val charset = body.contentType()?.charset() ?: Charsets.UTF_8
                    String(bytes, charset)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw SourceException(message = "请求超时", kind = SourceException.Kind.TIMEOUT, cause = e)
            } catch (e: UnknownHostException) {
                throw SourceException(message = "无法连接源站", kind = SourceException.Kind.NETWORK, cause = e)
            } catch (e: IOException) {
                throw SourceException(message = e.message ?: "网络错误", kind = SourceException.Kind.NETWORK, cause = e)
            }
        }
    }

    private suspend fun parseJson(function: String, text: String, ctx: JSONObject): JSONObject? {
        val raw = js.parse(function, text, ctx.toString()) ?: return null
        return runCatching { JSONObject(raw) }.getOrElse {
            throw SourceException(message = "JS 解析结果不是对象", kind = SourceException.Kind.PARSE, cause = it)
        }
    }

    private fun resolve(path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        if (upgradeUrl.isEmpty()) {
            throw SourceException(message = "源没有 upstream", kind = SourceException.Kind.JS)
        }
        return if (path.startsWith("/")) upgradeUrl + path else "$upgradeUrl/$path"
    }

    private data class CachedDetail(val item: Item, val episodes: List<Episode>, val at: Long)

    private class MemoryCookieJar : CookieJar {
        private val store = LinkedHashMap<String, MutableList<Cookie>>()
        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            cookies.forEach { cookie ->
                list.removeAll { it.name == cookie.name && it.path == cookie.path }
                list.add(cookie)
            }
            if (list.size > 200) list.subList(0, list.size - 200).clear()
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val list = store[url.host] ?: return emptyList()
            list.removeAll { it.expiresAt < now }
            return list
        }
    }

    companion object {
        private const val DETAIL_TTL_MS = 5 * 60 * 1000L
        private const val MAX_BODY = 8 * 1024 * 1024
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}