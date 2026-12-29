@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** V1 online playback: browser-like headers plus CDN edge failover after HTTP 403. */
internal class OkHttpMediaDataSource(
    private val dns: MediaCdnDns,
    private val mediaHeaders: Map<String, String>,
) : BaseDataSource(true) {
    private var response: Response? = null
    private var input: InputStream? = null
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        closeQuietly()
        val host = dataSpec.uri.host ?: throw IOException("media host missing")
        val addresses = orderedAddresses(host, dns.lookup(host))
        var lastForbidden: HttpDataSource.InvalidResponseCodeException? = null
        var lastError: IOException? = null
        for (address in addresses) {
            try {
                val openedResponse = execute(dataSpec, address)
                if (openedResponse.code == 403 && address != addresses.last()) {
                    openedResponse.close()
                    continue
                }
                if (openedResponse.code !in 200..299) {
                    val code = openedResponse.code
                    val message = openedResponse.message
                    val headers = openedResponse.headers.toMultimap()
                    openedResponse.close()
                    val error = HttpDataSource.InvalidResponseCodeException(
                        code, message, null, headers, dataSpec, ByteArray(0),
                    )
                    if (code == 403) {
                        lastForbidden = error
                        continue
                    }
                    throw error
                }
                response = openedResponse
                input = openedResponse.body?.byteStream()
                val contentLength = openedResponse.body?.contentLength() ?: -1L
                bytesRemaining = when {
                    dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                    contentLength >= 0L -> contentLength
                    else -> C.LENGTH_UNSET.toLong()
                }
                lastGood[host.lowercase()] = address
                transferStarted(dataSpec)
                opened = true
                return bytesRemaining
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode == 403) {
                    lastForbidden = e
                    continue
                }
                throw e
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastForbidden ?: lastError ?: IOException("media host returned no usable address")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = input ?: return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining < 0L) length else minOf(length.toLong(), bytesRemaining).toInt()
        val read = stream.read(buffer, offset, toRead)
        if (read < 0) return C.RESULT_END_OF_INPUT
        if (bytesRemaining > 0L) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = response?.request?.url?.let { Uri.parse(it.toString()) }

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap().orEmpty()

    override fun close() {
        closeQuietly()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun execute(dataSpec: DataSpec, address: InetAddress): Response {
        val host = dataSpec.uri.host ?: throw IOException("media host missing")
        val client = pinnedClient(host, address)
        val builder = Request.Builder().url(dataSpec.uri.toString()).get()
        val ua = mediaHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: PlaybackEnvironment.USER_AGENT
        builder.header("User-Agent", ua)
        builder.header("Accept-Encoding", "identity")
        for ((name, value) in mediaHeaders) {
            if (name.equals("User-Agent", true) || name.equals("Accept-Encoding", true)) continue
            if (value.isNotEmpty()) builder.header(name, value)
        }
        val range = HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)
        if (range != null) builder.header("Range", range)
        return client.newCall(builder.build()).execute()
    }

    private fun closeQuietly() {
        runCatching { input?.close() }
        runCatching { response?.close() }
        input = null
        response = null
        bytesRemaining = C.LENGTH_UNSET.toLong()
    }

    class Factory(
        private val dns: MediaCdnDns,
        private val mediaHeaders: Map<String, String>,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = OkHttpMediaDataSource(dns, mediaHeaders)
    }

    companion object {
        private val clients = HashMap<String, OkHttpClient>()
        private val lastGood = ConcurrentHashMap<String, InetAddress>()

        internal fun orderedAddresses(host: String, addresses: List<InetAddress>): List<InetAddress> {
            val preferred = lastGood[host.lowercase()] ?: return addresses
            if (addresses.none { it == preferred }) return addresses
            return listOf(preferred) + addresses.filter { it != preferred }
        }

        fun clearSession() {
            lastGood.clear()
            synchronized(this) { clients.clear() }
        }

        @Synchronized
        private fun pinnedClient(host: String, address: InetAddress): OkHttpClient {
            val pinnedHost = host.trim().trimEnd('.').lowercase()
            val key = pinnedHost + "|" + (address.hostAddress ?: address.toString())
            return clients.getOrPut(key) {
                OkHttpClient.Builder()
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            val name = hostname.trim().trimEnd('.').lowercase()
                            // Pin only the CDN host under failover. Redirects and
                            // absolute HLS segment hosts must keep normal DNS.
                            return if (name == pinnedHost) listOf(address) else Dns.SYSTEM.lookup(hostname)
                        }
                    })
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .build()
            }
        }
    }
}
