import Foundation

struct V2AuthSession {
    var cookie: String
    var token: String
    var userId: String
    var userName: String
    var avatar: String
}

struct V2AuthCandidate {
    var cookie: String
    var token: String = ""
    var userId: String = ""
    var userName: String = ""
    var avatar: String = ""
}

struct V2QrPoll {
    var status: String
    var description: String
    var candidate: V2AuthCandidate?
}

struct V2BrowserPoll {
    var status: String
    var description: String
    var candidate: V2AuthCandidate?
    var userId: String = ""
    var userName: String = ""
    var avatar: String = ""
}

/// Host-owned Hongguo account transport for V2 sources. It mirrors Android's
/// passport QR, hglogin browser session and persistent anonymous device
/// profile, while keeping credentials in Keychain and never exposing them to JS
/// except as the host-sanitized `__auth` argument.
final class HongguoV2Auth: @unchecked Sendable {
    private let sourceId: String
    private let lock = NSLock()
    private let defaults = UserDefaults.standard
    private var qrAttempts: [String: QrAttempt] = [:]

    private final class CookieSet {
        private var byDomain: [String: [String: String]] = [:]

        func capture(_ response: HTTPURLResponse, url: URL) {
            let header = (response.allHeaderFields.first { entry in
                (entry.key as? String)?.caseInsensitiveCompare("Set-Cookie") == .orderedSame
            }?.value as? String) ?? ""
            guard !header.isEmpty else { return }
            let cookies = HTTPCookie.cookies(withResponseHeaderFields: ["Set-Cookie": header], for: url)
            for cookie in cookies {
                let host = url.host?.lowercased() ?? ""
                let domain = cookie.domain.isEmpty ? host : cookie.domain.lowercased()
                let key = Self.domainKey(host: host, attr: domain) ?? ""
                guard !key.isEmpty else { continue }
                let name = cookie.name.trimmingCharacters(in: .whitespacesAndNewlines)
                let value = cookie.value.trimmingCharacters(in: .whitespacesAndNewlines)
                guard Self.validCookieName(name), Self.validHeaderToken(value) else { continue }
                byDomain[key, default: [:]][name] = value
            }
        }

        func header(host: String) -> String {
            let key = HongguoV2Auth.hostKey(host)
            let map = byDomain[key] ?? [:]
            return map.keys.sorted().compactMap { name in
                map[name].map { "\(name)=\($0)" }
            }.joined(separator: "; ")
        }

        func value(host: String, name: String) -> String {
            let key = HongguoV2Auth.hostKey(host)
            return byDomain[key]?[name] ?? ""
        }

        func all() -> [String: String] {
            var out: [String: String] = [:]
            for map in byDomain.values {
                for (key, value) in map where out[key] == nil { out[key] = value }
            }
            return out
        }

        private static func domainKey(host: String, attr: String) -> String? {
            let h = host.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
            let a = attr.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
            guard !h.isEmpty else { return nil }
            let effective = a.isEmpty ? h : a
            guard h == effective || h.hasSuffix("." + effective) else { return nil }
            return HongguoV2Auth.hostKey(effective)
        }

        static func validCookieName(_ value: String) -> Bool {
            !value.isEmpty && value.count <= 128 && value.allSatisfy { $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" }
        }

        static func validHeaderToken(_ value: String) -> Bool {
            !value.isEmpty && value.utf8.count <= 8192
                && value.unicodeScalars.allSatisfy { $0.value > 0x20 && $0.value <= 0x7e && $0.value != 0x3b }
        }
    }

    private final class QrAttempt {
        var token: String
        let cookies: CookieSet
        var candidate: V2AuthCandidate?

        init(token: String, cookies: CookieSet) {
            self.token = token
            self.cookies = cookies
        }
    }

    private struct QrExpired: Error {}

    private static let passportBase = "https://hongguoduanju.com"
    private static let passportAid = "513755"
    private static let hgLoginBase = "https://hglogin.8a5.cn"
    private static let passportUA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    private static let webUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private static let authCookieNames: Set<String> = [
        "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "sid_ucp_v1", "ssid_ucp_v1", "tt_sessionid",
        "uid_tt", "uid_tt_ss", "passport_csrf_token", "passport_auth_status", "passport_auth_status_ss",
    ]
    private static let sessionCookieNames: Set<String> = [
        "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "sid_ucp_v1", "ssid_ucp_v1", "tt_sessionid",
    ]

    init(sourceId: String) {
        self.sourceId = sourceId
    }

    // MARK: - persistence

