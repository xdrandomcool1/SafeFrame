import Foundation
import Observation
import SafeFrameParentKit

/// The parent's own profile on this iPhone (parent onboarding): the name the personalized welcome
/// greets them with, and the same value as the alias their SOS responses, claims and chat messages
/// carry (`SosRules.cleanAlias`: one line, no control characters, at most 30 characters). It is the
/// parent's OWN name, never the child's. Persisted in UserDefaults; the pre-onboarding
/// `sos_parent_alias` value migrates into it on first load, so a parent who already picked an SOS
/// alias keeps it.
///
/// App-level UX policy only: this gates screens in RootView, nothing on the relay, and SOS /
/// background sync keep running whatever the profile says.
@MainActor
@Observable
final class ParentProfile {
    static let shared = ParentProfile()

    private static let nameKey = "parent_profile_name"
    private static let completedKey = "parent_profile_completed"
    /// 4.0 SOS 2.0 stored the alias under this key; the profile is its single home now.
    private static let legacyAliasKey = "sos_parent_alias"

    /// The parent's own name, cleaned; "" when not given yet.
    private(set) var name: String
    /// True once the parent finished the name → welcome → personalize onboarding on this iPhone.
    private(set) var completed: Bool

    private init() {
        let d = UserDefaults.standard
        if d.object(forKey: Self.nameKey) == nil, let legacy = d.string(forKey: Self.legacyAliasKey) {
            // First load after the update: keep the alias the parent already chose for SOS.
            d.set(legacy, forKey: Self.nameKey)
            d.removeObject(forKey: Self.legacyAliasKey)
        }
        name = Self.cleanedName(d.string(forKey: Self.nameKey))
        completed = d.bool(forKey: Self.completedKey)
    }

    /// The storable form of a name: `SosRules.cleanAlias` (max `SosRules.maxAliasChars` = 30),
    /// "" when nothing usable remains. Pure, so it is unit-testable without any UI.
    nonisolated static func cleanedName(_ raw: String?) -> String {
        SosRules.cleanAlias(raw) ?? ""
    }

    /// Saves the parent's own name; the cleaned value is what the welcome and the SOS alias use.
    func saveName(_ raw: String) {
        let clean = Self.cleanedName(raw)
        name = clean
        UserDefaults.standard.set(clean, forKey: Self.nameKey)
    }

    /// The onboarding finished (name given, welcome seen, limits reviewed or skipped).
    /// Refuses while the required name is still blank — the same required-name invariant as
    /// Android's ParentProfile, as a guard, never a crash. Returns whether it completed.
    @discardableResult
    func markCompleted() -> Bool {
        guard !name.isEmpty else { return false }
        completed = true
        UserDefaults.standard.set(true, forKey: Self.completedKey)
        return true
    }

    /// Full wipe (`AppModel.unpair`): the profile goes with everything else on this iPhone.
    /// Merely leaving demo mode must not call this.
    func reset() {
        name = ""
        completed = false
        let d = UserDefaults.standard
        d.removeObject(forKey: Self.nameKey)
        d.removeObject(forKey: Self.completedKey)
        d.removeObject(forKey: Self.legacyAliasKey)
    }
}
