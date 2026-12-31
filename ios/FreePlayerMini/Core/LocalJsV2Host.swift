import Foundation
import JavaScriptCore

// MARK: - HTTP policy

struct V2HTTPRequest {
    var method: String
    var url: URL
    var headers: [String: String]
    var body: Data?
    var ech: Bool = false
    var echFallback: Bool = true
    var followRedirects: Bool = true
}

struct V2HTTPResponse {
    var status: Int
    var body: String
    var location: String? = nil
    var headers: [String: String] = [:]
    /// Base64 of raw bytes for binary payloads (application/octet-stream or non-UTF-8).
    var bodyBase64: String? = nil
}

/// Host-owned V2 HTTP policy. A plugin can be restricted to exact HTTPS origins
/// or (for user-installed scripts) allow any public HTTPS host; in both cases a
/// manifest `policy` may only narrow/declare validated HTTPS allowlists.
struct V2HttpPolicy {
    var allowedOrigins: Set<String>
    var allowedHeaders: Set<String>
    var mediaDomains: Set<String>
    var requestDomains: Set<String>
    var allowAll: Bool
    var mediaHeaders: [String: String]

    static let defaultHeaders: Set<String> = ["accept", "content-type"]

    init(allowedOrigins: Set<String> = [], allowedHeaders: Set<String> = V2HttpPolicy.defaultHeaders,
         mediaDomains: Set<String> = [], requestDomains: Set<String> = [],
         allowAll: Bool = false, mediaHeaders: [String: String] = [:]) throws {
        for origin in allowedOrigins {
            _ = try V2HttpPolicy.parseHttpsOrigin(origin)
        }
        self.allowedOrigins = Set(allowedOrigins.map { V2HttpPolicy.originKey($0) })
        self.allowedHeaders = Set(allowedHeaders.map { $0.lowercased() })
        self.mediaDomains = Set(mediaDomains.map { V2HttpPolicy.normalizeDomain($0) }.filter { !$0.isEmpty })
        self.requestDomains = Set(requestDomains.map { V2HttpPolicy.normalizeDomain($0) }.filter { !$0.isEmpty })
        self.allowAll = allowAll
        self.mediaHeaders = mediaHeaders
    }

