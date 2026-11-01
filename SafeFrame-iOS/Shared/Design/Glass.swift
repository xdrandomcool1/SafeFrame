import SwiftUI

// Surfaces from the Figma frames:
// - `sfCard`: content surfaces (hero card, lists, stats). A translucent fill over the aurora with
//   the 1 pt hairline and soft shadow; not system glass (lists stay on solid surfaces).
// - `sfGlass`: controls and floating chrome (tab bar, buttons, chips, quick tiles). Native Liquid
//   Glass on iOS 26, `.ultraThinMaterial` below. Reduce Transparency → 92 % opaque surface,
//   Increase Contrast → 2 pt stroke (the system adapts native glass itself).

extension View {
    func sfCard<S: InsettableShape>(_ shape: S, fill: Double = 0.12, tint: LinearGradient? = nil, shadow: Bool = true) -> some View {
        modifier(CardSurface(shape: shape, fill: fill, tint: tint, shadow: shadow))
    }

    func sfGlass<S: InsettableShape>(_ shape: S, fill: Double = 0.14, interactive: Bool = false) -> some View {
        modifier(GlassSurface(shape: shape, fill: fill, interactive: interactive))
    }
}

/// Opaque stand-in used whenever transparency is reduced.
private let reducedSurface = Color(hex: 0x1B1D2E, opacity: 0.92)

struct CardSurface<S: InsettableShape>: ViewModifier {
    let shape: S
    let fill: Double
    let tint: LinearGradient?
    let shadow: Bool
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast

    func body(content: Content) -> some View {
        content
            .background {
                if reduceTransparency {
                    shape.fill(reducedSurface)
                } else if let tint {
                    shape.fill(tint)
                } else {
                    shape.fill(Color.white.opacity(fill))
                }
            }
            .overlay {
                if contrast == .increased {
                    shape.strokeBorder(Color.white, lineWidth: 2)
                } else {
                    shape.strokeBorder(SF.hairline, lineWidth: 1)
                }
            }
            .shadow(color: .black.opacity(shadow ? 0.25 : 0), radius: 15, y: 10)
    }
}

struct GlassSurface<S: InsettableShape>: ViewModifier {
    let shape: S
    let fill: Double
    let interactive: Bool
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast

    @ViewBuilder
    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 26.0, *) {
            // Native glass last, after layout; the system handles transparency/contrast settings.
            content.glassEffect(interactive ? Glass.regular.interactive() : Glass.regular, in: shape)
        } else {
            fallback(content)
        }
        #else
        fallback(content)
        #endif
    }

    private func fallback(_ content: Content) -> some View {
        content
            .background {
                if reduceTransparency {
                    shape.fill(reducedSurface)
                } else {
                    ZStack {
                        shape.fill(.ultraThinMaterial)
                        shape.fill(Color.white.opacity(fill))
                    }
                }
            }
            .overlay {
                if contrast == .increased {
                    shape.strokeBorder(Color.white, lineWidth: 2)
                } else {
                    shape.strokeBorder(SF.hairline, lineWidth: 1)
                }
            }
    }
}

/// Groups sibling glass controls so they sample the background together (iOS 26).
struct GlassGroup<Content: View>: View {
    var spacing: CGFloat = 10
    @ViewBuilder var content: Content

    var body: some View {
        #if os(iOS)
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) { content }
        } else {
            content
        }
        #else
        content
        #endif
    }
}

// MARK: - Aurora

/// One blurred circle, in Figma frame coordinates (393 × 852).
struct AuroraBlob: Hashable {
    let x: CGFloat, y: CGFloat, r: CGFloat
    let color: Color
    let opacity: Double
}

enum Aurora {
    case parent, child, limits, pairing, keyboard

    var blobs: [AuroraBlob] {
        switch self {
        case .parent: [
            .init(x: 70, y: 90, r: 210, color: Color(hex: 0x3B5BFF), opacity: 0.9),
            .init(x: 390, y: 110, r: 170, color: SF.violet, opacity: 0.8),
            .init(x: 370, y: 730, r: 210, color: Color(hex: 0x14C8A8), opacity: 0.55),
            .init(x: 10, y: 810, r: 170, color: Color(hex: 0xFF6B8B), opacity: 0.45)
        ]
        case .child: [
            .init(x: 80, y: 100, r: 200, color: Color(hex: 0x14C8A8), opacity: 0.75),
            .init(x: 380, y: 140, r: 180, color: SF.auroraBlue, opacity: 0.9),
            .init(x: 150, y: 770, r: 210, color: SF.violet, opacity: 0.6),
            .init(x: 390, y: 850, r: 150, color: SF.sunset, opacity: 0.45)
        ]
        case .limits: [
            .init(x: 70, y: 90, r: 210, color: SF.auroraBlue, opacity: 0.9),
            .init(x: 390, y: 130, r: 170, color: SF.mint, opacity: 0.6),
            .init(x: 310, y: 770, r: 210, color: SF.violet, opacity: 0.55)
        ]
        case .pairing: [
            .init(x: 80, y: 100, r: 200, color: SF.violet, opacity: 0.75),
            .init(x: 380, y: 140, r: 180, color: SF.auroraBlue, opacity: 0.9),
            .init(x: 150, y: 770, r: 210, color: SF.mint, opacity: 0.5)
        ]
        case .keyboard: [
            .init(x: 80, y: 100, r: 180, color: SF.auroraBlue, opacity: 0.6),
            .init(x: 350, y: 350, r: 150, color: SF.violet, opacity: 0.5)
        ]
        }
    }
}

/// Static aurora: Figma's layer blur (σ ≈ 0.38 r) rendered once into an offscreen layer.
struct AuroraBackground: View {
    let kind: Aurora

    var body: some View {
        GeometryReader { geo in
            let sx = geo.size.width / 393
            let sy = geo.size.height / 852
            ZStack {
                SF.midnight
                ForEach(kind.blobs, id: \.self) { b in
                    Circle()
                        .fill(b.color.opacity(b.opacity))
                        .frame(width: b.r * 2 * sx, height: b.r * 2 * sx)
                        .blur(radius: b.r * 0.38 * sx)
                        .position(x: b.x * sx, y: b.y * sy)
                }
            }
            .drawingGroup()
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}