    func session() -> V2AuthSession? {
        lock.lock()
        defer { lock.unlock() }
        guard let credential = CredentialStore.load(sourceId: "v2auth-\(sourceId)"),
              let data = credential.token.data(using: .utf8),
              let object = parseJSONObject(data) else { return nil }
        let cookie = sanitizeCookieHeader(object.str("cookie"))
        let token = sanitizeHeaderToken(object.str("token"))
        guard !cookie.isEmpty || !token.isEmpty else { return nil }
        return V2AuthSession(
            cookie: cookie, token: token,
            userId: object.str("user_id"), userName: object.str("user_name"),
            avatar: object.str("avatar")
        )
    }

    func saveSession(_ value: V2AuthSession) {
        lock.lock()
        defer { lock.unlock() }
        let object: JSONObject = [
            "cookie": sanitizeCookieHeader(value.cookie),
            "token": sanitizeHeaderToken(value.token),
            "user_id": value.userId, "user_name": value.userName, "avatar": value.avatar,
        ]
        guard let json = jsonStringify(object) else { return }
        CredentialStore.save(sourceId: "v2auth-\(sourceId)",
                             credential: SourceCredential(token: json, header: "V2Session", prefix: ""))
    }

    func clearSession() {
        lock.lock()
        qrAttempts.removeAll()
        lock.unlock()
        CredentialStore.delete(sourceId: "v2auth-\(sourceId)")
    }

    func device() -> JSONObject? {
        lock.lock()
        defer { lock.unlock() }
        guard let data = defaults.data(forKey: "v2_device_\(sourceId)"),
              let object = parseJSONObject(data) else { return nil }
        return object
    }

    func saveDevice(_ value: JSONObject) {
        lock.lock()
        defer { lock.unlock() }
        if let data = try? JSONSerialization.data(withJSONObject: value) {
            defaults.set(data, forKey: "v2_device_\(sourceId)")
        }
    }

    // MARK: - QR

    func createQr() async throws -> LoginQr {
        let cookies = CookieSet()
        let data = try await passportGet(cookies: cookies, endpoint: "get_qrcode", token: nil)
        let token = data.str("token")
        let image = data.str("qrcode")
        guard !token.isEmpty, !image.isEmpty else {
            throw SourceError("扫码登录服务没有返回有效二维码，请刷新")
        }
        let id = UUID().uuidString.replacingOccurrences(of: "-", with: "")
        lock.lock()
        qrAttempts[id] = QrAttempt(token: token, cookies: cookies)
        if qrAttempts.count > 8 {
            let oldest = qrAttempts.keys.sorted().first
            if let oldest { qrAttempts.removeValue(forKey: oldest) }
        }
        lock.unlock()
        let imagePayload: String
        if image.lowercased().hasPrefix("data:") || image.lowercased().hasPrefix("http") {
            imagePayload = image
        } else {
            imagePayload = "data:image/png;base64," + image
        }
        return LoginQr(
            token: id, image: imagePayload,
            expireAt: qrExpiry(longValue(data["expire_time"])),
            copywriting: copywriting(data.str("copywriting"))
        )
    }

    func pollQr(token: String) async throws -> V2QrPoll {
        lock.lock()
        let attempt = qrAttempts[token]
        lock.unlock()
        guard let attempt else { return V2QrPoll(status: "expired", description: "二维码已过期", candidate: nil) }
        let data: JSONObject
        do {
            data = try await passportGet(cookies: attempt.cookies, endpoint: "check_qrconnect", token: attempt.token)
        } catch is QrExpired {
            lock.lock()
            qrAttempts.removeValue(forKey: token)
            lock.unlock()
            return V2QrPoll(status: "expired", description: "二维码已过期", candidate: nil)
        } catch {
            throw SourceError((error as? SourceError)?.message ?? "扫码登录服务连接失败，请稍后重试")
        }
        let status = data.str("status").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch status {
        case "1", "new":
            return V2QrPoll(status: "new", description: "等待扫码…", candidate: nil)
        case "2", "scanned":
            return V2QrPoll(status: "scanned", description: "已扫码，请在手机上确认", candidate: nil)
        case "4":
            let next = data.str("token")
            if !next.isEmpty { attempt.token = next }
            return V2QrPoll(status: "expired", description: "二维码已刷新，请重新获取", candidate: nil)
        case "5", "expired":
            lock.lock()
            qrAttempts.removeValue(forKey: token)
            lock.unlock()
            return V2QrPoll(status: "expired", description: "二维码已过期", candidate: nil)
        case "6", "cancelled", "canceled", "rejected", "refused", "refuse":
            lock.lock()
            qrAttempts.removeValue(forKey: token)
            lock.unlock()
            return V2QrPoll(status: "cancelled", description: "已取消登录", candidate: nil)
        case "3", "confirmed":
            if let cached = attempt.candidate {
                lock.lock()
                qrAttempts.removeValue(forKey: token)
                lock.unlock()
                return V2QrPoll(status: "confirmed", description: "登录成功", candidate: cached)
            }
            do {
                let candidate = try await collectQrCredentials(attempt: attempt, redirect: data.str("redirect_url"))
                attempt.candidate = candidate
                lock.lock()
                qrAttempts.removeValue(forKey: token)
                lock.unlock()
                return V2QrPoll(status: "confirmed", description: "登录成功", candidate: candidate)
            } catch {
                lock.lock()
                qrAttempts.removeValue(forKey: token)
                lock.unlock()
                return V2QrPoll(
                    status: "failed",
                    description: (error as? SourceError)?.message ?? "登录确认失败，请刷新二维码",
                    candidate: nil
                )
            }
        default:
            let detail = status.isEmpty ? "" : "（\(status)）"
            return V2QrPoll(status: "failed", description: "扫码登录状态异常\(detail)，请刷新二维码", candidate: nil)
        }
    }

