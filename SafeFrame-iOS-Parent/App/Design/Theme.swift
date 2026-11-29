import SwiftUI

// SafeFrame "burner" design system, the same tokens as the Android app
// (SafeFrame-Android/app/src/main/java/com/childsafety/engine/ui/theme/Theme.kt, docs/DESIGN_SYSTEM.md):
// night navy with a blue light curtain and a warm glow at the bottom, glass frames around navy or
// paper cards, Instrument Serif for big words and numbers, JetBrains Mono for labels, the system
// sans for rows and buttons, white pill buttons and one coral accent. Dark only.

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
    static let page = Color(hex: 0x03050F)
    static let deep = Color(hex: 0x0B0D14)
    static let card = Color(hex: 0x0D1530)
    static let sheet = Color(hex: 0x11141C)
    static let raised = Color(argb: 0x1AFFFFFF)

    static let ink = Color(hex: 0xEEF0F5)
    static let ink2 = Color(hex: 0xC5CCE0)
    static let muted = Color(hex: 0x8A93A8)
    static let hairline = Color(argb: 0x14EEF0F5)
    static let line2 = Color(argb: 0x2EEEF0F5)

    static let primary = Color(hex: 0xFF8A5C)
    static let onPrimary = Color(hex: 0x2A1006)
    static let button = Color.white
    static let onButton = Color(hex: 0x0B0D14)

    static let positive = Color(hex: 0x7BE0B0)
    static let attention = Color(hex: 0xFFB86B)
    static let negative = Color(hex: 0xFF7B7B)

    static let cream = Color(argb: 0xF0FFF8F2)
    static let paperInk = Color(hex: 0x21140C)
    static let paperSec = Color(hex: 0x6E4A35)
    static let stamp = Color(hex: 0xB0380C)

    static let curtainBlue = Color(hex: 0x3B6CFF)
    static let curtainLight = Color(hex: 0x8DB4FF)
    static let glow = Color(hex: 0xFF8A5C)

    static let plate = Color.black
}

/// Colours for the current surface: navy by default, brown ink inside paper cards.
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
                                muted: SfPalette.muted, separator: SfPalette.hairline, accent: SfPalette.primary,
                                onAccent: SfPalette.onPrimary, ok: SfPalette.positive, attention: SfPalette.attention,
                                serious: SfPalette.negative, isDark: true)

    static let paper = SfColors(surface: SfPalette.cream, raised: Color(argb: 0x1421140C), ink: SfPalette.paperInk,
                                secondary: SfPalette.paperSec, muted: Color(hex: 0x8A6A55), separator: Color(argb: 0x1A21140C),
                                accent: SfPalette.stamp, onAccent: .white, ok: Color(hex: 0x1F7A4D), attention: Color(hex: 0xB4530A),
                                serious: Color(hex: 0xB42318), isDark: false)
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
    static let groupGap: CGFloat = 24
    static let rowPadding: CGFloat = 16
    static let rowHeight: CGFloat = 56
    static let minTouch: CGFloat = 48

    static let frameRadius: CGFloat = 28
    static let cardRadius: CGFloat = 18
    static let tileRadius: CGFloat = 20
    static let iconTileRadius: CGFloat = 12
}

/// Fonts. Instrument Serif and JetBrains Mono are bundled (OFL, Resources/Fonts) and registered
/// through UIAppFonts; the interface text is the system sans, like Android's default.
enum SfFont {
    static func serif(_ size: CGFloat, italic: Bool = false) -> Font {
        .custom(italic ? "InstrumentSerif-Italic" : "InstrumentSerif-Regular", fixedSize: size)
    }

    static func mono(_ size: CGFloat, _ weight: Font.Weight = .medium) -> Font {
        .custom("JetBrains Mono", fixedSize: size).weight(weight)
    }

    static func sans(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        .system(size: size, weight: weight)
    }

    // The Material type scale the Android screens use, by name.
    static let displaySmall = serif(44)
    static let headlineSmall = serif(28)
    static let titleMedium = sans(16, .medium)
    static let bodyLarge = sans(15)
    static let bodyMedium = sans(13)
    static let bodySmall = mono(12, .regular)
    static let labelLarge = sans(15, .medium)
    static let labelMedium = mono(12, .medium)
    static let labelSmall = mono(11, .medium)
    /// Section label ("• Jelzések").
    static let label = mono(13, .medium)
}

/// The Figma icon set (Android res/drawable/sf_ic_*), as template SVGs in the asset catalog.
enum SfIcon: String {
    case sun = "sf.sun", hourglass = "sf.hourglass", hourglass16 = "sf.hourglass_16", doc = "sf.doc", gear = "sf.gear"
    case eye = "sf.eye", clock = "sf.clock", check = "sf.check", check16 = "sf.check_16", plus = "sf.plus"
    case plus26 = "sf.plus_26", minus26 = "sf.minus_26", pause = "sf.pause", moon = "sf.moon", chat = "sf.chat"
    case chat16 = "sf.chat_16", id = "sf.id", book16 = "sf.book_16", music16 = "sf.music_16", send = "sf.send"
    case phone = "sf.phone", chevron = "sf.chev", pin = "sf.pin"

    var image: Image { Image(rawValue) }
}

/// An icon: one of the Figma glyphs, or an SF Symbol where Android uses a Material icon.
enum Glyph {
    case sf(SfIcon)
    case symbol(String)

    @ViewBuilder func view(size: CGFloat) -> some View {
        switch self {
        case .sf(let i): i.image.resizable().renderingMode(.template).scaledToFit().frame(width: size, height: size)
        case .symbol(let s): Image(systemName: s).font(.system(size: size * 0.82, weight: .regular)).frame(width: size, height: size)
        }
    }
}
