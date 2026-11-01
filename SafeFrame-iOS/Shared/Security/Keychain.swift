import Foundation
import Security

/// Generic-password items in the shared access group, readable by the app, widgets and the
/// Notification Service Extension (never by the keyboard, which has no keychain group).
/// Accessible after first unlock, this device only: keys never leave the phone or its backups.
enum Keychain {
    static func data(_ account: String) -> Data? {
        var query = base(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        return SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    @discardableResult
    static func set(_ data: Data, for account: String) -> Bool {
        let query = base(account)
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var add = query
            attributes.forEach { add[$0.key] = $0.value }
            return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
        }
        return status == errSecSuccess
    }

    static func delete(_ account: String) { SecItemDelete(base(account) as CFDictionary) }

    static func get<T: Decodable>(_ type: T.Type, _ account: String) -> T? {
        data(account).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }

    static func put<T: Encodable>(_ value: T, _ account: String) {
        if let d = try? JSONEncoder().encode(value) { set(d, for: account) }
    }

    private static func base(_ account: String) -> [String: Any] {
        var q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecUseDataProtectionKeychain as String: true
        ]
        if groupUsable, let group = AppGroup.keychainGroup { q[kSecAttrAccessGroup as String] = group }
        return q
    }

    /// One namespace per app. A sideloading tool signs both apps with the same team-wide
    /// keychain group, so the same service name would give the child and the parent app one
    /// shared device identity (and the relay then refuses the pairing as self_pairing).
    private static let service = (Bundle.main.bundleIdentifier ?? "").hasPrefix("com.childsafety.parent")
        ? "com.childsafety.parent" : "com.childsafety.engine"

    /// Unsigned simulator builds (CI tests) have no keychain-access-groups entitlement; there the
    /// items fall back to the app's default group instead of failing with -34018.
    private static let groupUsable: Bool = {
        guard let group = AppGroup.keychainGroup, !group.isEmpty, !group.hasPrefix("$("), !group.hasPrefix(".") else { return false }
        let probe: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.childsafety.engine.probe",
            kSecAttrAccount as String: "probe",
            kSecAttrAccessGroup as String: group,
            kSecUseDataProtectionKeychain as String: true,
            kSecValueData as String: Data([1])
        ]
        let status = SecItemAdd(probe as CFDictionary, nil)
        var delete = probe
        delete.removeValue(forKey: kSecValueData as String)
        SecItemDelete(delete as CFDictionary)
        return status == errSecSuccess || status == errSecDuplicateItem
    }()

    enum Account {
        static let identity = "device_identity"
        static let family = "family_secrets"
        static let pin = "parent_pin"
        static let pinLockout = "parent_pin_lockout"
    }
}
