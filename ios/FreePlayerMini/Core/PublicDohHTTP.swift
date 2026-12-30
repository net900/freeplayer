import Foundation
import Darwin

/// Fallback HTTP transport for HTTPS hosts whose system DNS answer is unusable
/// on Wi-Fi (poisoned or geo-steered to an unreachable edge). It resolves the
/// real host through pinned public DoH endpoints and performs a raw TLS request
/// to the resolved IPv4 address while still validating the certificate against
/// the true hostname. Used only after URLSession fails, so the normal path
/// keeps HTTP/2, redirects, cookies and Cloudflare verification intact.
final class PublicDohHTTP: @unchecked Sendable {
    static let shared = PublicDohHTTP()

    private struct DohEndpoint {
        let host: String
        let path: String
        let ips: [String]
    }

    private static let endpoints: [DohEndpoint] = [
        DohEndpoint(host: "dns.alidns.com", path: "/resolve",
                    ips: ["223.5.5.5", "223.6.6.6"]),
        DohEndpoint(host: "doh.pub", path: "/dns-query",
                    ips: ["119.29.29.29", "1.12.12.12", "120.53.53.53"]),
    ]

    private static let safeCrossOriginHeaders: Set<String> = [
        "accept", "accept-encoding", "accept-language", "content-type",
        "user-agent", "range", "x-source-protocol",
    ]

    private static let fallbackUserAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    private let lock = NSLock()
    private let queue = DispatchQueue(label: "fp.publicdoh.tls", qos: .userInitiated, attributes: .concurrent)
    private var cache: [String: (at: Date, ips: [String])] = [:]

    static func canFallback(_ request: URLRequest) -> Bool {
        guard let url = request.url, url.scheme?.lowercased() == "https",
              let host = url.host?.lowercased(), !host.isEmpty,
              !HostPolicy.isPrivate(host) else { return false }
        let method = (request.httpMethod ?? "GET").uppercased()
        guard ["GET", "HEAD", "POST"].contains(method) else { return false }
        if let body = request.httpBody, body.count > 8 * 1024 * 1024 { return false }
        return true
    }

    // MARK: - request

    func send(_ request: URLRequest, timeout: TimeInterval,
              cookieStore: CookieStore?, maxBytes: Int = HTTPClient.maxBodyBytes) async throws -> (Data, HTTPURLResponse) {
        let bodyLimit = max(1, maxBytes)
        guard let originalURL = request.url,
              originalURL.scheme?.lowercased() == "https",
              let originalHost = originalURL.host?.lowercased(), !originalHost.isEmpty else {
            throw SourceError("HTTPS 地址无效", kind: .parse)
        }
        var currentURL = originalURL
        var method = (request.httpMethod ?? "GET").uppercased()
        var headers = request.allHTTPHeaderFields ?? [:]
        var body = request.httpBody
        let perAttemptTimeout = max(1, min(timeout, 15))

        for hop in 0...3 {
            try Task.checkCancellation()
            guard let host = currentURL.host?.lowercased(), !host.isEmpty else {
                throw SourceError("HTTPS 地址无效", kind: .parse)
            }
            if let cookieStore {
                let cookie = cookieStore.header(for: currentURL)
                if cookie.isEmpty { headers.removeValue(forKey: "Cookie") }
                else { headers["Cookie"] = cookie }
            }
            let rawRequest = try Self.buildRawRequest(
                url: currentURL, method: method, headers: headers, body: body
            )
            let ips = await resolveIPv4(host: host)
            guard !ips.isEmpty else {
                throw SourceError("DNS 解析失败：\(host)", kind: .network)
            }
            var parsed: RawHTTP1Response?
            var lastError: Error = SourceError("TLS 请求失败", kind: .network)
            for ip in ips {
                try Task.checkCancellation()
                do {
                    let raw = try await performTLS(
                        ip: ip, host: host, port: currentURL.port ?? 443,
                        request: rawRequest,
                        timeoutMs: Int(perAttemptTimeout * 1000),
                        maxBytes: bodyLimit + 512 * 1024
                    )
                    parsed = try RawHTTP1Response.parse(raw)
                    break
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    lastError = error
                }
            }
            guard let response = parsed else { throw lastError }

            guard let http = Self.makeHTTPResponse(url: currentURL, parsed: response) else {
                throw SourceError("HTTP 响应无效", kind: .parse)
            }
            if let cookieStore {
                Self.absorbCookies(response, url: currentURL, into: cookieStore)
            }
            if [301, 302, 303, 307, 308].contains(response.status),
               let location = response.location,
               let nextURL = URL(string: location, relativeTo: currentURL)?.absoluteURL,
               RedirectPolicy.allowed(from: currentURL, to: nextURL) {
                if hop == 3 {
                    throw SourceError("重定向次数过多", kind: .network)
                }
                let oldOrigin = Self.origin(of: currentURL)
                let newOrigin = Self.origin(of: nextURL)
                if oldOrigin != newOrigin {
                    var filtered: [String: String] = [:]
                    for (key, value) in headers where Self.safeCrossOriginHeaders.contains(key.lowercased()) {
                        filtered[key] = value
                    }
                    headers = filtered
                }
                headers.removeValue(forKey: "Host")
                headers.removeValue(forKey: "Connection")
                headers.removeValue(forKey: "Content-Length")
                headers.removeValue(forKey: "Transfer-Encoding")
                headers.removeValue(forKey: "Cookie")
                if response.status == 303 || ((response.status == 301 || response.status == 302) && method == "POST") {
                    method = "GET"
                    body = nil
                    headers.removeValue(forKey: "Content-Type")
                }
                currentURL = nextURL
                continue
            }
            guard response.body.count <= bodyLimit else {
                throw SourceError("响应过大", kind: .parse)
            }
            return (response.body, http)
        }
        throw SourceError("重定向次数过多", kind: .network)
    }

