import Foundation

/// What a message or an action means for the screens and notifications.
public enum ParentEffect: Equatable, Sendable {
    case newRequest(TimeRequest)
    case newSignal(SafetySignal)
    case locationUpdated
    case placesChanged(entered: [Place], left: [Place])
    case childBatteryLow(Int)
    /// A newer family PIN record arrived; the app stores it in the Keychain.
    case pinUpdate(PinRecord)
    case appListUpdated
    /// 1.7.2: the child tapped "Megérkeztem" / "Elindultam" (place already resolved).
    case newCheckIn(CheckIn)
    /// 4.0: a new shared SOS incident arrived.
    case sosIncidentOpened(SosIncident)
    /// 4.0: a parent responded to an incident.
    case sosResponseReceived(SosResponseEvent)
    /// 4.0: a primary-responder claim or handoff arrived.
    case sosPrimaryClaimReceived(SosPrimaryClaim)
    /// 4.0: an incident chat message arrived.
    case sosChatReceived(SosChatMessage)
    /// 4.0: the child resolved an incident.
    case sosIncidentResolved(String)
    /// 4.1.0 dispatcher demo: a dispatcher chat message arrived.
    case dispatcherChatReceived(DispatcherChatMessage)
    /// 4.1.0 dispatcher demo: a dispatcher status update arrived.
    case dispatcherStatusReceived(DispatcherStatusUpdate)
    /// 4.1.0 dispatcher demo: a witness report alert arrived.
    case witnessReportReceived(WitnessReportAlert)
    /// §11b: the child asked to be shown on the dispatcher's map (not an SOS).
    case dispatcherRequestOpened(DispatcherRequest)
}

/// An outgoing message: type and body, sealed and queued by the sync layer.
public struct Outgoing: @unchecked Sendable {
    public let type: String
    public let body: [String: Any]
    public init(_ type: String, _ body: [String: Any]) { self.type = type; self.body = body }
}

/// How the parent phone applies incoming messages and makes outgoing ones. Pure: the state goes
/// in, the effects and messages come out, so it is unit-tested and shared with the demo child.
/// Rules and shapes match Android `sync/FamilyActions.kt` for a phone in the PARENT role.
public enum ParentReducer {
    public static let batteryAlertPct = 10
    public static let maxPauseMinutes = 24 * 60
    static let locationFutureMs: Int64 = 5 * 60_000
    static let locationMaxAgeMs: Int64 = 24 * 3_600_000

    // MARK: Incoming

