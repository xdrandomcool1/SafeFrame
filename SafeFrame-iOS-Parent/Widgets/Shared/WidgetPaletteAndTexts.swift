import Foundation
import SafeFrameParentKit
import SwiftUI

/// The forest colours for the widget extension, which cannot import the app target: the same values
/// as `SfPalette` (App/Design/ForestColorAndFontTheme.swift); change both together.
enum SfWidgetPalette {
    private static func hex(_ v: UInt32, _ a: Double = 1) -> Color {
        Color(.sRGB, red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255, opacity: a)
    }

    static let page = hex(0x0E1310)
    static let deep = hex(0x121914)
    static let forest = hex(0x18211B)
    static let cardTop = hex(0x1F2A23)
    static let cardRaisedTop = hex(0x223027)
    static let cardRaisedBottom = hex(0x161E19)

    static let ink = hex(0xF1EDE3)
    static let ink2 = hex(0xBDBAB0)
    static let muted = hex(0x97968E)
    static let hairline = hex(0xF1EDE3, 0.14)
    static let track = Color.white.opacity(0.10)

    static let terra = hex(0xC96F4F)
    static let terraButton = hex(0xA8543A)
    static let onTerra = hex(0xFFFAF3)
    static let sage = hex(0x6B7F5B)
    static let sageLight = hex(0xA3B58F)
    static let sand = hex(0xD9C9B2)

    static let positive = sageLight
    static let attention = hex(0xE2B56A)
    static let negative = hex(0xE8806E)

    /// The forest page behind every widget: lit from above like the app's premium cards.
    static let background = LinearGradient(colors: [cardRaisedTop, page], startPoint: .top, endPoint: .bottom)
}

/// Hungarian texts the widgets need; the same words as the app's `Labels` / `Fmt`.
enum WidgetText {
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

    /// "45 perc", "2 óra", "2 ó 15 p".
    static func minutes(_ m: Int) -> String {
        let h = m / 60, r = m % 60
        if h == 0 { return "\(r) perc" }
        return r == 0 ? "\(h) óra" : "\(h) ó \(r) p"
    }

    static func time(_ millis: Int64) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "hu_HU")
        f.dateFormat = "H:mm"
        return f.string(from: Date(millis: millis))
    }

    static func protection(_ p: WidgetProtection) -> (text: String, symbol: String) {
        switch p {
        case .running: ("Védelem fut", "checkmark.shield.fill")
        case .stopped: ("Védelem leállt", "exclamationmark.shield.fill")
        case .unknown: ("Védelem: nincs adat", "shield")
        case .off: ("Védelem ki", "shield.slash")
        }
    }

    static func place(_ l: WidgetLocation?) -> String {
        guard let l else { return "Nincs helyadat" }
        return l.placeName ?? "Ismeretlen hely"
    }

    static func battery(_ pct: Int?, charging: Bool?) -> String? {
        guard let pct else { return nil }
        return charging == true ? "\(pct)% · tölt" : "\(pct)%"
    }

    static func batterySymbol(_ pct: Int?, charging: Bool?) -> String {
        if charging == true { return "battery.100percent.bolt" }
        switch pct ?? 50 {
        case ..<16: return "battery.25percent"
        case ..<60: return "battery.50percent"
        default: return "battery.75percent"
        }
    }
}
