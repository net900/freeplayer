import Foundation
import CryptoKit
import CoreFoundation

/// Untyped JSON dictionaries are used deliberately: SourceProtocol and local JS
/// sources are open ended, and the Android client does the same. Every accessor
/// is defensive — a missing or mistyped field never traps.
typealias JSONObject = [String: Any]

extension Dictionary where Key == String, Value == Any {
    func str(_ key: String, _ def: String = "") -> String {
        guard let value = self[key], !(value is NSNull) else { return def }
        switch value {
        case let value as String:
            return value
        case let value as NSNumber:
            if CFGetTypeID(value) == CFBooleanGetTypeID() { return value.boolValue ? "true" : "false" }
            return value.stringValue
        default:
            return def
        }
    }

    func int(_ key: String, _ def: Int = 0) -> Int {
        guard let value = self[key], !(value is NSNull) else { return def }
        switch value {
        case let value as NSNumber:
            return value.intValue
        case let value as String:
            return Int(value) ?? def
        case let value as Bool:
            return value ? 1 : 0
        default:
            return def
        }
    }

    func long(_ key: String, _ def: Int64 = 0) -> Int64 {
        guard let value = self[key], !(value is NSNull) else { return def }
        switch value {
        case let value as NSNumber:
            return value.int64Value
        case let value as String:
            return Int64(value) ?? def
        default:
            return def
        }
    }

    func counter(_ key: String) -> Int64? {
        let candidate: Int64?
        if let number = self[key] as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            candidate = Int64(number.stringValue) ?? Int64(exactly: number.doubleValue)
        } else if let text = self[key] as? String {
            candidate = Int64(text.trimmingCharacters(in: .whitespacesAndNewlines))
        } else { candidate = nil }
        guard let candidate, candidate >= 0 else { return nil }
        return candidate
    }

    func optionalBool(_ key: String) -> Bool? {
        guard let value = self[key] else { return nil }
        switch value {
        case let number as NSNumber: return number.intValue != 0
        case let text as String:
            switch text.lowercased() {
            case "true", "1": return true
            case "false", "0": return false
            default: return nil
            }
        default: return nil
        }
    }

    func dbl(_ key: String, _ def: Double = 0) -> Double {
        guard let value = self[key], !(value is NSNull) else { return def }
        switch value {
        case let value as NSNumber: return value.doubleValue
        case let value as String: return Double(value) ?? def
        default: return def
        }
    }

    func bool(_ key: String, _ def: Bool = false) -> Bool {
        guard let value = self[key], !(value is NSNull) else { return def }
        switch value {
        case let value as Bool: return value
        case let value as NSNumber: return value.intValue != 0
        case let value as String: return value == "true" || value == "1"
        default: return def
        }
    }

    /// A positive access flag is a restriction, not a request to try the URL anyway.
    var requiresPlaybackLogin: Bool {
        let fields = ["need_login", "needLogin", "requires_auth", "requires_login"]
        let extra = obj("extra")
        return fields.contains { bool($0) || extra?.bool($0) == true }
    }

    func checkPlaybackAccess() throws {
        let code = int("code")
        if code == 403 || code == 40300 { throw SourceError("视频访问受限", code: code) }
        if code == 401 || code == 40100 || requiresPlaybackLogin {
            throw SourceError("此视频需要登录", code: 40100)
        }
    }

    func obj(_ key: String) -> JSONObject? {
        guard let value = self[key], !(value is NSNull) else { return nil }
        return value as? JSONObject
    }

    func arr(_ key: String) -> [Any]? {
        guard let value = self[key], !(value is NSNull) else { return nil }
        return value as? [Any]
    }

    func objects(_ key: String) -> [JSONObject] {
        objects(from: arr(key))
    }

    func strList(_ key: String) -> [String] {
        strings(from: arr(key))
    }

    func stringMap(_ key: String) -> [String: String] {
        guard let source = obj(key) else { return [:] }
        var out: [String: String] = [:]
        for (k, v) in source {
            if v is NSNull { continue }
            out[k] = jsonString(v)
        }
        return out
    }
}

func objects(from array: [Any]?) -> [JSONObject] {
    guard let array else { return [] }
    return array.compactMap { $0 as? JSONObject }
}

func strings(from array: [Any]?) -> [String] {
    guard let array else { return [] }
    var out: [String] = []
    for value in array {
        if let s = value as? String, !s.isEmpty {
            out.append(s)
        } else if let n = value as? NSNumber {
            out.append(n.stringValue)
        }
    }
    return out
}

func jsonString(_ value: Any?) -> String {
    guard let value, !(value is NSNull) else { return "" }
    switch value {
    case let s as String: return s
    case let n as NSNumber: return n.stringValue
    case let b as Bool: return b ? "true" : "false"
    default: return ""
    }
}

func jsonInt(_ value: Any?, _ def: Int = 0) -> Int {
    guard let value, !(value is NSNull) else { return def }
    switch value {
    case let n as NSNumber: return n.intValue
    case let s as String: return Int(s) ?? def
    default: return def
    }
}

