import Foundation

/// Minimal MQTT 3.1.1 publisher/subscriber over a WebSocket (QoS 0 only),
/// used by the cross-network "watch together" relay.
final class TogetherMqttClient: NSObject, URLSessionWebSocketDelegate, @unchecked Sendable {
    private let url: URL
    private let onReady: () -> Void
    private let onMessage: (String, String) -> Void
    private let onLost: (String) -> Void

    private let lock = NSLock()
    private var topics: [String] = []
    private var session: URLSession?
    private var socket: URLSessionWebSocketTask?
    private var active = false
    private var ready = false
    private var attempt = 0
    private var keepaliveTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var handshakeTask: Task<Void, Never>?
    private var reader = TogetherMqttReader()

    private static let maxMessageBytes = 256 * 1024

    init(url: URL, onReady: @escaping () -> Void,
         onMessage: @escaping (String, String) -> Void,
         onLost: @escaping (String) -> Void) {
        self.url = url
        self.onReady = onReady
        self.onMessage = onMessage
        self.onLost = onLost
        super.init()
    }

    deinit {
        stop()
    }

    func start(subscribeTopics: [String]) {
        lock.lock()
        if active {
            lock.unlock()
            return
        }
        topics = subscribeTopics
        active = true
        lock.unlock()
        open()
    }

    func publish(topic: String, payload: String) {
        guard let bytes = Self.publishPacket(topic: topic, payload: payload) else { return }
        lock.lock()
        let task = socket
        let isReady = ready
        lock.unlock()
        guard isReady, let task else { return }
        task.send(.data(bytes)) { _ in }
    }

    func stop() {
        lock.lock()
        active = false
        ready = false
        reconnectTask?.cancel(); reconnectTask = nil
        keepaliveTask?.cancel(); keepaliveTask = nil
        handshakeTask?.cancel(); handshakeTask = nil
        let current = socket
        let currentSession = session
        socket = nil
        session = nil
        lock.unlock()
        current?.cancel(with: .normalClosure, reason: nil)
        currentSession?.invalidateAndCancel()
    }

    private var isActive: Bool {
        lock.lock()
        defer { lock.unlock() }
        return active
    }