    private static func origin(of url: URL) -> String {
        let host = url.host?.lowercased() ?? ""
        let scheme = url.scheme?.lowercased() ?? ""
        let port = url.port ?? (scheme == "https" ? 443 : 80)
        return "\(scheme)://\(host):\(port)"
    }

    private static func buildRawRequest(url: URL, method: String,
                                        headers: [String: String], body: Data?) throws -> Data {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let host = url.host?.lowercased(), !host.isEmpty else {
            throw SourceError("请求地址无效", kind: .parse)
        }
        var target = components.percentEncodedPath
        if target.isEmpty { target = "/" }
        if let query = components.percentEncodedQuery, !query.isEmpty { target += "?" + query }
        let port = url.port ?? 443
        let hostHeader = port == 443 ? host : "\(host):\(port)"
        var mapped: [String: String] = [:]
        var hasUserAgent = false
        for (name, value) in headers {
            let lower = name.lowercased()
            if ["host", "connection", "content-length", "accept-encoding",
                "transfer-encoding"].contains(lower) { continue }
            guard HeaderPolicy.isValidName(name),
                  HeaderPolicy.isValidValue(value, maxBytes: 16 * 1024) else { continue }
            if lower == "user-agent" { hasUserAgent = true }
            mapped[name] = value
        }
        if !hasUserAgent { mapped["User-Agent"] = fallbackUserAgent }
        var head = "\(method) \(target) HTTP/1.1\r\nHost: \(hostHeader)\r\nConnection: close\r\nAccept-Encoding: identity\r\n"
        for (name, value) in mapped.sorted(by: { $0.key.lowercased() < $1.key.lowercased() }) {
            head += "\(name): \(value)\r\n"
        }
        if let body, !body.isEmpty {
            head += "Content-Length: \(body.count)\r\n\r\n"
            var data = Data(head.utf8)
            data.append(body)
            return data
        }
        head += "\r\n"
        return Data(head.utf8)
    }

    // MARK: - DoH resolution

