import SwiftUI
import UIKit

/// The site's own textures (SafeFrame-Backend/web, also in the Android app as res/drawable-nodpi),
/// bundled in Resources/Images. Loaded once; a missing file draws nothing, never a placeholder.
enum SfImages {
    static let grain = load("sf_grain", "png")
    static let branch = load("sf_branch", "webp")
    static let arch = load("sf_arch", "webp")

    private static func load(_ name: String, _ ext: String) -> UIImage? {
        if let p = Bundle.main.path(forResource: name, ofType: ext) { return UIImage(contentsOfFile: p) }
        return UIImage(named: "\(name).\(ext)")
    }
}

/// The page (Android `Modifier.screenBackground`): the night gradient, three soft pools of light
/// (sage top left, sand top right, terracotta low), the olive-branch shadow over the top right and
/// the film grain at 7.5 %. Static: drawn once, never animated.
struct ForestBackground: View {
    var branch = true

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            ZStack(alignment: .topTrailing) {
                LinearGradient(colors: [SfPalette.forest, SfPalette.deep, SfPalette.page], startPoint: .top, endPoint: .bottom)
                RadialGradient(colors: [SfPalette.sage.opacity(0.22), .clear], center: UnitPoint(x: 0.05, y: 0.0),
                               startRadius: 0, endRadius: w * 0.9)
                RadialGradient(colors: [SfPalette.sand.opacity(0.10), .clear], center: UnitPoint(x: 0.95, y: 0.08),
                               startRadius: 0, endRadius: w * 0.75)
                RadialGradient(colors: [SfPalette.terra.opacity(0.14), .clear], center: UnitPoint(x: 0.5, y: 1.05),
                               startRadius: 0, endRadius: w * 1.0)
                if branch, let img = SfImages.branch {
                    Image(uiImage: img).resizable().renderingMode(.template).scaledToFit()
                        .foregroundStyle(Color.black.opacity(0.42))
                        .frame(width: w * 0.95)
                        .scaleEffect(x: -1, y: 1)
                        .offset(x: w * 0.18, y: -h * 0.02)
                        .blur(radius: 2)
                }
                if let g = SfImages.grain {
                    Image(uiImage: g).resizable(resizingMode: .tile).opacity(0.075).blendMode(.overlay)
                }
            }
            .frame(width: w, height: h)
        }
        .ignoresSafeArea()
        .drawingGroup()
        .accessibilityHidden(true)
    }
}

/// Kept name from 1.2 (the blue curtain): now the forest.
typealias CurtainBackground = ForestBackground

/// The sandstone arch (site hero) with a warm glow and a floor, behind the "Ma" hero.
struct ArchStage<Content: View>: View {
    var height: CGFloat = 300
    @ViewBuilder var content: Content
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var risen = false

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        ZStack(alignment: .bottom) {
            RadialGradient(colors: [SfPalette.sandLight.opacity(0.30), SfPalette.terra.opacity(0.10), .clear],
                           center: UnitPoint(x: 0.5, y: 0.62), startRadius: 0, endRadius: height * 0.75)
            if let arch = SfImages.arch {
                Image(uiImage: arch).resizable().scaledToFit()
                    .frame(height: height * 0.98)
                    .opacity(0.92)
                    .mask(LinearGradient(colors: [.black, .black, .clear], startPoint: .top, endPoint: .bottom))
            } else {
                ArchShape().fill(LinearGradient(colors: [SfPalette.sand.opacity(0.55), SfPalette.sand.opacity(0.08)],
                                                startPoint: .top, endPoint: .bottom))
                    .frame(width: height * 0.72, height: height * 0.9)
            }
            // The floor: a soft sand line the content stands on.
            Ellipse().fill(RadialGradient(colors: [SfPalette.sand.opacity(0.28), .clear], center: .center, startRadius: 0, endRadius: height * 0.5))
                .frame(height: 40).offset(y: 14)
            content
                .offset(y: still || risen ? 0 : 24)
                .opacity(still || risen ? 1 : 0)
                .padding(.bottom, 18)
        }
        .frame(height: height)
        .frame(maxWidth: .infinity)
        .onAppear {
            guard !still, !risen else { return }
            withAnimation(SfEase.outExpo(1.0).delay(0.1)) { risen = true }
        }
    }
}

/// A round-topped arch, the fallback when the arch image is missing.
struct ArchShape: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path()
        let radius = r.width / 2
        p.move(to: CGPoint(x: r.minX, y: r.maxY))
        p.addLine(to: CGPoint(x: r.minX, y: r.minY + radius))
        p.addArc(center: CGPoint(x: r.midX, y: r.minY + radius), radius: radius, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false)
        p.addLine(to: CGPoint(x: r.maxX, y: r.maxY))
        p.closeSubpath()
        return p
    }
}

extension View {
    /// Forest card (site `.card`): a top-lit green gradient with a 1 pt off-white hairline.
    func sfFrame(radius: CGFloat = Sf.frameRadius) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return self
            .background(LinearGradient(colors: [SfPalette.cardTop, SfPalette.card], startPoint: .top, endPoint: .bottom), in: shape)
            .overlay { shape.strokeBorder(SfPalette.hairline, lineWidth: 1) }
            .clipShape(shape)
            .shadow(color: .black.opacity(0.28), radius: 18, y: 10)
    }

    /// A raised well inside a card, or the plain forest card.
    func sfSurface(radius: CGFloat = Sf.cardRadius, raised: Bool = false) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return self
            .background(raised ? AnyShapeStyle(SfPalette.raised) : AnyShapeStyle(LinearGradient(colors: [SfPalette.cardTop, SfPalette.card], startPoint: .top, endPoint: .bottom)), in: shape)
            .overlay { shape.strokeBorder(SfPalette.hairline, lineWidth: 1) }
            .clipShape(shape)
    }

    /// Sand paper card (site `.paper`): the light moment, with a warm shadow.
    func sfPaper(radius: CGFloat = Sf.cardRadius) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return background(LinearGradient(colors: [SfPalette.cream, Color(hex: 0xF4EFE4), SfPalette.creamBottom], startPoint: .top, endPoint: .bottom), in: shape)
            .clipShape(shape)
            .shadow(color: Color(hex: 0x3A2A12).opacity(0.35), radius: 22, y: 12)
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

    /// iOS 26 Liquid Glass where available, a dark material fallback before it.
    @ViewBuilder func sfGlass<S: Shape>(in shape: S, tint: Color? = nil, interactive: Bool = false) -> some View {
        if #available(iOS 26.0, *) {
            self.glassEffect(interactive ? Glass.regular.tint(tint).interactive() : Glass.regular.tint(tint), in: shape)
        } else {
            self.background(.ultraThinMaterial, in: shape)
                .background(SfPalette.deep.opacity(0.7), in: shape)
                .overlay { shape.stroke(SfPalette.line2, lineWidth: 1) }
        }
    }
}
