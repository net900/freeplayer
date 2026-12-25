package cn.freeplayer.mini.core.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class MqttWsClientTest {

    private lateinit var server: MockWebServer
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        server = MockWebServer()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        scope.cancel()
    }

    @Test
    fun `connect subscribe and publish packet bytes`() {
        val connect = MqttCodec.connect("abc")
        assertEquals(
            listOf(
                0x10, 0x0F, 0x00, 0x04, 0x4D, 0x51, 0x54, 0x54,
                0x04, 0x02, 0x00, 0x3C, 0x00, 0x03, 0x61, 0x62, 0x63,
            ),
            connect.map { it.toInt() and 0xFF },
        )

        val subscribe = MqttCodec.subscribe(listOf("a"))
        assertEquals(
            listOf(0x82, 0x06, 0x00, 0x01, 0x00, 0x01, 0x61, 0x00),
            subscribe.map { it.toInt() and 0xFF },
        )

        val publish = MqttCodec.publish("a", "hi".toByteArray())
        assertEquals(
            listOf(0x30, 0x05, 0x00, 0x01, 0x61, 0x68, 0x69),
            publish.map { it.toInt() and 0xFF },
        )
    }

    @Test
    fun `reader handles split and coalesced packets`() {
        val publish = MqttCodec.publish("room/state", """{"type":"state"}""".toByteArray())
        val connAck = packet(0x20, byteArrayOf(0, 0))
        val reader = MqttReader()

        assertTrue(reader.feed(publish.copyOfRange(0, 2)).isEmpty())
        val split = reader.feed(publish.copyOfRange(2, publish.size))
        assertEquals(1, split.size)
        val message = split.single() as MqttMessage.Publish
        assertEquals("room/state", message.topic)
        assertEquals("""{"type":"state"}""", message.payload)

        val combined = reader.feed(connAck + publish)
        assertEquals(2, combined.size)
        assertEquals(0, (combined[0] as MqttMessage.ConnAck).code)
        assertEquals("room/state", (combined[1] as MqttMessage.Publish).topic)
    }

    @Test
    fun `websocket client connects subscribes and receives publish`() {
        val ready = CountDownLatch(1)
        val received = LinkedBlockingQueue<String>()
        val sawConnect = CountDownLatch(1)
        val serverSocket = java.util.concurrent.atomic.AtomicReference<WebSocket>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSocket.set(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    when (bytes[0].toInt() and 0xF0) {
                        0x10 -> {
                            sawConnect.countDown()
                            webSocket.send(packet(0x20, byteArrayOf(0, 0)).toByteString())
                        }

                        0x80 -> {
                            // packet id 1, granted QoS 0
                            webSocket.send(packet(0x90, byteArrayOf(0, 1, 0)).toByteString())
                        }

                        0xC0 -> webSocket.send(packet(0xD0, byteArrayOf()).toByteString())
                    }
                }
            }),
        )
        server.start()
        val client = MqttWsClient(
            url = server.url("/mqtt").toString(),
            scope = scope,
            onReady = { ready.countDown() },
            onMessage = { _, payload -> received.offer(payload) },
            onLost = { /* readiness is asserted below */ },
        )
        try {
            client.start(listOf("fpmini/v1/12345678/state"))
            assertTrue("CONNECT was not sent", sawConnect.await(5, TimeUnit.SECONDS))
            assertTrue("client never became ready", ready.await(5, TimeUnit.SECONDS))

            val publish = MqttCodec.publish(
                "fpmini/v1/12345678/state",
                """{"type":"state","position":42}""".toByteArray(),
            )
            val socket = serverSocket.get()
            assertTrue(socket != null)
            socket.send(publish.toByteString())
            assertEquals(
                """{"type":"state","position":42}""",
                received.poll(5, TimeUnit.SECONDS),
            )
        } finally {
            client.stop()
        }
    }

    @Test
    fun `live public relay round trip`() {
        assumeTrue(System.getenv("FP_MQTT_LIVE") == "1")
        val room = (10_000_000..99_999_999).random().toString()
        val presence = "fpmini/v1/$room/presence"
        val state = "fpmini/v1/$room/state"
        val hostReady = CountDownLatch(1)
        val guestReady = CountDownLatch(1)
        val received = LinkedBlockingQueue<String>()
        lateinit var host: MqttWsClient
        host = MqttWsClient(
            url = "wss://broker.emqx.io:8084/mqtt",
            scope = scope,
            onReady = { hostReady.countDown() },
            onMessage = { topic, _ ->
                if (topic == presence) {
                    host.publish(state, """{"type":"state","position":7}""")
                }
            },
            onLost = { /* asserted by readiness */ },
        )
        val guest = MqttWsClient(
            url = "wss://broker.emqx.io:8084/mqtt",
            scope = scope,
            onReady = { guestReady.countDown() },
            onMessage = { _, payload -> received.offer(payload) },
            onLost = { /* asserted by readiness */ },
        )
        try {
            host.start(listOf(presence))
            assertTrue("host relay not ready", hostReady.await(20, TimeUnit.SECONDS))
            guest.start(listOf(state))
            assertTrue("guest relay not ready", guestReady.await(20, TimeUnit.SECONDS))
            guest.publish(presence, """{"type":"hello"}""")
            assertEquals(
                """{"type":"state","position":7}""",
                received.poll(20, TimeUnit.SECONDS),
            )
        } finally {
            host.stop()
            guest.stop()
        }
    }


    @Test
    fun `reader rejects oversized remaining length and resets its buffer`() {
        val reader = MqttReader()
        // Fixed header 0x30 + four-byte remaining length claiming 268435455 bytes.
        val huge = byteArrayOf(0x30, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F)
        assertTrue(reader.feed(huge).isEmpty())
        // A valid packet after the reset is decoded normally.
        val publish = MqttCodec.publish("room/state", "ok".toByteArray())
        val parsed = reader.feed(publish)
        assertEquals(1, parsed.size)
        assertEquals("ok", (parsed.single() as MqttMessage.Publish).payload)
    }

    private fun packet(typeAndFlags: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(typeAndFlags)
        var remaining = body.size
        do {
            var digit = remaining % 128
            remaining /= 128
            if (remaining > 0) digit = digit or 0x80
            out.write(digit)
        } while (remaining > 0)
        out.write(body)
        return out.toByteArray()
    }
}