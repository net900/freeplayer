import Foundation
import Darwin

/// Bridge/transport error from the BoringSSL ECH helper.
struct V2EchBridgeError: Error {
    let code: Int
    let message: String
}

/// DoH + TLS 1.3 ECH transport used only by V2 sources that declare a validated
/// `manifest.ech`. The ECH config comes from AliDNS's HTTPS record for
/// `cloudflare-ech.com`; target addresses come from DNSPod DoH with curated
/// Cloudflare Anycast fallbacks. The handshake is fail-closed: ECH rejection or
/// certificate failure never falls back to plaintext SNI.
final class V2EchClient: @unchecked Sendable {
    static let shared = V2EchClient()

    private static let defaultUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private static let fallbackIPs = [
        "172.66.166.61", "104.20.16.234", "104.18.10.118",
        "172.67.150.25", "104.18.32.47", "104.18.11.118",
    ]
    private static let configTTL: TimeInterval = 300
    private static let configStaleLimit: TimeInterval = 24 * 3600
    private static let dnsTTL: TimeInterval = 300
    /// Known public anycast endpoints for the DoH bootstrap hosts. Connecting
    /// to these pinned IPs avoids trusting the system resolver before ECH is
    /// established, while SNI and certificate checks still use the real host.
    private static let pinnedDoH: [String: [String]] = [
        "dns.alidns.com": ["223.5.5.5", "223.6.6.6"],
        "doh.pub": ["119.29.29.29", "1.12.12.12", "120.53.53.53"],
    ]

    private let lock = NSLock()
    private let queue = DispatchQueue(label: "fp.v2.ech.connection", qos: .userInitiated, attributes: .concurrent)
    private var cachedConfig: Data?
    private var cachedConfigAt = Date.distantPast
    private var dnsCache: [String: (at: Date, ips: [String])] = [:]
    private var stickyIPs: [String: String] = [:]
    private var cookies: [String: [String: String]] = [:]
    private let cookieURL: URL = AppPaths.applicationSupport.appendingPathComponent("ech_cookies.json")

    private init() {
        if let data = try? Data(contentsOf: cookieURL),
           let root = parseJSONObject(data) {
            for (host, value) in root {
                guard let map = value as? JSONObject else { continue }
                var out: [String: String] = [:]
                for (name, raw) in map {
                    guard let text = raw as? String,
                          Self.validCookieName(name), Self.validHeaderToken(text) else { continue }
                    out[name] = text
                }
                if !out.isEmpty { cookies[host.lowercased()] = out }
            }
        }
    }

    // MARK: - request

    func execute(_ request: V2HTTPRequest, timeout: TimeInterval,
                 maxResponseBytes: Int) async throws -> (Int, String, String?, [String: String], String?) {
        let raw = try await performRequest(request, timeout: timeout,
                                          maxResponseBytes: maxResponseBytes, allowChallenge: false)
        let headers = Self.responseHeaders(raw.headers)
        let contentType = headers["content-type"]?.lowercased() ?? ""
        if !contentType.contains("application/octet-stream"),
           let text = String(data: raw.body, encoding: .utf8) {
            return (raw.status, text, raw.location, headers, nil)
        }
        return (raw.status, "", raw.location, headers, raw.body.base64EncodedString())
    }

    /// Raw ECH fetch used by the local WebView verification proxy. Challenge
    /// responses are returned to the page instead of opening another dialog.
    func proxyExecute(_ request: V2HTTPRequest, timeout: TimeInterval, maxResponseBytes: Int)
        async throws -> (status: Int, headers: [(String, String)], body: Data, location: String?) {
        let raw = try await performRequest(request, timeout: timeout,
                                          maxResponseBytes: maxResponseBytes, allowChallenge: true)
        return (raw.status, raw.headers, raw.body, raw.location)
    }

    func hasClearance(host: String) -> Bool {
        let key = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        lock.lock()
        let entries = cookies[key] ?? [:]
        lock.unlock()
        return entries.contains {
            $0.key.lowercased() == "cf_clearance" && !$0.value.isEmpty
        }
    }