    /// Applies one decrypted message. Idempotent: ids and grants are applied once. Types meant for
    /// the child's phone (answers, limits, quick actions, protection, app list request, hello) and
    /// unknown types are ignored.
    public static func handle(_ incoming: Incoming, state s: inout ParentState, now: Int64) -> [ParentEffect] {
        let b = incoming.message.json
        let wireType = incoming.message.type
        // 4.0: sender-role enforcement. New SOS 2.0 types fail closed on a nil/unknown role;
        // legacy child-direction types are role-checked when the relay told us the role.
        let isSosType = wireType == WireMessage.sosIncident || wireType == WireMessage.sosResponse ||
            wireType == WireMessage.sosPrimary || wireType == WireMessage.sosPrimaryAccept ||
            wireType == WireMessage.sosLocation ||
            wireType == WireMessage.sosChat || wireType == WireMessage.sosResolve
        // 4.1.0 dispatcher demo: same fail-closed pattern, own role matrix (DispatcherRules).
        let isDispatcherType = wireType == WireMessage.dispatcherChat ||
            wireType == WireMessage.dispatcherStatus || wireType == WireMessage.witnessReportAlert ||
            wireType == WireMessage.dispatcherRequest
        if isSosType {
            guard SosRules.senderRoleAllowedForSosType(wireType, senderRole: incoming.senderRole) else { return [] }
        } else if isDispatcherType {
            guard DispatcherRules.senderRoleAllowed(wireType, senderRole: incoming.senderRole) else { return [] }
        } else if !SosRules.senderRoleAllowedForLegacyType(wireType, senderRole: incoming.senderRole) {
            return []
        }
        switch incoming.message.type {
        case WireMessage.timeRequest:
            guard let id = b.int64("id"), id != 0, !s.requests.contains(where: { $0.id == id }) else { return [] }
            let r = TimeRequest(id: id, minutes: min(max(b.int("minutes") ?? 15, TimeRequest.minMinutes), TimeRequest.maxMinutes),
                                requestedAt: b.int64("requestedAt") ?? now,
                                reason: b.string("reason").flatMap(RequestReason.init(rawValue:)),
                                kind: .moreTime)
            // The child's phone allows one open time request: a new one replaces any older open time request.
            let older = s.requests.map { r -> TimeRequest in var r = r; if !r.isProtectionPause && r.status == .pending { r.status = .expired }; return r }
            s.requests = Array(([r] + older).prefix(50))
            return [.newRequest(r)]

        case WireMessage.pauseRequest:
            guard let id = b.int64("id"), id != 0, !s.requests.contains(where: { $0.id == id }) else { return [] }
            let r = TimeRequest(id: id, minutes: 0, requestedAt: b.int64("requestedAt") ?? now, kind: .protectionPause)
            let older = s.requests.map { r -> TimeRequest in var r = r; if r.isProtectionPause && r.status == .pending { r.status = .expired }; return r }
            s.requests = Array(([r] + older).prefix(50))
            return [.newRequest(r)]

        case WireMessage.signal:
            guard let c = b.string("category").flatMap(SignalCategory.init(rawValue:)),
                  let sev = b.string("severity").flatMap(Severity.init(rawValue:)),
                  let at = b.int64("atMillis"),
                  !s.signals.contains(where: { $0.category == c && $0.atMillis == at }) else { return [] }
            var loc: ChildLocation?
            if c == .sos, let lat = b.double("lat"), let lon = b.double("lon") {
                // Mirrors Android `parseSignalLocation` (~1031-1037): a MISSING accuracy means
                // -1 → rejected by `isValid` (accuracy >= 0), not silently accepted as 0.
                // `locAt` is clamped like every SOS 2.0 timestamp (never in the future).
                let accuracy = b.double("accuracy") ?? -1
                let speed = b.double("speed") ?? -1
                let rawAt = b.int64("locAt").flatMap { $0 > 0 ? $0 : nil } ?? at
                let l = ChildLocation(latitude: lat, longitude: lon, accuracy: accuracy,
                                      speed: speed, atMillis: SosIncident.clampTimestamp(rawAt, now: now))
                if l.isValid { loc = l }
            }
            let signal = SafetySignal(category: c, severity: sev, atMillis: at, location: loc)
            s.signals = Array(([signal] + s.signals).prefix(200))
            return [.newSignal(signal)]

        case WireMessage.checkin:
            guard var c = CheckIns.fromWire(b, now: now) else { return [] }
            c.place = CheckIns.resolvePlace(c, places: s.places, inside: s.insidePlaces)
            guard let list = CheckIns.record(s.checkIns, c) else { return [] }
            s.checkIns = list
            return [.newCheckIn(c)]

        case WireMessage.agreementUpdate:
            if let a = b.object("agreement") { s.agreement = WireCodec.parseAgreement(a) }
            return []

        case WireMessage.pinUpdate:
            return WireCodec.parsePin(b).map { [.pinUpdate($0)] } ?? []

        case WireMessage.location:
            let l = ChildLocation(latitude: b.double("lat") ?? .nan, longitude: b.double("lon") ?? .nan,
                                  accuracy: b.double("accuracy") ?? 0, speed: b.double("speed") ?? -1, atMillis: b.int64("at") ?? 0)
            // Only the newest counts; one from the future (wrong clock) or older than a day is not shown.
            let plausible = l.atMillis <= now + locationFutureMs && now - l.atMillis < locationMaxAgeMs
            guard l.isValid, plausible, l.atMillis > (s.location?.atMillis ?? 0) else { return [] }
            let g = Geofence.update(s.places, insideBefore: s.insidePlaces, l)
            s.location = l
            s.insidePlaces = g.inside
            return g.entered.isEmpty && g.left.isEmpty ? [.locationUpdated] : [.placesChanged(entered: g.entered, left: g.left)]

        case WireMessage.appList:
            let apps = (b.array("apps") ?? []).compactMap { $0 as? [String: Any] }.compactMap { o -> ChildApp? in
                let j = JSONBody(o)
                guard let p = j.string("p"), !p.isEmpty else { return nil }
                let label = j.string("l") ?? ""
                return ChildApp(packageName: p, label: label.isEmpty ? p : label)
            }
            s.childApps = apps.sorted { $0.label.lowercased() < $1.label.lowercased() }
            return [.appListUpdated]

        case WireMessage.heartbeat:
            let before = s.child
            let week = (b.array("week") ?? []).compactMap { JSONBody.int64Value($0).map { min(max(Int(clamping: $0), 0), 24 * 60) } }
            let sentAt = incoming.message.sentAt > 0 ? min(incoming.message.sentAt, now) : now
            var st = before
            st.lastSeenAt = max(before.lastSeenAt, sentAt)
            if let p = b.int("battery") { st.batteryPct = min(max(p, 0), 100) }
            if let c = b.bool("charging") { st.charging = c }
            if let v = b.int("versionCode") { st.versionCode = v }
            if let v = b.string("versionName"), !v.isEmpty { st.versionName = v }
            if week.count == 7 { st.week = week }
            if let c = b.int("coveredToday") { st.coveredToday = max(c, 0) }
            var effects: [ParentEffect] = []
            if let pct = st.batteryPct, pct <= batteryAlertPct, st.charging != true, (before.batteryPct ?? 100) > batteryAlertPct {
                effects.append(.childBatteryLow(pct))
            }
            s.child = st
            if let r = b.bool("screenProtection") { s.childProtectionRunning = r }
            if let u = b.bool("usageAccess") { s.childUsageAccess = u }
            // 1.3.0: what the child applied and runs. While this phone's own edit is pending its
            // values stay; afterwards the child's report wins (Android FamilyActions.applyChildReport).
            // Telemetry uses the clamped sentAt above; authorization must see the RAW timestamp so
            // a missing/zero value can never be turned into a fresh grant.
            applyChildReport(b, state: &s, senderId: incoming.sender,
                             reportedAt: incoming.message.sentAt, receivedAt: now)
            let limitsPending = s.childApplied.map { $0.limits < s.sent.limits } ?? false
            let limitsPauseActive = s.protectionPauseActive
            let name = cleanChildName(b.string("childName") ?? "")
            if !name.isEmpty, !limitsPending, !limitsPauseActive { s.childName = name }
            if let l = b.int("limitMinutes"), !limitsPending, !limitsPauseActive {
                s.limits.dailyLimitMinutes = min(max(l, 0), Limits.maxLimitMinutes)
            }
            // Mirror fields from the heartbeat, clamped like Android FamilyMessageBuilders
            // (~1483-1488): a buggy or tampered child build cannot wedge the parent's mirror
            // with absurd values (e.g. pauseUntil = Int64.max = "eternal pause").
            if let v = b.int("bonusMinutes") { s.bonusMinutes = min(max(v, 0), Limits.maxLimitMinutes) }
            if let v = b.int64("bonusDay") { s.bonusDay = v }
            if let v = b.int64("pauseUntil") { s.pauseUntil = min(max(v, 0), now + 24 * 3_600_000) }
            if let v = b.int64("bedtimeFrom") { s.bedtimeFrom = min(max(v, 0), now + 3_600_000) }
            if let used = b.int("usedMinutes") {
                s.usedMinutes = max(used, 0)
                s.usedDayKey = b.int64("dayKey") ?? LimitPolicy.dayKey(now)
            }
            return effects

        case WireMessage.childSettings:
            // Another parent phone set them: mirror, so both parents show the same switches.
            guard let o = b.object("settings") else { return [] }
            let next = WireCodec.parseSettings(o, base: s.childSettings)
            if next.revision > s.childSettings.revision { s.childSettings = next }
            return []

        // MARK: 4.0 SOS 2.0

        case WireMessage.sosIncident:
            // 4.0.2 hardening: local same-role confirmation at the point of use. The pre-switch
            // matrix already fails closed on a nil/unknown role; this re-confirms the confirmed
            // CHILD role here so the case never applies an incident from a non-child sender even
            // if the gate above is ever refactored. Local echo paths are untouched.
            guard incoming.senderRole == SosRules.roleChild else { return [] }
            guard let inc = SosRules.parseIncident(id: b.string("id"), createdAt: b.int64("createdAt") ?? 0,
                                                    senderId: incoming.sender, now: now),
                  !s.sosIncidents.contains(where: { $0.incident.id == inc.id }) else { return [] }
            let state = SosIncidentState(incident: inc)
            s.sosIncidents = SosRules.pruneIncidents([state] + s.sosIncidents, now: now)
            return [.sosIncidentOpened(inc)]

        case WireMessage.sosResponse:
            guard let ev = SosRules.parseResponse(id: b.string("id"), incidentId: b.string("incidentId"),
                                                   response: b.string("response"), senderId: incoming.sender,
                                                   alias: b.string("alias"), atMillis: b.int64("atMillis") ?? 0, now: now)
            else { return [] }
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == ev.incidentId }),
                  s.sosIncidents[idx].incident.isActive
            else { return [] }
            guard let next = SosRules.applyResponse(s.sosIncidents[idx].responses, ev) else { return [] }
            s.sosIncidents[idx].responses = next
            return [.sosResponseReceived(ev)]

