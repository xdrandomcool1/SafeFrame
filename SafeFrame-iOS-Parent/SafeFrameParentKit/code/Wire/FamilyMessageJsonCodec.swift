import Foundation

/// Read-only view of a decoded JSON object that copes with how Foundation hands numbers back on
/// each platform (NSNumber on Apple, native Int/Double/Bool on Linux).
public struct JSONBody: @unchecked Sendable {
    public let raw: [String: Any]
    public init(_ raw: [String: Any]) { self.raw = raw }
    public init(data: Data) { raw = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:] }

    public func has(_ k: String) -> Bool { raw[k] != nil && !(raw[k] is NSNull) }

    public func int64(_ k: String) -> Int64? { JSONBody.int64Value(raw[k]) }
    public func int(_ k: String) -> Int? { JSONBody.int64Value(raw[k]).map { Int(clamping: $0) } }
    public func double(_ k: String) -> Double? { JSONBody.number(raw[k]) }
    public func string(_ k: String) -> String? { raw[k] as? String }
    public func object(_ k: String) -> JSONBody? { (raw[k] as? [String: Any]).map(JSONBody.init) }
    public func array(_ k: String) -> [Any]? { raw[k] as? [Any] }

    public func bool(_ k: String) -> Bool? {
        guard let v = raw[k], JSONBody.isBoolean(v) else { return nil }
        return (v as? Bool) ?? (v as? NSNumber)?.boolValue
    }

    /// JSON true/false, not a number. Apple: CFBoolean; Linux: Swift Bool or `__NSCFBoolean`.
    static func isBoolean(_ v: Any) -> Bool {
        #if canImport(Darwin)
        if let n = v as? NSNumber { return CFGetTypeID(n) == CFBooleanGetTypeID() }
        return false
        #else
        return type(of: v) == Bool.self || String(describing: type(of: v)).contains("Boolean")
        #endif
    }

    /// Extracts an `Int64` without routing exact 64-bit integers through `Double` or trapping on
    /// out-of-range floats (e.g. `Int64.max`, `UInt64.max`, `1e30`, `NaN`, `Inf`).
    static func int64Value(_ v: Any?) -> Int64? {
        guard let v, !(v is NSNull), !isBoolean(v) else { return nil }
        #if canImport(Darwin)
        if let n = v as? NSNumber {
            if CFNumberIsFloatType(n) {
                let d = n.doubleValue
                guard d.isFinite, d >= -9223372036854775808.0, d < 9223372036854775808.0 else { return nil }
                return Int64(d)
            }
            if n.compare(NSNumber(value: Int64.max)) == .orderedDescending ||
               n.compare(NSNumber(value: Int64.min)) == .orderedAscending {
                return nil
            }
            return n.int64Value
        }
        #endif
        if let i = v as? Int64 { return i }
        if let i = v as? Int { return Int64(i) }
        if let i = v as? Int32 { return Int64(i) }
        if let i = v as? UInt64 { return Int64(exactly: i) }
        if let i = v as? UInt { return Int64(exactly: i) }
        if let d = v as? Double {
            guard d.isFinite, d >= -9223372036854775808.0, d < 9223372036854775808.0 else { return nil }
            return Int64(d)
        }
        return nil
    }

    static func number(_ v: Any?) -> Double? {
        guard let v, !(v is NSNull), !isBoolean(v) else { return nil }
        if let n = v as? NSNumber { return n.doubleValue }
        if let i = v as? Int { return Double(i) }
        if let i = v as? Int64 { return Double(i) }
        if let d = v as? Double { return d }
        return nil
    }

    static func strings(_ v: Any?) -> [String] { (v as? [Any] ?? []).compactMap { $0 as? String } }
}

/// Message bodies in the exact shape the Android app sends and parses (sync/FamilyActions.kt).
public enum WireCodec {

    public enum QuickAction: String, CaseIterable, Sendable {
        case plus15 = "PLUS_15", pauseNow = "PAUSE_NOW", pauseEnd = "PAUSE_END", bedtimeNow = "BEDTIME_NOW", bedtimeEnd = "BEDTIME_END"
    }

    static func schedule(_ s: Schedule) -> [String: Any] {
        ["startMinute": s.startMinute, "endMinute": s.endMinute, "enabled": s.enabled]
    }

