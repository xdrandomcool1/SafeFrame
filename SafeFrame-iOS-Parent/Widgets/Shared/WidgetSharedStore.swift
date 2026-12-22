import Foundation
import SafeFrameParentKit

/// The App Group file the app writes and the widget extension reads (compiled into both targets).
///
/// `group.com.childsafety.parent` needs the App Groups entitlement on both bundles. A free Apple ID
/// (or a sideloading tool) may refuse it: then `containerURL` is nil, the app works exactly as
/// before (it simply writes nothing), and the widgets show "Nyisd meg az appot". Live Activities do
/// not use this file (ActivityKit carries their content), so they work without the App Group too.
enum WidgetSharedStore {
    static let appGroup = "group.com.childsafety.parent"
    private static let snapshotName = "widget_snapshot.json"
    private static let pendingName = "widget_pending_actions.json"

    /// Fixed for the life of the process, so asked once.
    static let container: URL? = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup)
    static var isAvailable: Bool { container != nil }

    // MARK: Snapshot (app writes, extension reads)

    static func read() -> WidgetSnapshot? {
        guard let url = container?.appendingPathComponent(snapshotName), let data = try? Data(contentsOf: url) else { return nil }
        return WidgetSnapshot.decode(data)
    }

    /// Atomic write, readable after the first unlock (widgets render on a locked phone too).
    /// False when the App Group is not available or the write failed.
    @discardableResult
    static func write(_ snapshot: WidgetSnapshot) -> Bool {
        guard let url = container?.appendingPathComponent(snapshotName), let data = try? snapshot.encoded() else { return false }
        do {
            try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            return true
        } catch {
            return false
        }
    }

    // MARK: Actions the extension could not hand to the app

    /// Normally a widget / Live Activity button runs its App Intent in the app's process
    /// (`LiveActivityIntent`). If the system runs it in the extension instead, the action waits
    /// here and the app runs it the next time it is active or refreshed (`PendingWidgetAction.maxAgeMs`).
    static func enqueue(_ action: WidgetAction, now: Int64) {
        guard let url = container?.appendingPathComponent(pendingName) else { return }
        var items = (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode([PendingWidgetAction].self, from: $0) } ?? []
        items.append(PendingWidgetAction(action: action, at: now))
        guard let data = try? JSONEncoder().encode(Array(items.suffix(20))) else { return }
        try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// The queued actions still worth running; the queue is emptied.
    static func drainPending(now: Int64) -> [WidgetAction] {
        guard let url = container?.appendingPathComponent(pendingName), let data = try? Data(contentsOf: url) else { return [] }
        try? FileManager.default.removeItem(at: url)
        let items = (try? JSONDecoder().decode([PendingWidgetAction].self, from: data)) ?? []
        return PendingWidgetAction.runnable(items, now: now)
    }
}
