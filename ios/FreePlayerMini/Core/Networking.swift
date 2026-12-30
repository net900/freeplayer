import Foundation

/// One HTTP stack for SourceProtocol and local JS sources. Cookies are kept per
/// source (never shared), redirects are capped, and responses are size bounded.
final class HTTPClient {
    static let maxBodyBytes = 8 * 1024 * 1024

    private let session: URLSession
    private let blockedSession: URLSession
    private let redirects: RedirectLimiter

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 30
        configuration.timeoutIntervalForResource = 60
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.httpAdditionalHeaders = ["Accept-Encoding": "identity"]
        configuration.waitsForConnectivity = false
        let limiter = RedirectLimiter()
        redirects = limiter
        session = URLSession(configuration: configuration, delegate: limiter, delegateQueue: nil)
        blockedSession = URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
    }

    func send(
        _ request: URLRequest,
        timeout: TimeInterval,
        cookieStore: CookieStore?,
        retries: Int = 0,
        blockRedirects: Bool = false
    ) async throws -> (Data, HTTPURLResponse) {
        var attempt = 0
        var verified = false
        var verifiedUserAgent: String?
        var dohTried = false
        while true {
            var prepared = request
            let canUsePublicDoh = !dohTried && !blockRedirects && PublicDohHTTP.canFallback(prepared)
            let methodName = (prepared.httpMethod ?? "GET").uppercased()
            let directBudget: TimeInterval = methodName == "POST" ? 15 : 8
            prepared.timeoutInterval = canUsePublicDoh ? min(timeout, directBudget) : timeout
            if let verifiedUserAgent {
                prepared.setValue(verifiedUserAgent, forHTTPHeaderField: "User-Agent")
            }
            if let cookieStore, let url = prepared.url {
                let cookie = cookieStore.header(for: url)
                if !cookie.isEmpty {
                    prepared.setValue(cookie, forHTTPHeaderField: "Cookie")
                }
            }
            let result: (Data, HTTPURLResponse)
            do {
                result = try await directSend(prepared, blockRedirects: blockRedirects)
            } catch let error as URLError {
                if error.code == .cancelled || Task.isCancelled {
                    throw SourceError("请求已取消", kind: .cancelled)
                }
                let dohCodes: Set<URLError.Code> = [
                    .timedOut, .cannotConnectToHost, .networkConnectionLost,
                    .dnsLookupFailed, .cannotFindHost, .secureConnectionFailed,
                    .resourceUnavailable,
                ]
                let method = (prepared.httpMethod ?? "GET").uppercased()
                let safePostCodes: Set<URLError.Code> = [
                    .cannotConnectToHost, .dnsLookupFailed, .cannotFindHost,
                    .secureConnectionFailed,
                ]
                let fallbackCodes = method == "POST" ? safePostCodes : dohCodes
                if canUsePublicDoh, fallbackCodes.contains(error.code) {
                    // Wi-Fi resolvers can poison or geo-steer a source host to
                    // an unreachable edge while cellular works. Retry once
                    // through pinned DoH + TLS with real SNI/certificate checks.
                    dohTried = true
                    do {
                        result = try await PublicDohHTTP.shared.send(
                            prepared, timeout: timeout, cookieStore: cookieStore
                        )
                    } catch is CancellationError {
                        throw SourceError("请求已取消", kind: .cancelled)
                    } catch let fallback as SourceError {
                        throw fallback
                    } catch {
                        throw SourceError(error.localizedDescription.isEmpty ? "网络错误" : error.localizedDescription,
                                          kind: .network)
                    }
                } else {
                    let retryable = [.timedOut, .cannotConnectToHost, .networkConnectionLost,
                                     .notConnectedToInternet, .dnsLookupFailed, .cannotFindHost,
                                     .secureConnectionFailed, .resourceUnavailable]
                        .contains(error.code)
                    if retryable && attempt < retries {
                        attempt += 1
                        let backoff = attempt == 1 ? 200 : 450
                        do { try await Task.sleep(nanoseconds: UInt64(backoff) * 1_000_000) }
                        catch { throw SourceError("请求已取消", kind: .cancelled) }
                        continue
                    }
                    if error.code == .timedOut {
                        throw SourceError("请求超时", kind: .timeout)
                    }
                    throw SourceError(error.localizedDescription.isEmpty ? "网络错误" : error.localizedDescription,
                                      kind: .network)
                }
            } catch let error as SourceError {
                throw error
            } catch is CancellationError {
                throw SourceError("请求已取消", kind: .cancelled)
            } catch {
                throw SourceError(error.localizedDescription, kind: .network)
            }
            var (data, http) = result
            // A poisoned Wi-Fi DNS answer can also connect to a wrong edge
            // that replies 403/502 instead of failing at TCP/TLS level. Retry
            // idempotent GET/HEAD requests once through pinned DoH + TLS.
            if canUsePublicDoh, !dohTried, methodName == "GET" || methodName == "HEAD",
               [403, 408, 429, 500, 502, 503, 504].contains(http.statusCode) {
                dohTried = true
                do {
                    let fallback = try await PublicDohHTTP.shared.send(
                        prepared, timeout: timeout, cookieStore: cookieStore
                    )
                    if (200...299).contains(fallback.1.statusCode) {
                        data = fallback.0
                        http = fallback.1
                    }
                } catch is CancellationError {
                    throw SourceError("请求已取消", kind: .cancelled)
                } catch {
                    // Keep the original response when the fallback also fails.
                }
            }
            if let url = http.url ?? prepared.url { cookieStore?.absorb(http, url: url) }
            if let cookieStore, !verified, let url = prepared.url,
               CloudflareChallenge.matches(http, data: data) {
                // One manual verification per send: drop the rejected ticket,
                // let the WebView mint a fresh one, then retry once.
                verified = true
                cookieStore.dropClearance()
                let userAgent = prepared.value(forHTTPHeaderField: "User-Agent")
                    ?? CloudflareChallenge.fallbackUserAgent
                let cookies = await CloudflareVerify.shared.verify(url: url, userAgent: userAgent)
                guard let cookies, !cookies.isEmpty else {
                    throw SourceError("需要人工安全验证，请完成验证后重试", kind: .network)
                }
                cookieStore.absorb(cookies, for: url)
                verifiedUserAgent = userAgent
                continue
            }
            return (data, http)
        }
    }

    private func directSend(_ prepared: URLRequest,
                            blockRedirects: Bool) async throws -> (Data, HTTPURLResponse) {
        if blockRedirects {
            // Browser-login requests are rare and short; keep the simple async
            // seekable stream for the strict no-redirect path.
            let (bytes, response) = try await blockedSession.bytes(for: prepared)
            guard let http = response as? HTTPURLResponse else {
                throw SourceError("服务器响应无效", kind: .parse)
            }
            if http.expectedContentLength > Int64(Self.maxBodyBytes) {
                throw SourceError("响应过大", kind: .parse)
            }
            var data = Data()
            if http.expectedContentLength > 0 {
                data.reserveCapacity(min(Self.maxBodyBytes, Int(clamping: http.expectedContentLength)))
            }
            for try await byte in bytes {
                guard data.count < Self.maxBodyBytes else {
                    throw SourceError("响应过大", kind: .parse)
                }
                data.append(byte)
            }
            return (data, http)
        }
        // Chunked delegate collection instead of iterating AsyncBytes one byte
        // at a time (multi-MB feed responses paid a suspension per byte).
        // Limits are enforced before and while receiving.
        let task = session.dataTask(with: prepared)
        return try await redirects.fetch(task, limit: Self.maxBodyBytes)
    }
}

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        Self.handle(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        Self.handle(challenge, completionHandler)
    }

    private static func handle(_ challenge: URLAuthenticationChallenge,
                               _ completion: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let method = challenge.protectionSpace.authenticationMethod
        completion(method == NSURLAuthenticationMethodServerTrust ? .performDefaultHandling
                                                                  : .cancelAuthenticationChallenge, nil)
    }
}

