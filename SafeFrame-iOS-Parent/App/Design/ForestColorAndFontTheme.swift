import CoreText
import SwiftUI
import UIKit

// SafeFrame forest design system on iOS (1.4.0).
//
// The palette is the website's and the Android app's (docs/DESIGN_SYSTEM.md,
// SafeFrame-Backend/web/static/site.css): near-black forest green, off-white ink, sand "paper" for the
// light moments, sage for "on", one terracotta accent. The structure is iOS: native tab bar,
// navigation stacks with large titles, inset grouped lists, system controls and sheets, so Liquid
// Glass, Dynamic Type, VoiceOver and the back swipe all come from the system.
//
// Type: SF Pro (the system font) for everything a list or control shows, so it follows Dynamic Type
// and reads like iOS. Inter (the site's face, weight 650, tight tracking) for page and card titles,
// including the navigation bar's large titles; Anton for the big figures and the wordmark. Both are
// bundled (OFL) and set through UIFont descriptors with explicit variation axes, so a missing font
// or an unknown instance name falls back to SF instead of rendering nothing.

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: alpha)
    }
}

enum SfPalette {
    // The forest (site --night, --night-2, --forest).
    static let page = Color(hex: 0x0E1310)
    static let deep = Color(hex: 0x121914)
    static let forest = Color(hex: 0x18211B)
    static let cardTop = Color(hex: 0x1F2A23)
    static let card = Color(hex: 0x151C17)
    /// List rows and cards on the forest: opaque enough to read, a hint of the page through it.
    static let row = Color(hex: 0x1A231D, alpha: 0.92)
    static let raised = Color(hex: 0xF1EDE3, alpha: 0.08)
    /// 2.0 premium cards: lit from above, darker at the foot.
    static let cardRaisedTop = Color(hex: 0x223027, alpha: 0.96)
    static let cardRaisedBottom = Color(hex: 0x161E19, alpha: 0.96)

    static let ink = Color(hex: 0xF1EDE3)
    static let ink2 = Color(hex: 0xBDBAB0)
    static let muted = Color(hex: 0x97968E)
    static let hairline = Color(hex: 0xF1EDE3, alpha: 0.14)

    static let terra = Color(hex: 0xC96F4F)
    /// The primary action: the darker terra carries near-white text at 4.9 : 1.
    static let terraButton = Color(hex: 0xA8543A)
    static let onTerra = Color(hex: 0xFFFAF3)

    static let sage = Color(hex: 0x6B7F5B)
    static let sageLight = Color(hex: 0xA3B58F)
    static let sand = Color(hex: 0xD9C9B2)
    static let sand2 = Color(hex: 0xE9DFCF)
    static let sandLight = Color(hex: 0xE9D3AA)

    static let positive = sageLight
    static let attention = Color(hex: 0xE2B56A)
    static let negative = Color(hex: 0xE8806E)

    // Paper (sand card): the light moments.
    static let cream = Color(hex: 0xF7F3EA)
    static let creamBottom = Color(hex: 0xEDE5D5)
    static let paperInk = Color(hex: 0x2E3A2F)
    static let paperSec = Color(hex: 0x4A574A)
    static let paperMuted = Color(hex: 0x5C6A55)
    static let paperOk = Color(hex: 0x4E6B3C)
    static let paperAttention = Color(hex: 0x8A5A12)
    static let paperSerious = Color(hex: 0xA3321F)

    static let plate = Color.black

    static let uiInk = UIColor(red: 0xF1 / 255, green: 0xED / 255, blue: 0xE3 / 255, alpha: 1)
}

enum Sf {
    /// Horizontal margin of free-standing cards; matches the inset grouped list's own margin.
    static let gutter: CGFloat = 16
    static let cardRadius: CGFloat = 26
    static let gap: CGFloat = 14
}

/// Fonts. See the header comment for the split between SF, Inter and Anton.
enum SfFont {
    private static let wght = NSNumber(value: 0x7767_6874 as UInt32)   // 'wght'
    private static let opsz = NSNumber(value: 0x6F70_737A as UInt32)   // 'opsz'

