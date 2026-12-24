import Foundation
import Observation
import SafeFrameParentKit
import SwiftUI

/// The parent app's single source of truth. Every screen reads `state`; every change goes through
/// one of the actions below: local state first (works offline), then the encrypted message to the
/// child's phone — or, in demo mode, to the simulated child.
///
/// 1.5.0, several children (one family each): `state` is the selected child's; the others are
/// synced in the same round, notify, and wait in `others` / their state files until selected.
@MainActor
@Observable
final class AppModel {
    enum Phase: Equatable { case welcome, ready }

    /// One child in the switcher.
    struct Child: Identifiable, Equatable {
        let familyId: String
        let name: String
        var id: String { familyId }
    }

    private(set) var phase: Phase = .welcome
    private(set) var state = ParentState()
    /// The selected child's family (nil in demo mode and before pairing).
    private(set) var selectedFamilyId: String?
    /// Every child on this iPhone, in pairing order; one entry for a single-child iPhone.
    private(set) var children: [Child] = []
    /// Bumped when a pairing finished, so the pairing screen closes also when a child was added.
    private(set) var pairedAt: Int64 = 0
    /// Settings → "Gyerek hozzáadása" (or a pairing link opened while the app is set up).
    var addingChild = false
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
    /// 4.1.0 dispatcher demo (SIMULÁCIÓ – DEMÓ): a `safeframe://dispatcher` link opened from the
    /// camera app or a scan, waiting for the child pick and the confirmation sheet.
    var pendingDispatcherInvite: DispatcherInvite?

    // Navigation (1.4.0): one tab bar, one navigation stack per tab, value-based links.
    // 4.0.0: three tabs; protection and limits are pushed routes under Settings.
    var tab: AppTab = .today
    var todayPath: [Route] = []
    var locationPath: [Route] = []
    var settingsPath: [Route] = []
    /// 4.0 SOS 2.0: a notification was tapped; the Today tab opens that incident's detail.
    var openSosIncidentId: String?
    /// 4.0 SOS 2.0: this iPhone's position sharing for the child (opt-in, foreground-only).
    @ObservationIgnored let sosLocationSharing = SosLocationSharing()
    /// The SOS signal whose own position the Térkép tab is focused on (nil = the child's newest
    /// position). Set only from the SOS card, cleared on child switch, reset and widget deep links.
    private(set) var sosFocus: SosFocus?