    private var clientId: String {
        "fp-" + String(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12)).lowercased()
    }

    private func open() {
        guard isActive else { return }
        lock.lock()
        let requestTopics = topics
        let oldSession = session
        let oldSocket = socket
        oldSocket?.cancel(with: .goingAway, reason: nil)
        oldSession?.invalidateAndCancel()
        session = nil
        socket = nil
        ready = false
        lock.unlock()
        var request = URLRequest(url: url, timeoutInterval: 12)
        request.setValue("mqtt", forHTTPHeaderField: "Sec-WebSocket-Protocol")
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 12
        configuration.httpShouldSetCookies = false
        let newSession = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
        let task = newSession.webSocketTask(with: request)
        lock.lock()
        session = newSession
        socket = task
        lock.unlock()
        task.resume()
        receiveLoop(task)
        handshakeTask?.cancel()
        let timeoutMs = UUID()
        handshakeTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 10_000_000_000)
            guard let self, !Task.isCancelled else { return }
            self.lock.lock()
            let shouldRetry = self.active && !self.ready && self.socket === task
            let same = self.handshakeToken == timeoutMs
            self.lock.unlock()
            if shouldRetry, same {
                task.cancel(with: .goingAway, reason: nil)
                self.lost("中继握手超时")
            }
        }
        lock.lock()
        handshakeToken = timeoutMs
        lock.unlock()
        _ = requestTopics
    }

    private var handshakeToken: UUID?

    private func receiveLoop(_ task: URLSessionWebSocketTask) {
        Task { [weak self] in
            while let self, !Task.isCancelled {
                do {
                    let message = try await task.receive()
                    guard self.isActive else { return }
                    let bytes: Data?
                    switch message {
                    case .data(let value): bytes = value
                    case .string(let value): bytes = Data(value.utf8)
                    @unknown default: bytes = nil
                    }
                    guard let bytes else { continue }
                    guard bytes.count <= Self.maxMessageBytes else {
                        task.cancel(with: .policyViolation, reason: nil)
                        return
                    }
                    self.feed(bytes)
                } catch {
                    if self.isActive { self.lost("中继连接中断") }
                    return
                }
            }
        }
    }

    private func feed(_ bytes: Data) {
        let packets: [TogetherMqttPacket]
        lock.lock()
        packets = reader.feed(bytes)
        lock.unlock()
        for packet in packets {
            switch packet {
            case .connAck(let code):
                if code != 0 {
                    lost("中继拒绝连接（\(code)）")
                    lock.lock()
                    let task = socket
                    lock.unlock()
                    task?.cancel(with: .protocolError, reason: nil)
                } else {
                    lock.lock()
                    let task = socket
                    let requested = topics
                    lock.unlock()
                    if let task, let data = Self.subscribePacket(topics: requested) {
                        task.send(.data(data)) { _ in }
                    }
                }
            case .subAck(_, let granted):
                if granted & 0x80 != 0 {
                    lost("中继拒绝订阅")
                    return
                }
                lock.lock()
                ready = true
                attempt = 0
                handshakeTask?.cancel()
                handshakeTask = nil
                let task = socket
                lock.unlock()
                startKeepalive(task: task)
                onReady()
            case .publish(let topic, let payload):
                onMessage(topic, payload)
            case .pingResp:
                break
            case .other:
                break
            }
        }
    }

    private func startKeepalive(task: URLSessionWebSocketTask?) {
        keepaliveTask?.cancel()
        keepaliveTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 25_000_000_000)
                guard let self, !Task.isCancelled else { return }
                self.lock.lock()
                let isReady = self.ready && self.active
                let current = self.socket
                self.lock.unlock()
                if isReady, let current { current.send(.data(Self.pingPacket())) { _ in } }
            }
        }
    }

    private func lost(_ reason: String) {
        lock.lock()
        guard active else {
            lock.unlock()
            return
        }
        ready = false
        keepaliveTask?.cancel()
        keepaliveTask = nil
        if reconnectTask != nil {
            lock.unlock()
            return
        }
        attempt += 1
        let waitSeconds = min(15, 1 << min(4, max(0, attempt - 1)))
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(waitSeconds) * 1_000_000_000)
            guard let self, !Task.isCancelled else { return }
            self.lock.lock()
            self.reconnectTask = nil
            let stillActive = self.active
            self.lock.unlock()
            if stillActive { self.open() }
        }
        lock.unlock()
        onLost(reason)
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask,
                    didOpenWithProtocol negotiatedProtocol: String?) {
        guard isActive else {
            webSocketTask.cancel(with: .normalClosure, reason: nil)
            return
        }
        lock.lock()
        reader = TogetherMqttReader()
        lock.unlock()
        if let data = Self.connectPacket(clientId: clientId) {
            webSocketTask.send(.data(data)) { _ in }
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if isActive { lost(error?.localizedDescription ?? "中继连接已关闭") }
    }

    // MARK: - MQTT 3.1.1 packet codec

    private static func packet(_ header: UInt8, body: Data) -> Data {
        var out = Data([header])
        var remaining = body.count
        repeat {
            var digit = UInt8(remaining % 128)
            remaining /= 128
            if remaining > 0 { digit |= 0x80 }
            out.append(digit)
        } while remaining > 0
        out.append(body)
        return out
    }

    private static func appendString(_ value: String, to data: inout Data) {
        let bytes = Array(value.utf8)
        let len = min(bytes.count, 65535)
        data.append(UInt8((len >> 8) & 0xff))
        data.append(UInt8(len & 0xff))
        data.append(contentsOf: bytes.prefix(len))
    }

    private static func connectPacket(clientId: String) -> Data? {
        guard clientId.utf8.count <= 255 else { return nil }
        var body = Data()
        appendString("MQTT", to: &body)
        body.append(4)      // MQTT 3.1.1
        body.append(0x02)   // clean session
        body.append(0)      // keepalive high (60s = 0x003c)
        body.append(60)
        appendString(clientId, to: &body)
        return packet(0x10, body: body)
    }

    private static func subscribePacket(topics: [String]) -> Data? {
        guard !topics.isEmpty else { return nil }
        var body = Data([0, 1]) // packet id 1
        for topic in topics {
            guard topic.utf8.count <= 65535 else { return nil }
            appendString(topic, to: &body)
            body.append(0) // requested QoS 0
        }
        return packet(0x82, body: body)
    }

    private static func publishPacket(topic: String, payload: String) -> Data? {
        let topicBytes = Array(topic.utf8)
        let payloadBytes = Array(payload.utf8)
        guard topicBytes.count <= 65535, topicBytes.count + payloadBytes.count <= 64 * 1024 else { return nil }
        var body = Data()
        appendString(topic, to: &body)
        body.append(contentsOf: payloadBytes)
        return packet(0x30, body: body)
    }

    private static func pingPacket() -> Data { Data([0xC0, 0x00]) }
}

