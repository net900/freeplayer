package cn.freeplayer.mini.core.player

import cn.freeplayer.mini.core.net.PrivateNetworks
import okhttp3.Dns
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Some CDNs geo-steer by resolver. Wi-Fi stubs often return edges that see a
 * different client IP than the play API, and those edges answer 403 while
 * cellular DNS happens to return a working edge. Merge the system answer with
 * China-reachable public resolvers, prefer IPv4 for IP-bound URLs, and drop
 * the cache when the default network changes.
 */
internal class MediaCdnDns(
    private val system: Dns = Dns.SYSTEM,
    private val extraLookup: (String) -> List<InetAddress> = ::lookupPublicResolvers,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : Dns {
    private data class Cached(val at: Long, val addresses: List<InetAddress>)

    private val cache = ConcurrentHashMap<String, Cached>()

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.trim().trimEnd('.').lowercase()
        cache[host]?.takeIf { nowMs() - it.at in 0 until CACHE_MS }?.addresses?.let { return it }
        // System and public resolvers run concurrently. Blocked public DNS must
        // not add seconds to every new media host, and a broken Wi-Fi resolver
        // must not block the whole open before public edges are merged.
        val systemFuture = CompletableFuture.supplyAsync({ system.lookup(hostname) }, LOOKUP_POOL)
        val extraFuture = CompletableFuture.supplyAsync({ extraLookup(host) }, LOOKUP_POOL)
        val systemAnswers = await(systemFuture, SYSTEM_BUDGET_MS)
        val extraAnswers = await(extraFuture, if (systemAnswers.isNullOrEmpty()) EXTRA_EMPTY_BUDGET_MS else EXTRA_BUDGET_MS)
        val merged = LinkedHashMap<String, InetAddress>()
        fun addAll(addresses: List<InetAddress>?) {
            for (address in addresses ?: return) {
                if (PrivateNetworks.isPrivateAddress(address)) continue
                val key = address.hostAddress ?: continue
                merged.putIfAbsent(key, address)
            }
        }
        addAll(systemAnswers)
        addAll(extraAnswers)
        if (merged.isEmpty()) throw UnknownHostException(hostname)
        val addresses = merged.values.sortedBy { if (it.address.size == 4) 0 else 1 }
        cache[host] = Cached(nowMs(), addresses)
        return addresses
    }

    private fun <T> await(future: CompletableFuture<List<T>>, timeoutMs: Long): List<T>? =
        runCatching { future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS) }.getOrNull()

    fun clear() {
        cache.clear()
    }

    companion object {
        private const val CACHE_MS = 30_000L
        // Prefer resolvers that remain reachable on mainland Wi-Fi. Google and
        // Cloudflare UDP/DoH often time out there, which is exactly when
        // cellular still plays and Wi-Fi returns 403.
        private val CHINA_RESOLVERS = listOf("114.114.114.114", "223.5.5.5", "119.29.29.29")
        private val FALLBACK_RESOLVERS = listOf("8.8.8.8", "1.1.1.1")
        private val DOH_URLS = listOf(
            "https://dns.alidns.com/resolve?name=%s&type=1",
            "https://doh.pub/dns-query?name=%s&type=A",
        )

        private const val SYSTEM_BUDGET_MS = 500L
        private const val EXTRA_BUDGET_MS = 350L
        private const val EXTRA_EMPTY_BUDGET_MS = 900L
        private const val UDP_TIMEOUT_MS = 450

        private val LOOKUP_POOL: ExecutorService = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "fp-dns-lookup").apply { isDaemon = true }
        }

        internal fun lookupPublicResolvers(hostname: String): List<InetAddress> {
            val out = LinkedHashMap<String, InetAddress>()
            fun queryAll(resolvers: List<String>, budgetMs: Long): Boolean {
                val futures = resolvers.map { resolver ->
                    CompletableFuture.supplyAsync({
                        runCatching { queryA(hostname, resolver, UDP_TIMEOUT_MS) }.getOrDefault(emptyList())
                    }, LOOKUP_POOL)
                }
                val deadline = System.nanoTime() + budgetMs * 1_000_000L
                for (future in futures) {
                    val remaining = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                    val answers = runCatching { future.get(remaining, TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
                    for (address in answers) {
                        val key = address.hostAddress ?: continue
                        out.putIfAbsent(key, address)
                    }
                }
                return out.isNotEmpty()
            }
            if (!queryAll(CHINA_RESOLVERS, EXTRA_BUDGET_MS)) {
                if (!queryAll(FALLBACK_RESOLVERS, EXTRA_BUDGET_MS)) {
                    for (address in lookupDoh(hostname)) {
                        val key = address.hostAddress ?: continue
                        out.putIfAbsent(key, address)
                    }
                }
            }
            return out.values.toList()
        }

        internal fun lookupDoh(hostname: String): List<InetAddress> {
            val encoded = URLEncoder.encode(hostname, Charsets.UTF_8.name())
            val futures = DOH_URLS.map { template ->
                CompletableFuture.supplyAsync({
                    runCatching { parseDohAddresses(httpGet(template.format(encoded))) }.getOrDefault(emptyList())
                }, LOOKUP_POOL)
            }
            val out = LinkedHashMap<String, InetAddress>()
            val deadline = System.nanoTime() + 1_200_000_000L
            for (future in futures) {
                val remaining = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                val answers = runCatching { future.get(remaining, TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
                for (address in answers) {
                    val key = address.hostAddress ?: continue
                    out.putIfAbsent(key, address)
                }
                if (out.isNotEmpty()) break
            }
            return out.values.toList()
        }

        internal fun parseDohAddresses(body: String): List<InetAddress> {
            val answers = runCatching { JSONObject(body).optJSONArray("Answer") }.getOrNull()
                ?: return emptyList()
            val out = ArrayList<InetAddress>()
            for (i in 0 until answers.length()) {
                val row = answers.optJSONObject(i) ?: continue
                if (row.optInt("type") != 1) continue
                val data = row.optString("data").trim()
                if (data.isEmpty()) continue
                val address = runCatching { InetAddress.getByName(data) }.getOrNull() ?: continue
                if (address.address.size == 4) out += address
            }
            return out
        }

        private fun httpGet(url: String): String {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 800
                readTimeout = 800
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/dns-json")
            }
            try {
                return connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }

        internal fun queryA(hostname: String, resolver: String, timeoutMs: Int = 1_200): List<InetAddress> {
            val query = dnsQuery(hostname)
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.send(DatagramPacket(query, query.size, InetAddress.getByName(resolver), 53))
                val buf = ByteArray(4096)
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                return parseARecords(buf, packet.length)
            }
        }

        internal fun dnsQuery(hostname: String): ByteArray {
            val name = hostname.trim().trimEnd('.')
            val labels = name.split('.')
            val size = 12 + labels.sumOf { it.length + 1 } + 1 + 4
            val out = ByteArray(size)
            val buf = ByteBuffer.wrap(out)
            buf.putShort(0x1234)
            buf.putShort(0x0100)
            buf.putShort(1)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            for (label in labels) {
                val bytes = label.toByteArray(Charsets.US_ASCII)
                buf.put(bytes.size.toByte())
                buf.put(bytes)
            }
            buf.put(0)
            buf.putShort(1)
            buf.putShort(1)
            return out
        }

        internal fun parseARecords(packet: ByteArray, length: Int): List<InetAddress> {
            if (length < 12) return emptyList()
            val buf = ByteBuffer.wrap(packet, 0, length)
            buf.short
            buf.short
            val questions = buf.short.toInt() and 0xffff
            val answers = buf.short.toInt() and 0xffff
            buf.short
            buf.short
            repeat(questions) {
                skipName(buf, length)
                if (buf.remaining() < 4) return emptyList()
                buf.short
                buf.short
            }
            val out = ArrayList<InetAddress>()
            repeat(answers) {
                skipName(buf, length)
                if (buf.remaining() < 10) return out
                val type = buf.short.toInt() and 0xffff
                buf.short
                buf.int
                val rdLength = buf.short.toInt() and 0xffff
                if (rdLength < 0 || buf.remaining() < rdLength) return out
                if (type == 1 && rdLength == 4) {
                    val ip = ByteArray(4)
                    buf.get(ip)
                    out += InetAddress.getByAddress(ip)
                } else {
                    buf.position(buf.position() + rdLength)
                }
            }
            return out
        }

        private fun skipName(buf: ByteBuffer, length: Int) {
            while (buf.hasRemaining()) {
                val len = buf.get().toInt() and 0xff
                if (len == 0) return
                if (len and 0xc0 == 0xc0) {
                    if (buf.hasRemaining()) buf.get()
                    return
                }
                if (buf.remaining() < len) {
                    buf.position(length)
                    return
                }
                buf.position(buf.position() + len)
            }
        }
    }
}