    private func performRequest(_ request: V2HTTPRequest, timeout: TimeInterval,
                                maxResponseBytes: Int, allowChallenge: Bool) async throws -> RawHTTPResponse {
        guard let host = request.url.host?.lowercased(), !host.isEmpty,
              request.url.scheme?.lowercased() == "https" else {
            throw SourceError("V2 ECH requires HTTPS", kind: .http)
        }
        var deadline = Date().addingTimeInterval(max(0.1, timeout))
        let rawLimit = min(64 * 1024 * 1024, max(1, maxResponseBytes) + 512 * 1024)
        var lastError: Error = SourceError("V2 ECH request failed", kind: .network)
        var attempts = 0
        var refreshConfig = false
        while attempts < 3 {
            attempts += 1
            try Task.checkCancellation()
            guard Date() < deadline else {
                throw SourceError("V2 ECH deadline exceeded", kind: .timeout)
            }
            let config = try await configList(refresh: refreshConfig)
            refreshConfig = false
            let ips = await resolveIPs(host: host)
            guard !ips.isEmpty else {
                throw SourceError("V2 ECH DNS returned no public addresses", kind: .network)
            }
            let remaining = deadline.timeIntervalSinceNow
            guard remaining > 0 else {
                throw SourceError("V2 ECH deadline exceeded", kind: .timeout)
            }
            let rawRequest = try buildRawRequest(request, host: host)
            // Hedge a few edges with short timeouts instead of blocking 30s on
            // the first unreachable/poisoned Cloudflare IP (LinDo style).
            let candidates = Array(ips.prefix(4))
            let timeoutMs = Int(max(1000, min(remaining, 6)) * 1000)
            do {
                let (ip, raw) = try await raceRaw(
                    ips: candidates, host: host, request: rawRequest,
                    config: config, timeoutMs: timeoutMs, maxBytes: rawLimit
                )
                rememberStickyIP(ip, host: host)
                let parsed = try Self.parseRawResponse(raw)
                if !allowChallenge && Self.isChallenge(status: parsed.status,
                                                       headers: parsed.headers,
                                                       body: parsed.body) {
                    clearCloudflareCookies(host: host)
                    let challengeURL = request.url.absoluteString
                    let userAgent = request.headers.first { $0.key.caseInsensitiveCompare("User-Agent") == .orderedSame }?.value
                        ?? Self.defaultUserAgent
                    let verified = await EchChallengeCenter.shared.presentAndWait(
                        host: host, urlString: challengeURL, userAgent: userAgent
                    )
                    if verified {
                        // Human verification can take minutes; retry with a
                        // fresh request budget instead of treating the wait as a timeout.
                        deadline = Date().addingTimeInterval(max(1.0, timeout))
                        attempts = 0
                        refreshConfig = false
                        continue
                    }
                    throw SourceError("V2 ECH 需要人工安全验证，请在验证页面完成后重试", code: 428, kind: .network)
                }
                captureCookies(parsed.setCookies, host: host)
                if parsed.body.count > maxResponseBytes {
                    throw SourceError("V2 response byte budget exceeded", kind: .parse)
                }
                return parsed
            } catch let error as V2EchBridgeError {
                if error.code == 2 {
                    invalidateConfig()
                    lastError = SourceError("V2 ECH 被服务器拒绝或握手失败", kind: .network)
                    refreshConfig = true
                } else {
                    clearStickyIP(host: host)
                    lastError = SourceError(
                        error.code == 5 ? "V2 ECH 请求超时" : error.message,
                        kind: error.code == 5 ? .timeout : .network
                    )
                    refreshConfig = true
                }
            }
        }
        throw lastError
    }

    // MARK: - ECH config / DoH

