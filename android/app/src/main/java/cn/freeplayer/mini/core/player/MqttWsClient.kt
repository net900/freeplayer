package cn.freeplayer.mini.core.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Minimal MQTT 3.1.1 publisher/subscriber over an OkHttp WebSocket.
 *
 * "Watch together" across different Wi-Fi networks only needs QoS 0: connect,
 * subscribe to a room topic, publish state once per second and keep the
 * session alive. Pulling in a full MQTT client would add hundreds of KB, so
 * this file implements just those packets. It is deliberately internal.
 */
internal class MqttWsClient(
    private val url: String,
    private val scope: CoroutineScope,
    private val onReady: () -> Unit,
    private val onMessage: (topic: String, payload: String) -> Unit,
    private val onLost: (message: String) -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        // WebSocket pings keep NAT bindings alive; MQTT PINGREQ still runs
        // because the broker measures keepalive on MQTT traffic.
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val reader = MqttReader()
    private val mqttClientId = "fp-" + Random.nextLong().toULong().toString(16).take(12)
    private var topics: List<String> = emptyList()
    private var webSocket: WebSocket? = null
    private var keepaliveJob: Job? = null
    private var reconnectJob: Job? = null
    private var handshakeJob: Job? = null

    @Volatile private var active = false
    @Volatile private var ready = false
    private var attempt = 0

    fun start(subscribeTopics: List<String>) {
        if (active) return
        topics = subscribeTopics
        active = true
        open()
    }

    fun publish(topic: String, payload: String) {
        if (!ready) return
        runCatching {
            webSocket?.send(MqttCodec.publish(topic, payload.toByteArray()).toByteString())
        }
    }

    fun stop() {
        active = false
        ready = false
        reconnectJob?.cancel()
        keepaliveJob?.cancel()
        handshakeJob?.cancel()
        reconnectJob = null
        keepaliveJob = null
        handshakeJob = null
        runCatching { webSocket?.close(1000, "bye") }
        webSocket = null
        runCatching { http.dispatcher.executorService.shutdown() }
        runCatching { http.connectionPool.evictAll() }
    }

    private fun open() {
        if (!active) return
        val request = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()
        val socket = runCatching { http.newWebSocket(request, listener) }.getOrElse {
            lost(it.message ?: "中继地址无效")
            return
        }
        webSocket = socket
        handshakeJob?.cancel()
        handshakeJob = scope.launch {
            delay(10_000)
            if (active && !ready && webSocket === socket) {
                // Reconnect instead of waiting forever on a half-open socket.
                socket.cancel()
            }
        }
    }

    private fun handle(message: MqttMessage) {
        when (message) {
            is MqttMessage.ConnAck -> {
                if (message.code != 0) {
                    lost("中继拒绝连接（${message.code}）")
                    webSocket?.close(1001, "connack")
                    return
                }
                runCatching {
                    webSocket?.send(MqttCodec.subscribe(topics).toByteString())
                }.onFailure { lost(it.message ?: "订阅失败") }
            }

            is MqttMessage.SubAck -> {
                if (message.granted and 0x80 != 0) {
                    lost("中继拒绝订阅")
                    return
                }
                ready = true
                attempt = 0
                handshakeJob?.cancel()
                startKeepalive()
                onReady()
            }

            is MqttMessage.Publish -> onMessage(message.topic, message.payload)

            is MqttMessage.PingResp -> Unit

            is MqttMessage.Other -> Unit
        }
    }

    private fun startKeepalive() {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch {
            while (active) {
                delay(25_000)
                if (ready) {
                    runCatching { webSocket?.send(MqttCodec.pingReq().toByteString()) }
                }
            }
        }
    }

    private fun lost(reason: String) {
        if (!active) return
        ready = false
        keepaliveJob?.cancel()
        if (reconnectJob?.isActive == true) return
        attempt++
        onLost(reason)
        val wait = (1_000L shl (attempt - 1).coerceAtMost(4)).coerceAtMost(15_000L)
        reconnectJob = scope.launch {
            delay(wait)
            if (active) open()
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!active) {
                webSocket.close(1000, "bye")
                return
            }
            reader.reset()
            webSocket.send(MqttCodec.connect(mqttClientId).toByteString())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size > MAX_WS_MESSAGE_BYTES) {
                webSocket.close(1009, "message too large")
                return
            }
            handleAll(bytes.toByteArray())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > MAX_WS_MESSAGE_BYTES) {
                webSocket.close(1009, "message too large")
                return
            }
            handleAll(text.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            lost("中继连接已关闭")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            lost(t.message ?: "中继连接失败")
        }
    }

    private fun handleAll(bytes: ByteArray) {
        reader.feed(bytes).forEach(::handle)
    }
}

internal sealed class MqttMessage {
    data class ConnAck(val code: Int) : MqttMessage()
    data class SubAck(val packetId: Int, val granted: Int) : MqttMessage()
    data class Publish(val topic: String, val payload: String, val qos: Int, val packetId: Int) :
        MqttMessage()
    object PingResp : MqttMessage()
    data class Other(val type: Int) : MqttMessage()
}

