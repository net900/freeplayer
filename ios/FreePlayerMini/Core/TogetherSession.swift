import Foundation
import Network
import UIKit

struct TogetherRemoteState: Equatable {
    var itemId: String
    var episodeId: String
    var playing: Bool
    var positionMs: Int64
    var speed: Double
    var sourceId: String
    var title: String
    var cover: String
    var episodeIndex: Int
    var viaRelay: Bool
    var seekAt: Int64
    var hostId: String
}

struct TogetherMember: Identifiable, Equatable {
    let id: String
    let name: String
    let host: Bool
}

private struct TogetherOutgoingState {
    var sourceId: String
    var itemId: String
    var episodeId: String
    var playing: Bool
    var positionMs: Int64
    var speed: Double
    var title: String
    var cover: String
    var episodeIndex: Int
    var seekAt: Int64
}

private final class TogetherLanPeer: @unchecked Sendable {
    let id = UUID().uuidString
    let connection: NWConnection
    var memberId = ""
    var name = ""
    private let queue: DispatchQueue
    private var buffer = Data()
    private var closed = false
    private let lock = NSLock()
    private var onLine: ((String) -> Void)?
    private var onClosed: (() -> Void)?
    private var onReady: (() -> Void)?

    init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    func start(onReady: (() -> Void)? = nil, onLine: @escaping (String) -> Void,
               onClosed: @escaping () -> Void) {
        self.onReady = onReady
        self.onLine = onLine
        self.onClosed = onClosed
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.onReady?()
            case .failed, .cancelled:
                self.notifyClosed()
            default:
                break
            }
        }
        connection.start(queue: queue)
        receive()
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let data, !data.isEmpty {
                self.buffer.append(data)
                while let newline = self.buffer.firstIndex(of: 0x0a) {
                    let lineData = self.buffer[self.buffer.startIndex..<newline]
                    self.buffer.removeSubrange(self.buffer.startIndex...newline)
                    guard lineData.count <= 65_536 else {
                        self.close()
                        return
                    }
                    if let line = String(data: lineData, encoding: .utf8) {
                        let trimmed = line.trimmingCharacters(in: CharacterSet(charactersIn: "\r\n"))
                        if !trimmed.isEmpty { self.onLine?(trimmed) }
                    }
                }
                if self.buffer.count > 65_536 {
                    self.close()
                    return
                }
            }
            if isComplete || error != nil {
                self.notifyClosed()
            } else {
                self.receive()
            }
        }
    }

    func sendLine(_ line: String) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        guard !isClosed else { return }
        connection.send(content: Data((line + "\n").utf8),
                        completion: .contentProcessed { _ in })
    }

    func close() {
        connection.cancel()
        notifyClosed()
    }

    private func notifyClosed() {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        closed = true
        let handler = onClosed
        onClosed = nil
        lock.unlock()
        handler?()
    }
}

/// "Watch together" room with LAN Bonjour/TCP direct sync and a public MQTT
/// WSS relay for guests on other networks. Host is authoritative; guests
/// follow play/pause/seek/episode/speed state. No media is relayed.
@MainActor
final class TogetherSession: ObservableObject {
    @Published private(set) var isActive = false
    @Published private(set) var isHost = false
    @Published private(set) var roomCode = ""
    @Published private(set) var viaRelay = false
    @Published private(set) var joined = false
    @Published private(set) var members: [TogetherMember] = []
    @Published private(set) var remoteState: TogetherRemoteState?
    @Published private(set) var statusMessage = ""
    @Published private(set) var errorMessage = ""

    private static let serviceType = "_freeplayer._tcp"
    private static let lanLookupNanoseconds: UInt64 = 2_500_000_000
    private static let wanJoinTimeoutNanoseconds: UInt64 = 12_000_000_000
    private static let wanGuestTTL: TimeInterval = 15
    private static let relayURL = URL(string: "wss://broker.emqx.io:8084/mqtt")!

