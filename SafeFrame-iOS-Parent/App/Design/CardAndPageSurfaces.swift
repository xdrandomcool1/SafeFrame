import SwiftUI
import UIKit

/// The site's film grain, bundled at the app bundle root by both builds (XcodeGen `Resources/`,
/// xtool.yml `resources`). Loaded once; a missing file draws nothing, never a placeholder.
enum SfImages {
    static let grain = load("sf_grain", "png")

    private static func load(_ name: String, _ ext: String) -> UIImage? {
        if let p = Bundle.main.path(forResource: name, ofType: ext) { return UIImage(contentsOfFile: p) }
        return UIImage(named: "\(name).\(ext)")
    }
}

/// The page: the night, a far light over its top corners (ember right, deep green left) and the film
/// grain. Static and rasterised once; it sits behind the navigation bar and the tab bar so their
/// Liquid Glass has something to refract. The page's one real light is `sfAura` on a card, so a
/// [quiet] page (lists, sheets) keeps only a trace of it.
struct NightBackground: View {
    var quiet = false

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            let k = quiet ? 0.55 : 1.0
            ZStack {
                SfPalette.page
                RadialGradient(colors: [Color(hex: 0x1C5F4C).opacity(0.50 * k), Color(hex: 0x1C5F4C).opacity(0.14 * k), .clear],
                               center: UnitPoint(x: -0.05, y: 0.02), startRadius: 0, endRadius: w * 1.05)
                RadialGradient(colors: [Color(hex: 0xC4502C).opacity(0.42 * k), Color(hex: 0x8F3322).opacity(0.13 * k), .clear],
                               center: UnitPoint(x: 1.08, y: -0.04), startRadius: 0, endRadius: w * 0.95)
                RadialGradient(colors: [Color(hex: 0x1B5044).opacity(0.26 * k), .clear],
                               center: UnitPoint(x: 0.9, y: 1.08), startRadius: 0, endRadius: w * 1.0)
                if let g = SfImages.grain {
                    Image(uiImage: g).resizable(resizingMode: .tile).opacity(0.08).blendMode(.overlay)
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
    /// A list or scroll page on the night: the system's own content background off, the night behind.
    func sfPageBackground(quiet: Bool = false) -> some View {
        self.scrollContentBackground(.hidden)
            .background { NightBackground(quiet: quiet) }
            .modifier(TopEdge())
            .toggleStyle(SfSwitchStyle())
    }

    /// Rows of one inset grouped section on the night.
    func sfRows() -> some View {
        self.listRowBackground(SfPalette.row)
            .listRowSeparatorTint(SfPalette.hairline)
    }

    /// A free-standing card (site `.dlcard`, `.note`): dark glass with a warm rim that catches the
    /// light along its upper edge.
    func sfCard(padding: CGFloat = 20) -> some View {
        let shape = RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous)
        return self
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background { SfCardFill(shape: shape) }
            .environment(\.sfInk, .forest)
    }

    /// Paper (site `.t`, the light tiles) with its own daylight, amber above and sage below: only for
    /// what waits for the parent's answer.
    func sfPaper(padding: CGFloat = 20) -> some View {
        let shape = RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous)
        return self
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                shape.fill(SfPalette.paper)
                    .overlay {
                        shape.fill(EllipticalGradient(colors: [SfPalette.amber.opacity(0.50), .clear], center: .topTrailing,
                                                      startRadiusFraction: 0, endRadiusFraction: 0.75))
                    }
                    .overlay {
                        shape.fill(EllipticalGradient(colors: [SfPalette.sageLight.opacity(0.30), .clear], center: .bottomLeading,
                                                      startRadiusFraction: 0, endRadiusFraction: 0.6))
                    }
                    .drawingGroup()
            }
            .environment(\.sfInk, .paper)
            .environment(\.colorScheme, .light)
    }

    /// The rim alone, for glass pieces with their own fill (tiles, keys, buttons).
    func sfRim<S: InsettableShape>(_ shape: S, strength: Double = 1) -> some View {
        overlay {
            shape.strokeBorder(LinearGradient(colors: [SfPalette.rim.opacity(0.26 * strength), SfPalette.rim.opacity(0.09 * strength)],
                                              startPoint: .top, endPoint: UnitPoint(x: 0.5, y: 0.35)), lineWidth: 1)
                .allowsHitTesting(false)
        }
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

/// The dark glass surface (see `sfCard`). Static: flattened into one texture (`drawingGroup`), so
/// scrolling moves a picture instead of blending three masked gradients per card on every frame.
struct SfCardFill<S: InsettableShape>: View {
    let shape: S

    var body: some View {
        shape
            .fill(LinearGradient(colors: [SfPalette.glassTop, SfPalette.glassBottom], startPoint: .top, endPoint: .bottom))
            .overlay {
                // A breath of ember in the upper left corner (site `.dlcard`).
                shape.fill(EllipticalGradient(colors: [SfPalette.ember.opacity(0.10), .clear], center: .topLeading,
                                              startRadiusFraction: 0, endRadiusFraction: 0.8))
            }
            .sfRim(shape)
            .drawingGroup()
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
