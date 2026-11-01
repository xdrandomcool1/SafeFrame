import Foundation
import SafeFrameKit
import SafeFrameSync

/// Every state change goes through here, whether it starts in the app, a widget/control button,
/// a notification action, the watch or an incoming message. Local state is updated first
/// (works offline), then the encrypted message is queued.
enum FamilyActions {

    // MARK: Child

    static func requestMoreTime(minutes: Int, reason: RequestReason?, now: Date = Date()) async {
        var created: TimeRequest?
        SharedStore.update { s in
            guard !s.requests.contains(where: { $0.status == .pending }) else { return }
            let r = TimeRequest(id: now.millis, minutes: minutes, requestedAt: now.millis, reason: reason)
            s.requests = Array(([r] + s.requests).prefix(50))
            created = r
        }
        if let r = created { await SyncService.shared.send(WireMessage.timeRequest, Wire.timeRequest(r)) }
    }

    static func sendSignal(_ signal: SafetySignal) async {
        await SyncService.shared.send(WireMessage.signal, Wire.signal(signal))
    }

    /// Signals recorded by the keyboard or the monitor since the last sync (category + time only).
    static func sendNewSignals() async {
        let state = SharedStore.loadState()
        guard state.role == .child else { return }
        let key = "last_signal_sent_at"
        let last = Int64(AppGroup.defaults.double(forKey: key))
        let fresh = state.signals.filter { $0.atMillis > last }.sorted { $0.atMillis < $1.atMillis }
        for s in fresh { await sendSignal(s) }
        if let newest = fresh.last { AppGroup.defaults.set(Double(newest.atMillis), forKey: key) }
    }

    static func heartbeat() async {
        let state = SharedStore.loadState()
        guard state.role == .child else { return }
        await SyncService.shared.send(WireMessage.heartbeat, Wire.heartbeat(state: state, usage: SharedStore.loadUsage()))
    }

    /// Child phone: the newest position, at most once a minute (LocationReporter throttles).
    /// Sends this phone's PIN record so every family phone opens the parent view with the same PIN.
    /// `newest` (pairing): this phone's PIN becomes the family's even if the other set one later.
    static func sendPin(newest: Bool = false) async {
        if newest { PinVault.restamp() }
        guard let r = PinVault.record else { return }
        await SyncService.shared.send(WireMessage.pinUpdate, [
            "salt": Base64URL.encode(r.salt), "hash": Base64URL.encode(r.hash), "iter": Int(r.rounds), "at": r.setAt
        ])
    }

    static func shareLocation(_ l: ChildLocation) async {
        guard SharedStore.loadState().role == .child else { return }
        SharedStore.update { $0.location = l }
        await SyncService.shared.send(WireMessage.location, Wire.location(l))
    }

    // MARK: Parent

    static func answer(requestId: Int64, approve: Bool, granted: Int? = nil, now: Date = Date()) async {
        var minutes = 0
        SharedStore.update { s in
            guard let i = s.requests.firstIndex(where: { $0.id == requestId }) else { return }
            minutes = min(max(granted ?? s.requests[i].minutes, TimeRequest.minMinutes), TimeRequest.maxMinutes)
            s.requests[i].status = approve ? .approved : .denied
            s.requests[i].grantedMinutes = approve ? minutes : nil
            if approve && s.role == .child { addBonus(&s, minutes, now: now) } // local parent mode on the child's phone
        }
        await SyncService.shared.send(WireMessage.timeAnswer, Wire.timeAnswer(requestId: requestId, approved: approve, granted: minutes))
    }

    static func quick(_ action: Wire.QuickAction, now: Date = Date()) async {
        SharedStore.update { s in apply(action, to: &s, now: now) }
        await SyncService.shared.send(WireMessage.quickAction, Wire.quickAction(action, at: now.millis))
    }

    static func updateLimits(_ limits: Limits, now: Date = Date()) async {
        SharedStore.update { $0.limits = limits }
        var body = Wire.encodable("limits", limits, revision: now.millis)
        let name = SharedStore.loadState().childName
        if !name.isEmpty { body["childName"] = name } // the parent names the child
        await SyncService.shared.send(WireMessage.limitsUpdate, body)
    }

    static func updateAgreement(_ agreement: Agreement, now: Date = Date()) async {
        SharedStore.update { $0.agreement = agreement }
        await SyncService.shared.send(WireMessage.agreementUpdate, Wire.encodable("agreement", agreement, revision: now.millis))
    }

    // MARK: Shared rules

    static func addBonus(_ s: inout FamilyState, _ minutes: Int, now: Date) {
        let today = LimitPolicy.dayKey(now.millis)
        s.bonusMinutes = (s.bonusDay == today ? s.bonusMinutes : 0) + minutes
        s.bonusDay = today
    }

