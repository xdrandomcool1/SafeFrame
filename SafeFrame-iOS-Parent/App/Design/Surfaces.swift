import SwiftUI

/// The light curtain (Android `Surfaces.kt` `screenBackground`): night navy, 70 vertical blue
/// light streaks fading out by 60 % of the height, and a warm glow rising from the bottom edge.
/// Static: drawn once, never animated.
struct CurtainBackground: View {
    var body: some View {
        Canvas(rendersAsynchronously: false) { ctx, size in
            let w = size.width, h = size.height
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .color(SfPalette.page))

            // Streaks in their own layer, masked to the upper part.
            ctx.drawLayer { layer in
                var rnd = SeededRandom(seed: 7)
                for _ in 0..<70 {
                    let x = rnd.next() * w
                    let width = 4 + rnd.next() * 22
                    let alpha = 0.06 + rnd.next() * 0.22
                    let c = rnd.next() < 0.25 ? SfPalette.curtainLight : SfPalette.curtainBlue
                    let rect = CGRect(x: x - width / 2, y: 0, width: width, height: h)
                    layer.fill(Path(rect), with: .linearGradient(
                        Gradient(colors: [.clear, c.opacity(alpha), .clear]),
                        startPoint: CGPoint(x: rect.minX, y: 0), endPoint: CGPoint(x: rect.maxX, y: 0)))
                }
                // Strongest in the upper third, gone by 60 % of the height (DstIn mask on Android).
                layer.blendMode = .destinationIn
                layer.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
                    Gradient(stops: [.init(color: .black.opacity(0.35), location: 0), .init(color: .black, location: 0.28),
                                     .init(color: .clear, location: 0.6), .init(color: .clear, location: 1)]),
                    startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
            }
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
                Gradient(stops: [.init(color: SfPalette.page, location: 0), .init(color: .clear, location: 0.12)]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .radialGradient(
                Gradient(colors: [SfPalette.glow.opacity(0.26), SfPalette.glow.opacity(0.10), .clear]),
                center: CGPoint(x: w / 2, y: h * 1.02), startRadius: 0, endRadius: w * 0.9))
        }
        .drawingGroup()
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}

/// Deterministic PRNG so the curtain looks the same on every launch.
struct SeededRandom {
    private var state: UInt64
    init(seed: UInt64) { state = seed &* 0x9E3779B97F4A7C15 }
    mutating func next() -> CGFloat {
        state = state &* 6364136223846793005 &+ 1442695040888963407
        return CGFloat((state >> 33) & 0xFFFFFF) / CGFloat(0xFFFFFF)
    }
}

extension View {
    /// Glass frame around a card (burner `.frame`): white 26 % → 10 % with a 1 pt white 40 % line.
    func sfFrame(radius: CGFloat = Sf.frameRadius) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return self
            .background(LinearGradient(colors: [.white.opacity(0.26), .white.opacity(0.10)], startPoint: .top, endPoint: .bottom), in: shape)
            .overlay { shape.strokeBorder(.white.opacity(0.40), lineWidth: 1) }
            .clipShape(shape)
    }

    /// The card inside a frame: night navy, or a raised white well with a hairline.
    func sfSurface(radius: CGFloat = Sf.cardRadius, raised: Bool = false) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return self
            .background(raised ? SfPalette.raised : SfPalette.card, in: shape)
            .overlay { if raised { shape.strokeBorder(SfPalette.line2, lineWidth: 1) } }
            .clipShape(shape)
    }

    /// Paper card (burner `.inner.light`).
    func sfPaper(radius: CGFloat = Sf.cardRadius) -> some View {
        background(SfPalette.cream, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
    }

    /// Scrolled content fades out under the status bar and above the tab bar instead of a hard cut.
    func sfEdgeFade(top: CGFloat = 0, bottom: CGFloat = 24) -> some View {
        mask {
            VStack(spacing: 0) {
                if top > 0 { LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom).frame(height: top) }
                Rectangle().fill(.black)
                if bottom > 0 { LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom).frame(height: bottom) }
            }
        }
    }
}
