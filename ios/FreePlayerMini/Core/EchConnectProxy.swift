import Foundation
import Darwin
import Security
import UIKit

/// Loopback HTTP CONNECT proxy used while the user solves a Cloudflare
/// challenge. The WKWebView keeps the real HTTPS origin (so cookies, CSP,
/// Turnstile site keys and secure-context checks stay intact) and routes the
/// target host plus Cloudflare's Turnstile hosts through this proxy.
///
/// Target-host connections are terminated locally and forwarded through the
/// fail-closed BoringSSL ECH client. Third-party Turnstile hosts are tunneled
/// transparently to DoH-resolved Cloudflare edges so their scripts reach the
/// same clean network path without being MITM'd.
final class EchConnectProxyServer: @unchecked Sendable {
    let host: String
    let initialURL: URL
    let certificateDER: Data

    private let acceptQueue = DispatchQueue(label: "fp.ech.connect.accept", qos: .userInitiated)
    private let workerQueue = DispatchQueue(label: "fp.ech.connect.worker", qos: .userInitiated,
                                            attributes: .concurrent)
    private let stateLock = NSLock()
    private var listenFD: Int32 = -1
    private var tlsServer: UnsafeMutableRawPointer?
    private var stopped = false
    private(set) var port: UInt16 = 0
    private var verified = false
    private var activeConnections = 0
    private var pendingServerFree: UnsafeMutableRawPointer?
    var onVerified: (() -> Void)?

    private static let tunnelDomains: Set<String> = [
        "challenges.cloudflare.com",
        "cloudflareinsights.com",
        "static.cloudflareinsights.com",
        "www.cloudflare.com",
    ]

    private let privateKeyDER: Data

    init(host: String, url: URL) throws {
        let normalized = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        self.host = normalized
        self.initialURL = url
        let material = try EchTLSCertificate.generate(host: normalized)
        self.certificateDER = material.certificateDER
        self.privateKeyDER = material.privateKeyDER
    }

