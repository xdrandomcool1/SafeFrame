import Foundation
import SafeFrameKit

/// SafeFrame ships as two apps built from the same code: "SafeFrame" for the child's phone and
/// "SafeFrame Szülő" for the parent's. Info.plist `SFAppRole` (CHILD / PARENT) fixes the role.
enum AppFlavor {
    static var role: DeviceRole {
        (Bundle.main.object(forInfoDictionaryKey: "SFAppRole") as? String).flatMap(DeviceRole.init(rawValue:)) ?? .child
    }

    static var isParentApp: Bool { role == .parent }
}