    private func collectQrCredentials(attempt: QrAttempt, redirect: String) async throws -> V2AuthCandidate {
        var xToken = ""
        var redirectError = ""
        if !redirect.isEmpty {
            guard var target = resolveTrustedQrUrl(redirect) else {
                throw SourceError("扫码登录的授权地址无效")
            }
            var hops = 0
            while true {
                if hops >= 6 {
                    redirectError = "登录确认跳转次数过多"
                    break
                }
                hops += 1
                var headers: [String: String] = [
                    "User-Agent": Self.passportUA,
                    "Referer": Self.passportBase + "/",
                    "Accept": "application/json, text/javascript, */*",
                ]
                let cookie = attempt.cookies.header(host: target.host ?? "")
                if !cookie.isEmpty { headers["Cookie"] = cookie }
                do {
                    let response = try await rawRequest(url: target, method: "GET", headers: headers, body: nil)
                    attempt.cookies.capture(response.http, url: target)
                    if let token = response.http.value(forHTTPHeaderField: "x-tt-token"), CookieSet.validHeaderToken(token) {
                        xToken = token
                    }
                    if (300...399).contains(response.http.statusCode) {
                        guard let location = response.http.value(forHTTPHeaderField: "Location"), !location.isEmpty else {
                            redirectError = "登录确认跳转无效"
                            break
                        }
                        guard let next = resolveTrustedQrUrl(location, base: target) else {
                            redirectError = "登录确认跳转无效"
                            break
                        }
                        target = next
                    } else if response.http.statusCode != 200 {
                        redirectError = "登录确认失败（HTTP \(response.http.statusCode)）"
                        break
                    } else {
                        break
                    }
                } catch {
                    redirectError = "暂时无法连接扫码登录服务，请稍后重试"
                    break
                }
            }
        }
        do {
            return try buildQrCandidate(cookies: attempt.cookies, xToken: xToken)
        } catch {
            throw SourceError(redirectError.isEmpty ? ((error as? SourceError)?.message ?? "官网尚未下发登录态，请重新登录") : redirectError)
        }
    }

    private func buildQrCandidate(cookies: CookieSet, xToken: String) throws -> V2AuthCandidate {
        let all = cookies.all()
        let names = Self.authCookieNames.filter { all[$0].map(CookieSet.validHeaderToken) == true }.sorted()
        let hasSession = names.contains { Self.sessionCookieNames.contains($0) }
        var token = xToken
        if token.isEmpty { token = Self.tokenFromCookie(all) }
        if token.isEmpty && !hasSession {
            throw SourceError("官网尚未下发登录态，请重新登录")
        }
        let header = names.compactMap { name in all[name].map { "\(name)=\($0)" } }.joined(separator: "; ")
        return V2AuthCandidate(cookie: header, token: token)
    }

    private func resolveTrustedQrUrl(_ raw: String, base: URL? = nil) -> URL? {
        let baseURL = base ?? URL(string: Self.passportBase + "/")
        guard let baseURL, let url = URL(string: raw.trimmingCharacters(in: .whitespacesAndNewlines), relativeTo: baseURL)?.absoluteURL else {
            return nil
        }
        guard url.scheme?.lowercased() == "https", (url.port ?? 443) == 443,
              url.user == nil, url.password == nil, let host = url.host,
              Self.isTrustedHost(host) else { return nil }
        return url
    }

