import Foundation

/// Demo mode: a simulated Android child phone inside the parent app, for presenting without a
/// second phone or network. It speaks the real wire format — it receives the parent's actual
/// outgoing messages and answers with heartbeat / location / time_request / signal / app_list
/// messages that go through the same `ParentReducer.handle` as real ones — so the demo exercises
/// the real code paths. It follows a short script so a presentation has something to show.
public struct DemoChild: Sendable {
    public static let childName = "Bence"
    public static let senderId = "demo-child-device-000"

    /// Seconds after start of the scripted events.
    public static let requestAfter: Int64 = 20
    public static let signalAfter: Int64 = 50

    let startedAt: Int64
    var lastTick: Int64
    var usedMs: Int64
    var limits = Limits()
    var bonusMinutes = 0
    var bonusDay: Int64 = 0
    var pauseUntil: Int64 = 0
    var bedtimeFrom: Int64 = 0
    var protectionRunning = true
    var protection = ScreenProtection()
    var covered = 3
    var battery = 78
    var routeStep = 0
    var sentRequest = false
    var sentSignal = false
    var sentAppList = false
    var appListRequested = false
    var nextRequestId: Int64 = 0
    var pendingRequestId: Int64?
    var seq = 0
    var lastHeartbeat = ""
    // 1.3.0: the demo child is a 2.17 phone: it applies and reports revisions and settings.
    var settings = ChildSettings()
    var appliedLimits: Int64 = 0
    var device: ChildDeviceStatus = {
        var d = ChildDeviceStatus()
        d.overlay = true; d.notifications = true; d.keyboardEnabled = true; d.location = "always"
        d.uninstallProtection = false; d.batteryUnrestricted = true
        return d
    }()

    public init(now: Int64) {
        startedAt = now
        lastTick = now
        usedMs = 74 * 60_000
        protection.enabled = true
        limits.dailyLimitMinutes = 120
        // The same rules initialParentState shows, so the first report does not change them.
        limits.weekendLimitMinutes = 180
        limits.school.enabled = true
        limits.alwaysAllowed = ["com.duolingo"]
    }

    /// A believable parent state to start from, as if the phones had been paired for a week.
    public static func initialParentState(now: Int64) -> ParentState {
        var s = ParentState()
        s.childName = childName
        s.limits.dailyLimitMinutes = 120
        s.limits.weekendLimitMinutes = 180
        s.limits.school.enabled = true
        s.limits.alwaysAllowed = ["com.duolingo"]
        s.protection.enabled = true
        s.child.week = [95, 132, 88, 110, 64, 140, 74]
        s.child.lastSeenAt = now
        s.child.batteryPct = 78
        s.child.charging = false
        s.child.versionName = "2.17.0"
        s.child.versionCode = 70
        s.childCaps = Caps.all
        s.childApplied = AppliedRevisions()
        s.child.coveredToday = 3
        s.childProtectionRunning = true
        s.childUsageAccess = true
        s.usedMinutes = 74
        s.usedDayKey = LimitPolicy.dayKey(now)
        s.agreement = Agreement(rules: ["Vacsoránál nincs telefon", "Este 9 után a telefon a nappaliban alszik",
                                        "Ha valami rossz érzést kelt, szólok"],
                                parentConfirmedAt: now - 5 * 86_400_000, childConfirmedAt: now - 5 * 86_400_000)
        s.signals = [
            SafetySignal(category: .explicitImage, severity: .medium, atMillis: now - 3 * 3_600_000),
            SafetySignal(category: .personalData, severity: .low, atMillis: now - 26 * 3_600_000),
            SafetySignal(category: .explicitImage, severity: .medium, atMillis: now - 50 * 3_600_000)
        ]
        s.signalsSeenAt = now - 2 * 3_600_000
        s.requests = [TimeRequest(id: now - 30 * 3_600_000, minutes: 15, requestedAt: now - 30 * 3_600_000,
                                  status: .approved, reason: .finishGame, grantedMinutes: 15)]
        s.places = [Place(id: "demo-home", name: "Otthon", latitude: route.last!.0, longitude: route.last!.1),
                    Place(id: "demo-school", name: "Iskola", latitude: route.first!.0, longitude: route.first!.1)]
        s.insidePlaces = ["demo-school"]
        s.checkIns = [CheckIn(id: now - 50 * 60_000, kind: .arrived, atMillis: now - 50 * 60_000, place: "Iskola")]
        s.lastSyncAt = now
        return s
    }

