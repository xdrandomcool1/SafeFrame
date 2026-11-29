import Foundation

/// Read-only view of a decoded JSON object that copes with how Foundation hands numbers back on
/// each platform (NSNumber on Apple, native Int/Double/Bool on Linux).
public struct JSONBody: @unchecked Sendable {
    public let raw: [String: Any]
    public init(_ raw: [String: Any]) { self.raw = raw }
    public init(data: Data) { raw = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:] }

    public func has(_ k: String) -> Bool { raw[k] != nil && !(raw[k] is NSNull) }

    public func int64(_ k: String) -> Int64? { JSONBody.number(raw[k]).map { Int64($0) } }
    public func int(_ k: String) -> Int? { JSONBody.number(raw[k]).map { Int(clamping: Int64($0)) } }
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
    public static func limits(_ l: Limits, childName: String) -> [String: Any] {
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
        l.alwaysAllowed = Set(JSONBody.strings(o.raw["alwaysAllowed"]))
        return l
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

    public static func timeAnswer(requestId: Int64, approved: Bool, granted: Int) -> [String: Any] {
        ["requestId": requestId, "approved": approved, "grantedMinutes": granted]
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
}