    private func resolveIPv4(host: String) async -> [String] {
        let key = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        let now = Date()
        lock.lock()
        if let cached = cache[key] {
            let ttl = cached.ips.isEmpty ? 15.0 : 60.0
            if now.timeIntervalSince(cached.at) < ttl {
                lock.unlock()
                return cached.ips
            }
        }
        lock.unlock()

        var found: [String] = []
        for endpoint in Self.endpoints {
            guard found.isEmpty else { break }
            var components = URLComponents()
            components.scheme = "https"
            components.host = endpoint.host
            components.path = endpoint.path
            components.queryItems = [
                URLQueryItem(name: "name", value: key),
                URLQueryItem(name: "type", value: "A"),
            ]
            guard let url = components.url else { continue }
            let rawRequest = try? Self.buildRawRequest(
                url: url, method: "GET",
                headers: ["Accept": "application/dns-json", "User-Agent": Self.fallbackUserAgent],
                body: nil
            )
            guard let rawRequest else { continue }
            for ip in endpoint.ips {
                if Task.isCancelled { break }
                guard let raw = try? await performTLS(
                    ip: ip, host: endpoint.host, port: 443,
                    request: rawRequest, timeoutMs: 2500, maxBytes: 256 * 1024
                ), let response = try? RawHTTP1Response.parse(raw),
                   response.status == 200,
                   let root = parseJSONObject(response.body),
                   let answer = root.arr("Answer") else { continue }
                var addresses: [String] = []
                for row in answer.compactMap({ $0 as? JSONObject }) where row.int("type") == 1 {
                    let value = row.str("data").trimmingCharacters(in: .whitespacesAndNewlines)
                    guard Self.isPublicIPv4(value), !addresses.contains(value) else { continue }
                    addresses.append(value)
                }
                if !addresses.isEmpty {
                    found = addresses
                    break
                }
            }
        }
        lock.lock()
        cache[key] = (Date(), found)
        lock.unlock()
        return found
    }

    private func performTLS(ip: String, host: String, port: Int,
                            request: Data, timeoutMs: Int, maxBytes: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            queue.async {
                var out = FpEchResponse()
                let status = ip.withCString { ipPtr in
                    host.withCString { hostPtr in
                        request.withUnsafeBytes { requestPtr in
                            fp_tls_https_request(
                                ipPtr, Int32(port), hostPtr,
                                requestPtr.baseAddress?.assumingMemoryBound(to: UInt8.self),
                                requestPtr.count,
                                Int32(timeoutMs), maxBytes, &out
                            )
                        }
                    }
                }
                let message: String = withUnsafePointer(to: &out) { pointer in
                    guard let cString = fp_ech_error_string(pointer) else { return "" }
                    return String(cString: cString)
                }
                if status == 0, out.error_code == 0, let data = out.data, out.length > 0 {
                    let value = Data(bytes: data, count: out.length)
                    fp_ech_free(&out)
                    continuation.resume(returning: value)
                } else {
                    let code = Int(out.error_code)
                    fp_ech_free(&out)
                    if code == 5 {
                        continuation.resume(throwing: SourceError("请求超时", kind: .timeout))
                    } else {
                        continuation.resume(throwing: SourceError(
                            message.isEmpty ? "TLS 握手失败" : message, kind: .network
                        ))
                    }
                }
            }
        }
    }

    private static func isPublicIPv4(_ raw: String) -> Bool {
        var address = in_addr()
        guard inet_pton(AF_INET, raw, &address) == 1 else { return false }
        let network = UInt32(bigEndian: address.s_addr)
        let first = (network >> 24) & 0xff
        let second = (network >> 16) & 0xff
        if first == 0 || first == 10 || first == 127 || first >= 224 { return false }
        if first == 100 && (64...127).contains(second) { return false }
        if first == 169 && second == 254 { return false }
        if first == 172 && (16...31).contains(second) { return false }
        if first == 192 && [0, 2, 88, 168].contains(second) { return false }
        if first == 198 && [18, 19, 51].contains(second) { return false }
        if first == 203 && second == 0 { return false }
        return true
    }

    // MARK: - response

    private static func makeHTTPResponse(url: URL, parsed: RawHTTP1Response) -> HTTPURLResponse? {
        var fields: [String: String] = [:]
        for (name, value) in parsed.headers {
            let key = name.lowercased() == "set-cookie" ? "Set-Cookie" : name
            if let existing = fields[key] {
                fields[key] = existing + ", " + value
            } else {
                fields[key] = value
            }
        }
        return HTTPURLResponse(url: url, statusCode: parsed.status, httpVersion: "HTTP/1.1",
                               headerFields: fields)
    }

    private static func absorbCookies(_ response: RawHTTP1Response, url: URL, into store: CookieStore) {
        for (name, value) in response.headers where name.lowercased() == "set-cookie" {
            let cookies = HTTPCookie.cookies(withResponseHeaderFields: ["Set-Cookie": value], for: url)
            if !cookies.isEmpty { store.absorb(cookies, for: url) }
        }
    }
}