    @ObservationIgnored private var demo: DemoChild?
    /// The states of the children not on screen, by family id (loaded from their files on demand).
    @ObservationIgnored private var others: [String: ParentState] = [:]
    /// A Google restore is adding the families: their backups exist already.
    @ObservationIgnored private var restoring = false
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
            let id = RelayService.household.active
            selectedFamilyId = id
            state = id.flatMap { StateFile.load(slot: slot($0)) } ?? ParentState()
            refreshChildren()
            phase = .ready
            locked = lockEnabled && PinVault.isSet
        }
        applyLaunchRoute()
        #if DEBUG
        // `-sfStage <name>` (simulator): one screen on the demo child's state (DebugStage).
        if let stage = DebugStage.current {
            if !isDemo { startDemo(announce: false) }
            stage.seed(&state, now: now)
        }
        #endif
        widgetsChanged()
    }

    /// Simulator screenshots (tools/screens/capture_ios_screenshots.py): `-sfTab today|location|settings`
    /// opens a tab, `-sfTab protection|ai|limits` opens that page under Beállítások (4.0.0),
    /// `-sfPage allowedApps` pushes a page, `-sfLock YES` shows the lock screen.
    private func applyLaunchRoute() {
        let d = UserDefaults.standard
        if let t = d.string(forKey: "sfTab") {
            if let tab = AppTab(launchName: t) { self.tab = tab }
            else if let route = Route(launchName: t) { open(route) }
        }
        if let page = d.string(forKey: "sfPage"), let route = Route(launchName: page) { open(route) }
        if d.bool(forKey: "sfLock"), phase == .ready { locked = true }
    }

    /// Opens a page from anywhere (a card on "Ma" that leads to another tab, a launch argument).
    func open(_ route: Route) {
        tab = route.tab
        switch route.tab {
        case .today: todayPath = route.launchPath
        case .location: locationPath = route.launchPath
        case .settings: settingsPath = route.launchPath
        }
    }

    /// The SOS card's map and its "Térképen" action: the Térkép tab focused on the signal's OWN
    /// coordinates — never silently on an unrelated current position. No-op without a valid fix.
    func focusSos(_ signal: SafetySignal) {
        guard let loc = SosMapRules.mapLocation(of: signal) else { return }
        sosFocus = SosFocus(signalId: signal.id, location: loc, atMillis: signal.atMillis)
        tab = .location
        locationPath = []
        Haptics.selection()
    }

    func clearSosFocus() { sosFocus = nil }

    /// The current time. A page that reads it is redrawn with `pulse`, so "3 perce", an ended pause and
    /// an expired request stay right even when no message arrives and without a connection.
    var now: Int64 { _ = pulse; return Date().millis }
    private var pulse = 0
    @ObservationIgnored private var lastPulse: Int64 = 0

    private func pulseIfDue() {
        let t = Date().millis
        guard abs(t - lastPulse) >= Self.quietSyncMs else { return }
        lastPulse = t
        pulse += 1
        widgetsChanged()
    }
    var childName: String { state.childName.isEmpty ? "A gyerek" : state.childName }

    // MARK: Children (1.5.0)

    private func slot(_ familyId: String) -> String { RelayService.household.slot(of: familyId) }

    /// A child's name for lists and notifications; "2. gyerek" until the parent names it.
    private func displayName(_ s: ParentState, index: Int) -> String {
        if !s.childName.isEmpty { return s.childName }
        return RelayService.families.count > 1 ? "\(index + 1). gyerek" : "A gyerek"
    }

    private func stateOf(_ familyId: String) -> ParentState {
        if familyId == selectedFamilyId { return state }
        if let s = others[familyId] { return s }
        let s = StateFile.load(slot: slot(familyId)) ?? ParentState()
        others[familyId] = s
        return s
    }

    private func refreshChildren() {
        let list = isDemo ? [] : RelayService.families.enumerated().map { i, f in
            Child(familyId: f.familyId, name: displayName(stateOf(f.familyId), index: i))
        }
        guard list != children else { return }
        children = list
        widgetsChanged()
    }

    var canAddChild: Bool { !isDemo && !RelayService.household.isFull }

    /// Shows another child: the tabs keep their place, the pushed pages close.
    func select(_ familyId: String) {
        guard !isDemo, familyId != selectedFamilyId, RelayService.secrets(for: familyId) != nil else { return }
        save()
        if let current = selectedFamilyId { others[current] = state }
        selectedFamilyId = familyId
        RelayService.selectedFamilyId = familyId
        state = others.removeValue(forKey: familyId) ?? StateFile.load(slot: slot(familyId)) ?? ParentState()
        todayPath = []; locationPath = []; settingsPath = []; sosFocus = nil; openSosIncidentId = nil
        Haptics.selection()
    }

    /// Removes the selected child from this iPhone. With no other parent in that family the child's
    /// phone leaves it too (as "Párosítás bontása" did); its backup goes. The last child: `unpair`.
    func removeChild(_ familyId: String) async -> Bool {
        guard !isDemo else { return false }
        if RelayService.families.count <= 1 { await unpair(); return true }
        guard let api = relay.api else { toast = "Nincs beállítva a SafeFrame szerver címe."; return false }
        let me = api.identity.deviceId
        do {
            let rows = (try await api.family(familyId)).array("members") as? [[String: Any]] ?? []
            let otherParent = rows.contains { ($0["role"] as? String) == "PARENT" && ($0["deviceId"] as? String) != me }
            if !otherParent {
                // 4.1.0: the simulated dispatcher never outlives the family's last parent here.
                if rows.contains(where: { ($0["role"] as? String) == DispatcherRules.roleDispatcher }) {
                    try? await api.removeDispatcher(familyId: familyId)
                }
                for r in rows where (r["role"] as? String) == "CHILD" {
                    if let id = r["deviceId"] as? String { try await api.removeMember(familyId: familyId, deviceId: id) }
                }
            }
            try await api.removeMember(familyId: familyId, deviceId: me)
        } catch let e as RelayError where e.status == 403 || e.status == 404 {
            // This iPhone is no longer in that family on the relay: forget it here too.
        } catch {
            toast = "Nem sikerült eltávolítani. Ellenőrizd az internetet, és próbáld újra."
            return false
        }
        if ParentAccount.shared.signedIn { try? await api.deleteBackup(familyId: familyId) }
        let name = displayName(stateOf(familyId), index: RelayService.families.firstIndex { $0.familyId == familyId } ?? 0)
        forgetChildLocally(familyId)
        toast = "\(name) eltávolítva erről az iPhone-ról"
        return true
    }

    /// Drops one child's family, state and outbox; the next child's files move up when the first goes.
    private func forgetChildLocally(_ familyId: String) {
        if sosLocationSharing.sharingFamilyId == familyId ||
           (sosLocationSharing.sharingFamilyId == nil && selectedFamilyId == familyId) {
            sosLocationSharing.stopSharing()
        }
        let h = RelayService.household
        let promoted = h.promoted(by: familyId)
        StateFile.delete(slot: h.slot(of: familyId))
        if let promoted { StateFile.move(from: h.slot(of: promoted), to: Household.primarySlot) }
        others.removeValue(forKey: familyId)
        relay.forgetFamily(familyId)
        if selectedFamilyId == familyId {
            let next = RelayService.household.active
            selectedFamilyId = next
            RelayService.selectedFamilyId = next
            state = next.flatMap { others.removeValue(forKey: $0) ?? StateFile.load(slot: slot($0)) } ?? ParentState()
            todayPath = []; locationPath = []; settingsPath = []; sosFocus = nil; openSosIncidentId = nil
        } else {
            save() // the selected child may just have become the first: its file is at its new place now
        }
        refreshChildren()
    }

    // MARK: Lifecycle

    func scenePhaseChanged(_ p: ScenePhase) {
        switch p {
        case .active:
            PinVault.forgetBiometry()
            if let bg = lastBackground, Date().timeIntervalSince(bg) > 30, lockEnabled, hasPin, phase == .ready { locked = true }
            lastBackground = nil
            startLoop()
            runPendingWidgetActions()
        case .background:
            lastBackground = Date()
            stopLoop()
            BackgroundRefresh.schedule()
            // The widgets and Live Activities show the newest state once the parent leaves the app.
            WidgetPublisher.shared.publishNow(widgetSnapshot())
            StateFile.flush()
        default:
            break
        }
    }

    private func startLoop() {
        guard phase == .ready, loop == nil else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                await self?.syncOnce()
                self?.pulseIfDue()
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
            widgetsChanged()
            return
        }
        var anyOffline = false
        let families = RelayService.families
        for (index, family) in families.enumerated() {
            let id = family.familyId
            guard phase == .ready, RelayService.secrets(for: id) != nil else { continue }
            helloIfDue(id)
            let collected = Collected()
            let result = await relay.pull(id) { m in await collected.add(m) }
            switch result {
            case .ok:
                let messages = await collected.all
                let kids = await relay.childMembers(id)
                syncRound(id) { s in
                    self.apply(messages, to: &s, familyId: id, index: index, multi: families.count > 1)
                    if kids >= 0 { s.familyChildren = kids }
                }
            case .offline:
                anyOffline = true
            case .unpaired:
                let name = displayName(stateOf(id), index: index)
                toast = "\(name) telefonja már nincs párosítva ezzel az iPhone-nal."
                if RelayService.families.count <= 1 {
                    relay.forgetLocally()
                    resetToWelcome()
                    return
                }
                forgetChildLocally(id)
            }
        }
        if offline != anyOffline { offline = anyOffline }
        refreshChildren()
        let waiting = await relay.queued
        if queued != waiting { queued = waiting }
    }

    /// How stale the "Frissítve" time may get while nothing else changes. It is shown in minutes.
    private static let quietSyncMs: Int64 = 30_000

    /// The end of one sync round for one child. 4.2.2: a round comes every 5 s and usually brings
    /// nothing; it used to redraw every page and write the state file each time. Now an empty round
    /// touches nothing until `quietSyncMs` has passed. `pulse` keeps the times on the pages right.
    private func syncRound(_ familyId: String, _ f: (inout ParentState) -> Void) {
        let before = stateOf(familyId)
        var after = before
        f(&after)
        let t = now
        if after == before, t - before.lastSyncAt < Self.quietSyncMs, t >= before.lastSyncAt { return }
        after.lastSyncAt = t
        update(familyId) { $0 = after }
    }

    /// Changes one child's state: the one on screen, or another child's (kept and saved to its file).
    private func update(_ familyId: String, _ f: (inout ParentState) -> Void) {
        if familyId == selectedFamilyId || isDemo {
            var s = state
            f(&s)
            state = s
            save()
        } else {
            var s = stateOf(familyId)
            f(&s)
            others[familyId] = s
            StateFile.save(s, slot: slot(familyId))
            widgetsChanged()
        }
    }

    private func apply(_ messages: [Incoming]) {
        var s = state
        apply(messages, to: &s, familyId: nil, index: 0, multi: false)
        state = s
    }

    private func apply(_ messages: [Incoming], to s: inout ParentState, familyId: String?, index: Int, multi: Bool) {
        guard !messages.isEmpty else { return }
        let t = now
        // Keep the pre-batch value for notification dedupe. The reducer mutates s before the
        // notifier runs; using only that post-batch state lets the two halves of one dual-send
        // suppress each other (and can suppress both alerts).
        let stateBeforeBatch = s
        var effects: [ParentEffect] = []
        for m in messages { effects += ParentReducer.handle(m, state: &s, now: t) }
        for case .pinUpdate(let r) in effects where !isDemo { PinVault.adopt(r) }
        // 4.0 SOS 2.0: when the child resolves an incident, this phone stops sharing its position
        // and clears the incident's delivered notifications.
        for case .sosIncidentResolved(let incidentId) in effects {
            sosIncidentDidResolve(incidentId: incidentId)
            Notifier.clearSosIncident(incidentId)
        }
        Notifier.post(for: effects, state: s, stateBeforeBatch: stateBeforeBatch,
                      name: displayName(s, index: index), familyId: multi ? familyId : nil, now: t)
        if effects.contains(where: { if case .newRequest = $0 { return true } else { return false } }) { Haptics.notify() }
    }

    // MARK: Sending

    private func send(_ out: Outgoing?) {
        guard let out else { return }
        sendAll([out])
    }

    private func sendAll(_ messages: [Outgoing]) {
        guard !messages.isEmpty else { return }
        save()
        Haptics.tap()
        if isDemo {
            for out in messages { demo?.receive(out, now: now) }
            Task { await syncOnce() }
            return
        }
        guard let id = selectedFamilyId else { return }
        Task {
            for out in messages { await relay.send(out, to: id) }
            queued = await relay.queued
        }
    }

    private func mutate(_ f: (inout ParentState) -> Outgoing?) {
        var s = state
        let out = f(&s)
        state = s
        send(out)
    }

    private func mutateAll(_ f: (inout ParentState) -> [Outgoing]) {
        var s = state
        let out = f(&s)
        state = s
        sendAll(out)
    }

    /// The same for a child that is not on screen (an answer from a notification).
    private func mutateAll(in familyId: String, _ f: (inout ParentState) -> [Outgoing]) {
        guard familyId != selectedFamilyId, !isDemo, RelayService.secrets(for: familyId) != nil else { mutateAll(f); return }
        var out: [Outgoing] = []
        update(familyId) { out = f(&$0) }
        guard !out.isEmpty else { return }
        Haptics.tap()
        Task {
            for m in out { await relay.send(m, to: familyId) }
            queued = await relay.queued
        }
    }

    // MARK: Parent actions

    /// `familyId`: the child the request came from (a notification); nil = the one on screen.
    func answer(_ requestId: Int64, approve: Bool, minutes: Int? = nil, note: String? = nil, familyId: String? = nil) {
        let t = now
        let elsewhere = familyId.flatMap { $0 != selectedFamilyId && !isDemo ? $0 : nil }
        var emitted = false
        let run: (inout ParentState) -> [Outgoing] = { s in
            let out = ParentReducer.answerAll(requestId: requestId, approve: approve, granted: minutes, note: note, state: &s, now: t)
            emitted = !out.isEmpty
            return out
        }
        if let elsewhere {
            mutateAll(in: elsewhere, run)
        } else {
            mutateAll(run)
        }
        guard emitted else { return }
        Notifier.clearRequest(requestId)
        let requests = elsewhere.map { stateOf($0).requests } ?? state.requests
        let req = requests.first { $0.id == requestId }
        if approve {
            if req?.isProtectionPause == true {
                toast = "Szünet jóváhagyva – a védelem kikapcsol"
            } else {
                toast = "Elküldve: +\(req?.grantedMinutes ?? minutes ?? 0) perc"
            }
        }
    }

    /// A notification was tapped: show that child, then the request.
    func openRequest(_ requestId: Int64, familyId: String?) {
        if let familyId { select(familyId) }
        openRequestId = requestId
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

    /// Widgets / Control Center: a quick action for any child, not only the one on screen.
    func quick(_ a: WireCodec.QuickAction, minutes: Int? = nil, familyId: String?) {
        guard let familyId, familyId != selectedFamilyId, !isDemo, RelayService.secrets(for: familyId) != nil else {
            quick(a, minutes: minutes)
            return
        }
        let t = now
        mutateAll(in: familyId) { [ParentReducer.quick(a, minutes: minutes, state: &$0, now: t)] }
        if a == .plus15 {
            let index = RelayService.families.firstIndex { $0.familyId == familyId } ?? 0
            toast = "+15 perc \(displayName(stateOf(familyId), index: index)) mai idejéhez"
        }
    }

    func updateLimits(_ l: Limits) {
        let t = now
        mutate { ParentReducer.updateLimits(l, state: &$0, now: t) }
    }

    /// Edits limits for a specific child (`familyId`), so a debounced picker flush after switching
    /// children still targets the originating child and never overwrites the newly selected one.
    func editLimits(for familyId: String?, _ f: (inout Limits) -> Void) {
        let t = now
        if let familyId, familyId != selectedFamilyId, !isDemo {
            guard RelayService.secrets(for: familyId) != nil else { return }
            mutateAll(in: familyId) { s in
                var l = s.limits
                f(&l)
                guard l != s.limits else { return [] }
                return [ParentReducer.updateLimits(l, state: &s, now: t)]
            }
            return
        }
        var l = state.limits
        f(&l)
        guard l != state.limits else { return }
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

    func updateProtection(_ p: ScreenProtection) {
        let t = now
        mutate { ParentReducer.updateProtection(p, state: &$0, now: t) }
    }

    /// Mirrors Android `FamilyActions.resumeAllProtection`: restores AI screen protection, keyboard
    /// warnings, and pre-pause limits in one action, clearing `protectionPauseActive`.
    func resumeAllProtection() {
        let t = now
        mutateAll { ParentReducer.resumeAllProtection(state: &$0, now: t) }
    }

    /// 1.3.0: the child phone's settings (nudges, vibration, debug), formerly in its parent mode.
    func updateChildSettings(_ c: ChildSettings) {
        guard !c.sameValues(state.childSettings) else { return }
        let t = now
        mutate { ParentReducer.updateChildSettings(c, state: &$0, now: t) }
    }

    /// 1.3.0: `parent_hello` after pairing and once a day, so the child's phone hides the settings
    /// this app now manages from its PIN area. Queued silently (no haptic, no toast).
    private func helloIfDue(_ familyId: String) {
        guard !isDemo, ParentReducer.helloDue(stateOf(familyId), now: now) else { return }
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let build = Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") ?? 0
        let t = now
        var out: Outgoing?
        update(familyId) { out = ParentReducer.hello(versionName: version, versionCode: build, state: &$0, now: t) }
        guard let out else { return }
        Task { await relay.send(out, to: familyId) }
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

    // MARK: SOS 2.0 (4.0)

    /// The display alias this parent sends with SOS responses, claims and chat messages.
    /// Optional; cleaned by `SosRules.cleanAlias` (max 30 chars, no control characters).
    /// Since the parent onboarding this is the parent's own name, kept in `ParentProfile`
    /// (which migrates the old `sos_parent_alias` value on first load).
    var sosParentAlias: String? {
        get { let name = ParentProfile.shared.name; return name.isEmpty ? nil : name }
        set { ParentProfile.shared.saveName(newValue ?? "") }
    }

    /// This iPhone's device id as the family sees it (the `senderId` of my own SOS events).
    var myDeviceId: String { isDemo ? "demo-parent-device" : (relay.identity?.deviceId ?? "") }

    /// Responds to an incident (SEEN / CAN_GO / CANNOT_GO / GOING). Latest response per parent wins.
    /// Fail closed: unknown or inactive incident sends nothing and applies nothing locally.
    func sosRespond(incidentId: String, response: SosResponse) {
        guard state.sosIncidents.contains(where: { $0.incident.id == incidentId && $0.incident.isActive }) else {
            toast = "Ez az SOS esemény már nem aktív."
            return
        }
        let t = now
        let eventId = UUID().uuidString.lowercased()
        let alias = sosParentAlias
        let senderId = myDeviceId
        guard !senderId.isEmpty else { return }
        mutate { s in
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == incidentId }),
                  s.sosIncidents[idx].incident.isActive,
                  let out = ParentReducer.sosRespond(incidentId: incidentId, response: response, alias: alias,
                                                     eventId: eventId, now: t, state: s)
            else { return nil }
            let ev = SosResponseEvent(id: eventId, incidentId: incidentId, senderId: senderId,
                                      senderAlias: alias, response: response, atMillis: t)
            if let next = SosRules.applyResponse(s.sosIncidents[idx].responses, ev) {
                s.sosIncidents[idx].responses = next
            }
            return out
        }
    }

    /// Claims the primary responder role (PENDING only). 4.0 hardening: parents cannot hand off
    /// or take over — only the child's `sos_primary_accept` marks a claim ACCEPTED. The reducer
    /// Outgoing is obtained first; the optimistic local PENDING claim is applied only when the
    /// outgoing is non-nil and the incident is active. Unknown/inactive incidents fail closed:
    /// nothing is sent and nothing is applied locally.
    func sosClaimPrimary(incidentId: String) {
        let t = now
        let claimId = UUID().uuidString.lowercased()
        let alias = sosParentAlias
        let senderId = myDeviceId
        guard !senderId.isEmpty else { return }

        // Fail closed: unknown or inactive incident → nothing sent, nothing applied.
        guard state.sosIncidents.contains(where: { $0.incident.id == incidentId && $0.incident.isActive })
        else {
            toast = "Ez az SOS esemény már nem aktív."
            return
        }

        mutate { s in
            // Re-check inside the mutation (defense in depth).
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == incidentId }),
                  s.sosIncidents[idx].incident.isActive
            else { return nil }

            // Obtain the reducer Outgoing first — nil means the claim must not be sent or applied.
            guard let out = ParentReducer.sosClaimPrimary(incidentId: incidentId, alias: alias,
                                                           claimId: claimId, now: t)
            else { return nil }

            // Apply the optimistic PENDING claim locally only because the outgoing is non-nil.
            // No supersedesId: parents cannot hand off or take over (4.0 hardening).
            let claim = SosPrimaryClaim(id: claimId, incidentId: incidentId, claimantId: senderId,
                                        claimantAlias: alias, claimedAt: t)
            if let next = SosRules.applyPrimaryClaim(s.sosIncidents[idx].primaryClaims, claim) {
                s.sosIncidents[idx].primaryClaims = next
            }
            return out
        }
        Haptics.notify()
    }

    /// Sends an incident chat message. Quick replies always work; free text only when THIS
    /// incident creator's authenticated latest heartbeat announced `sos2_free_text`. Another
    /// child's cap never authorizes it. The capability is checked here, not just by hiding the
    /// button — a hidden button is not a security boundary.
    func sosSendChat(incidentId: String, kind: SosChatKind, text: String) {
        guard state.sosIncidents.contains(where: { $0.incident.id == incidentId && $0.incident.isActive }) else {
            toast = "Ez az SOS esemény már nem aktív."
            return
        }
        if kind == .freeText {
            let allowed = state.sosIncidents.first(where: { $0.incident.id == incidentId }).map {
                $0.incident.isActive &&
                !$0.incident.createdBy.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                state.sosFreeTextChildIds.contains($0.incident.createdBy) &&
                (state.sosFreeTextHeartbeatAt[$0.incident.createdBy] ?? 0) > 0 &&
                (state.sosFreeTextHeartbeatAt[$0.incident.createdBy] ?? 0) <= now
            } ?? false
            if !allowed {
                toast = "A szabad szöveges üzenet nincs engedélyezve \(childName) telefonján."
                return
            }
        }
        let t = now
        let messageId = UUID().uuidString.lowercased()
        let alias = sosParentAlias
        let senderId = myDeviceId
        guard !senderId.isEmpty else { return }
        mutate { s in
            // The reducer re-checks the active incident and creator capability itself (defense in
            // depth); the app layer check above only gives the honest toast. Local echo (the
            // optimistic apply below) is preserved and only runs when the outgoing is non-nil.
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == incidentId }),
                  s.sosIncidents[idx].incident.isActive,
                  let out = ParentReducer.sosChat(incidentId: incidentId, kind: kind, text: text,
                                                  alias: alias, messageId: messageId, now: t, state: s)
            else { return nil }
            let cleanText: String
            switch kind {
            case .quickReply: cleanText = text
            case .freeText: cleanText = SosRules.cleanFreeText(text) ?? text
            }
            let msg = SosChatMessage(id: messageId, incidentId: incidentId, senderId: senderId,
                                     senderAlias: alias, kind: kind, text: cleanText, atMillis: t)
            if let next = SosRules.applyChat(s.sosIncidents[idx].chat, msg,
                                             incidentActive: s.sosIncidents[idx].incident.isActive) {
                s.sosIncidents[idx].chat = next
            }
            return out
        }
    }

    /// Shares this iPhone's position with the child's phone for one active incident.
    /// Called by `SosLocationSharing` after the parent opted in and a fix arrived.
    /// Expiring (30 min default, never more than `SosLocationShare.maxTtlMs`), latest-only.
    /// Fail closed (mirrors Android `FamilyMessageBuilders.sosShareLocation`): an unknown or
    /// inactive incident sends nothing and applies nothing locally. `familyId` binds the share to
    /// the originating child so switching children mid-fix still delivers to the right family.
    func sosShareLocation(incidentId: String, latitude: Double, longitude: Double, accuracy: Double, familyId: String? = nil) {
        let t = now
        let shareId = UUID().uuidString.lowercased()
        let senderId = myDeviceId
        guard !senderId.isEmpty else { return }
        let ttl = min(SosLocationShare.maxTtlMs, 30 * 60_000)
        let expiresAt = t + ttl
        let targetFamilyId = familyId ?? selectedFamilyId
        if !isDemo, let targetFamilyId, RelayService.secrets(for: targetFamilyId) == nil { return }
        let elsewhere = targetFamilyId.flatMap { $0 != selectedFamilyId && !isDemo ? $0 : nil }
        let targetState = elsewhere.map(stateOf) ?? state
        // Fail closed before mutating: unknown or inactive incident → nothing sent, nothing applied.
        guard targetState.sosIncidents.contains(where: { $0.incident.id == incidentId && $0.incident.isActive })
        else {
            toast = "Ez az SOS esemény már nem aktív."
            return
        }
        let targetName: String = {
            if let elsewhere {
                let idx = RelayService.families.firstIndex { $0.familyId == elsewhere } ?? 0
                return displayName(stateOf(elsewhere), index: idx)
            }
            return childName
        }()
        var sent = false
        let apply: (inout ParentState) -> [Outgoing] = { s in
            // Re-check inside the mutation (defense in depth).
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == incidentId }),
                  s.sosIncidents[idx].incident.isActive
            else { return [] }
            // The reducer validates coordinates and expiry itself; nil means fail closed.
            guard let out = ParentReducer.sosShareLocation(incidentId: incidentId, latitude: latitude,
                                                           longitude: longitude, accuracy: accuracy,
                                                           atMillis: t, expiresAt: expiresAt, shareId: shareId,
                                                           now: t, state: s)
            else { return [] }
            let share = SosLocationShare(id: shareId, incidentId: incidentId, senderId: senderId,
                                         latitude: latitude, longitude: longitude, accuracy: accuracy,
                                         atMillis: t, expiresAt: expiresAt)
            if let next = SosRules.applyLocationShare(s.sosIncidents[idx].locationShares, share,
                                                      now: t, incidentActive: true) {
                s.sosIncidents[idx].locationShares = next
            }
            sent = true
            return [out]
        }
        if let elsewhere {
            mutateAll(in: elsewhere, apply)
        } else {
            mutateAll(apply)
        }
        if sent {
            toast = "Egyszeri helyzeted megosztva \(targetName) telefonjával · 30 percig érvényes, nem frissül magától"
        } else {
            toast = "A helyzet megosztása megtagadva: érvénytelen adat vagy már nem aktív esemény."
        }
    }

    /// Opts out of location sharing for the current incident. The child keeps the last share until
    /// it expires; no new fixes are sent. Also called automatically when the incident resolves.
    func sosStopLocationSharing() {
        sosLocationSharing.stopSharing()
    }

    /// Call when an incident resolves (from the sync effect): stops this phone's location sharing.
    func sosIncidentDidResolve(incidentId: String) {
        sosLocationSharing.incidentResolved(incidentId: incidentId)
    }

    /// A notification was tapped: show that incident's detail on the Today tab.
    func openSosIncident(_ incidentId: String, familyId: String?) {
        if let familyId { select(familyId) }
        openSosIncidentId = incidentId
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

    /// The family PIN is the household's: every child's phone gets it.
    func changePin(_ pin: String) async {
        guard !isDemo else { toast = "Bemutató módban nincs PIN"; return }
        let r = await PinVault.set(pin)
        save()
        Haptics.tap()
        for f in RelayService.families { await relay.send(ParentReducer.pin(r), to: f.familyId) }
        queued = await relay.queued
        toast = RelayService.families.count > 1 ? "Új PIN elküldve minden gyerek telefonjára" : "Új PIN elküldve \(childName) telefonjára is"
    }

    // MARK: Pairing

    /// `familyPin`: the PIN the parent just proved at pairing (relay 1.11.0). This iPhone keeps it as
    /// the family PIN (unless it already holds it) and sends its record, so every phone agrees.
    func paired(with secrets: FamilySecrets, familyPin: String? = nil) async {
        pairedAt = now
        // 1.5.0: this iPhone already has a child: the new one is added next to it, with its own family.
        if !isDemo, phase == .ready, relay.isPaired, RelayService.secrets(for: secrets.familyId) == nil {
            addChild(secrets)
            return
        }
        relay.addFamily(secrets)
        if let pin = familyPin, !pin.isEmpty {
            let current = PinVault.record
            let same = await Task.detached(priority: .userInitiated) { current?.matches(pin) ?? false }.value
            if !same {
                let r = await PinVault.set(pin)
                await relay.send(ParentReducer.pin(r), to: secrets.familyId)
            }
        }
        UserDefaults.standard.set(false, forKey: "demo_active")
        isDemo = false
        demo = nil
        selectedFamilyId = secrets.familyId
        others = [:]
        state = StateFile.load(slot: slot(secrets.familyId)) ?? ParentState()
        refreshChildren()
        resetNavigation()
        phase = .ready
        locked = false
        save()
        Task { await Notifier.requestPermission() }
        // Ask for the app list at once, so the protection picker is filled when the parent opens it.
        send(ParentReducer.requestAppList(now: now))
        startLoop()
    }

    /// Another child, paired (or restored) while one is already here: its own family and state,
    /// starting from this iPhone's settings; the family PIN is already the same (the pairing proved it).
    private func addChild(_ secrets: FamilySecrets) {
        save()
        if let current = selectedFamilyId { others[current] = state }
        let base = state
        relay.addFamily(secrets)
        selectedFamilyId = secrets.familyId
        state = ParentState.forNewChild(from: base)
        save()
        refreshChildren()
        resetNavigation()
        if !restoring { Task { await ParentAccount.shared.backupNewFamily(secrets) } }
        send(ParentReducer.requestAppList(now: now))
        toast = "Új gyerek hozzáadva. Add meg a nevét a Beállításokban."
    }

    /// Restore from the Google backup (1.5.0): the families the code opened and the relay admitted,
    /// oldest first. The first becomes this iPhone's first child.
    func restored(_ families: [FamilySecrets]) async {
        restoring = true
        defer { restoring = false }
        for f in families { await paired(with: f) }
        if families.count > 1, let first = families.first { select(first.familyId) }
        toast = families.count > 1 ? "\(families.count) gyerek visszaállítva" : "A család visszaállítva"
    }

    func unpair() async {
        stopLoop()
        sosLocationSharing.stopSharing()
        if isDemo {
            // Merely leaving the demo: the profile (and any real pairing) stays untouched.
            exitDemo()
            return
        }
        await removeInvitedDispatchersIfLastParent()
        await relay.eraseEverywhere()
        PinVault.wipe()
        ParentAccount.shared.forgetLocally()
        ParentProfile.shared.reset()
        resetToWelcome()
    }

    private func resetNavigation() {
        tab = .today
        todayPath = []; locationPath = []; settingsPath = []; sosFocus = nil; openSosIncidentId = nil
    }

    private func resetToWelcome() {
        resetNavigation()
        stopLoop()
        sosLocationSharing.stopSharing()
        StateFile.deleteAll()
        others = [:]
        selectedFamilyId = nil
        children = []
        state = ParentState()
        phase = .welcome
        locked = false
        widgetsChanged()
    }

    // MARK: Dispatcher demo (4.1.0, docs/PAIRING_PROTOCOL.md §11a — SIMULÁCIÓ – DEMÓ)

    /// Local http dashboards (localhost, 127.0.0.1, 10.0.2.2) only in debug builds.
    static var allowLocalDispatcherHttp: Bool {
        #if DEBUG
        return true
        #else
        return false
        #endif
    }

    func parseDispatcherLink(_ text: String) -> Result<DispatcherInvite, DispatcherInvite.ParseError> {
        DispatcherInvite.parse(text, now: now, allowLocalHttp: Self.allowLocalDispatcherHttp)
    }

    static func dispatcherLinkMessage(_ e: DispatcherInvite.ParseError) -> String {
        switch e {
        case .notDispatcherLink: return "Ez nem diszpécser-meghívó."
        case .expired: return "A diszpécser-meghívó lejárt. Kérj újat a diszpécser felületén."
        case .insecureBaseUrl: return "A meghívó nem biztonságos (https) címre mutat, ezért nem használható."
        case .badField: return "A diszpécser-meghívó hiányos vagy sérült."
        }
    }

    /// The app's URL handling and the Beállítások scanner both end here.
    func openDispatcherLink(_ text: String) {
        guard phase == .ready, !isDemo, !RelayService.families.isEmpty else {
            toast = isDemo ? "Bemutató módban a diszpécser nem hívható meg." : "Előbb párosítsd a gyerek telefonját."
            return
        }
        switch parseDispatcherLink(text) {
        case .success(let invite): pendingDispatcherInvite = invite
        case .failure(let e): toast = Self.dispatcherLinkMessage(e); Haptics.warn()
        }
    }

    /// The dispatcher this iPhone invited into a child's family, if any.
    func dispatcherLink(for familyId: String?) -> DispatcherLink? {
        #if DEBUG
        if DebugStage.current != nil { return state.dispatcherLink }
        #endif
        guard let familyId else { return isDemo ? nil : state.dispatcherLink }
        return stateOf(familyId).dispatcherLink
    }

    func childDisplayName(_ familyId: String) -> String {
        #if DEBUG
        if DebugStage.current != nil { return childName }
        #endif
        return displayName(stateOf(familyId), index: RelayService.families.firstIndex { $0.familyId == familyId } ?? 0)
    }

    enum DispatcherInviteOutcome: Equatable {
        case invited(String)
        case dispatcherExists
        case failed(String)
    }

    /// §11a steps 3–6: relay member first, then the dashboard join; a failed join removes the
    /// member again (DispatcherInviteFlow).
    func inviteDispatcher(_ invite: DispatcherInvite, familyId: String) async -> DispatcherInviteOutcome {
        guard !isDemo, let api = relay.api, let secrets = RelayService.secrets(for: familyId) else {
            return .failed("Nincs beállítva a SafeFrame szerver, vagy ez a gyerek már nincs ezen az iPhone-on.")
        }
        do {
            let link = try await DispatcherInviteFlow.run(invite: invite, family: secrets, childName: stateOf(familyId).childName,
                                                          api: api, bridge: DispatcherBridgeClient(), now: now)
            update(familyId) { $0.dispatcherLink = link }
            Haptics.notify()
            return .invited(link.dispatcherName)
        } catch let e as DispatcherInviteError {
            Haptics.warn()
            switch e {
            case .dispatcherExists: return .dispatcherExists
            case .expired: return .failed(Self.dispatcherLinkMessage(.expired))
            case .relay(let code):
                switch code {
                case "not_found": return .failed("A SafeFrame szerver még nem ismeri a diszpécser funkciót (relay 1.20.0 kell).")
                case "unknown_device": return .failed("A diszpécser eszköze nincs regisztrálva a SafeFrame szerveren.")
                default: return .failed("A SafeFrame szerver nem engedte a meghívást (\(code)).")
                }
            case .join(let code):
                return .failed("A diszpécser felülete nem fogadta a meghívást (\(code)). A diszpécsert eltávolítottuk a családból; kérj új meghívót.")
            }
        } catch {
            Haptics.warn()
            return .failed("Nem sikerült a meghívás. Ellenőrizd az internetet, és próbáld újra.")
        }
    }

    /// Settings → the child → "Diszpécser eltávolítása", or before a new invite after `409`.
    @discardableResult
    func removeDispatcher(familyId: String, announce: Bool = true) async -> Bool {
        guard !isDemo, let api = relay.api else { return false }
        do {
            try await api.removeDispatcher(familyId: familyId)
        } catch let e as RelayError where e.status == 404 {
            // Already gone on the relay: forget it here too.
        } catch {
            toast = "Nem sikerült eltávolítani a diszpécsert. Ellenőrizd az internetet, és próbáld újra."
            return false
        }
        update(familyId) { $0.dispatcherLink = nil }
        if announce { toast = "Diszpécser eltávolítva" }
        return true
    }

    /// Unpair: a dispatcher this iPhone invited leaves the families where no other parent stays.
    private func removeInvitedDispatchersIfLastParent() async {
        guard let api = relay.api else { return }
        let me = api.identity.deviceId
        for f in RelayService.families where stateOf(f.familyId).dispatcherLink != nil {
            guard let rows = try? (await api.family(f.familyId)).array("members") as? [[String: Any]] else { continue }
            let otherParent = rows.contains { ($0["role"] as? String) == "PARENT" && ($0["deviceId"] as? String) != me }
            if !otherParent { try? await api.removeDispatcher(familyId: f.familyId) }
        }
    }

    /// Answers the simulated dispatcher in an incident's dispatcher chat (≤ 280 characters).
    func dispatcherReply(incidentId: String, text: String) {
        let t = now
        let messageId = UUID().uuidString.lowercased()
        let name = sosParentAlias ?? "Szülő"
        mutate { s in
            ParentReducer.dispatcherChatReply(incidentId: incidentId, message: text, senderName: name,
                                              messageId: messageId, now: t, state: &s)
        }
    }

    // MARK: Demo mode

    func startDemo(announce: Bool = true) {
        let t = now
        demo = DemoChild(now: t)
        state = DemoChild.initialParentState(now: t)
        isDemo = true
        selectedFamilyId = nil
        others = [:]
        children = []
        phase = .ready
        locked = false
        UserDefaults.standard.set(true, forKey: "demo_active")
        widgetsChanged()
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
        sosLocationSharing.stopSharing()
        UserDefaults.standard.set(false, forKey: "demo_active")
        isDemo = false
        demo = nil
        if relay.isPaired {
            let id = RelayService.household.active
            selectedFamilyId = id
            others = [:]
            state = id.flatMap { StateFile.load(slot: slot($0)) } ?? ParentState()
            refreshChildren()
            phase = .ready
            startLoop()
        } else {
            state = ParentState()
            phase = .welcome
        }
        widgetsChanged()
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
        widgetsChanged()
        guard !isDemo, phase == .ready, let id = selectedFamilyId else { return }
        StateFile.save(state, slot: slot(id))
    }

    /// Background refresh: one round without UI.
    func backgroundRound() async {
        guard phase == .ready, !isDemo else { return }
        runPendingWidgetActions()
        await syncOnce()
        WidgetPublisher.shared.publishNow(widgetSnapshot())
        StateFile.flush()
    }

    // MARK: Widgets (Widgets/, App/Services/WidgetBridge.swift)

    /// Every child in the household order, as the widgets show them. No keys, no coordinates.
    func widgetSnapshot() -> WidgetSnapshot {
        let t = now
        if isDemo {
            return WidgetSnapshotBuilder.build([.init(id: WidgetSnapshot.demoChildId, name: childName, state: state)], paired: true, demo: true, now: t)
        }
        guard phase == .ready else { return .empty(now: t) }
        let inputs = RelayService.families.enumerated().map { i, f in
            let s = stateOf(f.familyId)
            return WidgetSnapshotBuilder.Input(id: f.familyId, name: displayName(s, index: i), state: s)
        }
        return WidgetSnapshotBuilder.build(inputs, paired: true, demo: false, now: t)
    }

    private func widgetsChanged() {
        WidgetPublisher.shared.schedule { [weak self] in self?.widgetSnapshot() ?? .empty(now: Date().millis) }
    }

    /// The family a widget's child id means: nil = the one on screen (demo, or no id = the first child).
    private func widgetFamily(_ childId: String?) -> (ok: Bool, familyId: String?) {
        if isDemo { return (childId == nil || childId == WidgetSnapshot.demoChildId, nil) }
        guard let id = childId ?? RelayService.household.primary else { return (false, nil) }
        return (RelayService.secrets(for: id) != nil, id)
    }

    /// A widget, Live Activity or Control Center button (`AnswerRequestIntent`, `AddFifteenMinutesIntent`),
    /// run here in the app's process with the same `answer` / `quick` as the "Ma" screen. Waits a few
    /// seconds for the outbox to reach the relay: the app may have been launched just for this.
    func performWidgetAction(_ action: WidgetAction) async {
        guard phase == .ready else { return }
        switch action {
        case .answer(let childId, let requestId, let approve, let minutes, let note):
            let target = widgetFamily(childId)
            guard target.ok else { return }
            // Already answered (here, on another parent's phone, or expired): nothing to send.
            let s = target.familyId.map(stateOf) ?? state
            guard s.requests.contains(where: { $0.id == requestId && $0.isOpen(now: now) }) else { return }
            answer(requestId, approve: approve, minutes: minutes, note: note, familyId: target.familyId)
        case .plus15(let childId):
            let target = widgetFamily(childId)
            guard target.ok else { return }
            quick(.plus15, familyId: target.familyId)
        }
        await deliverOutbox()
        WidgetPublisher.shared.publishNow(widgetSnapshot())
        StateFile.flush()
    }

    /// Actions a widget queued while the app could not take them (WidgetSharedStore.enqueue).
    private func runPendingWidgetActions() {
        let actions = WidgetSharedStore.drainPending(now: now)
        guard !actions.isEmpty else { return }
        Task { for a in actions { await performWidgetAction(a) } }
    }

    private func deliverOutbox() async {
        if isDemo { await syncOnce(); return }
        for _ in 0..<12 {
            try? await Task.sleep(nanoseconds: 500_000_000)
            queued = await relay.queued
            if queued == 0 { return }
        }
    }
}

