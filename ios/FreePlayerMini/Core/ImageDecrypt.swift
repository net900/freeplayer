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