    /// Inter at an exact weight (100–900) and optical size, or nil if the bundled font is missing.
    static func interUIFont(_ size: CGFloat, weight: CGFloat) -> UIFont? {
        guard let base = UIFont(name: "Inter-Regular", size: size) else { return nil }
        let variation: [NSNumber: CGFloat] = [wght: weight, opsz: min(max(size, 14), 32)]
        let d = base.fontDescriptor.addingAttributes([
            UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): variation
        ])
        return UIFont(descriptor: d, size: size)
    }

    static func antonUIFont(_ size: CGFloat) -> UIFont? { UIFont(name: "Anton-Regular", size: size) }

    /// Inter display (site headline weight 650), or SF semibold if Inter is missing.
    static func display(_ size: CGFloat, weight: CGFloat = 650) -> Font {
        if let f = interUIFont(size, weight: weight) { return Font(f as CTFont) }
        return .system(size: size, weight: weight >= 600 ? .semibold : .medium)
    }

    /// Anton for big figures, or SF black condensed if Anton is missing.
    static func numeral(_ size: CGFloat) -> Font {
        if let f = antonUIFont(size) { return Font(f as CTFont) }
        return .system(size: size, weight: .black).width(.condensed)
    }

    static func mono(_ size: CGFloat, relativeTo style: Font.TextStyle = .body) -> Font {
        UIFont(name: "JetBrainsMono-Regular", size: size) != nil
            ? .custom("JetBrainsMono-Regular", size: size, relativeTo: style)
            : .system(size: size, design: .monospaced)
    }

    /// Navigation bar titles in Inter. Large titles scale with Dynamic Type like the system's.
    @MainActor static func styleNavigationBars() {
        let bar = UINavigationBar.appearance()
        if let large = interUIFont(34, weight: 680) {
            bar.largeTitleTextAttributes = [
                .font: UIFontMetrics(forTextStyle: .largeTitle).scaledFont(for: large),
                .foregroundColor: SfPalette.uiInk,
                .kern: -1.0
            ]
        }
        if let inline = interUIFont(17, weight: 620) {
            bar.titleTextAttributes = [
                .font: UIFontMetrics(forTextStyle: .headline).scaledFont(for: inline),
                .foregroundColor: SfPalette.uiInk,
                .kern: -0.2
            ]
        }
    }
}

extension View {
    /// Inter display text that scales with Dynamic Type relative to [style].
    func sfDisplay(_ size: CGFloat, weight: CGFloat = 650, relativeTo style: UIFont.TextStyle = .title1, tracking: CGFloat = -0.03) -> some View {
        modifier(DisplayFont(size: size, weight: weight, style: style, tracking: tracking))
    }

    /// Anton figure that scales with Dynamic Type relative to [style].
    func sfNumeral(_ size: CGFloat, relativeTo style: UIFont.TextStyle = .largeTitle) -> some View {
        modifier(NumeralFont(size: size, style: style))
    }
}

private func scaled(_ size: CGFloat, _ style: UIFont.TextStyle, _ dts: DynamicTypeSize) -> CGFloat {
    let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(dts))
    // Display text grows with the setting but less steeply than body text, so a headline never
    // pushes everything else off the screen at the accessibility sizes.
    return min(UIFontMetrics(forTextStyle: style).scaledValue(for: size, compatibleWith: traits), size * 1.6)
}

private struct DisplayFont: ViewModifier {
    let size: CGFloat
    let weight: CGFloat
    let style: UIFont.TextStyle
    let tracking: CGFloat
    @Environment(\.dynamicTypeSize) private var dts

    func body(content: Content) -> some View {
        let s = scaled(size, style, dts)
        content.font(SfFont.display(s, weight: weight)).tracking(s * tracking)
    }
}

private struct NumeralFont: ViewModifier {
    let size: CGFloat
    let style: UIFont.TextStyle
    @Environment(\.dynamicTypeSize) private var dts

    func body(content: Content) -> some View {
        content.font(SfFont.numeral(scaled(size, style, dts)))
    }
}

/// Colours inside a card: forest by default, green-brown ink on sand paper.
struct SfInk {
    let primary: Color
    let secondary: Color
    let muted: Color
    let ok: Color
    let attention: Color
    let serious: Color
    let track: Color
    let isPaper: Bool

    static let forest = SfInk(primary: SfPalette.ink, secondary: SfPalette.ink2, muted: SfPalette.muted, ok: SfPalette.positive,
                              attention: SfPalette.attention, serious: SfPalette.negative, track: Color.white.opacity(0.10), isPaper: false)
    static let paper = SfInk(primary: SfPalette.paperInk, secondary: SfPalette.paperSec, muted: SfPalette.paperMuted, ok: SfPalette.paperOk,
                             attention: SfPalette.paperAttention, serious: SfPalette.paperSerious, track: SfPalette.paperInk.opacity(0.10), isPaper: true)
}

private struct SfInkKey: EnvironmentKey { static let defaultValue = SfInk.forest }

extension EnvironmentValues {
    var sfInk: SfInk {
        get { self[SfInkKey.self] }
        set { self[SfInkKey.self] = newValue }
    }
}
