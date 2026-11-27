import SafeFrameParentKit
import SwiftUI

// Content-layer building blocks. Liquid Glass stays on the functional layer (navigation bars,
// tab bar, toolbars, sheets, which the system draws); cards here are solid grouped surfaces.

enum Brand {
    static let accent = Color(red: 1.0, green: 0.42, blue: 0.36) // coral, as on Android
    static let ok = Color.green
    static let warn = Color.orange
    static let danger = Color.red
}

/// Hungarian labels, the same words the Android app uses (res/values/strings.xml).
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

    static func signalIcon(_ c: SignalCategory) -> String {
        switch c {
        case .bullying: "bubble.left.and.exclamationmark.bubble.right"
        case .grooming: "person.badge.shield.exclamationmark"
        case .personalData: "person.text.rectangle"
        case .selfHarm: "heart.text.square"
        case .explicitImage: "eye.slash"
        case .limitReached: "hourglass.bottomhalf.filled"
        case .protectionOff, .screenProtectionOff: "shield.slash"
        case .sos: "sos"
        }
    }

    static func severity(_ s: Severity) -> String {
        switch s { case .low: "alacsony"; case .medium: "közepes"; case .high: "magas" }
    }

    static func severityColor(_ s: Severity) -> Color {
        switch s { case .low: .secondary; case .medium: Brand.warn; case .high: Brand.danger }
    }

    static func reason(_ r: RequestReason) -> String {
        switch r {
        case .homework: "Házi feladat"
        case .finishGame: "Befejezem a játékot"
        case .talking: "Beszélgetek"
        case .musicSport: "Zene / edzés"
        case .reading: "Olvasok"
        case .family: "Családi program"
        }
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

    static func categoryIcon(_ c: AppCategory) -> String {
        switch c {
        case .game: "gamecontroller"
        case .social: "person.2"
        case .video: "play.rectangle"
        case .audio: "music.note"
        case .news: "newspaper"
        case .image: "photo"
        case .productivity: "graduationcap"
        case .maps: "map"
        }
    }

    static func frequency(_ f: ScanFrequency) -> (String, String) {
        switch f {
        case .realtime: ("Folyamatos", "Másodpercenként 2–8-szor, a mozgástól függően")
        case .balanced: ("Kiegyensúlyozott", "Legfeljebb másodpercenként kétszer")
        case .saver: ("Takarékos", "Másodpercenként egyszer")
        case .low: ("Ritka", "Kétmásodpercenként")
        }
    }

    static func dns(_ d: FamilyDns) -> (String, String) {
        switch d {
        case .off: ("Kikapcsolva", "Nincs DNS-szűrés")
        case .cleanbrowsing: ("CleanBrowsing", "Családi szűrő: felnőtt tartalom, proxyk")
        case .adguard: ("AdGuard Family", "Felnőtt tartalom és reklámok")
        case .cloudflare: ("Cloudflare Families", "Kártevők és felnőtt tartalom")
        }
    }

    static func motion(_ m: ChildLocation.Motion) -> (String, String) {
        switch m {
        case .still: ("Egy helyben", "figure.stand")
        case .walking: ("Gyalog", "figure.walk")
        case .cycling: ("Kerékpár / roller", "bicycle")
        case .vehicle: ("Járművön", "car")
        case .unknown: ("Ismeretlen", "questionmark")
        }
    }
}

enum Fmt {
    static let hu = Locale(identifier: "hu_HU")

    static func minutes(_ m: Int) -> String {
        if m < 60 { return "\(m) perc" }
        let h = m / 60, r = m % 60
        return r == 0 ? "\(h) óra" : "\(h) ó \(r) p"
    }

