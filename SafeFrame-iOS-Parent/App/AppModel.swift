import Foundation
import Observation
import SafeFrameParentKit
import SwiftUI

/// The parent app's single source of truth. Every screen reads `state`; every change goes through
/// one of the actions below: local state first (works offline), then the encrypted message to the
/// child's phone — or, in demo mode, to the simulated child.
@MainActor
@Observable
final class AppModel {
    enum Phase: Equatable { case welcome, ready }

    private(set) var phase: Phase = .welcome
    private(set) var state = ParentState()
    private(set) var isDemo = false
    /// The lock screen is up (PIN or Face ID needed).
    var locked = false
    /// The relay could not be reached in the last round.
    private(set) var offline = false
    private(set) var queued = 0
    /// A one-line message for the user, shown as a toast and cleared after a few seconds.
    var toast: String?
    /// A pairing link opened from the camera app (safeframe://pair?…); the pairing screen takes it.
    var pendingInvite: PairingInvite?
    /// A time request notification was tapped: the Today tab opens its sheet.
    var openRequestId: Int64?

    // Navigation (1.4.0): one tab bar, one navigation stack per tab, value-based links.
    var tab: AppTab = .today
    var todayPath: [Route] = []
    var locationPath: [Route] = []
    var protectionPath: [Route] = []
    var limitsPath: [Route] = []
    var settingsPath: [Route] = []

    @ObservationIgnored private var demo: DemoChild?
    @ObservationIgnored private var loop: Task<Void, Never>?
    @ObservationIgnored private var lastBackground: Date?
    @ObservationIgnored private let relay = RelayService.shared

