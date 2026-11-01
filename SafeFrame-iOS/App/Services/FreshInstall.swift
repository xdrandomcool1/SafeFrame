import Foundation
import SafeFrameKit

/// iOS keeps Keychain items after an app is deleted. A reinstalled SafeFrame would then find the
/// old device identity and family key, think it is still paired and skip the pairing screen,
/// although that family (and its parent) no longer exists. On the first launch of a fresh install
/// the leftovers are removed. UserDefaults.standard is wiped on uninstall, so it marks the install.
enum FreshInstall {
    private static let marker = "sf_install_marker"

    static func clearLeftovers() {
        let defaults = UserDefaults.standard
        guard !defaults.bool(forKey: marker) else { return }
        defaults.set(true, forKey: marker)
        // An app update keeps the App Group state: never wipe a working, set-up install.
        guard !SharedStore.loadState().onboarded else { return }
        for account in [Keychain.Account.identity, Keychain.Account.family, Keychain.Account.pin, Keychain.Account.pinLockout] {
            Keychain.delete(account)
        }
        AppGroup.defaults.removeObject(forKey: "paired")
    }
}