internal object MqttCodec {
    private const val CONNECT = 0x10
    private const val PUBLISH = 0x30
    private const val SUBSCRIBE = 0x82
    private const val PINGREQ = 0xC0

    fun connect(clientId: String, keepAliveSeconds: Int = 60): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeUtf8("MQTT")
        body.write(4) // MQTT 3.1.1
        body.write(0x02) // clean session
        body.write(keepAliveSeconds shr 8)
        body.write(keepAliveSeconds and 0xFF)
        body.writeUtf8(clientId)
        return packet(CONNECT, body.toByteArray())
    }

    fun subscribe(topics: List<String>, packetId: Int = 1): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(packetId shr 8)
        body.write(packetId and 0xFF)
        topics.forEach { topic ->
            body.writeUtf8(topic)
            body.write(0) // requested QoS 0
        }
        return packet(SUBSCRIBE, body.toByteArray())
    }

    fun publish(topic: String, payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeUtf8(topic)
        body.write(payload)
        return packet(PUBLISH, body.toByteArray())
    }

    fun pingReq(): ByteArray = byteArrayOf(PINGREQ.toByte(), 0)

    private fun packet(typeAndFlags: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 5)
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

internal class MqttReader {
    private var buffer = ByteArray(0)

    fun reset() {
        buffer = ByteArray(0)
    }

    fun feed(data: ByteArray): List<MqttMessage> {
        if (data.size > MAX_PACKET_BYTES) {
            reset()
            return emptyList()
        }
        buffer = if (buffer.isEmpty()) data else buffer + data
        if (buffer.size > MAX_PACKET_BYTES + 8) {
            reset()
            return emptyList()
        }
        val messages = ArrayList<MqttMessage>(2)
        var offset = 0
        while (true) {
            val remaining = remainingLength(buffer, offset + 1) ?: break
            if (remaining > MAX_PACKET_BYTES) {
                reset()
                return emptyList()
            }
            val header = headerLength(buffer, offset) ?: break
            val total = header + remaining
            if (buffer.size - offset < total) break
            val packet = buffer.copyOfRange(offset, offset + total)
            decode(packet)?.let(messages::add)
            offset += total
        }
        if (offset > 0) buffer = buffer.copyOfRange(offset, buffer.size)
        return messages
    }

    /** Fixed-header byte plus the variable-length "remaining length" field. */
    private fun headerLength(data: ByteArray, offset: Int): Int? = when {
        offset >= data.size -> null
        remainingLength(data, offset + 1) == null -> null
        else -> {
            var i = offset + 1
            while (i < data.size && data[i].toInt() and 0x80 != 0) i++
            i + 1 - offset
        }
    }

    private fun remainingLength(data: ByteArray, start: Int): Int? {
        var value = 0
        var multiplier = 1
        var i = start
        var digits = 0
        while (true) {
            if (i >= data.size || digits >= 4) return null
            val byte = data[i].toInt() and 0xFF
            value += (byte and 0x7F) * multiplier
            i++
            digits++
            if (byte and 0x80 == 0) return value
            multiplier *= 128
        }
    }

    private fun decode(packet: ByteArray): MqttMessage? {
        if (packet.isEmpty()) return null
        val type = (packet[0].toInt() shr 4) and 0x0F
        val body = headerLength(packet, 0) ?: return null
        return when (type) {
            2 -> if (packet.size >= body + 2) {
                MqttMessage.ConnAck(packet[body + 1].toInt() and 0xFF)
            } else {
                null
            }

            9 -> if (packet.size >= body + 3) {
                MqttMessage.SubAck(
                    packetId = u16(packet, body),
                    granted = packet[body + 2].toInt() and 0xFF,
                )
            } else {
                null
            }

            3 -> decodePublish(packet, body)
            13 -> MqttMessage.PingResp
            else -> MqttMessage.Other(type)
        }
    }

    private fun decodePublish(packet: ByteArray, body: Int): MqttMessage? {
        if (packet.size < body + 2) return null
        val qos = (packet[0].toInt() shr 1) and 0x03
        val topicLength = u16(packet, body)
        var cursor = body + 2
        if (packet.size < cursor + topicLength) return null
        val topic = String(packet, cursor, topicLength, Charsets.UTF_8)
        cursor += topicLength
        var packetId = 0
        if (qos > 0) {
            if (packet.size < cursor + 2) return null
            packetId = u16(packet, cursor)
            cursor += 2
        }
        val payload = String(packet, cursor, packet.size - cursor, Charsets.UTF_8)
        return MqttMessage.Publish(topic, payload, qos, packetId)
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private companion object {
        const val MAX_PACKET_BYTES = 64 * 1024
    }
}

private const val MAX_WS_MESSAGE_BYTES = 256 * 1024

private fun ByteArrayOutputStream.writeUtf8(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    write(bytes.size shr 8)
    write(bytes.size and 0xFF)
    write(bytes)
}