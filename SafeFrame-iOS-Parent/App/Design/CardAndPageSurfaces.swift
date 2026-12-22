import SwiftUI
import UIKit

/// The site's own textures (SafeFrame-Backend/web/static/img, also in the Android app), bundled at
/// the app bundle root by both builds (XcodeGen `Resources/`, xtool.yml `resources`). Loaded once;
/// a missing file draws nothing, never a placeholder.
enum SfImages {
    static let grain = load("sf_grain", "png")
    static let branch = load("sf_branch", "webp")
    static let arch = load("sf_arch", "webp")

    private static func load(_ name: String, _ ext: String) -> UIImage? {
        if let p = Bundle.main.path(forResource: name, ofType: ext) { return UIImage(contentsOfFile: p) }
        return UIImage(named: "\(name).\(ext)")
    }
}

/// The page: the night gradient, three soft pools of light (sage top left, sand top right, terra
/// low), the olive-branch shadow over the top right and the film grain. Static and rasterised once;
/// it sits behind the navigation bar and the tab bar so their Liquid Glass has something to refract.
struct ForestBackground: View {
    var branch = true

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            ZStack(alignment: .topTrailing) {
                LinearGradient(colors: [SfPalette.forest, SfPalette.deep, SfPalette.page], startPoint: .top, endPoint: .bottom)
                RadialGradient(colors: [SfPalette.sage.opacity(0.24), .clear], center: UnitPoint(x: 0.0, y: 0.0),
                               startRadius: 0, endRadius: w * 0.95)
                RadialGradient(colors: [SfPalette.sand.opacity(0.10), .clear], center: UnitPoint(x: 1.0, y: 0.06),
                               startRadius: 0, endRadius: w * 0.8)
                RadialGradient(colors: [SfPalette.terra.opacity(0.13), .clear], center: UnitPoint(x: 0.5, y: 1.05),
                               startRadius: 0, endRadius: w * 1.05)
                if branch, let img = SfImages.branch {
                    Image(uiImage: img).resizable().renderingMode(.template).scaledToFit()
                        .foregroundStyle(Color.black.opacity(0.40))
                        .frame(width: w * 1.0)
                        .scaleEffect(x: -1, y: 1)
                        .offset(x: w * 0.22, y: -h * 0.015)
                        .blur(radius: 2.5)
                }
                if let g = SfImages.grain {
                    Image(uiImage: g).resizable(resizingMode: .tile).opacity(0.07).blendMode(.overlay)
                }
            }
            .frame(width: w, height: h)
        }
        .drawingGroup()
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}

extension View {
    /// A list or scroll page on the forest: the system's own content background off, the forest behind.
    func sfPageBackground(branch: Bool = true) -> some View {
        self.scrollContentBackground(.hidden)
            .background { ForestBackground(branch: branch) }
            .modifier(TopEdge())
            .toggleStyle(SfSwitchStyle())
    }

    /// Rows of one inset grouped section on the forest.
    func sfRows() -> some View {
        self.listRowBackground(SfPalette.row)
            .listRowSeparatorTint(SfPalette.hairline)
    }

    /// A free-standing forest card (2.0 premium): a top-lit fill, a rim that catches the light along
    /// its upper edge and fades down the sides, and a soft drop shadow, so it floats over the forest.
    func sfCard(padding: CGFloat = 18) -> some View {
        let shape = RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous)
        return self
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background { SfCardFill(shape: shape) }
            .environment(\.sfInk, .forest)
    }

    /// Sand paper (site `.paper`): the light moment, with a warm shadow and a bright upper rim.
    func sfPaper(padding: CGFloat = 18) -> some View {
        let shape = RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous)
        return self
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                shape.fill(LinearGradient(colors: [SfPalette.cream, Color(hex: 0xF4EFE4), SfPalette.creamBottom],
                                          startPoint: .top, endPoint: .bottom))
                    .overlay {
                        // Warm light pooled in the upper right corner, as on the site's paper.
                        shape.fill(RadialGradient(colors: [Color.white.opacity(0.55), .clear],
                                                  center: UnitPoint(x: 0.92, y: 0.0), startRadius: 0, endRadius: 260))
                    }
                    .overlay {
                        shape.strokeBorder(LinearGradient(colors: [Color.white.opacity(0.9), Color.white.opacity(0.0)],
                                                          startPoint: .top, endPoint: .center), lineWidth: 1)
                    }
                    .shadow(color: Color(hex: 0x1A1208).opacity(0.38), radius: 22, y: 12)
                    .shadow(color: SfPalette.sandLight.opacity(0.10), radius: 30)
            }
            .environment(\.sfInk, .paper)
            .environment(\.colorScheme, .light)
    }

    /// A single band of light that glides across the view once, [delay] seconds after it first
    /// appears (a premium "sheen" on the hero card and the wordmark). Never repeats; off with Reduce
    /// Motion and in Low Power Mode.
    func sfSheenOnce(delay: Double = 0.9, tint: Color = .white, strength: Double = 0.35) -> some View {
        modifier(SheenOnce(delay: delay, tint: tint, strength: strength))
    }
}

