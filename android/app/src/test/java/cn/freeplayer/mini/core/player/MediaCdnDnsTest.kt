package cn.freeplayer.mini.core.player

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class MediaCdnDnsTest {
    @Test
    fun parseARecordsReadsAddressAnswers() {
        val query = MediaCdnDns.dnsQuery("cdn.test")
        val packet = query + byteArrayOf(
            0xc0.toByte(), 0x0c,
            0x00, 0x01,
            0x00, 0x01,
            0x00, 0x00, 0x00, 0x3c,
            0x00, 0x04,
            106, 9, 244.toByte(), 30,
        )
        // Turn the query into a response with one A answer.
        packet[2] = 0x81.toByte()
        packet[3] = 0x80.toByte()
        packet[6] = 0x00
        packet[7] = 0x01
        val addresses = MediaCdnDns.parseARecords(packet, packet.size)
        assertEquals(listOf("106.9.244.30"), addresses.map { it.hostAddress })
    }

    @Test
    fun lookupMergesSystemAndExtraPublicAddresses() {
        val dns = MediaCdnDns(
            system = object : Dns {
                override fun lookup(hostname: String) = listOf(InetAddress.getByName("183.60.255.94"))
            },
            extraLookup = {
                listOf(
                    InetAddress.getByName("106.9.244.30"),
                    InetAddress.getByName("183.60.255.94"),
                    InetAddress.getByName("127.0.0.1"),
                )
            },
            nowMs = { 1L },
        )
        val addresses = dns.lookup("cdn.test").map { it.hostAddress }
        assertEquals(listOf("183.60.255.94", "106.9.244.30"), addresses)
        assertTrue(addresses.none { it == "127.0.0.1" })
    }

    @Test
    fun parseARecordsKeepsEveryPublicEdgeAddress() {
        val query = MediaCdnDns.dnsQuery("cdn.test")
        val packet = query + byteArrayOf(
            0xc0.toByte(), 0x0c, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x3c, 0x00, 0x04,
            42, 97, 36, 140.toByte(),
            0xc0.toByte(), 0x0c, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x3c, 0x00, 0x04,
            42, 97, 36, 139.toByte(),
        )
        packet[2] = 0x81.toByte()
        packet[3] = 0x80.toByte()
        packet[6] = 0x00
        packet[7] = 0x02
        val addresses = MediaCdnDns.parseARecords(packet, packet.size).map { it.hostAddress }
        assertEquals(listOf("42.97.36.140", "42.97.36.139"), addresses)
    }

    @Test
    fun lookupPrefersIpv4BeforeIpv6() {
        val dns = MediaCdnDns(
            system = object : Dns {
                override fun lookup(hostname: String) = listOf(
                    InetAddress.getByName("2606:4700:4700::1111"),
                    InetAddress.getByName("42.97.36.139"),
                )
            },
            extraLookup = { emptyList() },
            nowMs = { 1L },
        )
        val addresses = dns.lookup("cdn.test")
        assertEquals(4, addresses[0].address.size)
        assertEquals("42.97.36.139", addresses[0].hostAddress)
        assertEquals(16, addresses[1].address.size)
    }

    @Test
    fun parseDohAddressesReadsAliyunStyleAnswers() {
        val body = """
            {"Answer":[
              {"type":5,"data":"cdn.example."},
              {"type":1,"data":"42.97.36.139"},
              {"type":1,"data":"42.97.36.140"}
            ]}
        """.trimIndent()
        assertEquals(
            listOf("42.97.36.139", "42.97.36.140"),
            MediaCdnDns.parseDohAddresses(body).map { it.hostAddress },
        )
    }

    @Test
    fun slowSystemResolverDoesNotBlockPublicEdges() {
        val started = System.nanoTime()
        val dns = MediaCdnDns(
            system = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    Thread.sleep(2_000)
                    return emptyList()
                }
            },
            extraLookup = { listOf(InetAddress.getByName("42.97.36.139")) },
            nowMs = { 1L },
        )
        val addresses = dns.lookup("cdn.test").map { it.hostAddress }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf("42.97.36.139"), addresses)
        assertTrue("lookup took ${elapsedMs}ms", elapsedMs < 1_600)
    }

    @Test
    fun blockedPublicResolverDoesNotAddSecondsToSystemAnswer() {
        val started = System.nanoTime()
        val dns = MediaCdnDns(
            system = object : Dns {
                override fun lookup(hostname: String) = listOf(InetAddress.getByName("183.60.255.94"))
            },
            extraLookup = {
                Thread.sleep(2_000)
                listOf(InetAddress.getByName("42.97.36.139"))
            },
            nowMs = { 1L },
        )
        val addresses = dns.lookup("cdn.test").map { it.hostAddress }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf("183.60.255.94"), addresses)
        assertTrue("lookup took ${elapsedMs}ms", elapsedMs < 1_200)
    }

    @Test
    fun clearDropsCachedLookup() {
        var lookups = 0
        val dns = MediaCdnDns(
            system = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    lookups += 1
                    return listOf(InetAddress.getByName("42.97.36.139"))
                }
            },
            extraLookup = { emptyList() },
            nowMs = { 1L },
        )
        dns.lookup("cdn.test")
        dns.lookup("cdn.test")
        dns.clear()
        dns.lookup("cdn.test")
        assertEquals(2, lookups)
    }
}
