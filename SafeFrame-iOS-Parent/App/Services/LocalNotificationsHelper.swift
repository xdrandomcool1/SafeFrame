import Foundation
import SafeFrameParentKit
import UserNotifications

/// Local notifications for what a sync round brought in. A free Apple ID cannot use APNs, so
/// these are posted by the app itself while it is open or during a background refresh.
/// Time requests carry "Mehet / +15 perc / Most nem" buttons that answer without opening the app.
enum Notifier {
    static let requestCategory = "SF_TIME_REQUEST"
    static let pauseRequestCategory = "SF_PAUSE_REQUEST"
    static let approveAction = "SF_APPROVE"
    static let approve15Action = "SF_APPROVE_15"
    static let denyAction = "SF_DENY"
    static let requestIdKey = "requestId"
    /// 1.5.0: which child's family a notification is about (only with several children).
    static let familyKey = "familyId"
    /// 4.0 SOS 2.0: which incident a notification is about.
    static let sosIncidentIdKey = "sosIncidentId"
    /// 4.0: the child dual-send gives both halves the exact same `now` timestamp. Zero tolerance
    /// is intentional: a time window would suppress a genuine repeat SOS press. Network arrival
    /// delay does not change the event timestamp, so delayed duplicates still match exactly.
    static let sosDedupWindowMs: Int64 = 0

    static func isDuplicateSosTimestamp(_ eventAt: Int64, _ alreadyAlertedAt: Int64?) -> Bool {
        SosAlertDedupe.matches(eventAt, alreadyAlertedAt)
    }

    static func registerCategories() {
        let approve = UNNotificationAction(identifier: approveAction, title: "Mehet", options: [.authenticationRequired],
                                           icon: UNNotificationActionIcon(systemImageName: "checkmark"))
        let approve15 = UNNotificationAction(identifier: approve15Action, title: "+15 perc", options: [.authenticationRequired],
                                             icon: UNNotificationActionIcon(systemImageName: "plus"))
        let approvePause = UNNotificationAction(identifier: approveAction, title: "Kikapcsolom", options: [.authenticationRequired],
                                                icon: UNNotificationActionIcon(systemImageName: "checkmark"))
        let deny = UNNotificationAction(identifier: denyAction, title: "Most nem", options: [.authenticationRequired, .destructive],
                                        icon: UNNotificationActionIcon(systemImageName: "xmark"))
        let timeCategory = UNNotificationCategory(identifier: requestCategory, actions: [approve, approve15, deny], intentIdentifiers: [])
        let pauseCategory = UNNotificationCategory(identifier: pauseRequestCategory, actions: [approvePause, deny], intentIdentifiers: [])
        UNUserNotificationCenter.current().setNotificationCategories([timeCategory, pauseCategory])
    }

    static func requestPermission() async {
        _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
    }