    private func configList(refresh: Bool) async throws -> Data {
        let now = Date()
        lock.lock()
        let cached = cachedConfig
        let cachedAt = cachedConfigAt
        lock.unlock()
        if !refresh, let cached, now.timeIntervalSince(cachedAt) < Self.configTTL {
            return cached
        }
        do {
            let fresh = try await fetchEchConfig()
            lock.lock()
            cachedConfig = fresh
            cachedConfigAt = Date()
            lock.unlock()
            return fresh
        } catch {
            if let cached, now.timeIntervalSince(cachedAt) < Self.configStaleLimit {
                return cached
            }
            throw SourceError("ECH 配置获取失败", kind: .network)
        }
    }

    private func invalidateConfig() {
        lock.lock()
        cachedConfig = nil
        cachedConfigAt = .distantPast
        lock.unlock()
    }

    private func fetchEchConfig() async throws -> Data {
        guard var components = URLComponents(string: "https://dns.alidns.com/resolve") else {
            throw SourceError("ECH DoH URL is invalid", kind: .parse)
        }
        components.queryItems = [
            URLQueryItem(name: "name", value: "cloudflare-ech.com"),
            URLQueryItem(name: "type", value: "HTTPS"),
        ]
        guard let url = components.url else {
            throw SourceError("ECH DoH URL is invalid", kind: .parse)
        }
        let root = try await fetchJSON(url, headers: ["Accept": "application/dns-json"])
        guard let answer = root.arr("Answer") else {
            throw SourceError("ECH 配置获取失败", kind: .network)
        }
        for item in answer.compactMap({ $0 as? JSONObject }) where item.int("type") == 65 {
            let data = item.str("data")
            guard let start = data.range(of: "ech=\"") else { continue }
            let rest = data[start.upperBound...]
            guard let quote = rest.firstIndex(of: "\"") else { continue }
            let encoded = String(rest[..<quote])
            guard let decoded = Data(base64Encoded: encoded, options: .ignoreUnknownCharacters),
                  decoded.count >= 4 else { continue }
            let bytes = [UInt8](decoded.prefix(4))
            let hasVersion = (bytes[0] == 0xfe && bytes[1] == 0x0d)
                || (bytes[2] == 0xfe && bytes[3] == 0x0d)
            if hasVersion { return decoded }
        }
        throw SourceError("ECH 配置获取失败", kind: .network)
    }

    /// Clean DoH IPv4 candidates used by the challenge proxy for transparent
    /// third-party tunnels (for example Cloudflare's Turnstile hosts).
    func resolveTunnelIPs(host: String) async -> [String] {
        await resolveIPs(host: host)
    }

    /// Warm DoH ECH config, edge addresses, Turnstile host and the loopback
    /// certificate in the background, matching LinDo's gateway startup.
    func prewarm(hosts: Set<String>) {
        let list = hosts.map {
            $0.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        }.filter { !$0.isEmpty }
        guard !list.isEmpty else { return }
        Task.detached(priority: .utility) { [self] in
            _ = try? await self.configList(refresh: false)
            for host in list {
                _ = await self.resolveIPs(host: host)
                _ = try? EchTLSCertificate.generate(host: host)
            }
            _ = await self.resolveTunnelIPs(host: "challenges.cloudflare.com")
        }
    }

    private func rememberStickyIP(_ ip: String, host: String) {
        let key = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        lock.lock()
        stickyIPs[key] = ip
        lock.unlock()
    }

    private func clearStickyIP(host: String) {
        let key = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        lock.lock()
        stickyIPs.removeValue(forKey: key)
        lock.unlock()
    }

    private static func orderIPs(_ ips: [String], sticky: String?) -> [String] {
        guard let sticky, !sticky.isEmpty else { return ips }
        var out = ips.filter { $0 != sticky }
        out.insert(sticky, at: 0)
        return out
    }

    private final class IPRaceState: @unchecked Sendable {
        let lock = NSLock()
        var finished = false
        var remaining: Int
        var lastError: Error?

        init(_ remaining: Int) { self.remaining = remaining }
    }

