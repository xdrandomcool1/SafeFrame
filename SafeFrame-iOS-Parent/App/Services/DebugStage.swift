#if DEBUG
import SafeFrameParentKit
import SwiftUI

/// Simulator only, never in a Release build: `-sfStage <name>` opens one screen that the demo mode
/// cannot reach (onboarding, pairing, the dispatcher, a busy SOS). It runs on the simulated child of
/// the demo mode: nothing reaches a relay, no gate is opened in a real app.
///
/// google · welcome · scan · pin · emoji · paired · pairfailed · name · hello · limits · sosnew ·
/// sos · sosclosed · soslist · soschat · today · request · dispatcher · dispatcheroff · dispatcherscan ·
/// dispatcherconfirm · dispatcherexists · dispatcherdone · dispatcherchat
enum DebugStage: String {
    case google, welcome, scan, pin, emoji, paired, pairfailed, name, hello, limits
    case sosnew, sos, sosclosed, soslist, soschat, today, request
    case dispatcher, dispatcheroff, dispatcherscan, dispatcherconfirm, dispatcherexists, dispatcherdone, dispatcherchat

    static let current = UserDefaults.standard.string(forKey: "sfStage").flatMap(DebugStage.init(rawValue:))

    /// Stages that replace the whole app; the others only seed the demo's state.
    var isFullScreen: Bool { self != .today && self != .request }

    static let incidentId = "stage-incident"

    func seed(_ s: inout ParentState, now: Int64) {
        let child = DemoChild.senderId, me = "demo-parent-device", other = "stage-other-parent"
        let id = Self.incidentId
        func incident(_ at: Int64) -> SosIncident { SosIncident(id: id, createdBy: child, createdAt: at) }
        switch self {
        case .sosnew:
            s.sosIncidents = [SosIncidentState(incident: incident(now - 20_000))]
        case .sos, .soschat, .soslist, .today, .dispatcherchat:
            s.sosIncidents = [SosIncidentState(
                incident: incident(now - 4 * 60_000),
                responses: [SosResponseEvent(id: "r1", incidentId: id, senderId: me, senderAlias: "Anna", response: .going, atMillis: now - 3 * 60_000),
                            SosResponseEvent(id: "r2", incidentId: id, senderId: other, senderAlias: "Péter", response: .seen, atMillis: now - 2 * 60_000)],
                primaryClaims: [SosPrimaryClaim(id: "c1", incidentId: id, claimantId: me, claimantAlias: "Anna", claimedAt: now - 3 * 60_000)],
                chat: [SosChatMessage(id: "m1", incidentId: id, senderId: me, senderAlias: "Anna", kind: .quickReply, text: SosQuickReply.onMyWay.rawValue, atMillis: now - 3 * 60_000),
                       SosChatMessage(id: "m2", incidentId: id, senderId: child, kind: .freeText, text: "A buszmegállónál vagyok, a park mellett.", atMillis: now - 2 * 60_000),
                       SosChatMessage(id: "m3", incidentId: id, senderId: other, senderAlias: "Péter", kind: .quickReply, text: SosQuickReply.stayCalm.rawValue, atMillis: now - 60_000)])]
            if self == .soslist {
                var closed = SosIncident(id: "stage-closed", createdBy: child, createdAt: now - 50 * 60_000)
                closed.status = .resolved; closed.resolvedAt = now - 40 * 60_000; closed.resolvedBy = child
                s.sosIncidents.append(SosIncidentState(incident: closed))
            }
            s.dispatcherStatuses = [id: DispatcherStatusUpdate(incidentId: id, status: .received, message: "Látjuk a jelzést, figyeljük a helyzetét.", atMillis: now - 2 * 60_000)]
            s.witnessReports = [WitnessReportAlert(incidentId: id, reportId: "w1", hasPhoto: true, atMillis: now - 90_000)]
            s.dispatcherChat = Self.chat(id, now)
        case .sosclosed:
            var i = incident(now - 25 * 60_000)
            i.status = .resolved; i.resolvedAt = now - 5 * 60_000; i.resolvedBy = child
            s.sosIncidents = [SosIncidentState(
                incident: i,
                responses: [SosResponseEvent(id: "r1", incidentId: id, senderId: me, senderAlias: "Anna", response: .going, atMillis: now - 24 * 60_000),
                            SosResponseEvent(id: "r2", incidentId: id, senderId: other, senderAlias: "Péter", response: .seen, atMillis: now - 22 * 60_000)],
                primaryClaims: [SosPrimaryClaim(id: "c1", incidentId: id, claimantId: me, claimantAlias: "Anna", claimedAt: now - 24 * 60_000, status: .accepted)])]
        case .request:
            s.dispatcherRequests = [DispatcherRequest(id: "stage-request", createdBy: child, createdAt: now - 3 * 60_000)]
            s.dispatcherStatuses = ["stage-request": DispatcherStatusUpdate(incidentId: "stage-request", status: .received, atMillis: now - 2 * 60_000)]
            s.dispatcherChat = Self.chat("stage-request", now)
        case .dispatcher:
            s.dispatcherLink = DispatcherLink(dispatcherName: "Kovács Dóra", dispatcherDeviceId: "stage-dispatcher",
                                              baseUrl: "https://dispatcher.example", invitedAt: now - 2 * 86_400_000)
        case .name, .hello, .limits:
            s.limits.downtime.enabled = true
        default: break
        }
    }

