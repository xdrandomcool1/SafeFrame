import SwiftUI
import UIKit

// SafeFrame forest design system (1.3.0), the same tokens as the Android app 2.16+
// (SafeFrame-Android/app/src/main/java/com/childsafety/engine/ui/theme/Theme.kt, docs/DESIGN_SYSTEM.md)
// and the website (SafeFrame-Backend/web/static/site.css): near-black forest green, off-white ink,
// sand "paper" cards for the light moments, sage for "on", one terracotta accent, the sandstone
// arch, an olive-branch shadow and film grain. Inter for everything, Anton for big figures and the
// wordmark, JetBrains Mono only for codes. Dark only.
//
// The old token names (primary, cream, serif …) are kept so every screen reads the new values.

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: alpha)
    }

    /// Android ARGB literal (0xAARRGGBB).
    init(argb: UInt32) {
        self.init(hex: argb & 0xFFFFFF, alpha: Double((argb >> 24) & 0xFF) / 255)
    }
}

enum SfPalette {
    // The forest (site --night, --night-2, --forest).
    static let page = Color(hex: 0x0E1310)
    static let deep = Color(hex: 0x121914)
    static let forest = Color(hex: 0x18211B)
    static let cardTop = Color(hex: 0x1F2A23)
    static let card = Color(hex: 0x151C17)
    static let sheet = Color(hex: 0x141B16)
    static let raised = Color(argb: 0x14F1EDE3)

    static let ink = Color(hex: 0xF1EDE3)
    static let ink2 = Color(hex: 0xBDBAB0)
    static let muted = Color(hex: 0x97968E)
    static let hairline = Color(argb: 0x24F1EDE3)
    static let line2 = Color(argb: 0x33F1EDE3)

    // Accent: terracotta. The primary action is the darker terra with near-white text (4.9 : 1).
    static let terra = Color(hex: 0xC96F4F)
    static let terraButton = Color(hex: 0xA8543A)
    static let onTerra = Color(hex: 0xFFFAF3)
    static let primary = terra
    static let onPrimary = onTerra

    static let sage = Color(hex: 0x6B7F5B)
    static let sageLight = Color(hex: 0xA3B58F)
    static let sand = Color(hex: 0xD9C9B2)
    static let sand2 = Color(hex: 0xE9DFCF)
    static let sandLight = Color(hex: 0xE9D3AA)

    /// Secondary filled pills and the selected tab.
    static let button = Color(hex: 0xF1EDE3)
    static let onButton = Color(hex: 0x0E1310)

    static let positive = sageLight
    static let attention = Color(hex: 0xE2B56A)
    static let negative = Color(hex: 0xE8806E)

    // Paper (sand card): the light moments.
    static let cream = Color(hex: 0xF7F3EA)
    static let creamBottom = Color(hex: 0xEDE5D5)
    static let paperInk = Color(hex: 0x2E3A2F)
    static let paperSec = Color(hex: 0x4A574A)
    static let paperMuted = Color(hex: 0x5C6A55)
    static let stamp = terraButton

    // Light pools on the page (sage top left, sand top right, terra low).
    static let curtainBlue = sage
    static let curtainLight = sand
    static let glow = terra

    static let plate = Color.black
}

/// Colours for the current surface: forest by default, green-brown ink inside sand cards.
struct SfColors {
    let surface: Color
    let raised: Color
    let ink: Color
    let secondary: Color
    let muted: Color
    let separator: Color
    let accent: Color
    let onAccent: Color
    let ok: Color
    let attention: Color
    let serious: Color
    let isDark: Bool

    static let night = SfColors(surface: SfPalette.card, raised: SfPalette.raised, ink: SfPalette.ink, secondary: SfPalette.ink2,
                                muted: SfPalette.muted, separator: SfPalette.hairline, accent: SfPalette.terra,
                                onAccent: SfPalette.onTerra, ok: SfPalette.sageLight, attention: SfPalette.attention,
                                serious: SfPalette.negative, isDark: true)

    static let paper = SfColors(surface: SfPalette.cream, raised: Color(hex: 0xECE4D4), ink: SfPalette.paperInk,
                                secondary: SfPalette.paperSec, muted: SfPalette.paperMuted, separator: Color(argb: 0x1F2E3A2F),
                                accent: SfPalette.terraButton, onAccent: SfPalette.onTerra, ok: Color(hex: 0x4E6B3C),
                                attention: Color(hex: 0x8A5A12), serious: Color(hex: 0xA3321F), isDark: false)
}