    let localId: String
    private let localName: String
    private let lanQueue = DispatchQueue(label: "fp.together.lan", qos: .userInitiated)

    private var listener: NWListener?
    private var browser: NWBrowser?
    private var peers: [String: TogetherLanPeer] = [:]
    private var clientPeer: TogetherLanPeer?
    private var lanMembers: [String: String] = [:]
    private var wan: TogetherMqttClient?
    private var wanReady = false
    private var wanGuests: [String: (name: String, seenAt: Date)] = [:]
    private var lastWanGuestAt: Date?
    private var lastRemoteStateAt: Date?
    private var remoteHostId = ""
    private var lastState: TogetherOutgoingState?
    private var lanJoined = false
    private var relayErrorReported = false

    private var lanFallbackTask: Task<Void, Never>?
    private var joinTimeoutTask: Task<Void, Never>?
    private var helloTask: Task<Void, Never>?
    private var watchdogTask: Task<Void, Never>?
    private var pruneTask: Task<Void, Never>?

    init(selfId: String = "") {
        let trimmed = selfId.trimmingCharacters(in: .whitespacesAndNewlines)
        self.localId = trimmed.isEmpty ? "fp-" + String(UUID().uuidString.prefix(8)).lowercased() : String(trimmed.prefix(64))
        let device = UIDevice.current.name.trimmingCharacters(in: .whitespacesAndNewlines)
        self.localName = device.isEmpty ? "iPhone" : String(device.prefix(40))
    }

    var stateTopic: String? { TogetherRelayCrypto.shared.stateTopic(roomCode) }
    var presenceTopic: String? { TogetherRelayCrypto.shared.presenceTopic(roomCode) }
    var memberSummary: String {
        let others = members.filter { $0.id != localId }
        let names = (others.isEmpty ? members : others).map(\.name).filter { !$0.isEmpty }
        let first = names.first ?? "成员"
        if members.count <= 1 { return "1 人 · \(first)" }
        let shown = names.prefix(2).joined(separator: "、") + (names.count > 2 ? "…" : "")
        return "\(members.count) 人 · \(shown)"
    }

    // MARK: - lifecycle

    /// UI acceptance fixture: install an already-joined guest state without
    /// opening LAN sockets or the public relay. Used only by `-fp-ui-fixture`.
    func configureUiTestGuest(roomCode: String, state: TogetherRemoteState) {
        stopInternal(notify: false)
        self.roomCode = roomCode
        isHost = false
        isActive = true
        joined = true
        viaRelay = false
        lanJoined = false
        remoteHostId = state.hostId
        members = [
            TogetherMember(id: state.hostId, name: "测试房主", host: true),
            TogetherMember(id: localId, name: localName, host: false),
        ]
        remoteState = state
        statusMessage = "已通过跨网络中继加入，跟随房主播放"
        errorMessage = ""
    }

    @discardableResult
    func host() -> String {
        stopInternal(notify: false)
        roomCode = String(Int.random(in: 10_000_000...99_999_999))
        isHost = true
        isActive = true
        joined = true
        viaRelay = false
        lanJoined = false
        errorMessage = ""
        statusMessage = "房间已创建，把房号发给朋友即可加入"
        members = [TogetherMember(id: localId, name: localName, host: true)]
        remoteHostId = localId
        startLanHost()
        startWanHost()
        return roomCode
    }

