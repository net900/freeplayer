import Foundation
import CommonCrypto

/// Per-source opaque auth blob, account hint and anonymous device persistence.
final class V2AuthStateStore {
    static let shared = V2AuthStateStore()
    private let defaults = UserDefaults.standard
    private init() {}

    private func key(_ prefix: String, _ sourceId: String) -> String {
        "fp.v2.\(prefix).\(sourceId)"
    }

    private func load(_ key: String) -> JSONObject? {
        guard let data = defaults.data(forKey: key), data.count <= 128 * 1024,
              let object = parseJSONObject(data) else { return nil }
        return object
    }

    private func save(_ value: JSONObject?, key: String) {
        if let value, let data = jsonStringify(value)?.data(using: .utf8), data.count <= 128 * 1024 {
            defaults.set(data, forKey: key)
        } else {
            defaults.removeObject(forKey: key)
        }
    }

    func auth(sourceId: String) -> JSONObject? { load(key("auth", sourceId)) }
    func saveAuth(sourceId: String, value: JSONObject) { save(value, key: key("auth", sourceId)) }
    func clearAuth(sourceId: String) { save(nil, key: key("auth", sourceId)) }

    func user(sourceId: String) -> AccountUser? {
        guard let json = load(key("user", sourceId)) else { return nil }
        let user = AccountUser.from(json)
        return user.loggedIn ? user : nil
    }

    func saveUser(sourceId: String, user: AccountUser) {
        save(["logged_in": true, "user_id": user.userId, "user_name": user.userName, "avatar": user.avatar],
             key: key("user", sourceId))
    }

    func clearUser(sourceId: String) { save(nil, key: key("user", sourceId)) }

    func device(sourceId: String) -> JSONObject? { load(key("device", sourceId)) }
    func saveDevice(sourceId: String, value: JSONObject) { save(value, key: key("device", sourceId)) }

    func clearSource(sourceId: String) {
        clearAuth(sourceId: sourceId)
        clearUser(sourceId: sourceId)
        save(nil, key: key("device", sourceId))
    }

    func clearAll() {
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("fp.v2.") {
            defaults.removeObject(forKey: key)
        }
    }
}

/// Source-declared image decryption rules (manifest.images.decrypt).
final class SourceImageDecryptPolicy: @unchecked Sendable {
    static let shared = SourceImageDecryptPolicy()

    private struct Rule {
        let hosts: [String]
        let key: [UInt8]
        let iv: [UInt8]
    }

    private let lock = NSLock()
    private var rules: [Rule] = []

    private init() {}

    func clear() {
        lock.lock()
        rules = []
        lock.unlock()
    }

    /// Validates image decryption rules without replacing the active source's
    /// global rules (used while probing/installing another source).
    static func validate(images: JSONObject?) throws {
        _ = try parse(images)
    }

    /// Hosts declared by manifest images.decrypt, for the host-owned media
    /// request policy (headers and allowlist) of the active source.
    static func validatedHosts(images: JSONObject?) throws -> [String] {
        var seen = Set<String>()
        return try parse(images).flatMap { $0.hosts }.filter { seen.insert($0).inserted }
    }

    func configure(images: JSONObject?) throws {
        let parsed = try Self.parse(images)
        lock.lock()
        rules = parsed
        lock.unlock()
    }

    private static func parse(_ images: JSONObject?) throws -> [Rule] {
        guard let images else { return [] }
        guard let rows = images.arr("decrypt") else { return [] }
        guard rows.count <= 8 else {
            throw SourceError("V2 manifest images.decrypt has too many entries", kind: .parse)
        }
        var parsed: [Rule] = []
        for raw in rows {
            guard let row = raw as? JSONObject,
                  let hostRows = row.arr("hosts"), (1...16).contains(hostRows.count) else {
                throw SourceError("V2 image decrypt rule is invalid", kind: .parse)
            }
            var hosts: [String] = []
            for value in hostRows {
                guard let rawHost = value as? String else {
                    throw SourceError("V2 image decrypt hosts must be strings", kind: .parse)
                }
                let host = rawHost.trimmingCharacters(in: CharacterSet(charactersIn: ". ")).lowercased()
                guard !host.isEmpty, host.count <= 253, host.contains("."),
                      host.range(of: #"\A[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+\z"#,
                                 options: .regularExpression) != nil,
                      !HostPolicy.isPrivate(host) else {
                    throw SourceError("V2 image decrypt host is invalid", kind: .parse)
                }
                hosts.append(host)
            }
            let algorithm = row.str("algorithm").lowercased()
            if !algorithm.isEmpty && algorithm != "aes-128-cbc" {
                throw SourceError("Unsupported V2 image decrypt algorithm", kind: .parse)
            }
            let padding = row.str("padding").lowercased()
            if !padding.isEmpty && padding != "none" {
                throw SourceError("Unsupported V2 image decrypt padding", kind: .parse)
            }
            let key = Array(row.str("key").utf8)
            let iv = Array(row.str("iv").utf8)
            guard key.count == 16, iv.count == 16 else {
                throw SourceError("V2 image decrypt key/iv must be 16 bytes", kind: .parse)
            }
            parsed.append(Rule(hosts: hosts, key: key, iv: iv))
        }
        return parsed
    }

