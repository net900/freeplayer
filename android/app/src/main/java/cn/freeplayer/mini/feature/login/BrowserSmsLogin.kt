package cn.freeplayer.mini.feature.login

import cn.freeplayer.mini.core.model.SourceException
import java.net.URI

internal object BrowserSmsLogin {
    const val POLL_INTERVAL_MS = 1_500L
    private const val MAX_SESSION_MS = 15 * 60_000L
    private const val DEFAULT_SESSION_MS = 5 * 60_000L

    // Don't let a gateway hand Android an intent, an app link with userinfo, or a local address.
    fun safeUrl(value: String): String? {
        if (value.any { it == '\\' || it.isWhitespace() || it.isISOControl() }) return null
        val url = runCatching { URI(value) }.getOrNull() ?: return null
        if (!url.scheme.equals("https", ignoreCase = true) || url.rawUserInfo != null) return null
        if (url.port != -1 && url.port != 443) return null
        val host = url.host?.lowercase() ?: return null
        val suffix = host.substringAfterLast('.')
        if ('.' !in host || suffix.none { it in 'a'..'z' } ||
            suffix in setOf("local", "localhost", "internal", "lan", "home")
        ) return null
        return url.toASCIIString()
    }

    fun epochMillis(expireAt: Long): Long = when {
        expireAt <= 0 -> 0
        expireAt < 10_000_000_000L -> expireAt * 1_000L
        else -> expireAt
    }

    fun sessionDuration(expireAt: Long, now: Long): Long =
        if (expireAt <= 0) DEFAULT_SESSION_MS else (epochMillis(expireAt) - now).coerceIn(0, MAX_SESSION_MS)

    fun isOldGateway(error: Throwable): Boolean = error is SourceException && (
        error.code in setOf(40001, 50100, 40400, 40410) ||
            (error.kind == SourceException.Kind.HTTP && error.code in setOf(404, 405, 501))
        )

    // Query, path, fragment and extras are never consulted; a callback is a foreground hint only.
    fun isReturn(action: String?, scheme: String?, authority: String?): Boolean =
        action == "android.intent.action.VIEW" && scheme == "freeplayer" && authority == "login"
}