    /// Race candidate IPs with a delayed hedge. The primary edge is tried
    /// first; if it stalls, alternates start ~700ms apart so an unreachable
    /// Wi-Fi edge cannot hold up verification or page loads.
    private func raceRaw(ips: [String], host: String, request: Data, config: Data,
                         timeoutMs: Int, maxBytes: Int) async throws -> (String, Data) {
        guard !ips.isEmpty else {
            throw SourceError("V2 ECH DNS returned no public addresses", kind: .network)
        }
        if ips.count == 1 {
            let raw = try await performRaw(ip: ips[0], host: host, request: request,
                                           config: config, timeoutMs: timeoutMs, maxBytes: maxBytes)
            return (ips[0], raw)
        }
        return try await withCheckedThrowingContinuation { continuation in
            let state = IPRaceState(ips.count)
            for (index, ip) in ips.enumerated() {
                Task.detached(priority: .userInitiated) { [self] in
                    if index > 0 {
                        try? await Task.sleep(nanoseconds: UInt64(index) * 700_000_000)
                        state.lock.lock()
                        let skip = state.finished
                        state.lock.unlock()
                        if skip { return }
                    }
                    do {
                        let raw = try await self.performRaw(
                            ip: ip, host: host, request: request, config: config,
                            timeoutMs: timeoutMs, maxBytes: maxBytes
                        )
                        state.lock.lock()
                        let first = !state.finished
                        if first { state.finished = true }
                        state.lock.unlock()
                        if first { continuation.resume(returning: (ip, raw)) }
                    } catch {
                        state.lock.lock()
                        if state.finished {
                            state.lock.unlock()
                            return
                        }
                        if let bridge = error as? V2EchBridgeError, bridge.code == 2 {
                            state.finished = true
                            state.lock.unlock()
                            continuation.resume(throwing: bridge)
                            return
                        }
                        state.remaining -= 1
                        state.lastError = error
                        if state.remaining == 0 {
                            state.finished = true
                            let finalError = state.lastError
                                ?? SourceError("V2 ECH request failed", kind: .network)
                            state.lock.unlock()
                            continuation.resume(throwing: finalError)
                        } else {
                            state.lock.unlock()
                        }
                    }
                }
            }
        }
    }

    private func resolveIPs(host: String) async -> [String] {
        let key = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        let now = Date()
        lock.lock()
        if let cached = dnsCache[key], now.timeIntervalSince(cached.at) < Self.dnsTTL {
            let sticky = stickyIPs[key]
            lock.unlock()
            return Self.orderIPs(cached.ips, sticky: sticky)
        }
        lock.unlock()
        var found: [String] = []
        if var components = URLComponents(string: "https://doh.pub/dns-query") {
            components.queryItems = [
                URLQueryItem(name: "name", value: key),
                URLQueryItem(name: "type", value: "A"),
            ]
            if let url = components.url,
               let root = try? await fetchJSON(url, headers: ["Accept": "application/dns-json"]),
               let answer = root.arr("Answer") {
                for item in answer.compactMap({ $0 as? JSONObject }) where item.int("type") == 1 {
                    let ip = item.str("data").trimmingCharacters(in: .whitespacesAndNewlines)
                    guard Self.isPublicIPv4(ip), !found.contains(ip) else { continue }
                    found.append(ip)
                }
            }
        }
        for ip in Self.fallbackIPs where !found.contains(ip) {
            found.append(ip)
        }
        lock.lock()
        dnsCache[key] = (Date(), found)
        let sticky = stickyIPs[key]
        lock.unlock()
        return Self.orderIPs(found, sticky: sticky)
    }

    private func fetchJSON(_ url: URL, headers: [String: String]) async throws -> JSONObject {
        if let host = url.host?.lowercased(), let ips = Self.pinnedDoH[host] {
            if let result = try? await fetchPinnedJSON(url: url, host: host, ips: ips,
                                                       headers: headers) {
                return result
            }
        }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 5
        configuration.timeoutIntervalForResource = 5
        configuration.waitsForConnectivity = false
        let session = URLSession(configuration: configuration)
        defer { session.finishTasksAndInvalidate() }
        var request = URLRequest(url: url, timeoutInterval: 5)
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              data.count <= 512 * 1024, let root = parseJSONObject(data) else {
            throw SourceError("ECH DoH request failed", kind: .network)
        }
        return root
    }