    func start() throws -> URL {
        guard !host.isEmpty, host.range(of: #"\A[a-z0-9.-]+\z"#, options: .regularExpression) != nil else {
            throw SourceError("验证代理主机无效", kind: .parse)
        }
        var errorBuffer = [CChar](repeating: 0, count: 512)
        let cert = [UInt8](certificateDER)
        let key = [UInt8](privateKeyDER)
        let created: UnsafeMutableRawPointer? = cert.withUnsafeBufferPointer { certPtr in
            key.withUnsafeBufferPointer { keyPtr in
                errorBuffer.withUnsafeMutableBufferPointer { errPtr in
                    fp_tls_server_new(certPtr.baseAddress, certPtr.count,
                                      keyPtr.baseAddress, keyPtr.count,
                                      errPtr.baseAddress, errPtr.count)
                }
            }
        }
        guard let created else {
            let detail = errorBuffer.withUnsafeBufferPointer {
                $0.baseAddress.map { String(cString: $0) } ?? ""
            }
            throw SourceError(detail.isEmpty ? "验证代理 TLS 初始化失败" : "验证代理 TLS 初始化失败：\(detail)",
                              kind: .network)
        }

        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else {
            fp_tls_server_free(created)
            throw SourceError("无法创建验证代理", kind: .network)
        }
        var yes: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = 0
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        let bound = withUnsafePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bound == 0, listen(fd, 32) == 0 else {
            close(fd)
            fp_tls_server_free(created)
            throw SourceError("无法启动验证代理", kind: .network)
        }
        var assigned = sockaddr_in()
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        _ = withUnsafeMutablePointer(to: &assigned) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                getsockname(fd, $0, &length)
            }
        }
        let actualPort = UInt16(bigEndian: assigned.sin_port)
        guard actualPort > 0 else {
            close(fd)
            fp_tls_server_free(created)
            throw SourceError("无法获取验证代理端口", kind: .network)
        }
        stateLock.lock()
        port = actualPort
        listenFD = fd
        tlsServer = created
        stateLock.unlock()

        acceptQueue.async { [weak self] in self?.acceptLoop(fd) }
        return initialURL
    }

    func stop() {
        stateLock.lock()
        if stopped {
            stateLock.unlock()
            return
        }
        stopped = true
        let fd = listenFD
        let server = tlsServer
        listenFD = -1
        tlsServer = nil
        var freeNow = false
        if let server {
            if activeConnections == 0 {
                freeNow = true
            } else {
                pendingServerFree = server
            }
        }
        stateLock.unlock()
        if fd >= 0 {
            shutdown(fd, SHUT_RDWR)
            close(fd)
        }
        if freeNow, let server {
            fp_tls_server_free(server)
        }
    }

    private func isStopped() -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return stopped
    }

    private func finishTargetConnection() {
        stateLock.lock()
        activeConnections = max(0, activeConnections - 1)
        let freeServer: UnsafeMutableRawPointer? = activeConnections == 0 ? pendingServerFree : nil
        if freeServer != nil { pendingServerFree = nil }
        stateLock.unlock()
        if let freeServer { fp_tls_server_free(freeServer) }
    }

    private func markVerified() {
        stateLock.lock()
        if verified || stopped {
            stateLock.unlock()
            return
        }
        verified = true
        let callback = onVerified
        stateLock.unlock()
        DispatchQueue.main.async { callback?() }
    }

    private func acceptLoop(_ fd: Int32) {
        while !isStopped() {
            var peer = sockaddr_in()
            var length = socklen_t(MemoryLayout<sockaddr_in>.size)
            let client = withUnsafeMutablePointer(to: &peer) { pointer in
                pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    accept(fd, $0, &length)
                }
            }
            if client < 0 {
                if errno == EINTR { continue }
                if errno == EBADF || errno == EINVAL { break }
                usleep(20_000)
                continue
            }
            workerQueue.async { [weak self] in
                guard let self else {
                    close(client)
                    return
                }
                self.handle(client)
            }
        }
    }

    private func handle(_ fd: Int32) {
        var timeout = timeval(tv_sec: 30, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        var noSignal: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSignal, socklen_t(MemoryLayout<Int32>.size))

        guard let head = readRawHead(fd), let target = connectTarget(from: head) else {
            writePlain(fd, status: 400, message: "Bad Request")
            close(fd)
            return
        }
        guard target.port == 443 else {
            writePlain(fd, status: 400, message: "Bad Request")
            close(fd)
            return
        }
        if target.host == host {
            stateLock.lock()
            let server = stopped ? nil : tlsServer
            if server != nil { activeConnections += 1 }
            stateLock.unlock()
            guard let server else {
                writePlain(fd, status: 503, message: "Unavailable")
                close(fd)
                return
            }
            defer { finishTargetConnection() }
            guard writeConnectEstablished(fd) else {
                close(fd)
                return
            }
            handleTargetConnection(fd, server: server)
            close(fd)
            return
        }
        if Self.tunnelDomains.contains(target.host) || target.host.hasSuffix(".cloudflareinsights.com") {
            handleTunnel(fd, host: target.host, port: target.port)
            close(fd)
            return
        }
        writePlain(fd, status: 403, message: "Forbidden")
        close(fd)
    }

    private func tlsRead(_ conn: UnsafeMutableRawPointer, _ buffer: inout [UInt8],
                         _ errorBuffer: inout [CChar]) -> Int {
        buffer.withUnsafeMutableBufferPointer { buf in
            errorBuffer.withUnsafeMutableBufferPointer { err in
                Int(fp_tls_conn_read(conn, buf.baseAddress, Int32(buf.count),
                                     err.baseAddress, err.count))
            }
        }
    }

    private func tlsWrite(_ conn: UnsafeMutableRawPointer, _ data: Data,
                          _ errorBuffer: inout [CChar]) {
        _ = data.withUnsafeBytes { ptr in
            errorBuffer.withUnsafeMutableBufferPointer { err in
                fp_tls_conn_write(conn, ptr.bindMemory(to: UInt8.self).baseAddress,
                                  Int32(data.count), err.baseAddress, err.count)
            }
        }
    }

    private func handleTargetConnection(_ fd: Int32, server: UnsafeMutableRawPointer) {
        var errorBuffer = [CChar](repeating: 0, count: 512)
        let conn: UnsafeMutableRawPointer? = errorBuffer.withUnsafeMutableBufferPointer { errPtr in
            fp_tls_server_accept(server, fd, 30_000, errPtr.baseAddress, errPtr.count)
        }
        guard let conn else { return }
        defer { fp_tls_conn_free(conn) }
        guard let request = readTLSRequest(conn) else { return }
        let finished = DispatchSemaphore(value: 0)
        Task {
            defer { finished.signal() }
            let result = await forward(request)
            switch result {
            case .success(let raw):
                writeTLSResponse(conn, raw: raw, headOnly: request.method == "HEAD")
                let challenge = V2EchClient.isChallenge(status: raw.status, headers: raw.headers, body: raw.body)
                // Challenge scripts, images, and CSS can return 200 while the
                // document is still "Just a moment...". Only a real HTML
                // navigation plus cf_clearance means verification finished.
                if !challenge, (200...399).contains(raw.status),
                   Self.isDocumentNavigation(request, responseHeaders: raw.headers),
                   V2EchClient.shared.hasClearance(host: host) {
                    markVerified()
                }
            case .failure:
                writeTLSError(conn, status: 502)
            }
        }
        finished.wait()
    }

    /// True for the page navigation itself. Subresources under `/cdn-cgi/` and
    /// static assets must not close the verification sheet.
    private static func isDocumentNavigation(_ request: OutgoingRequest,
                                             responseHeaders: [(String, String)]) -> Bool {
        var path = request.target
        if let absolute = URL(string: request.target), absolute.host != nil {
            path = absolute.path
        }
        if let query = path.firstIndex(of: "?") {
            path = String(path[..<query])
        }
        if path.hasPrefix("/cdn-cgi/") { return false }
        let dest = request.headers.first { $0.0.lowercased() == "sec-fetch-dest" }?.1.lowercased() ?? ""
        if dest == "document" { return true }
        if dest == "image" || dest == "style" || dest == "script" || dest == "font" || dest == "empty" {
            return false
        }
        let accept = request.headers.first { $0.0.lowercased() == "accept" }?.1.lowercased() ?? ""
        if accept.contains("text/html") { return true }
        let type = responseHeaders.first { $0.0.lowercased() == "content-type" }?.1.lowercased() ?? ""
        return request.method == "GET" && type.contains("text/html")
    }

    private struct OutgoingRequest {
        let method: String
        let target: String
        let headers: [(String, String)]
        let body: Data?
    }

    private func forward(_ request: OutgoingRequest) async -> Result<(status: Int, headers: [(String, String)], body: Data, location: String?), Error> {
        var path = request.target
        if let absolute = URL(string: request.target),
           ["http", "https"].contains(absolute.scheme?.lowercased() ?? "") {
            guard absolute.host?.lowercased() == host else {
                return .failure(SourceError("验证请求主机无效", kind: .parse))
            }
            let components = URLComponents(url: absolute, resolvingAgainstBaseURL: false)
            path = components?.percentEncodedPath ?? "/"
            if path.isEmpty { path = "/" }
            if let query = components?.percentEncodedQuery, !query.isEmpty { path += "?" + query }
        } else if !path.hasPrefix("/") {
            path = "/" + path
        }
        guard let url = URL(string: "https://\(host)\(path)") else {
            return .failure(SourceError("验证请求地址无效", kind: .parse))
        }
        var forwarded: [String: String] = [:]
        var cookieValues: [String: String] = [:]
        for (name, value) in request.headers {
            let lower = name.lowercased()
            if lower == "cookie" {
                for pair in value.split(separator: ";") {
                    guard let equals = pair.firstIndex(of: "=") else { continue }
                    let key = pair[..<equals].trimmingCharacters(in: .whitespacesAndNewlines)
                    let val = pair[pair.index(after: equals)...].trimmingCharacters(in: .whitespacesAndNewlines)
                    if !key.isEmpty, !val.isEmpty { cookieValues[key] = val }
                }
                continue
            }
            if ["host", "connection", "proxy-connection", "accept-encoding", "content-length",
                "transfer-encoding", "upgrade", "keep-alive", "if-none-match",
                "if-modified-since", "expect"].contains(lower) { continue }
            guard HeaderPolicy.isValidName(name), HeaderPolicy.isValidValue(value, maxBytes: 16_384) else {
                continue
            }
            forwarded[name] = value
        }
        if !cookieValues.isEmpty {
            V2EchClient.shared.importCookies(host: host, values: cookieValues)
        }
        let v2Request = V2HTTPRequest(
            method: request.method.uppercased(), url: url, headers: forwarded,
            body: request.body?.isEmpty == true ? nil : request.body, ech: true, followRedirects: false
        )
        do {
            let raw = try await V2EchClient.shared.proxyExecute(
                v2Request, timeout: 45, maxResponseBytes: 24 * 1024 * 1024
            )
            return .success(raw)
        } catch {
            return .failure(error)
        }
    }

    private func readTLSRequest(_ conn: UnsafeMutableRawPointer) -> OutgoingRequest? {
        var raw = Data()
        var errorBuffer = [CChar](repeating: 0, count: 256)
        var headerRange: Range<Data.Index>?
        let separator = Data([13, 10, 13, 10])
        while raw.count < 256 * 1024 {
            if let range = raw.range(of: separator) {
                headerRange = range
                break
            }
            var buffer = [UInt8](repeating: 0, count: 8192)
            let got = tlsRead(conn, &buffer, &errorBuffer)
            if got <= 0 { return nil }
            raw.append(contentsOf: buffer[0..<got])
        }
        guard let headerRange else { return nil }
        let head = String(decoding: raw.subdata(in: raw.startIndex..<headerRange.lowerBound), as: UTF8.self)
        let lines = head.components(separatedBy: "\r\n")
        guard let first = lines.first else { return nil }
        let parts = first.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
        guard parts.count >= 2 else { return nil }
        let method = String(parts[0]).uppercased()
        let target = String(parts[1])
        var headers: [(String, String)] = []
        var contentLength = 0
        var chunked = false
        var expectsContinue = false
        for line in lines.dropFirst() where !line.isEmpty {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = String(line[..<colon]).trimmingCharacters(in: .whitespacesAndNewlines)
            let value = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespacesAndNewlines)
            let lower = name.lowercased()
            if lower == "content-length" { contentLength = Int(value) ?? 0 }
            if lower == "transfer-encoding", value.lowercased().contains("chunked") { chunked = true }
            if lower == "expect", value.lowercased().contains("100-continue") { expectsContinue = true }
            headers.append((name, value))
        }
        if contentLength < 0 || contentLength > 12 * 1024 * 1024 { return nil }
        if expectsContinue {
            let cont = Data("HTTP/1.1 100 Continue\r\n\r\n".utf8)
            tlsWrite(conn, cont, &errorBuffer)
        }
        var body = raw.subdata(in: headerRange.upperBound..<raw.endIndex)
        if chunked {
            guard let decoded = readChunkedBody(conn, initial: body, errorBuffer: &errorBuffer) else { return nil }
            body = decoded
        } else {
            while body.count < contentLength {
                var buffer = [UInt8](repeating: 0, count: 8192)
                let got = tlsRead(conn, &buffer, &errorBuffer)
                if got <= 0 { return nil }
                body.append(contentsOf: buffer[0..<got])
            }
            if body.count > contentLength { body = Data(body.prefix(contentLength)) }
        }
        return OutgoingRequest(method: method, target: target, headers: headers,
                               body: body.isEmpty ? nil : body)
    }

    private func readChunkedBody(_ conn: UnsafeMutableRawPointer, initial: Data,
                                 errorBuffer: inout [CChar]) -> Data? {
        var raw = initial
        var out = Data()
        var cursor = 0
        func fill() -> Bool {
            var buffer = [UInt8](repeating: 0, count: 8192)
            let got = tlsRead(conn, &buffer, &errorBuffer)
            if got <= 0 { return false }
            raw.append(contentsOf: buffer[0..<got])
            return true
        }
        while raw.count < 24 * 1024 * 1024 {
            if let lineEnd = raw[cursor...].range(of: Data([13, 10])) {
                let lineData = raw[cursor..<lineEnd.lowerBound]
                let line = String(decoding: lineData, as: UTF8.self)
                let sizeText = line.split(separator: ";").first.map(String.init) ?? ""
                guard let size = Int(sizeText.trimmingCharacters(in: .whitespaces), radix: 16), size >= 0 else {
                    return nil
                }
                let dataStart = lineEnd.upperBound
                if size == 0 {
                    return out
                }
                guard size <= 24 * 1024 * 1024 else { return nil }
                let remaining = raw.count - dataStart
                guard remaining >= 0 else { return nil }
                if size > remaining || remaining - size < 2 {
                    if !fill() { return nil }
                    continue
                }
                let dataEnd = dataStart + size
                out.append(raw[dataStart..<dataEnd])
                cursor = dataEnd + 2
                if out.count > 12 * 1024 * 1024 { return nil }
                continue
            }
            if !fill() { return nil }
        }
        return nil
    }

    private func writeTLSResponse(_ conn: UnsafeMutableRawPointer, raw: (status: Int, headers: [(String, String)], body: Data, location: String?),
                                  headOnly: Bool) {
        let headers: [(String, String)] = raw.headers.filter { pair in
            !["connection", "transfer-encoding", "content-length", "keep-alive",
              "proxy-authenticate"].contains(pair.0.lowercased())
        } + [("Content-Length", String(raw.body.count)), ("Connection", "close")]
        var head = "HTTP/1.1 \(raw.status) \(Self.reason(raw.status))\r\n"
        for (name, value) in headers where !name.isEmpty {
            head += "\(name): \(value)\r\n"
        }
        head += "\r\n"
        var output = Data(head.utf8)
        if !headOnly { output.append(raw.body) }
        var errorBuffer = [CChar](repeating: 0, count: 256)
        tlsWrite(conn, output, &errorBuffer)
    }

    private func writeTLSError(_ conn: UnsafeMutableRawPointer, status: Int) {
        let body = Data(Self.reason(status).utf8)
        let head = "HTTP/1.1 \(status) \(Self.reason(status))\r\nContent-Type: text/plain\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        var output = Data(head.utf8)
        output.append(body)
        var errorBuffer = [CChar](repeating: 0, count: 256)
        tlsWrite(conn, output, &errorBuffer)
    }

    private func connectTunnel(ips: [String], port: Int) async -> Int32? {
        guard !ips.isEmpty else { return nil }
        if ips.count == 1 {
            return Self.connectTCP(ip: ips[0], port: port, timeoutMs: 2500)
        }
        return await withCheckedContinuation { (continuation: CheckedContinuation<Int32?, Never>) in
            let lock = NSLock()
            var finished = false
            var remaining = min(ips.count, 4)
            for (index, ip) in ips.prefix(4).enumerated() {
                Task.detached(priority: .userInitiated) {
                    if index > 0 {
                        try? await Task.sleep(nanoseconds: UInt64(index) * 500_000_000)
                        lock.lock()
                        let skip = finished
                        lock.unlock()
                        if skip { return }
                    }
                    let connected = Self.connectTCP(ip: ip, port: port, timeoutMs: 2500)
                    lock.lock()
                    if let fd = connected, !finished {
                        finished = true
                        lock.unlock()
                        continuation.resume(returning: fd)
                    } else {
                        if let fd = connected { close(fd) }
                        remaining -= 1
                        if remaining == 0, !finished {
                            finished = true
                            lock.unlock()
                            continuation.resume(returning: nil)
                        } else {
                            lock.unlock()
                        }
                    }
                }
            }
        }
    }

    private func handleTunnel(_ fd: Int32, host: String, port: Int) {
        let done = DispatchSemaphore(value: 0)
        Task {
            defer { done.signal() }
            let ips = await V2EchClient.shared.resolveTunnelIPs(host: host)
            let upstream = await connectTunnel(ips: ips, port: port) ?? -1
            guard upstream >= 0 else {
                writePlain(fd, status: 502, message: "Bad Gateway")
                return
            }
            defer { close(upstream) }
            guard writeConnectEstablished(fd) else { return }
            var timeout = timeval(tv_sec: 60, tv_usec: 0)
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
            setsockopt(upstream, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
            let group = DispatchGroup()
            func pump(_ source: Int32, _ destination: Int32) {
                group.enter()
                DispatchQueue.global(qos: .userInitiated).async {
                    defer { group.leave() }
                    var buffer = [UInt8](repeating: 0, count: 16_384)
                    while true {
                        let got = buffer.withUnsafeMutableBytes { ptr in
                            recv(source, ptr.baseAddress, ptr.count, 0)
                        }
                        if got <= 0 { break }
                        var sent = 0
                        while sent < got {
                            let n = buffer.withUnsafeBytes {
                                send(destination, $0.baseAddress!.advanced(by: sent), got - sent, 0)
                            }
                            if n <= 0 { break }
                            sent += n
                        }
                        if sent < got { break }
                    }
                    shutdown(destination, SHUT_WR)
                }
            }
            pump(fd, upstream)
            pump(upstream, fd)
            group.wait()
        }
        done.wait()
    }

    private func readRawHead(_ fd: Int32) -> String? {
        let separator = Data([13, 10, 13, 10])
        var raw = Data()
        while raw.count < 64 * 1024 {
            var buffer = [UInt8](repeating: 0, count: 4096)
            let got = buffer.withUnsafeMutableBytes { recv(fd, $0.baseAddress, $0.count, 0) }
            if got <= 0 { return nil }
            raw.append(contentsOf: buffer[0..<got])
            if let range = raw.range(of: separator) {
                return String(decoding: raw.subdata(in: raw.startIndex..<range.lowerBound), as: UTF8.self)
            }
        }
        return nil
    }

    private func connectTarget(from head: String) -> (host: String, port: Int)? {
        guard let first = head.components(separatedBy: "\r\n").first else { return nil }
        let parts = first.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
        guard parts.count >= 2, String(parts[0]).uppercased() == "CONNECT" else { return nil }
        let target = String(parts[1])
        guard let colon = target.lastIndex(of: ":"),
              let port = Int(target[target.index(after: colon)...]), port > 0, port <= 65535 else { return nil }
        let host = String(target[..<colon]).trimmingCharacters(in: CharacterSet(charactersIn: "[]")).lowercased()
        guard !host.isEmpty, host.utf8.count <= 255,
              !host.contains("/"), !host.contains("@"), !host.contains(" ") else { return nil }
        return (host, port)
    }

    private func writeConnectEstablished(_ fd: Int32) -> Bool {
        let data = Data("HTTP/1.1 200 Connection Established\r\n\r\n".utf8)
        return data.withUnsafeBytes { pointer in
            guard let base = pointer.baseAddress else { return false }
            var sent = 0
            while sent < pointer.count {
                let n = send(fd, base.advanced(by: sent), pointer.count - sent, 0)
                if n <= 0 {
                    if errno == EINTR { continue }
                    return false
                }
                sent += n
            }
            return true
        }
    }

    @discardableResult
    private func writePlain(_ fd: Int32, status: Int, message: String) -> Bool {
        let wire = "HTTP/1.1 \(status) \(message)\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        let data = Data(wire.utf8)
        return data.withUnsafeBytes { pointer -> Bool in
            guard let base = pointer.baseAddress else { return false }
            var sent = 0
            while sent < pointer.count {
                let n = send(fd, base.advanced(by: sent), pointer.count - sent, 0)
                if n <= 0 {
                    if errno == EINTR { continue }
                    return false
                }
                sent += n
            }
            return true
        }
    }

    static func connectTCP(ip: String, port: Int, timeoutMs: Int) -> Int32? {
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return nil }
        var noSignal: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSignal, socklen_t(MemoryLayout<Int32>.size))
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = in_port_t(port).bigEndian
        guard inet_pton(AF_INET, ip, &address.sin_addr) == 1 else {
            close(fd)
            return nil
        }
        let flags = fcntl(fd, F_GETFL, 0)
        if flags >= 0 { fcntl(fd, F_SETFL, flags | O_NONBLOCK) }
        let rc = withUnsafePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if rc < 0 && errno != EINPROGRESS {
            close(fd)
            return nil
        }
        if rc < 0 {
            var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
            let ready = poll(&pfd, 1, Int32(timeoutMs))
            guard ready > 0 else {
                close(fd)
                return nil
            }
            var soError: Int32 = 0
            var length = socklen_t(MemoryLayout<Int32>.size)
            guard getsockopt(fd, SOL_SOCKET, SO_ERROR, &soError, &length) == 0, soError == 0 else {
                close(fd)
                return nil
            }
        }
        if flags >= 0 { fcntl(fd, F_SETFL, flags) }
        return fd
    }

    private static func reason(_ status: Int) -> String {
        switch status {
        case 200: return "OK"
        case 201: return "Created"
        case 204: return "No Content"
        case 206: return "Partial Content"
        case 301: return "Moved Permanently"
        case 302: return "Found"
        case 303: return "See Other"
        case 304: return "Not Modified"
        case 307: return "Temporary Redirect"
        case 308: return "Permanent Redirect"
        case 400: return "Bad Request"
        case 401: return "Unauthorized"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 429: return "Too Many Requests"
        case 500: return "Internal Server Error"
        case 502: return "Bad Gateway"
        case 503: return "Service Unavailable"
        default: return "OK"
        }
    }
}

