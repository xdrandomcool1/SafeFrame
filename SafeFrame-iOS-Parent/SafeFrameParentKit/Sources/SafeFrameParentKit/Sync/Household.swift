import Foundation

/// iOS parent 1.5.0 (Android 2.18.0), several children: the families this iPhone belongs to, one per
/// child, in the order they were added (docs/PAIRING_PROTOCOL.md §3 "Several children"). The first
/// one is the *primary* family: it keeps the storage a single-child iPhone has always used (the
/// Keychain `sf.family` item, `parent_state.json`, `sync_state.json`), so an existing pairing needs no
/// migration. Every other family has storage named after its id (`slot(of:)`).
///
/// Pure: the app keeps the secrets and states, this decides order, selection and storage names.
/// Mirrors Android core `sync/Household.kt`.
public struct Household: Sendable, Equatable {
    /// Relay 1.14.0 `LIMITS.familiesPerParent`.
    public static let maxChildren = 8
    public static let primarySlot = ""

    public private(set) var familyIds: [String]
    public private(set) var selected: String?

    public init(familyIds: [String] = [], selected: String? = nil) {
        self.familyIds = familyIds
        self.selected = selected
    }

    public var primary: String? { familyIds.first }

    /// The child the parent looks at; falls back to the primary family.
    public var active: String? {
        if let s = selected, familyIds.contains(s) { return s }
        return primary
    }

    public var isFull: Bool { familyIds.count >= Self.maxChildren }

    /// Storage name of a family: `primarySlot` for the primary family, else the family id.
    public func slot(of familyId: String) -> String { familyId == primary ? Self.primarySlot : Self.safeName(familyId) }

    /// Adds a child (idempotent) and selects it. Nil when the household is full.
    public func adding(_ familyId: String) -> Household? {
        if familyIds.contains(familyId) { return Household(familyIds: familyIds, selected: familyId) }
        guard !isFull else { return nil }
        return Household(familyIds: familyIds + [familyId], selected: familyId)
    }

    public func selecting(_ familyId: String) -> Household {
        familyIds.contains(familyId) ? Household(familyIds: familyIds, selected: familyId) : self
    }

    /// Removes a child. When it was the primary family the next one becomes primary and its storage
    /// moves from its own name to `primarySlot`: `promoted(by:)` says which one.
    public func removing(_ familyId: String) -> Household {
        let rest = familyIds.filter { $0 != familyId }
        let keep = selected.flatMap { $0 != familyId && rest.contains($0) ? $0 : nil }
        return Household(familyIds: rest, selected: keep)
    }

    /// The family whose storage moves to `primarySlot` when `familyId` is removed, if any.
    public func promoted(by familyId: String) -> String? {
        familyId == primary && familyIds.count > 1 ? familyIds[1] : nil
    }

    /// A family id as a file or Keychain name (they are base64url already; this is a guard).
    public static func safeName(_ familyId: String) -> String {
        String(familyId.map { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-") ? $0 : "_" })
    }
}