    @discardableResult
    func join(_ rawCode: String) -> Bool {
        let code = rawCode.trimmingCharacters(in: .whitespacesAndNewlines)
        guard code.count == 8, code.allSatisfy({ $0.isNumber }) else {
            errorMessage = "输入 8 位房号"
            return false
        }
        stopInternal(notify: false)
        roomCode = code
        isHost = false
        isActive = true
        joined = false
        viaRelay = false
        lanJoined = false
        remoteState = nil
        remoteHostId = ""
        lastRemoteStateAt = nil
        errorMessage = ""
        statusMessage = "同一 Wi-Fi 正在查找房间…"
        members = []
        startLanDiscovery()
        lanFallbackTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: Self.lanLookupNanoseconds)
            guard let self, !Task.isCancelled else { return }
            if self.isActive && !self.joined && !self.lanJoined && !self.isHost {
                self.fallbackToWan()
            }
        }
        return true
    }

    func stop() {
        stopInternal(notify: true)
    }

    private func stopInternal(notify: Bool) {
        let wasHost = isHost && isActive
        if wasHost {
            let bye: JSONObject = [
                "v": 1, "type": "bye", "from": localId, "room": roomCode,
            ]
            if let text = jsonStringify(bye) {
                let line = text
                for peer in peers.values { peer.sendLine(line) }
                publishWanEncrypted(topic: stateTopic, payload: text)
            }
        }
        lanFallbackTask?.cancel(); lanFallbackTask = nil
        joinTimeoutTask?.cancel(); joinTimeoutTask = nil
        helloTask?.cancel(); helloTask = nil
        watchdogTask?.cancel(); watchdogTask = nil
        pruneTask?.cancel(); pruneTask = nil
        listener?.cancel(); listener = nil
        browser?.cancel(); browser = nil
        for peer in peers.values { peer.close() }
        peers.removeAll()
        clientPeer?.close()
        clientPeer = nil
        wan?.stop()
        wan = nil
        wanReady = false
        wanGuests.removeAll()
        lanMembers.removeAll()
        lastWanGuestAt = nil
        lastRemoteStateAt = nil
        remoteHostId = ""
        lastState = nil
        relayErrorReported = false
        lanJoined = false
        isActive = false
        isHost = false
        joined = false
        viaRelay = false
        roomCode = ""
        members = []
        remoteState = nil
        if notify { statusMessage = "" }
    }

    // MARK: - host broadcast

    func broadcast(itemId: String, episodeId: String, playing: Bool, positionMs: Int64,
                   speed: Double, sourceId: String, title: String, cover: String,
                   episodeIndex: Int, seekAt: Int64) {
        guard isHost, isActive else { return }
        let state = TogetherOutgoingState(
            sourceId: String(sourceId.prefix(128)),
            itemId: String(itemId.prefix(256)),
            episodeId: String(episodeId.prefix(256)),
            playing: playing,
            positionMs: max(0, positionMs),
            speed: Self.safeSpeed(speed),
            title: String(title.prefix(200)),
            cover: String(cover.prefix(2048)),
            episodeIndex: max(0, episodeIndex),
            seekAt: max(0, seekAt)
        )
        lastState = state
        updateMembers(buildMembers())
        sendLanState(state)
        if wanReady, let last = lastWanGuestAt, Date().timeIntervalSince(last) < Self.wanGuestTTL {
            publishWan(state)
        }
    }

    private func sendLanState(_ state: TogetherOutgoingState) {
        guard !peers.isEmpty, let line = lanPayload(state) else { return }
        for peer in peers.values { peer.sendLine(line) }
    }

    private func lanPayload(_ state: TogetherOutgoingState) -> String? {
        let payload: JSONObject = [
            "type": "state", "from": localId,
            "source_id": state.sourceId, "item_id": state.itemId, "episode_id": state.episodeId,
            "episode_index": state.episodeIndex, "title": state.title, "cover": state.cover,
            "playing": state.playing, "position": state.positionMs, "speed": state.speed,
            "seek_at": state.seekAt, "members": membersJson(members),
        ]
        return jsonStringify(payload)
    }

    private func publishWan(_ state: TogetherOutgoingState) {
        let payload: JSONObject = [
            "v": 1, "type": "state", "room": roomCode, "from": localId,
            "source_id": state.sourceId, "item_id": state.itemId, "episode_id": state.episodeId,
            "episode_index": state.episodeIndex, "title": state.title, "cover": state.cover,
            "playing": state.playing, "position": state.positionMs, "speed": state.speed,
            "seek_at": state.seekAt, "members": membersJson(members),
            "sent_at": Int64(Date().timeIntervalSince1970 * 1000),
        ]
        if let text = jsonStringify(payload) { publishWanEncrypted(topic: stateTopic, payload: text) }
    }

    private func publishWanEncrypted(topic: String?, payload: String) {
        guard let topic = topic ?? stateTopic,
              let envelope = TogetherRelayCrypto.shared.seal(code: roomCode, plaintext: payload) else { return }
        wan?.publish(topic: topic, payload: envelope)
    }

    // MARK: - LAN host

    private func startLanHost() {
        do {
            let params = NWParameters.tcp
            let listener = try NWListener(using: params, on: .any)
            listener.service = NWListener.Service(name: "FP-\(roomCode)", type: Self.serviceType)
            listener.newConnectionHandler = { [weak self] connection in
                Task { @MainActor in self?.acceptPeer(connection) }
            }
            listener.stateUpdateHandler = { [weak self] state in
                if case .failed = state {
                    Task { @MainActor in
                        self?.reportError("局域网广播失败，跨网络仍可加入")
                    }
                }
            }
            self.listener = listener
            listener.start(queue: lanQueue)
        } catch {
            reportError("局域网端口创建失败，跨网络仍可加入")
        }
    }

    private func acceptPeer(_ connection: NWConnection) {
        guard isHost, isActive, peers.count < 16 else {
            connection.cancel()
            return
        }
        let peer = TogetherLanPeer(connection: connection, queue: lanQueue)
        peers[peer.id] = peer
        peer.start(onLine: { [weak self, weak peer] line in
            guard let peer else { return }
            Task { @MainActor in self?.handleHostLine(line, peer: peer) }
        }, onClosed: { [weak self, weak peer] in
            guard let peer else { return }
            Task { @MainActor in self?.removePeer(peer) }
        })
    }

    private func handleHostLine(_ line: String, peer: TogetherLanPeer) {
        guard let json = parseJSONObject(Data(line.utf8)),
              json.str("type") == "hello", json.str("room") == roomCode else { return }
        let from = String(json.str("from").prefix(64))
        guard !from.isEmpty, from != localId else { return }
        let name = String((json.str("name").isEmpty ? "iPhone" : json.str("name")).prefix(40))
        peer.memberId = from
        peer.name = name
        lanMembers[from] = name
        updateMembers(buildMembers())
        notifyGuestCount()
        if let state = lastState {
            sendLanState(state)
        }
    }

    private func removePeer(_ peer: TogetherLanPeer) {
        peers.removeValue(forKey: peer.id)
        if !peer.memberId.isEmpty {
            let stillConnected = peers.values.contains { $0.memberId == peer.memberId }
            if !stillConnected { lanMembers.removeValue(forKey: peer.memberId) }
        }
        if isHost && isActive {
            updateMembers(buildMembers())
            notifyGuestCount()
            if let state = lastState { sendLanState(state) }
        }
    }

    private func notifyGuestCount() {
        guard isHost, isActive else { return }
        let count = peers.count + wanGuests.count
        statusMessage = count > 0 ? "\(count + 1) 人一起看" : "房间已创建，把房号发给朋友即可加入"
    }

    // MARK: - LAN guest

    private func startLanDiscovery() {
        let expected = roomCode
        let params = NWParameters.tcp
        let browser = NWBrowser(for: .bonjour(type: Self.serviceType, domain: nil), using: params)
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            Task { @MainActor in
                guard let self, self.isActive, self.roomCode == expected,
                      !self.joined, !self.lanJoined, self.clientPeer == nil else { return }
                for result in results {
                    if case let .service(name, _, _, _) = result.endpoint,
                       name.hasPrefix("FP-\(expected)") {
                        self.stopLanDiscovery()
                        self.connectLan(endpoint: result.endpoint, expectedCode: expected)
                        return
                    }
                }
            }
        }
        browser.stateUpdateHandler = { [weak self] state in
            if case .failed = state {
                Task { @MainActor in
                    guard let self, self.isActive, self.roomCode == expected,
                          !self.joined, !self.lanJoined else { return }
                    self.fallbackToWan()
                }
            }
        }
        self.browser = browser
        browser.start(queue: lanQueue)
    }

    private func stopLanDiscovery() {
        browser?.cancel()
        browser = nil
    }

    private func connectLan(endpoint: NWEndpoint, expectedCode: String) {
        let connection = NWConnection(to: endpoint, using: .tcp)
        let peer = TogetherLanPeer(connection: connection, queue: lanQueue)
        clientPeer = peer
        peer.start(onReady: { [weak self, weak peer] in
            guard let self, let peer else { return }
            Task { @MainActor in
                guard self.isActive, self.roomCode == expectedCode, !self.isHost else {
                    peer.close()
                    return
                }
                self.lanJoined = true
                self.joined = true
                self.viaRelay = false
                self.statusMessage = "已通过同一 Wi-Fi 加入，跟随房主播放"
                self.clientPeer = peer
                self.lanFallbackTask?.cancel(); self.lanFallbackTask = nil
                self.joinTimeoutTask?.cancel(); self.joinTimeoutTask = nil
                self.helloTask?.cancel(); self.helloTask = nil
                self.watchdogTask?.cancel(); self.watchdogTask = nil
                self.stopLanDiscovery()
                self.wan?.stop(); self.wan = nil; self.wanReady = false
                self.sendLanHello(peer)
            }
        }, onLine: { [weak self] line in
            Task { @MainActor in self?.handleGuestLine(line) }
        }, onClosed: { [weak self, weak peer] in
            Task { @MainActor in
                guard let self, let peer, self.clientPeer === peer else { return }
                self.handleGuestConnectionLost()
            }
        })
    }

    private func sendLanHello(_ peer: TogetherLanPeer) {
        let payload: JSONObject = [
            "type": "hello", "room": roomCode, "from": localId, "name": localName,
        ]
        if let text = jsonStringify(payload) { peer.sendLine(text) }
    }

    private func handleGuestLine(_ line: String) {
        guard let json = parseJSONObject(Data(line.utf8)) else { return }
        let type = json.str("type")
        let expected = roomCode
        guard isActive, roomCode == expected, !isHost else { return }
        if type == "bye" {
            reportError("房主已结束房间")
            stopInternal(notify: false)
            return
        }
        guard type == "state" else { return }
        let state = remoteState(from: json, viaRelay: false)
        guard validHost(state) else { return }
        lastRemoteStateAt = Date()
        if !joined {
            joined = true
            viaRelay = false
        }
        updateMembers(parseMembers(json))
        remoteState = state
    }

    private func handleGuestConnectionLost() {
        guard isActive, !isHost else { return }
        clientPeer = nil
        lanJoined = false
        if !viaRelay && remoteHostId.isEmpty {
            joined = false
            fallbackToWan()
        } else if !viaRelay {
            joined = false
            fallbackToWan()
        }
    }

    private func fallbackToWan() {
        guard isActive, !joined, !lanJoined, wan == nil, !isHost else { return }
        stopLanDiscovery()
        statusMessage = "同一 Wi-Fi 未找到房间，正在通过跨网络中继连接…"
        let client = TogetherMqttClient(
            url: Self.relayURL,
            onReady: { [weak self] in
                Task { @MainActor in
                    guard let self, self.isActive, !self.isHost else { return }
                    self.wanReady = true
                    self.relayErrorReported = false
                    self.sendWanHello()
                    self.startHelloLoop()
                }
            },
            onMessage: { [weak self] topic, payload in
                Task { @MainActor in
                    guard let self, self.isActive, !self.isHost else { return }
                    guard topic == self.stateTopic,
                          let text = TogetherRelayCrypto.shared.open(code: self.roomCode, envelope: payload) else { return }
                    self.handleWanGuestState(text)
                }
            },
            onLost: { [weak self] reason in
                Task { @MainActor in
                    self?.reportRelayIssue(guest: true, reason: reason)
                }
            }
        )
        wan = client
        client.start(subscribeTopics: stateTopic.map { [$0] } ?? [])
        joinTimeoutTask?.cancel()
        joinTimeoutTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: Self.wanJoinTimeoutNanoseconds)
            guard let self, !Task.isCancelled else { return }
            if self.isActive && !self.joined && !self.isHost {
                self.reportError("没有找到房间，请确认房号和网络")
                self.stopInternal(notify: false)
            }
        }
    }

    private func sendWanHello() {
        guard isActive, !isHost, let topic = presenceTopic else { return }
        let payload: JSONObject = [
            "v": 1, "type": "hello", "room": roomCode, "from": localId, "name": localName,
        ]
        if let text = jsonStringify(payload) { publishWanEncrypted(topic: topic, payload: text) }
    }

    private func startHelloLoop() {
        helloTask?.cancel()
        helloTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                guard let self, !Task.isCancelled else { return }
                let active = self.isActive && !self.isHost
                if active { self.sendWanHello() } else { return }
            }
        }
    }

    private func handleWanGuestState(_ payload: String) {
        guard !lanJoined, !isHost,
              let json = parseJSONObject(Data(payload.utf8)),
              json.str("room") == roomCode, json.str("from") != localId else { return }
        let type = json.str("type")
        if type == "bye" {
            reportError("房主已结束房间")
            stopInternal(notify: false)
            return
        }
        guard type == "state" else { return }
        let state = remoteState(from: json, viaRelay: true)
        guard validHost(state) else { return }
        lastRemoteStateAt = Date()
        if !joined {
            joined = true
            viaRelay = true
            joinTimeoutTask?.cancel(); joinTimeoutTask = nil
            statusMessage = "已通过跨网络中继加入，跟随房主播放"
            startWanWatchdog()
        }
        updateMembers(parseMembers(json))
        remoteState = state
    }

    private func validHost(_ state: TogetherRemoteState) -> Bool {
        let host = state.hostId
        if !host.isEmpty {
            if remoteHostId.isEmpty {
                remoteHostId = host
            } else if remoteHostId != host {
                return false
            }
        }
        return true
    }

    private func startWanWatchdog() {
        guard watchdogTask == nil else { return }
        watchdogTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                guard let self, !Task.isCancelled else { return }
                guard self.isActive, !self.isHost, !self.lanJoined else { return }
                if let last = self.lastRemoteStateAt, Date().timeIntervalSince(last) > 7 {
                    self.reportError("房主已离开或网络中断")
                    self.stopInternal(notify: false)
                    return
                }
            }
        }
    }

    private func remoteState(from json: JSONObject, viaRelay: Bool) -> TogetherRemoteState {
        let playing = json.bool("playing")
        var position = max(0, json.long("position"))
        if viaRelay, playing {
            let sentAt = json.long("sent_at")
            if sentAt > 0 {
                let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                position += min(3000, max(0, nowMs - sentAt))
            }
        }
        return TogetherRemoteState(
            itemId: String(json.str("item_id").prefix(256)),
            episodeId: String(json.str("episode_id").prefix(256)),
            playing: playing,
            positionMs: position,
            speed: Self.safeSpeed(json.dbl("speed", 1.0)),
            sourceId: String(json.str("source_id").prefix(128)),
            title: String(json.str("title").prefix(200)),
            cover: String(json.str("cover").prefix(2048)),
            episodeIndex: max(0, json.int("episode_index")),
            viaRelay: viaRelay,
            seekAt: max(0, json.long("seek_at")),
            hostId: String(json.str("from").prefix(64))
        )
    }

    // MARK: - WAN host

    private func startWanHost() {
        let client = TogetherMqttClient(
            url: Self.relayURL,
            onReady: { [weak self] in
                Task { @MainActor in
                    guard let self, self.isActive, self.isHost else { return }
                    self.wanReady = true
                    self.relayErrorReported = false
                    self.pruneWanGuests()
                    if let state = self.lastState,
                       let last = self.lastWanGuestAt,
                       Date().timeIntervalSince(last) < Self.wanGuestTTL {
                        self.publishWan(state)
                    }
                }
            },
            onMessage: { [weak self] topic, payload in
                Task { @MainActor in
                    guard let self, self.isActive, self.isHost else { return }
                    guard topic == self.presenceTopic,
                          let text = TogetherRelayCrypto.shared.open(code: self.roomCode, envelope: payload) else { return }
                    self.handleWanHello(text)
                }
            },
            onLost: { [weak self] reason in
                Task { @MainActor in
                    self?.reportRelayIssue(guest: false, reason: reason)
                }
            }
        )
        wan = client
        client.start(subscribeTopics: presenceTopic.map { [$0] } ?? [])
        pruneTask?.cancel()
        pruneTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                guard let self, !Task.isCancelled else { return }
                if self.isActive && self.isHost {
                    if self.pruneWanGuests() {
                        self.updateMembers(self.buildMembers())
                        self.notifyGuestCount()
                        if let state = self.lastState { self.publishWan(state) }
                    }
                } else {
                    return
                }
            }
        }
    }

    private func handleWanHello(_ payload: String) {
        guard let json = parseJSONObject(Data(payload.utf8)),
              json.str("type") == "hello", json.str("room") == roomCode else { return }
        let from = String(json.str("from").prefix(64))
        guard !from.isEmpty, from != localId else { return }
        let name = String((json.str("name").isEmpty ? "iPhone" : json.str("name")).prefix(40))
        let now = Date()
        wanGuests[from] = (name, now)
        lastWanGuestAt = now
        updateMembers(buildMembers())
        notifyGuestCount()
        if let state = lastState { publishWan(state) }
    }

    private func pruneWanGuests() -> Bool {
        let cutoff = Date().addingTimeInterval(-Self.wanGuestTTL)
        let before = wanGuests.count
        wanGuests = wanGuests.filter { $0.value.seenAt >= cutoff }
        return wanGuests.count != before
    }

    private func reportRelayIssue(guest: Bool, reason: String) {
        guard isActive, !relayErrorReported else { return }
        relayErrorReported = true
        reportError(guest ? "跨网络中继连接中断，正在重连…" : "跨网络中继连接失败，同一 Wi-Fi 仍可一起看")
    }

    // MARK: - members

    private func buildMembers() -> [TogetherMember] {
        var list: [TogetherMember] = [TogetherMember(id: localId, name: localName, host: true)]
        var seen = Set<String>([localId])
        for (id, name) in lanMembers where seen.insert(id).inserted {
            list.append(TogetherMember(id: id, name: name, host: false))
        }
        for (id, guest) in wanGuests where seen.insert(id).inserted {
            list.append(TogetherMember(id: id, name: guest.name, host: false))
        }
        return list
    }

    private func updateMembers(_ next: [TogetherMember]) {
        let bounded = Array(next.prefix(64))
        if members != bounded { members = bounded }
    }

    private func membersJson(_ list: [TogetherMember]) -> [JSONObject] {
        list.prefix(64).map { member in
            ["id": member.id, "name": member.name, "host": member.host]
        }
    }

    private func parseMembers(_ json: JSONObject) -> [TogetherMember] {
        guard let rows = json.arr("members") else { return [] }
        var out: [TogetherMember] = []
        for row in rows.prefix(64) {
            guard let item = row as? JSONObject else { continue }
            let id = String(item.str("id").prefix(64))
            let name = String((item.str("name").isEmpty ? "iPhone" : item.str("name")).prefix(40))
            if !id.isEmpty { out.append(TogetherMember(id: id, name: name, host: item.bool("host"))) }
        }
        return out
    }

    private func reportError(_ message: String) {
        errorMessage = message
    }

    private static func safeSpeed(_ value: Double) -> Double {
        guard value.isFinite, (0.25...4.0).contains(value) else { return 1.0 }
        return value
    }
}