/// Generates a short-lived self-signed RSA certificate for the loopback TLS
/// interception. The certificate is pinned by the WKWebView auth delegate.
struct EchTLSCertificate {
    let certificateDER: Data
    let privateKeyDER: Data
    private static let cacheLock = NSLock()
    private static var cache: [String: EchTLSCertificate] = [:]

    static func generate(host: String) throws -> EchTLSCertificate {
        let key = host.lowercased()
        cacheLock.lock()
        if let cached = cache[key] {
            cacheLock.unlock()
            return cached
        }
        cacheLock.unlock()
        let attributes: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
            kSecAttrKeySizeInBits as String: 2048,
        ]
        var error: Unmanaged<CFError>?
        guard let privateKey = SecKeyCreateRandomKey(attributes as CFDictionary, &error) else {
            throw SourceError("无法生成验证证书", kind: .network)
        }
        guard let publicKey = SecKeyCopyPublicKey(privateKey),
              let publicDataCF = SecKeyCopyExternalRepresentation(publicKey, &error),
              let privateDataCF = SecKeyCopyExternalRepresentation(privateKey, &error) else {
            throw SourceError("无法导出验证证书密钥", kind: .network)
        }
        let publicData = publicDataCF as Data
        let privateData = privateDataCF as Data
        let der = DERBuilder()
        let serial = Data((0..<16).map { _ in UInt8.random(in: 1...255) })
        let rsaOID: [UInt8] = [0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x01]
        let sha256RSAOID: [UInt8] = [0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b]
        let cnOID: [UInt8] = [0x55, 0x04, 0x03]
        let sanOID: [UInt8] = [0x55, 0x1d, 0x11]
        let ekuOID: [UInt8] = [0x55, 0x1d, 0x25]
        let keyUsageOID: [UInt8] = [0x55, 0x1d, 0x0f]
        let serverAuthOID: [UInt8] = [0x2b, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01]
        let rsaAlgorithm = der.sequence([der.oid(rsaOID), der.null()])
        let signatureAlgorithm = der.sequence([der.oid(sha256RSAOID), der.null()])
        let name = der.sequence([
            der.set([der.sequence([der.oid(cnOID), der.utf8String(host)])])
        ])
        let now = Date()
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyMMddHHmmss'Z'"
        let validity = der.sequence([
            der.utcTime(formatter.string(from: now.addingTimeInterval(-86_400))),
            der.utcTime(formatter.string(from: now.addingTimeInterval(30 * 86_400))),
        ])
        let spki = der.sequence([
            rsaAlgorithm,
            der.bitString(publicData),
        ])
        let sanValue = der.sequence([der.contextPrimitive(2, Data(host.utf8))])
        let ekuValue = der.sequence([der.oid(serverAuthOID)])
        // digitalSignature | keyEncipherment, 5 trailing unused bits.
        let keyUsageValue = der.tlv(0x03, Data([0x05, 0xa0]))
        let extensions = der.explicit(3, der.sequence([
            der.sequence([der.oid(sanOID), der.octetString(sanValue)]),
            der.sequence([der.oid(ekuOID), der.octetString(ekuValue)]),
            der.sequence([der.oid(keyUsageOID), der.octetString(keyUsageValue)]),
        ]))
        let tbs = der.sequence([
            der.explicit(0, der.integer(2)),
            der.integerBytes(serial),
            signatureAlgorithm,
            name,
            validity,
            name,
            spki,
            extensions,
        ])
        guard let signatureCF = SecKeyCreateSignature(privateKey, .rsaSignatureMessagePKCS1v15SHA256,
                                                      tbs as CFData, &error) else {
            throw SourceError("无法签发验证证书", kind: .network)
        }
        let signature = signatureCF as Data
        let certificate = der.sequence([
            tbs,
            signatureAlgorithm,
            der.bitString(signature),
        ])
        let result = EchTLSCertificate(certificateDER: certificate, privateKeyDER: privateData)
        cacheLock.lock()
        if cache.count >= 16 { cache.removeAll() }
        cache[key] = result
        cacheLock.unlock()
        return result
    }
}