/// The system switch, sage when on: "on" is calm, terracotta stays the one action colour.
struct SfSwitchStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Toggle(configuration).toggleStyle(.switch).tint(SfPalette.sage)
    }
}

/// The bar's edge. Scrolled: the hard edge, so cards never show through the small title (1.6.0). At
/// rest: none, because the hard edge drew a grey band and a hairline across the empty top of a page.
private struct TopEdge: ViewModifier {
    @State private var scrolled = false

    func body(content: Content) -> some View {
        content
            .scrollEdgeEffectStyle(.hard, for: .top)
            .scrollEdgeEffectHidden(!scrolled, for: .top)
            .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 6 } action: { _, now in scrolled = now }
    }
}

/// The forest card surface (see `sfCard`). Static: drawn once, nothing animates in it.
struct SfCardFill<S: InsettableShape>: View {
    let shape: S

    var body: some View {
        shape
            .fill(LinearGradient(colors: [SfPalette.cardRaisedTop, SfPalette.cardRaisedBottom], startPoint: .top, endPoint: .bottom))
            .overlay {
                shape.fill(RadialGradient(colors: [SfPalette.sage.opacity(0.10), .clear],
                                          center: UnitPoint(x: 0.0, y: 0.0), startRadius: 0, endRadius: 280))
            }
            .overlay {
                shape.strokeBorder(LinearGradient(colors: [SfPalette.ink.opacity(0.17), SfPalette.ink.opacity(0.05), SfPalette.ink.opacity(0.02)],
                                                  startPoint: .top, endPoint: .bottom), lineWidth: 1)
            }
            .shadow(color: Color.black.opacity(0.32), radius: 18, y: 10)
    }
}

private struct SheenOnce: ViewModifier {
    let delay: Double
    let tint: Color
    let strength: Double
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var x: CGFloat = -1

    func body(content: Content) -> some View {
        let still = reduce || MotionPolicy.shared.lowPower
        content
            .overlay {
                if !still {
                    GeometryReader { g in
                        let w = g.size.width
                        LinearGradient(colors: [.clear, tint.opacity(strength), .clear], startPoint: .leading, endPoint: .trailing)
                            .frame(width: max(w * 0.35, 60))
                            .rotationEffect(.degrees(18))
                            .offset(x: x * (w * 1.4))
                            .frame(width: w, height: g.size.height, alignment: .center)
                    }
                    .mask(content)
                    .blendMode(.plusLighter)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                }
            }
            .onAppear {
                guard !still, x < 0 else { return }
                withAnimation(.easeInOut(duration: 1.1).delay(delay)) { x = 1 }
            }
    }
}


/// Simulator screenshots only (`-sfScrollBottom YES`): scrolls every visible vertical scroll view to
/// its end, Lists included (`defaultScrollAnchor` moved only plain ScrollViews: in the first
/// screenshot run the List pages stayed at the top). Never runs without the launch argument.
@MainActor
enum ScreenshotScroll {
    static var requested: Bool { UserDefaults.standard.bool(forKey: "sfScrollBottom") }

    static func run() async {
        guard requested else { return }
        for delay in [2.5, 1.5] {
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            for scene in UIApplication.shared.connectedScenes {
                guard let scene = scene as? UIWindowScene else { continue }
                for window in scene.windows where !window.isHidden { visit(window) }
            }
        }
    }