    /// School → home through the city park (Budapest, Városliget), one point per tick.
    static let route: [(Double, Double)] = [
        (47.51420, 19.08350), (47.51355, 19.08200), (47.51290, 19.08050), (47.51210, 19.07900),
        (47.51130, 19.07760), (47.51050, 19.07610), (47.50980, 19.07470), (47.50905, 19.07320),
        (47.50830, 19.07180), (47.50760, 19.07040), (47.50700, 19.06920), (47.50660, 19.06850)
    ]

    // MARK: Parent → child

    /// Applies a message the parent sent, as the child's Android app would.
    public mutating func receive(_ out: Outgoing, now: Int64) {
        let b = JSONBody(out.body)
        switch out.type {
        case WireMessage.timeAnswer:
            guard let id = b.int64("requestId"), id == pendingRequestId else { return }
            pendingRequestId = nil
            if b.bool("approved") == true { addBonus(b.int("grantedMinutes") ?? 15, now: now) }
        case WireMessage.quickAction:
            guard let a = b.string("action").flatMap(WireCodec.QuickAction.init(rawValue:)) else { return }
            switch a {
            case .plus15: addBonus(15, now: now)
            case .pauseNow: pauseUntil = now + Int64(min(max(b.int("minutes") ?? 720, 5), 24 * 60)) * 60_000
            case .pauseEnd: pauseUntil = 0
            case .bedtimeNow: bedtimeFrom = now
            case .bedtimeEnd: bedtimeFrom = 0
            }
        case WireMessage.limitsUpdate:
            if let l = b.object("limits") {
                let keep = limits.alwaysAllowed
                limits = WireCodec.parseLimits(l)
                // As on Android 2.17: only `allowedApps` (the child's own apps) is read.
                if !l.has("allowedApps") { limits.alwaysAllowed = keep }
                appliedLimits = max(appliedLimits, b.int64("revision") ?? 0)
            }
        case WireMessage.childSettings:
            if let o = b.object("settings") {
                let next = WireCodec.parseSettings(o, base: settings)
                if next.revision >= settings.revision { settings = next }
            }
        case WireMessage.protectionUpdate:
            if let p = b.object("protection").map(WireCodec.parseProtection), p.revision >= protection.revision {
                protection = p
                protectionRunning = p.enabled
            }
        case WireMessage.appListRequest:
            appListRequested = true
        default:
            break
        }
    }

    mutating func addBonus(_ minutes: Int, now: Int64) {
        let today = LimitPolicy.dayKey(now)
        bonusMinutes = (bonusDay == today ? bonusMinutes : 0) + minutes
        bonusDay = today
    }

    /// Forces the scripted time request now (demo button).
    public mutating func askForTime(now: Int64) -> [Incoming] {
        guard pendingRequestId == nil else { return [] }
        sentRequest = true
        nextRequestId = now
        pendingRequestId = now
        return [message(WireMessage.timeRequest, ["id": now, "minutes": 30, "reason": RequestReason.homework.rawValue, "requestedAt": now], now)]
    }

    /// SOS from the child, with the current position (demo button).
    public mutating func sos(now: Int64) -> [Incoming] {
        let p = DemoChild.route[min(routeStep, DemoChild.route.count - 1)]
        let loc: [String: Any] = ["lat": p.0, "lon": p.1, "accuracy": 12.0, "speed": 1.2, "at": now]
        var sig: [String: Any] = ["category": SignalCategory.sos.rawValue, "severity": Severity.high.rawValue, "atMillis": now]
        sig["lat"] = p.0; sig["lon"] = p.1; sig["accuracy"] = 12.0; sig["speed"] = 1.2; sig["locAt"] = now
        return [message(WireMessage.location, loc, now), message(WireMessage.signal, sig, now)]
    }

    // MARK: Child → parent

