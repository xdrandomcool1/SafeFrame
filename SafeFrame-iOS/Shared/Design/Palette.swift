import SwiftUI

/// SafeFrame Liquid Glass tokens (Figma 4:2, docs/design/figma-export/ios/SPEC.md).
/// Dark aurora is the brand: there is no light appearance.
enum SF {
    // Palette
    static let midnight = Color(hex: 0x070914)
    static let auroraBlue = Color(hex: 0x4A7DFF)
    static let violet = Color(hex: 0x9B5CFF)
    static let mint = Color(hex: 0x2EE6B8)
    static let sunset = Color(hex: 0xFF8A5C)
    static let rose = Color(hex: 0xFF4D6D)
    static let lilac = Color(hex: 0xB9A0FF)
    static let periwinkle = Color(hex: 0x8FB0FF)
    /// Selected tab label.
    static let tabSelected = Color(hex: 0x9DBBFF)
    /// Text on the white "Mehet" button.
    static let onWhite = Color(hex: 0x1B1640)

    // Text alphas used across the frames
    static let text90 = Color.white.opacity(0.9)
    static let text80 = Color.white.opacity(0.8)
    static let text75 = Color.white.opacity(0.75)
    static let text70 = Color.white.opacity(0.7)
    static let text65 = Color.white.opacity(0.65)
    static let text62 = Color.white.opacity(0.62)
    static let text60 = Color.white.opacity(0.6)
    static let text50 = Color.white.opacity(0.5)

    // Gradients
    static let primary = LinearGradient(colors: [auroraBlue, violet], startPoint: .leading, endPoint: .trailing)
    static let primaryChip = LinearGradient(colors: [auroraBlue.opacity(0.9), violet.opacity(0.9)], startPoint: .leading, endPoint: .trailing)
    static let time = LinearGradient(colors: [mint, auroraBlue], startPoint: .leading, endPoint: .trailing)
    static let avatar = LinearGradient(colors: [sunset, violet], startPoint: .leading, endPoint: .trailing)
    /// Figma's hairline on every surface: top-lit, fading mid-way.
    static let hairline = LinearGradient(stops: [
        .init(color: .white.opacity(0.55), location: 0),
        .init(color: .white.opacity(0.05), location: 0.5),
        .init(color: .white.opacity(0.28), location: 1)
    ], startPoint: .top, endPoint: .bottom)
    static let request = LinearGradient(colors: [violet.opacity(0.45), sunset.opacity(0.3)], startPoint: .leading, endPoint: .trailing)

    // Shapes / spacing
    static let gutter: CGFloat = 16
    static let stroke = Color.white.opacity(0.55)
    static let separator = Color.white.opacity(0.1)

    static func severity(_ s: SeverityLevel) -> Color {
        switch s {
        case .high: rose
        case .medium: sunset
        case .low: mint
        }
    }
}

/// Mirror of SafeFrameKit.Severity for targets (keyboard) that only need the colour.
enum SeverityLevel { case low, medium, high }

extension Color {
    init(hex: UInt32, opacity: Double = 1) {
        self.init(.sRGB,
                  red: Double((hex >> 16) & 0xFF) / 255,
                  green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255,
                  opacity: opacity)
    }
}

/// Type scale from the iOS frames (SF Pro, sizes/weights as in Figma). Large titles scale with
/// Dynamic Type through `relativeTo`.
enum SFFont {
    static func largeTitle(_ size: CGFloat = 34) -> Font { .system(size: size, weight: .bold).leading(.tight) }
    static let eyebrow = Font.system(size: 13, weight: .semibold, design: .default)
    static let title2 = Font.system(size: 22, weight: .bold)
    static let title3 = Font.system(size: 20, weight: .bold)
    static let headline = Font.system(size: 17, weight: .semibold)
    static let headlineBold = Font.system(size: 17, weight: .bold)
    static let body = Font.system(size: 15, weight: .medium)
    static let rowTitle = Font.system(size: 16, weight: .semibold)
    static let rowValue = Font.system(size: 16, weight: .medium)
    static let footnote = Font.system(size: 13, weight: .regular)
    static let footnoteMedium = Font.system(size: 13, weight: .medium)
    static let caption = Font.system(size: 12, weight: .medium)
    static let tab = Font.system(size: 10, weight: .semibold)
    static func numeral(_ size: CGFloat) -> Font { .system(size: size, weight: .bold).monospacedDigit() }
}