    var lockEnabled: Bool {
        get { UserDefaults.standard.object(forKey: "lock_enabled") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "lock_enabled") }
    }

    var hasPin: Bool { isDemo ? false : PinVault.isSet }

    init() {
        // `-sfDemo YES` (CI screenshots) starts straight in the demo.
        if UserDefaults.standard.bool(forKey: "demo_active") || UserDefaults.standard.bool(forKey: "sfDemo") {
            startDemo(announce: false)
        } else if relay.isPaired {
            state = StateFile.load() ?? ParentState()
            phase = .ready
            locked = lockEnabled && PinVault.isSet
        }
        applyLaunchRoute()
    }

    /// Simulator screenshots (tools/screens/ios_screens.py): `-sfTab limits` opens a tab,
    /// `-sfPage allowedApps` pushes a page on it, `-sfLock YES` shows the lock screen.
    private func applyLaunchRoute() {
        let d = UserDefaults.standard
        if let t = d.string(forKey: "sfTab"), let tab = AppTab(launchName: t) { self.tab = tab }
        if let page = d.string(forKey: "sfPage"), let route = Route(rawValue: page) {
            switch route.tab {
            case .today: todayPath = [route]
            case .location: locationPath = [route]
            case .protection: protectionPath = [route]
            case .limits: limitsPath = [route]
            case .settings: settingsPath = [route]
            }
            tab = route.tab
        }
        if d.bool(forKey: "sfLock"), phase == .ready { locked = true }
    }

    /// Opens a page from anywhere (a card on "Ma" that leads to another tab).
    func open(_ route: Route) {
        tab = route.tab
        switch route.tab {
        case .today: todayPath = [route]
        case .location: locationPath = [route]
        case .protection: protectionPath = [route]
        case .limits: limitsPath = [route]
        case .settings: settingsPath = [route]
        }
    }

    var now: Int64 { Date().millis }
    var childName: String { state.childName.isEmpty ? "A gyerek" : state.childName }

    // MARK: Lifecycle

    func scenePhaseChanged(_ p: ScenePhase) {
        switch p {
        case .active:
            if let bg = lastBackground, Date().timeIntervalSince(bg) > 30, lockEnabled, hasPin, phase == .ready { locked = true }
            lastBackground = nil
            startLoop()
        case .background:
            lastBackground = Date()
            stopLoop()
            BackgroundRefresh.schedule()
        default:
            break
        }
    }

    private func startLoop() {
        guard phase == .ready, loop == nil else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                await self?.syncOnce()
                // The Android parent polls every 5 s while open; the demo child ticks every 3 s.
                let seconds: UInt64 = (self?.isDemo ?? false) ? 3 : 5
                try? await Task.sleep(nanoseconds: seconds * 1_000_000_000)
            }
        }
    }

    private func stopLoop() {
        loop?.cancel()
        loop = nil
    }

    /// One sync round: deliver the outbox, pull what the child's phone sent, apply it.
    func syncOnce() async {
        guard phase == .ready else { return }
        if isDemo {
            guard var d = demo else { return }
            let msgs = d.tick(now: now)
            demo = d
            apply(msgs)
            state.lastSyncAt = now
            return
        }
        helloIfDue()
        let collected = Collected()
        let result = await relay.pull { m in await collected.add(m) }
        switch result {
        case .ok:
            apply(await collected.all)
            state.lastSyncAt = now
            offline = false
            save()
        case .offline:
            offline = true
        case .unpaired:
            toast = "\(childName) telefonja már nincs párosítva ezzel az iPhone-nal."
            relay.forgetLocally()
            resetToWelcome()
        }
        queued = await relay.queued
    }

    private func apply(_ messages: [Incoming]) {
        guard !messages.isEmpty else { return }
        let t = now
        var effects: [ParentEffect] = []
        var s = state
        for m in messages { effects += ParentReducer.handle(m, state: &s, now: t) }
        state = s
        for case .pinUpdate(let r) in effects where !isDemo { PinVault.adopt(r) }
        Notifier.post(for: effects, state: state, now: t)
        if effects.contains(where: { if case .newRequest = $0 { return true } else { return false } }) { Haptics.notify() }
    }

    // MARK: Sending

    private func send(_ out: Outgoing?) {
        guard let out else { return }
        save()
        Haptics.tap()
        if isDemo {
            demo?.receive(out, now: now)
            Task { await syncOnce() }
            return
        }
        Task {
            await relay.send(out)
            queued = await relay.queued
        }
    }

    private func mutate(_ f: (inout ParentState) -> Outgoing?) {
        var s = state
        let out = f(&s)
        state = s
        send(out)
    }

    // MARK: Parent actions

    func answer(_ requestId: Int64, approve: Bool, minutes: Int? = nil) {
        mutate { ParentReducer.answer(requestId: requestId, approve: approve, granted: minutes, state: &$0) }
        Notifier.clearRequest(requestId)
        if approve { toast = "Elküldve: +\(state.requests.first { $0.id == requestId }?.grantedMinutes ?? minutes ?? 0) perc" }
    }

    func quick(_ a: WireCodec.QuickAction, minutes: Int? = nil) {
        let t = now
        mutate { ParentReducer.quick(a, minutes: minutes, state: &$0, now: t) }
        switch a {
        case .plus15: toast = "+15 perc \(childName) mai idejéhez"
        case .pauseNow: toast = "Szünet elküldve"
        case .pauseEnd: toast = "Szünet vége"
        case .bedtimeNow: toast = "Alvásidő elindítva"
        case .bedtimeEnd: toast = "Alvásidő vége"
        }
    }

    func updateLimits(_ l: Limits) {
        let t = now
        mutate { ParentReducer.updateLimits(l, state: &$0, now: t) }
    }

    func setChildName(_ name: String) {
        let clean = cleanChildName(name)
        guard !clean.isEmpty, clean != state.childName else { return }
        let t = now
        // The parent names the child; the name travels inside limits_update.
        mutate { s in
            s.childName = clean
            let limits = s.limits
            return ParentReducer.updateLimits(limits, state: &s, now: t)
        }
    }

    func updateAgreement(_ a: Agreement) {
        let t = now
        mutate { ParentReducer.updateAgreement(a, state: &$0, now: t) }
    }

    func confirmAgreement() {
        var a = state.agreement
        a.parentConfirmedAt = now
        updateAgreement(a)
    }

    func updateProtection(_ p: ScreenProtection) {
        let t = now
        mutate { ParentReducer.updateProtection(p, state: &$0, now: t) }
    }

    /// 1.3.0: the child phone's settings (nudges, vibration, debug), formerly in its parent mode.
    func updateChildSettings(_ c: ChildSettings) {
        guard !c.sameValues(state.childSettings) else { return }
        let t = now
        mutate { ParentReducer.updateChildSettings(c, state: &$0, now: t) }
    }

    /// 1.3.0: `parent_hello` after pairing and once a day, so the child's phone hides the settings
    /// this app now manages from its PIN area. Queued silently (no haptic, no toast).
    private func helloIfDue() {
        guard !isDemo, ParentReducer.helloDue(state, now: now) else { return }
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let out = ParentReducer.hello(versionName: version, state: &state, now: now)
        save()
        Task { await relay.send(out) }
    }

    func requestAppList() {
        send(ParentReducer.requestAppList(now: now))
        toast = "Applista frissítése kérve"
    }

    func markSignalsSeen() {
        guard state.unreadSignals() > 0 else { return }
        state.signalsSeenAt = now
        save()
    }

    /// "Előzmények törlése": this phone's list only.
    func clearSignals() {
        state.signals = []
        save()
    }

    func setNotify(_ n: NotifyPrefs) {
        state.notify = n
        save()
    }

    @discardableResult
    func addPlace(name: String, latitude: Double, longitude: Double, radius: Double) -> Bool {
        var s = state
        let ok = ParentReducer.addPlace(name: name, latitude: latitude, longitude: longitude, radiusM: radius, state: &s, now: now) != nil
        state = s
        save()
        return ok
    }

    func removePlace(_ id: String) {
        ParentReducer.removePlace(id: id, state: &state)
        save()
    }

    func changePin(_ pin: String) async {
        guard !isDemo else { toast = "Bemutató módban nincs PIN"; return }
        let r = await PinVault.set(pin)
        send(ParentReducer.pin(r))
        toast = "Új PIN elküldve \(childName) telefonjára is"
    }

    // MARK: Pairing

    /// `familyPin`: the PIN the parent just proved at pairing (relay 1.11.0). This iPhone keeps it as
    /// the family PIN (unless it already holds it) and sends its record, so every phone agrees.
    func paired(with secrets: FamilySecrets, familyPin: String? = nil) async {
        relay.savePairing(secrets)
        if let pin = familyPin, !pin.isEmpty {
            let current = PinVault.record
            let same = await Task.detached(priority: .userInitiated) { current?.matches(pin) ?? false }.value
            if !same {
                let r = await PinVault.set(pin)
                await relay.send(ParentReducer.pin(r))
            }
        }
        UserDefaults.standard.set(false, forKey: "demo_active")
        isDemo = false
        demo = nil
        state = ParentState()
        resetNavigation()
        phase = .ready
        locked = false
        save()
        Task { await Notifier.requestPermission() }
        // Ask for the app list at once, so the protection picker is filled when the parent opens it.
        send(ParentReducer.requestAppList(now: now))
        startLoop()
    }

    func unpair() async {
        stopLoop()
        if isDemo {
            exitDemo()
            return
        }
        await relay.eraseEverywhere()
        PinVault.wipe()
        resetToWelcome()
    }

    private func resetNavigation() {
        tab = .today
        todayPath = []; locationPath = []; protectionPath = []; limitsPath = []; settingsPath = []
    }

    private func resetToWelcome() {
        resetNavigation()
        stopLoop()
        StateFile.delete()
        state = ParentState()
        phase = .welcome
        locked = false
    }

    // MARK: Demo mode

    func startDemo(announce: Bool = true) {
        let t = now
        demo = DemoChild(now: t)
        state = DemoChild.initialParentState(now: t)
        isDemo = true
        phase = .ready
        locked = false
        UserDefaults.standard.set(true, forKey: "demo_active")
        if announce {
            toast = "Bemutató mód: \(DemoChild.childName) telefonja szimulálva"
            // Asked when it is useful (the demo child asks for time after 20 s), not on first launch.
            Task { await Notifier.requestPermission() }
        }
        startLoop()
    }

    func exitDemo() {
        resetNavigation()
        stopLoop()
        UserDefaults.standard.set(false, forKey: "demo_active")
        isDemo = false
        demo = nil
        if relay.isPaired {
            state = StateFile.load() ?? ParentState()
            phase = .ready
            startLoop()
        } else {
            state = ParentState()
            phase = .welcome
        }
    }

    /// Restarts the demo script from the beginning (before a new presentation).
    func restartDemo() { stopLoop(); startDemo() }

    func demoAskForTime() {
        guard var d = demo else { return }
        let m = d.askForTime(now: now)
        demo = d
        if m.isEmpty { toast = "Már van egy függő kérés" }
        apply(m)
    }

    func demoSOS() {
        guard var d = demo else { return }
        let m = d.sos(now: now)
        demo = d
        apply(m)
    }

    // MARK: Persistence

    private func save() {
        guard !isDemo, phase == .ready else { return }
        StateFile.save(state)
    }

    /// Background refresh: one round without UI.
    func backgroundRound() async {
        guard phase == .ready, !isDemo else { return }
        await syncOnce()
    }
}

/// Collects messages from the sync engine's callback (it is not MainActor).
private actor Collected {
    private var items: [Incoming] = []
    func add(_ m: Incoming) { items.append(m) }
    var all: [Incoming] { items }
}

/// ParentState as one JSON file in Application Support, protected until first unlock.
enum StateFile {
    static var url: URL { RelayService.supportDir.appendingPathComponent("parent_state.json") }

    static func load() -> ParentState? { (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(ParentState.self, from: $0) } }

    static func save(_ s: ParentState) {
        guard let data = try? JSONEncoder().encode(s) else { return }
        try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    static func delete() { try? FileManager.default.removeItem(at: url) }
}