/// Redirect targets must stay on HTTP(S), never downgrade HTTPS and never move
/// from a public origin to a loopback/private host.
enum RedirectPolicy {
    static func allowed(from old: URL?, to new: URL) -> Bool {
        guard let scheme = new.scheme?.lowercased(), scheme == "http" || scheme == "https",
              new.user == nil, new.password == nil, let newHost = new.host, !newHost.isEmpty,
              let old, let oldScheme = old.scheme?.lowercased(),
              oldScheme == "http" || oldScheme == "https",
              let oldHost = old.host, !oldHost.isEmpty else { return false }
        if oldScheme == "https" && scheme != "https" { return false }
        if HostPolicy.isPrivate(newHost) && !HostPolicy.isPrivate(oldHost) { return false }
        return true
    }
}

/// Follows at most three redirects, drops credentials on a cross-host hop and
/// collects bounded response bodies in chunks.
final class RedirectLimiter: NSObject, URLSessionDataDelegate {
    private static let safeCrossOriginHeaders: Set<String> = [
        "accept", "accept-encoding", "accept-language", "content-type",
        "user-agent", "range", "x-source-protocol",
    ]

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

    private let lock = NSLock()
    private var counts: [Int: Int] = [:]
    private var transfers: [Int: Transfer] = [:]

    private static func origin(of url: URL?) -> String {
        guard let url, let host = url.host?.lowercased(), !host.isEmpty else { return "" }
        let scheme = url.scheme?.lowercased() ?? ""
        let port = url.port ?? (scheme == "https" ? 443 : 80)
        return "\(scheme)://\(host):\(port)"
    }

