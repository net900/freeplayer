package cn.freeplayer.mini.core.net

import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceManifest
import cn.freeplayer.mini.core.model.objects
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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val JSON = "application/json; charset=utf-8"
private const val MAX_BODY = 8 * 1024 * 1024

/**
 * SourceProtocol v1 client. Knows only the envelope, route templates and
 * credentials; every source-specific path comes from its manifest.
 */
class ProtocolClient(
    baseUrl: String,
    private val clientId: String,
    private val http: OkHttpClient,
    routes: Map<String, String> = emptyMap(),
    credentialHeader: String = "",
    credentialPrefix: String = "",
    credentialToken: String = "",
) {
    private val base: HttpUrl = normalizeBase(baseUrl)
    private val routes: Map<String, String> = routes
    private val cookieJar = MemoryCookieJar()
    private val client = http.newBuilder()
        .cookieJar(cookieJar)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val browserAuthClient by lazy {
        http.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    private val timed = java.util.concurrent.ConcurrentHashMap<Int, OkHttpClient>()
    @Volatile private var authHeader = credentialHeader
    @Volatile private var authPrefix = credentialPrefix
    @Volatile private var token = credentialToken
    @Volatile private var routeSourceId = ""

    val baseUrl: String get() = base.toString()

    fun setSourceId(id: String) {
        routeSourceId = id
    }

    fun setCredential(header: String, prefix: String, value: String) {
        authHeader = header
        authPrefix = prefix
        token = value
    }

    fun credentialToken(): String = token

    suspend fun meta(): JSONObject = get("meta", "/v1/meta")

    suspend fun sources(): List<SourceManifest> {
        val path = if (base.encodedPath.isNotEmpty() && base.encodedPath != "/") {
            base.toString()
        } else {
            routePath("sources", "/v1/sources", emptyMap())
        }
        val data = execute(Request.Builder().url(url(path)).get().build(), 20)
        return (data.optJSONArray("sources") ?: data.optJSONObject("data")?.optJSONArray("sources"))
            ?.objects()?.map(SourceManifest::from).orEmpty()
    }

    suspend fun ui(sourceId: String, pages: List<String>): JSONObject =
        get(
            "ui",
            "/v1/${enc(sourceId)}/ui",
            emptyMap(),
            extraHeaders = mapOf("X-Client-Pages" to pages.joinToString(",")),
        )

    suspend fun feed(
        sourceId: String,
        channel: String,
        cursor: String,
        limit: Int,
        refresh: Boolean,
    ): JSONObject = get(
        "feed",
        "/v1/${enc(sourceId)}/feed",
        buildMap {
            if (channel.isNotEmpty()) put("channel", channel)
            if (cursor.isNotEmpty()) put("cursor", cursor)
            if (refresh) put("refresh", "1")
            put("limit", limit.toString())
        },
        timeoutSeconds = 26,
    )

    suspend fun hero(sourceId: String): JSONObject =
        get("hero", "/v1/${enc(sourceId)}/hero", routeVars = mapOf("source_id" to sourceId))

    suspend fun search(sourceId: String, q: String, cursor: String, limit: Int, tabType: Int = 0): JSONObject =
        get(
            "search",
            "/v1/${enc(sourceId)}/search",
            buildMap {
                put("q", q)
                if (cursor.isNotEmpty()) put("cursor", cursor)
                if (tabType > 0) put("tab_type", tabType.toString())
                put("limit", limit.toString())
            },
        )

    suspend fun suggest(sourceId: String, q: String, limit: Int = 10): JSONObject =
        get("suggest", "/v1/${enc(sourceId)}/suggest", mapOf("q" to q, "limit" to limit.toString()))

    suspend fun detail(sourceId: String, itemId: String): JSONObject =
        get(
            "detail",
            "/v1/${enc(sourceId)}/detail/${enc(itemId)}",
            routeVars = mapOf("item_id" to itemId, "source_id" to sourceId),
        )

    suspend fun episodes(sourceId: String, itemId: String, cursor: String = ""): JSONObject =
        get(
            "episodes",
            "/v1/${enc(sourceId)}/episodes/${enc(itemId)}",
            if (cursor.isEmpty()) emptyMap() else mapOf("cursor" to cursor),
            routeVars = mapOf("item_id" to itemId, "source_id" to sourceId),
        )

    internal val isLocalGateway: Boolean
        get() = base.host in listOf("127.0.0.1", "localhost", "::1") && base.username.isEmpty() && base.password.isEmpty()

    internal suspend fun optionalSeriesDetail(sourceId: String, itemId: String): JSONObject = getWorkShelf(
        "detail", "/v1/${enc(sourceId)}/detail/${enc(itemId)}", emptyMap(), emptyMap(), optional = true,
    )

    suspend fun album(sourceId: String, itemId: String, albumId: String = "", optionalWorkShelf: Boolean = false): JSONObject =
        getWorkShelf(
            "album",
            "/v1/${enc(sourceId)}/album/${enc(itemId)}",
            query = if (albumId.isNotBlank()) mapOf("album_id" to albumId) else emptyMap(),
            routeVars = mapOf("item_id" to itemId, "source_id" to sourceId, "album_id" to albumId),
            optional = optionalWorkShelf,
        )

    suspend fun related(sourceId: String, itemId: String, hongguo: Boolean = false, optionalWorkShelf: Boolean = false): JSONObject {
        val usePlan = hongguo || (routes["related"].isNullOrBlank() && !routes["plan"].isNullOrBlank())
        val route = if (usePlan && routes["related"].isNullOrBlank()) "plan" else "related"
        return getWorkShelf(
            route,
            if (usePlan) "/v1/${enc(sourceId)}/plan" else "/v1/${enc(sourceId)}/related/${enc(itemId)}",
            query = if (usePlan) mapOf(
                "item_id" to itemId, "scene" to "10", "from" to "detail_page_more_related", "limit" to "20",
            ) else emptyMap(),
            routeVars = mapOf("item_id" to itemId, "source_id" to sourceId),
            optional = optionalWorkShelf,
        )
    }

    private suspend fun getWorkShelf(
        route: String, path: String, query: Map<String, String>, routeVars: Map<String, String>, optional: Boolean,
    ): JSONObject {
        if (!optional) return get(route, path, query, routeVars = routeVars, preserveRouteQuery = true)
        // For an undeclared shelf use the known local read-only route only; no
        // credentials, redirects, or automatic retries on the compatibility path.
        if (!isLocalGateway) return JSONObject()
        val target = url(path, query)
        val request = Request.Builder().url(target).get()
            .header("Accept", "application/json")
            .header("X-Client-Id", clientId)
            .header("X-Source-Protocol", "1")
            .build()
        val call = browserAuthClient.newCall(request)
        call.timeout().timeout(2, java.util.concurrent.TimeUnit.SECONDS)
        return awaitProtocolCall(call)
    }

    suspend fun play(sourceId: String, request: JSONObject): JSONObject =
        post(
            "play",
            "/v1/${enc(sourceId)}/play",
            request,
            routeVars = mapOf("source_id" to sourceId),
        )

    suspend fun rank(
        sourceId: String,
        type: String,
        sub: String,
        panel: String,
        time: String,
        filter: String,
        cursor: String,
        limit: Int,
    ): JSONObject = get(
        "rank",
        "/v1/${enc(sourceId)}/rank",
        buildMap {
            if (type.isNotEmpty()) put("type", type)
            if (sub.isNotEmpty()) put("sub", sub)
            if (panel.isNotEmpty()) put("panel", panel)
            if (time.isNotEmpty()) put("time", time)
            if (filter.isNotEmpty()) put("filter", filter)
            if (cursor.isNotEmpty()) put("cursor", cursor)
            put("limit", limit.toString())
        },
    )

    /** Read-only evidence for built-in gateways with a partial capability manifest. */
    internal suspend fun probeRankRoute(sourceId: String, metadata: Boolean): Boolean = withContext(Dispatchers.IO) {
        val route = if (metadata) "rank_meta" else "rank"
        val defaultPath = "/v1/${enc(sourceId)}/rank" + if (metadata) "/meta" else ""
        val target = url(routePath(route, defaultPath, emptyMap()), if (metadata) emptyMap() else mapOf("limit" to "20"))
        if (target.scheme != base.scheme || target.host != base.host || target.port != base.port ||
            target.username.isNotEmpty() || target.password.isNotEmpty()
        ) return@withContext false
        val request = Request.Builder().url(target)
            .header("Accept", "application/json")
            .header("X-Client-Id", clientId)
            .header("X-Source-Protocol", "1")
            .build()
        val call = browserAuthClient.newCall(request)
        call.timeout().timeout(2, java.util.concurrent.TimeUnit.SECONDS)
        try {
            val response = awaitProtocolCall(call)
            if (metadata) response.optJSONArray("groups") != null
            else response.optJSONArray("items") != null || response.optJSONArray("list") != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun rankMeta(sourceId: String, type: String, sub: String): JSONObject =
        get(
            "rank_meta",
            "/v1/${enc(sourceId)}/rank/meta",
            buildMap {
                if (type.isNotEmpty()) put("type", type)
                if (sub.isNotEmpty()) put("sub", sub)
            },
        )

    suspend fun newItems(sourceId: String, gender: String, cursor: String, limit: Int): JSONObject =
        get(
            "new",
            "/v1/${enc(sourceId)}/new",
            buildMap {
                if (gender.isNotEmpty()) put("gender", gender)
                if (cursor.isNotEmpty()) put("cursor", cursor)
                put("limit", limit.toString())
            },
        )

    suspend fun category(
        sourceId: String,
        params: Map<String, String>,
        cursor: String,
        limit: Int,
    ): JSONObject = get(
        "category",
        "/v1/${enc(sourceId)}/category",
        buildMap {
            putAll(params.filterValues { it.isNotEmpty() })
            if (cursor.isNotEmpty()) put("cursor", cursor)
            put("limit", limit.toString())
        },
    )

    suspend fun categoryMeta(
        sourceId: String,
        tag: String,
        params: Map<String, String> = emptyMap(),
    ): JSONObject = get(
        "category_meta",
        "/v1/${enc(sourceId)}/category/meta",
        buildMap {
            if (tag.isNotEmpty()) put("type", tag)
            params.forEach { (key, value) -> if (key != "tag" && value.isNotEmpty()) put(key, value) }
        },
    )

    suspend fun calendar(sourceId: String, date: String, cursor: String): JSONObject =
        get(
            "calendar",
            "/v1/${enc(sourceId)}/calendar",
            buildMap {
                if (date.isNotEmpty()) put("date", date)
                if (cursor.isNotEmpty()) put("cursor", cursor)
            },
        )

    suspend fun stats(sourceId: String, ids: List<String>, vid: String): JSONObject =
        get(
            "stats",
            "/v1/${enc(sourceId)}/stats",
            buildMap {
                put("ids", ids.joinToString(","))
                if (vid.isNotEmpty()) put("vid", vid)
            },
            timeoutSeconds = if (vid.isNotEmpty()) 5 else 15,
            cancellable = true,
        )

    suspend fun danmaku(
        sourceId: String,
        itemId: String,
        episodeId: String,
        durationSec: Int,
        offsetSec: Int,
    ): JSONObject = get(
        "danmaku",
        "/v1/${enc(sourceId)}/danmaku",
        buildMap {
            put("item_id", itemId)
            put("episode_id", episodeId)
            if (durationSec > 0) put("duration", durationSec.toString())
            if (offsetSec > 0) put("offset", offsetSec.toString())
        },
    )

    suspend fun sendDanmaku(
        sourceId: String,
        itemId: String,
        episodeId: String,
        text: String,
        offsetSec: Int,
    ): JSONObject = post(
        "danmaku_send",
        "/v1/${enc(sourceId)}/danmaku",
        JSONObject().apply {
            put("item_id", itemId)
            put("episode_id", episodeId)
            put("kind", "danmaku")
            put("text", text)
            put("offset_sec", offsetSec)
        },
    )

    suspend fun comments(
        sourceId: String,
        itemId: String,
        episodeId: String,
        kind: String,
        cursor: String,
        limit: Int,
    ): JSONObject = get(
        "comments",
        "/v1/${enc(sourceId)}/comments",
        buildMap {
            put("item_id", itemId)
            if (episodeId.isNotEmpty()) put("episode_id", episodeId)
            put("kind", kind)
            if (cursor.isNotEmpty()) put("cursor", cursor)
            put("limit", limit.toString())
        },
    )

    suspend fun replies(
        sourceId: String,
        itemId: String,
        episodeId: String,
        kind: String,
        commentId: String,
        cursor: String,
        limit: Int,
    ): JSONObject = get(
        "comments_replies",
        "/v1/${enc(sourceId)}/comments/${enc(commentId)}/replies",
        buildMap {
            put("item_id", itemId)
            if (episodeId.isNotEmpty()) put("episode_id", episodeId)
            put("kind", kind)
            if (cursor.isNotEmpty()) put("cursor", cursor)
            put("limit", limit.toString())
        },
    )

    suspend fun addComment(
        sourceId: String,
        itemId: String,
        episodeId: String,
        kind: String,
        text: String,
        offsetSec: Int,
    ): JSONObject = post(
        "comments_add",
        "/v1/${enc(sourceId)}/comments",
        JSONObject().apply {
            put("item_id", itemId)
            if (episodeId.isNotEmpty()) put("episode_id", episodeId)
            put("kind", kind)
            put("text", text)
            put("offset_sec", offsetSec)
        },
    )

    suspend fun replyComment(
        sourceId: String,
        itemId: String,
        episodeId: String,
        kind: String,
        commentId: String,
        text: String,
    ): JSONObject = post(
        "comments_reply",
        "/v1/${enc(sourceId)}/comments/${enc(commentId)}/reply",
        JSONObject().apply {
            put("item_id", itemId)
            if (episodeId.isNotEmpty()) put("episode_id", episodeId)
            put("kind", kind)
            put("text", text)
        },
    )

    suspend fun deleteComment(sourceId: String, commentId: String, kind: String): JSONObject =
        post(
            "comments_delete",
            "/v1/${enc(sourceId)}/comments/${enc(commentId)}/delete",
            JSONObject().put("kind", kind),
        )

    suspend fun likeComment(
        sourceId: String,
        commentId: String,
        kind: String,
        liked: Boolean,
        itemId: String,
        episodeId: String,
    ): JSONObject = post(
        "comments_like",
        "/v1/${enc(sourceId)}/comments/${enc(commentId)}/like",
        JSONObject().apply {
            put("kind", kind)
            put("liked", liked)
            if (itemId.isNotEmpty()) put("item_id", itemId)
            if (episodeId.isNotEmpty()) put("episode_id", episodeId)
        },
    )

    suspend fun emoticons(sourceId: String): JSONObject =
        get("emoticons", "/v1/${enc(sourceId)}/emoticons")

    suspend fun setLike(sourceId: String, itemId: String, liked: Boolean, episodeId: String): JSONObject =
        post(
            "like",
            "/v1/${enc(sourceId)}/like",
            JSONObject().apply {
                put("item_id", itemId)
                if (episodeId.isNotEmpty()) put("episode_id", episodeId)
                put("liked", liked)
            },
        )

    suspend fun setFavorite(sourceId: String, itemId: String, favorite: Boolean): JSONObject =
        post("favorite", "/v1/${enc(sourceId)}/favorite", JSONObject().put("item_id", itemId).put("favorite", favorite))

    suspend fun setFollow(sourceId: String, itemId: String, followed: Boolean): JSONObject =
        post("follow", "/v1/${enc(sourceId)}/follow", JSONObject().put("item_id", itemId).put("followed", followed))

    suspend fun setReservation(sourceId: String, itemId: String, reserve: Boolean): JSONObject =
        post("reserve", "/v1/${enc(sourceId)}/subscribe", JSONObject().put("item_id", itemId).put("reserve", reserve))

    suspend fun deleteReservations(sourceId: String, itemIds: List<String>, online: Boolean): JSONObject =
        post(
            "reservations_delete",
            "/v1/${enc(sourceId)}/reservations/delete",
            JSONObject().put("item_ids", JSONArray(itemIds)).put("online", online),
        )

    suspend fun loginQr(sourceId: String): JSONObject =
        get("auth_qrcode", "/v1/${enc(sourceId)}/auth/qrcode")

    suspend fun loginQrStatus(sourceId: String, token: String): JSONObject =
        get("auth_qrcode_status", "/v1/${enc(sourceId)}/auth/qrcode/status", mapOf("token" to token))

    suspend fun account(sourceId: String): JSONObject = get("auth_me", "/v1/${enc(sourceId)}/auth/me")

    suspend fun logout(sourceId: String): JSONObject =
        post("auth_logout", "/v1/${enc(sourceId)}/auth/logout", JSONObject())

    suspend fun login(sourceId: String, method: String, fields: Map<String, String>): JSONObject =
        post(
            "auth_login",
            "/v1/${enc(sourceId)}/auth/login",
            JSONObject().apply {
                put("method", method)
                put("fields", JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } })
            },
        )

    suspend fun createSmsLogin(sourceId: String): JSONObject =
        browserAuthRequest("auth_sms_send", "/v1/${enc(sourceId)}/auth/sms/send", create = true)

    suspend fun smsLoginStatus(sourceId: String, sessionId: String): JSONObject =
        browserAuthRequest("auth_sms_status", "/v1/${enc(sourceId)}/auth/sms/status", mapOf("session_id" to sessionId))

    suspend fun browserSmsAccount(sourceId: String): JSONObject =
        browserAuthRequest("auth_me", "/v1/${enc(sourceId)}/auth/me")

    private suspend fun browserAuthRequest(
        route: String,
        defaultPath: String,
        query: Map<String, String> = emptyMap(),
        create: Boolean = false,
    ): JSONObject = withContext(Dispatchers.IO) {
        val target = url(routePath(route, defaultPath, emptyMap()), query)
        // The session handle belongs to this gateway; never send it across origins.
        if (target.scheme != base.scheme || target.host != base.host || target.port != base.port ||
            target.username.isNotEmpty() || target.password.isNotEmpty()
        ) throw SourceException(message = "登录接口必须位于当前网关", kind = SourceException.Kind.PARSE)
        val request = Request.Builder().url(target)
            .header("Accept", "application/json")
            .header("X-Client-Id", clientId)
            .header("X-Source-Protocol", "1")
            .apply { if (create) post("{}".toRequestBody(JSON.toMediaType())) }
            .build()
        val call = browserAuthClient.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching { call.execute().use { decodeResponse(it, readHttpError = true) } })
        }
    }

    suspend fun favorites(sourceId: String, cursor: String, limit: Int): JSONObject =
        paged("favorites", "/v1/${enc(sourceId)}/favorites", cursor, limit)

    suspend fun history(sourceId: String, cursor: String, limit: Int): JSONObject =
        paged("history", "/v1/${enc(sourceId)}/history", cursor, limit)

    suspend fun likes(sourceId: String, cursor: String, limit: Int): JSONObject =
        paged("likes", "/v1/${enc(sourceId)}/likes", cursor, limit)

    suspend fun follows(sourceId: String, cursor: String, limit: Int): JSONObject =
        paged("follows", "/v1/${enc(sourceId)}/follows", cursor, limit)

    suspend fun reservations(sourceId: String, cursor: String, limit: Int, online: Boolean = false): JSONObject =
        get(
            "reservations",
            "/v1/${enc(sourceId)}/reservations",
            buildMap {
                if (cursor.isNotEmpty()) put("cursor", cursor)
                put("limit", limit.toString())
                if (online) put("online", "1")
            },
        )

    suspend fun prefetchFeed(sourceId: String, channel: String): JSONObject =
        get("prefetch", "/v1/${enc(sourceId)}/prefetch", if (channel.isEmpty()) emptyMap() else mapOf("channel" to channel))

    // ---------------------------------------------------------------- internals

    private suspend fun paged(route: String, path: String, cursor: String, limit: Int): JSONObject =
        get(
            route,
            path,
            buildMap {
                if (cursor.isNotEmpty()) put("cursor", cursor)
                put("limit", limit.toString())
            },
        )

    private suspend fun get(
        route: String,
        defaultPath: String,
        query: Map<String, String> = emptyMap(),
        timeoutSeconds: Int = 15,
        extraHeaders: Map<String, String> = emptyMap(),
        routeVars: Map<String, String> = emptyMap(),
        preserveRouteQuery: Boolean = false,
        cancellable: Boolean = true,
    ): JSONObject {
        val path = routePath(route, defaultPath, routeVars)
        val builder = Request.Builder().url(url(path, query, preserveRouteQuery)).get()
        extraHeaders.forEach(builder::header)
        return execute(builder.build(), timeoutSeconds, cancellable)
    }

    private suspend fun post(
        route: String,
        defaultPath: String,
        body: JSONObject,
        routeVars: Map<String, String> = emptyMap(),
    ): JSONObject {
        val path = routePath(route, defaultPath, routeVars)
        val builder = Request.Builder()
            .url(url(path))
            .post(body.toString().toRequestBody(JSON.toMediaType()))
        return execute(builder.build(), 15)
    }

    private suspend fun awaitProtocolCall(call: Call): JSONObject = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                val result = runCatching { response.use { decodeResponse(it) } }
                if (continuation.isActive) {
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            }
        })
    }

    private suspend fun execute(request: Request, timeoutSeconds: Int, cancellable: Boolean = true): JSONObject =
        withContext(Dispatchers.IO) {
            try {
                val prepared = request.newBuilder()
                    .header("Accept", JSON)
                    .header("X-Client-Id", clientId)
                    .apply {
                        if (authHeader.isNotEmpty() && token.isNotEmpty() && sameOrigin(request.url)) {
                            header(authHeader, authPrefix + token)
                        }
                    }
                    .build()
                val call = clientFor(timeoutSeconds).newCall(prepared)
                if (cancellable) awaitProtocolCall(call) else call.execute().use { response ->
                    ensureActive()
                    decodeResponse(response)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw SourceException(message = "请求超时", kind = SourceException.Kind.TIMEOUT, cause = e)
            } catch (e: UnknownHostException) {
                throw SourceException(message = "无法连接服务器", kind = SourceException.Kind.NETWORK, cause = e)
            } catch (e: IOException) {
                throw SourceException(message = e.message ?: "网络错误", kind = SourceException.Kind.NETWORK, cause = e)
            } catch (e: org.json.JSONException) {
                throw SourceException(message = "数据解析失败", kind = SourceException.Kind.PARSE, cause = e)
            }
        }

    private fun decodeResponse(response: Response, readHttpError: Boolean = false): JSONObject {
        fun httpError(): Nothing = throw SourceException(
            code = response.code, message = "HTTP ${response.code}", kind = SourceException.Kind.HTTP,
        )
        if (!response.isSuccessful && !readHttpError) httpError()
        val body = response.body
        val length = body?.contentLength() ?: -1L
        if (length > MAX_BODY) throw SourceException(message = "响应过大", kind = SourceException.Kind.PARSE)
        val buffer = java.io.ByteArrayOutputStream(if (length > 0) length.toInt() else 0)
        body?.byteStream()?.let { input ->
            val chunk = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                if (buffer.size() + read > MAX_BODY) throw SourceException(message = "响应过大", kind = SourceException.Kind.PARSE)
                buffer.write(chunk, 0, read)
            }
        }
        val text = buffer.toString(Charsets.UTF_8.name())
        if (!response.isSuccessful) {
            // Some old cores return their business code with HTTP 4xx/5xx.
            try { parseEnvelope(text) } catch (e: SourceException) { throw e }
            catch (_: org.json.JSONException) { /* Not a protocol envelope. */ }
            httpError()
        }
        return if (text.isBlank()) JSONObject() else parseEnvelope(text)
    }

    private fun clientFor(seconds: Int): OkHttpClient =
        timed.getOrPut(seconds) {
            client.newBuilder()
                .callTimeout(seconds.toLong(), java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }

    private fun parseEnvelope(text: String): JSONObject {
        val root = JSONObject(text)
        if (!root.has("code")) return root
        val code = root.optInt("code", 0)
        if (code != 0) {
            val message = root.optString("message").ifEmpty { "错误码 $code" }
            throw SourceException(message = message, code = code, kind = SourceException.Kind.BUSINESS)
        }
        return root.optJSONObject("data") ?: JSONObject()
    }

    private fun url(path: String, query: Map<String, String>? = null, preserveRouteQuery: Boolean = false): HttpUrl {
        val target = if (path.startsWith("http://") || path.startsWith("https://")) {
            path.toHttpUrlOrNull() ?: throw SourceException(message = "无效地址：$path", kind = SourceException.Kind.PARSE)
        } else {
            base.resolve(path) ?: throw SourceException(message = "无效地址：$path", kind = SourceException.Kind.PARSE)
        }
        if (!sameOrigin(target) || target.username.isNotEmpty() || target.password.isNotEmpty()) {
            throw SourceException(message = "接口必须位于当前网关", kind = SourceException.Kind.PARSE)
        }
        if (query.isNullOrEmpty()) return target
        val builder = target.newBuilder()
        for ((key, value) in query) {
            if (!preserveRouteQuery || key !in target.queryParameterNames) builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    /** Apply a manifest endpoint template, falling back to the protocol default. */
    private fun routePath(route: String, defaultPath: String, vars: Map<String, String>): String {
        var template = routes[route]
        if (template.isNullOrBlank()) {
            // Protocol default, with the same placeholder expansion so callers
            // can pass ids uniformly.
            template = defaultPath
        }
        var result: String = template!!
        if (routeSourceId.isNotEmpty()) {
            result = result.replace("{source_id}", enc(routeSourceId))
            // Some gateway manifests use the protocol's short alias; without
            // this, /detail can 404 while /feed still works.
            result = result.replace("{sid}", enc(routeSourceId))
        }
        vars.forEach { (key, value) -> result = result.replace("{$key}", enc(value)) }
        return result
    }

    private fun enc(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun sameOrigin(url: HttpUrl): Boolean =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port

    private class MemoryCookieJar : CookieJar {
        private val store = LinkedHashMap<String, MutableList<Cookie>>()
        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (!store.containsKey(url.host) && store.size >= 64) {
                store.keys.firstOrNull()?.let(store::remove)
            }
            val list = store.getOrPut(url.host) { mutableListOf() }
            for (cookie in cookies) {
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
}

private fun normalizeBase(raw: String): HttpUrl {
    var value = raw.trim()
    if (!value.startsWith("http://") && !value.startsWith("https://")) value = "https://$value"
    val parsed = value.trimEnd('/').toHttpUrlOrNull()
        ?: throw SourceException(message = "无效的源地址", kind = SourceException.Kind.PARSE)
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
        parsed.query != null || parsed.fragment != null
    ) {
        throw SourceException(message = "无效的源地址", kind = SourceException.Kind.PARSE)
    }
    return parsed
}