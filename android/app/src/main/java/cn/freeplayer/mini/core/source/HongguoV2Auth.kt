package cn.freeplayer.mini.core.source

import android.content.Context
import cn.freeplayer.mini.core.model.LoginQr
import cn.freeplayer.mini.core.model.SmsLoginSession
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.net.BodyTooLargeException
import cn.freeplayer.mini.core.net.readTextBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class V2AuthSession(
    val cookie: String,
    val token: String,
    val userId: String,
    val userName: String,
    val avatar: String,
)

data class V2AuthCandidate(
    val cookie: String,
    val token: String = "",
    val userId: String = "",
    val userName: String = "",
    val avatar: String = "",
)

data class V2QrPoll(
    val status: String,
    val description: String,
    val candidate: V2AuthCandidate? = null,
)

data class V2BrowserPoll(
    val status: String,
    val description: String,
    val candidate: V2AuthCandidate? = null,
    val userId: String = "",
    val userName: String = "",
    val avatar: String = "",
)

/**
 * Host-owned Hongguo account transport for the V2 source. It implements the
 * same official passport QR/SMS and hglogin browser-session flows as the old
 * gateway, but keeps every credential inside the host and only hands the JS
 * engine a host-sanitized Cookie/x-tt-token for signed account requests.
 */
class HongguoV2Auth(context: Context, shared: OkHttpClient) {
    private val prefs = context.getSharedPreferences("hongguo_v2_auth", Context.MODE_PRIVATE)
    private val lock = Any()
    private val http = shared.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val qrAttempts = LinkedHashMap<String, QrAttempt>()
    private val smsPending = HashMap<String, CookieSet>()

    private class CookieSet {
        private val byDomain = LinkedHashMap<String, LinkedHashMap<String, String>>()

        fun capture(response: Response) {
            val host = response.request.url.host.lowercase()
            for (raw in response.headers("Set-Cookie")) {
                val first = raw.substringBefore(';')
                val eq = first.indexOf('=')
                if (eq <= 0) continue
                val name = first.substring(0, eq).trim()
                val value = first.substring(eq + 1).trim()
                if (!validCookieToken(name) || !validHeaderToken(value)) continue
                val domainAttr = raw.split(';').drop(1)
                    .firstOrNull { it.trim().startsWith("domain=", ignoreCase = true) }
                    ?.substringAfter('=')?.trim()?.lowercase()
                val key = HongguoQrPolicy.cookieDomainKey(host, domainAttr) ?: continue
                byDomain.getOrPut(key) { LinkedHashMap() }[name] = value
            }
        }

        fun header(host: String): String {
            val map = byDomain[HongguoQrPolicy.hostKey(host)] ?: return ""
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun value(host: String, name: String): String =
            byDomain[HongguoQrPolicy.hostKey(host)]?.get(name).orEmpty()

        fun all(): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (map in byDomain.values) for ((k, v) in map) if (out[k].isNullOrEmpty()) out[k] = v
            return out
        }
    }

    private class QrAttempt(
        var token: String,
        val cookies: CookieSet,
        var candidate: V2AuthCandidate? = null,
    )

    private class QrExpired : Exception("二维码已失效")

    fun session(): V2AuthSession? = synchronized(lock) {
        val raw = prefs.getString(KEY_SESSION, null) ?: return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val cookie = str(obj, "cookie").replace(CONTROL, "").trim()
        val token = str(obj, "token").trim()
        if (cookie.isEmpty() && token.isEmpty()) return null
        V2AuthSession(cookie, token, str(obj, "user_id"), str(obj, "user_name"), str(obj, "avatar"))
    }

    fun saveSession(session: V2AuthSession) = synchronized(lock) {
        prefs.edit().putString(
            KEY_SESSION,
            JSONObject().put("cookie", session.cookie).put("token", session.token)
                .put("user_id", session.userId).put("user_name", session.userName)
                .put("avatar", session.avatar).toString(),
        ).apply()
    }

    fun clearSession() = synchronized(lock) {
        prefs.edit().remove(KEY_SESSION).apply()
        qrAttempts.clear()
        smsPending.clear()
    }