    func fetch(_ task: URLSessionDataTask, limit: Int) async throws -> (Data, HTTPURLResponse) {
        let id = task.taskIdentifier
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                lock.lock()
                if Task.isCancelled {
                    lock.unlock()
                    task.cancel()
                    continuation.resume(throwing: CancellationError())
                    return
                }
                transfers[id] = Transfer(continuation, limit: limit)
                lock.unlock()
                task.resume()
            }
        } onCancel: {
            task.cancel()
        }
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        lock.lock()
        let count = (counts[task.taskIdentifier] ?? 0) + 1
        counts[task.taskIdentifier] = count
        lock.unlock()
        guard count <= 3, let destination = request.url,
              RedirectPolicy.allowed(from: task.originalRequest?.url, to: destination) else {
            completionHandler(nil)
            return
        }
        var next = request
        let oldOrigin = Self.origin(of: task.originalRequest?.url)
        let newOrigin = Self.origin(of: destination)
        if oldOrigin != newOrigin {
            // Drop every non-allowlisted header (arbitrary credential headers from
            // manifests or JS sources, cookies, client ID) when the origin changes.
            var filtered: [String: String] = [:]
            for (name, value) in next.allHTTPHeaderFields ?? [:] where Self.safeCrossOriginHeaders.contains(name.lowercased()) {
                filtered[name] = value
            }
            next.allHTTPHeaderFields = filtered
        }
        completionHandler(next)
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        Self.handle(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        Self.handle(challenge, completionHandler)
    }

    private static func handle(_ challenge: URLAuthenticationChallenge,
                               _ completion: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let method = challenge.protectionSpace.authenticationMethod
        completion(method == NSURLAuthenticationMethodServerTrust ? .performDefaultHandling
                                                                  : .cancelAuthenticationChallenge, nil)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let http = response as? HTTPURLResponse else {
            lock.lock()
            transfers[dataTask.taskIdentifier]?.failure = SourceError("服务器响应无效", kind: .parse)
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        lock.lock()
        if let transfer = transfers[dataTask.taskIdentifier] {
            guard http.expectedContentLength <= Int64(transfer.limit) else {
                transfer.failure = SourceError("响应过大", kind: .parse)
                lock.unlock()
                completionHandler(.cancel)
                return
            }
            transfer.response = http
            if http.expectedContentLength > 0 {
                transfer.data.reserveCapacity(min(transfer.limit, Int(clamping: http.expectedContentLength)))
            }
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
            transfer.failure = SourceError("响应过大", kind: .parse)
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
        counts.removeValue(forKey: task.taskIdentifier)
        lock.unlock()
        guard let transfer else { return }
        if let failure = transfer.failure {
            transfer.continuation.resume(throwing: failure)
        } else if let error {
            transfer.continuation.resume(throwing: error)
        } else if let response = transfer.response {
            transfer.continuation.resume(returning: (transfer.data, response))
        } else {
            transfer.continuation.resume(throwing: SourceError("服务器响应无效", kind: .parse))
        }
    }
}

/// Minimal per-source cookie jar. HTTPCookieStorage is shared process-wide and
/// would leak cookies across sources, so the jar is explicit and host scoped.
final class CookieStore {
    private static let maxHosts = 64
    private static let maxHeaderBytes = 8 * 1024
    private let lock = NSLock()
    private var cookies: [String: [HTTPCookie]] = [:]

    func header(for url: URL) -> String {
        lock.lock()
        defer { lock.unlock() }
        let host = url.host?.lowercased() ?? ""
        let scheme = url.scheme?.lowercased() ?? ""
        let path = url.path.isEmpty ? "/" : url.path
        let now = Date()
        var matched: [HTTPCookie] = []
        for (domain, list) in cookies {
            guard host == domain || host.hasSuffix("." + domain) else { continue }
            for cookie in list where cookie.expiresDate == nil || cookie.expiresDate! > now {
                if cookie.isSecure && scheme != "https" { continue }
                let cookieHost = cookie.domain.lowercased()
                    .trimmingCharacters(in: CharacterSet(charactersIn: "."))
                let domainCookie = cookie.domain.hasPrefix(".")
                guard domainCookie ? (host == cookieHost || host.hasSuffix("." + cookieHost))
                                  : host == cookieHost else { continue }
                guard Self.pathMatches(path, cookie.path) else { continue }
                matched.append(cookie)
            }
        }
        var out = ""
        for cookie in matched {
            let pair = "\(cookie.name)=\(cookie.value)"
            let next = out.isEmpty ? pair : out + "; " + pair
            guard next.utf8.count <= Self.maxHeaderBytes else { break }
            out = next
        }
        return out
    }

    func absorb(_ response: HTTPURLResponse, url: URL) {
        var rawValues: [String] = []
        for (key, value) in response.allHeaderFields {
            guard let key = key as? String, key.lowercased() == "set-cookie" else { continue }
            if let list = value as? [String] {
                rawValues.append(contentsOf: list)
            } else {
                rawValues.append("\(value)")
            }
        }
        guard !rawValues.isEmpty else { return }
        var parsed: [HTTPCookie] = []
        for raw in rawValues {
            for single in Self.splitSetCookie(raw) {
                parsed.append(contentsOf: HTTPCookie.cookies(
                    withResponseHeaderFields: ["Set-Cookie": single], for: url
                ))
            }
        }
        absorb(parsed, for: url)
    }

    /// URLSession/allHeaderFields may coalesce multiple Set-Cookie lines with
    /// commas (which also appear inside Expires dates). Split only on a comma
    /// followed by a new `name=` cookie start, or on real newlines.
    private static func splitSetCookie(_ header: String) -> [String] {
        let normalized = header.replacingOccurrences(of: "\r\n", with: "\n")
        var pieces: [String] = []
        for line in normalized.components(separatedBy: "\n") {
            guard !line.trimmingCharacters(in: .whitespaces).isEmpty else { continue }
            var start = line.startIndex
            var index = line.startIndex
            while index < line.endIndex {
                if line[index] == "," {
                    var token = line.index(after: index)
                    while token < line.endIndex, line[token] == " " || line[token] == "\t" {
                        token = line.index(after: token)
                    }
                    var eq = token
                    while eq < line.endIndex {
                        let c = line[eq]
                        if c == "=" || c == ";" || c == "," || c == " " || c == "\t" { break }
                        eq = line.index(after: eq)
                    }
                    if eq < line.endIndex, line[eq] == "=", eq > token {
                        let candidate = String(line[start..<index])
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                        if !candidate.isEmpty { pieces.append(candidate) }
                        start = token
                        index = token
                        continue
                    }
                }
                index = line.index(after: index)
            }
            let last = String(line[start...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if !last.isEmpty { pieces.append(last) }
        }
        return pieces
    }

    func absorb(_ parsed: [HTTPCookie], for url: URL) {
        guard !parsed.isEmpty else { return }
        lock.lock()
        defer { lock.unlock() }
        let host = url.host?.lowercased() ?? ""
        guard !host.isEmpty else { return }
        for cookie in parsed {
            guard let name = Self.safeToken(cookie.name, maxBytes: 128),
                  let value = Self.safeValue(cookie.value, maxBytes: 4096) else { continue }
            // Index domain cookies under their effective domain so sibling
            // subdomains (api.example.com -> cdn.example.com) receive them.
            let cookieHost = cookie.domain.lowercased()
                .trimmingCharacters(in: CharacterSet(charactersIn: "."))
            let bucket = cookieHost.isEmpty ? host : cookieHost
            if cookies[bucket] == nil, cookies.count >= Self.maxHosts { continue }
            var list = cookies[bucket] ?? []
            list.removeAll { $0.name == name && $0.path == cookie.path && $0.domain == cookie.domain }
            list.append(cookie)
            if list.count > 200 { list.removeFirst(list.count - 200) }
            cookies[bucket] = list
        }
    }

    /// Drops rejected Cloudflare clearance tickets before a fresh one is minted.
    func dropClearance() {
        lock.lock()
        defer { lock.unlock() }
        for host in Array(cookies.keys) {
            guard let list = cookies[host] else { continue }
            let kept = list.filter { $0.name != "cf_clearance" }
            if kept.isEmpty {
                cookies.removeValue(forKey: host)
            } else if kept.count != list.count {
                cookies[host] = kept
            }
        }
    }

    func clear() {
        lock.lock()
        cookies.removeAll()
        lock.unlock()
    }

    private static func pathMatches(_ path: String, _ cookiePath: String) -> Bool {
        let request = path.isEmpty ? "/" : path
        let scope = cookiePath.isEmpty ? "/" : cookiePath
        if request == scope { return true }
        guard request.hasPrefix(scope) else { return false }
        return scope.hasSuffix("/") || request.dropFirst(scope.count).hasPrefix("/")
    }

    private static func safeToken(_ value: String, maxBytes: Int) -> String? {
        guard !value.isEmpty, value.utf8.count <= maxBytes,
              !value.contains(where: { $0.isNewline || $0 == ";" || $0 == " " }) else { return nil }
        return value
    }

    private static func safeValue(_ value: String, maxBytes: Int) -> String? {
        guard value.utf8.count <= maxBytes,
              value.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value != 0x7f && $0.value != 0x3b }) else {
            return nil
        }
        return value
    }
}

/// Bounded, cookie-free image/QR fetch with an optional shared URLCache.
/// URLSession.data(from:) buffers the entire body before any size check, so a
/// hostile image server could exhaust memory; chunks are limited as they arrive.
final class BoundedHTTPFetcher: NSObject, URLSessionDataDelegate {
    static let shared = BoundedHTTPFetcher(cached: true)
    static let ephemeral = BoundedHTTPFetcher(cached: false)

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

    private let lock = NSLock()
    private let cachePolicy: URLRequest.CachePolicy
    private var session: URLSession!
    private var transfers: [Int: Transfer] = [:]
    private var redirects: [Int: Int] = [:]

    private init(cached: Bool) {
        cachePolicy = cached ? .returnCacheDataElseLoad : .reloadIgnoringLocalCacheData
        super.init()
        let configuration = cached ? URLSessionConfiguration.default : URLSessionConfiguration.ephemeral
        if cached {
            configuration.urlCache = URLCache.shared
            configuration.requestCachePolicy = .returnCacheDataElseLoad
        } else {
            configuration.urlCache = nil
            configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        }
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 60
        configuration.httpMaximumConnectionsPerHost = 6
        configuration.waitsForConnectivity = false
        session = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
    }

    func fetch(_ url: URL, limit: Int, timeout: TimeInterval = 20,
               headers: [String: String] = [:]) async throws -> (Data, HTTPURLResponse) {
        guard limit > 0, let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https", let host = url.host, !host.isEmpty,
              !HostPolicy.isPrivate(host),
              url.user == nil, url.password == nil else {
            throw SourceError("图片地址无效", kind: .parse)
        }
        var request = URLRequest(url: url, cachePolicy: cachePolicy, timeoutInterval: timeout)
        request.httpShouldHandleCookies = false
        for (key, value) in headers where HeaderPolicy.isValidName(key) && HeaderPolicy.isValidValue(value) {
            request.setValue(value, forHTTPHeaderField: key)
        }
        let task = session.dataTask(with: request)
        do {
            // Keep the cancellation handler as its own statement. Assigning its
            // result inline makes this Swift compiler fail to type-check the call.
            var fetched: (Data, HTTPURLResponse) = try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<(Data, HTTPURLResponse), Error>) in
                    lock.lock()
                    if Task.isCancelled {
                        lock.unlock()
                        task.cancel()
                        continuation.resume(throwing: CancellationError())
                        return
                    }
                    transfers[task.taskIdentifier] = Transfer(continuation, limit: limit)
                    lock.unlock()
                    task.resume()
                }
            } onCancel: {
                task.cancel()
            }
            if [403, 502, 503, 504].contains(fetched.1.statusCode),
               PublicDohHTTP.canFallback(request) {
                do {
                    let fallback = try await PublicDohHTTP.shared.send(
                        request, timeout: timeout, cookieStore: nil, maxBytes: limit
                    )
                    if (200...299).contains(fallback.1.statusCode) { fetched = fallback }
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    // Keep the original response when the fallback also fails.
                }
            }
            return fetched
        } catch let error as URLError {
            if Task.isCancelled || error.code == .cancelled { throw CancellationError() }
            let retryable: Set<URLError.Code> = [
                .timedOut, .cannotConnectToHost, .networkConnectionLost,
                .dnsLookupFailed, .cannotFindHost, .secureConnectionFailed,
                .resourceUnavailable,
            ]
            if retryable.contains(error.code), PublicDohHTTP.canFallback(request) {
                // Cover CDNs on the same geo-steered host must still load when
                // the Wi-Fi DNS answer is poisoned; image GETs are idempotent.
                return try await PublicDohHTTP.shared.send(
                    request, timeout: timeout, cookieStore: nil, maxBytes: limit
                )
            }
            throw error
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        guard let destination = request.url, RedirectPolicy.allowed(from: task.originalRequest?.url, to: destination) else {
            completionHandler(nil)
            return
        }
        lock.lock()
        let count = (redirects[task.taskIdentifier] ?? 0) + 1
        redirects[task.taskIdentifier] = count
        lock.unlock()
        completionHandler(count <= 3 ? request : nil)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let http = response as? HTTPURLResponse else {
            lock.lock()
            transfers[dataTask.taskIdentifier]?.failure = SourceError("图片响应无效", kind: .parse)
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        lock.lock()
        if let transfer = transfers[dataTask.taskIdentifier] {
            guard http.expectedContentLength <= Int64(transfer.limit) else {
                transfer.failure = SourceError("图片响应过大", kind: .parse)
                lock.unlock()
                completionHandler(.cancel)
                return
            }
            transfer.response = http
            if http.expectedContentLength > 0 {
                transfer.data.reserveCapacity(min(transfer.limit, Int(clamping: http.expectedContentLength)))
            }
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
            transfer.failure = SourceError("图片响应过大", kind: .parse)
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
        redirects.removeValue(forKey: task.taskIdentifier)
        lock.unlock()
        guard let transfer else { return }
        if let failure = transfer.failure {
            transfer.continuation.resume(throwing: failure)
        } else if let error {
            if (error as? URLError)?.code == .cancelled || error is CancellationError {
                transfer.continuation.resume(throwing: CancellationError())
            } else {
                transfer.continuation.resume(throwing: error)
            }
        } else if let response = transfer.response {
            transfer.continuation.resume(returning: (transfer.data, response))
        } else {
            transfer.continuation.resume(throwing: SourceError("图片响应无效", kind: .parse))
        }
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        Self.handle(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        Self.handle(challenge, completionHandler)
    }

    private static func handle(_ challenge: URLAuthenticationChallenge,
                               _ completion: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let method = challenge.protectionSpace.authenticationMethod
        completion(method == NSURLAuthenticationMethodServerTrust ? .performDefaultHandling
                                                                  : .cancelAuthenticationChallenge, nil)
    }
}

/// SourceProtocol v1. Knows the envelope, route templates and credentials; all
/// source-specific paths come from the manifest.
final class ProtocolClient {
    let baseURL: URL
    let clientId: String
    let http: HTTPClient
    private let routes: [String: String]
    private let imageBase: String
    private let cookieStore = CookieStore()
    // Browser verification uses a separate cookie jar so the gateway session
    // minted during SMS verification is kept and can be promoted after login.
    private let browserCookieStore = CookieStore()
    private let lock = NSLock()
    private var authHeader: String
    private var authPrefix: String
    private var token: String

    init(
        baseUrl: String,
        clientId: String,
        http: HTTPClient,
        routes: [String: String] = [:],
        credentialHeader: String = "",
        credentialPrefix: String = "",
        credentialToken: String = ""
    ) throws {
        let base = try Self.normalizeBase(baseUrl)
        self.baseURL = base
        self.imageBase = Self.baseOrigin(base)
        self.clientId = clientId
        self.http = http
        self.routes = routes
        self.authHeader = credentialHeader
        self.authPrefix = credentialPrefix
        self.token = credentialToken
    }

    var baseUrlString: String { baseURL.absoluteString }

    func setCredential(header: String, prefix: String, value: String) {
        lock.lock()
        authHeader = header
        authPrefix = prefix
        token = value
        lock.unlock()
    }

    /// Local logout must also drop the in-memory token and cookies so later
    /// requests cannot keep authenticating with a cleared session.
    func clearSession() {
        lock.lock()
        authHeader = ""
        authPrefix = ""
        token = ""
        lock.unlock()
        cookieStore.clear()
        browserCookieStore.clear()
    }

    func credentialToken() -> String {
        lock.lock()
        defer { lock.unlock() }
        return token
    }

    /// Cookie based gateway logins still need a credential that survives a
    /// relaunch; the caller stores this string in the Keychain.
    func cookieHeaderForBase() -> String {
        cookieStore.header(for: baseURL)
    }

    func browserCookieHeaderForBase() -> String {
        browserCookieStore.header(for: baseURL)
    }

    func meta() async throws -> JSONObject {
        try await get("meta", "/v1/meta")
    }

    func sources() async throws -> [SourceManifest] {
        let path = (baseURL.path.isEmpty || baseURL.path == "/")
            ? routePath("sources", "/v1/sources", [:])
            : baseURL.absoluteString
        let data = try await execute(path: path, method: "GET", query: [:], timeout: 20, body: nil)
        let rows = objects(from: data.arr("sources"))
        if !rows.isEmpty { return rows.map(SourceManifest.from) }
        let nested = data.obj("data")?.arr("sources")
        return objects(from: nested).map(SourceManifest.from)
    }

    func ui(sourceId: String, pages: [String]) async throws -> JSONObject {
        try await get(
            "ui", "/v1/\(fpEncode(sourceId))/ui", query: [:], timeout: 20,
            extraHeaders: ["X-Client-Pages": pages.joined(separator: ",")]
        )
    }

    func hero(sourceId: String) async throws -> JSONObject {
        let path = routePath("hero", "/v1/\(fpEncode(sourceId))/hero", ["source_id": sourceId, "sid": sourceId])
        return try await get(nil, path)
    }

    func feed(sourceId: String, channel: String, cursor: String, limit: Int, refresh: Bool) async throws -> JSONObject {
        var query: [String: String] = ["limit": String(limit)]
        if !channel.isEmpty { query["channel"] = channel }
        if !cursor.isEmpty { query["cursor"] = cursor }
        if refresh { query["refresh"] = "1" }
        return try await get("feed", "/v1/\(fpEncode(sourceId))/feed", query: query, timeout: 26)
    }

    func search(sourceId: String, q: String, cursor: String, limit: Int, tabType: Int = 0) async throws -> JSONObject {
        var query: [String: String] = ["q": q, "limit": String(limit)]
        if !cursor.isEmpty { query["cursor"] = cursor }
        if tabType > 0 { query["tab_type"] = String(tabType) }
        return try await get("search", "/v1/\(fpEncode(sourceId))/search", query: query)
    }

    func suggest(sourceId: String, q: String, limit: Int = 10) async throws -> JSONObject {
        try await get("suggest", "/v1/\(fpEncode(sourceId))/suggest", query: ["q": q, "limit": String(limit)])
    }

    func detail(sourceId: String, itemId: String) async throws -> JSONObject {
        try await get("detail", "/v1/\(fpEncode(sourceId))/detail/\(fpEncode(itemId))")
    }

    func episodes(sourceId: String, itemId: String, cursor: String = "") async throws -> JSONObject {
        try await get(
            "episodes", "/v1/\(fpEncode(sourceId))/episodes/\(fpEncode(itemId))",
            query: cursor.isEmpty ? [:] : ["cursor": cursor]
        )
    }

    func play(sourceId: String, request: JSONObject) async throws -> JSONObject {
        try await post("play", "/v1/\(fpEncode(sourceId))/play", body: request)
    }

    func rank(sourceId: String, type: String, sub: String, panel: String, time: String,
              filter: String, cursor: String, limit: Int) async throws -> JSONObject {
        var query: [String: String] = ["limit": String(limit)]
        if !type.isEmpty { query["type"] = type }
        if !sub.isEmpty { query["sub"] = sub }
        if !panel.isEmpty { query["panel"] = panel }
        if !time.isEmpty { query["time"] = time }
        if !filter.isEmpty { query["filter"] = filter }
        if !cursor.isEmpty { query["cursor"] = cursor }
        return try await get("rank", "/v1/\(fpEncode(sourceId))/rank", query: query)
    }

    func rankMeta(sourceId: String, type: String, sub: String) async throws -> JSONObject {
        var query: [String: String] = [:]
        if !type.isEmpty { query["type"] = type }
        if !sub.isEmpty { query["sub"] = sub }
        return try await get("rank_meta", "/v1/\(fpEncode(sourceId))/rank/meta", query: query)
    }

    func newItems(sourceId: String, gender: String, cursor: String, limit: Int) async throws -> JSONObject {
        var query: [String: String] = ["limit": String(limit)]
        if !gender.isEmpty { query["gender"] = gender }
        if !cursor.isEmpty { query["cursor"] = cursor }
        return try await get("new", "/v1/\(fpEncode(sourceId))/new", query: query)
    }

    func category(sourceId: String, params: [String: String], cursor: String, limit: Int) async throws -> JSONObject {
        var query = params.filter { !$0.value.isEmpty }
        if !cursor.isEmpty { query["cursor"] = cursor }
        query["limit"] = String(limit)
        return try await get("category", "/v1/\(fpEncode(sourceId))/category", query: query)
    }

    func categoryMeta(sourceId: String, tag: String) async throws -> JSONObject {
        try await categoryMeta(sourceId: sourceId, tag: tag, params: [:])
    }

    func categoryMeta(sourceId: String, tag: String, params: [String: String]) async throws -> JSONObject {
        let path = "/v1/\(fpEncode(sourceId))/category/meta"
        var query = params.filter { !$0.value.isEmpty }
        if !tag.isEmpty {
            // Legacy gateways read `type`; newer ones read tag/genre/content_type.
            if query["type"] == nil { query["type"] = tag }
            if query["tag"] == nil { query["tag"] = tag }
        } else {
            query.removeValue(forKey: "type")
            query.removeValue(forKey: "tag")
        }
        return try await get("category_meta", path, query: query)
    }

    func calendar(sourceId: String, date: String, cursor: String) async throws -> JSONObject {
        var query: [String: String] = [:]
        if !date.isEmpty { query["date"] = date }
        if !cursor.isEmpty { query["cursor"] = cursor }
        return try await get("calendar", "/v1/\(fpEncode(sourceId))/calendar", query: query)
    }

    func stats(sourceId: String, ids: [String], vid: String) async throws -> JSONObject {
        var query: [String: String] = ["ids": ids.joined(separator: ",")]
        if !vid.isEmpty { query["vid"] = vid }
        return try await get("stats", "/v1/\(fpEncode(sourceId))/stats", query: query)
    }

    func album(sourceId: String, itemId: String, albumId: String) async throws -> JSONObject {
        let fallback = "/v1/\(fpEncode(sourceId))/album/\(fpEncode(itemId))"
        let path = routePath("album", fallback, ["source_id": sourceId, "item_id": itemId, "album_id": albumId])
        return try await get(nil, path, query: albumId.isEmpty ? [:] : ["album_id": albumId], preserveRouteQuery: true)
    }

    func related(sourceId: String, itemId: String, usePlanRoute: Bool) async throws -> JSONObject {
        let hasRelatedRoute = routes["related"]?.isEmpty == false
        let usePlan = usePlanRoute || (!hasRelatedRoute && routes["plan"]?.isEmpty == false)
        let base = "/v1/\(fpEncode(sourceId))"
        let fallback = usePlan ? base + "/plan" : base + "/related/\(fpEncode(itemId))"
        let path = routePath(usePlan && !hasRelatedRoute ? "plan" : "related", fallback,
                             ["source_id": sourceId, "item_id": itemId])
        let query = usePlan ? ["item_id": itemId, "limit": "20", "scene": "10", "from": "detail_page_more_related"] : [:]
        return try await get(nil, path, query: query, preserveRouteQuery: true)
    }

    func danmaku(sourceId: String, itemId: String, episodeId: String,
                 durationSec: Int, offsetSec: Int) async throws -> JSONObject {
        var query: [String: String] = ["item_id": itemId]
        if !episodeId.isEmpty { query["episode_id"] = episodeId }
        if durationSec > 0 { query["duration"] = String(durationSec) }
        if offsetSec > 0 { query["offset"] = String(offsetSec) }
        return try await get("danmaku", "/v1/\(fpEncode(sourceId))/danmaku", query: query)
    }

    func sendDanmaku(sourceId: String, itemId: String, episodeId: String, text: String, offsetSec: Int) async throws -> JSONObject {
        let body: JSONObject = [
            "item_id": itemId, "episode_id": episodeId, "kind": "danmaku",
            "text": text, "offset_sec": offsetSec,
        ]
        if let route = routes["danmaku_send"] {
            return try await post("danmaku_send", route, body: body, vars: ["source_id": sourceId, "item_id": itemId])
        }
        return try await post("danmaku", "/v1/\(fpEncode(sourceId))/danmaku", body: body)
    }

    func comments(sourceId: String, itemId: String, episodeId: String, kind: String,
                  cursor: String, limit: Int) async throws -> JSONObject {
        var query: [String: String] = ["item_id": itemId, "kind": kind, "limit": String(limit)]
        if !episodeId.isEmpty { query["episode_id"] = episodeId }
        if !cursor.isEmpty { query["cursor"] = cursor }
        let path = routePath("comments", "/v1/\(fpEncode(sourceId))/comments",
                             ["source_id": sourceId, "item_id": itemId, "episode_id": episodeId])
        return try await get(nil, path, query: query, preserveRouteQuery: true)
    }

    func replies(sourceId: String, itemId: String, episodeId: String, kind: String,
                 commentId: String, cursor: String, limit: Int) async throws -> JSONObject {
        var query: [String: String] = ["item_id": itemId, "kind": kind, "limit": String(limit)]
        if !episodeId.isEmpty { query["episode_id"] = episodeId }
        if !cursor.isEmpty { query["cursor"] = cursor }
        let defaultPath = "/v1/\(fpEncode(sourceId))/comments/\(fpEncode(commentId))/replies"
        let path = routePath("comments_replies", defaultPath, ["comment_id": commentId, "item_id": itemId, "source_id": sourceId])
        return try await get(nil, path, query: query)
    }

    func addComment(sourceId: String, itemId: String, episodeId: String, kind: String,
                    text: String, offsetSec: Int) async throws -> JSONObject {
        var body: JSONObject = ["item_id": itemId, "kind": kind, "text": text, "offset_sec": offsetSec]
        if !episodeId.isEmpty { body["episode_id"] = episodeId }
        return try await post("comments", "/v1/\(fpEncode(sourceId))/comments", body: body,
                              vars: ["source_id": sourceId, "item_id": itemId, "episode_id": episodeId])
    }

    func replyComment(sourceId: String, itemId: String, episodeId: String, kind: String,
                      commentId: String, text: String) async throws -> JSONObject {
        var body: JSONObject = ["item_id": itemId, "kind": kind, "text": text]
        if !episodeId.isEmpty { body["episode_id"] = episodeId }
        let defaultPath = "/v1/\(fpEncode(sourceId))/comments/\(fpEncode(commentId))/reply"
        let path = routePath("comments_reply", defaultPath, ["comment_id": commentId, "item_id": itemId, "source_id": sourceId])
        return try await post(nil, path, body: body)
    }

    func deleteComment(sourceId: String, commentId: String, kind: String) async throws -> JSONObject {
        let defaultPath = "/v1/\(fpEncode(sourceId))/comments/\(fpEncode(commentId))/delete"
        let path = routePath("comments_delete", defaultPath, ["comment_id": commentId, "source_id": sourceId])
        return try await post(nil, path, body: ["kind": kind])
    }

    func likeComment(sourceId: String, commentId: String, kind: String, liked: Bool,
                     itemId: String, episodeId: String) async throws -> JSONObject {
        var body: JSONObject = ["kind": kind, "liked": liked]
        if !itemId.isEmpty { body["item_id"] = itemId }
        if !episodeId.isEmpty { body["episode_id"] = episodeId }
        let defaultPath = "/v1/\(fpEncode(sourceId))/comments/\(fpEncode(commentId))/like"
        let path = routePath("comments_like", defaultPath, ["comment_id": commentId, "source_id": sourceId])
        return try await post(nil, path, body: body)
    }

    func emoticons(sourceId: String) async throws -> JSONObject {
        try await get("emoticons", "/v1/\(fpEncode(sourceId))/emoticons")
    }

    func setLike(sourceId: String, itemId: String, liked: Bool, episodeId: String) async throws -> JSONObject {
        var body: JSONObject = ["item_id": itemId, "liked": liked]
        if !episodeId.isEmpty { body["episode_id"] = episodeId }
        return try await post("like", "/v1/\(fpEncode(sourceId))/like", body: body,
                              vars: ["source_id": sourceId, "item_id": itemId, "episode_id": episodeId])
    }

    func setFavorite(sourceId: String, itemId: String, favorite: Bool) async throws -> JSONObject {
        try await post("favorite", "/v1/\(fpEncode(sourceId))/favorite",
                       body: ["item_id": itemId, "favorite": favorite])
    }

    func setFollow(sourceId: String, itemId: String, followed: Bool) async throws -> JSONObject {
        try await post("follow", "/v1/\(fpEncode(sourceId))/follow",
                       body: ["item_id": itemId, "followed": followed])
    }

    func setReservation(sourceId: String, itemId: String, reserve: Bool) async throws -> JSONObject {
        try await post("subscribe", "/v1/\(fpEncode(sourceId))/subscribe",
                       body: ["item_id": itemId, "reserve": reserve])
    }

    func deleteReservations(sourceId: String, itemIds: [String], online: Bool) async throws -> JSONObject {
        try await post("reservations_delete", "/v1/\(fpEncode(sourceId))/reservations/delete",
                       body: ["item_ids": itemIds, "online": online])
    }

    func saveProgress(sourceId: String, itemId: String, episodeId: String,
                      episodeIndex: Int, positionSec: Int64, durationSec: Int64) async throws -> JSONObject {
        var body: JSONObject = [
            "item_id": itemId, "episode_id": episodeId,
            "episode_index": episodeIndex, "position_sec": positionSec, "duration_sec": durationSec,
        ]
        if episodeId.isEmpty { body.removeValue(forKey: "episode_id") }
        return try await post("progress", "/v1/\(fpEncode(sourceId))/progress", body: body)
    }

    func shareLink(sourceId: String, itemId: String, episodeId: String) async throws -> String {
        var body: JSONObject = ["item_id": itemId]
        if !episodeId.isEmpty { body["episode_id"] = episodeId }
        let data = try await post("share", "/v1/\(fpEncode(sourceId))/share", body: body)
        for key in ["url", "link", "target"] {
            let value = data.str(key).trimmingCharacters(in: .whitespacesAndNewlines)
            if !value.isEmpty { return value }
        }
        throw SourceError("内容源没有返回分享链接", kind: .parse)
    }

    func loginQr(sourceId: String) async throws -> JSONObject {
        try await get("auth_qrcode", "/v1/\(fpEncode(sourceId))/auth/qrcode")
    }

    func loginQrStatus(sourceId: String, token: String) async throws -> JSONObject {
        try await get("auth_qrcode_status", "/v1/\(fpEncode(sourceId))/auth/qrcode/status",
                      query: ["token": token])
    }

    func account(sourceId: String) async throws -> JSONObject {
        try await get("auth_me", "/v1/\(fpEncode(sourceId))/auth/me")
    }

    func logout(sourceId: String) async throws -> JSONObject {
        try await post("auth_logout", "/v1/\(fpEncode(sourceId))/auth/logout", body: [:])
    }

    func login(sourceId: String, method: String, fields: [String: String]) async throws -> JSONObject {
        try await post("auth_login", "/v1/\(fpEncode(sourceId))/auth/login",
                       body: ["method": method, "fields": fields])
    }

    func createBrowserSmsSession(sourceId: String) async throws -> JSONObject {
        try await browserLoginRequest("auth_sms_send", "/v1/\(fpEncode(sourceId))/auth/sms/send", body: [:])
    }

    func browserSmsStatus(sourceId: String, sessionId: String) async throws -> JSONObject {
        try await browserLoginRequest("auth_sms_status", "/v1/\(fpEncode(sourceId))/auth/sms/status",
                                      query: ["session_id": sessionId])
    }

    func browserSmsAccount(sourceId: String) async throws -> JSONObject {
        try await browserLoginRequest("auth_me", "/v1/\(fpEncode(sourceId))/auth/me")
    }

    private func browserLoginRequest(_ route: String, _ defaultPath: String, query: [String: String] = [:],
                                     body: JSONObject? = nil) async throws -> JSONObject {
        let path = routePath(route, defaultPath, [:])
        return try await execute(path: path, method: body == nil ? "GET" : "POST", query: query,
                                 timeout: 12, body: body, browserLogin: true)
    }

    func favorites(sourceId: String, cursor: String, limit: Int) async throws -> JSONObject {
        try await paged("favorites", "/v1/\(fpEncode(sourceId))/favorites", cursor, limit)
    }

    func history(sourceId: String, cursor: String, limit: Int) async throws -> JSONObject {
        try await paged("history", "/v1/\(fpEncode(sourceId))/history", cursor, limit)
    }

    func likes(sourceId: String, cursor: String, limit: Int) async throws -> JSONObject {
        try await paged("likes", "/v1/\(fpEncode(sourceId))/likes", cursor, limit)
    }

    func follows(sourceId: String, cursor: String, limit: Int) async throws -> JSONObject {
        try await paged("follows", "/v1/\(fpEncode(sourceId))/follows", cursor, limit)
    }

    func reservations(sourceId: String, cursor: String, limit: Int, online: Bool = false) async throws -> JSONObject {
        var query: [String: String] = ["limit": String(limit)]
        if !cursor.isEmpty { query["cursor"] = cursor }
        if online { query["online"] = "1" }
        return try await get("reservations", "/v1/\(fpEncode(sourceId))/reservations", query: query)
    }

    func prefetchFeed(sourceId: String, channel: String) async throws -> JSONObject {
        try await get("prefetch", "/v1/\(fpEncode(sourceId))/prefetch",
                      query: channel.isEmpty ? [:] : ["channel": channel])
    }

    // MARK: - transport

    private func paged(_ route: String, _ path: String, _ cursor: String, _ limit: Int) async throws -> JSONObject {
        var query: [String: String] = ["limit": String(limit)]
        if !cursor.isEmpty { query["cursor"] = cursor }
        return try await get(route, path, query: query)
    }

    private func get(
        _ route: String?,
        _ defaultPath: String,
        query: [String: String] = [:],
        timeout: TimeInterval = 15,
        extraHeaders: [String: String] = [:],
        preserveRouteQuery: Bool = false
    ) async throws -> JSONObject {
        let path = route.map { routePath($0, defaultPath, [:]) } ?? defaultPath
        let existing = preserveRouteQuery ? Set((URLComponents(string: path)?.queryItems ?? []).map(\.name)) : []
        return try await execute(path: path, method: "GET", query: query.filter { !existing.contains($0.key) },
                                 timeout: timeout, body: nil, extraHeaders: extraHeaders, retries: 2)
    }

    private func post(
        _ route: String?,
        _ defaultPath: String,
        body: JSONObject,
        vars: [String: String] = [:]
    ) async throws -> JSONObject {
        let path = route.map { routePath($0, defaultPath, vars) } ?? defaultPath
        return try await execute(path: path, method: "POST", query: [:],
                                 timeout: 20, body: body, extraHeaders: [:], retries: 0)
    }

    private func execute(
        path: String,
        method: String,
        query: [String: String],
        timeout: TimeInterval,
        body: JSONObject?,
        extraHeaders: [String: String] = [:],
        retries: Int = 0,
        browserLogin: Bool = false
    ) async throws -> JSONObject {
        guard let url = buildURL(path: path, query: query) else {
            throw SourceError(browserLogin ? "浏览器登录接口地址无效" : "无效地址：\(fpClamped(path, 120))",
                              kind: .parse)
        }
        if browserLogin {
            guard url.scheme?.lowercased() == "https", sameOrigin(url) else {
                throw SourceError("浏览器登录必须通过本源的 HTTPS 网关", kind: .parse)
            }
        }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("1", forHTTPHeaderField: "X-Source-Protocol")
        request.setValue(clientId, forHTTPHeaderField: HeaderField.clientId)
        for (key, value) in extraHeaders { request.setValue(value, forHTTPHeaderField: key) }
        if method == "POST" {
            request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            if let body, let data = try? JSONSerialization.data(withJSONObject: body) {
                request.httpBody = data
            }
        }
        if !browserLogin, let credential = credentialHeaderValue(for: url) {
            request.setValue(credential.value, forHTTPHeaderField: credential.name)
        }
        let (data, response) = try await http.send(request, timeout: timeout,
                                                   cookieStore: browserLogin ? browserCookieStore : cookieStore,
                                                   retries: retries, blockRedirects: browserLogin)
        guard (200...299).contains(response.statusCode) else {
            throw SourceError("HTTP \(response.statusCode)", code: response.statusCode, kind: .http)
        }
        guard let root = parseJSONObject(data) else {
            throw SourceError("数据解析失败", kind: .parse)
        }
        let payload = try envelopePayload(root)
        return normalizeImages(payload)
    }

    private func envelopePayload(_ root: JSONObject) throws -> JSONObject {
        guard root["code"] != nil else { return root }
        let code = root.int("code")
        if code != 0 {
            let rawMessage = root.str("message")
            let message = rawMessage.isEmpty ? "错误码 \(code)" : fpClamped(rawMessage, 512)
            throw SourceError(message, code: code, kind: .business)
        }
        if let data = root.obj("data") { return data }
        if let array = root.arr("data") { return ["items": array] }
        return root
    }

    private func credentialHeaderValue(for url: URL) -> (name: String, value: String)? {
        guard sameOrigin(url) else { return nil }
        lock.lock()
        defer { lock.unlock() }
        guard !token.isEmpty else { return nil }
        let name = authHeader.isEmpty ? "Authorization" : authHeader
        let prefix = authPrefix.isEmpty && authHeader.isEmpty ? "Bearer " : authPrefix
        let value = prefix + token
        guard HeaderPolicy.isValidName(name), HeaderPolicy.isValidValue(value, maxBytes: 16 * 1024) else {
            return nil
        }
        return (name, value)
    }

    private func sameOrigin(_ url: URL) -> Bool {
        guard let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host?.lowercased(), !host.isEmpty,
              let baseScheme = baseURL.scheme?.lowercased(),
              let baseHost = baseURL.host?.lowercased(), !baseHost.isEmpty,
              url.user == nil, url.password == nil,
              scheme == baseScheme, host == baseHost else { return false }
        let urlPort = url.port ?? (scheme == "https" ? 443 : 80)
        let basePort = baseURL.port ?? (baseScheme == "https" ? 443 : 80)
        return urlPort == basePort
    }

    private func buildURL(path: String, query: [String: String]) -> URL? {
        guard path.utf8.count <= 8192,
              path.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value != 0x7f }) else { return nil }
        let target: URL?
        if path.hasPrefix("http://") || path.hasPrefix("https://") {
            target = URL(string: path)
        } else {
            target = URL(string: path, relativeTo: baseWithSlash)?.absoluteURL
        }
        guard let target, sameOrigin(target), target.fragment == nil,
              var components = URLComponents(url: target, resolvingAgainstBaseURL: false) else {
            return nil
        }
        if !query.isEmpty {
            var items = components.queryItems ?? []
            items.append(contentsOf: query.map { URLQueryItem(name: $0.key, value: $0.value) })
            components.queryItems = items
        }
        return components.url
    }

    private var baseWithSlash: URL {
        let raw = baseURL.absoluteString
        if raw.hasSuffix("/") { return baseURL }
        return URL(string: raw + "/") ?? baseURL
    }

    private func routePath(_ route: String, _ defaultPath: String, _ vars: [String: String]) -> String {
        guard let template = routes[route], !template.isEmpty else { return defaultPath }
        var result = template
        var values = vars
        if values["source_id"] == nil {
            values["source_id"] = sourceIdFromPath(defaultPath)
        }
        if values["sid"] == nil { values["sid"] = values["source_id"] }
        for (key, value) in values {
            result = result.replacingOccurrences(of: "{\(key)}", with: fpEncode(value))
        }
        return result
    }

    /// Default paths are `/v1/<source>/...`; templates may use `{source_id}`.
    private func sourceIdFromPath(_ path: String) -> String {
        let parts = path.split(separator: "/", omittingEmptySubsequences: true)
        if parts.count >= 2 {
            let segment = String(parts[1])
            return segment.removingPercentEncoding ?? segment
        }
        return ""
    }

    /// Covers/avatars may be relative `/v1/...`. Only image-like keys are
    /// rewritten; stream URLs and signed query strings stay untouched. Returns
    /// nil when the subtree is unchanged so large responses are not deep-copied.
    private func normalizeImagesIfNeeded(_ value: Any) -> Any? {
        switch value {
        case let dict as JSONObject:
            var out = dict
            var changed = false
            for (key, item) in dict {
                if imageKeys.contains(key), let text = item as? String, !text.isEmpty,
                   !text.hasPrefix("http://"), !text.hasPrefix("https://") {
                    out[key] = absoluteImage(text)
                    changed = true
                } else if let normalized = normalizeImagesIfNeeded(item) {
                    out[key] = normalized
                    changed = true
                }
            }
            return changed ? out : nil
        case let array as [Any]:
            var out = array
            var changed = false
            for index in array.indices {
                if let normalized = normalizeImagesIfNeeded(array[index]) {
                    out[index] = normalized
                    changed = true
                }
            }
            return changed ? out : nil
        default:
            return nil
        }
    }

    private func absoluteImage(_ path: String) -> String {
        if path.hasPrefix("/") { return imageBase + path }
        return imageBase + "/" + path
    }

    private static func baseOrigin(_ base: URL) -> String {
        guard var components = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            return base.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        }
        components.query = nil
        components.fragment = nil
        components.path = ""
        let host = components.url?.absoluteString ?? base.absoluteString
        return host.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }

    private let imageKeys: Set<String> = [
        "cover", "avatar", "thumb_url", "episode_cover", "backdrop", "img", "imgDay", "pic", "icon",
    ]

    private func normalizeImages(_ object: JSONObject) -> JSONObject {
        (normalizeImagesIfNeeded(object) as? JSONObject) ?? object
    }

    static func normalizeBase(_ raw: String) throws -> URL {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if !value.hasPrefix("http://") && !value.hasPrefix("https://") {
            value = "https://" + value
        }
        while value.hasSuffix("/") { value.removeLast() }
        guard !value.isEmpty, value.utf8.count <= 2048,
              value.unicodeScalars.allSatisfy({ $0.value > 0x20 && $0.value != 0x7f }),
              let url = URL(string: value), let scheme = url.scheme?.lowercased(),
              scheme == "https" || scheme == "http", let host = url.host, !host.isEmpty,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else {
            throw SourceError("无效的源地址", kind: .parse)
        }
        return url
    }
}

private enum HeaderField {
    static let clientId = "X-Client-Id"
}
