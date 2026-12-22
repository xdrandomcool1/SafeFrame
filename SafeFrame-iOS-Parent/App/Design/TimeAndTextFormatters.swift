import Foundation
import os
import SafeFrameParentKit
import SwiftUI

/// Hungarian texts and formats exactly as the Android app has them (res/values/strings*.xml, Format.kt).
enum Fmt {
    static let hu = Locale(identifier: "hu_HU")

    /// duration_m / duration_h / duration_hm: "45 perc", "2 óra", "2 ó 15 p".
    static func minutes(_ m: Int) -> String {
        let h = m / 60, r = m % 60
        if h == 0 { return "\(r) perc" }
        return r == 0 ? "\(h) óra" : "\(h) ó \(r) p"
    }

    /// formatClock: "21:00", "8:30".
    static func clock(_ minuteOfDay: Int) -> String { String(format: "%d:%02d", minuteOfDay / 60, minuteOfDay % 60) }

    /// One formatter per pattern, kept: making one costs far more than using it, and a page shows
    /// a dozen dates. Formatting is thread-safe; the lock guards only the table.
    private static let formatters = OSAllocatedUnfairLock(uncheckedState: [String: DateFormatter]())

    private static func formatter(_ format: String) -> DateFormatter {
        formatters.withLockUnchecked { table in
            if let f = table[format] { return f }
            let f = DateFormatter()
            f.locale = hu
            f.timeZone = .autoupdatingCurrent
            f.dateFormat = format
            table[format] = f
            return f
        }
    }

    static func time(_ millis: Int64) -> String { formatter("H:mm").string(from: Date(millis: millis)) }

    /// formatSignalTime: "21:40" today, "tegnap 21:40", otherwise date and time.
    static func signalTime(_ millis: Int64) -> String {
        let d = Date(millis: millis)
        let cal = Calendar.current
        if cal.isDateInToday(d) { return time(millis) }
        if cal.isDateInYesterday(d) { return "tegnap \(time(millis))" }
        return formatter("MMM d. H:mm").string(from: d)
    }

    static func date(_ millis: Int64) -> String { formatter("yyyy. MMM d.").string(from: Date(millis: millis)) }

    /// today_date_pattern "EEEE, MMM d.", first letter upper case: "Péntek, nov. 27."
    static func todayLabel(_ millis: Int64) -> String {
        let s = formatter("EEEE, MMM d.").string(from: Date(millis: millis))
        return s.prefix(1).uppercased() + s.dropFirst()
    }

    /// "3 perce", "2 órája", like DateUtils.getRelativeTimeSpanString in Hungarian.
    static func relative(_ millis: Int64, now: Int64 = Date().millis) -> String {
        let s = max(0, now - millis) / 1000
        if s < 60 { return "épp most" }
        if s < 3600 { return "\(s / 60) perce" }
        if s < 86_400 { return "\(s / 3600) órája" }
        if s < 2 * 86_400 { return "tegnap" }
        return "\(s / 86_400) napja"
    }

    /// Short weekday names, oldest first, the last one today ("H", "K", "Sze", …).
    static func weekLabels(count: Int, now: Int64) -> [String] {
        let f = formatter("EEEEEE")
        return (0..<count).map { i in
            let s = f.string(from: Date(millis: now - Int64(count - 1 - i) * 86_400_000))
            return s.prefix(1).uppercased() + s.dropFirst()
        }
    }

    static func weekdayName(_ millis: Int64) -> String { formatter("EEEE").string(from: Date(millis: millis)) }
}

enum Labels {
    static func signal(_ c: SignalCategory) -> String {
        switch c {
        case .bullying: "Zaklatás"
        case .grooming: "Gyanús közeledés"
        case .personalData: "Személyes adat megosztása"
        case .selfHarm: "Önbántás"
        case .explicitImage: "Felnőtt tartalom a képernyőn"
        case .limitReached: "Elfogyott a napi idő"
        case .protectionOff: "Törlésvédelem kikapcsolva"
        case .screenProtectionOff: "Leállt a képernyővédelem"
        case .sos: "SOS"
        }
    }

    static func signalSymbol(_ c: SignalCategory) -> String {
        switch c {
        case .bullying: "bubble.left.and.exclamationmark.bubble.right"
        case .grooming: "person.crop.circle.badge.exclamationmark"
        case .personalData: "person.text.rectangle"
        case .selfHarm: "heart.text.square"
        case .explicitImage: "eye.slash"
        case .limitReached: "hourglass.bottomhalf.filled"
        case .protectionOff: "lock.open"
        case .screenProtectionOff: "shield.slash"
        case .sos: "sos"
        }
    }

    static func severity(_ s: Severity) -> String {
        switch s { case .high: "Magas kockázat"; case .medium: "Figyelmet érdemel"; case .low: "Tájékoztatás" }
    }

    static func reason(_ r: RequestReason) -> String {
        switch r {
        case .homework: "Házi feladat"
        case .finishGame: "Befejezem a játékot"
        case .talking: "Beszélgetek"
        case .musicSport: "Zene / edzés"
        case .reading: "Olvasok"
        case .family: "Családi program"
        case .movie: "Filmet nézek"
        }
    }

    static func checkIn(_ k: CheckInKind) -> String {
        switch k { case .arrived: "Megérkeztem"; case .departed: "Elindultam" }
    }

    static func category(_ c: AppCategory) -> String {
        switch c {
        case .game: "Játékok"
        case .social: "Közösségi média"
        case .video: "Videó"
        case .audio: "Zene és hang"
        case .news: "Hírek"
        case .image: "Fotó"
        case .productivity: "Munka és tanulás"
        case .maps: "Térkép"
        }
    }

    static func frequency(_ f: ScanFrequency) -> (title: String, sub: String) {
        switch f {
        case .realtime: ("Folyamatos", "Másodpercenként 2–8-szor, a mozgástól függően")
        case .balanced: ("Kiegyensúlyozott", "Legfeljebb másodpercenként kétszer")
        case .saver: ("Takarékos", "Másodpercenként egyszer")
        case .low: ("Ritka", "Kétmásodpercenként")
        }
    }

    static func dns(_ d: FamilyDns) -> (title: String, sub: String) {
        switch d {
        case .off: ("Kikapcsolva", "Nincs DNS-szűrés")
        case .cleanbrowsing: ("CleanBrowsing", "Családi szűrő: felnőtt tartalom, proxyk")
        case .adguard: ("AdGuard Family", "Felnőtt tartalom és reklámok")
        case .cloudflare: ("Cloudflare Families", "Kártevők és felnőtt tartalom")
        }
    }

    static func motion(_ m: ChildLocation.Motion) -> String {
        switch m {
        case .still: "Áll"
        case .walking: "Gyalog"
        case .cycling: "Biciklin vagy rolleren"
        case .vehicle: "Járműben"
        case .unknown: "Mozgás: nem ismert"
        }
    }

    static func apps(_ n: Int) -> String { "\(n) app" }
}

extension AgePreset {
    var title: String {
        switch self {
        case .age6to9: "6–9 év"
        case .age10to12: "10–12 év"
        case .age13to15: "13–15 év"
        case .age16plus: "16 év felett"
        }
    }
}