    fun device(): JSONObject? = synchronized(lock) {
        prefs.getString(KEY_DEVICE, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    fun saveDevice(device: JSONObject) = synchronized(lock) {
        prefs.edit().putString(KEY_DEVICE, device.toString()).apply()
    }

    // ------------------------------------------------------------------ QR

    suspend fun createQr(): LoginQr = withContext(Dispatchers.IO) {
        val cookies = CookieSet()
        val data = passportGet(cookies, "get_qrcode", null)
        val token = str(data, "token")
        val image = str(data, "qrcode")
        if (token.isEmpty() || image.isEmpty()) throw authError("扫码登录服务没有返回有效二维码，请刷新")
        val id = UUID.randomUUID().toString().replace("-", "")
        synchronized(lock) {
            qrAttempts[id] = QrAttempt(token, cookies)
            while (qrAttempts.size > 8) {
                val oldest = qrAttempts.keys.firstOrNull() ?: break
                qrAttempts.remove(oldest)
            }
        }
        LoginQr(
            token = id,
            image = if (image.startsWith("data:", true) || image.startsWith("http", true)) image
            else "data:image/png;base64,$image",
            expireAt = qrExpiry(longOf(data, "expire_time")),
            copywriting = copywriting(str(data, "copywriting")),
        )
    }

    suspend fun pollQr(token: String): V2QrPoll = withContext(Dispatchers.IO) {
        val attempt = synchronized(lock) { qrAttempts[token] } ?: return@withContext V2QrPoll("expired", "二维码已过期")
        val data = try {
            passportGet(attempt.cookies, "check_qrconnect", attempt.token)
        } catch (_: QrExpired) {
            synchronized(lock) { qrAttempts.remove(token) }
            return@withContext V2QrPoll("expired", "二维码已过期")
        } catch (e: Exception) {
            throw authError(e.message ?: "扫码登录服务连接失败，请稍后重试")
        }
        val status = HongguoQrPolicy.normalizeStatus(str(data, "status"))
        when (status) {
            "1", "new" -> V2QrPoll("new", "等待扫码…")
            "2", "scanned" -> V2QrPoll("scanned", "已扫码，请在手机上确认")
            "4" -> {
                val next = str(data, "token")
                if (next.isNotEmpty()) attempt.token = next
                V2QrPoll("expired", "二维码已刷新，请重新获取")
            }
            "5", "expired" -> {
                synchronized(lock) { qrAttempts.remove(token) }
                V2QrPoll("expired", "二维码已过期")
            }
            "6", "cancelled", "canceled", "rejected", "refused", "refuse" -> {
                synchronized(lock) { qrAttempts.remove(token) }
                V2QrPoll("cancelled", "已取消登录")
            }
            "3", "confirmed" -> {
                attempt.candidate?.let { cached ->
                    synchronized(lock) { qrAttempts.remove(token) }
                    return@withContext V2QrPoll("confirmed", "登录成功", cached)
                }
                val candidate = try {
                    collectQrCredentials(attempt, str(data, "redirect_url"))
                } catch (e: Exception) {
                    synchronized(lock) { qrAttempts.remove(token) }
                    return@withContext V2QrPoll("failed", e.message ?: "登录确认失败，请刷新二维码")
                }
                attempt.candidate = candidate
                synchronized(lock) { qrAttempts.remove(token) }
                V2QrPoll("confirmed", "登录成功", candidate)
            }
            else -> {
                val detail = status.takeIf { it.isNotEmpty() }?.let { "（$it）" }.orEmpty()
                V2QrPoll("failed", "扫码登录状态异常$detail，请刷新二维码")
            }
        }
    }

    private fun collectQrCredentials(attempt: QrAttempt, redirect: String): V2AuthCandidate {
        var xToken = ""
        var redirectError = ""
        if (redirect.isNotBlank()) {
            val resolved = resolveTrustedQrUrl(redirect)
            if (resolved == null) {
                redirectError = "扫码登录的授权地址无效"
            } else {
                var target: okhttp3.HttpUrl = resolved
                var hops = 0
                while (true) {
                    if (hops++ >= 6) {
                        redirectError = "登录确认跳转次数过多"
                        break
                    }
                    val host = target.host
                    val request = Request.Builder().url(target)
                        .header("User-Agent", PASSPORT_UA)
                        .header("Referer", PASSPORT_BASE + "/")
                        .header("Accept", "application/json, text/javascript, */*")
                        .apply { val cookie = attempt.cookies.header(host); if (cookie.isNotEmpty()) header("Cookie", cookie) }
                        .get().build()
                    var location: String? = null
                    try {
                        http.newCall(request).execute().use { response ->
                            attempt.cookies.capture(response)
                            response.header("x-tt-token")?.takeIf(::validHeaderToken)?.let { xToken = it }
                            val code = response.code
                            if (code in 300..399) {
                                val next = response.header("Location")
                                if (next.isNullOrBlank()) {
                                    redirectError = "登录确认跳转无效"
                                } else {
                                    location = next
                                }
                            } else if (code != 200) {
                                redirectError = "登录确认失败（HTTP $code）"
                            }
                        }
                    } catch (_: Exception) {
                        redirectError = "暂时无法连接扫码登录服务，请稍后重试"
                        break
                    }
                    if (redirectError.isNotEmpty()) break
                    if (location != null) {
                        val next = resolveTrustedQrUrl(location, target)
                        if (next == null) {
                            redirectError = "登录确认跳转无效"
                            break
                        }
                        target = next
                    } else {
                        break
                    }
                }
            }
        }
        return runCatching { buildQrCandidate(attempt.cookies, xToken) }.getOrElse { error ->
            throw authError(redirectError.ifEmpty { error.message ?: "官网尚未下发登录态，请重新登录" })
        }
    }

    private fun buildQrCandidate(cookies: CookieSet, xToken: String): V2AuthCandidate {
        val all = cookies.all()
        val names = AUTH_COOKIE_NAMES.filter { all[it]?.let(::validHeaderToken) == true }.sorted()
        val hasSession = names.any { it in SESSION_COOKIE_NAMES }
        val token = xToken.ifBlank { HongguoQrPolicy.tokenFromCookie(all) }
        if (token.isEmpty() && !hasSession) throw authError("官网尚未下发登录态，请重新登录")
        val header = names.joinToString("; ") { "$it=${all[it]}" }
        return V2AuthCandidate(header, token)
    }

    private fun resolveTrustedQrUrl(raw: String, base: okhttp3.HttpUrl? = null): okhttp3.HttpUrl? {
        val baseUrl = base ?: (PASSPORT_BASE + "/").toHttpUrlOrNull() ?: return null
        val candidate = baseUrl.resolve(raw.trim()) ?: return null
        if (candidate.scheme != "https" || candidate.port != 443 ||
            candidate.username.isNotEmpty() || candidate.password.isNotEmpty()) return null
        if (!HongguoQrPolicy.isTrustedHost(candidate.host)) return null
        return candidate
    }

    private fun passportGet(cookies: CookieSet, endpoint: String, token: String?): JSONObject {
        val base = "$PASSPORT_BASE/passport/web/$endpoint/".toHttpUrlOrNull() ?: throw authError("扫码登录服务地址无效")
        val url = base.newBuilder()
            .addQueryParameter("aid", PASSPORT_AID)
            .addQueryParameter("next", PASSPORT_BASE + "/")
            .addQueryParameter("language", "zh")
            .addQueryParameter("is_from_ttaccountsdk", "1")
            .addQueryParameter("passport_jssdk_version", "3.4.10")
            .addQueryParameter("passport_jssdk_type", "normal")
            .addQueryParameter("account_sdk_source", "web")
            .apply { if (!token.isNullOrEmpty()) addQueryParameter("token", token) }
            .build()
        val csrf = cookies.value("hongguoduanju.com", "passport_csrf_token")
        val request = Request.Builder().url(url)
            .header("User-Agent", PASSPORT_UA)
            .header("Origin", PASSPORT_BASE)
            .header("Referer", PASSPORT_BASE + "/")
            .header("Accept", "application/json, text/javascript")
            .apply {
                val cookie = cookies.header("hongguoduanju.com")
                if (cookie.isNotEmpty()) header("Cookie", cookie)
                if (csrf.isNotEmpty()) header("x-tt-passport-csrf-token", csrf)
            }
            .get().build()
        http.newCall(request).execute().use { response ->
            cookies.capture(response)
            if (response.code != 200) throw authError("扫码登录服务暂时不可用，请稍后重试")
            val raw = try {
                response.body?.readTextBounded(2L * 1024 * 1024).orEmpty()
            } catch (_: BodyTooLargeException) {
                throw authError("扫码登录服务返回异常，请刷新二维码")
            } catch (_: java.io.IOException) {
                throw authError("扫码登录服务暂时不可用，请稍后重试")
            }
            val top = runCatching { JSONObject(raw) }.getOrNull()
                ?: throw authError("扫码登录服务返回异常，请刷新二维码")
            val data = top.optJSONObject("data") ?: throw authError("扫码登录服务返回异常，请刷新二维码")
            val captcha = data.opt("captcha")
            if (captcha != null && captcha != JSONObject.NULL && captcha != false && captcha.toString().isNotEmpty()) {
                throw authError("官网要求额外安全验证，请稍后刷新二维码")
            }
            val code = intOf(data, "error_code").takeIf { it != 0 } ?: intOf(top, "code")
            when (code) {
                0 -> return data
                2035 -> throw QrExpired()
                else -> throw authError("官网暂时无法完成扫码登录（错误码 $code），请刷新二维码")
            }
        }
    }

    private fun qrExpiry(v: Long): Long {
        val nowSec = System.currentTimeMillis() / 1000
        return when {
            v > 1_000_000_000 -> v
            v > 0 -> nowSec + v.coerceAtMost(600)
            else -> nowSec + 180
        }
    }

    private fun copywriting(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching { JSONObject(raw).optString("desc") }.getOrNull()?.takeIf { it.isNotBlank() } ?: raw
    }

    // ------------------------------------------------------------ browser login

    suspend fun createBrowserSession(): SmsLoginSession = withContext(Dispatchers.IO) {
        // The return URL is only a foreground hint; never put the bearer session id in it.
        val body = JSONObject().put("return_url", "freeplayer://login").toString()
        val request = Request.Builder().url("$HGLOGIN_BASE/api/session")
            .header("Accept", "application/json")
            .header("User-Agent", "FreePlayer")
            .post(body.toRequestBody(JSON_MEDIA)).build()
        val obj = hgLoginJson(request, "创建浏览器登录会话失败")
        val sessionId = str(obj, "session_id")
        val loginUrl = str(obj, "login_url")
        if (sessionId.isEmpty() || loginUrl.isEmpty()) throw authError("登录服务没有返回有效会话")
        SmsLoginSession(
            sessionId = sessionId,
            loginUrl = loginUrl,
            status = str(obj, "status").ifEmpty { "new" },
            expireAt = longOf(obj, "expire_at"),
        )
    }

    suspend fun pollBrowser(sessionId: String): V2BrowserPoll = withContext(Dispatchers.IO) {
        val id = sessionId.trim()
        if (id.isEmpty() || id.length > 512 || id.any { it <= ' ' || it > '~' || it == '/' || it == '\\' }) {
            throw authError("缺少登录会话")
        }
        val base = "$HGLOGIN_BASE/api/session/".toHttpUrlOrNull() ?: throw authError("登录服务不可用")
        val request = Request.Builder().url(base.newBuilder().addPathSegment(id).build())
            .header("Accept", "application/json").header("User-Agent", "FreePlayer").get().build()
        val obj = hgLoginJson(request, "查询浏览器登录会话失败")
        val status = str(obj, "status")
        val description = str(obj, "description").ifBlank { str(obj, "error") }
        val user = obj.optJSONObject("user")
        val userId = user?.let { str(it, "user_id") }.orEmpty()
        val userName = user?.let { str(it, "user_name") }.orEmpty()
        val avatar = user?.let { str(it, "avatar") }.orEmpty()
        if (status != "confirmed") {
            return@withContext V2BrowserPoll(status, description, userId = userId, userName = userName, avatar = avatar)
        }
        var cookie = str(obj, "cookie_header").ifBlank { str(obj, "cookie") }
        if (cookie.isBlank()) {
            val list = obj.optJSONArray("cookies") ?: JSONArray()
            val parts = ArrayList<String>()
            for (i in 0 until list.length()) {
                val c = list.optJSONObject(i) ?: continue
                val name = str(c, "name").trim()
                val value = str(c, "value").trim()
                if (validCookieToken(name) && validHeaderToken(value)) parts += "$name=$value"
            }
            cookie = parts.joinToString("; ")
        }
        cookie = sanitizeCookieHeader(cookie)
        if (cookie.isEmpty()) throw authError("登录成功但登录服务未返回 Cookie")
        V2BrowserPoll(
            "confirmed", description, V2AuthCandidate(cookie = cookie, userId = userId, userName = userName, avatar = avatar),
            userId = userId, userName = userName, avatar = avatar,
        )
    }

    private fun hgLoginJson(request: Request, label: String): JSONObject {
        val raw = try {
            http.newCall(request).execute().use { response ->
                if (response.code !in 200..299) throw authError("$label（HTTP ${response.code}）")
                response.body?.readTextBounded(1024L * 1024).orEmpty()
            }
        } catch (e: SourceException) {
            throw e
        } catch (_: BodyTooLargeException) {
            throw authError("$label：响应过大")
        } catch (_: Exception) {
            throw authError("$label，请稍后重试")
        }
        return runCatching { JSONObject(raw) }.getOrNull() ?: throw authError("$label：响应格式异常")
    }

    // ----------------------------------------------------------- SMS web passport

    suspend fun sendSmsCode(mobile: String): String = withContext(Dispatchers.IO) {
        val digits = normalizeMobile(mobile) ?: throw authError("请输入 11 位手机号")
        val cookies = synchronized(lock) { smsPending.getOrPut(digits) { CookieSet() } }
        val form = FormBody.Builder()
            .add("mix_mode", "1")
            .add("mobile", encodeWebMobile(digits))
            .add("type", "3731")
            .add("is6Digits", "1")
            .add("fixed_mix_mode", "1")
            .build()
        val top = webPassportPost("/passport/web/send_code/", form, cookies)
        val data = top.optJSONObject("data") ?: JSONObject()
        str(data, "description").ifBlank { str(top, "message") }.takeIf { it.isNotBlank() && it != "success" && it != "SUCCESS" }
            ?: "验证码已发送"
    }

    suspend fun smsLogin(mobile: String, code: String): V2AuthCandidate = withContext(Dispatchers.IO) {
        val digits = normalizeMobile(mobile) ?: throw authError("请输入 11 位手机号")
        val trimmed = code.trim()
        if (!Regex("[0-9]{4,6}").matches(trimmed)) throw authError("请输入短信验证码")
        val cookies = synchronized(lock) { smsPending[digits] ?: CookieSet() }
        val form = FormBody.Builder()
            .add("mix_mode", "1")
            .add("mobile", encodeWebMobile(digits))
            .add("code", encodeCode(trimmed))
            .add("type", "3731")
            .add("fixed_mix_mode", "1")
            .build()
        val top = webPassportPost("/passport/web/sms_login/", form, cookies)
        val data = top.optJSONObject("data") ?: throw authError("网页端未返回账号数据")
        val all = cookies.all()
        val names = AUTH_COOKIE_NAMES.filter { all[it]?.let(::validHeaderToken) == true }.sorted()
        val hasSession = names.any { it in SESSION_COOKIE_NAMES }
        if (!hasSession) throw authError("登录成功但上游未下发会话 Cookie")
        synchronized(lock) { smsPending.remove(digits) }
        val user = data.optJSONObject("user") ?: data
        V2AuthCandidate(
            cookie = names.joinToString("; ") { "$it=${all[it]}" },
            userId = firstNonBlank(str(user, "user_id_str"), str(user, "user_id"), str(user, "uid")),
            userName = firstNonBlank(str(user, "screen_name"), str(user, "name"), str(user, "user_name")),
            avatar = firstNonBlank(str(user, "avatar_url"), str(user, "avatar_thumb"), str(user, "avatar_larger"), str(user, "avatar")),
        )
    }

    private fun webPassportPost(path: String, form: FormBody, cookies: CookieSet): JSONObject {
        val base = ("$PASSPORT_BASE$path").toHttpUrlOrNull() ?: throw authError("登录服务地址无效")
        val trace = String.format("%08x", (System.nanoTime() and 0xffffffffL))
        val url = base.newBuilder()
            .addQueryParameter("passport_jssdk_version", "2.4.13")
            .addQueryParameter("passport_jssdk_type", "normal")
            .addQueryParameter("is_from_ttaccountsdk", "1")
            .addQueryParameter("aid", PASSPORT_AID)
            .addQueryParameter("language", "zh")
            .addQueryParameter("account_sdk_source", "web")
            .addQueryParameter("p_js_v", "2.4.13")
            .addQueryParameter("p_js_t", "pro")
            .addQueryParameter("p_zt", "3.3.5")
            .addQueryParameter("p_ver", "1.0.29")
            .addQueryParameter("request_host", PASSPORT_BASE)
            .addQueryParameter("p_bd", "1.0.1.20")
            .addQueryParameter("biz_trace_id", trace)
            .build()
        val cookie = cookies.header("hongguoduanju.com")
        val request = Request.Builder().url(url)
            .header("User-Agent", WEB_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", PASSPORT_BASE)
            .header("Referer", PASSPORT_BASE + "/")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }
            .post(form).build()
        val raw = try {
            http.newCall(request).execute().use { response ->
                cookies.capture(response)
                if (response.code !in 200..299) throw authError("登录服务暂时不可用（HTTP ${response.code}）")
                response.body?.readTextBounded(1024L * 1024).orEmpty()
            }
        } catch (e: SourceException) {
            throw e
        } catch (_: BodyTooLargeException) {
            throw authError("登录服务响应过大")
        } catch (_: Exception) {
            throw authError("无法连接登录服务，请稍后重试")
        }
        val top = runCatching { JSONObject(raw) }.getOrNull()
            ?: throw authError("登录服务返回格式异常")
        val message = str(top, "message")
        if (message.isNotEmpty() && message != "success" && message != "SUCCESS") throw authError(message)
        val data = top.optJSONObject("data")
        val code = data?.let { intOf(it, "error_code") } ?: 0
        if (code != 0) {
            val detail = data?.let { firstNonBlank(str(it, "description"), str(it, "message")) }.orEmpty()
            if (code == 1203) throw authError("错误次数过多，请在红果短剧 App 获取验证码后填入")
            throw authError(detail.ifEmpty { "登录失败（错误码 $code）" })
        }
        return top
    }

    private fun encodeWebMobile(digits: String): String {
        val raw = "+86 $digits".toByteArray(Charsets.UTF_8)
        for (i in raw.indices) raw[i] = (raw[i].toInt() xor 0x05).toByte()
        return raw.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun encodeCode(code: String): String {
        val raw = code.toByteArray(Charsets.UTF_8)
        for (i in raw.indices) raw[i] = (raw[i].toInt() xor 0x05).toByte()
        return raw.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun normalizeMobile(mobile: String): String? {
        var digits = mobile.filter { it in '0'..'9' }.trimStart('0')
        if (digits.startsWith("86") && digits.length == 13) digits = digits.substring(2)
        return digits.takeIf { it.length == 11 }
    }

    private fun sanitizeCookieHeader(raw: String): String {
        val parts = raw.replace(CONTROL, "").split(';')
        val out = ArrayList<String>()
        for (part in parts) {
            val text = part.trim()
            if (text.isEmpty()) continue
            val eq = text.indexOf('=')
            if (eq <= 0) continue
            val name = text.substring(0, eq).trim()
            val value = text.substring(eq + 1).trim()
            if (!validCookieToken(name) || !validHeaderToken(value)) continue
            out += "$name=$value"
        }
        val joined = out.joinToString("; ")
        return if (joined.length > 8192) "" else joined
    }

    private fun authError(message: String): SourceException =
        SourceException(message, kind = SourceException.Kind.BUSINESS)

    private companion object {
        const val KEY_SESSION = "session_hongguo_v2"
        const val KEY_DEVICE = "device_hongguo_v2"
        const val PASSPORT_BASE = "https://hongguoduanju.com"
        const val PASSPORT_AID = "513755"
        const val HGLOGIN_BASE = "https://hglogin.8a5.cn"
        const val PASSPORT_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val JSON_MEDIA = "application/json".toMediaType()
        val CONTROL = Regex("[\\r\\n\\u0000-\\u001f\\u007f]")
        val SESSION_COOKIE_NAMES = setOf(
            "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "sid_ucp_v1", "ssid_ucp_v1", "tt_sessionid",
        )
        val AUTH_COOKIE_NAMES = setOf(
            "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "sid_ucp_v1", "ssid_ucp_v1", "tt_sessionid",
            "uid_tt", "uid_tt_ss", "passport_csrf_token", "passport_auth_status", "passport_auth_status_ss",
        )

        fun str(obj: JSONObject, key: String): String = HongguoQrPolicy.text(obj, key)
        fun longOf(obj: JSONObject, key: String): Long = when (val v = obj.opt(key)) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: 0L
            else -> 0L
        }
        fun intOf(obj: JSONObject, key: String): Int = when (val v = obj.opt(key)) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: 0
            else -> 0
        }
        fun firstNonBlank(vararg values: String): String = values.firstOrNull { it.isNotBlank() }.orEmpty()
        fun validHeaderToken(v: String): Boolean =
            v.isNotEmpty() && v.length <= 8192 && v.all { it > ' ' && it <= '~' && it != ';' }
        fun validCookieToken(name: String): Boolean =
            name.isNotEmpty() && name.length <= 128 && name.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }
}

/** Pure QR-login rules shared by the host auth transport and unit tests. */
internal object HongguoQrPolicy {
    fun text(obj: JSONObject, key: String): String = when (val value = obj.opt(key)) {
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> ""
    }

    fun normalizeStatus(raw: String): String = raw.trim().lowercase()

    fun isTrustedHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        return h == "hongguoduanju.com" || h.endsWith(".hongguoduanju.com") ||
            h == "snssdk.com" || h.endsWith(".snssdk.com") ||
            h == "fqnovel.com" || h.endsWith(".fqnovel.com")
    }

    fun hostKey(host: String): String {
        val h = host.trim().trimEnd('.').lowercase()
        return when {
            h == "hongguoduanju.com" || h.endsWith(".hongguoduanju.com") -> "hongguoduanju.com"
            h == "security.snssdk.com" -> "security.snssdk.com"
            else -> h
        }
    }

    fun cookieDomainKey(host: String, domainAttr: String?): String? {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.isEmpty()) return null
        val attr = domainAttr?.trim()?.trimStart('.')?.trimEnd('.')?.lowercase().orEmpty()
        if (attr.isEmpty()) return hostKey(h)
        val hostMatches = h == attr || h.endsWith(".$attr")
        if (!hostMatches) return null
        return when {
            attr == "hongguoduanju.com" || attr.endsWith(".hongguoduanju.com") -> "hongguoduanju.com"
            attr == "snssdk.com" || attr == "security.snssdk.com" -> "security.snssdk.com"
            attr.endsWith(".snssdk.com") -> attr
            else -> h
        }
    }

    fun tokenFromCookie(all: Map<String, String>): String {
        for (name in listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard")) {
            val value = all[name]?.trim().orEmpty()
            if (value.isNotEmpty()) return value
        }
        return ""
    }
}
