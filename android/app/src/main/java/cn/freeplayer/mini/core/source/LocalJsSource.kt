package cn.freeplayer.mini.core.source

import androidx.media3.common.MimeTypes
import cn.freeplayer.mini.core.StartupTrace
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
import cn.freeplayer.mini.core.net.FilteredDns
import cn.freeplayer.mini.core.net.PrivateNetworks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.Closeable
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Local `__FP_SOURCE` script adapter. The script only builds URLs and parses
 * JSON; networking, caching and threading stay in Kotlin. One instance is a
 * serialized sandbox; a broken script is isolated to its own source.
 */
class LocalJsSource(
    override val record: SourceRecord,
    script: String,
    http: OkHttpClient,
    preloadedMeta: JsMeta? = decodeMetaCache(record),
    private val onRecordChanged: (SourceRecord) -> Unit,
) : SourceAdapter, Closeable {

    private val scriptText = script
    private val runtimeLock = Any()
    @Volatile
    private var jsRuntime: JsRuntime? = null
    private val meta: JsMeta = if (preloadedMeta != null) {
        StartupTrace.markOnce("v1_meta_cache_hit")
        preloadedMeta
    } else {
        val startedAt = System.nanoTime()
        JsRuntime(script, record.id, record.packageSha256).also {
            jsRuntime = it
            StartupTrace.markOnce("v1_eager_compile", "ms=${(System.nanoTime() - startedAt) / 1_000_000}")
        }.meta
    }
    private var upgradeUrl: String = meta.upstream
    private val localUpstream: Boolean by lazy {
        runCatching { upgradeUrl.toHttpUrlOrNull()?.host?.let(PrivateNetworks::isPrivateHost) == true }
            .getOrDefault(false)
    }
    private var ui: UIManifest = meta.uiJson?.let(UIManifest::from) ?: UIManifest.EMPTY
    override var account: AccountUser = AccountUser.GUEST
        private set
    private val cookieJar = MemoryCookieJar()
    private val client = http.newBuilder()
        .cookieJar(cookieJar)
        .dns(FilteredDns { localUpstream })
        .followRedirects(false)
        .followSslRedirects(false)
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

    /** Serialized meta snapshot for the validated script SHA-256. */
    internal fun metaCacheJson(scriptSha: String = record.packageSha256): String? {
        if (scriptSha.isBlank()) return null
        return runCatching {
            JSONObject()
                .put("v1_cache", 1)
                .put("script_sha", scriptSha)
                .put("meta", meta.cacheJson())
                .toString()
        }.getOrNull()
    }

    private suspend fun runtime(): JsRuntime {
        jsRuntime?.takeIf { !it.isClosed }?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(runtimeLock) {
                jsRuntime?.takeIf { !it.isClosed } ?: run {
                    val startedAt = System.nanoTime()
                    JsRuntime(scriptText, record.id, record.packageSha256).also {
                        jsRuntime = it
                        StartupTrace.markOnce("v1_runtime_compile", "ms=${(System.nanoTime() - startedAt) / 1_000_000}")
                    }
                }
            }
        }
    }

    private fun capabilitiesOf(meta: JsMeta): Set<String> = meta.capabilities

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
            raw = JSONObject().put("id", meta.id).put("name", meta.name).put("adult", meta.adult),
            adult = meta.adult,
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
        // Some CDNs bind a signed URL to the requesting IP (whip=). When the
        // play API returns such a URL but the media edge sees a different
        // egress IP (Wi-Fi NAT / dual path), the CDN answers 403 "the source
        // ip is forbidden". Probe it once; if it is rejected, ask the play
        // API again because it also returns non-IP-bound auth_key URLs.
        val allowProbe = request.skipWarm
        var attempts = 0
        var chosenRaw: JSONObject? = null
        var chosenStreams: List<Stream>? = null
        while (true) {
            val text = fetch("play", ctx)
            // Only explicit protocol error codes gate playback. Source row flags are
            // informational and never hide or block returned stream URLs.
            val upstream = runCatching { JSONObject(text) }.getOrNull()
            upstream?.checkPlayAccess()
            val upstreamData = upstream?.obj("data")
            upstreamData?.checkPlayAccess()
            val upstreamByUrl = upstreamData?.arr("list")?.objects().orEmpty()
                .groupBy { directMediaKey(it.str("url")) }
            val raw = parseJson("parsePlay", text, ctx)
            raw?.checkPlayAccess()
            if (raw == null) throw SourceException(message = "源没有返回播放地址", kind = SourceException.Kind.BUSINESS)
            val entries = raw.arr("streams")?.objects().orEmpty().ifEmpty { listOf(raw) }
            val seen = HashSet<HttpUrl>()
            val parsedStreams = entries.mapIndexedNotNull { index, entry ->
                val url = entry.str("url").ifEmpty { entry.str("play_url") }
                val key = directMediaKey(url) ?: return@mapIndexedNotNull null
                if (!seen.add(key)) return@mapIndexedNotNull null
                val upstreamRow = upstreamByUrl[key]?.firstOrNull { it.str("url") == url }
                val container = entry.str("container").ifEmpty { upstreamRow?.str("container").orEmpty() }
                val mime = entry.str("mime_type").ifEmpty { upstreamRow?.str("mime_type").orEmpty() }
                val height = entry.int("height").takeIf { it > 0 }
                    ?: entry.str("name").filter { it.isDigit() }.toIntOrNull()
                    ?: 0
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
                    extra = entry.obj("extra"),
                )
            }.sortedByDescending { it.height }
            if (parsedStreams.isEmpty()) {
                throw SourceException(message = "源没有返回可用清晰度", kind = SourceException.Kind.BUSINESS)
            }
            val unbound = parsedStreams.filterNot { isIpBoundMediaUrl(it.url) }
            val preferred = if (unbound.isNotEmpty()) unbound else parsedStreams
            chosenRaw = raw
            chosenStreams = preferred
            if (!allowProbe || unbound.isNotEmpty() || attempts >= 2) break
            val probe = probeIpBoundMedia(preferred.first().url)
            if (probe != false) break
            attempts++
        }
        val raw = chosenRaw!!
        val streams = chosenStreams!!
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
            mediaHeaders = mediaPlaybackHeaders(streams.first().url),
        )
    }

    internal fun isIpBoundMediaUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.queryParameter("whip")?.isNotEmpty() == true
    }

    /** true = edge accepts the URL, false = rejected (4xx), null = inconclusive. */
    private suspend fun probeIpBoundMedia(url: String, force: Boolean = false): Boolean? {
        if (!force && !isIpBoundMediaUrl(url)) return true
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!allowedTarget(parsed)) return null
        val headers = mediaPlaybackHeaders(url)
        val request = Request.Builder().url(parsed).header("Range", "bytes=0-0").apply {
            headers.forEach { (key, value) -> runCatching { header(key, value) } }
        }.get().build()
        val response = kotlinx.coroutines.withTimeoutOrNull(4_000L) {
            awaitSourceCall(client.newCall(request))
        } ?: return null
        return response.use { res ->
            when (res.code) {
                in 200..399 -> true
                in 400..499 -> false
                else -> null
            }
        }
    }

    private suspend fun mediaPlaybackHeaders(mediaUrl: String): Map<String, String> {
        val scriptHeaders = runCatching {
            runtime().headers(JSONObject().put("url", mediaUrl).toString())
        }.getOrDefault(emptyMap())
        val safe = safeScriptHeaders(scriptHeaders)
        val out = LinkedHashMap<String, String>()
        val ua = safe.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: DEFAULT_UA
        out["User-Agent"] = ua
        val referer = safe.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?: upgradeUrl.takeIf { it.isNotEmpty() }?.let { "${it.trimEnd('/')}/" }
        if (!referer.isNullOrBlank()) out["Referer"] = referer
        val origin = safe.entries.firstOrNull { it.key.equals("Origin", true) }?.value
            ?: upgradeUrl.takeIf { it.isNotEmpty() }?.trimEnd('/')
        if (!origin.isNullOrBlank()) out["Origin"] = origin
        return out
    }

    // Keep the exact playback URL (including its query) while merging aliases of the same request.
    private fun directMediaKey(url: String): HttpUrl? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!allowedTarget(parsed)) return null
        return parsed.newBuilder().fragment(null).build()
    }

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
        val raw = runtime().rankMeta(ctx.toString()) ?: return RankMeta(emptyList(), emptyMap())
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

    override suspend fun categoryMeta(tag: String, params: Map<String, String>): List<FilterGroup> {
        val ctx = JSONObject().put("type", tag).put("tag", tag)
            .put("params", JSONObject(params as Map<*, *>))
        val text = fetch("categoryMeta", ctx)
        val raw = parseJson("parseCategoryMeta", text, ctx) ?: return emptyList()
        return raw.arr("groups")?.objects()?.map(FilterGroup::from).orEmpty()
    }

    override suspend fun deleteReservations(itemIds: List<String>, online: Boolean) =
        unsupported("reserve")

    override fun close() {
        synchronized(runtimeLock) {
            jsRuntime?.close()
            jsRuntime = null
        }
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
        val runtime = runtime()
        val spec = runtime.url(action, ctx.toString())
        if (spec.url.isBlank()) {
            throw SourceException(message = "源没有配置 $action 地址", kind = SourceException.Kind.UNSUPPORTED)
        }
        val fullUrl = resolve(spec.url)
        val headerCtx = JSONObject(ctx.toString()).put("url", fullUrl)
        val scriptHeaders = runCatching { runtime.headers(headerCtx.toString()) }.getOrDefault(emptyMap())
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = DEFAULT_UA
        headers["Accept"] = "application/json, text/plain, */*"
        if (upgradeUrl.isNotEmpty()) headers["Referer"] = "$upgradeUrl/"
        // A source that returns explicit headers wins over safe defaults, but
        // never over hop-by-hop framing headers or unbounded sizes.
        headers.putAll(safeScriptHeaders(scriptHeaders))
        val method = spec.method?.uppercase() ?: "GET"
        return withContext(Dispatchers.IO) {
            try {
                var currentUrl = fullUrl
                var activeHeaders = headers
                var hops = 0
                while (true) {
                    val request = buildSourceRequest(currentUrl, spec, method, activeHeaders)
                    val response = awaitSourceCall(client.newCall(request))
                    ensureActive()
                    if (response.code in 300..399) {
                        val location = response.header("Location")
                        val previous = response.request.url
                        val code = response.code
                        response.close()
                        if (location == null || method == "POST" || ++hops > MAX_REDIRECTS) {
                            throw SourceException(message = "HTTP $code", code = code, kind = SourceException.Kind.HTTP)
                        }
                        val next = previous.resolve(location)
                            ?: throw SourceException(message = "重定向地址无效", kind = SourceException.Kind.PARSE)
                        if (!allowedTarget(next) || (previous.isHttps && !next.isHttps)) {
                            throw SourceException(message = "重定向目标不受信任", kind = SourceException.Kind.PARSE)
                        }
                        if (!sameOrigin(previous, next)) {
                            activeHeaders = LinkedHashMap<String, String>().apply {
                                headers.forEach { (key, value) ->
                                    if (key.lowercase() in SAFE_REDIRECT_HEADERS) put(key, value)
                                }
                            }
                        }
                        currentUrl = next.toString()
                        continue
                    }
                    val text = response.use { res ->
                        if (!res.isSuccessful) {
                            throw SourceException(
                                message = "HTTP ${res.code}",
                                code = res.code,
                                kind = SourceException.Kind.HTTP,
                            )
                        }
                        val body = res.body ?: return@use ""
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
                    return@withContext text
                }
                @Suppress("UNREACHABLE_CODE")
                ""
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

    private fun buildSourceRequest(
        url: String,
        spec: JsRequest,
        method: String,
        headers: Map<String, String>,
    ): Request {
        val parsed = url.toHttpUrlOrNull()
            ?: throw SourceException(message = "源地址无效", kind = SourceException.Kind.PARSE)
        if (!allowedTarget(parsed)) {
            throw SourceException(message = "源地址不受信任", kind = SourceException.Kind.PARSE)
        }
        return try {
            Request.Builder().url(parsed).apply {
                headers.forEach { (key, value) -> runCatching { header(key, value) } }
                if (method == "POST") {
                    post((spec.body ?: "").toRequestBody(JSON_MEDIA))
                } else {
                    get()
                }
            }.build()
        } catch (e: IllegalArgumentException) {
            throw SourceException(message = "源请求无效", kind = SourceException.Kind.PARSE, cause = e)
        }
    }

    private fun allowedTarget(url: HttpUrl): Boolean = PrivateNetworks.allowed(url, localUpstream)

    private fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme == b.scheme && a.host == b.host && a.port == b.port

    private suspend fun awaitSourceCall(call: Call): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

    private suspend fun parseJson(function: String, text: String, ctx: JSONObject): JSONObject? {
        val raw = runtime().parse(function, text, ctx.toString()) ?: return null
        return runCatching { JSONObject(raw) }.getOrElse {
            throw SourceException(message = "JS 解析结果不是对象", kind = SourceException.Kind.PARSE, cause = it)
        }
    }

    private fun resolve(path: String): String {
        val raw = path.trim()
        if (raw.isEmpty() || raw.length > MAX_URL_CHARS) {
            throw SourceException(message = "源地址无效", kind = SourceException.Kind.PARSE)
        }
        val absolute = if (raw.startsWith("http://") || raw.startsWith("https://")) {
            raw
        } else {
            if (upgradeUrl.isEmpty()) {
                throw SourceException(message = "源没有 upstream", kind = SourceException.Kind.JS)
            }
            val base = upgradeUrl.trim().trimEnd('/')
            if (base.length > MAX_URL_CHARS) {
                throw SourceException(message = "源 upstream 无效", kind = SourceException.Kind.JS)
            }
            if (raw.startsWith("/")) base + raw else "$base/$raw"
        }
        if (absolute.length > MAX_URL_CHARS) {
            throw SourceException(message = "源地址过长", kind = SourceException.Kind.PARSE)
        }
        val parsed = absolute.toHttpUrlOrNull()
            ?: throw SourceException(message = "源地址无效", kind = SourceException.Kind.PARSE)
        if (!allowedTarget(parsed)) {
            throw SourceException(message = "源地址不受信任", kind = SourceException.Kind.PARSE)
        }
        val upstreamScheme = upgradeUrl.toHttpUrlOrNull()?.scheme
        if (upstreamScheme == "https" && parsed.scheme != "https") {
            throw SourceException(message = "源地址不允许降级到 HTTP", kind = SourceException.Kind.PARSE)
        }
        return parsed.toString()
    }

    private fun safeScriptHeaders(scriptHeaders: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var total = 0
        for ((rawKey, rawValue) in scriptHeaders) {
            if (out.size >= MAX_SCRIPT_HEADERS) break
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || key.length > MAX_HEADER_NAME_CHARS || !HEADER_NAME.matches(key)) continue
            if (value.isEmpty() || value.length > MAX_HEADER_VALUE_CHARS) continue
            if (value.any { it.code !in 0x20..0x7e }) continue
            if (key.lowercase() in FORBIDDEN_HEADERS) continue
            total += key.length + value.length
            if (total > MAX_HEADER_TOTAL_CHARS) break
            out[key] = value
        }
        return out
    }

    private data class CachedDetail(val item: Item, val episodes: List<Episode>, val at: Long)

    private class MemoryCookieJar : CookieJar {
        private val store = LinkedHashMap<String, MutableList<Cookie>>()
        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (!store.containsKey(url.host) && store.size >= 64) {
                store.keys.firstOrNull()?.let(store::remove)
            }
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
            return list.filter { it.matches(url) }
        }
    }

    companion object {
        private const val DETAIL_TTL_MS = 5 * 60 * 1000L
        private const val MAX_BODY = 8 * 1024 * 1024
        private const val MAX_URL_CHARS = 8 * 1024
        private const val MAX_REDIRECTS = 3
        private val SAFE_REDIRECT_HEADERS = setOf(
            "user-agent", "accept", "accept-encoding", "accept-language",
        )
        private const val MAX_SCRIPT_HEADERS = 64
        private const val MAX_HEADER_NAME_CHARS = 128
        private const val MAX_HEADER_VALUE_CHARS = 4 * 1024
        private const val MAX_HEADER_TOTAL_CHARS = 16 * 1024
        private val HEADER_NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")
        private val FORBIDDEN_HEADERS = setOf(
            "host", "content-length", "transfer-encoding", "connection", "keep-alive",
            "proxy-connection", "upgrade", "te", "trailer", "expect",
        )
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private fun JsMeta.cacheJson(): JSONObject = JSONObject().apply {
            put("api", api)
            put("id", id)
            put("name", name)
            put("version", version)
            put("description", description)
            put("upstream", upstream)
            put("direct_media", directMedia)
            put("capabilities", JSONArray(capabilities.toList()))
            put("has_hero", Cap.HERO in capabilities)
            if (adult) put("adult", true)
            brandJson?.let { put("brand", JSONObject(it.toString())) }
            uiJson?.let { put("ui", JSONObject(it.toString())) }
            authJson?.let { put("auth", JSONObject(it.toString())) }
        }

        /** Restore validated V1 metadata for the exact script SHA without running Rhino. */
        fun decodeMetaCache(record: SourceRecord): JsMeta? {
            if (record.manifestJson.isBlank() || record.packageSha256.isBlank()) return null
            return runCatching {
                val root = JSONObject(record.manifestJson)
                if (root.optInt("v1_cache") != 1) return@runCatching null
                if (!root.optString("script_sha").equals(record.packageSha256, ignoreCase = true)) return@runCatching null
                val metaJson = root.optJSONObject("meta") ?: return@runCatching null
                val meta = JsMeta.from(metaJson)
                if (meta.id.isBlank() || meta.name.isBlank()) null else meta
            }.getOrNull()
        }
    }
}