    func validate(_ json: JSONObject, remainingBytes: Int) throws -> (V2HTTPRequest, Int) {
        guard let method = json["method"] as? String else {
            throw SourceError("Missing V2 HTTP method", kind: .parse)
        }
        guard method == "GET" || method == "POST" else {
            throw SourceError("Only GET and POST are allowed for V2", kind: .http)
        }
        guard let rawURL = json["url"] as? String else {
            throw SourceError("Missing V2 HTTP URL", kind: .parse)
        }
        guard rawURL.utf8.count <= max(0, remainingBytes) else {
            throw SourceError("V2 request byte budget exceeded", kind: .parse)
        }
        guard let url = try Self.parseHTTPS(rawURL) else {
            throw SourceError("V2 requires an HTTPS URL without credentials or fragments", kind: .http)
        }
        if !allowAll {
            let origin = Self.originKey(url)
            let host = url.host?.lowercased() ?? ""
            if !allowedOrigins.contains(origin) && !Self.hostMatches(host, suffixes: requestDomains) {
                throw SourceError("V2 URL origin is not allowed for this plugin", kind: .http)
            }
        }
        var bytes = method.utf8.count + rawURL.utf8.count
        var headers: [String: String] = [:]
        if let value = json["headers"] {
            guard let requested = value as? JSONObject else {
                throw SourceError("Invalid V2 HTTP headers", kind: .parse)
            }
            for (name, rawValue) in requested {
                let key = name.lowercased()
                if (!allowAll && !allowedHeaders.contains(key)) || headers[key] != nil {
                    throw SourceError("Disallowed or duplicate V2 HTTP header", kind: .http)
                }
                guard let text = rawValue as? String, !text.isEmpty, text.utf8.count <= 16_384,
                      HeaderPolicy.isValidName(name), text.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value <= 0x7e }) else {
                    throw SourceError("V2 HTTP header must be text", kind: .parse)
                }
                bytes += key.utf8.count + text.utf8.count
                headers[key] = text
            }
        }
        var textBody: String?
        if let value = json["body"] {
            guard let text = value as? String else {
                throw SourceError("V2 HTTP body must be text", kind: .parse)
            }
            textBody = text
        }
        var encodedBody: String?
        if let value = json["body_base64"] {
            guard let text = value as? String else {
                throw SourceError("V2 HTTP base64 body must be text", kind: .parse)
            }
            encodedBody = text
        }
        if textBody != nil && encodedBody != nil {
            throw SourceError("V2 HTTP body must use one encoding", kind: .parse)
        }
        if method == "GET" && (textBody != nil || encodedBody != nil) {
            throw SourceError("V2 GET may not include a body", kind: .http)
        }
        var body: Data?
        if let encodedBody {
            guard let decoded = Data(base64Encoded: encodedBody, options: []) else {
                throw SourceError("V2 HTTP base64 body is invalid", kind: .parse)
            }
            body = decoded
        } else if let textBody {
            body = Data(textBody.utf8)
        }
        let bodyBytes = body?.count ?? 0
        guard bytes <= remainingBytes, bodyBytes <= remainingBytes - bytes else {
            throw SourceError("V2 request byte budget exceeded", kind: .parse)
        }
        bytes += bodyBytes
        var followRedirects = true
        if let value = json["follow_redirects"] {
            guard let flag = value as? Bool else {
                throw SourceError("V2 follow_redirects must be boolean", kind: .parse)
            }
            followRedirects = flag
        }
        return (V2HTTPRequest(method: method, url: url, headers: headers, body: body,
                              followRedirects: followRedirects), bytes)
    }

    func hostAllowed(_ domain: String) -> Bool {
        if allowAll { return true }
        let wanted = Self.normalizeDomain(domain)
        guard !wanted.isEmpty else { return false }
        if allowedOrigins.contains("\(wanted):443") { return true }
        return Self.hostMatches(wanted, suffixes: mediaDomains) || Self.hostMatches(wanted, suffixes: requestDomains)
    }

    func directMediaURL(_ raw: String) throws -> URL {
        guard let url = try Self.parseHTTPS(raw), let host = url.host?.lowercased() else {
            throw Self.unsupportedPlay("V2 media requires an allowlisted HTTPS origin")
        }
        let allowed: Bool
        if allowAll {
            allowed = true
        } else {
            allowed = allowedOrigins.contains(Self.originKey(url))
                || Self.hostMatches(host, suffixes: mediaDomains)
        }
        guard allowed else {
            throw Self.unsupportedPlay("V2 media requires an allowlisted HTTPS origin")
        }
        guard !HostPolicy.isPrivate(host), host.contains("."), !host.hasSuffix(".local") else {
            throw Self.unsupportedPlay("V2 media requires a non-local hostname")
        }
        return url
    }

    static func fromManifest(_ json: JSONObject) throws -> V2HttpPolicy {
        func strings(_ key: String, max: Int) throws -> [String] {
            guard let value = json[key] else { return [] }
            guard let array = value as? [Any] else {
                throw SourceError("V2 manifest policy.\(key) must be an array", kind: .parse)
            }
            guard array.count <= max else {
                throw SourceError("V2 manifest policy.\(key) has too many entries", kind: .parse)
            }
            var out: [String] = []
            for item in array {
                guard let text = item as? String else {
                    throw SourceError("V2 manifest policy.\(key) entries must be strings", kind: .parse)
                }
                let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty, trimmed.utf8.count <= 512 else {
                    throw SourceError("V2 manifest policy.\(key) entry is invalid", kind: .parse)
                }
                out.append(trimmed)
            }
            return out
        }
        let origins = try strings("origins", max: 32)
        let mediaOrigins = try strings("media_origins", max: 32)
        let headerList = try strings("headers", max: 64)
        let mediaDomains = try strings("media_domains", max: 32)
        let requestDomains = try strings("request_domains", max: 32)
        let metadataDomains = try strings("metadata_domains", max: 32)
        var headers = defaultHeaders
        for name in headerList {
            guard HeaderPolicy.isValidName(name) else {
                throw SourceError("V2 manifest policy header name is invalid", kind: .parse)
            }
            headers.insert(name.lowercased())
        }
        var mediaHeaders: [String: String] = [:]
        if let raw = json["media_headers"] {
            guard let map = raw as? JSONObject, map.count <= 16 else {
                throw SourceError("V2 manifest policy.media_headers has too many entries", kind: .parse)
            }
            for (name, value) in map {
                guard HeaderPolicy.isValidName(name), let text = value as? String,
                      text.utf8.count <= 2048, HeaderPolicy.isValidValue(text, maxBytes: 2048) else {
                    throw SourceError("V2 manifest media header is invalid", kind: .parse)
                }
                mediaHeaders[name] = text
            }
        }
        let allRequestDomains = Set(requestDomains + metadataDomains)
        return try V2HttpPolicy(
            allowedOrigins: Set(origins + mediaOrigins),
            allowedHeaders: headers,
            mediaDomains: Set(mediaDomains).union(allRequestDomains),
            requestDomains: allRequestDomains,
            allowAll: false,
            mediaHeaders: mediaHeaders
        )
    }

    static func echDomains(_ json: JSONObject, policy: V2HttpPolicy) throws -> Set<String> {
        guard let ech = json.obj("ech"), ech.bool("enabled") else { return [] }
        guard let rows = ech.arr("domains"), (1...16).contains(rows.count) else {
            throw SourceError("Invalid V2 manifest ech domains", kind: .parse)
        }
        var out = Set<String>()
        for row in rows {
            guard let raw = row as? String else {
                throw SourceError("Invalid V2 manifest ech domain", kind: .parse)
            }
            let domain = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard domain.range(of: #"\A[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+\z"#,
                               options: .regularExpression) != nil,
                  policy.hostAllowed(domain) else {
                throw SourceError("Invalid V2 manifest ech domain", kind: .parse)
            }
            out.insert(domain)
        }
        return out
    }

    private static func unsupportedPlay(_ message: String) -> SourceError {
        SourceError(message, code: 501, kind: .unsupported)
    }

    private static func parseHTTPS(_ raw: String) throws -> URL? {
        guard raw.hasPrefix("https://"), raw.utf8.count <= 8192,
              raw.unicodeScalars.allSatisfy({ $0.value > 0x20 && $0.value != 0x7f && $0.value != 0x5c && $0.value != 0x23 }) else {
            return nil
        }
        let authority = raw.dropFirst("https://".count).prefix { $0 != "/" && $0 != "?" }
        guard !authority.isEmpty, !authority.contains("@") else { return nil }
        guard let parts = URLComponents(string: raw), parts.scheme?.lowercased() == "https",
              parts.percentEncodedUser == nil, parts.percentEncodedPassword == nil,
              parts.percentEncodedFragment == nil, let host = parts.host, !host.isEmpty,
              !HostPolicy.isPrivate(host), (1...65535).contains(parts.port ?? 443),
              let url = parts.url else { return nil }
        let canonical = host.lowercased() + (parts.port.map { ":\($0)" } ?? "")
        guard authority.lowercased() == canonical.lowercased() else { return nil }
        return url
    }

    private static func parseHttpsOrigin(_ raw: String) throws -> (String, Int) {
        guard let url = try parseHTTPS(raw), url.path.isEmpty || url.path == "/", url.query == nil else {
            throw SourceError("Invalid V2 HTTPS origin", kind: .parse)
        }
        return (url.host?.lowercased() ?? "", url.port ?? 443)
    }

    private static func originKey(_ raw: String) -> String {
        if let url = try? parseHTTPS(raw) { return originKey(url) }
        return raw.lowercased()
    }

    private static func originKey(_ url: URL) -> String {
        "\(url.host?.lowercased() ?? ""):\(url.port ?? 443)"
    }

    private static func normalizeDomain(_ raw: String) -> String {
        raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            .trimmingCharacters(in: CharacterSet(charactersIn: "."))
    }

    private static func hostMatches(_ host: String, suffixes: Set<String>) -> Bool {
        let value = host.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        return suffixes.contains { value == $0 || value.hasSuffix("." + $0) }
    }
}

