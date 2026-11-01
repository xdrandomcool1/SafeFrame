import Foundation
import SafeFrameKit

/// One app for both phones: the role (child or parent) is chosen in onboarding and kept until
/// "Minden adat törlése". A dedicated build can still fix it through Info.plist `SFAppRole`
/// = PARENT (the old "SafeFrame Szülő" target); extensions read their Info.plist role.
enum AppFlavor {
    private static let key = "sf_role"

    static var role: DeviceRole {
        if let raw = UserDefaults.standard.string(forKey: key), let r = DeviceRole(rawValue: raw) { return r }
        return plistRole ?? .child
    }

    static var isParentApp: Bool { role == .parent }

    /// True in the single app: the first onboarding screen asks whose phone this is.
    static var canChooseRole: Bool { plistRole != .parent }

    static func choose(_ role: DeviceRole) { UserDefaults.standard.set(role.rawValue, forKey: key) }

    static func reset() { UserDefaults.standard.removeObject(forKey: key) }

    private static var plistRole: DeviceRole? {
        (Bundle.main.object(forInfoDictionaryKey: "SFAppRole") as? String).flatMap(DeviceRole.init(rawValue:))
    }
}
