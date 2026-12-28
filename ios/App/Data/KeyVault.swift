// The twin of data/KeyVault.kt: one secret per entry of the Keychain, the TomTom key, the account at the AI service
// or the refresh token of the Google account.
// An account keeps key and address in one piece, so that a key never goes to an address it was not entered for.
import Foundation
import Security

/// Stays on this phone, never synchronised. A build without entitlement (sideloaded) cannot use the Keychain:
/// then saving says false and loading nil, and nothing is written anywhere else.
struct KeyVault: Sendable {
    let name: String

    static let tomtom = KeyVault(name: "tomtom")
    static let ai = KeyVault(name: "ai")
    static let google = KeyVault(name: "google")

    @discardableResult func save(_ account: AiAccount) -> Bool {
        guard let data = try? JSONEncoder().encode(account) else { return false }
        return saveText(String(decoding: data, as: UTF8.self))
    }

    /// nil when nothing is saved or it cannot be read any more.
    func load() -> AiAccount? { loadText().flatMap { try? JSONDecoder().decode(AiAccount.self, from: Data($0.utf8)) } }

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "io.github.norobb.longcut",
         kSecAttrAccount as String: name,
         kSecAttrSynchronizable as String: false]
    }

    @discardableResult func saveText(_ text: String) -> Bool {
        let values: [String: Any] = [kSecValueData as String: Data(text.utf8),
                                     kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        var status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(values) { _, new in new } as CFDictionary, nil)
        }
        return status == errSecSuccess
    }

    func loadText() -> String? {
        var ask = query
        ask[kSecReturnData as String] = true
        ask[kSecMatchLimit as String] = kSecMatchLimitOne
        var found: CFTypeRef?
        guard SecItemCopyMatching(ask as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult func delete() -> Bool {
        let status = SecItemDelete(query as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }
}