// MARK: - Transport

/// One isolated URLSession shared by a source's request path. No cookies, no
/// cache, no automatic redirects, and bounded response collection. Same-origin
/// redirects are followed manually with V2 method-switch semantics.
final class V2HTTPTransport: @unchecked Sendable {
    private let delegate: Delegate
    private let session: URLSession

    init() {
        // Keep HTTP/2 connections alive between V2 steps. Creating and
        // invalidating a URLSession for every request forced a fresh TLS
        // handshake for each of Hongguo's three sequential play steps.
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 300
        configuration.timeoutIntervalForResource = 300
        configuration.waitsForConnectivity = false
        configuration.connectionProxyDictionary = [:]
        configuration.httpAdditionalHeaders = [:]
        configuration.httpMaximumConnectionsPerHost = 6
        let delegate = Delegate()
        self.delegate = delegate
        self.session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
    }

    deinit {
        session.invalidateAndCancel()
    }

    private final class Transfer {
        let continuation: CheckedContinuation<(Data, HTTPURLResponse), Error>
        let limit: Int
        var data = Data()
        var response: HTTPURLResponse?
        var failure: Error?

        init(_ continuation: CheckedContinuation<(Data, HTTPURLResponse), Error>, limit: Int) {
            self.continuation = continuation
            self.limit = limit
        }
    }