private struct RawHTTP1Response {
    let status: Int
    let headers: [(String, String)]
    let body: Data

    var location: String? {
        headers.first { $0.0.lowercased() == "location" }?.1
    }

    static func parse(_ data: Data) throws -> RawHTTP1Response {
        let separator = Data([0x0d, 0x0a, 0x0d, 0x0a])
        guard let headerRange = data.range(of: separator) else {
            throw SourceError("HTTP 响应无效", kind: .parse)
        }
        let headerData = data.subdata(in: data.startIndex..<headerRange.lowerBound)
        guard let headerText = String(data: headerData, encoding: .isoLatin1) else {
            throw SourceError("HTTP 响应无效", kind: .parse)
        }
        let lines = headerText.components(separatedBy: "\r\n")
        guard let statusLine = lines.first else {
            throw SourceError("HTTP 响应无效", kind: .parse)
        }
        let statusParts = statusLine.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
        guard statusParts.count >= 2, let status = Int(statusParts[1]),
              (100...599).contains(status) else {
            throw SourceError("HTTP 响应无效", kind: .parse)
        }
        var headers: [(String, String)] = []
        var chunked = false
        var contentLength: Int?
        for line in lines.dropFirst() where !line.isEmpty {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[..<colon].trimmingCharacters(in: .whitespacesAndNewlines)
            let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespacesAndNewlines)
            guard HeaderPolicy.isValidName(name), HeaderPolicy.isValidValue(value, maxBytes: 32 * 1024) else {
                continue
            }
            headers.append((name, value))
            let lower = name.lowercased()
            if lower == "transfer-encoding" && value.lowercased().contains("chunked") {
                chunked = true
            } else if lower == "content-length" {
                contentLength = Int(value)
            }
        }
        let rawBody = data.subdata(in: headerRange.upperBound..<data.endIndex)
        let body: Data
        if chunked {
            body = try decodeChunked(rawBody)
        } else if let length = contentLength {
            guard length >= 0 else {
                throw SourceError("HTTP 响应无效", kind: .parse)
            }
            body = rawBody.count >= length ? Data(rawBody.prefix(length)) : rawBody
        } else {
            body = rawBody
        }
        return RawHTTP1Response(status: status, headers: headers, body: Data(body))
    }

    private static func decodeChunked(_ data: Data) throws -> Data {
        var out = Data()
        var cursor = data.startIndex
        while cursor < data.endIndex {
            guard let lineEnd = data[cursor...].range(of: Data([0x0d, 0x0a])) else {
                throw SourceError("分块响应无效", kind: .parse)
            }
            let lineData = data.subdata(in: cursor..<lineEnd.lowerBound)
            guard let line = String(data: lineData, encoding: .ascii) else {
                throw SourceError("分块响应无效", kind: .parse)
            }
            let sizeText = line.split(separator: ";").first.map(String.init) ?? ""
            guard let size = Int(sizeText.trimmingCharacters(in: .whitespaces), radix: 16), size >= 0 else {
                throw SourceError("分块响应无效", kind: .parse)
            }
            cursor = lineEnd.upperBound
            if size == 0 { break }
            let remaining = data.endIndex - cursor
            guard remaining >= 0, size <= remaining, remaining - size >= 2 else {
                throw SourceError("分块响应被截断", kind: .parse)
            }
            out.append(data.subdata(in: cursor..<(cursor + size)))
            cursor += size
            guard data[cursor] == 0x0d && data[cursor + 1] == 0x0a else {
                throw SourceError("分块响应无效", kind: .parse)
            }
            cursor += 2
        }
        return out
    }
}