private struct DERBuilder {
    func length(_ count: Int) -> Data {
        if count < 0x80 { return Data([UInt8(count)]) }
        var value = count
        var bytes: [UInt8] = []
        while value > 0 {
            bytes.insert(UInt8(value & 0xff), at: 0)
            value >>= 8
        }
        return Data([0x80 | UInt8(bytes.count)] + bytes)
    }

    func tlv(_ tag: UInt8, _ value: Data) -> Data {
        var out = Data([tag])
        out.append(length(value.count))
        out.append(value)
        return out
    }

    func sequence(_ values: [Data]) -> Data {
        var body = Data()
        for value in values { body.append(value) }
        return tlv(0x30, body)
    }

    func set(_ values: [Data]) -> Data {
        var body = Data()
        for value in values { body.append(value) }
        return tlv(0x31, body)
    }

    func explicit(_ number: UInt8, _ value: Data) -> Data {
        tlv(0xa0 | number, value)
    }

    func contextPrimitive(_ number: UInt8, _ value: Data) -> Data {
        tlv(0x80 | number, value)
    }

    func null() -> Data { Data([0x05, 0x00]) }

    func oid(_ bytes: [UInt8]) -> Data { tlv(0x06, Data(bytes)) }

    func octetString(_ value: Data) -> Data { tlv(0x04, value) }

    func utf8String(_ value: String) -> Data { tlv(0x0c, Data(value.utf8)) }

    func utcTime(_ value: String) -> Data { tlv(0x17, Data(value.utf8)) }

    func bitString(_ value: Data) -> Data {
        var body = Data([0x00])
        body.append(value)
        return tlv(0x03, body)
    }

    func integer(_ value: Int) -> Data {
        var bytes: [UInt8] = []
        var number = value
        if number == 0 { bytes = [0] }
        while number > 0 {
            bytes.insert(UInt8(number & 0xff), at: 0)
            number >>= 8
        }
        return integerBytes(Data(bytes))
    }

    func integerBytes(_ raw: Data) -> Data {
        var bytes = [UInt8](raw)
        while bytes.count > 1, bytes.first == 0 { bytes.removeFirst() }
        if let first = bytes.first, first & 0x80 != 0 { bytes.insert(0, at: 0) }
        return tlv(0x02, Data(bytes))
    }
}