private struct SfColorsKey: EnvironmentKey { static let defaultValue = SfColors.night }

extension EnvironmentValues {
    var sf: SfColors {
        get { self[SfColorsKey.self] }
        set { self[SfColorsKey.self] = newValue }
    }
}

enum Sf {
    static let gutter: CGFloat = 20
    static let groupGap: CGFloat = 26
    static let rowPadding: CGFloat = 16
    static let rowHeight: CGFloat = 56
    static let minTouch: CGFloat = 48

    static let frameRadius: CGFloat = 26
    static let cardRadius: CGFloat = 22
    static let tileRadius: CGFloat = 22
    static let iconTileRadius: CGFloat = 12
}

/// Fonts. Inter (variable) and Anton are bundled (OFL, Resources/Fonts, licences beside them) and
/// registered through UIAppFonts; both cover ő, ű, Ő, Ű. If a font is missing, the system font of
/// the same weight is used, so nothing ever renders blank.
enum SfFont {
    static let interAvailable = UIFont(name: "Inter-Regular", size: 12) != nil || UIFont(name: "Inter", size: 12) != nil
    static let antonAvailable = UIFont(name: "Anton-Regular", size: 12) != nil

    static func inter(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        interAvailable ? .custom("Inter", fixedSize: size).weight(weight) : .system(size: size, weight: weight)
    }

    /// Display headline: Inter semibold-heavy (site weight 650), tight tracking applied by the caller.
    static func display(_ size: CGFloat) -> Font { inter(size, .semibold) }

    /// Big condensed figures and the wordmark.
    static func numeral(_ size: CGFloat) -> Font {
        antonAvailable ? .custom("Anton-Regular", fixedSize: size) : .system(size: size, weight: .black).width(.condensed)
    }

    /// Kept name from 1.2 (was Instrument Serif): now the Inter display face.
    static func serif(_ size: CGFloat, italic: Bool = false) -> Font { display(size) }

    static func mono(_ size: CGFloat, _ weight: Font.Weight = .medium) -> Font {
        .custom("JetBrains Mono", fixedSize: size).weight(weight)
    }

    static func sans(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font { inter(size, weight) }

    static let displaySmall = display(38)
    static let headlineSmall = display(26)
    static let titleMedium = inter(16, .medium)
    static let bodyLarge = inter(15)
    static let bodyMedium = inter(14)
    static let bodySmall = inter(13)
    static let labelLarge = inter(15, .semibold)
    static let labelMedium = inter(12, .medium)
    static let labelSmall = inter(11, .semibold)
    /// Upper-case tracked label ("JELZÉSEK"); use with `.textCase(.uppercase).tracking(1.8)`.
    static let label = inter(12, .medium)
}

/// The icon set, as SF Symbols (the xtool build has no asset catalog; Symbols also follow Dynamic
/// Type and bold text). Names follow the Android glyphs they replace.
enum SfIcon: String {
    case sun, hourglass, hourglass16, doc, gear, eye, clock, check, check16, plus, plus26, minus26, pause, moon, chat
    case chat16, id, book16, music16, send, phone, chevron, pin

    var symbol: String {
        switch self {
        case .sun: "sun.max"
        case .hourglass, .hourglass16: "hourglass"
        case .doc: "doc.text"
        case .gear: "gearshape"
        case .eye: "eye"
        case .clock: "clock"
        case .check, .check16: "checkmark"
        case .plus, .plus26: "plus"
        case .minus26: "minus"
        case .pause: "pause"
        case .moon: "moon"
        case .chat, .chat16: "bubble.left"
        case .id: "person.text.rectangle"
        case .book16: "book"
        case .music16: "music.note"
        case .send: "square.and.arrow.up"
        case .phone: "iphone.gen3"
        case .chevron: "chevron.right"
        case .pin: "mappin.and.ellipse"
        }
    }

    var image: Image { Image(systemName: symbol) }
}

/// An icon: one of the named glyphs, or any SF Symbol.
enum Glyph {
    case sf(SfIcon)
    case symbol(String)

    var name: String {
        switch self {
        case .sf(let i): i.symbol
        case .symbol(let s): s
        }
    }

    @ViewBuilder func view(size: CGFloat) -> some View {
        Image(systemName: name).font(.system(size: size * 0.8, weight: .regular)).frame(width: size, height: size)
    }
}