/// 4.0.0: the SOS signal the Térkép tab is focused on. `location` is the fix embedded in that
/// signal — the map never substitutes the child's current position for it.
struct SosFocus: Equatable {
    let signalId: String
    let location: ChildLocation
    /// When the SOS itself was sent (the fix inside it may be older).
    let atMillis: Int64
}

/// The SOS map selection, as pure functions so it is unit-testable without any UI (4.0.0). The rule
/// is honesty: an SOS map shows the signal's own embedded fix, labelled with its own freshness,
/// and never a position from somewhere else.
enum SosMapRules {
    /// An SOS card stays up for an hour (as on "Ma" since 1.6.0).
    static let windowMs: Int64 = 3_600_000
    /// A position older than this is called stale (as on the map since 1.4.0).
    static let staleMs: Int64 = 15 * 60_000

    /// The newest SOS inside the window, with or without a position (the card shows either).
    static func newestSos(in s: ParentState, now: Int64) -> SafetySignal? {
        s.signals.filter { $0.category == .sos && now - $0.atMillis < windowMs }.max { $0.atMillis < $1.atMillis }
    }

    /// The position an SOS map shows: the signal's own embedded fix, only when it is valid.
    static func mapLocation(of signal: SafetySignal) -> ChildLocation? {
        guard let l = signal.location, l.isValid else { return nil }
        return l
    }

