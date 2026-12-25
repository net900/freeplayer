package cn.freeplayer.mini.core.player

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import cn.freeplayer.mini.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.UUID

/**
 * "Watch together" session with two transports under one room code:
 *
 *  - guests on the same Wi-Fi connect directly over mDNS/TCP (low latency,
 *    fully private);
 *  - guests on another network (mobile data, another home) fall back to a
 *    QoS-0 MQTT room over WSS. The host remains authoritative and publishes
 *    play/pause/seek/episode once per second.
 *
 * A public EMQX broker is the default relay so the feature works without
 * deploying anything. `TOGETHER_RELAY_URL` can point at a self-hosted
 * Mosquitto/EMQX; see tools/together-server/README.md.
 */
class TogetherSession(
    context: Context,
    private val scope: CoroutineScope,
    selfId: String = "",
    private val relayUrl: String = BuildConfig.TOGETHER_RELAY_URL,
) {
    data class RemoteState(
        val itemId: String,
        val episodeId: String,
        val playing: Boolean,
        val positionMs: Long,
        val speed: Float,
        val sourceId: String = "",
        val title: String = "",
        val cover: String = "",
        val episodeIndex: Int = 0,
        val viaRelay: Boolean = false,
        /** Host wall-clock timestamp of the last explicit seek; 0 = never. */
        val seekAt: Long = 0L,
        val hostId: String = "",
    )

    data class Member(
        val id: String,
        val name: String,
        val host: Boolean,
    )

    interface Listener {
        fun onHosted(code: String)
        fun onGuestCount(count: Int)
        fun onJoined(viaRelay: Boolean)
        fun onRemoteState(state: RemoteState)
        fun onMembersChanged(members: List<Member>) = Unit
        fun onError(message: String)
        fun onEnded()

        /** LAN discovery missed; the cross-network relay is being tried. */
        fun onWanConnecting() = Unit
    }

    private data class OutgoingState(
        val sourceId: String,
        val itemId: String,
        val episodeId: String,
        val playing: Boolean,
        val positionMs: Long,
        val speed: Float,
        val title: String,
        val cover: String,
        val episodeIndex: Int,
        val seekAt: Long,
    )

    private data class WanGuest(val name: String, val seenAt: Long)

    private val appContext = context.applicationContext
    private val nsd: NsdManager? =
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val handler = Handler(Looper.getMainLooper())
    private val clients = Collections.synchronizedSet(HashSet<Socket>())
    /** A slow guest gets at most one blocked writer, never one per second. */
    private val writingClients = Collections.synchronizedSet(HashSet<Socket>())
    private val selfId = selfId.ifBlank { "fp-" + UUID.randomUUID().toString().take(8) }

    private var server: ServerSocket? = null
    private var serverJob: Job? = null
    private var clientSocket: Socket? = null
    private var clientJob: Job? = null
    private var lanFallbackJob: Job? = null
    private var timeoutJob: Job? = null
    private var guestPruneJob: Job? = null
    private var helloJob: Job? = null
    private var stateWatchJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile private var listener: Listener? = null

    @Volatile private var wan: MqttWsClient? = null
    @Volatile private var wanReady = false
    @Volatile private var lanJoined = false
    @Volatile private var joined = false
    @Volatile private var relayErrorReported = false
    @Volatile private var lastWanGuestAt = 0L
    @Volatile private var lastRemoteStateAt = 0L
    @Volatile private var remoteHostId = ""
    private val wanGuests = HashMap<String, WanGuest>()
    private val lanMembers = HashMap<String, String>()
    private val socketMembers = HashMap<Socket, String>()
    private val selfName: String = Build.MODEL?.trim()?.take(40)?.takeIf { it.isNotEmpty() } ?: "Android"
    private val hostMember = Member(selfId, selfName, host = true)

    @Volatile private var lastMembers: List<Member> = emptyList()

    @Volatile private var lastState: OutgoingState? = null

    @Volatile var isHost: Boolean = false
        private set
    @Volatile var isActive: Boolean = false
        private set
    @Volatile var roomCode: String = ""
        private set

    /** True when this guest joined over the internet relay instead of Wi-Fi. */
    val viaRelay: Boolean get() = wan != null && !lanJoined

    /** Stable id of this device inside the room. */
    val localId: String get() = selfId

    fun memberSnapshot(): List<Member> = lastMembers

    fun setListener(listener: Listener) {
        this.listener = listener
    }

    /** Detach the given/finishing owner without clearing a newer Activity's listener. */
    fun clearListener(owner: Listener? = null) {
        if (owner == null || listener === owner) listener = null
    }

    fun ownsListener(owner: Listener): Boolean = listener === owner

    fun hasListener(): Boolean = listener != null

    fun cancelJoin(owner: Listener) {
        if (!isHost && listener === owner) stop()
    }

    fun host(listener: Listener): Boolean {
        stop()
        this.listener = listener
        roomCode = (10_000_000..99_999_999).random().toString()
        isHost = true
        isActive = true
        lastMembers = listOf(hostMember)
        startLanHost()
        startWanHost()
        // The room code is valid immediately: LAN and relay come up in the
        // background and report their own failures without blocking hosting.
        val owner = listener
        post {
            if (this@TogetherSession.listener === owner) {
                owner.onHosted(roomCode)
                owner.onMembersChanged(lastMembers)
            }
        }
        return true
    }

    fun join(code: String, listener: Listener): Boolean {
        val normalized = code.trim()
        if (normalized.length != 8 || normalized.any { it !in '0'..'9' }) {
            listener.onError(appContext.getString(cn.freeplayer.mini.R.string.together_code_hint))
            return false
        }
        stop()
        this.listener = listener
        roomCode = normalized
        isActive = true
        isHost = false
        lastMembers = emptyList()
        startLanDiscovery()
        val expectedCode = normalized
        lanFallbackJob = scope.launch {
            delay(LAN_LOOKUP_MS)
            if (isActive && roomCode == expectedCode && !joined && !lanJoined) {
                post { if (isActive && roomCode == expectedCode) fallbackToWan() }
            }
        }
        return true
    }

    /**
     * Hosts call this every second. LAN clients only get bytes when connected;
     * the relay publishes while a guest has said hello within the last 15 s.
     */
    fun broadcast(
        itemId: String,
        episodeId: String,
        playing: Boolean,
        positionMs: Long,
        speed: Float,
        sourceId: String = "",
        title: String = "",
        cover: String = "",
        episodeIndex: Int = 0,
        seekAt: Long = 0L,
    ) {
        if (!isHost || !isActive) return
        val state = OutgoingState(
            sourceId = sourceId,
            itemId = itemId,
            episodeId = episodeId,
            playing = playing,
            positionMs = positionMs.coerceAtLeast(0),
            speed = speed,
            title = title,
            cover = cover,
            episodeIndex = episodeIndex,
            seekAt = seekAt,
        )
        lastState = state
        updateMembers(buildMembers())

        sendLanState(state)

        val now = System.currentTimeMillis()
        if (wanReady && now - lastWanGuestAt < WAN_GUEST_TTL_MS) {
            publishWan(state)
        }
    }

    fun stop() {
        val wasHost = isHost && isActive
        val leavingClients = synchronized(clients) { clients.toList().also { clients.clear() } }
        if (wasHost) {
            val bye = JSONObject().put("v", 1).put("type", "bye").put("from", selfId)
                .put("room", roomCode).toString()
            // Tell relay guests immediately; LAN writes happen off the main thread.
            publishWanEncrypted(stateTopic(roomCode), bye)
            if (leavingClients.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    leavingClients.forEach { client ->
                        runCatching {
                            client.getOutputStream().write((bye + "\n").toByteArray())
                            client.getOutputStream().flush()
                        }
                        runCatching { client.close() }
                    }
                }
            }
        } else {
            leavingClients.forEach { runCatching { it.close() } }
        }
        isActive = false
        isHost = false
        registrationListener?.let { runCatching { nsd?.unregisterService(it) } }
        discoveryListener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        registrationListener = null
        discoveryListener = null
        serverJob?.cancel()
        clientJob?.cancel()
        lanFallbackJob?.cancel()
        timeoutJob?.cancel()
        guestPruneJob?.cancel()
        helloJob?.cancel()
        stateWatchJob?.cancel()
        serverJob = null
        clientJob = null
        lanFallbackJob = null
        timeoutJob = null
        guestPruneJob = null
        helloJob = null
        stateWatchJob = null
        runCatching { server?.close() }
        server = null
        runCatching { clientSocket?.close() }
        clientSocket = null
        wan?.stop()
        wan = null
        wanReady = false
        synchronized(wanGuests) { wanGuests.clear() }
        synchronized(lanMembers) { lanMembers.clear() }
        synchronized(socketMembers) { socketMembers.clear() }
        writingClients.clear()
        lastWanGuestAt = 0L
        lastRemoteStateAt = 0L
        remoteHostId = ""
        lastState = null
        lastMembers = emptyList()
        lanJoined = false
        joined = false
        relayErrorReported = false
        listener?.let { old -> post { old.onEnded() } }
        listener = null
    }

    // ------------------------------------------------------------------ LAN

    private fun startLanHost() {
        val manager = nsd
        if (manager == null) {
            post { listener?.onError("当前设备不支持局域网房间，跨网络仍可用") }
            return
        }
        val socket = runCatching { ServerSocket(0) }.getOrNull()
        if (socket == null) {
            post { listener?.onError("局域网端口创建失败，跨网络仍可加入") }
            return
        }
        server = socket
        serverJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                if (clients.size >= MAX_LAN_CLIENTS) {
                    runCatching { client.close() }
                    continue
                }
                runCatching { client.tcpNoDelay = true }
                clients.add(client)
                post { notifyGuestCount() }
                scope.launch(Dispatchers.IO) { readGuest(client) }
            }
        }
        val info = NsdServiceInfo().apply {
            serviceName = "FP-$roomCode"
            serviceType = SERVICE_TYPE
            port = socket.localPort
            setAttribute("room", roomCode)
        }
        registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                post { listener?.onError("局域网广播失败（$errorCode），跨网络仍可加入") }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        }.onFailure {
            post { listener?.onError("局域网广播失败，跨网络仍可加入") }
        }
    }

    private fun startLanDiscovery() {
        val expectedCode = roomCode
        val manager = nsd ?: run {
            post { if (isActive && roomCode == expectedCode) fallbackToWan() }
            return
        }
        var resolved = false
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                post { if (isActive && roomCode == expectedCode) fallbackToWan() }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                if (resolved || !isActive || joined || roomCode != expectedCode) return
                if (!info.serviceName.startsWith("FP-$expectedCode")) return
                resolved = true
                runCatching {
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            resolved = false
                            post { if (isActive && roomCode == expectedCode) fallbackToWan() }
                        }

                        override fun onServiceResolved(info: NsdServiceInfo) {
                            if (!isActive || joined || roomCode != expectedCode) return
                            val host = info.host ?: return
                            scope.launch(Dispatchers.IO) {
                                connectLan(host, info.port, expectedCode)
                            }
                        }
                    })
                }.onFailure { post { if (isActive && roomCode == expectedCode) fallbackToWan() } }
            }
        }
        discoveryListener = discovery
        runCatching {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        }.onFailure { post { if (isActive && roomCode == expectedCode) fallbackToWan() } }
    }

    private fun connectLan(host: java.net.InetAddress, port: Int, expectedCode: String) {
        val socket = Socket()
        val connected = runCatching {
            socket.connect(InetSocketAddress(host, port), 3_000)
        }
        if (connected.isFailure) {
            runCatching { socket.close() }
            post { if (isActive && roomCode == expectedCode) fallbackToWan() }
            return
        }
        // The session may have been stopped/joined elsewhere while connect() blocked.
        if (!isActive || roomCode != expectedCode || joined || lanJoined) {
            runCatching { socket.close() }
            return
        }
        clientSocket = socket
        lanJoined = true
        joined = true
        lanFallbackJob?.cancel()
        sendLanHello(socket)
        post {
            if (!isActive || roomCode != expectedCode || clientSocket !== socket) return@post
            // Prefer the direct socket if it won the race against the relay.
            wan?.stop()
            wan = null
            wanReady = false
            timeoutJob?.cancel()
            helloJob?.cancel()
            stateWatchJob?.cancel()
            stateWatchJob = null
            lastRemoteStateAt = 0L
            lastWanGuestAt = 0L
            synchronized(wanGuests) { wanGuests.clear() }
            stopLanDiscovery()
            listener?.onJoined(false)
        }
        runCatching { readHost(socket, expectedCode) }
    }

    private fun fallbackToWan() {
        if (!isActive || joined || lanJoined || wan != null) return
        post { stopLanDiscovery() }
        startWanGuest()
    }

    private fun stopLanDiscovery() {
        discoveryListener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        discoveryListener = null
    }

    private fun readGuest(client: Socket) {
        var memberId: String? = null
        runCatching {
            client.getInputStream().bufferedReader().use { reader ->
                while (true) {
                    val line = readBoundedLine(reader, MAX_LAN_LINE_CHARS) ?: break
                    val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    if (json.optString("type") != "hello") continue
                    if (json.optString("room") != roomCode) continue
                    val from = json.optString("from").take(64)
                    if (from.isEmpty() || from == selfId) continue
                    val name = json.optString("name").ifBlank { "Android" }.take(40)
                    memberId = from
                    synchronized(socketMembers) { socketMembers[client] = from }
                    synchronized(lanMembers) { lanMembers[from] = name }
                    post {
                        notifyGuestCount()
                        broadcastCurrent()
                    }
                }
            }
        }
        val id = memberId ?: synchronized(socketMembers) { socketMembers[client] }
        synchronized(socketMembers) { socketMembers.remove(client) }
        if (id != null) {
            val stillConnected = synchronized(socketMembers) { socketMembers.containsValue(id) }
            if (!stillConnected) synchronized(lanMembers) { lanMembers.remove(id) }
        }
        clients.remove(client)
        runCatching { client.close() }
        post {
            if (isActive) {
                notifyGuestCount()
                broadcastCurrent()
            }
        }
    }

    private fun sendLanHello(socket: Socket) {
        val payload = JSONObject()
            .put("type", "hello")
            .put("room", roomCode)
            .put("from", selfId)
            .put("name", selfName)
            .toString() + "\n"
        runCatching {
            socket.getOutputStream().write(payload.toByteArray())
            socket.getOutputStream().flush()
        }
    }

    private fun readHost(socket: Socket, expectedCode: String) {
        var hostLeft = false
        runCatching {
            socket.getInputStream().bufferedReader().use { reader ->
                while (true) {
                    val line = readBoundedLine(reader, MAX_LAN_LINE_CHARS) ?: break
                    if (!isActive || roomCode != expectedCode) break
                    val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    val type = json.optString("type")
                    if (type == "bye") {
                        hostLeft = true
                        break
                    }
                    if (type != "state") continue
                    val state = RemoteState(
                        itemId = json.optString("item_id").take(256),
                        episodeId = json.optString("episode_id").take(256),
                        playing = json.optBoolean("playing"),
                        positionMs = json.optLong("position", 0).coerceAtLeast(0L),
                        speed = safeSpeed(json.optDouble("speed", 1.0)),
                        sourceId = json.optString("source_id").take(128),
                        title = json.optString("title").take(200),
                        cover = json.optString("cover").take(2048),
                        episodeIndex = json.optInt("episode_index", 0).coerceAtLeast(0),
                        viaRelay = false,
                        seekAt = json.optLong("seek_at", 0L).coerceAtLeast(0L),
                        hostId = json.optString("from").take(64),
                    )
                    val hostId = state.hostId
                    if (hostId.isNotEmpty()) {
                        if (remoteHostId.isEmpty()) remoteHostId = hostId
                        else if (remoteHostId != hostId) continue
                    }
                    listener?.let { post { it.onRemoteState(state) } }
                    updateMembers(parseMembers(json))
                }
            }
        }
        // The host ended the room or the LAN socket died: report a host leave
        // explicitly, otherwise fall back to the internet relay.
        if (clientSocket === socket && isActive && roomCode == expectedCode) {
            clientSocket = null
            lanJoined = false
            joined = false
            if (hostLeft) {
                post {
                    if (isActive && roomCode == expectedCode) {
                        listener?.onError("房主已结束房间")
                        stop()
                    }
                }
            } else {
                post { if (isActive && roomCode == expectedCode) fallbackToWan() }
            }
        }
    }

    // ---------------------------------------------------------------- relay

    private fun startWanHost() {
        if (!relayConfigured()) {
            post { listener?.onError("未配置跨网络中继，当前仅限同一 Wi-Fi") }
            return
        }
        wan = MqttWsClient(
            url = relayUrl,
            scope = scope,
            onReady = {
                wanReady = true
                relayErrorReported = false
                synchronized(wanGuests) { pruneWanGuests(System.currentTimeMillis()) }
                lastState?.let { if (guestRecently()) publishWan(it) }
            },
            onMessage = { topic, payload ->
                if (topic == presenceTopic(roomCode)) {
                    TogetherRelayCrypto.open(roomCode, payload)?.let(::handleWanHello)
                }
            },
            onLost = { reportRelayIssue() },
        )
        wan?.start(listOf(presenceTopic(roomCode)))
        guestPruneJob = scope.launch {
            while (isActive) {
                delay(10_000)
                val changed = synchronized(wanGuests) {
                    pruneWanGuests(System.currentTimeMillis())
                }
                if (changed) post {
                    notifyGuestCount()
                    broadcastCurrent()
                }
            }
        }
    }

    private fun startWanGuest() {
        if (!isActive || joined || lanJoined || wan != null) return
        if (!relayConfigured()) {
            listener?.let { owner -> post { owner.onError("未配置跨网络中继") } }
            stop()
            return
        }
        post { listener?.onWanConnecting() }
        wan = MqttWsClient(
            url = relayUrl,
            scope = scope,
            onReady = {
                wanReady = true
                relayErrorReported = false
                sendHello()
                startHelloLoop()
            },
            onMessage = { topic, payload ->
                if (topic == stateTopic(roomCode)) {
                    TogetherRelayCrypto.open(roomCode, payload)?.let(::handleWanState)
                }
            },
            onLost = { reportRelayIssue() },
        )
        wan?.start(listOf(stateTopic(roomCode)))
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(WAN_JOIN_TIMEOUT_MS)
            if (isActive && !joined) {
                listener?.let { owner -> post { owner.onError("没有找到房间，请确认房号和网络") } }
                stop()
            }
        }
    }

    private fun handleWanHello(payload: String) {
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        if (json.optString("type") != "hello") return
        if (json.optString("room") != roomCode) return
        val from = json.optString("from").take(64)
        if (from.isEmpty() || from == selfId) return
        val name = json.optString("name").ifBlank { "Android" }.take(40)
        val now = System.currentTimeMillis()
        synchronized(wanGuests) { wanGuests[from] = WanGuest(name, now) }
        lastWanGuestAt = now
        post {
            notifyGuestCount()
            broadcastCurrent()
        }
    }

    private fun handleWanState(payload: String) {
        if (lanJoined || isHost) return
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val type = json.optString("type")
        if (type == "bye") {
            val from = json.optString("from")
            if (from.isNotEmpty() && remoteHostId.isNotEmpty() && from != remoteHostId) return
            if (isActive) {
                post {
                    if (isActive && !lanJoined) {
                        listener?.onError("房主已结束房间")
                        stop()
                    }
                }
            }
            return
        }
        if (type != "state") return
        if (json.optString("room") != roomCode) return
        if (json.optString("from") == selfId) return
        val playing = json.optBoolean("playing")
        val sentAt = json.optLong("sent_at", 0L)
        // Devices rarely agree on wall-clock time; only trust a small positive
        // transit delta so a skewed clock cannot throw the position far ahead.
        val elapsed = if (playing && sentAt > 0) {
            (System.currentTimeMillis() - sentAt).coerceIn(0L, 3_000L)
        } else {
            0L
        }
        val state = RemoteState(
            itemId = json.optString("item_id").take(256),
            episodeId = json.optString("episode_id").take(256),
            playing = playing,
            positionMs = (json.optLong("position", 0).coerceAtLeast(0L) + elapsed),
            speed = safeSpeed(json.optDouble("speed", 1.0)),
            sourceId = json.optString("source_id").take(128),
            title = json.optString("title").take(200),
            cover = json.optString("cover").take(2048),
            episodeIndex = json.optInt("episode_index", 0).coerceAtLeast(0),
            viaRelay = true,
            seekAt = json.optLong("seek_at", 0L).coerceAtLeast(0L),
            hostId = json.optString("from").take(64),
        )
        val hostId = state.hostId
        if (hostId.isNotEmpty()) {
            if (remoteHostId.isEmpty()) remoteHostId = hostId
            else if (remoteHostId != hostId) return
        }
        lastRemoteStateAt = System.currentTimeMillis()
        if (!joined) {
            joined = true
            timeoutJob?.cancel()
            startWanWatchdog()
            post { listener?.onJoined(true) }
        }
        updateMembers(parseMembers(json))
        listener?.let { owner -> post { if (listener === owner) owner.onRemoteState(state) } }
    }

    /** Relay guests detect a silent host (app killed / network lost) after ~2 missed ticks. */
    private fun startWanWatchdog() {
        if (stateWatchJob?.isActive == true) return
        stateWatchJob = scope.launch {
            while (isActive && !isHost && !lanJoined) {
                delay(3_000)
                if (isActive && !isHost && !lanJoined && joined &&
                    System.currentTimeMillis() - lastRemoteStateAt > 7_000L
                ) {
                    post {
                        if (isActive && !lanJoined && !isHost) {
                            listener?.onError("房主已离开或网络中断")
                            stop()
                        }
                    }
                    break
                }
            }
        }
    }

    private fun sendHello() {
        if (!isActive || isHost) return
        val payload = JSONObject()
            .put("v", 1)
            .put("type", "hello")
            .put("room", roomCode)
            .put("from", selfId)
            .put("name", selfName)
            .toString()
        publishWanEncrypted(presenceTopic(roomCode), payload)
    }

    private fun startHelloLoop() {
        helloJob?.cancel()
        helloJob = scope.launch {
            while (isActive) {
                delay(5_000)
                sendHello()
            }
        }
    }

    private fun sendLanState(state: OutgoingState) {
        val snapshot = synchronized(clients) { clients.toList() }
        if (snapshot.isEmpty()) return
        val payload = lanPayload(state) + "\n"
        scope.launch(Dispatchers.IO) {
            snapshot.forEach { client ->
                // If the previous write to this client is still blocked, drop
                // this tick. Otherwise a sleeping Wi-Fi peer would accumulate
                // one blocked IO coroutine every second and starve the shared
                // Dispatchers.IO pool used by sources/DB/downloads.
                if (!writingClients.add(client)) return@forEach
                try {
                    runCatching {
                        client.getOutputStream().write(payload.toByteArray())
                        client.getOutputStream().flush()
                    }.onFailure {
                        clients.remove(client)
                        runCatching { client.close() }
                    }
                } finally {
                    writingClients.remove(client)
                }
            }
        }
    }

    private fun lanPayload(state: OutgoingState): String = JSONObject()
        .put("type", "state")
        .put("from", selfId)
        .put("source_id", state.sourceId.take(128))
        .put("item_id", state.itemId.take(256))
        .put("episode_id", state.episodeId.take(256))
        .put("episode_index", state.episodeIndex.coerceAtLeast(0))
        .put("title", state.title.take(200))
        .put("cover", state.cover.take(2048))
        .put("playing", state.playing)
        .put("position", state.positionMs.coerceAtLeast(0L))
        .put("speed", safeSpeed(state.speed.toDouble()).toDouble())
        .put("seek_at", state.seekAt.coerceAtLeast(0L))
        .put("members", membersJson(lastMembers))
        .toString()

    private fun broadcastCurrent() {
        if (!isHost || !isActive) return
        val state = lastState ?: return
        updateMembers(buildMembers())
        sendLanState(state)
        if (wanReady && guestRecently()) publishWan(state)
    }

    private fun buildMembers(): List<Member> {
        val seen = HashSet<String>()
        val list = ArrayList<Member>()
        fun add(member: Member) {
            if (seen.add(member.id)) list.add(member)
        }
        add(hostMember)
        synchronized(lanMembers) {
            lanMembers.forEach { (id, name) -> add(Member(id, name, host = false)) }
        }
        synchronized(wanGuests) {
            wanGuests.forEach { (id, guest) -> add(Member(id, guest.name, host = false)) }
        }
        return list
    }

    private fun updateMembers(members: List<Member>) {
        if (lastMembers == members) return
        lastMembers = members
        post { listener?.onMembersChanged(members) }
    }

    private fun membersJson(members: List<Member>): JSONArray {
        val array = JSONArray()
        members.forEach { member ->
            array.put(
                JSONObject()
                    .put("id", member.id)
                    .put("name", member.name)
                    .put("host", member.host),
            )
        }
        return array
    }

    private fun parseMembers(json: JSONObject): List<Member> {
        val array = json.optJSONArray("members") ?: return emptyList()
        val count = array.length().coerceAtMost(MAX_REMOTE_MEMBERS)
        val members = ArrayList<Member>(count)
        for (i in 0 until count) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").take(64)
            val name = obj.optString("name").ifBlank { "Android" }.take(40)
            if (id.isNotEmpty()) members.add(Member(id, name, obj.optBoolean("host")))
        }
        return members
    }

    private fun publishWan(state: OutgoingState) {
        val payload = JSONObject()
            .put("v", 1)
            .put("type", "state")
            .put("room", roomCode)
            .put("from", selfId)
            .put("source_id", state.sourceId.take(128))
            .put("item_id", state.itemId.take(256))
            .put("episode_id", state.episodeId.take(256))
            .put("episode_index", state.episodeIndex.coerceAtLeast(0))
            .put("title", state.title.take(200))
            .put("cover", state.cover.take(2048))
            .put("playing", state.playing)
            .put("position", state.positionMs.coerceAtLeast(0L))
            .put("speed", safeSpeed(state.speed.toDouble()).toDouble())
            .put("seek_at", state.seekAt.coerceAtLeast(0L))
            .put("members", membersJson(lastMembers))
            .put("sent_at", System.currentTimeMillis())
            .toString()
        publishWanEncrypted(stateTopic(roomCode), payload)
    }

    private fun publishWanEncrypted(topic: String, payload: String) {
        val envelope = TogetherRelayCrypto.seal(roomCode, payload) ?: return
        wan?.publish(topic, envelope)
    }

    private fun guestRecently(): Boolean =
        System.currentTimeMillis() - lastWanGuestAt < WAN_GUEST_TTL_MS

    private fun pruneWanGuests(now: Long): Boolean {
        var changed = false
        val iterator = wanGuests.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.seenAt > WAN_GUEST_TTL_MS) {
                iterator.remove()
                changed = true
            }
        }
        return changed
    }

    private fun reportRelayIssue() {
        if (!isActive) return
        if (relayErrorReported) return
        relayErrorReported = true
        post {
            listener?.onError(
                if (isHost) "跨网络中继连接失败，同一 Wi-Fi 仍可一起看" else "跨网络中继连接中断，正在重连…",
            )
        }
    }

    private fun notifyGuestCount() {
        val count = synchronized(clients) { clients.size } +
            synchronized(wanGuests) { wanGuests.size }
        listener?.onGuestCount(count)
    }

    private fun post(block: () -> Unit) {
        handler.post(block)
    }

    private fun stateTopic(code: String) = TogetherRelayCrypto.stateTopic(code)

    private fun presenceTopic(code: String) = TogetherRelayCrypto.presenceTopic(code)

    private fun relayConfigured(): Boolean =
        relayUrl.startsWith("ws://") || relayUrl.startsWith("wss://")

    private companion object {
        const val MAX_LAN_CLIENTS = 16
        const val MAX_LAN_LINE_CHARS = 64 * 1024
        const val MAX_REMOTE_MEMBERS = 64
        const val SERVICE_TYPE = "_freeplayer._tcp"
        const val LAN_LOOKUP_MS = 2_500L
        const val WAN_JOIN_TIMEOUT_MS = 12_000L
        const val WAN_GUEST_TTL_MS = 15_000L
    }

    private fun safeSpeed(value: Double): Float {
        val speed = value.toFloat()
        return if (speed.isFinite() && speed in 0.25f..4.0f) speed else 1.0f
    }

    private fun readBoundedLine(reader: BufferedReader, maxChars: Int): String? {
        val out = StringBuilder()
        while (true) {
            val value = reader.read()
            if (value < 0) return if (out.isEmpty()) null else out.toString()
            if (value == '\n'.code) return out.toString()
            if (value == '\r'.code) continue
            if (out.length >= maxChars) throw IOException("LAN line too long")
            out.append(value.toChar())
        }
    }
}