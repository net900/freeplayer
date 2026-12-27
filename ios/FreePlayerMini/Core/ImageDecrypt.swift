import Foundation
import CommonCrypto

/// Host-owned media request headers for the active source's manifest policy.
/// Used for HLS playlists, artwork, sprite sheets and encrypted covers.
final class MediaRequestPolicy: @unchecked Sendable {
    static let shared = MediaRequestPolicy()

    private let lock = NSLock()
    private var headers: [String: String] = [:]
    private var domains: Set<String> = []

    private init() {}

    func configure(headers: [String: String], mediaDomains: [String], origins: [String]) {
        var resolvedHeaders: [String: String] = [:]
        for (name, value) in headers where HeaderPolicy.isValidName(name) && HeaderPolicy.isValidValue(value) {
            resolvedHeaders[name] = value
        }
        var resolvedDomains = Set<String>()
        for raw in mediaDomains {
            let value = raw.trimmingCharacters(in: CharacterSet(charactersIn: ". ")).lowercased()
            if !value.isEmpty { resolvedDomains.insert(value) }
        }
        for raw in origins {
            if let host = URL(string: raw)?.host?.lowercased(), !host.isEmpty {
                resolvedDomains.insert(host)
            }
        }
        lock.lock()
        self.headers = resolvedHeaders
        self.domains = resolvedDomains
        lock.unlock()
    }

    func clear() {
        configure(headers: [:], mediaDomains: [], origins: [])
    }

    func headers(for url: URL) -> [String: String] {
        guard let host = url.host?.lowercased() else { return [:] }
        lock.lock()
        defer { lock.unlock() }
        guard !headers.isEmpty, !domains.isEmpty else { return [:] }
        let matches = domains.contains { domain in
            host == domain || host.hasSuffix("." + domain)
        }
        return matches ? headers : [:]
    }
}

/// HuangguoAI's public cover encryption: AES-128-CBC with no padding.
enum HuangguoCoverDecrypt {
    private static let encryptedDomains = ["bnghgs.cn", "aluxvl.cn"]
    private static let key = Array("f5d965df75336270".utf8)
    private static let iv = Array("97b60394abc2fbe1".utf8)

    static func imageMime(_ data: Data) -> String? {
        let bytes = [UInt8](data.prefix(16))
        if bytes.count >= 3, bytes[0] == 0xFF, bytes[1] == 0xD8, bytes[2] == 0xFF { return "image/jpeg" }
        if bytes.count >= 8, bytes[0] == 0x89, bytes[1] == 0x50, bytes[2] == 0x4E, bytes[3] == 0x47 { return "image/png" }
        if bytes.count >= 4, bytes[0] == 0x47, bytes[1] == 0x49, bytes[2] == 0x46, bytes[3] == 0x38 { return "image/gif" }
        if bytes.count >= 12, bytes[0] == 0x52, bytes[1] == 0x49, bytes[2] == 0x46, bytes[3] == 0x46,
           bytes[8] == 0x57, bytes[9] == 0x45, bytes[10] == 0x42, bytes[11] == 0x50 { return "image/webp" }
        return nil
    }

    static func decryptIfNeeded(_ data: Data, host: String) -> Data {
        let value = host.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        let encryptedHost = encryptedDomains.contains { value == $0 || value.hasSuffix("." + $0) }
        guard encryptedHost, !data.isEmpty, data.count % 16 == 0, imageMime(data) == nil,
              let plain = aesCBCOut(data) else { return data }
        let trimmed = trimZeroPadding(plain)
        return imageMime(trimmed) != nil ? trimmed : data
    }

    private static func aesCBCOut(_ data: Data) -> Data? {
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
        return Data(output.prefix(moved))
    }

    private static func trimZeroPadding(_ data: Data) -> Data {
        var end = data.count
        while end > 0, data[data.startIndex + end - 1] == 0 { end -= 1 }
        return Data(data.prefix(end))
    }
}
