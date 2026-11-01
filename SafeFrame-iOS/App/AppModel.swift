import Foundation
import SafeFrameKit
import SafeFrameSync
import SwiftUI

/// App-wide state. The truth lives in the App Group (SharedStore) so widgets, controls, the
/// notification extension and the monitor see the same data; this object mirrors it for SwiftUI.
@MainActor
final class AppModel: ObservableObject {
    static let shared = AppModel()

    @Published private(set) var state = SharedStore.loadState()
    @Published private(set) var usage = SharedStore.loadUsage()
    @Published var parentUnlocked = false
    @Published var showRequestSheet = false
    @Published private(set) var paired = SyncService.isPaired
    @Published var screenTime: ScreenTimeAuth.Status = .notDetermined

    init() {
        FreshInstall.clearLeftovers() // also covers a background launch that skips SafeFrameApp.init
        // Each app has a fixed role (SafeFrame = child, SafeFrame Szülő = parent).
        if SharedStore.loadState().role != AppFlavor.role { SharedStore.update { $0.role = AppFlavor.role } }
        reload()
    }

    var isParentView: Bool { state.role == .parent || parentUnlocked }
    var childName: String { state.childName.isEmpty ? L("A gyerek") : state.childName }
    var now: Int64 { Date().millis }
    var minutesLeft: Int? { LimitPolicy.minutesLeft(state, usedMinutes: usage.usedMinutes, now: now) }
    var limitToday: Int { state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now: now) }
    var pendingRequest: TimeRequest? { state.requests.first { $0.status == .pending } }
    var isPaused: Bool { state.pauseUntil > now }
    var isBedtime: Bool { state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now: now) }

    // MARK: Lifecycle

    func reload() {
        state = SharedStore.loadState()
        usage = SharedStore.loadUsage()
        paired = SyncService.isPaired
        screenTime = ScreenTimeAuth.status
    }

    func becameActive() {
        reload()
        if AppGroup.defaults.bool(forKey: "open_request_sheet") {
            AppGroup.defaults.set(false, forKey: "open_request_sheet")
            if !isParentView { showRequestSheet = true }
        }
        Task { await refresh() }
    }

    /// Delivers the outbox, pulls new envelopes, applies them, posts local alerts for what is new
    /// (push-free notifications) and re-evaluates shields.
    func refresh() async {
        let before = SharedStore.loadState()
        await SyncService.shared.drainPending()
        await SyncService.shared.pull { incoming in FamilyActions.handle(incoming) }
        LocalAlerts.notify(before: before, after: SharedStore.loadState(), usage: SharedStore.loadUsage())
        if state.role == .child {
            LocationReporter.shared.keepAlive()
            await FamilyActions.sendNewSignals()
            await FamilyActions.heartbeat()
        }
        reload()
        afterChange()
    }

    private var polling: Task<Void, Never>?

    /// While the app is on screen it checks the relay every 5 s (parent) / 10 s (child), so
    /// pairing, requests and answers feel live even without push. Same pace as Android.
    func startPolling() {
        polling?.cancel()
        polling = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(AppFlavor.isParentApp ? 5 : 10))
                guard !Task.isCancelled, SyncService.isPaired else { continue }
                await self?.refresh()
            }
        }
    }

    func stopPolling() {
        polling?.cancel()
        polling = nil
    }

    private func afterChange() {
        if state.role == .child { ShieldPolicy.apply(state: state, usage: usage) }
        LiveActivities.sync(state: state, usage: usage)
        WatchBridge.shared.push(state: state, usage: usage)
    }

    private func perform(_ work: @escaping () async -> Void) {
        Task {
            await work()
            reload()
            afterChange()
        }
    }

    func open(_ url: URL) {
        guard url.scheme == "safeframe" else { return }
        switch url.host {
        case "request": if !isParentView { showRequestSheet = true }
        default: break
        }
    }

    // MARK: Actions

    func requestMoreTime(_ minutes: Int, reason: RequestReason?) {
        perform { await FamilyActions.requestMoreTime(minutes: minutes, reason: reason) }
    }

    func answer(_ request: TimeRequest, approve: Bool, granted: Int? = nil) {
        perform { await FamilyActions.answer(requestId: request.id, approve: approve, granted: granted) }
    }

    func plus15() { perform { await FamilyActions.quick(.plus15) } }
    func togglePause() { let p = isPaused; perform { await FamilyActions.quick(p ? .pauseEnd : .pauseNow) } }
    func toggleBedtime() { let b = isBedtime; perform { await FamilyActions.quick(b ? .bedtimeEnd : .bedtimeNow) } }

    func setLimits(_ limits: Limits) {
        perform {
            await FamilyActions.updateLimits(limits)
            if SharedStore.loadState().role == .child { ActivitySchedules.start(limits: limits) }
        }
    }

    func setAgreement(_ agreement: Agreement) { perform { await FamilyActions.updateAgreement(agreement) } }

    func confirmAgreement(asParent: Bool) {
        var a = state.agreement
        if asParent { a.parentConfirmedAt = now } else { a.childConfirmedAt = now }
        setAgreement(a)
    }

    func setChildName(_ name: String) {
        local { $0.childName = name.trimmingCharacters(in: .whitespaces) }
        // Set on the parent's phone, shown on the child's: it rides along with the limits.
        if state.role == .parent { perform { await FamilyActions.updateLimits(SharedStore.loadState().limits) } }
    }
    func setKeyboardNudges(_ on: Bool) { local { $0.keyboardNudges = on } }

    private func local(_ change: (inout FamilyState) -> Void) {
        SharedStore.update(change)
        reload()
        afterChange()
    }

    func completeOnboarding(role: DeviceRole, childName: String) {
        local {
            $0.role = role
            $0.childName = childName.trimmingCharacters(in: .whitespaces)
            $0.onboarded = true
            if $0.agreement.rules.isEmpty { $0.agreement = Agreement(rules: AgreementDefaults.rules) }
        }
        if role == .child { ActivitySchedules.start(limits: state.limits) }
    }

    /// The app's own role (SafeFrame = child, SafeFrame Szülő = parent).
    func completeOnboarding(childName: String) { completeOnboarding(role: AppFlavor.role, childName: childName) }

    func requestScreenTime() async {
        screenTime = await ScreenTimeAuth.request()
        if screenTime == .approved && state.role == .child { ActivitySchedules.start(limits: state.limits) }
    }

    func pairingCompleted(_ secrets: FamilySecrets) {
        SyncService.savePairing(secrets)
        AppGroup.defaults.set(true, forKey: "paired")
        paired = true
        Task {
            // The child's phone shares its parent PIN, so the parent's phone opens with the same one,
            // and its position goes out at once instead of after the next movement.
            if SharedStore.loadState().role == .parent {
                // Everything is set on the parent's phone: its PIN and the child's name go across.
                await FamilyActions.sendPin(newest: true)
                await FamilyActions.updateLimits(SharedStore.loadState().limits)
            } else {
                LocationReporter.shared.sendNow()
            }
            await refresh()
        }
    }

    /// "Minden adat törlése": server erasure first, then everything on this phone.
    func wipeAll() async {
        await SyncService.shared.eraseEverywhere()
        PinVault.wipe()
        ShieldPolicy.clear()
        ActivitySchedules.stop()
        LiveActivities.endAll()
        LocationReporter.shared.stop()
        AppGroup.defaults.removeObject(forKey: "paired")
        AppFlavor.reset() // back to "Kié ez a telefon?"
        UserDefaults.standard.removeObject(forKey: "child_setup_done")
        AppIcon.apply(parent: false)
        SharedStore.saveState(FamilyState())
        SharedStore.saveUsage(UsageSnapshot())
        parentUnlocked = false
        reload()
    }
}

enum AgreementDefaults {
    static var rules: [String] {
        [L("Hétköznap legfeljebb 2 óra a telefonon."),
         L("Este 9 után a telefon a nappaliban alszik."),
         L("Ha valaki bánt vagy titkolózást kér, szólok egy felnőttnek."),
         L("Idegennek nem adom meg a címemet, a sulimat és a telefonszámomat.")]
    }
}