    /// What the child's phone sends since the last tick. Call every few seconds.
    public mutating func tick(now: Int64) -> [Incoming] {
        var out: [Incoming] = []
        let elapsed = max(now - lastTick, 0)
        lastTick = now
        let blocked = pauseUntil > now || bedtimeFrom > 0
        // Screen time runs 10× faster than the clock, so the ring visibly moves during a demo.
        if !blocked { usedMs += elapsed * 10 }
        if protectionRunning, !blocked, Int64.random(in: 0..<100) < 4 { covered += 1 }
        battery = max(12, 78 - Int((now - startedAt) / 120_000)) // 1 % every 2 minutes

        if !sentAppList || appListRequested {
            sentAppList = true
            appListRequested = false
            out.append(message(WireMessage.appList, ["apps": DemoChild.apps.map { ["p": $0.0, "l": $0.1] }, "at": now], now))
        }

        if routeStep < DemoChild.route.count {
            let p = DemoChild.route[routeStep]
            routeStep += 1
            let speed = routeStep < DemoChild.route.count ? 1.4 : 0.0
            out.append(message(WireMessage.location, ["lat": p.0, "lon": p.1, "accuracy": 9.0, "speed": speed, "at": now], now))
        }

        let used = Int(usedMs / 60_000)
        var week = [95, 132, 88, 110, 64, 140]
        week.append(used)
        let hb: [String: Any] = [
            "usedMinutes": used, "dayKey": LimitPolicy.dayKey(now), "week": week,
            "limitMinutes": limits.dailyLimitMinutes, "bonusMinutes": bonusMinutes, "bonusDay": bonusDay,
            "pauseUntil": pauseUntil, "bedtimeFrom": bedtimeFrom, "childName": DemoChild.childName,
            "screenProtection": protectionRunning, "usageAccess": true, "versionCode": 70, "versionName": "2.17.0",
            "coveredToday": covered, "battery": (battery / 5) * 5, "charging": false,
            "caps": Caps.all.sorted(),
            "applied": ["limits": appliedLimits, "protection": protection.revision, "settings": settings.revision],
            "limitsNow": WireCodec.limits(limits, childName: "", withAllowedApps: true),
            "protectionNow": WireCodec.protection(protection),
            "settingsNow": WireCodec.settings(settings),
            "device": WireCodec.device(device)
        ]
        let fingerprint = "\(used)|\(bonusMinutes)|\(pauseUntil)|\(bedtimeFrom)|\(protectionRunning)|\(covered)|\(battery / 5)|\(limits.dailyLimitMinutes)|\(appliedLimits)|\(protection.revision)|\(settings.revision)"
        if fingerprint != lastHeartbeat {
            lastHeartbeat = fingerprint
            out.append(message(WireMessage.heartbeat, hb, now))
        }

        if !sentRequest, now - startedAt >= DemoChild.requestAfter * 1000 { out += askForTime(now: now) }
        if !sentSignal, now - startedAt >= DemoChild.signalAfter * 1000 {
            sentSignal = true
            out.append(message(WireMessage.signal, ["category": SignalCategory.bullying.rawValue, "severity": Severity.medium.rawValue, "atMillis": now], now))
        }
        return out
    }

    mutating func message(_ type: String, _ body: [String: Any], _ now: Int64) -> Incoming {
        seq += 1
        let msg = (try? WireMessage(type: type, object: body, sentAt: now)) ?? WireMessage(type: type, body: Data("{}".utf8), sentAt: now)
        return Incoming(id: "demo-\(seq)", sender: DemoChild.senderId, message: msg)
    }

    static let apps: [(String, String)] = [
        ("com.zhiliaoapp.musically", "TikTok"), ("com.instagram.android", "Instagram"), ("com.google.android.youtube", "YouTube"),
        ("com.snapchat.android", "Snapchat"), ("com.whatsapp", "WhatsApp"), ("com.discord", "Discord"),
        ("com.roblox.client", "Roblox"), ("com.mojang.minecraftpe", "Minecraft"), ("com.android.chrome", "Chrome"),
        ("com.spotify.music", "Spotify"), ("com.duolingo", "Duolingo"), ("org.telegram.messenger", "Telegram")
    ]
}