    private static func visit(_ view: UIView) {
        if let sv = view as? UIScrollView, !(sv is UITextView), !sv.isHidden, sv.alpha > 0.01 {
            let inset = sv.adjustedContentInset
            let end = sv.contentSize.height - sv.bounds.height + inset.bottom
            if end > -inset.top + 1, sv.contentSize.height > sv.bounds.width * 0.5 {
                sv.setContentOffset(CGPoint(x: sv.contentOffset.x, y: end), animated: false)
            }
        }
        for sub in view.subviews { visit(sub) }
    }
}

/// The sandstone arch (site `.stage-arch`) with its glow, the dark floor and whatever stands inside
/// it. [inner] is sized to the arch's opening (58 % of its width), so content never covers the legs.
/// The arch rises once on first appearance; with Reduce Motion it is simply there.
struct ArchStage<Content: View>: View {
    var height: CGFloat = 300
    @ViewBuilder var inner: (_ openingWidth: CGFloat) -> Content
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var risen = false

    private static var aspect: CGFloat { 900.0 / 1266.0 }

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        let archW = height * Self.aspect
        let opening = archW * 0.56
        ZStack(alignment: .bottom) {
            Group {
                if let arch = SfImages.arch {
                    Image(uiImage: arch).resizable().interpolation(.high).scaledToFit()
                        .shadow(color: SfPalette.sandLight.opacity(0.16), radius: 22)
                        .shadow(color: .black.opacity(0.45), radius: 16, x: 12, y: 14)
                } else {
                    ArchShape().stroke(SfPalette.sand.opacity(0.7), lineWidth: archW * 0.2)
                }
            }
            .frame(width: archW, height: height)
            .offset(y: still || risen ? 0 : 26)
            .opacity(still || risen ? 1 : 0)
            inner(opening)
                .frame(width: opening)
                .padding(.bottom, height * 0.02)
        }
        .frame(width: archW, height: height)
        // Glow (site `.glow`) and the dark floor are wider than the arch: drawn as a background so
        // they never widen the layout around the stage.
        .background(alignment: .bottom) {
            ZStack(alignment: .bottom) {
                RadialGradient(colors: [SfPalette.sandLight.opacity(0.28), SfPalette.terra.opacity(0.08), .clear],
                               center: .center, startRadius: 0, endRadius: height * 0.8)
                    .frame(width: archW * 2.4, height: height * 1.3)
                    .offset(y: -height * 0.08)
                    .opacity(still || risen ? 1 : 0)
                Ellipse().fill(RadialGradient(colors: [.black.opacity(0.6), .clear], center: .center, startRadius: 0, endRadius: archW * 0.9))
                    .frame(width: archW * 1.8, height: 44).offset(y: 20)
            }
            .frame(width: archW, height: height, alignment: .bottom)
            .allowsHitTesting(false)
        }
        .frame(maxWidth: .infinity)
        .onAppear {
            guard !still, !risen else { return }
            withAnimation(SfEase.outExpo(1.1).delay(0.05)) { risen = true }
        }
    }
}

/// A round-topped arch outline, the fallback when the arch image is missing.
struct ArchShape: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path()
        let radius = r.width / 2
        p.move(to: CGPoint(x: r.minX, y: r.maxY))
        p.addLine(to: CGPoint(x: r.minX, y: r.minY + radius))
        p.addArc(center: CGPoint(x: r.midX, y: r.minY + radius), radius: radius, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false)
        p.addLine(to: CGPoint(x: r.maxX, y: r.maxY))
        return p
    }
}

/// The SafeFrame shield (site `#sf-logo`, viewBox 200 180 624 704).
struct ShieldShape: Shape {
    func path(in r: CGRect) -> Path {
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: r.minX + (x - 200) / 624 * r.width, y: r.minY + (y - 180) / 704 * r.height)
        }
        var p = Path()
        p.move(to: pt(512, 196))
        p.addCurve(to: pt(796, 272), control1: pt(624, 250), control2: pt(716, 268))
        p.addLine(to: pt(796, 516))
        p.addCurve(to: pt(512, 862), control1: pt(796, 690), control2: pt(676, 800))
        p.addCurve(to: pt(228, 516), control1: pt(348, 800), control2: pt(228, 690))
        p.addLine(to: pt(228, 272))
        p.addCurve(to: pt(512, 196), control1: pt(308, 268), control2: pt(400, 250))
        p.closeSubpath()
        return p
    }
}