    static func imageMime(_ data: Data) -> String? {
        let bytes = [UInt8](data.prefix(16))
        if bytes.count >= 3, bytes[0] == 0xFF, bytes[1] == 0xD8, bytes[2] == 0xFF { return "image/jpeg" }
        if bytes.count >= 8, bytes[0] == 0x89, bytes[1] == 0x50, bytes[2] == 0x4E, bytes[3] == 0x47 { return "image/png" }
        if bytes.count >= 4, bytes[0] == 0x47, bytes[1] == 0x49, bytes[2] == 0x46, bytes[3] == 0x38 { return "image/gif" }
        if bytes.count >= 12, bytes[0] == 0x52, bytes[1] == 0x49, bytes[2] == 0x46, bytes[3] == 0x46,
           bytes[8] == 0x57, bytes[9] == 0x45, bytes[10] == 0x42, bytes[11] == 0x50 { return "image/webp" }
        if bytes.count >= 2, bytes[0] == 0x42, bytes[1] == 0x4D { return "image/bmp" }
        if bytes.count >= 12, bytes[4] == 0x66, bytes[5] == 0x74, bytes[6] == 0x79, bytes[7] == 0x70 {
            return "image/heic"
        }
        return nil
    }

    func decryptIfNeeded(_ data: Data, host: String) -> Data {
        guard Self.imageMime(data) == nil, !data.isEmpty, data.count % 16 == 0 else { return data }
        let value = host.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        lock.lock()
        let rule = rules.first { rule in
            rule.hosts.contains { value == $0 || value.hasSuffix("." + $0) }
        }
        lock.unlock()
        let key = rule?.key ?? Self.defaultKey
        let iv = rule?.iv ?? Self.defaultIV
        guard let plain = Self.aesCBCOut(data, key: key, iv: iv) else { return data }
        return Self.imageMime(plain) != nil ? plain : data
    }

    // Hosts rotate (bnghgs.cn -> efzstic.cn / aluxvl.cn); try the public
    // HuangguoAI key for any non-image payload and accept only valid image headers.
    private static let defaultKey = Array("f5d965df75336270".utf8)
    private static let defaultIV = Array("97b60394abc2fbe1".utf8)

    private static func aesCBCOut(_ data: Data, key: [UInt8], iv: [UInt8]) -> Data? {
        var output = Data(count: data.count + kCCBlockSizeAES128)
        let outputCapacity = output.count
        var moved = 0
        let status: CCCryptorStatus = output.withUnsafeMutableBytes { outPtr in
            data.withUnsafeBytes { inPtr in
                key.withUnsafeBytes { keyPtr in
                    iv.withUnsafeBytes { ivPtr in
                        CCCrypt(
                            CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), 0,
                            keyPtr.baseAddress, key.count, ivPtr.baseAddress,
                            inPtr.baseAddress, data.count,
                            outPtr.baseAddress, outputCapacity, &moved
                        )
                    }
                }
            }
        }
        guard status == kCCSuccess, moved > 0 else { return nil }
        return output.prefix(moved)
    }
}

extension SourceAdapter {
    var usesCloudFavorites: Bool { supports(Cap.auth) && supports(Cap.favorite) }

    func detailCommentsKind() -> String {
        let value = manifest?.raw?.obj("comments")?.str("detail_kind") ?? ""
        return value.isEmpty ? "comment" : value
    }

    func detailCommentsRequireEpisode() -> Bool {
        manifest?.raw?.obj("comments")?.bool("requires_episode") == true
    }

    func hasEpisodeScopedSocial() -> Bool {
        manifest?.raw?.obj("comments")?.bool("episode_scoped_like") == true
    }

    func supportsCloudShelf(_ table: String) -> Bool {
        switch table {
        case "favorites":
            return usesCloudFavorites
        case "history":
            return supports(Cap.history)
        case "likes":
            return supports(Cap.like)
        case "follows":
            return supports(Cap.follow)
        case "reservations", "reservations_offline", "reservations_online":
            return supports(Cap.reserve) || supports(Cap.reservation)
        default:
            return false
        }
    }
}