    static func parseSchedule(_ o: JSONBody?, default d: Schedule) -> Schedule {
        guard let o else { return d }
        return Schedule(startMinute: o.int("startMinute") ?? d.startMinute, endMinute: o.int("endMinute") ?? d.endMinute,
                        enabled: o.bool("enabled") ?? d.enabled)
    }

    /// `limits` object; the parent names the child, so `childName` travels with it.
    /// `withAllowedApps` (1.3.0): add `allowedApps`, picked from the child's own app list — only
    /// once the child's phone announced `Caps.allowedApps`, so an older child is never sent a list
    /// it would misread. The old `alwaysAllowed` key stays for older readers (they ignore it).
    public static func limits(_ l: Limits, childName: String, withAllowedApps: Bool = false) -> [String: Any] {
        var o: [String: Any] = [
            "dailyLimitMinutes": l.dailyLimitMinutes,
            "downtime": schedule(l.downtime),
            "alwaysAllowed": l.alwaysAllowed.sorted(),
            "blockedCategories": l.blockedCategories.map(\.rawValue).sorted(),
            "weekendLimitMinutes": l.weekendLimitMinutes,
            "downtimeWeekends": l.downtimeWeekends,
            "school": schedule(l.school),
            "schoolBlocked": l.schoolBlocked.map(\.rawValue).sorted()
        ]
        let name = cleanChildName(childName)
        if !name.isEmpty { o["childName"] = name }
        if withAllowedApps { o["allowedApps"] = l.alwaysAllowed.sorted() }
        return o
    }

    public static func parseLimits(_ o: JSONBody) -> Limits {
        var l = Limits()
        l.dailyLimitMinutes = min(max(o.int("dailyLimitMinutes") ?? 120, 0), Limits.maxLimitMinutes)
        let weekend = o.int("weekendLimitMinutes") ?? Limits.sameAsWeekday
        l.weekendLimitMinutes = weekend < 0 ? Limits.sameAsWeekday : min(weekend, Limits.maxLimitMinutes)
        l.downtimeWeekends = o.bool("downtimeWeekends") ?? true
        l.downtime = parseSchedule(o.object("downtime"), default: l.downtime)
        l.school = parseSchedule(o.object("school"), default: l.school)
        if o.has("schoolBlocked") { l.schoolBlocked = Set(JSONBody.strings(o.raw["schoolBlocked"]).compactMap(AppCategory.init(rawValue:))) }
        l.blockedCategories = Set(JSONBody.strings(o.raw["blockedCategories"]).compactMap(AppCategory.init(rawValue:)))
        // 1.3.0: a child's `limitsNow` names its own apps in `allowedApps`; prefer it.
        l.alwaysAllowed = Set(JSONBody.strings(o.raw[o.has("allowedApps") ? "allowedApps" : "alwaysAllowed"]).filter { !$0.isEmpty }.prefix(400))
        return l
    }

    // MARK: 1.3.0 remote control (Android 2.17.0, RemoteControl.swift)

    public static func settings(_ c: ChildSettings) -> [String: Any] {
        ["keyboardNudges": c.keyboardNudges, "haptics": c.haptics, "plateDebug": c.plateDebug,
         "detectionLog": c.detectionLog, "revision": c.revision]
    }

    /// Missing keys keep `base`: a sender never switches something it did not mention.
    public static func parseSettings(_ o: JSONBody, base: ChildSettings = ChildSettings()) -> ChildSettings {
        ChildSettings(keyboardNudges: o.bool("keyboardNudges") ?? base.keyboardNudges, haptics: o.bool("haptics") ?? base.haptics,
                      plateDebug: o.bool("plateDebug") ?? base.plateDebug, detectionLog: o.bool("detectionLog") ?? base.detectionLog,
                      revision: o.int64("revision") ?? 0)
    }

    public static func device(_ d: ChildDeviceStatus) -> [String: Any] {
        var o: [String: Any] = [:]
        if let v = d.overlay { o["overlay"] = v }
        if let v = d.notifications { o["notifications"] = v }
        if let v = d.keyboardEnabled { o["keyboard"] = v }
        if let v = d.location { o["location"] = v }
        if let v = d.uninstallProtection { o["uninstallProtection"] = v }
        if let v = d.batteryUnrestricted { o["battery"] = v }
        if let v = d.dns { o["dns"] = v }
        if let v = d.detectionLogFailing { o["detLogFailing"] = v }
        if let v = d.detectionLogSentAt { o["detLogAt"] = v }
        return o
    }