    private func fetchPinnedJSON(url: URL, host: String, ips: [String],
                                 headers: [String: String]) async throws -> JSONObject {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            throw SourceError("ECH DoH URL is invalid", kind: .parse)
        }
        var path = components.percentEncodedPath
        if path.isEmpty { path = "/" }
        if let query = components.percentEncodedQuery, !query.isEmpty { path += "?" + query }
        var request = "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n"
        request += "Accept: application/dns-json\r\nUser-Agent: " + Self.defaultUserAgent + "\r\n"
        for (name, value) in headers.sorted(by: { $0.key < $1.key })
        where name.caseInsensitiveCompare("Accept") != .orderedSame {
            guard HeaderPolicy.isValidName(name), HeaderPolicy.isValidValue(value, maxBytes: 4096) else { continue }
            request += name + ": " + value + "\r\n"
        }
        request += "\r\n"
        let rawRequest = Data(request.utf8)
        var lastError: Error = SourceError("ECH DoH request failed", kind: .network)
        for ip in ips {
            try Task.checkCancellation()
            do {
                let raw = try await performPinnedTLS(ip: ip, host: host, request: rawRequest,
                                                     timeoutMs: 5000, maxBytes: 512 * 1024)
                let parsed = try Self.parseRawResponse(raw)
                guard parsed.status == 200, parsed.body.count <= 512 * 1024,
                      let root = parseJSONObject(parsed.body) else {
                    throw SourceError("ECH DoH request failed", kind: .network)
                }
                return root
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    private func performPinnedTLS(ip: String, host: String, request: Data,
                                  timeoutMs: Int, maxBytes: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            queue.async {
                var out = FpEchResponse()
                let status = ip.withCString { ipPtr in
                    host.withCString { hostPtr in
                        request.withUnsafeBytes { requestPtr in
                            fp_tls_https_request(
                                ipPtr, 443, hostPtr,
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
                    continuation.resume(throwing: V2EchBridgeError(
                        code: code, message: message.isEmpty ? "ECH DoH TLS request failed" : message
                    ))
                }
            }
        }
    }

    private static func isPublicIPv4(_ raw: String) -> Bool {
        var address = in_addr()
        guard inet_pton(AF_INET, raw, &address) == 1 else { return false }
        var network = UInt32(bigEndian: address.s_addr)
        let first = (network >> 24) & 0xff
        let second = (network >> 16) & 0xff
        if first == 0 || first == 10 || first == 127 || first >= 224 { return false }
        if first == 100 && (64...127).contains(second) { return false }
        if first == 169 && second == 254 { return false }
        if first == 172 && (16...31).contains(second) { return false }
        if first == 192 && [0, 2, 88, 168].contains(second) { return false }
        if first == 198 && [18, 19, 51].contains(second) { return false }
        if first == 203 && second == 0 { return false }
        network = 0
        return true
    }

    // MARK: - cookies

    private func cookieHeader(for host: String, existing: String?) -> String {
        let override = Self.parseCookieHeader(existing)
        let key = host.lowercased()
        lock.lock()
        let stored = cookies[key] ?? [:]
        lock.unlock()
        var merged: [String: String] = [:]
        for (name, value) in stored { merged[name] = value }
        for (name, value) in override { merged[name] = value }
        return merged.keys.sorted().compactMap { name in
            merged[name].map { "\(name)=\($0)" }
        }.joined(separator: "; ")
    }

    private func captureCookies(_ values: [String], host: String) {
        guard !values.isEmpty else { return }
        let key = host.lowercased()
        lock.lock()
        var current = cookies[key] ?? [:]
        for raw in values {
            let first = raw.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
            guard let equals = first.firstIndex(of: "=") else { continue }
            let name = first[..<equals].trimmingCharacters(in: .whitespacesAndNewlines)
            let value = first[first.index(after: equals)...].trimmingCharacters(in: .whitespacesAndNewlines)
            guard Self.validCookieName(name), Self.validHeaderToken(value) else { continue }
            current[name] = value
        }
        cookies[key] = current
        lock.unlock()
        persistCookies()
    }

    /// Merge cookies produced by the interactive WKWebView verification page
    /// into the ECH cookie jar used by subsequent raw TLS requests.
    func importCookies(host: String, values: [String: String]) {
        let key = host.lowercased()
        lock.lock()
        var current = cookies[key] ?? [:]
        var changed = false
        for (name, value) in values
        where Self.validCookieName(name) && Self.validHeaderToken(value) {
            if current[name] != value {
                current[name] = value
                changed = true
            }
        }
        if changed { cookies[key] = current }
        lock.unlock()
        if changed { persistCookies() }
    }

    private func clearCloudflareCookies(host: String) {
        let key = host.lowercased()
        lock.lock()
        var current = cookies[key] ?? [:]
        for name in current.keys {
            let lower = name.lowercased()
            if lower.hasPrefix("cf_") || lower.hasPrefix("__cf") || lower.contains("challenge") {
                current.removeValue(forKey: name)
            }
        }
        cookies[key] = current
        lock.unlock()
        persistCookies()
    }

    func clearCookies() {
        lock.lock()
        cookies.removeAll()
        lock.unlock()
        try? FileManager.default.removeItem(at: cookieURL)
    }

    func clearCookies(hosts: Set<String>) {
        guard !hosts.isEmpty else { return }
        lock.lock()
        for host in hosts { cookies.removeValue(forKey: host.lowercased()) }
        lock.unlock()
        persistCookies()
    }

    private func persistCookies() {
        lock.lock()
        let snapshot = cookies
        lock.unlock()
        var root: JSONObject = [:]
        for (host, map) in snapshot { root[host] = map as JSONObject }
        guard let data = jsonStringify(root)?.data(using: .utf8) else { return }
        try? data.write(to: cookieURL, options: .atomic)
    }

    private static func parseCookieHeader(_ raw: String?) -> [String: String] {
        guard let raw, !raw.isEmpty else { return [:] }
        var out: [String: String] = [:]
        for pair in raw.split(separator: ";") {
            guard let equals = pair.firstIndex(of: "=") else { continue }
            let name = pair[..<equals].trimmingCharacters(in: .whitespacesAndNewlines)
            let value = pair[pair.index(after: equals)...].trimmingCharacters(in: .whitespacesAndNewlines)
            guard validCookieName(name), validHeaderToken(value) else { continue }
            out[name] = value
        }
        return out
    }

    private static func canonicalHeaderName(_ name: String) -> String {
        name.split(separator: "-", omittingEmptySubsequences: false).map { part in
            guard let first = part.first else { return String(part) }
            return String(first).uppercased() + part.dropFirst().lowercased()
        }.joined(separator: "-")
    }

    private static func validCookieName(_ value: String) -> Bool {
        !value.isEmpty && value.count <= 128
            && value.allSatisfy { $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" || $0 == "." }
    }

    private static func validHeaderToken(_ value: String) -> Bool {
        !value.isEmpty && value.utf8.count <= 8192
            && value.unicodeScalars.allSatisfy { $0.value > 0x20 && $0.value <= 0x7e && $0.value != 0x3b }
    }

    // MARK: - raw HTTP

    private func buildRawRequest(_ request: V2HTTPRequest, host: String) throws -> Data {
        guard let components = URLComponents(url: request.url, resolvingAgainstBaseURL: false) else {
            throw SourceError("V2 ECH URL is invalid", kind: .parse)
        }
        var path = components.percentEncodedPath
        if path.isEmpty { path = "/" }
        if let query = components.percentEncodedQuery, !query.isEmpty { path += "?" + query }
        var headers: [String: String] = [:]
        var existingCookie: String?
        var hasUserAgent = false
        for (name, value) in request.headers {
            let lower = name.lowercased()
            if ["host", "connection", "content-length", "accept-encoding", "transfer-encoding"].contains(lower) {
                continue
            }
            if lower == "cookie" {
                existingCookie = value
                continue
            }
            guard HeaderPolicy.isValidName(name), HeaderPolicy.isValidValue(value, maxBytes: 16384) else {
                throw SourceError("V2 ECH header is invalid", kind: .parse)
            }
            if lower == "user-agent" { hasUserAgent = true }
            headers[name] = value
        }
        if !hasUserAgent { headers["User-Agent"] = Self.defaultUserAgent }
        if headers.keys.contains(where: { $0.caseInsensitiveCompare("Accept") == .orderedSame }) == false {
            headers["Accept"] = "*/*"
        }
        let cookie = cookieHeader(for: host, existing: existingCookie)
        if !cookie.isEmpty { headers["Cookie"] = cookie }
        var canonical: [String: String] = [:]
        for (name, value) in headers {
            canonical[Self.canonicalHeaderName(name)] = value
        }
        headers = canonical
        let port = request.url.port ?? 443
        let hostHeader = port == 443 ? host : "\(host):\(port)"
        var head = "\(request.method) \(path) HTTP/1.1\r\nHost: \(hostHeader)\r\nConnection: close\r\nAccept-Encoding: identity\r\n"
        // The V2 host lowercases script headers. This origin challenges those
        // HTTP/1.1 requests, while the verification WebView's canonical header
        // names receive the real page.
        for (name, value) in headers.sorted(by: { $0.key.lowercased() < $1.key.lowercased() }) {
            head += "\(Self.canonicalHeaderName(name)): \(value)\r\n"
        }
        if let body = request.body {
            head += "Content-Length: \(body.count)\r\n"
            head += "\r\n"
            var data = Data(head.utf8)
            data.append(body)
            return data
        }
        head += "\r\n"
        return Data(head.utf8)
    }

    private func performRaw(ip: String, host: String, request: Data, config: Data,
                            timeoutMs: Int, maxBytes: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            queue.async {
                var out = FpEchResponse()
                let status = ip.withCString { ipPtr in
                    host.withCString { hostPtr in
                        request.withUnsafeBytes { requestPtr in
                            config.withUnsafeBytes { configPtr in
                                fp_ech_https_request(
                                    ipPtr, 443, hostPtr,
                                    requestPtr.baseAddress?.assumingMemoryBound(to: UInt8.self),
                                    requestPtr.count,
                                    configPtr.baseAddress?.assumingMemoryBound(to: UInt8.self),
                                    configPtr.count,
                                    Int32(timeoutMs), maxBytes, &out
                                )
                            }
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
                    continuation.resume(throwing: V2EchBridgeError(
                        code: code, message: message.isEmpty ? "V2 ECH request failed" : message
                    ))
                }
            }
        }
    }

    private struct RawHTTPResponse {
        var status: Int
        var headers: [(String, String)]
        var body: Data
        var location: String?
        var setCookies: [String]
    }

    private static func parseRawResponse(_ data: Data) throws -> RawHTTPResponse {
        let separator = Data([0x0d, 0x0a, 0x0d, 0x0a])
        guard let headerRange = data.range(of: separator) else {
            throw SourceError("V2 ECH HTTP response is invalid", kind: .parse)
        }
        let headerData = data.subdata(in: data.startIndex..<headerRange.lowerBound)
        guard let headerText = String(data: headerData, encoding: .isoLatin1) else {
            throw SourceError("V2 ECH HTTP response is invalid", kind: .parse)
        }
        let lines = headerText.components(separatedBy: "\r\n")
        guard let statusLine = lines.first else {
            throw SourceError("V2 ECH HTTP response is invalid", kind: .parse)
        }
        let statusParts = statusLine.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
        guard statusParts.count >= 2, let status = Int(statusParts[1]),
              (100...599).contains(status) else {
            throw SourceError("V2 ECH HTTP response is invalid", kind: .parse)
        }
        var headers: [(String, String)] = []
        var setCookies: [String] = []
        var location: String?
        var chunked = false
        var contentLength: Int?
        for line in lines.dropFirst() where !line.isEmpty {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[..<colon].trimmingCharacters(in: .whitespacesAndNewlines)
            let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespacesAndNewlines)
            let lower = name.lowercased()
            headers.append((name, value))
            if lower == "set-cookie" { setCookies.append(value) }
            else if lower == "location" { location = value }
            else if lower == "transfer-encoding" && value.lowercased().contains("chunked") {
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
                throw SourceError("V2 ECH HTTP response is invalid", kind: .parse)
            }
            body = rawBody.count >= length ? Data(rawBody.prefix(length)) : rawBody
        } else {
            body = rawBody
        }
        return RawHTTPResponse(status: status, headers: headers, body: Data(body),
                               location: location, setCookies: setCookies)
    }

    private static func decodeChunked(_ data: Data) throws -> Data {
        var out = Data()
        var cursor = data.startIndex
        while cursor < data.endIndex {
            let lineEnd = data[cursor...].range(of: Data([0x0d, 0x0a]))
            guard let lineEnd else {
                throw SourceError("V2 ECH chunked response is invalid", kind: .parse)
            }
            let lineData = data.subdata(in: cursor..<lineEnd.lowerBound)
            guard let line = String(data: lineData, encoding: .ascii) else {
                throw SourceError("V2 ECH chunked response is invalid", kind: .parse)
            }
            let sizeText = line.split(separator: ";").first.map(String.init) ?? ""
            guard let size = Int(sizeText.trimmingCharacters(in: .whitespaces), radix: 16), size >= 0 else {
                throw SourceError("V2 ECH chunked response is invalid", kind: .parse)
            }
            cursor = lineEnd.upperBound
            if size == 0 { break }
            let remaining = data.endIndex - cursor
            guard remaining >= 0, size <= remaining, remaining - size >= 2 else {
                throw SourceError("V2 ECH chunked response is truncated", kind: .parse)
            }
            let chunk = data.subdata(in: cursor..<(cursor + size))
            out.append(chunk)
            cursor += size
            if data[cursor] == 0x0d && data[cursor + 1] == 0x0a {
                cursor += 2
            } else {
                throw SourceError("V2 ECH chunked response is invalid", kind: .parse)
            }
        }
        return out
    }

    private static func responseHeaders(_ headers: [(String, String)]) -> [String: String] {
        var out: [String: String] = [:]
        for (rawName, value) in headers {
            let key = rawName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !key.isEmpty else { continue }
            if var existing = out[key] {
                existing += key == "set-cookie" ? "\n" : ", "
                if existing.utf8.count + value.utf8.count <= 32_768 { existing += value }
                out[key] = existing
            } else if value.utf8.count <= 32_768 {
                out[key] = value
            }
        }
        return out
    }

    static func isChallenge(status: Int, headers: [(String, String)], body: Data) -> Bool {
        for (name, value) in headers where name.lowercased() == "cf-mitigated" {
            if value.lowercased().contains("challenge") { return true }
        }
        guard [403, 429, 503].contains(status), body.count <= 2 * 1024 * 1024 else {
            return false
        }
        let text = String(data: body.prefix(512 * 1024), encoding: .utf8)
            ?? String(data: body.prefix(512 * 1024), encoding: .isoLatin1)
            ?? ""
        let lower = text.lowercased()
        return lower.contains("just a moment")
            || lower.contains("attention required! | cloudflare")
            || lower.contains("challenges.cloudflare.com")
            || lower.contains("/cdn-cgi/challenge-platform/")
            || lower.contains("cf-chl")
    }
}
