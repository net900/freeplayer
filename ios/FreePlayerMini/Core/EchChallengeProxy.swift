import Foundation
import Darwin

/// Loopback HTTP proxy used only while the user solves a Cloudflare challenge.
/// The WKWebView talks to 127.0.0.1, while every same-origin request is fetched
/// through the fail-closed ECH transport. Responses are rewritten so scripts,
/// forms and navigation stay on the temporary local origin.
final class EchChallengeProxyServer: @unchecked Sendable {
    let host: String
    private let initialURL: URL
    private let acceptQueue = DispatchQueue(label: "fp.ech.challenge.accept", qos: .userInitiated)
    private let workerQueue = DispatchQueue(label: "fp.ech.challenge.worker", qos: .userInitiated,
                                            attributes: .concurrent)
    private let stateLock = NSLock()
    private var listenFD: Int32 = -1
    private var stopped = false
    private(set) var port: UInt16 = 0
    private var verified = false
    var onVerified: (() -> Void)?

    init(host: String, url: URL) {
        self.host = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        self.initialURL = url
    }

    var baseURLString: String { "http://127.0.0.1:\(port)" }

    func localURL(for original: URL) -> URL? {
        guard let scheme = original.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              original.host?.lowercased() == host else { return nil }
        var path = URLComponents(url: original, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
        if path.isEmpty { path = "/" }
        if let query = URLComponents(url: original, resolvingAgainstBaseURL: false)?.percentEncodedQuery, !query.isEmpty { path += "?" + query }
        return URL(string: baseURLString + path)
    }

    func start() throws -> URL {
        guard !host.isEmpty, host.range(of: #"\A[a-z0-9.-]+\z"#, options: .regularExpression) != nil else {
            throw SourceError("验证代理主机无效", kind: .parse)
        }
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw SourceError("无法创建验证代理", kind: .network) }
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
        guard bound == 0, listen(fd, 16) == 0 else {
            close(fd)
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
            throw SourceError("无法获取验证代理端口", kind: .network)
        }
        stateLock.lock()
        port = actualPort
        listenFD = fd
        stateLock.unlock()

        var path = URLComponents(url: initialURL, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
        if path.isEmpty { path = "/" }
        if let query = URLComponents(url: initialURL, resolvingAgainstBaseURL: false)?.percentEncodedQuery, !query.isEmpty { path += "?" + query }
        guard let local = URL(string: baseURLString + path) else {
            stop()
            throw SourceError("验证代理地址无效", kind: .parse)
        }
        acceptQueue.async { [weak self] in self?.acceptLoop(fd) }
        return local
    }

    func stop() {
        stateLock.lock()
        if stopped {
            stateLock.unlock()
            return
        }
        stopped = true
        let fd = listenFD
        listenFD = -1
        stateLock.unlock()
        if fd >= 0 {
            shutdown(fd, SHUT_RDWR)
            close(fd)
        }
    }

    private func isStopped() -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return stopped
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

    private struct ClientRequest {
        let method: String
        let target: String
        let headers: [(String, String)]
        let body: Data?
    }

    private func handle(_ fd: Int32) {
        var timeout = timeval(tv_sec: 30, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        var noSignal: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSignal, socklen_t(MemoryLayout<Int32>.size))

        guard let request = readRequest(fd) else {
            writeResponse(fd, status: 400, headers: [("Content-Type", "text/plain")],
                          body: Data("Bad Request".utf8))
            close(fd)
            return
        }
        guard !isStopped(), let upstream = upstreamURL(for: request.target) else {
            writeResponse(fd, status: 404, headers: [("Content-Type", "text/plain")],
                          body: Data("Not Found".utf8))
            close(fd)
            return
        }
        var forwarded: [String: String] = [:]
        for (name, value) in request.headers {
            let lower = name.lowercased()
            if lower == "cookie" {
                // WKWebView may hold cookies set by the challenge page (or
                // document.cookie). Merge them into the ECH jar so the retried
                // source request sees the same clearance.
                var values: [String: String] = [:]
                for pair in value.split(separator: ";") {
                    guard let equals = pair.firstIndex(of: "=") else { continue }
                    let cookieName = pair[..<equals].trimmingCharacters(in: .whitespacesAndNewlines)
                    let cookieValue = pair[pair.index(after: equals)...]
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    if !cookieName.isEmpty, !cookieValue.isEmpty {
                        values[cookieName] = cookieValue
                    }
                }
                if !values.isEmpty {
                    V2EchClient.shared.importCookies(host: host, values: values)
                }
                continue
            }
            if ["host", "connection", "proxy-connection", "accept-encoding", "content-length",
                "transfer-encoding", "upgrade", "keep-alive", "if-none-match",
                "if-modified-since"].contains(lower) { continue }
            var resolved = value
            if lower == "origin", let url = URL(string: value),
               url.host == "127.0.0.1" || url.host == "localhost" {
                resolved = "https://\(host)"
            } else if lower == "referer", let url = URL(string: value),
                      url.host == "127.0.0.1" || url.host == "localhost" {
                var path = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
                if path.isEmpty { path = "/" }
                if let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedQuery, !query.isEmpty { path += "?" + query }
                resolved = "https://\(host)\(path)"
            }
            guard HeaderPolicy.isValidName(name), HeaderPolicy.isValidValue(resolved, maxBytes: 16_384) else {
                continue
            }
            forwarded[name] = resolved
        }
        let v2Request = V2HTTPRequest(
            method: request.method.uppercased(), url: upstream, headers: forwarded,
            body: request.body?.isEmpty == true ? nil : request.body, ech: true, followRedirects: false
        )
        Task {
            defer { close(fd) }
            do {
                let raw = try await V2EchClient.shared.proxyExecute(
                    v2Request, timeout: 30, maxResponseBytes: 24 * 1024 * 1024
                )
                self.writeUpstreamResponse(fd, raw: raw, upstream: upstream, method: request.method)
            } catch {
                self.writeResponse(fd, status: 502, headers: [("Content-Type", "text/plain")],
                                   body: Data("Bad Gateway".utf8))
            }
        }
    }

    private func writeUpstreamResponse(_ fd: Int32, raw: (status: Int, headers: [(String, String)],
                                                          body: Data, location: String?),
                                       upstream: URL, method: String) {
        var contentType = ""
        if let header = raw.headers.first(where: {
            $0.0.caseInsensitiveCompare("Content-Type") == .orderedSame
        }) {
            contentType = header.1.lowercased()
        }
        let textual = contentType.contains("text/") || contentType.contains("javascript")
            || contentType.contains("json") || contentType.contains("xml") || contentType.contains("css")
            || contentType.contains("html")
        var body = method.uppercased() == "HEAD" ? Data() : raw.body
        if textual, method.uppercased() != "HEAD", let text = String(data: raw.body, encoding: .utf8) {
            body = Data(rewriteText(text).utf8)
        }
        var responseHeaders: [(String, String)] = []
        for (name, value) in raw.headers {
            let lower = name.lowercased()
            if ["connection", "transfer-encoding", "content-length", "content-encoding",
                "keep-alive", "proxy-authenticate", "content-security-policy",
                "content-security-policy-report-only", "strict-transport-security"].contains(lower) {
                continue
            }
            if lower == "location" {
                if let resolved = URL(string: value, relativeTo: upstream),
                   let local = localURL(for: resolved) {
                    responseHeaders.append((name, local.absoluteString))
                } else {
                    responseHeaders.append((name, value))
                }
            } else if lower == "set-cookie" {
                responseHeaders.append((name, rewriteSetCookie(value)))
            } else {
                responseHeaders.append((name, value))
            }
        }
        let isChallenge = V2EchClient.isChallenge(status: raw.status, headers: raw.headers, body: raw.body)
        if !isChallenge, (200...399).contains(raw.status), V2EchClient.shared.hasClearance(host: host) {
            markVerified()
        }
        writeResponse(fd, status: raw.status, headers: responseHeaders, body: body)
    }

    private func rewriteText(_ text: String) -> String {
        let local = baseURLString
        let escapedLocal = local.replacingOccurrences(of: "/", with: "\\/")
        var out = text
        out = out.replacingOccurrences(of: "https:\\/\\/\(host)", with: escapedLocal)
        out = out.replacingOccurrences(of: "http:\\/\\/\(host)", with: escapedLocal)
        out = out.replacingOccurrences(of: "https://\(host)", with: local)
        out = out.replacingOccurrences(of: "http://\(host)", with: local)
        out = out.replacingOccurrences(of: "//\(host)", with: "//127.0.0.1:\(port)")
        return out
    }

    private func rewriteSetCookie(_ raw: String) -> String {
        let parts = raw.split(separator: ";", omittingEmptySubsequences: false).map(String.init)
        guard !parts.isEmpty else { return raw }
        var kept: [String] = [parts[0].trimmingCharacters(in: .whitespaces)]
        for part in parts.dropFirst() {
            let trimmed = part.trimmingCharacters(in: .whitespaces)
            let lower = trimmed.lowercased()
            if lower.hasPrefix("domain=") || lower == "secure" || lower == "partitioned"
                || lower.hasPrefix("samesite=none") { continue }
            kept.append(lower.hasPrefix("samesite=") ? "SameSite=Lax" : trimmed)
        }
        return kept.joined(separator: "; ")
    }

    private func upstreamURL(for target: String) -> URL? {
        guard !target.isEmpty, target.utf8.count <= 8192,
              !target.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7f }) else {
            return nil
        }
        var path = target
        if target.hasPrefix("http://") || target.hasPrefix("https://") {
            guard let absolute = URL(string: target), absolute.scheme?.lowercased() == "https",
                  absolute.host?.lowercased() == host else { return nil }
            path = URLComponents(url: absolute, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
            if path.isEmpty { path = "/" }
            if let query = URLComponents(url: absolute, resolvingAgainstBaseURL: false)?.percentEncodedQuery, !query.isEmpty { path += "?" + query }
        } else if target.hasPrefix("//") {
            return nil
        } else if !target.hasPrefix("/") {
            path = "/" + target
        }
        guard let url = URL(string: "https://\(host)\(path)"),
              url.scheme?.lowercased() == "https", url.host?.lowercased() == host else { return nil }
        return url
    }