private enum TogetherMqttPacket {
    case connAck(Int)
    case subAck(Int, Int)
    case publish(String, String)
    case pingResp
    case other(Int)
}

private struct TogetherMqttReader {
    private var buffer = Data()
    private static let maxPacket = 64 * 1024

    mutating func feed(_ data: Data) -> [TogetherMqttPacket] {
        guard data.count <= 256 * 1024 else {
            buffer = Data()
            return []
        }
        buffer.append(data)
        if buffer.count > Self.maxPacket + 8 {
            buffer = Data()
            return []
        }
        var messages: [TogetherMqttPacket] = []
        var offset = 0
        while offset < buffer.count {
            guard let remaining = remainingLength(buffer, from: offset + 1),
                  let headerLength = headerLength(buffer, offset: offset) else { break }
            if remaining > Self.maxPacket {
                buffer = Data()
                return []
            }
            let total = headerLength + remaining
            if buffer.count - offset < total { break }
            let start = buffer.index(buffer.startIndex, offsetBy: offset)
            let end = buffer.index(start, offsetBy: total)
            let packet = Data(buffer[start..<end])
            if let message = decode(packet, headerLength: headerLength) { messages.append(message) }
            offset += total
        }
        if offset > 0 {
            let start = buffer.index(buffer.startIndex, offsetBy: offset)
            buffer = Data(buffer[start...])
        }
        return messages
    }

    private func headerLength(_ data: Data, offset: Int) -> Int? {
        guard offset < data.count else { return nil }
        var cursor = offset + 1
        var digits = 0
        while cursor < data.count {
            let byte = data[cursor]
            cursor += 1
            digits += 1
            if digits > 4 { return nil }
            if byte & 0x80 == 0 { return cursor - offset }
        }
        return nil
    }

    private func remainingLength(_ data: Data, from start: Int) -> Int? {
        var value = 0
        var multiplier = 1
        var cursor = start
        for _ in 0..<4 {
            guard cursor < data.count else { return nil }
            let byte = Int(data[cursor])
            cursor += 1
            value += (byte & 0x7f) * multiplier
            if byte & 0x80 == 0 { return value }
            multiplier *= 128
        }
        return nil
    }

    private func decode(_ packet: Data, headerLength: Int) -> TogetherMqttPacket? {
        guard !packet.isEmpty else { return nil }
        let type = Int((packet[0] >> 4) & 0x0f)
        switch type {
        case 2:
            guard packet.count >= headerLength + 2 else { return nil }
            return .connAck(Int(packet[headerLength + 1]))
        case 9:
            guard packet.count >= headerLength + 3 else { return nil }
            let id = (Int(packet[headerLength]) << 8) | Int(packet[headerLength + 1])
            return .subAck(id, Int(packet[headerLength + 2]))
        case 3:
            guard packet.count >= headerLength + 2 else { return nil }
            let qos = (Int(packet[0]) >> 1) & 0x03
            let topicLen = (Int(packet[headerLength]) << 8) | Int(packet[headerLength + 1])
            var cursor = headerLength + 2
            guard packet.count >= cursor + topicLen else { return nil }
            let topicData = packet.subdata(in: cursor..<(cursor + topicLen))
            let topic = String(data: topicData, encoding: .utf8) ?? ""
            cursor += topicLen
            if qos > 0 {
                guard packet.count >= cursor + 2 else { return nil }
                cursor += 2
            }
            let payloadData = packet.subdata(in: cursor..<packet.count)
            let payload = String(data: payloadData, encoding: .utf8) ?? ""
            return .publish(topic, payload)
        case 13:
            return .pingResp
        default:
            return .other(type)
        }
    }
}