    private final class Delegate: NSObject, URLSessionDataDelegate {
        let lock = NSLock()
        var transfers: [Int: Transfer] = [:]

        func urlSession(_ session: URLSession, task: URLSessionTask,
                        willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest,
                        completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                        didReceive response: URLResponse,
                        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
            guard let http = response as? HTTPURLResponse else {
                lock.lock()
                transfers[dataTask.taskIdentifier]?.failure = SourceError("V2 HTTP response is invalid", kind: .parse)
                lock.unlock()
                completionHandler(.cancel)
                return
            }
            lock.lock()
            if let transfer = transfers[dataTask.taskIdentifier] {
                if http.expectedContentLength > Int64(transfer.limit) {
                    transfer.failure = SourceError("V2 response byte budget exceeded", kind: .parse)
                    lock.unlock()
                    completionHandler(.cancel)
                    return
                }
                transfer.response = http
            }
            lock.unlock()
            completionHandler(.allow)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
            lock.lock()
            guard let transfer = transfers[dataTask.taskIdentifier], transfer.failure == nil else {
                lock.unlock()
                return
            }
            guard transfer.data.count + data.count <= transfer.limit else {
                transfer.failure = SourceError("V2 response byte budget exceeded", kind: .parse)
                lock.unlock()
                dataTask.cancel()
                return
            }
            transfer.data.append(data)
            lock.unlock()
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
            lock.lock()
            let transfer = transfers.removeValue(forKey: task.taskIdentifier)
            lock.unlock()
            guard let transfer else { return }
            if let failure = transfer.failure {
                transfer.continuation.resume(throwing: failure)
            } else if let error {
                if (error as? URLError)?.code == .cancelled || error is CancellationError {
                    transfer.continuation.resume(throwing: CancellationError())
                } else if (error as? URLError)?.code == .timedOut {
                    transfer.continuation.resume(throwing: SourceError("V2 HTTP 请求超时", kind: .timeout))
                } else {
                    transfer.continuation.resume(throwing: SourceError("V2 network request failed", kind: .network))
                }
            } else if let response = transfer.response {
                transfer.continuation.resume(returning: (transfer.data, response))
            } else {
                transfer.continuation.resume(throwing: SourceError("V2 HTTP response is invalid", kind: .parse))
            }
        }

        func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            handle(challenge, completionHandler)
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            handle(challenge, completionHandler)
        }

        private func handle(_ challenge: URLAuthenticationChallenge,
                            _ completion: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            let method = challenge.protectionSpace.authenticationMethod
            completion(method == NSURLAuthenticationMethodServerTrust ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
        }
    }

    private static let redirectCodes: Set<Int> = [301, 302, 303, 307, 308]

