package cn.freeplayer.mini.core.net

import cn.freeplayer.mini.core.player.MediaCdnDns
import okhttp3.Dns
import okhttp3.HttpUrl
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Loopback / LAN / metadata / documentation address checks for untrusted JS and redirects. */
internal object PrivateNetworks {
    private val NUMERIC_HOST = Regex("^[0-9.]+$")
    private val HEX_HOST = Regex("^0x[0-9a-f]+$")

    fun allowed(url: HttpUrl, allowPrivate: Boolean): Boolean {
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        if (url.scheme != "http" && url.scheme != "https") return false
        if (!allowPrivate && isPrivateHost(url.host)) return false
        return true
    }

    fun isPrivateHost(rawHost: String): Boolean {
        val host = rawHost.trim().trimEnd('.').lowercase()
        if (host.isEmpty()) return true
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
            host.endsWith(".internal") || host.endsWith(".lan") || host.endsWith(".home.arpa")
        ) return true
        if (host.contains(':')) {
            return runCatching {
                val bare = host.removePrefix("[").removeSuffix("]")
                isPrivateAddress(InetAddress.getByName(bare))
            }.getOrDefault(true)
        }
        if (NUMERIC_HOST.matches(host) || HEX_HOST.matches(host)) {
            return runCatching { isPrivateAddress(InetAddress.getByName(host)) }.getOrDefault(true)
        }
        // A single-label hostname resolves through local search domains / mDNS.
        if (!host.contains('.')) return true
        return false
    }

    fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return true
        val b = address.address
        if (b.size == 4) {
            val a = b[0].toInt() and 0xff
            val c = b[1].toInt() and 0xff
            val d = b[2].toInt() and 0xff
            return a == 0 || a == 10 || a == 127 || a >= 224 ||
                (a == 100 && c in 64..127) ||
                (a == 169 && c == 254) ||
                (a == 172 && c in 16..31) ||
                (a == 192 && c == 168) ||
                (a == 192 && c == 0 && d == 0) ||
                (a == 192 && c == 0 && d == 2) ||
                (a == 198 && c in 18..19) ||
                (a == 198 && c == 51 && d == 100) ||
                (a == 203 && c == 0 && d == 113)
        }
        if (b.size == 16) {
            val first = b[0].toInt() and 0xff
            if (first == 0xff) return true
            if ((first and 0xfe) == 0xfc) return true
            if (first == 0xfe && (b[1].toInt() and 0xc0) == 0x80) return true
            if (first == 0xfe && (b[1].toInt() and 0xc0) == 0xc0) return true
            if (first == 0x20 && (b[1].toInt() and 0xff) == 0x01 &&
                (b[2].toInt() and 0xff) == 0x0d && (b[3].toInt() and 0xff) == 0xb8
            ) return true
            if (b.sliceArray(0 until 10).all { it == 0.toByte() } &&
                b[10] == 0xff.toByte() && b[11] == 0xff.toByte()
            ) {
                return isPrivateAddress(InetAddress.getByAddress(b.sliceArray(12 until 16)))
            }
            if (first == 0x64 && (b[1].toInt() and 0xff) == 0xff && (b[2].toInt() and 0xff) == 0x9b &&
                b.sliceArray(3 until 12).all { it == 0.toByte() }
            ) {
                return isPrivateAddress(InetAddress.getByAddress(b.sliceArray(12 until 16)))
            }
        }
        return false
    }
}

/**
 * DNS answers for untrusted source requests must not resolve to a private or
 * link-local target. Public hosts are resolved through China-reachable public
 * resolvers first, then system DNS as a fallback: some Wi-Fi networks return
 * a poisoned/unreachable edge for source API hosts while cellular works.
 */
internal class FilteredDns(private val allowPrivate: () -> Boolean) : Dns {
    private data class Cached(val at: Long, val addresses: List<InetAddress>)

    private val cache = ConcurrentHashMap<String, Cached>()

    override fun lookup(hostname: String): List<InetAddress> {
        if (allowPrivate()) return Dns.SYSTEM.lookup(hostname)
        val host = hostname.trim().trimEnd('.').lowercase()
        val now = System.currentTimeMillis()
        cache[host]?.takeIf { now - it.at in 0 until CACHE_MS }?.let { return it.addresses }
        val merged = LinkedHashMap<String, InetAddress>()
        fun addAll(addresses: List<InetAddress>) {
            for (address in addresses) {
                if (PrivateNetworks.isPrivateAddress(address)) continue
                val key = address.hostAddress ?: continue
                merged.putIfAbsent(key, address)
            }
        }
        val resolvers = listOf("223.5.5.5", "119.29.29.29", "114.114.114.114")
        val queries = resolvers.map { resolver ->
            CompletableFuture.supplyAsync {
                runCatching { MediaCdnDns.queryA(host, resolver, 650) }.getOrDefault(emptyList())
            }
        }
        for (query in queries) {
            runCatching { query.get(850, TimeUnit.MILLISECONDS) }.getOrNull()?.let(::addAll)
        }
        if (merged.isEmpty()) {
            runCatching { addAll(MediaCdnDns.lookupDoh(host)) }
        }
        runCatching { addAll(Dns.SYSTEM.lookup(hostname)) }
        if (merged.isEmpty()) throw UnknownHostException("private address blocked")
        val addresses = merged.values.toList()
        if (cache.size > 128) cache.clear()
        cache[host] = Cached(now, addresses)
        return addresses
    }

    private companion object {
        const val CACHE_MS = 60_000L
    }
}
