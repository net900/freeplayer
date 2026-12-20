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
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile private var listener: Listener? = null

    @Volatile private var wan: MqttWsClient? = null
    @Volatile private var wanReady = false
    @Volatile private var lanJoined = false
    @Volatile private var joined = false
    @Volatile private var relayErrorReported = false
    @Volatile private var lastWanGuestAt = 0L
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

    /** Detach a finishing Activity without ending the room or clearing a new owner. */
    fun clearListener() {
        listener = null
    }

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
        lanFallbackJob = scope.launch {
            delay(LAN_LOOKUP_MS)
            if (isActive && !joined && !lanJoined) {
                post { fallbackToWan() }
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
        serverJob = null
        clientJob = null
        lanFallbackJob = null
        timeoutJob = null
        guestPruneJob = null
        helloJob = null
        runCatching { server?.close() }
        server = null
        synchronized(clients) {
            clients.forEach { runCatching { it.close() } }
            clients.clear()
        }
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
        val manager = nsd ?: run {
            post { fallbackToWan() }
            return
        }
        var resolved = false
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                post { fallbackToWan() }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                if (resolved || !isActive || joined) return
                if (!info.serviceName.startsWith("FP-$roomCode")) return
                resolved = true
                runCatching {
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            resolved = false
                            post { fallbackToWan() }
                        }

                        override fun onServiceResolved(info: NsdServiceInfo) {
                            if (!isActive || joined) return
                            val host = info.host ?: return
                            scope.launch(Dispatchers.IO) {
                                connectLan(host, info.port)
                            }
                        }
                    })
                }.onFailure { post { fallbackToWan() } }
            }
        }
        discoveryListener = discovery
        runCatching {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        }.onFailure { fallbackToWan() }
    }

    private fun connectLan(host: java.net.InetAddress, port: Int) {
        val socket = Socket()
        val connected = runCatching {
            socket.connect(InetSocketAddress(host, port), 3_000)
        }
        if (connected.isFailure) {
            runCatching { socket.close() }
            post { fallbackToWan() }
            return
        }
        clientSocket = socket
        lanJoined = true
        joined = true
        lanFallbackJob?.cancel()
        sendLanHello(socket)
        post {
            // Prefer the direct socket if it won the race against the relay.
            wan?.stop()
            wan = null
            wanReady = false
            timeoutJob?.cancel()
            helloJob?.cancel()
            lastWanGuestAt = 0L
            synchronized(wanGuests) { wanGuests.clear() }
            stopLanDiscovery()
            listener?.onJoined(false)
        }
        runCatching { readHost(socket) }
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
            client.getInputStream().bufferedReader().useLines { lines ->
                for (line in lines) {
                    val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    if (json.optString("type") != "hello") continue
                    val from = json.optString("from")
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
            .put("from", selfId)
            .put("name", selfName)
            .toString() + "\n"
        runCatching {
            socket.getOutputStream().write(payload.toByteArray())
            socket.getOutputStream().flush()
        }
    }

    private fun readHost(socket: Socket) {
        runCatching {
            socket.getInputStream().bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!isActive) break
                    val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    if (json.optString("type") != "state") continue
                    val state = RemoteState(
                        itemId = json.optString("item_id"),
                        episodeId = json.optString("episode_id"),
                        playing = json.optBoolean("playing"),
                        positionMs = json.optLong("position", 0),
                        speed = json.optDouble("speed", 1.0).toFloat(),
                        sourceId = json.optString("source_id"),
                        title = json.optString("title"),
                        cover = json.optString("cover"),
                        episodeIndex = json.optInt("episode_index", 0),
                        viaRelay = false,
                        seekAt = json.optLong("seek_at", 0L),
                        hostId = json.optString("from"),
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
        // The host left or the LAN socket died: try the internet relay instead
        // of silently showing a frozen frame.
        if (clientSocket === socket && isActive) {
            clientSocket = null
            lanJoined = false
            joined = false
            post { fallbackToWan() }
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
                if (topic == presenceTopic(roomCode)) handleWanHello(payload)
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
                if (topic == stateTopic(roomCode)) handleWanState(payload)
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
        val from = json.optString("from")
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
        if (json.optString("type") != "state") return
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
            itemId = json.optString("item_id"),
            episodeId = json.optString("episode_id"),
            playing = playing,
            positionMs = json.optLong("position", 0) + elapsed,
            speed = json.optDouble("speed", 1.0).toFloat(),
            sourceId = json.optString("source_id"),
            title = json.optString("title"),
            cover = json.optString("cover"),
            episodeIndex = json.optInt("episode_index", 0),
            viaRelay = true,
            seekAt = json.optLong("seek_at", 0L),
            hostId = json.optString("from"),
        )
        val hostId = state.hostId
        if (hostId.isNotEmpty()) {
            if (remoteHostId.isEmpty()) remoteHostId = hostId
            else if (remoteHostId != hostId) return
        }
        if (!joined) {
            joined = true
            timeoutJob?.cancel()
            post { listener?.onJoined(true) }
        }
        updateMembers(parseMembers(json))
        listener?.let { owner -> post { if (listener === owner) owner.onRemoteState(state) } }
    }

    private fun sendHello() {
        if (!isActive || isHost) return
        val payload = JSONObject()
            .put("v", 1)
            .put("type", "hello")
            .put("from", selfId)
            .put("name", selfName)
            .toString()
        wan?.publish(presenceTopic(roomCode), payload)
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
        .put("source_id", state.sourceId)
        .put("item_id", state.itemId)
        .put("episode_id", state.episodeId)
        .put("episode_index", state.episodeIndex)
        .put("title", state.title)
        .put("cover", state.cover)
        .put("playing", state.playing)
        .put("position", state.positionMs)
        .put("speed", state.speed.toDouble())
        .put("seek_at", state.seekAt)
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
        val members = ArrayList<Member>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            val name = obj.optString("name").ifBlank { "Android" }.take(40)
            if (id.isNotEmpty()) members.add(Member(id, name, obj.optBoolean("host")))
        }
        return members
    }

    private fun publishWan(state: OutgoingState) {
        val payload = JSONObject()
            .put("v", 1)
            .put("type", "state")
            .put("from", selfId)
            .put("source_id", state.sourceId)
            .put("item_id", state.itemId)
            .put("episode_id", state.episodeId)
            .put("episode_index", state.episodeIndex)
            .put("title", state.title)
            .put("cover", state.cover)
            .put("playing", state.playing)
            .put("position", state.positionMs)
            .put("speed", state.speed.toDouble())
            .put("seek_at", state.seekAt)
            .put("members", membersJson(lastMembers))
            .put("sent_at", System.currentTimeMillis())
            .toString()
        wan?.publish(stateTopic(roomCode), payload)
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

    private fun stateTopic(code: String) = "fpmini/v1/$code/state"

    private fun presenceTopic(code: String) = "fpmini/v1/$code/presence"

    private fun relayConfigured(): Boolean =
        relayUrl.startsWith("ws://") || relayUrl.startsWith("wss://")

    private companion object {
        const val MAX_LAN_CLIENTS = 16
        const val SERVICE_TYPE = "_freeplayer._tcp"
        const val LAN_LOOKUP_MS = 2_500L
        const val WAN_JOIN_TIMEOUT_MS = 12_000L
        const val WAN_GUEST_TTL_MS = 15_000L
    }
}