    private func passportGet(cookies: CookieSet, endpoint: String, token: String?) async throws -> JSONObject {
        var components = URLComponents(string: Self.passportBase + "/passport/web/\(endpoint)/")
        components?.queryItems = [
            URLQueryItem(name: "aid", value: Self.passportAid),
            URLQueryItem(name: "next", value: Self.passportBase + "/"),
            URLQueryItem(name: "language", value: "zh"),
            URLQueryItem(name: "is_from_ttaccountsdk", value: "1"),
            URLQueryItem(name: "passport_jssdk_version", value: "3.4.10"),
            URLQueryItem(name: "passport_jssdk_type", value: "normal"),
            URLQueryItem(name: "account_sdk_source", value: "web"),
        ]
        if let token, !token.isEmpty { components?.queryItems?.append(URLQueryItem(name: "token", value: token)) }
        guard let url = components?.url else { throw SourceError("扫码登录服务地址无效") }
        let csrf = cookies.value(host: "hongguoduanju.com", name: "passport_csrf_token")
        var headers: [String: String] = [
            "User-Agent": Self.passportUA,
            "Origin": Self.passportBase,
            "Referer": Self.passportBase + "/",
            "Accept": "application/json, text/javascript",
        ]
        let cookie = cookies.header(host: "hongguoduanju.com")
        if !cookie.isEmpty { headers["Cookie"] = cookie }
        if !csrf.isEmpty { headers["x-tt-passport-csrf-token"] = csrf }
        let response = try await rawRequest(url: url, method: "GET", headers: headers, body: nil)
        cookies.capture(response.http, url: url)
        guard response.http.statusCode == 200 else {
            throw SourceError("扫码登录服务暂时不可用，请稍后重试")
        }
        guard let top = parseJSONObject(response.data) else {
            throw SourceError("扫码登录服务返回异常，请刷新二维码")
        }
        guard let data = top.obj("data") else {
            throw SourceError("扫码登录服务返回异常，请刷新二维码")
        }
        if let captcha = data["captcha"], !(captcha is NSNull), !(captcha is Bool), jsonString(captcha).isEmpty == false {
            throw SourceError("官网要求额外安全验证，请稍后刷新二维码")
        }
        let dataCode = data.int("error_code")
        let code = dataCode != 0 ? dataCode : top.int("code")
        switch code {
        case 0:
            return data
        case 2035:
            throw QrExpired()
        default:
            throw SourceError("官网暂时无法完成扫码登录（错误码 \(code)），请刷新二维码")
        }
    }

    private func qrExpiry(_ raw: Int64) -> Int64 {
        let now = Int64(Date().timeIntervalSince1970)
        if raw > 1_000_000_000 { return raw }
        if raw > 0 { return now + min(raw, 600) }
        return now + 180
    }

    private func copywriting(_ raw: String) -> String {
        guard !raw.isEmpty else { return "" }
        if let object = parseJSONObject(raw), !object.str("desc").isEmpty {
            return object.str("desc")
        }
        return raw
    }

    // MARK: - hglogin browser session

    func createBrowserSession() async throws -> JSONObject {
        guard let url = URL(string: Self.hgLoginBase + "/api/session") else {
            throw SourceError("登录服务地址不可用")
        }
        let body = try JSONSerialization.data(withJSONObject: ["return_url": "freeplayer://login"])
        let response = try await rawRequest(url: url, method: "POST", headers: [
            "Accept": "application/json", "User-Agent": "FreePlayer",
            "Content-Type": "application/json",
        ], body: body)
        guard (200...299).contains(response.http.statusCode) else {
            throw SourceError("创建浏览器登录会话失败（HTTP \(response.http.statusCode)）")
        }
        guard let object = parseJSONObject(response.data),
              !object.str("session_id").isEmpty, !object.str("login_url").isEmpty else {
            throw SourceError("登录服务没有返回有效会话")
        }
        return object
    }