func jsonBool(_ value: Any?, _ def: Bool = false) -> Bool {
    guard let value, !(value is NSNull) else { return def }
    switch value {
    case let b as Bool: return b
    case let n as NSNumber: return n.intValue != 0
    case let s as String: return s == "true" || s == "1"
    default: return def
    }
}

func jsonObjectData(_ value: Any) -> Data? {
    try? JSONSerialization.data(withJSONObject: value, options: [])
}

func jsonStringify(_ value: Any) -> String? {
    guard JSONSerialization.isValidJSONObject(value),
          let data = try? JSONSerialization.data(withJSONObject: value),
          let text = String(data: data, encoding: .utf8) else { return nil }
    return text
}

func parseJSON(_ data: Data) -> Any? {
    guard !data.isEmpty else { return nil }
    return try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
}

func parseJSONObject(_ data: Data) -> JSONObject? {
    parseJSON(data) as? JSONObject
}

func parseJSONObject(_ text: String) -> JSONObject? {
    guard let data = text.data(using: .utf8) else { return nil }
    return parseJSONObject(data)
}

/// Percent-encoding used by every route/query builder. `URLEncoder` on Android
/// turns spaces into `+`; the protocol expects `%20`, so both clients agree.
func fpEncode(_ value: String) -> String {
    var allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
    allowed.insert(charactersIn: "!*'()")
    return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
}

func fpNumber(_ value: Int64) -> String {
    NumberFormatter.localizedString(from: NSNumber(value: value), number: .decimal)
}

func fpCompact(_ value: Int64) -> String {
    if value >= 100_000_000 { return String(format: "%.1f亿", Double(value) / 100_000_000) }
    if value >= 10_000 { return String(format: "%.1f万", Double(value) / 10_000) }
    return String(value)
}

func fpDuration(_ ms: Int64) -> String {
    let total = Int(max(0, ms / 1000))
    let hours = total / 3600
    let minutes = (total % 3600) / 60
    let seconds = total % 60
    if hours > 0 { return String(format: "%d:%02d:%02d", hours, minutes, seconds) }
    return String(format: "%02d:%02d", minutes, seconds)
}

/// Converts untrusted/media seconds to milliseconds without trapping on huge or
/// non-finite doubles (`Int64(Double)` traps outside Int64's range).
func fpMillis(_ seconds: Double) -> Int64 {
    guard seconds.isFinite, seconds > 0 else { return 0 }
    return Int64(min(seconds, 9_000_000_000_000.0) * 1000)
}

/// Shared formatters: DateFormatter/ByteCountFormatter creation is expensive
/// and these run inside body/grouping loops on every render. Formatting is
/// thread-safe on iOS 7+.
enum FpDateFormats {
    static let day = make("yyyy-MM-dd")
    static let monthDay = make("M月d日")
    static let weekday = make("E")
    static let dotDay = make("M.d")
    static let compactDay = make("yyyyMMdd")

    private static func make(_ format: String) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = format
        return formatter
    }
}

func fpDateString(_ date: Date = Date()) -> String {
    FpDateFormats.day.string(from: date)
}

func fpEpochMilliseconds(_ timestamp: Int64) -> Int64 {
    timestamp > 0 && timestamp < 1_000_000_000_000 ? timestamp * 1000 : timestamp
}

func fpRelativeDay(_ timestamp: Int64) -> String {
    guard timestamp > 0 else { return "" }
    let date = Date(timeIntervalSince1970: TimeInterval(fpEpochMilliseconds(timestamp)) / 1000)
    let calendar = Calendar.current
    if calendar.isDateInToday(date) { return "今天" }
    if calendar.isDateInYesterday(date) { return "昨天" }
    return FpDateFormats.monthDay.string(from: date)
}

func fpTimeAgo(_ timestamp: Int64) -> String {
    guard timestamp > 0 else { return "" }
    let seconds = max(0, Int(Date().timeIntervalSince1970 - Double(fpEpochMilliseconds(timestamp)) / 1000))
    if seconds < 60 { return "刚刚" }
    if seconds < 3600 { return "\(seconds / 60) 分钟前" }
    if seconds < 86_400 { return "\(seconds / 3600) 小时前" }
    if seconds < 604_800 { return "\(seconds / 86_400) 天前" }
    return FpDateFormats.monthDay.string(
        from: Date(timeIntervalSince1970: TimeInterval(fpEpochMilliseconds(timestamp)) / 1000)
    )
}

func fpSHA256(_ data: Data) -> String {
    SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
}

func fpClamped(_ text: String, _ maxCharacters: Int) -> String {
    text.count <= maxCharacters ? text : String(text.prefix(maxCharacters))
}

/// Host classification shared by HTTP redirects, local JS allowlisting and
/// browser-login URLs. Single-label, loopback, link-local, private, CGNAT,
/// multicast and local-domain hosts are all treated as local.
enum HostPolicy {
    static func normalized(_ host: String) -> String {
        var value = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if value.hasPrefix("["), value.hasSuffix("]") {
            value = String(value.dropFirst().dropLast())
        }
        while value.hasSuffix("."), value.count > 1 { value.removeLast() }
        return value
    }