    private static func chat(_ id: String, _ now: Int64) -> [DispatcherChatMessage] {
        [DispatcherChatMessage(id: "d1", incidentId: id, senderId: "stage-dispatcher", senderName: "Kovács Dóra", senderRole: .dispatcher,
                               message: "Jó napot! Látom Bence helyzetét a térképen. Tud vele beszélni?", atMillis: now - 110_000),
         DispatcherChatMessage(id: "d2", incidentId: id, senderId: "demo-parent-device", senderName: "Anna", senderRole: .parent,
                               message: "Igen, a buszmegállónál vár. Öt perc múlva ott vagyok.", atMillis: now - 70_000)]
    }

    static var invite: DispatcherInvite {
        DispatcherInvite(baseUrl: URL(string: "https://dispatcher.example")!, dispatcherDeviceId: "stage-dispatcher",
                         dispatcherX25519: "stage", inviteId: "stage-invite", inviteSecret: "stage", expiresAt: Date().millis + 600_000)
    }
}

struct DebugStageView: View {
    @Environment(AppModel.self) private var model
    let stage: DebugStage

    var body: some View {
        switch stage {
        case .google: ParentGoogleRequiredView()
        case .welcome: WelcomeScreen()
        case .scan: PairingView(step: .scan)
        case .pin: PairingView(step: .pin(attemptsLeft: 5, message: nil))
        case .emoji: PairingView(step: .emoji(["🦊", "🌲", "🚲", "🍎"]))
        case .paired: PairingView(step: .done)
        case .pairfailed: PairingView(step: .failed("A kód lejárt vagy már nem érvényes. Kérj új kódot a gyerek telefonján."))
        case .name: ParentProfileOnboardingView(initialLimits: model.state.limits)
        case .hello: ParentProfileOnboardingView(initialLimits: model.state.limits, step: .welcome)
        case .limits: ParentProfileOnboardingView(initialLimits: model.state.limits, step: .personalize)
        case .sosnew, .sos, .sosclosed, .soschat: NavigationStack { SosIncidentDetailScreen(incidentId: DebugStage.incidentId) }
        case .soslist: NavigationStack { SosIncidentsScreen() }
        case .dispatcher, .dispatcheroff: NavigationStack { DispatcherSettingsScreen() }
        case .dispatcherscan: DispatcherInviteSheet(invite: nil, fixedFamilyId: "stage")
        case .dispatcherconfirm: DispatcherInviteSheet(invite: DebugStage.invite, fixedFamilyId: "stage")
        case .dispatcherexists: DispatcherInviteSheet(invite: nil, fixedFamilyId: nil, step: .exists(DebugStage.invite, familyId: "stage"))
        case .dispatcherdone: DispatcherInviteSheet(invite: nil, fixedFamilyId: nil, step: .done("Kovács Dóra"))
        case .dispatcherchat: DispatcherChatScreen(incidentId: DebugStage.incidentId)
        case .today, .request: EmptyView()
        }
    }
}
#endif