    /// `name`: the child's name as the app shows it. `familyId`: set when this iPhone has several
    /// children, so a tap opens that child and the answer buttons answer in that child's family.
    static func post(for effects: [ParentEffect], state: ParentState, stateBeforeBatch: ParentState,
                     name: String, familyId: String?, now: Int64) {
        func post(id: String, title: String, body: String, category: String?, info: [String: Any], level: UNNotificationInterruptionLevel, at: Int64? = nil) {
            var info = info
            if let familyId { info[familyKey] = familyId }
            Notifier.post(id: familyId.map { "\($0)-\(id)" } ?? id, title: title, body: body, category: category, info: info,
                          level: level, thread: familyId.map { "safeframe-\($0)" } ?? "safeframe",
                          after: at.map { max(0, Double($0 - now) / 1000) } ?? 0)
        }
        // Baselines come from before this batch, never from the already-mutated post-batch state.
        let lastLegacySosAt = stateBeforeBatch.signals.first { $0.category == .sos }?.atMillis
        let lastSosIncidentAt = stateBeforeBatch.sosIncidents.first { $0.incident.isActive }?.incident.createdAt
        // Track only alerts actually posted earlier in this same batch. This makes either arrival
        // order produce one alert without letting the two halves suppress each other retroactively.
        var dedupe = SosAlertDedupe(previousLegacyAt: lastLegacySosAt, previousIncidentAt: lastSosIncidentAt)

        for e in effects {
            switch e {
            case .newRequest(let r):
                if r.isProtectionPause {
                    post(id: "request-\(r.id)", title: "\(name) szünetet kér",
                         body: "Ha jóváhagyod a szünetet, kikapcsolódik a védelem.",
                         category: pauseRequestCategory,
                         info: [requestIdKey: NSNumber(value: r.id)], level: .timeSensitive)
                } else {
                    var body = "\(r.minutes) percet kér"
                    if let reason = r.reason { body += " · \(Labels.reason(reason))" }
                    post(id: "request-\(r.id)", title: "\(name) több időt kér", body: body, category: requestCategory,
                         info: [requestIdKey: NSNumber(value: r.id)], level: .timeSensitive)
                }
            case .newSignal(let s):
                guard state.notify.rings(s.severity, minuteOfDay: LimitPolicy.minuteOfDay(now)) else { continue }
                // 4.0 dedup: only the exact shared dual-send timestamp matches. Check both the
                // pre-batch incident and an incident alert already posted in this batch.
                if s.category == .sos && dedupe.shouldSkipLegacy(s.atMillis) {
                    continue
                }
                let title = s.category == .sos ? "SOS – \(name) segítséget kér" : Labels.signal(s.category)
                // 4.0.0: clearer text only — the SOS card and the Térkép tab show the signal's own
                // position on a map; no new notification capability is implied.
                let body = s.category == .sos ? "Nyisd meg az appot: a Ma fülön és a Térképen az SOS helyszíne látszik." : "\(name) telefonján · \(Labels.severity(s.severity))"
                post(id: "signal-\(s.id)", title: title, body: body, category: nil, info: [:],
                     level: s.severity == .high ? .timeSensitive : .active)
                if s.category == .sos { dedupe.recordLegacyAlert(s.atMillis) }
            case .newCheckIn(let c):
                // Quiet hours: iOS itself holds the notification until they end (07:00), no wake-up needed.
                guard let at = state.notify.checkInNotifyAt(now: now) else { continue }
                post(id: "checkin-\(c.id)", title: "\(name): " + [Labels.checkIn(c.kind), c.place].compactMap { $0 }.joined(separator: " · "),
                     body: "\(Fmt.signalTime(c.atMillis)) · jelentkezés", category: nil, info: [:], level: .active, at: at)
            case .placesChanged(let entered, let left):
                for p in entered { post(id: "place-in-\(p.id)-\(now)", title: "\(name) megérkezett", body: p.name, category: nil, info: [:], level: .active) }
                for p in left { post(id: "place-out-\(p.id)-\(now)", title: "\(name) elindult", body: "Elhagyta: \(p.name)", category: nil, info: [:], level: .active) }
            case .childBatteryLow(let pct):
                post(id: "battery-\(now)", title: "\(name) telefonja lemerülőben", body: "\(pct) % és nem töltődik", category: nil, info: [:], level: .active)
            // MARK: 4.0 SOS 2.0
            case .sosIncidentOpened(let inc):
                // Check the pre-batch legacy alert and any legacy alert posted earlier here.
                if dedupe.shouldSkipIncident(inc.createdAt) {
                    continue
                }
                // No chat content, no location in the lock-screen notification.
                post(id: "sos-incident-\(inc.id)", title: "SOS – \(name) segítséget kér",
                     body: "Nyisd meg a SafeFrame-et a válaszhoz.",
                     category: nil,
                     info: [sosIncidentIdKey: inc.id],
                     level: .timeSensitive)
                dedupe.recordIncidentAlert(inc.createdAt)
            case .sosResponseReceived(let ev):
                // Only notify about OTHER parents' responses, not my own (I just sent it).
                // Body carries no message content — just that someone responded.
                post(id: "sos-response-\(ev.id)", title: "SOS válasz érkezett",
                     body: "\(name) eseményéhez egy szülő válaszolt.",
                     category: nil,
                     info: [sosIncidentIdKey: ev.incidentId],
                     level: .active)
            case .sosPrimaryClaimReceived(let claim):
                // 4.0: sos_primary_accept emits .sosPrimaryClaimReceived with .accepted (state
                // update only, no spurious "valaki jelentkezett" notification).
                guard claim.status == .pending else { continue }
                post(id: "sos-claim-\(claim.id)", title: "SOS: elsődleges segítő",
                     body: "\(name) eseményéhez valaki jelentkezett elsődleges segítőnek.",
                     category: nil,
                     info: [sosIncidentIdKey: claim.incidentId],
                     level: .active)
            case .sosChatReceived(let msg):
                // 4.0 privacy: NO chat content in the notification — only that a message arrived.
                post(id: "sos-chat-\(msg.id)", title: "SOS üzenet",
                     body: "\(name) eseményéhez új üzenet érkezett. Nyisd meg az appot.",
                     category: nil,
                     info: [sosIncidentIdKey: msg.incidentId],
                     level: .active)
            case .sosIncidentResolved(let incidentId):
                post(id: "sos-resolved-\(incidentId)", title: "SOS lezárva",
                     body: "\(name) SOS eseménye lezárult.",
                     category: nil,
                     info: [sosIncidentIdKey: incidentId],
                     level: .active)
            // MARK: 4.1.0 dispatcher demo (SIMULÁCIÓ – DEMÓ)
            // A plain notification (never the SOS critical sound): status and ETA only — no
            // location, no chat text, no witness details on the lock screen.
            case .dispatcherStatusReceived(let update):
                let isRequest = stateBeforeBatch.dispatcherRequests.contains { $0.id == update.incidentId }
                    || state.dispatcherRequests.contains { $0.id == update.incidentId }
                guard let n = DispatcherPresentation.notification(previous: stateBeforeBatch.dispatcherStatuses[update.incidentId],
                                                                  next: update, childName: name, isRequest: isRequest) else { continue }
                post(id: "dispatcher-status-\(update.incidentId)-\(update.status.rawValue)", title: n.title, body: n.body,
                     category: nil, info: [:], level: .active)
            case .dispatcherChatReceived(let msg):
                guard msg.senderRole == .dispatcher else { continue }
                post(id: "dispatcher-chat-\(msg.id)", title: "Diszpécser üzenet (DEMÓ)",
                     body: "Új üzenet a szimulált diszpécsertől \(name) SOS eseményéhez. Nyisd meg az appot.",
                     category: nil, info: [:], level: .active)
            case .dispatcherRequestOpened(let req):
                let n = DispatcherPresentation.requestNotification(childName: name)
                post(id: "dispatcher-request-\(req.id)", title: n.title, body: n.body,
                     category: nil, info: [:], level: .active)
            case .witnessReportReceived, .locationUpdated, .pinUpdate, .appListUpdated:
                break
            }
        }
    }