        case WireMessage.sosPrimary:
            guard let claim = SosRules.parsePrimaryClaim(id: b.string("id"), incidentId: b.string("incidentId"),
                                                          claimantId: incoming.sender, alias: b.string("alias"),
                                                          claimedAt: b.int64("claimedAt") ?? 0,
                                                          supersedesId: b.string("supersedesId"), now: now)
            else { return [] }
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == claim.incidentId }),
                  s.sosIncidents[idx].incident.isActive
            else { return [] }
            guard let next = SosRules.applyPrimaryClaim(s.sosIncidents[idx].primaryClaims, claim) else { return [] }
            s.sosIncidents[idx].primaryClaims = next
            return [.sosPrimaryClaimReceived(claim)]

        /// 4.0: child-gated primary acceptance. Only the child who created the incident may
        /// accept; the claim must be PENDING. No notification effect — state update only.
        case WireMessage.sosPrimaryAccept:
            guard let parsed = SosRules.parsePrimaryAccept(incidentId: b.string("incidentId"),
                                                           claimId: b.string("claimId"),
                                                           acceptedAt: b.int64("acceptedAt") ?? 0, now: now)
            else { return [] }
            let (incidentId, claimId, _) = parsed
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == incidentId }),
                  s.sosIncidents[idx].incident.isActive,
                  s.sosIncidents[idx].incident.createdBy == incoming.sender
            else { return [] }
            guard let target = s.sosIncidents[idx].primaryClaims.first(where: { $0.id == claimId }),
                  target.status == .pending
            else { return [] }
            guard let next = SosRules.acceptClaim(s.sosIncidents[idx].primaryClaims, claimId: claimId, now: now)
            else { return [] }
            s.sosIncidents[idx].primaryClaims = next
            // No new notification/alarm: state update only (documented in §10).
            var accepted = target
            accepted.status = .accepted
            return [.sosPrimaryClaimReceived(accepted)]

        case WireMessage.sosChat:
            // 4.0.2 hardening: local direction confirmation at the point of use — chat is
            // bidirectional, but only between the two confirmed family roles; a nil/unknown role
            // never reaches here (the pre-switch matrix fails closed first) and is rejected here
            // too, so the case is self-guarding.
            guard incoming.senderRole == SosRules.roleChild || incoming.senderRole == SosRules.roleParent
            else { return [] }
            let requestedIncidentId = b.string("incidentId")
            let creator = s.sosIncidents.first(where: { $0.incident.id == requestedIncidentId })?.incident.createdBy
            // The capability belongs to the incident creator, not to whichever child heartbeat
            // happened to arrive last. Quick replies remain independent of this gate.
            let freeTextAllowed = creator.map {
                !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                s.sosFreeTextChildIds.contains($0) && (s.sosFreeTextHeartbeatAt[$0] ?? 0) > 0 &&
                (s.sosFreeTextHeartbeatAt[$0] ?? 0) <= now
            } ?? false
            guard let msg = SosRules.parseChat(id: b.string("id"), incidentId: requestedIncidentId,
                                                senderId: incoming.sender, alias: b.string("alias"),
                                                kind: b.string("kind"), text: b.string("text"),
                                                atMillis: b.int64("atMillis") ?? 0, now: now,
                                                freeTextAllowed: freeTextAllowed)
            else { return [] }
            guard let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == msg.incidentId })
            else { return [] }
            // A child may chat only into its own incident, exactly like Android and sos_resolve.
            guard incoming.senderRole != SosRules.roleChild ||
                  s.sosIncidents[idx].incident.createdBy == incoming.sender
            else { return [] }
            guard let next = SosRules.applyChat(s.sosIncidents[idx].chat, msg,
                                                 incidentActive: s.sosIncidents[idx].incident.isActive)
            else { return [] }
            s.sosIncidents[idx].chat = next
            return [.sosChatReceived(msg)]

        case WireMessage.sosResolve:
            guard let incidentId = b.string("incidentId"), SosIncident.isValidId(incidentId),
                  let idx = s.sosIncidents.firstIndex(where: { $0.incident.id == incidentId }),
                  s.sosIncidents[idx].incident.isActive,
                  // 4.0.2 hardening: only the child who CREATED the incident may resolve it — the
                  // same authenticated-sender check sos_primary_accept uses. Another child in a
                  // legacy shared-key family cannot resolve someone else's incident.
                  s.sosIncidents[idx].incident.createdBy == incoming.sender
            else { return [] }
            let resolvedAt = SosIncident.clampTimestamp(b.int64("resolvedAt") ?? 0, now: now)
            s.sosIncidents[idx] = SosRules.close(s.sosIncidents[idx], resolvedBy: incoming.sender, now: resolvedAt)
            return [.sosIncidentResolved(incidentId)]

        // MARK: 4.1.0 dispatcher demo (docs/PAIRING_PROTOCOL.md §11)
        // DEMO ONLY: the dispatcher is simulated, not a real emergency service.

        case WireMessage.dispatcherChat:
            guard let msg = DispatcherRules.parseChat(id: b.string("id"),
                                                      incidentId: b.string("incidentId"),
                                                      senderId: incoming.sender,
                                                      senderName: b.string("senderName"),
                                                      senderRole: b.string("senderRole"),
                                                      message: b.string("message"),
                                                      atMillis: b.int64("atMillis") ?? 0,
                                                      now: now)
            else { return [] }
            guard let next = DispatcherRules.applyChat(s.dispatcherChat, msg) else { return [] }
            s.dispatcherChat = next
            return [.dispatcherChatReceived(msg)]

        case WireMessage.dispatcherStatus:
            guard let update = DispatcherRules.parseStatus(incidentId: b.string("incidentId"),
                                                           status: b.string("status"),
                                                           message: b.string("message"),
                                                           estimatedArrivalMin: b.int("estimatedArrivalMin"),
                                                           atMillis: b.int64("atMillis") ?? 0,
                                                           now: now)
            else { return [] }
            guard let next = DispatcherRules.applyStatus(s.dispatcherStatuses[update.incidentId], update)
            else { return [] }
            s.dispatcherStatuses[update.incidentId] = next
            return [.dispatcherStatusReceived(next)]

        case WireMessage.witnessReportAlert:
            guard let alert = DispatcherRules.parseWitnessReport(incidentId: b.string("incidentId"),
                                                                 reportId: b.string("reportId"),
                                                                 hasPhoto: b.bool("hasPhoto") ?? false,
                                                                 description: b.string("description"),
                                                                 lat: b.double("lat"),
                                                                 lon: b.double("lon"),
                                                                 atMillis: b.int64("atMillis") ?? 0,
                                                                 now: now)
            else { return [] }
            guard let next = DispatcherRules.applyWitnessReport(s.witnessReports, alert) else { return [] }
            s.witnessReports = next
            return [.witnessReportReceived(alert)]

        // §11b: the child's quiet request (never an alarm).
        case WireMessage.dispatcherRequest:
            guard let parsed = DispatcherRules.parseRequest(id: b.string("id"), active: b.bool("active"),
                                                            at: b.int64("at") ?? 0, lat: b.double("lat"),
                                                            lon: b.double("lon"), senderId: incoming.sender, now: now)
            else { return [] }
            if let open = parsed.open {
                guard let next = DispatcherRules.applyRequestOpen(s.dispatcherRequests, open, now: now) else { return [] }
                s.dispatcherRequests = next
                return [.dispatcherRequestOpened(open)]
            }
            let at = SosIncident.clampTimestamp(b.int64("at") ?? now, now: now)
            if let next = DispatcherRules.applyRequestClose(s.dispatcherRequests, id: parsed.id, senderId: incoming.sender, at: at) {
                s.dispatcherRequests = next
            }
            return []

        default:
            return []
        }
    }

    /// The heartbeat's report (caps, applied revisions, running values, device status). Free-text
    /// authorization uses the authenticated sender and its high-water `reportedAt`: stale reports
    /// cannot resurrect a grant, equal timestamps revoke fail-closed, and absent/capless newer
    /// reports remove only that sender. Other telemetry keeps its optional-field semantics.
    public static func applyChildReport(_ b: JSONBody, state s: inout ParentState,
                                        senderId: String, reportedAt: Int64, receivedAt: Int64) {
        let capsRaw = b.array("caps")
        let caps = Set(capsRaw?.compactMap { $0 as? String }.filter { !$0.isEmpty }.prefix(32) ?? [])
        let previousAt = s.sosFreeTextHeartbeatAt[senderId]
        if senderId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            s.sosFreeTextChildIds.removeAll()
            s.sosFreeTextHeartbeatAt.removeAll()
        } else if reportedAt <= 0 {
            // Revoke only the grant; keep the high-water mark so an older delayed report cannot
            // become "new" again after this invalid timestamp.
            s.sosFreeTextChildIds.remove(senderId)
        } else if reportedAt > receivedAt {
            // Future-dated authorization is invalid: revoke without advancing high-water.
            s.sosFreeTextChildIds.remove(senderId)
        } else if let previousAt, reportedAt < previousAt {
            // Delayed report: no authorization change.
        } else if let previousAt, previousAt == reportedAt {
            // Equal/conflicting report: fail closed.
            s.sosFreeTextChildIds.remove(senderId)
            s.sosFreeTextHeartbeatAt[senderId] = reportedAt
        } else {
            if caps.contains(Caps.sos2FreeText) { s.sosFreeTextChildIds.insert(senderId) }
            else { s.sosFreeTextChildIds.remove(senderId) }
            s.sosFreeTextHeartbeatAt[senderId] = reportedAt
        }
        guard capsRaw != nil else { return }
        s.childCaps = caps
        if let a = b.object("applied") {
            s.childApplied = AppliedRevisions(limits: max(a.int64("limits") ?? 0, 0), protection: max(a.int64("protection") ?? 0, 0),
                                              settings: max(a.int64("settings") ?? 0, 0))
        }
        if let d = b.object("device") { s.childDevice = WireCodec.parseDevice(d) }
        guard let applied = s.childApplied else { return }

        let reportedLimits = b.object("limitsNow").map { l -> Limits in
            var parsed = WireCodec.parseLimits(l)
            if !l.has("allowedApps") { parsed.alwaysAllowed = s.limits.alwaysAllowed }
            return parsed
        }
        let reportedProtection = b.object("protectionNow").map { WireCodec.parseProtection($0) }
        let reportedSettings = b.object("settingsNow").map { WireCodec.parseSettings($0, base: s.childSettings) }

        // Mirrors Android's pause guards. A pause-shaped report with protection off starts the
        // local pause state; only a current report proving protection AND keyboard are back ends it.
        if s.protectionPauseActive {
            let protectionCurrent = applied.protection >= max(s.protection.revision, s.sent.protection)
            let settingsCurrent = applied.settings >= max(s.childSettings.revision, s.sent.settings)
            if reportedProtection?.enabled == true, reportedSettings?.keyboardNudges == true,
               protectionCurrent, settingsCurrent {
                s.protectionPauseActive = false
            }
        } else if reportedProtection?.enabled == false, reportedLimits?.hasProtectionPauseShape == true,
                  applied.protection >= s.sent.protection {
            s.protectionPauseActive = true
        }

        // During the pause limitsNow is deliberately zeroed, not a new parent edit. Once a
        // confirmed resume clears the flag, the restored limits are adopted in this same pass.
        if applied.limits >= s.sent.limits, !s.protectionPauseActive, let parsed = reportedLimits {
            s.limits = parsed
        }
        if applied.protection >= s.sent.protection, let p = reportedProtection {
            s.protection = p
        }
        if applied.settings >= s.sent.settings, var c = reportedSettings {
            c.revision = max(applied.settings, s.childSettings.revision)
            s.childSettings = c
        }
    }

    // MARK: Outgoing (local state first, then the message)

    public static func answer(requestId: Int64, approve: Bool, granted: Int?, note: String? = nil, state s: inout ParentState) -> Outgoing? {
        answerAll(requestId: requestId, approve: approve, granted: granted, note: note, state: &s, now: Date().millis).first
    }

    /// Answers a time request or a protection-pause request. Approving a protection pause also
    /// turns AI screen protection off and emits `protection_update` so the child stops immediately.
    /// Fail closed (mirrors Android `FamilyMessageBuilders.answer` ~744): a request that can no
    /// longer be answered (already approved/denied) returns before any wire message is emitted —
    /// a stale notification or a double-tap on the "Ma" card cannot send a duplicate answer.
    public static func answerAll(requestId: Int64, approve: Bool, granted: Int?, note: String? = nil, state s: inout ParentState, now: Int64) -> [Outgoing] {
        guard let i = s.requests.firstIndex(where: { $0.id == requestId }) else { return [] }
        // Android `canBeAnswered`: PENDING or EXPIRED. Already answered → send nothing.
        guard s.requests[i].status == .pending || s.requests[i].status == .expired else { return [] }
        s.requests[i].parentNote = AnswerNote.clean(note)
        if s.requests[i].isProtectionPause {
            s.requests[i].status = approve ? .approved : .denied
            s.requests[i].grantedMinutes = nil
            var out = [Outgoing(WireMessage.pauseAnswer, WireCodec.pauseAnswer(requestId: requestId, approved: approve, note: note))]
            if approve {
                s.protectionPauseActive = true
                var p = s.protection
                p.enabled = false
                out.append(updateProtection(p, state: &s, now: now))
            }
            return out
        }
        let minutes = min(max(granted ?? s.requests[i].minutes, TimeRequest.minMinutes), TimeRequest.maxMinutes)
        if approve {
            s.requests[i].status = .approved
            s.requests[i].grantedMinutes = minutes
        } else {
            s.requests[i].status = .denied
        }
        return [Outgoing(WireMessage.timeAnswer, WireCodec.timeAnswer(requestId: requestId, approved: approve, granted: minutes, note: note))]
    }

    /// `minutes`: how long "Szünet" lasts; nil = until switched off (the child's phone caps it at 12 h).
    public static func quick(_ a: WireCodec.QuickAction, minutes: Int? = nil, state s: inout ParentState, now: Int64) -> Outgoing {
        apply(a, to: &s, now: now, minutes: minutes)
        return Outgoing(WireMessage.quickAction, WireCodec.quick(a, at: now, minutes: minutes))
    }

    /// The same rule the child's phone applies (Android `FamilyActions.apply`).
    public static func apply(_ a: WireCodec.QuickAction, to s: inout ParentState, now: Int64, minutes: Int?) {
        switch a {
        case .plus15:
            let today = LimitPolicy.dayKey(now)
            s.bonusMinutes = (s.bonusDay == today ? s.bonusMinutes : 0) + 15
            s.bonusDay = today
        case .pauseNow:
            let ms = minutes.map { Int64(min(max($0, 5), maxPauseMinutes)) * 60_000 } ?? 12 * 3_600_000
            s.pauseUntil = now + ms
        case .pauseEnd: s.pauseUntil = 0
        case .bedtimeNow: s.bedtimeFrom = now
        case .bedtimeEnd: s.bedtimeFrom = 0
        }
    }

    public static func updateLimits(_ l: Limits, state s: inout ParentState, now: Int64) -> Outgoing {
        s.limits = l
        s.sent.limits = now
        return Outgoing(WireMessage.limitsUpdate, ["limits": WireCodec.limits(l, childName: s.childName, withAllowedApps: s.childTakesAllowedApps),
                                                   "revision": now])
    }

    /// 1.3.0: the child phone's settings (nudges, vibration, plate debug and always-on telemetry).
    public static func updateChildSettings(_ c: ChildSettings, state s: inout ParentState, now: Int64) -> Outgoing {
        var c = c
        c.revision = now
        // Mirrors Android FamilyActions.outgoingChildSettings: the legacy field stays on the wire,
        // but current parents never ask the child to disable diagnostic telemetry.
        c.detectionLog = true
        s.childSettings = c
        s.sent.settings = now
        return Outgoing(WireMessage.childSettings, ["settings": WireCodec.settings(c)])
    }

    /// 1.3.0: tells the child's phone this app manages the moved settings (it then hides them).
    public static func hello(versionName: String, versionCode: Int, state s: inout ParentState, now: Int64) -> Outgoing {
        s.helloSentAt = now
        return Outgoing(WireMessage.parentHello, WireCodec.hello(versionName: versionName, versionCode: versionCode, at: now))
    }

    /// Once a day is enough; also after pairing (helloSentAt reset to 0).
    public static func helloDue(_ s: ParentState, now: Int64) -> Bool { s.helloSentAt <= 0 || now - s.helloSentAt >= 86_400_000 || now < s.helloSentAt }

    public static func updateAgreement(_ a: Agreement, state s: inout ParentState, now: Int64) -> Outgoing {
        let clean = a.sanitized()
        s.agreement = clean
        return Outgoing(WireMessage.agreementUpdate, ["agreement": WireCodec.agreement(clean), "revision": now])
    }

    public static func updateProtection(_ p: ScreenProtection, state s: inout ParentState, now: Int64) -> Outgoing {
        var p = p
        p.revision = now
        s.protection = p
        s.sent.protection = now
        return Outgoing(WireMessage.protectionUpdate, ["protection": WireCodec.protection(p)])
    }

    /// Mirrors Android `FamilyActions.resumeAllProtection`: one action restores AI screen
    /// protection, turns keyboard nudges (and diagnostic telemetry) back on, and re-sends the
    /// preserved pre-pause limits. Clears `protectionPauseActive` locally.
    public static func resumeAllProtection(state s: inout ParentState, now: Int64) -> [Outgoing] {
        let protRev = max(now, max(s.protection.revision, s.sent.protection) + 1)
        let settingsRev = max(now, max(s.childSettings.revision, s.sent.settings) + 1)
        let limitsRev = max(now, s.sent.limits + 1)
        var p = s.protection
        p.enabled = true
        var c = s.childSettings
        c.keyboardNudges = true
        c.detectionLog = true
        let l = s.limits
        s.protectionPauseActive = false
        return [
            updateProtection(p, state: &s, now: protRev),
            updateChildSettings(c, state: &s, now: settingsRev),
            updateLimits(l, state: &s, now: limitsRev)
        ]
    }

    public static func requestAppList(now: Int64) -> Outgoing { Outgoing(WireMessage.appListRequest, ["at": now]) }

    public static func pin(_ r: PinRecord) -> Outgoing { Outgoing(WireMessage.pinUpdate, WireCodec.pin(r)) }

    // MARK: 4.0 SOS 2.0 outgoing (parent role)

    /// Parent phone: responds to an incident (SEEN / CAN_GO / CANNOT_GO / GOING).
    /// Fail closed (mirrors Android `FamilyMessageBuilders.sosRespond`): returns nil — sends
    /// nothing — when the incident is unknown or already resolved.
    public static func sosRespond(incidentId: String, response: SosResponse, alias: String? = nil,
                                  eventId: String, now: Int64, state s: ParentState) -> Outgoing? {
        guard let incident = s.sosIncidents.first(where: { $0.incident.id == incidentId }),
              incident.incident.isActive
        else { return nil }
        return Outgoing(WireMessage.sosResponse,
                        WireCodec.sosResponse(id: eventId, incidentId: incidentId, response: response,
                                              atMillis: now, alias: alias))
    }

    /// Parent phone: claims the primary responder role. 4.0 hardening: claim-only — `supersedesId`
    /// is kept for source compatibility but any non-nil value returns nil (sends nothing).
    public static func sosClaimPrimary(incidentId: String, alias: String? = nil, supersedesId: String? = nil,
                                       claimId: String, now: Int64) -> Outgoing? {
        if supersedesId != nil { return nil } // parent handoff/takeover no longer allowed
        return Outgoing(WireMessage.sosPrimary,
                        WireCodec.sosPrimary(id: claimId, incidentId: incidentId, claimedAt: now, alias: alias))
    }

    /// Parent phone: shares this phone's position for an active incident (opt-in, expiring).
    /// Fail closed (mirrors Android `FamilyMessageBuilders.sosShareLocation`): returns nil —
    /// sends nothing — when the incident is unknown/inactive, the coordinates are invalid
    /// (lat -90...90, lon -180...180, accuracy >= 0), or `expiresAt` is not in the future or
    /// exceeds `SosLocationShare.maxTtlMs` from `atMillis`.
    public static func sosShareLocation(incidentId: String, latitude: Double, longitude: Double,
                                        accuracy: Double, atMillis: Int64, expiresAt: Int64,
                                        shareId: String, now: Int64, state s: ParentState) -> Outgoing? {
        // (a) The incident must exist and be active.
        guard let incident = s.sosIncidents.first(where: { $0.incident.id == incidentId }),
              incident.incident.isActive
        else { return nil }
        // (b) Coordinates must be valid.
        guard (-90...90).contains(latitude), (-180...180).contains(longitude), accuracy >= 0,
              latitude.isFinite, longitude.isFinite, accuracy.isFinite
        else { return nil }
        // (c) expiresAt must be in the future and within the max TTL from atMillis.
        let maxExpires = atMillis + SosLocationShare.maxTtlMs
        guard expiresAt > now, expiresAt <= maxExpires else { return nil }
        return Outgoing(WireMessage.sosLocation,
                        WireCodec.sosLocation(id: shareId, incidentId: incidentId, lat: latitude, lon: longitude,
                                              accuracy: accuracy, at: atMillis, expiresAt: expiresAt))
    }

    /// Parent phone: sends an incident chat message (quick reply, or free text when allowed).
    /// The free-text gate is enforced HERE in the reducer, not only by the app layer. The single
    /// source is `sosFreeTextChildIds`: the authenticated incident creator's latest heartbeat cap,
    /// exactly like the receive gate in `handle`. Parent-side or another child's capability never
    /// enables free text; quick replies always work, and older/unknown children remain blocked.
    public static func sosChat(incidentId: String, kind: SosChatKind, text: String, alias: String? = nil,
                               messageId: String, now: Int64, state s: ParentState) -> Outgoing? {
        guard let incident = s.sosIncidents.first(where: { $0.incident.id == incidentId }),
              incident.incident.isActive
        else { return nil }
        let clean: String
        switch kind {
        case .quickReply:
            guard let q = SosQuickReply.fromWire(text) else { return nil }
            clean = q.rawValue
        case .freeText:
            guard !incident.incident.createdBy.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  s.sosFreeTextChildIds.contains(incident.incident.createdBy),
                  (s.sosFreeTextHeartbeatAt[incident.incident.createdBy] ?? 0) > 0,
                  (s.sosFreeTextHeartbeatAt[incident.incident.createdBy] ?? 0) <= now
            else { return nil }
            guard let t = SosRules.cleanFreeText(text) else { return nil }
            clean = t
        }
        return Outgoing(WireMessage.sosChat,
                        WireCodec.sosChat(id: messageId, incidentId: incidentId, kind: kind,
                                          text: clean, atMillis: now, alias: alias))
    }

    // MARK: 4.1.0 dispatcher demo outgoing (parent role)

    /// Parent phone: replies to the dispatcher in an incident chat. The dispatcher is a virtual
    /// family member, so this goes through the ordinary send path. Returns nil when the message
    /// or name is unusable. DEMO ONLY (docs/PAIRING_PROTOCOL.md §11).
    public static func dispatcherChatReply(incidentId: String, message: String, senderName: String,
                                           messageId: String, now: Int64,
                                           state s: inout ParentState) -> Outgoing? {
        guard let clean = DispatcherRules.cleanText(message, max: DispatcherRules.maxChatChars),
              let cleanName = DispatcherRules.cleanSenderName(senderName)
        else { return nil }
        let msg = DispatcherChatMessage(id: messageId, incidentId: incidentId, senderId: "local",
                                        senderName: cleanName, senderRole: .parent,
                                        message: clean, atMillis: now)
        if let next = DispatcherRules.applyChat(s.dispatcherChat, msg) { s.dispatcherChat = next }
        return Outgoing(WireMessage.dispatcherChat,
                        WireCodec.dispatcherChat(id: messageId, incidentId: incidentId,
                                                 senderName: cleanName, senderRole: .parent,
                                                 message: clean, atMillis: now))
    }

    // MARK: Saved places (never leave this phone)

    public static let maxPlaces = 8

    public static func addPlace(name: String, latitude: Double, longitude: Double, radiusM: Double = Geofence.defaultRadiusM,
                                state s: inout ParentState, now: Int64) -> Place? {
        let clean = String(name.split(whereSeparator: \.isWhitespace).joined(separator: " ").prefix(40))
        guard !clean.isEmpty, (-90...90).contains(latitude), (-180...180).contains(longitude) else { return nil }
        var id = "p\(now)", n = 1
        while s.places.contains(where: { $0.id == id }) { id = "p\(now)_\(n)"; n += 1 }
        let place = Place(id: id, name: clean, latitude: latitude, longitude: longitude, radiusM: min(max(radiusM, 50), 1000))
        s.places = Array((s.places + [place]).suffix(maxPlaces))
        let ids = Set(s.places.map(\.id))
        // The child may already be inside: seed it, so saving a place does not ring "arrived".
        let already = s.location.map { Geofence.update([place], insideBefore: [], $0).inside } ?? []
        s.insidePlaces = s.insidePlaces.intersection(ids).union(already)
        return place
    }

    public static func removePlace(id: String, state s: inout ParentState) {
        s.places.removeAll { $0.id == id }
        s.insidePlaces.remove(id)
    }
}