    public static func parseDevice(_ o: JSONBody) -> ChildDeviceStatus {
        var d = ChildDeviceStatus()
        d.overlay = o.bool("overlay")
        d.notifications = o.bool("notifications")
        d.keyboardEnabled = o.bool("keyboard")
        d.location = o.string("location").flatMap { ["always", "foreground", "off"].contains($0) ? $0 : nil }
        d.uninstallProtection = o.bool("uninstallProtection")
        d.batteryUnrestricted = o.bool("battery")
        d.dns = o.string("dns").flatMap { ["running", "consent", "off"].contains($0) ? $0 : nil }
        d.detectionLogFailing = o.bool("detLogFailing")
        d.detectionLogSentAt = o.int64("detLogAt").flatMap { $0 > 0 ? $0 : nil }
        return d
    }

    /// `parent_hello`: platform, version and the features this app manages.
    /// `versionCode` is the real iOS build number (`CFBundleVersion`), passed in by the app
    /// layer — the package cannot read `Bundle.main` (and must stay testable on Linux).
    public static func hello(versionName: String, versionCode: Int, at: Int64) -> [String: Any] {
        ["platform": "ios", "versionCode": versionCode, "versionName": versionName, "caps": Caps.all.sorted(), "at": at]
    }

    public static func protection(_ p: ScreenProtection) -> [String: Any] {
        ["enabled": p.enabled, "allApps": p.allApps, "apps": p.watchedApps.sorted(), "frequency": p.frequency.rawValue,
         "familyDns": FamilyDns(rawValue: p.familyDns) != nil ? p.familyDns : "", "revision": p.revision]
    }

    public static func parseProtection(_ o: JSONBody) -> ScreenProtection {
        var p = ScreenProtection()
        p.enabled = o.bool("enabled") ?? false
        p.allApps = o.bool("allApps") ?? true
        p.watchedApps = Set(JSONBody.strings(o.raw["apps"]).filter { !$0.isEmpty })
        p.frequency = ScanFrequency(rawValue: o.string("frequency") ?? "") ?? .realtime
        let dns = o.string("familyDns") ?? ""
        p.familyDns = FamilyDns(rawValue: dns) != nil ? dns : ""
        p.revision = o.int64("revision") ?? 0
        return p
    }

    public static func agreement(_ a: Agreement) -> [String: Any] {
        var o: [String: Any] = ["rules": a.rules]
        if let p = a.parentConfirmedAt { o["parentConfirmedAt"] = p }
        if let c = a.childConfirmedAt { o["childConfirmedAt"] = c }
        return o
    }

    public static func parseAgreement(_ o: JSONBody) -> Agreement {
        Agreement(rules: JSONBody.strings(o.raw["rules"]),
                  parentConfirmedAt: o.int64("parentConfirmedAt").flatMap { $0 > 0 ? $0 : nil },
                  childConfirmedAt: o.int64("childConfirmedAt").flatMap { $0 > 0 ? $0 : nil }).sanitized()
    }

    public static func timeAnswer(requestId: Int64, approved: Bool, granted: Int, note: String? = nil) -> [String: Any] {
        withNote(["requestId": requestId, "approved": approved, "grantedMinutes": granted], note)
    }

    public static func pauseAnswer(requestId: Int64, approved: Bool, note: String? = nil) -> [String: Any] {
        withNote(["requestId": requestId, "approved": approved], note)
    }

    /// 1.7.2: the `note` key is there only when there is a note.
    private static func withNote(_ body: [String: Any], _ note: String?) -> [String: Any] {
        var o = body
        if let n = AnswerNote.clean(note) { o["note"] = n }
        return o
    }

    public static func quick(_ a: QuickAction, at: Int64, minutes: Int?) -> [String: Any] {
        var o: [String: Any] = ["action": a.rawValue, "at": at]
        if let minutes { o["minutes"] = minutes }
        return o
    }

    public static func pin(_ r: PinRecord) -> [String: Any] {
        ["salt": Base64URL.encode(r.salt), "hash": Base64URL.encode(r.hash), "iter": Int(r.iterations), "at": r.setAt]
    }