    static func isPrivate(_ host: String) -> Bool {
        let value = normalized(host)
        guard !value.isEmpty else { return true }
        if value == "localhost" || value.hasSuffix(".localhost") { return true }
        for suffix in [".local", ".internal", ".lan", ".home", ".localdomain"] where value.hasSuffix(suffix) {
            return true
        }
        if value.contains(":") { return isPrivateIPv6(value) }
        if !value.contains(".") { return true }
        if value.allSatisfy({ $0 == "." || ($0.isASCII && $0.isNumber) }) {
            guard let parts = ipv4Parts(value) else { return true }
            return isPrivateIPv4(parts)
        }
        return false
    }

    private static func ipv4Parts(_ host: String) -> [Int]? {
        let pieces = host.split(separator: ".", omittingEmptySubsequences: false)
        guard pieces.count == 4 else { return nil }
        var parts: [Int] = []
        for piece in pieces {
            guard !piece.isEmpty, piece.count <= 3,
                  piece.allSatisfy({ $0.isASCII && $0.isNumber }),
                  let value = Int(piece), (0...255).contains(value) else { return nil }
            parts.append(value)
        }
        return parts
    }

    private static func isPrivateIPv4(_ parts: [Int]) -> Bool {
        guard parts.count == 4 else { return true }
        let first = parts[0], second = parts[1], third = parts[2]
        if first == 0 || first == 10 || first == 127 { return true }
        if first == 100, (64...127).contains(second) { return true }
        if first == 169, second == 254 { return true }
        if first == 172, (16...31).contains(second) { return true }
        if first == 192, second == 168 { return true }
        if first == 192, second == 0, third == 0 || third == 2 { return true }
        if first == 198, second == 18 || second == 19 { return true }
        if first == 198, second == 51, third == 100 { return true }
        if first == 203, second == 0, third == 113 { return true }
        if first >= 224 { return true }
        return false
    }

    private static func isPrivateIPv6(_ host: String) -> Bool {
        var address = host.split(separator: "%", maxSplits: 1).first.map(String.init) ?? host
        guard !address.isEmpty else { return true }
        // Convert an embedded dotted IPv4 tail (::ffff:127.0.0.1) to hextets.
        if let colon = address.lastIndex(of: ":") {
            let tail = String(address[address.index(after: colon)...])
            if tail.contains("."), let parts = ipv4Parts(tail), parts.count == 4 {
                let hi = (parts[0] << 8) | parts[1]
                let lo = (parts[2] << 8) | parts[3]
                address = String(address[..<colon]) + String(format: ":%x:%x", hi, lo)
            }
        }
        let halves = address.components(separatedBy: "::")
        guard halves.count <= 2 else { return true }
        let front = halves[0].isEmpty ? [] : halves[0].split(separator: ":")
        let back = halves.count == 2 && !halves[1].isEmpty ? halves[1].split(separator: ":") : []
        var groups: [UInt16] = []
        for part in front { guard let value = UInt16(part, radix: 16) else { return true }; groups.append(value) }
        if halves.count == 2 {
            let missing = 8 - front.count - back.count
            guard missing >= 0 else { return true }
            groups.append(contentsOf: repeatElement(0, count: missing))
            for part in back { guard let value = UInt16(part, radix: 16) else { return true }; groups.append(value) }
        }
        guard groups.count == 8 else { return true }
        if groups.allSatisfy({ $0 == 0 }) { return true }
        if groups[0..<7].allSatisfy({ $0 == 0 }) && groups[7] == 1 { return true }
        if groups[0] & 0xffc0 == 0xfe80 || groups[0] & 0xfe00 == 0xfc00 || groups[0] & 0xff00 == 0xff00 {
            return true
        }
        // IPv4-mapped (::ffff:a.b.c.d) and IPv4-compatible (::a.b.c.d) forms.
        if groups[0..<5].allSatisfy({ $0 == 0 }) && (groups[5] == 0xffff || groups[5] == 0) {
            let parts = [Int(groups[6] >> 8), Int(groups[6] & 0xff),
                         Int(groups[7] >> 8), Int(groups[7] & 0xff)]
            return isPrivateIPv4(parts)
        }
        return false
    }
}

/// RFC 7230 header token/value checks for values that cross from manifests,
/// gateways or JavaScript into URLRequest headers.
enum HeaderPolicy {
    static func isValidName(_ name: String, maxBytes: Int = 128) -> Bool {
        guard !name.isEmpty, name.utf8.count <= maxBytes else { return false }
        return name.utf8.allSatisfy { byte in
            (byte >= 48 && byte <= 57) || (byte >= 65 && byte <= 90) || (byte >= 97 && byte <= 122)
                || [33, 35, 36, 37, 38, 39, 42, 43, 45, 46, 94, 95, 96, 124, 126].contains(byte)
        }
    }

    static func isValidValue(_ value: String, maxBytes: Int = 4096) -> Bool {
        value.utf8.count <= maxBytes
            && value.utf8.allSatisfy({ $0 >= 32 && $0 <= 126 })
    }
}