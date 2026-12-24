import Foundation
import Security

/// Small Codable wrapper over the Keychain. Everything is `AfterFirstUnlockThisDeviceOnly`: it
/// never syncs to iCloud and never leaves this iPhone in a backup.
enum Keychain {
    enum Account: String {
        case identity = "sf.identity"
        case family = "sf.family"
        case pin = "sf.pin"
        case pinLockout = "sf.pin.lockout"
        /// 1.5.0: the families of the second, third … child (the first stays in `family`).
        case familiesExtra = "sf.families.extra"
        /// 1.5.0: the restore-code key (`FamilyBackup.SealingKey`), so a new child is backed up
        /// without asking for the code again.
        case backupKey = "sf.backup.key"
    }

    private static let service = "com.childsafety.parent"

    static func data(_ account: Account) -> Data? { read(account).data }

    /// [definitive] is false when the Keychain could not answer (the phone was not unlocked since the
    /// restart): "nothing there" must not be remembered then.
    static func read(_ account: Account) -> (data: Data?, definitive: Bool) {
        var query = base(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &out)
        return (status == errSecSuccess ? out as? Data : nil, status == errSecSuccess || status == errSecItemNotFound)
    }

    static func get<T: Decodable>(_ type: T.Type, _ account: Account) -> T? {
        data(account).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }

    @discardableResult
    static func put<T: Encodable>(_ value: T, _ account: Account) -> Bool {
        guard let data = try? JSONEncoder().encode(value) else { return false }
        let query = base(account)
        let attrs: [String: Any] = [kSecValueData as String: data,
                                    kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let status = SecItemUpdate(query as CFDictionary, attrs as CFDictionary)
        if status == errSecItemNotFound {
            var add = query
            attrs.forEach { add[$0] = $1 }
            return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
        }
        return status == errSecSuccess
    }

    static func delete(_ account: Account) {
        SecItemDelete(base(account) as CFDictionary)
    }

    private static func base(_ account: Account) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account.rawValue]
    }
}
