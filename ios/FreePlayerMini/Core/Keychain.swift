import Foundation
import Security

struct SourceCredential: Codable {
    var token: String
    var header: String
    var prefix: String
}

/// Credentials live in the Keychain, never in SQLite or UserDefaults. One item
/// per source; deleting a source deletes its item.
enum CredentialStore {
    private static let service = "cn.freeplayer.mini.credentials"

    static func save(sourceId: String, credential: SourceCredential) {
        guard !sourceId.isEmpty else { return }
        guard let data = try? JSONEncoder().encode(credential) else { return }
        delete(sourceId: sourceId)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: sourceId,
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        SecItemAdd(query as CFDictionary, nil)
    }

    static func load(sourceId: String) -> SourceCredential? {
        guard !sourceId.isEmpty else { return nil }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: sourceId,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data,
              let credential = try? JSONDecoder().decode(SourceCredential.self, from: data) else {
            return nil
        }
        return credential
    }

    static func delete(sourceId: String) {
        guard !sourceId.isEmpty else { return }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: sourceId,
        ]
        SecItemDelete(query as CFDictionary)
    }

    static func clearAll() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
        ]
        SecItemDelete(query as CFDictionary)
    }
}