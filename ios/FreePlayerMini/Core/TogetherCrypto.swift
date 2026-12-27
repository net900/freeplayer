import Foundation
import CommonCrypto
import CryptoKit

/// E2E envelope for the public MQTT relay used by "watch together".
/// Room topics are derived from a room-code hash and payloads use AES-256-GCM
/// with a PBKDF2-HMAC-SHA1 (120k) derived key, matching Android/Windows.
final class TogetherRelayCrypto: @unchecked Sendable {
    static let shared = TogetherRelayCrypto()

    private let topicRoot = "fpmini/v2/"
    private let prefix = "v2:"
    private let saltText = "freeplayer-mini-together-v2"
    private let nonceBytes = 12
    private let tagBytes = 16
    private let maxEnvelopeBytes = 48 * 1024
    private let iterations: UInt32 = 120_000

    private struct Derived {
        let key: SymmetricKey
        let topicId: String
    }

    private let lock = NSLock()
    private var cache: [String: Derived] = [:]
    private var order: [String] = []

    private init() {}

    func stateTopic(_ code: String) -> String? { topic(code, "s") }
    func presenceTopic(_ code: String) -> String? { topic(code, "p") }

    private func topic(_ code: String, _ leaf: String) -> String? {
        guard let derived = derive(code) else { return nil }
        return "\(topicRoot)\(derived.topicId)/\(leaf)"
    }

    private func derive(_ code: String) -> Derived? {
        lock.lock()
        if let cached = cache[code] {
            lock.unlock()
            return cached
        }
        lock.unlock()
        let password = Array(code.utf8)
        let salt = Array(saltText.utf8)
        var raw = [UInt8](repeating: 0, count: 32)
        let status: Int32 = raw.withUnsafeMutableBufferPointer { rawPtr in
            password.withUnsafeBytes { passPtr in
                salt.withUnsafeBytes { saltPtr in
                    CCKeyDerivationPBKDF(
                        CCPBKDFAlgorithm(kCCPBKDF2),
                        passPtr.bindMemory(to: Int8.self).baseAddress, password.count,
                        saltPtr.bindMemory(to: UInt8.self).baseAddress, salt.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA1), iterations,
                        rawPtr.baseAddress, rawPtr.count
                    )
                }
            }
        }
        guard status == kCCSuccess, raw.count == 32 else { return nil }
        let keyData = Data(raw)
        let topicHash = fpSHA256(keyData + Data(code.utf8))
        let derived = Derived(key: SymmetricKey(data: keyData), topicId: String(topicHash.prefix(32)))
        lock.lock()
        cache[code] = derived
        if !order.contains(code) { order.append(code) }
        while order.count > 8 {
            let oldest = order.removeFirst()
            cache.removeValue(forKey: oldest)
        }
        lock.unlock()
        return derived
    }

    func seal(code: String, plaintext: String) -> String? {
        guard plaintext.utf8.count <= maxEnvelopeBytes, let derived = derive(code) else { return nil }
        do {
            let nonce = AES.GCM.Nonce()
            let sealed = try AES.GCM.seal(Data(plaintext.utf8), using: derived.key, nonce: nonce)
            var raw = Data()
            nonce.withUnsafeBytes { raw.append(contentsOf: $0) }
            raw.append(sealed.ciphertext)
            raw.append(sealed.tag)
            guard raw.count <= maxEnvelopeBytes else { return nil }
            return prefix + raw.base64EncodedString()
        } catch {
            return nil
        }
    }

    func open(code: String, envelope: String) -> String? {
        guard envelope.hasPrefix(prefix), let derived = derive(code) else { return nil }
        guard let raw = Data(base64Encoded: String(envelope.dropFirst(prefix.count))),
              raw.count >= nonceBytes + tagBytes, raw.count <= maxEnvelopeBytes else { return nil }
        do {
            let box = try AES.GCM.SealedBox(combined: raw)
            let plain = try AES.GCM.open(box, using: derived.key)
            return String(data: plain, encoding: .utf8)
        } catch {
            return nil
        }
    }

    /// Stable topic identifier used for diagnostics/tests without exposing keys.
    func topicFingerprint(for code: String) -> String? {
        derive(code)?.topicId
    }
}