    static func clock(_ minuteOfDay: Int) -> String { String(format: "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60) }

    static func time(_ millis: Int64) -> String {
        Date(millis: millis).formatted(Date.FormatStyle(date: .omitted, time: .shortened).locale(hu))
    }

    static func relative(_ millis: Int64, now: Int64 = Date().millis) -> String {
        let diff = max(0, now - millis) / 1000
        if diff < 45 { return "most" }
        if diff < 3600 { return "\(diff / 60 + (diff % 60 >= 30 ? 1 : 0)) perce" }
        if diff < 86_400 { return "\(diff / 3600) órája" }
        return Date(millis: millis).formatted(Date.FormatStyle(date: .abbreviated, time: .shortened).locale(hu))
    }

    static func dayTime(_ millis: Int64) -> String {
        Date(millis: millis).formatted(Date.FormatStyle(date: .abbreviated, time: .shortened).locale(hu))
    }

    /// Weekday initials, oldest first, the last one today (the heartbeat's `week` order).
    static func weekLabels(count: Int, now: Int64) -> [String] {
        let names = ["V", "H", "K", "Sze", "Cs", "P", "Szo"]
        return (0..<count).map { i in
            let day = Date(millis: now - Int64(count - 1 - i) * 86_400_000)
            return i == count - 1 ? "Ma" : names[Calendar.current.component(.weekday, from: day) - 1]
        }
    }
}

/// A solid content card.
struct Card<Content: View>: View {
    var padding: CGFloat = 16
    var background: Color = Color(.secondarySystemGroupedBackground)
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 12) { content }
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(background, in: .rect(cornerRadius: 24, style: .continuous))
    }
}

struct SectionTitle: View {
    let text: String
    var systemImage: String?
    var body: some View {
        HStack(spacing: 6) {
            if let systemImage { Image(systemName: systemImage) }
            Text(text)
        }
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.secondary)
        .textCase(nil)
    }
}

/// Today's screen time as a ring: used / limit, colour by how much is left.
struct UsageRing: View {
    let used: Int
    let limit: Int
    var lineWidth: CGFloat = 16

    private var fraction: Double { limit > 0 ? min(Double(used) / Double(limit), 1) : 0 }
    private var color: Color {
        guard limit > 0 else { return Brand.ok }
        let left = limit - used
        return left <= 0 ? Brand.danger : left <= 15 ? Brand.warn : Brand.accent
    }

    var body: some View {
        ZStack {
            Circle().stroke(Color(.tertiarySystemFill), lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: fraction)
                .stroke(color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(.smooth, value: fraction)
            VStack(spacing: 2) {
                Text(limit > 0 ? Fmt.minutes(max(limit - used, 0)) : Fmt.minutes(used))
                    .font(.title2.weight(.bold))
                    .contentTransition(.numericText())
                    .minimumScaleFactor(0.6)
                Text(limit > 0 ? "maradt" : "ma, korlát nélkül")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .padding(lineWidth)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(limit > 0 ? "Ma \(used) perc a \(limit)-ból" : "Ma \(used) perc")
    }
}

/// A small coloured status capsule ("Védelem fut", "Szünet 14:30-ig").
struct StatusPill: View {
    let text: String
    let systemImage: String
    var color: Color = .secondary

    var body: some View {
        Label(text, systemImage: systemImage)
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 10).padding(.vertical, 6)
            .foregroundStyle(color)
            .background(color.opacity(0.14), in: .capsule)
    }
}

/// Toast shown at the bottom for a few seconds after an action.
struct ToastModifier: ViewModifier {
    @Binding var text: String?

    func body(content: Content) -> some View {
        content.overlay(alignment: .top) {
            if let text {
                Text(text)
                    .font(.subheadline.weight(.semibold))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18).padding(.vertical, 12)
                    .glassEffect(.regular, in: .capsule)
                    .padding(.top, 8)
                    .padding(.horizontal)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .task(id: text) {
                        try? await Task.sleep(nanoseconds: 2_600_000_000)
                        withAnimation { self.text = nil }
                    }
                    .accessibilityAddTraits(.isStaticText)
            }
        }
        .animation(.spring(duration: 0.35), value: text)
    }
}

extension View {
    func toast(_ text: Binding<String?>) -> some View { modifier(ToastModifier(text: text)) }
}

/// Hour:minute picker bound to minutes after midnight.
struct MinuteOfDayPicker: View {
    let title: String
    @Binding var minute: Int

    var body: some View {
        DatePicker(title, selection: Binding(
            get: { Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: Date()) ?? Date() },
            set: { d in
                let c = Calendar.current.dateComponents([.hour, .minute], from: d)
                minute = (c.hour ?? 0) * 60 + (c.minute ?? 0)
            }
        ), displayedComponents: .hourAndMinute)
        .environment(\.locale, Fmt.hu)
    }
}