    func send(_ request: V2HTTPRequest, timeout: TimeInterval, maxResponseBytes: Int) async throws -> V2HTTPResponse {
        let deadline = Date().addingTimeInterval(max(0.1, timeout))
        var current = request
        var redirects = 0
        while true {
            let remaining = deadline.timeIntervalSinceNow
            guard remaining > 0 else {
                throw SourceError("V2 HTTP deadline exceeded", kind: .timeout)
            }
            let (status, body, location, headers, bodyBase64) = try await executeOnce(
                current, timeout: remaining, maxResponseBytes: maxResponseBytes
            )
            if (300...399).contains(status) && !current.followRedirects {
                return V2HTTPResponse(status: status, body: body, location: location, headers: headers, bodyBase64: bodyBase64)
            }
            if status >= 100 && status <= 599 && !(300...399).contains(status) {
                return V2HTTPResponse(status: status, body: body, location: nil, headers: headers, bodyBase64: bodyBase64)
            }
            guard Self.redirectCodes.contains(status) else {
                throw SourceError("V2 redirects are forbidden", kind: .http)
            }
            guard redirects < 5 else {
                throw SourceError("V2 HTTP too many redirects", kind: .http)
            }
            guard let rawLocation = location?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !rawLocation.isEmpty else {
                throw SourceError("V2 HTTP redirect location is missing", kind: .http)
            }
            guard let next = URL(string: rawLocation, relativeTo: current.url)?.absoluteURL,
                  let scheme = next.scheme?.lowercased(), scheme == "https",
                  next.host?.lowercased() == current.url.host?.lowercased(),
                  (next.port ?? 443) == (current.url.port ?? 443),
                  next.user == nil, next.password == nil, next.fragment == nil else {
                throw SourceError("V2 HTTP cross-origin redirects are forbidden", kind: .http)
            }
            let switchToGet = status == 303 || ((status == 301 || status == 302) && current.method == "POST")
            var nextHeaders = current.headers
            if switchToGet {
                nextHeaders.removeValue(forKey: "content-type")
                nextHeaders.removeValue(forKey: "content-encoding")
            }
            current = V2HTTPRequest(
                method: switchToGet ? "GET" : current.method,
                url: next,
                headers: nextHeaders,
                body: switchToGet ? nil : current.body,
                ech: current.ech,
                echFallback: current.echFallback,
                followRedirects: current.followRedirects
            )
            redirects += 1
        }
    }

    private func responseHeaders(_ response: HTTPURLResponse) -> [String: String] {
        var out: [String: String] = [:]
        for (rawKey, rawValue) in response.allHeaderFields {
            guard let name = rawKey as? String else { continue }
            let key = name.lowercased()
            let value = "\(rawValue)"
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

    // A host whose ECH path failed but whose direct HTTPS path works is
    // remembered briefly so every page step does not pay the same ECH
    // timeout again. The ECH path is retried after the TTL.
    private static let routeLock = NSLock()
    private static var directUntil: [String: Date] = [:]
    private static let directRouteTTL: TimeInterval = 600

    private static func routeKey(_ host: String?) -> String {
        (host ?? "").trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
    }

    private static func prefersDirect(_ host: String) -> Bool {
        let key = routeKey(host)
        guard !key.isEmpty else { return false }
        routeLock.lock()
        defer { routeLock.unlock() }
        guard let until = directUntil[key] else { return false }
        if until > Date() { return true }
        directUntil.removeValue(forKey: key)
        return false
    }

    private static func markDirect(_ host: String) {
        let key = routeKey(host)
        guard !key.isEmpty else { return }
        routeLock.lock()
        directUntil[key] = Date().addingTimeInterval(directRouteTTL)
        if directUntil.count > 64 {
            directUntil = directUntil.filter { $0.value > Date() }
        }
        routeLock.unlock()
    }

    private static func markEch(_ host: String) {
        let key = routeKey(host)
        guard !key.isEmpty else { return }
        routeLock.lock()
        directUntil.removeValue(forKey: key)
        routeLock.unlock()
    }

    private func executeOnce(_ request: V2HTTPRequest, timeout: TimeInterval,
                             maxResponseBytes: Int) async throws -> (Int, String, String?, [String: String], String?) {
        if request.ech {
            let host = request.url.host ?? ""
            if Self.prefersDirect(host) {
                if let direct = try? await executeDirect(request, timeout: timeout, maxResponseBytes: maxResponseBytes) {
                    return direct
                }
                Self.markEch(host)
            }
            do {
                let result = try await V2EchClient.shared.execute(
                    request, timeout: timeout, maxResponseBytes: maxResponseBytes
                )
                Self.markEch(host)
                return result
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                let echError = error
                if let source = error as? SourceError,
                   source.code == 428 || source.message.contains("安全验证") {
                    throw echError
                }
                if request.echFallback {
                    do {
                        let direct = try await executeDirect(
                            request, timeout: max(0.1, timeout), maxResponseBytes: maxResponseBytes
                        )
                        Self.markDirect(host)
                        return direct
                    } catch is CancellationError {
                        throw CancellationError()
                    } catch {
                        // Keep the ECH error as the primary failure.
                    }
                }
                throw echError
            }
        }
        return try await executeDirect(request, timeout: timeout, maxResponseBytes: maxResponseBytes)
    }

    private func executeDirect(_ request: V2HTTPRequest, timeout: TimeInterval,
                               maxResponseBytes: Int) async throws -> (Int, String, String?, [String: String], String?) {
        var outgoing = URLRequest(url: request.url, timeoutInterval: max(0.1, timeout))
        outgoing.httpMethod = request.method
        outgoing.httpShouldHandleCookies = false
        for (key, value) in request.headers {
            let lower = key.lowercased()
            if ["host", "connection", "content-length", "accept-encoding"].contains(lower) { continue }
            outgoing.setValue(value, forHTTPHeaderField: key)
        }
        outgoing.httpBody = request.body
        let task = session.dataTask(with: outgoing)
        let (data, http): (Data, HTTPURLResponse) = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                delegate.lock.lock()
                if Task.isCancelled {
                    delegate.lock.unlock()
                    task.cancel()
                    continuation.resume(throwing: CancellationError())
                    return
                }
                delegate.transfers[task.taskIdentifier] = Transfer(continuation, limit: maxResponseBytes)
                delegate.lock.unlock()
                task.resume()
            }
        } onCancel: {
            task.cancel()
        }
        let status = http.statusCode
        guard status >= 100 && status <= 599 else {
            throw SourceError("Invalid V2 HTTP status", kind: .parse)
        }
        let headers = responseHeaders(http)
        if (300...399).contains(status) {
            let location = Self.header("Location", in: http)
            let text = String(data: data, encoding: .utf8) ?? ""
            return (status, text, location, headers, nil)
        }
        let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
        if contentType.contains("application/octet-stream") {
            return (status, "", nil, headers, data.base64EncodedString())
        }
        if let text = String(data: data, encoding: .utf8) {
            return (status, text, nil, headers, nil)
        }
        return (status, "", nil, headers, data.base64EncodedString())
    }