    static func apply(_ action: Wire.QuickAction, to s: inout FamilyState, now: Date) {
        switch action {
        case .plus15: addBonus(&s, 15, now: now)
        case .pauseNow: s.pauseUntil = now.millis + 12 * 3_600_000
        case .pauseEnd: s.pauseUntil = 0
        case .bedtimeNow: s.bedtimeFrom = now.millis
        case .bedtimeEnd: s.bedtimeFrom = 0
        }
    }

    /// Applies one decrypted message. Idempotent: request ids and grants are only applied once.
    static func handle(_ incoming: Incoming, now: Date = Date()) {
        let body = (try? JSONSerialization.jsonObject(with: incoming.message.body)) as? [String: Any] ?? [:]
        func int64(_ k: String) -> Int64? { (body[k] as? NSNumber)?.int64Value }
        func int(_ k: String) -> Int? { (body[k] as? NSNumber)?.intValue }

        if incoming.message.type == WireMessage.pinUpdate {
            // Either direction, newest wins (PinVault.adopt checks the time).
            if let salt = (body["salt"] as? String).flatMap(Base64URL.decode), let hash = (body["hash"] as? String).flatMap(Base64URL.decode),
               let iter = int("iter"), let at = int64("at") {
                PinVault.adopt(.init(salt: salt, hash: hash, rounds: UInt32(clamping: iter), setAt: at))
            }
            return
        }

        SharedStore.update { s in
            switch incoming.message.type {
            case WireMessage.timeRequest where s.role == .parent:
                guard let id = int64("id"), !s.requests.contains(where: { $0.id == id }) else { return }
                let r = TimeRequest(id: id, minutes: int("minutes") ?? 15, requestedAt: int64("requestedAt") ?? now.millis,
                                    reason: (body["reason"] as? String).flatMap(RequestReason.init(rawValue:)))
                s.requests = Array(([r] + s.requests).prefix(50))

            case WireMessage.timeAnswer where s.role == .child:
                guard let id = int64("requestId"), let i = s.requests.firstIndex(where: { $0.id == id }),
                      s.requests[i].status == .pending else { return } // a retried answer never grants twice
                let approved = body["approved"] as? Bool ?? false
                let granted = int("grantedMinutes") ?? s.requests[i].minutes
                s.requests[i].status = approved ? .approved : .denied
                s.requests[i].grantedMinutes = approved ? granted : nil
                if approved { addBonus(&s, granted, now: now) }

            case WireMessage.signal where s.role == .parent:
                guard let c = (body["category"] as? String).flatMap(SignalCategory.init(rawValue:)),
                      let sev = (body["severity"] as? String).flatMap(Severity.init(rawValue:)),
                      let at = int64("atMillis"),
                      !s.signals.contains(where: { $0.category == c && $0.atMillis == at }) else { return }
                s.signals.insert(SafetySignal(category: c, severity: sev, atMillis: at), at: 0)
                s.signals = Array(s.signals.prefix(200))

            case WireMessage.limitsUpdate where s.role == .child:
                if let raw = body["limits"], let data = try? JSONSerialization.data(withJSONObject: raw),
                   let limits = try? JSONDecoder().decode(Limits.self, from: data) { s.limits = limits }
                if let name = body["childName"] as? String, !name.isEmpty { s.childName = name }

            case WireMessage.agreementUpdate:
                if let raw = body["agreement"], let data = try? JSONSerialization.data(withJSONObject: raw),
                   let a = try? JSONDecoder().decode(Agreement.self, from: data) { s.agreement = a }

            case WireMessage.quickAction where s.role == .child:
                if let a = (body["action"] as? String).flatMap(Wire.QuickAction.init(rawValue:)) {
                    apply(a, to: &s, now: Date(millis: int64("at") ?? now.millis))
                }

            case WireMessage.location where s.role == .parent:
                guard let lat = body["lat"] as? Double, let lon = body["lon"] as? Double, let at = int64("at"),
                      abs(lat) <= 90, abs(lon) <= 180, at > (s.location?.atMillis ?? 0) else { return }
                s.location = ChildLocation(latitude: lat, longitude: lon, accuracy: body["accuracy"] as? Double ?? 0,
                                           speed: body["speed"] as? Double ?? -1, atMillis: at)

            case WireMessage.heartbeat where s.role == .parent:
                if let name = body["childName"] as? String, !name.isEmpty { s.childName = name }
                s.limits.dailyLimitMinutes = int("limitMinutes") ?? s.limits.dailyLimitMinutes
                s.bonusMinutes = int("bonusMinutes") ?? s.bonusMinutes
                s.bonusDay = int64("bonusDay") ?? s.bonusDay
                s.pauseUntil = int64("pauseUntil") ?? s.pauseUntil
                s.bedtimeFrom = int64("bedtimeFrom") ?? s.bedtimeFrom
                var u = SharedStore.loadUsage(now: now)
                u.usedMinutes = int("usedMinutes") ?? u.usedMinutes
                if let week = body["week"] as? [Int], week.count == 7 { u.week = week }
                SharedStore.saveUsage(u)

            default:
                break
            }
        }
    }
}