    private static func post(id: String, title: String, body: String, category: String?, info: [String: Any],
                             level: UNNotificationInterruptionLevel, thread: String, after: TimeInterval = 0) {
        let c = UNMutableNotificationContent()
        c.title = title
        c.body = body
        c.sound = .default
        c.interruptionLevel = level
        c.threadIdentifier = thread
        if let category { c.categoryIdentifier = category }
        c.userInfo = info
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: id, content: c,
                                                                     trigger: after > 0 ? UNTimeIntervalNotificationTrigger(timeInterval: after, repeats: false) : nil))
    }

    static func clearRequest(_ id: Int64) {
        let ids = ["request-\(id)"] + RelayService.families.map { "\($0.familyId)-request-\(id)" }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
    }

    /// 4.0: clear delivered active-incident notifications for one SOS incident (when it resolves),
    /// excluding `"sos-resolved-"` so the resolution notice is never raced away.
    static func clearSosIncident(_ incidentId: String) {
        let activePrefixes = ["sos-incident-", "sos-response-", "sos-claim-", "sos-chat-"]
        UNUserNotificationCenter.current().getDeliveredNotifications { notes in
            let ids = notes.compactMap { note -> String? in
                let id = note.request.identifier
                guard !id.contains("sos-resolved-"),
                      activePrefixes.contains(where: { id.contains($0) })
                else { return nil }
                let infoId = note.request.content.userInfo[sosIncidentIdKey] as? String
                guard infoId == incidentId || id.contains(incidentId) else { return nil }
                return id
            }
            guard !ids.isEmpty else { return }
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
        }
    }
}