    private static func header(_ name: String, in response: HTTPURLResponse) -> String? {
        for (key, value) in response.allHeaderFields {
            if let key = key as? String, key.caseInsensitiveCompare(name) == .orderedSame {
                return "\(value)"
            }
        }
        return nil
    }
}

// MARK: - JavaScriptCore engine

/// A compiled V2 ES5 script kept in one persistent JavaScriptCore context.
/// All evaluations are serialized; no host objects or network bridges are
/// exposed to JS. A timed-out evaluation quarantines this source's engine until
/// the source is reopened (JavaScriptCore has no public interrupt API).
final class V2ScriptEngine: @unchecked Sendable {
    static let maxScriptBytes = 2 * 1024 * 1024
    static let maxResultCharacters = 16 * 1024 * 1024
    static let maxInputBytes = 4 * 1024 * 1024
    // Parallel related-works batches can legitimately return several large
    // catalogue responses at once; JSON wrapping adds escaping overhead too.
    static let maxParallelInputBytes = 32 * 1024 * 1024

    private let queue: DispatchQueue
    private let watchdog: DispatchQueue
    private let lock = NSLock()
    private var context: JSContext?
    private var entry: JSValue?
    private var quarantined = false
    private var closed = false
    private var outstanding = 0

    init(script: String, label: String) throws {
        guard !script.isEmpty, script.utf8.count <= Self.maxScriptBytes else {
            throw SourceError("V2 script is empty or exceeds the byte budget", kind: .js)
        }
        let serial = DispatchQueue(label: "fp.v2.\(label).\(UUID().uuidString)", qos: .userInitiated)
        self.queue = serial
        self.watchdog = DispatchQueue(label: "fp.v2.watch.\(label)", qos: .userInitiated)
        final class InitState: @unchecked Sendable {
            var ctx: JSContext?
            var entry: JSValue?
            var failure: Error?
        }
        let state = InitState()
        let ready = DispatchSemaphore(value: 0)
        serial.async {
            defer { ready.signal() }
            do {
                guard let vm = JSVirtualMachine(), let created = JSContext(virtualMachine: vm) else {
                    throw SourceError("Unable to create V2 JS runtime", kind: .js)
                }
                created.exception = nil
                _ = created.evaluateScript(script + "\n;void 0;", withSourceURL: URL(string: "fp://source/v2.js"))
                if let exception = created.exception {
                    let message = fpClamped(exception.toString() ?? "script", 256)
                    created.exception = nil
                    throw SourceError("V2 JS load failed: \(message)", kind: .js)
                }
                let factory = """
                (function () {
                  'use strict';
                  if (typeof __FP_SOURCE_V2 !== 'object' || !__FP_SOURCE_V2) throw Error('source');
                  var s = __FP_SOURCE_V2;
                  if (typeof s.start !== 'function' || typeof s.resume !== 'function') throw Error('entry points');
                  return function (action, operation, payload, status, body, parallelPayload, headersPayload, bodyBase64Payload) {
                    var result;
                    if (action === 'manifest') {
                      result = s.manifest;
                    } else if (action === 'start') {
                      result = s.start(operation, JSON.parse(payload));
                    } else if (action === 'resume') {
                      var hdr = {};
                      try { hdr = JSON.parse(headersPayload || '{}'); } catch (_) {}
                      var resp = { status: status, body: body, headers: hdr };
                      if (bodyBase64Payload) resp.body_base64 = bodyBase64Payload;
                      result = s.resume(JSON.parse(payload), resp);
                    } else if (action === 'resumeParallel') {
                      result = s.resume(JSON.parse(payload), { responses: JSON.parse(parallelPayload) });
                    } else {
                      throw Error('action');
                    }
                    var wire = JSON.stringify(result);
                    if (typeof wire !== 'string' || wire.length > \(V2ScriptEngine.maxResultCharacters)) throw Error('output');
                    return wire;
                  };
                })()
                """
                guard let fn = created.evaluateScript(factory), created.exception == nil, fn.isObject else {
                    throw SourceError("Unable to initialize V2 JS entry", kind: .js)
                }
                state.ctx = created
                state.entry = fn
            } catch {
                state.failure = error
            }
        }
        // Top-level script evaluation can loop forever; bound it like normal
        // evaluations instead of hanging load()/repository startup indefinitely.
        if ready.wait(timeout: .now() + .seconds(8)) == .timedOut {
            throw SourceError("V2 JavaScript load timed out", kind: .timeout)
        }
        if let failure = state.failure { throw failure }
        guard let ctx = state.ctx, let entry = state.entry else {
            throw SourceError("Unable to initialize V2 JS runtime", kind: .js)
        }
        self.context = ctx
        self.entry = entry
    }