    func pollBrowser(sessionId: String) async throws -> V2BrowserPoll {
        let id = sessionId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !id.isEmpty, id.count <= 512,
              id.unicodeScalars.allSatisfy({ $0.value > 0x20 && $0.value < 0x7f && $0.value != 0x2f && $0.value != 0x5c }) else {
            throw SourceError("缺少登录会话")
        }
        guard let encoded = id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed),
              let url = URL(string: Self.hgLoginBase + "/api/session/" + encoded) else {
            throw SourceError("登录服务不可用")
        }
        let response = try await rawRequest(url: url, method: "GET", headers: [
            "Accept": "application/json", "User-Agent": "FreePlayer",
        ], body: nil)
        guard (200...299).contains(response.http.statusCode),
              let object = parseJSONObject(response.data) else {
            throw SourceError("查询浏览器登录会话失败（HTTP \(response.http.statusCode)）")
        }
        let status = object.str("status")
        let description = object.str("description").isEmpty ? object.str("error") : object.str("description")
        let user = object.obj("user")
        let userId = user?.str("user_id") ?? ""
        let userName = user?.str("user_name") ?? ""
        let avatar = user?.str("avatar") ?? ""
        guard status == "confirmed" else {
            return V2BrowserPoll(status: status, description: description,
                                 candidate: nil, userId: userId, userName: userName, avatar: avatar)
        }
        var cookie = object.str("cookie_header").isEmpty ? object.str("cookie") : object.str("cookie_header")
        if cookie.isEmpty, let rows = object.arr("cookies") {
            let parts = objects(from: rows).compactMap { row -> String? in
                let name = row.str("name").trimmingCharacters(in: .whitespacesAndNewlines)
                let value = row.str("value").trimmingCharacters(in: .whitespacesAndNewlines)
                guard CookieSet.validCookieName(name), CookieSet.validHeaderToken(value) else { return nil }
                return "\(name)=\(value)"
            }
            cookie = parts.joined(separator: "; ")
        }
        cookie = sanitizeCookieHeader(cookie)
        guard !cookie.isEmpty else { throw SourceError("登录成功但登录服务未返回 Cookie") }
        let candidate = V2AuthCandidate(cookie: cookie, userId: userId, userName: userName, avatar: avatar)
        return V2BrowserPoll(status: "confirmed", description: description, candidate: candidate,
                             userId: userId, userName: userName, avatar: avatar)
    }

    // MARK: - HTTP helpers

    private final class NoRedirectDelegate: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask,
                        willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest,
                        completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private struct RawResponse {
        var http: HTTPURLResponse
        var data: Data
    }

    private func rawRequest(url: URL, method: String, headers: [String: String],
                            body: Data?) async throws -> RawResponse {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 25
        configuration.waitsForConnectivity = false
        let delegate = NoRedirectDelegate()
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url, timeoutInterval: 20)
        request.httpMethod = method
        for (key, value) in headers { request.setValue(value, forHTTPHeaderField: key) }
        request.httpBody = body
        let (data, response) = try await session.data(for: request)
        guard data.count <= 2 * 1024 * 1024, let http = response as? HTTPURLResponse else {
            throw SourceError("登录服务响应异常，请稍后重试")
        }
        return RawResponse(http: http, data: data)
    }

    private func sanitizeCookieHeader(_ raw: String) -> String {
        let parts = raw.replacingOccurrences(of: "\r", with: "")
            .replacingOccurrences(of: "\n", with: "")
            .split(separator: ";")
        var out: [String] = []
        for part in parts {
            let text = part.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let eq = text.firstIndex(of: "=") else { continue }
            let name = String(text[..<eq]).trimmingCharacters(in: .whitespaces)
            let value = String(text[text.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            guard CookieSet.validCookieName(name), CookieSet.validHeaderToken(value) else { continue }
            out.append("\(name)=\(value)")
        }
        let joined = out.joined(separator: "; ")
        return joined.utf8.count <= 8192 ? joined : ""
    }

    private func sanitizeHeaderToken(_ raw: String) -> String {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return CookieSet.validHeaderToken(text) ? text : ""
    }

    private static func hostKey(_ host: String) -> String {
        let h = host.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        if h == "hongguoduanju.com" || h.hasSuffix(".hongguoduanju.com") { return "hongguoduanju.com" }
        if h == "security.snssdk.com" { return "security.snssdk.com" }
        return h
    }

    private static func isTrustedHost(_ host: String) -> Bool {
        let h = host.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        return h == "hongguoduanju.com" || h.hasSuffix(".hongguoduanju.com")
            || h == "snssdk.com" || h.hasSuffix(".snssdk.com")
            || h == "fqnovel.com" || h.hasSuffix(".fqnovel.com")
    }

    private static func tokenFromCookie(_ all: [String: String]) -> String {
        for name in ["sessionid", "sessionid_ss", "sid_tt", "sid_guard"] {
            let value = all[name]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if !value.isEmpty { return value }
        }
        return ""
    }

    private func longValue(_ value: Any?) -> Int64 {
        if let number = value as? NSNumber { return number.int64Value }
        if let text = value as? String { return Int64(text) ?? 0 }
        return 0
    }
}