    private func readRequest(_ fd: Int32) -> ClientRequest? {
        let separator = Data([13, 10, 13, 10])
        var raw = Data()
        var headerRange: Range<Data.Index>?
        while raw.count < 128 * 1024 {
            var buffer = [UInt8](repeating: 0, count: 4096)
            let got = buffer.withUnsafeMutableBytes { recv(fd, $0.baseAddress, $0.count, 0) }
            if got <= 0 { return nil }
            raw.append(contentsOf: buffer[0..<got])
            if let range = raw.range(of: separator) {
                headerRange = range
                break
            }
        }
        guard let headerRange else { return nil }
        let head = String(decoding: raw.subdata(in: raw.startIndex..<headerRange.lowerBound), as: UTF8.self)
        let lines = head.components(separatedBy: "\r\n")
        guard let first = lines.first else { return nil }
        let parts = first.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
        guard parts.count >= 2 else { return nil }
        let method = String(parts[0])
        let target = String(parts[1])
        let allowedMethods: Set<String> = ["GET", "POST", "HEAD", "OPTIONS", "PUT", "DELETE", "PATCH"]
        guard allowedMethods.contains(method.uppercased()) else { return nil }
        var headers: [(String, String)] = []
        var contentLength = 0
        var chunked = false
        for line in lines.dropFirst() where !line.isEmpty {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = String(line[..<colon]).trimmingCharacters(in: .whitespacesAndNewlines)
            let value = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if name.caseInsensitiveCompare("Content-Length") == .orderedSame {
                contentLength = Int(value) ?? 0
            } else if name.caseInsensitiveCompare("Transfer-Encoding") == .orderedSame,
                      value.lowercased().contains("chunked") {
                chunked = true
            }
            headers.append((name, value))
        }
        if chunked || contentLength < 0 || contentLength > 12 * 1024 * 1024 { return nil }
        var body = raw.subdata(in: headerRange.upperBound..<raw.endIndex)
        while body.count < contentLength {
            var buffer = [UInt8](repeating: 0, count: 4096)
            let got = buffer.withUnsafeMutableBytes { recv(fd, $0.baseAddress, $0.count, 0) }
            if got <= 0 { return nil }
            body.append(contentsOf: buffer[0..<got])
        }
        if body.count > contentLength { body = Data(body.prefix(contentLength)) }
        return ClientRequest(method: method, target: target, headers: headers,
                             body: contentLength > 0 ? body : nil)
    }

    private func writeResponse(_ fd: Int32, status: Int, headers: [(String, String)], body: Data) {
        var wire = "HTTP/1.1 \(status) \(Self.reason(status))\r\n"
        for (name, value) in headers where !name.isEmpty {
            wire += "\(name): \(value)\r\n"
        }
        wire += "Content-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        var output = Data(wire.utf8)
        output.append(body)
        output.withUnsafeBytes { pointer in
            guard let base = pointer.baseAddress else { return }
            var sent = 0
            while sent < pointer.count {
                let n = send(fd, base.advanced(by: sent), pointer.count - sent, 0)
                if n <= 0 {
                    if errno == EINTR { continue }
                    break
                }
                sent += n
            }
        }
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