    var isBroken: Bool {
        lock.lock()
        defer { lock.unlock() }
        return quarantined || closed
    }

    func close() {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        closed = true
        lock.unlock()
        // JSContext/JSValue must be released on the serial queue that owns
        // them; clearing them on the caller thread can race with evaluation.
        queue.async { [self] in
            lock.lock()
            context = nil
            entry = nil
            lock.unlock()
        }
    }

    func manifest(deadline: DispatchTime) async throws -> JSONObject {
        try await evaluate(action: "manifest", operation: "", payload: "", status: 0,
                           body: "", parallelJSON: "", deadline: deadline)
    }

    func start(_ operation: String, args: JSONObject, deadline: DispatchTime) async throws -> JSONObject {
        guard let payload = jsonStringify(args), payload.utf8.count <= Self.maxInputBytes else {
            throw SourceError("V2 arguments exceed the input limit", kind: .parse)
        }
        return try await evaluate(action: "start", operation: operation, payload: payload,
                                  status: 0, body: "", parallelJSON: "", deadline: deadline)
    }

    func resume(_ state: JSONObject, response: V2HTTPResponse, deadline: DispatchTime) async throws -> JSONObject {
        guard let payload = jsonStringify(state), payload.utf8.count <= Self.maxInputBytes else {
            throw SourceError("V2 state exceeds the input limit", kind: .parse)
        }
        return try await evaluate(action: "resume", operation: "", payload: payload,
                                  status: response.status, body: response.body, parallelJSON: "",
                                  headersJSON: jsonStringify(response.headers) ?? "{}",
                                  bodyBase64: response.bodyBase64 ?? "", deadline: deadline)
    }

