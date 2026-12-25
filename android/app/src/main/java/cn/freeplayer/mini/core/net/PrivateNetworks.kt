package cn.freeplayer.mini.core.net

import okhttp3.Dns
import okhttp3.HttpUrl
import java.net.InetAddress
import java.net.UnknownHostException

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

/** DNS answers for untrusted source requests must not resolve to a private/link-local target. */
internal class FilteredDns(private val allowPrivate: () -> Boolean) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val resolved = Dns.SYSTEM.lookup(hostname)
        if (allowPrivate()) return resolved
        val safe = resolved.filter { !PrivateNetworks.isPrivateAddress(it) }
        if (safe.isEmpty()) throw UnknownHostException("private address blocked")
        return safe
    }
}
