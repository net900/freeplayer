package cn.freeplayer.mini.core.player

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Host-owned media headers for artwork, previews and HLS requests, mirroring
 * iOS `MediaRequestPolicy`: only hosts in the active source's declared media
 * domains or origins receive the manifest's `media_headers` (Referer/Origin/UA).
 */
internal object MediaRequestPolicy {
    private val lock = Any()
    private var headers: Map<String, String> = emptyMap()
    private var domains: Set<String> = emptySet()

    fun configure(mediaHeaders: Map<String, String>, mediaDomains: Collection<String>) {
        val resolvedHeaders = LinkedHashMap<String, String>()
        for ((name, value) in mediaHeaders) {
            if (!validName(name) || !validValue(value)) continue
            resolvedHeaders[name] = value
        }
        val resolvedDomains = LinkedHashSet<String>()
        for (raw in mediaDomains) {
            val host = raw.trim().trim('.').lowercase(Locale.ROOT)
            if (host.isNotEmpty() && host.length <= 253 && '.' in host) resolvedDomains.add(host)
        }
        synchronized(lock) {
            headers = resolvedHeaders
            domains = resolvedDomains
        }
    }

    fun clear() = configure(emptyMap(), emptyList())

    fun headersFor(rawUrl: String): Map<String, String> {
        val host = rawUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return emptyMap()
        synchronized(lock) {
            if (headers.isEmpty() || domains.isEmpty()) return emptyMap()
            val matches = domains.any { domain -> host == domain || host.endsWith(".$domain") }
            return if (matches) headers else emptyMap()
        }
    }

    private fun validName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 128 && name.all {
            it.isLetterOrDigit() || it in "!#$%&'*+-.^_`|~"
        }

    private fun validValue(value: String): Boolean =
        value.length <= 2048 && value.all { it in ' '..'~' }
}
