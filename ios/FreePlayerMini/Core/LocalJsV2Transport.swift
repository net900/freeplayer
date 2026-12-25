import Foundation

/// An exact ASCII HTTPS hostname and effective port, selected by the host.
struct LocalJsV2Origin: Hashable {
    let host: String
    let port: Int

    init(_ origin: String) throws {
        guard let (components, _) = Self.parse(origin), components.percentEncodedPath.isEmpty,
              components.percentEncodedQuery == nil, let host = components.host else { throw Self.rejected }
        self.host = host.lowercased()
        port = components.port ?? 443
    }

    func allows(_ raw: String) -> URL? {
        guard let (parts, url) = Self.parse(raw), parts.host?.lowercased() == host,
              (parts.port ?? 443) == port else { return nil }
        return url
    }

    private static func parse(_ raw: String) -> (URLComponents, URL)? {
        guard raw.utf8.count <= 4096, raw.utf8.allSatisfy({ (33...126).contains($0) && $0 != 92 }),
              let parts = URLComponents(string: raw), parts.scheme?.lowercased() == "https",
              parts.percentEncodedUser == nil, parts.percentEncodedPassword == nil,
              parts.percentEncodedFragment == nil, let host = parts.percentEncodedHost,
              host.range(of: #"\A[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\z"#, options: .regularExpression) != nil,
              (1...65535).contains(parts.port ?? 443), let url = parts.url,
              url.absoluteString == raw else { return nil }
        let authority = raw.dropFirst("https://".count).prefix { $0 != "/" && $0 != "?" && $0 != "#" }
        let canonical = host + (parts.port.map { ":\($0)" } ?? "")
        guard authority.lowercased() == canonical.lowercased() else { return nil }
        return (parts, url)
    }

    static var rejected: SourceError { SourceError("V2 HTTP 请求被宿主拒绝", kind: .http) }
}

struct LocalJsV2HTTPRequest {
    let method: String
    let url: URL
    let headers: [String: String]
    let body: String?

    init(_ object: JSONObject, origins: Set<LocalJsV2Origin>) throws {
        let rejected = LocalJsV2Origin.rejected
        guard Set(object.keys).isSubset(of: ["method", "url", "headers", "body"]),
              let method = object["method"] as? String, method == "GET" || method == "POST",
              let raw = object["url"] as? String,
              let url = origins.lazy.compactMap({ $0.allows(raw) }).first else { throw rejected }
        var headers: [String: String] = [:]
        if let value = object["headers"] {
            guard let declared = value as? JSONObject, declared.count <= 2 else { throw rejected }
            for (name, value) in declared {
                let key = name.lowercased()
                guard key == "accept" || key == "content-type", headers[key] == nil,
                      let text = value as? String, !text.isEmpty, text.utf8.count <= 128,
                      text.utf8.allSatisfy({ (32...126).contains($0) }) else { throw rejected }
                if key == "content-type", text.lowercased() != "application/json" { throw rejected }
                headers[key] = text
            }
        }
        if method == "POST" {
            guard let body = object["body"] as? String, body.utf8.count <= 16 * 1024,
                  (try? JSONSerialization.jsonObject(with: Data(body.utf8))) != nil else { throw rejected }
            self.body = body
            headers["content-type"] = "application/json"
        } else {
            guard object["body"] == nil else { throw rejected }
            self.body = nil
        }
        self.method = method
        self.url = url
        self.headers = headers
    }
}

struct LocalJsV2HTTPResponse {
    static let maxBytes = 256 * 1024
    let status: Int
    let body: String

    func validate() throws {
        guard (200...599).contains(status), !(300...399).contains(status) else {
            throw LocalJsV2Origin.rejected
        }
        guard body.utf8.count <= Self.maxBytes else {
            throw SourceError("V2 HTTP 响应过大", kind: .parse)
        }
    }
}

/// Only the injected host can replace transport, e.g. with an offline fixture
/// replay. A script cannot configure the session or call a native host method.
struct LocalJsV2Transport {
    let send: (LocalJsV2HTTPRequest, TimeInterval) async throws -> LocalJsV2HTTPResponse

    static let https = Self { request, seconds in
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.httpAdditionalHeaders = ["Accept-Encoding": "identity"]
        config.waitsForConnectivity = false
        config.timeoutIntervalForResource = seconds
        config.timeoutIntervalForRequest = seconds
        let session = URLSession(configuration: config, delegate: GuardDelegate(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var outgoing = URLRequest(url: request.url, timeoutInterval: seconds)
        outgoing.httpMethod = request.method
        outgoing.httpShouldHandleCookies = false
        for (key, value) in request.headers { outgoing.setValue(value, forHTTPHeaderField: key) }
        outgoing.httpBody = request.body.map { Data($0.utf8) }
        do {
            let (bytes, response) = try await session.bytes(for: outgoing)
            guard let http = response as? HTTPURLResponse, http.url == request.url,
                  (200...599).contains(http.statusCode), !(300...399).contains(http.statusCode) else {
                throw LocalJsV2Origin.rejected
            }
            let maxBytes = LocalJsV2HTTPResponse.maxBytes
            guard response.expectedContentLength <= Int64(maxBytes) else {
                throw SourceError("V2 HTTP 响应过大", kind: .parse)
            }
            var data = Data()
            for try await byte in bytes {
                guard data.count < maxBytes else { throw SourceError("V2 HTTP 响应过大", kind: .parse) }
                data.append(byte)
            }
            guard let body = String(data: data, encoding: .utf8) else {
                throw SourceError("V2 HTTP 响应不是 UTF-8", kind: .parse)
            }
            return LocalJsV2HTTPResponse(status: http.statusCode, body: body)
        } catch let error as URLError where error.code == .timedOut {
            throw SourceError("V2 HTTP 请求超时", kind: .timeout)
        } catch let error as URLError {
            if Task.isCancelled || error.code == .cancelled { throw CancellationError() }
            throw SourceError("V2 HTTP 请求失败", kind: .network)
        }
    }

    private final class GuardDelegate: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask,
                        willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest,
                        completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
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
                            _ completion: (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            let method = challenge.protectionSpace.authenticationMethod
            completion(method == NSURLAuthenticationMethodServerTrust ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
        }
    }
}