    static func isStale(_ location: ChildLocation, now: Int64) -> Bool {
        now - location.atMillis > staleMs
    }
}

/// Collects messages from the sync engine's callback (it is not MainActor).
private actor Collected {
    private var items: [Incoming] = []
    func add(_ m: Incoming) { items.append(m) }
    var all: [Incoming] { items }
}

/// ParentState as one JSON file per child in Application Support, protected until first unlock:
/// `parent_state.json` for the first child (as in 1.4.0), `parent_state@<familyId>.json` for the others.
///
/// 4.2.2: encoding and writing happen on one serial queue, off the main thread; everything that reads,
/// moves or deletes a file goes through the same queue, so it sees every earlier save. `flush` waits
/// for the saves before iOS may suspend the app.
enum StateFile {
    private static let queue = DispatchQueue(label: "com.childsafety.parent.state", qos: .utility)

    static func flush() { queue.sync {} }

    static func url(slot: String) -> URL {
        RelayService.supportDir.appendingPathComponent(slot.isEmpty ? "parent_state.json" : "parent_state@\(Household.safeName(slot)).json")
    }

    static func load(slot: String) -> ParentState? {
        queue.sync { (try? Data(contentsOf: url(slot: slot))).flatMap { try? JSONDecoder().decode(ParentState.self, from: $0) } }
    }

    static func save(_ s: ParentState, slot: String) {
        queue.async {
            guard let data = try? JSONEncoder().encode(s) else { return }
            try? data.write(to: url(slot: slot), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
    }

    static func delete(slot: String) { queue.sync { try? FileManager.default.removeItem(at: url(slot: slot)) } }

    static func move(from: String, to: String) {
        queue.sync {
            try? FileManager.default.removeItem(at: url(slot: to))
            try? FileManager.default.moveItem(at: url(slot: from), to: url(slot: to))
        }
    }

    static func deleteAll() { queue.sync { RelayService.removeFiles(prefix: "parent_state") } }
}