    public static func parsePin(_ b: JSONBody) -> PinRecord? {
        guard let salt = b.string("salt").flatMap(Base64URL.decode), let hash = b.string("hash").flatMap(Base64URL.decode),
              let iter = b.int("iter"), let at = b.int64("at") else { return nil }
        return PinRecord(salt: salt, hash: hash, iterations: UInt32(clamping: iter), setAt: at)
    }

    public static func location(_ l: ChildLocation) -> [String: Any] {
        ["lat": l.latitude, "lon": l.longitude, "accuracy": l.accuracy, "speed": l.speed, "at": l.atMillis]
    }

    // MARK: 4.0 SOS 2.0 (SosIncidentModels.swift, docs/PAIRING_PROTOCOL.md §10)

    public static func sosIncident(id: String, createdAt: Int64) -> [String: Any] {
        ["id": id, "createdAt": createdAt]
    }

    public static func sosResponse(id: String, incidentId: String, response: SosResponse,
                                   atMillis: Int64, alias: String? = nil) -> [String: Any] {
        var o: [String: Any] = ["id": id, "incidentId": incidentId, "response": response.rawValue, "atMillis": atMillis]
        if let a = SosRules.cleanAlias(alias) { o["alias"] = a }
        return o
    }

    /// 4.0: claim-only — supersedesId is no longer emitted; kept for source compatibility.
    public static func sosPrimary(id: String, incidentId: String, claimedAt: Int64,
                                  alias: String? = nil, supersedesId: String? = nil) -> [String: Any] {
        var o: [String: Any] = ["id": id, "incidentId": incidentId, "claimedAt": claimedAt]
        if let a = SosRules.cleanAlias(alias) { o["alias"] = a }
        return o
    }

    /// 4.0: child-gated primary acceptance body.
    public static func sosPrimaryAccept(incidentId: String, claimId: String, acceptedAt: Int64) -> [String: Any] {
        ["incidentId": incidentId, "claimId": claimId, "acceptedAt": acceptedAt]
    }

    public static func sosLocation(id: String, incidentId: String, lat: Double, lon: Double,
                                   accuracy: Double, at: Int64, expiresAt: Int64) -> [String: Any] {
        ["id": id, "incidentId": incidentId, "lat": lat, "lon": lon, "accuracy": accuracy,
         "at": at, "expiresAt": expiresAt]
    }

    public static func sosChat(id: String, incidentId: String, kind: SosChatKind, text: String,
                               atMillis: Int64, alias: String? = nil) -> [String: Any] {
        var o: [String: Any] = ["id": id, "incidentId": incidentId, "kind": kind.rawValue,
                                "text": text, "atMillis": atMillis]
        if let a = SosRules.cleanAlias(alias) { o["alias"] = a }
        return o
    }

    public static func sosResolve(incidentId: String, resolvedAt: Int64) -> [String: Any] {
        ["incidentId": incidentId, "resolvedAt": resolvedAt]
    }

    // MARK: 4.1.0 dispatcher demo (DispatcherModels.swift, docs/PAIRING_PROTOCOL.md §11)
    // DEMO ONLY: the dispatcher is simulated, not a real emergency service.

    public static func dispatcherChat(id: String, incidentId: String, senderName: String,
                                      senderRole: DispatcherSenderRole, message: String,
                                      atMillis: Int64) -> [String: Any] {
        ["id": id, "incidentId": incidentId, "senderName": senderName,
         "senderRole": senderRole.rawValue, "message": message, "atMillis": atMillis]
    }

    public static func dispatcherStatus(incidentId: String, status: DispatcherStatus,
                                        message: String? = nil, estimatedArrivalMin: Int? = nil,
                                        atMillis: Int64) -> [String: Any] {
        var o: [String: Any] = ["incidentId": incidentId, "status": status.rawValue, "atMillis": atMillis]
        if let message { o["message"] = message }
        if let estimatedArrivalMin { o["estimatedArrivalMin"] = estimatedArrivalMin }
        return o
    }

    public static func witnessReportAlert(incidentId: String, reportId: String, hasPhoto: Bool,
                                          description: String? = nil, lat: Double? = nil,
                                          lon: Double? = nil, atMillis: Int64) -> [String: Any] {
        var o: [String: Any] = ["incidentId": incidentId, "reportId": reportId,
                                 "hasPhoto": hasPhoto, "atMillis": atMillis]
        if let description { o["description"] = description }
        if let lat, let lon { o["lat"] = lat; o["lon"] = lon }
        return o
    }
}