    func resumeParallel(_ state: JSONObject, responses: [V2HTTPResponse], deadline: DispatchTime) async throws -> JSONObject {
        guard let payload = jsonStringify(state), payload.utf8.count <= Self.maxInputBytes else {
            throw SourceError("V2 state exceeds the input limit", kind: .parse)
        }
        guard let parallelData = jsonStringify(responses.map { response -> JSONObject in
                  var row: JSONObject = ["status": response.status, "body": response.body, "headers": response.headers]
                  if let encoded = response.bodyBase64 { row["body_base64"] = encoded }
                  return row
              }),
              parallelData.utf8.count <= Self.maxParallelInputBytes else {
            throw SourceError("V2 parallel response exceeds the input limit", kind: .parse)
        }
        return try await evaluate(action: "resumeParallel", operation: "", payload: payload,
                                  status: 0, body: "", parallelJSON: parallelData, deadline: deadline)
    }

    private func evaluate(action: String, operation: String, payload: String, status: Int,
                          body: String, parallelJSON: String, headersJSON: String = "{}",
                          bodyBase64: String = "", deadline: DispatchTime) async throws -> JSONObject {
        try Task.checkCancellation()
        let localDeadline = min(deadline, DispatchTime.now() + .seconds(60))
        guard DispatchTime.now() < localDeadline else {
            throw SourceError("V2 JavaScript execution timed out", kind: .timeout)
        }
        try reserve()
        let result: String = try await withCheckedThrowingContinuation { continuation in
            let job = Job(continuation, deadline: localDeadline, quarantine: { self.quarantine() })
            let timer = DispatchWorkItem { job.finish(.failure(Self.timeout), timeout: true) }
            watchdog.asyncAfter(deadline: localDeadline, execute: timer)
            queue.async {
                defer {
                    timer.cancel()
                    self.release()
                }
                guard job.begin() else {
                    job.finish(.failure(Self.timeout), timeout: true)
                    return
                }
                if self.isBroken {
                    job.finish(.failure(SourceError("V2 JS runtime is stopped", kind: .js)))
                    return
                }
                let outcome = Result { () -> String in
                    guard let ctx = self.context, let entry = self.entry else {
                        throw SourceError("V2 JS runtime is closed", kind: .js)
                    }
                    ctx.exception = nil
                    let args: [Any] = [action, operation, payload, status, body, parallelJSON, headersJSON, bodyBase64]
                    guard let value = entry.call(withArguments: args), ctx.exception == nil,
                          value.isString, let wire = value.toString() else {
                        let detail = ctx.exception?.toString() ?? "failed"
                        ctx.exception = nil
                        throw SourceError("V2 JavaScript execution failed: \(fpClamped(detail, 256))", kind: .js)
                    }
                    guard wire.utf8.count <= 48 * 1024 * 1024 else {
                        throw SourceError("V2 step exceeds the output limit", kind: .parse)
                    }
                    return wire
                }
                job.finish(outcome)
            }
        }
        try Task.checkCancellation()
        guard let object = parseJSONObject(result) else {
            throw SourceError("Expected a V2 JSON object", kind: .parse)
        }
        return object
    }

    private func reserve() throws {
        lock.lock()
        defer { lock.unlock() }
        guard !closed else { throw SourceError("V2 JS runtime is closed", kind: .js) }
        guard !quarantined else { throw SourceError("V2 JS runtime is stopped", kind: .js) }
        guard outstanding < 8 else { throw SourceError("V2 JS runtime is busy", kind: .js) }
        outstanding += 1
    }

    private func release() {
        lock.lock()
        outstanding -= 1
        lock.unlock()
    }

    private func quarantine() {
        lock.lock()
        quarantined = true
        lock.unlock()
    }

    private static var timeout: SourceError { SourceError("V2 JavaScript execution timed out", kind: .timeout) }

    private final class Job: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<String, Error>?
        private var running = false
        private let deadline: DispatchTime
        private let quarantine: () -> Void

        init(_ continuation: CheckedContinuation<String, Error>, deadline: DispatchTime,
             quarantine: @escaping () -> Void) {
            self.continuation = continuation
            self.deadline = deadline
            self.quarantine = quarantine
        }

        func begin() -> Bool {
            lock.lock()
            defer { lock.unlock() }
            guard continuation != nil, DispatchTime.now() < deadline else { return false }
            running = true
            return true
        }

        func finish(_ result: Result<String, Error>, timeout: Bool = false) {
            lock.lock()
            guard let continuation else { lock.unlock(); return }
            self.continuation = nil
            let expired = timeout || DispatchTime.now() >= deadline
            if expired && running { quarantine() }
            lock.unlock()
            continuation.resume(with: expired ? .failure(V2ScriptEngine.timeout) : result)
        }
    }
}
