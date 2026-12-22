import Charts
import SafeFrameParentKit
import SwiftUI

// Small SafeFrame pieces on top of the native controls. Lists, toggles, pickers, steppers, date
// pickers, sheets, alerts, menus and the tab bar are the system's own.

/// Section header: the site's card heading (Inter, tight, mixed case).
struct SfHeader: View {
    let text: String
    @Environment(\.sfInk) private var ink
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text).sfDisplay(20, weight: 620, relativeTo: .title3, tracking: -0.03).foregroundStyle(ink.primary)
        .textCase(nil)
        .accessibilityAddTraits(.isHeader)
    }
}

/// Footer text under a section.
struct SfFooter: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(.footnote).foregroundStyle(SfPalette.muted) }
}

/// Row icon: an SF Symbol on a small rounded tile (the iOS Settings pattern, in forest colours).
struct RowIcon: View {
    let symbol: String
    var tint: Color = SfPalette.sageLight
    var fill: Color = SfPalette.raised

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 15, weight: .medium))
            .symbolRenderingMode(.hierarchical)
            .foregroundStyle(tint)
            .frame(width: 30, height: 30)
            .background(fill, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            .accessibilityHidden(true)
    }
}

/// A list row label: icon tile, title, optional subtitle.
struct RowLabel: View {
    let title: String
    var subtitle: String?
    var symbol: String?
    var tint: Color = SfPalette.sageLight
    var titleColor: Color = SfPalette.ink

    var body: some View {
        HStack(spacing: 14) {
            if let symbol { RowIcon(symbol: symbol, tint: tint) }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).foregroundStyle(titleColor)
                if let subtitle {
                    Text(subtitle).font(.footnote).foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .padding(.vertical, 2)
    }
}

/// A read-only fact: label left, value right (LabeledContent in the forest colours).
struct FactRow: View {
    let title: String
    let value: String
    var symbol: String?
    var tint: Color = SfPalette.sageLight
    var valueColor: Color = SfPalette.ink2

    var body: some View {
        LabeledContent {
            Text(value).foregroundStyle(valueColor).multilineTextAlignment(.trailing)
        } label: {
            RowLabel(title: title, symbol: symbol, tint: tint)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Where a button sits. Liquid Glass belongs to the functional layer that floats over the content
/// (`.bar`: the actions pinned to the bottom of a page, the lock screen's keypad). Inside scrolling
/// content, on sheets and on sand paper (`.content`, the default) the same buttons are bordered:
/// glass in the content would stack on the bars' glass and is not blurred by the scroll edge effect,
/// so it would collide with the navigation bar (1.4.0 screenshot 13).
enum SfButtonSurface { case bar, content }

private struct SfSurfaceKey: EnvironmentKey { static let defaultValue = SfButtonSurface.content }

extension EnvironmentValues {
    var sfButtonSurface: SfButtonSurface {
        get { self[SfSurfaceKey.self] }
        set { self[SfSurfaceKey.self] = newValue }
    }
}

/// The site's buttons (`.btn--terra`, `.btn--glass`): a capsule, lit along its upper edge. Prominent
/// carries its colour and a warm glow under it; quiet is dark glass, or a faint well on paper.
struct SfCapsuleStyle: ButtonStyle {
    enum Kind { case prominent(Color), quiet }
    var kind: Kind = .prominent(SfPalette.terraButton)
    var minHeight: CGFloat = 52
    @Environment(\.isEnabled) private var enabled
    @Environment(\.sfInk) private var ink

    func makeBody(configuration: Configuration) -> some View {
        let label = configuration.label
            .font(.body.weight(.semibold))
            .multilineTextAlignment(.center)
            .padding(.horizontal, 18).padding(.vertical, 8)
            .frame(minHeight: minHeight)
        Group {
            switch kind {
            case .prominent(let tint):
                label
                    .foregroundStyle(enabled ? SfPalette.onTerra : ink.muted)
                    .background {
                        if enabled {
                            // The shadow belongs to the fill: a shadow on the finished view would need
                            // an extra offscreen pass per frame.
                            Capsule().fill(tint.shadow(.drop(color: SfPalette.glow.opacity(ink.isPaper ? 0.30 : 0.42), radius: 16, y: 7)))
                                .overlay {
                                    Capsule().strokeBorder(LinearGradient(colors: [Color(hex: 0xFFE2B8, alpha: 0.55), .clear],
                                                                          startPoint: .top, endPoint: .center), lineWidth: 1)
                                }
                        } else {
                            Capsule().fill(ink.primary.opacity(0.10))
                        }
                    }
            case .quiet:
                label
                    .foregroundStyle(configuration.role == .destructive ? ink.serious : ink.primary)
                    .background { Capsule().fill(ink.isPaper ? ink.primary.opacity(0.09) : SfPalette.raised) }
                    .sfRim(Capsule(), strength: ink.isPaper ? 0 : 1)
                    .opacity(enabled ? 1 : 0.45)
            }
        }
        .contentShape(Capsule())
        .brightness(configuration.isPressed ? -0.06 : 0)
        .scaleEffect(configuration.isPressed ? 0.975 : 1)
        .animation(.spring(response: 0.28, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

/// The one primary action of a screen: terracotta, full width, the same in a bar and in the content.
struct PrimaryButton: View {
    let title: String
    var symbol: String?
    var enabled = true
    var tint: Color = SfPalette.terraButton
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.tap()
            action()
        } label: {
            Label {
                Text(title)
            } icon: {
                if let symbol { Image(systemName: symbol) }
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(SfCapsuleStyle(kind: .prominent(tint)))
        .disabled(!enabled)
    }
}

/// A secondary full-width button: Liquid Glass in a bar, the site's dark glass in the content.
struct SecondaryButton: View {
    let title: String
    var symbol: String?
    var role: ButtonRole?
    let action: () -> Void
    @Environment(\.sfButtonSurface) private var surface

    var body: some View {
        let button = Button(role: role) {
            Haptics.tap()
            action()
        } label: {
            Label {
                Text(title).fontWeight(.medium)
            } icon: {
                if let symbol { Image(systemName: symbol) }
            }
            .frame(maxWidth: .infinity)
        }
        if surface == .bar {
            button.controlSize(.large).buttonStyle(.glass).tint(role == .destructive ? SfPalette.negative : SfPalette.ink)
        } else {
            button.buttonStyle(SfCapsuleStyle(kind: .quiet))
        }
    }
}

/// The child's initial on a sand disc.
struct Avatar: View {
    let name: String
    var size: CGFloat = 34

    var body: some View {
        Text(String(name.prefix(1)).uppercased())
            .font(SfFont.numeral(size * 0.5))
            .foregroundStyle(SfPalette.paperInk)
            .frame(width: size, height: size)
            .background(LinearGradient(colors: [SfPalette.sand2, SfPalette.sand], startPoint: .top, endPoint: .bottom), in: Circle())
            .accessibilityHidden(true)
    }
}

/// The signature: the black plate the screen protection draws, small, on a row-icon tile.
struct PlateMark: View {
    var size: CGFloat = 30
    var body: some View {
        RoundedRectangle(cornerRadius: 2.5)
            .fill(SfPalette.plate)
            .overlay { RoundedRectangle(cornerRadius: 2.5).strokeBorder(SfPalette.ink.opacity(0.25), lineWidth: 1) }
            .frame(width: size * 0.58, height: size * 0.42)
            .frame(width: size, height: size)
            .background(SfPalette.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            .accessibilityHidden(true)
    }
}

struct StatusDot: View {
    let color: Color
    var size: CGFloat = 8
    var body: some View { Circle().fill(color).frame(width: size, height: size).accessibilityHidden(true) }
}

func severityColor(_ s: Severity, _ ink: SfInk = .forest) -> Color {
    switch s { case .high: ink.serious; case .medium: ink.attention; case .low: ink.ok }
}

/// The day dial (the site's "Napi keret" tile): 120 ticks around, the used time as an ember arc with
/// its own glow. Sweeps from zero once (1.3 s); later changes glide. Red at the limit.
struct TimeRing<Content: View>: View {
    let progress: Double
    let size: CGFloat
    @ViewBuilder var content: Content
    @Environment(\.sfInk) private var ink
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown: Double = 0
    @State private var played = false

    var body: some View {
        let target = min(max(progress, 0), 1)
        let line = size * 0.085
        let inset = line * 0.62
        // One of 120 steps around the circle: 0.35 tick, 0.65 gap (site `.dial__t`).
        let step = (size - inset * 2) * .pi / 120
        let arc = progress >= 1 ? [Color(hex: 0xFFB59A), SfPalette.negative, Color(hex: 0xB3301C)]
                                : [Color(hex: 0xFFE2B8), SfPalette.ember, SfPalette.emberDeep]
        let gradient = AngularGradient(gradient: Gradient(colors: arc), center: .center,
                                       startAngle: .degrees(0), endAngle: .degrees(max(360 * shown, 1)))
        ZStack {
            ZStack {
                Circle().trim(from: shown, to: 1)
                    .stroke(ink.primary.opacity(0.30), style: StrokeStyle(lineWidth: line * 0.85, lineCap: .butt, dash: [step * 0.35, step * 0.65]))
                    .padding(inset)
                Circle().trim(from: 0, to: shown)
                    .stroke(gradient, style: StrokeStyle(lineWidth: line * 1.7, lineCap: .butt))
                    .padding(inset)
                    .blur(radius: line)
                    .opacity(0.55)
                Circle().trim(from: 0, to: shown)
                    .stroke(gradient, style: StrokeStyle(lineWidth: line, lineCap: .butt))
                    .padding(inset)
            }
            .rotationEffect(.degrees(-90))
            // One texture, with room for the glow: the blur is computed once, not on every frame
            // the card moves.
            .padding(line * 3)
            .drawingGroup()
            .padding(-line * 3)
            content
        }
        .frame(width: size, height: size)
        .onAppear {
            guard !played else { shown = target; return }
            played = true
            sweep(to: target, first: true)
        }
        .onChange(of: target) { _, t in sweep(to: t, first: false) }
    }

    private func sweep(to t: Double, first: Bool) {
        if reduce || MotionPolicy.shared.lowPower { shown = t; return }
        withAnimation(first ? SfEase.outExpo(1.3).delay(0.2) : SfEase.soft(0.6)) { shown = t }
    }
}

/// Seven days as bars (Swift Charts): today ember, a day over its limit red, the limit a tick.
/// The bars grow once, one after another.
struct WeekChart: View {
    let week: [Int]
    let limits: [Int]
    let labels: [String]
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var grown = false

    private struct Day: Identifiable {
        let id: Int
        let label: String
        let minutes: Int
        let limit: Int
    }

    var body: some View {
        let days = week.indices.map { Day(id: $0, label: labels.indices.contains($0) ? labels[$0] : "", minutes: week[$0],
                                          limit: limits.indices.contains($0) ? limits[$0] : 0) }
        let still = reduce || MotionPolicy.shared.lowPower
        Chart(days) { d in
            BarMark(x: .value("Nap", d.label), y: .value("Perc", still || grown ? d.minutes : 0), width: .ratio(0.5))
                .foregroundStyle(LinearGradient(colors: colors(d, last: d.id == days.count - 1), startPoint: .top, endPoint: .bottom))
                .clipShape(Capsule())
            if d.limit > 0 {
                PointMark(x: .value("Nap", d.label), y: .value("Keret", d.limit))
                    .symbol { Capsule().fill(SfPalette.ink.opacity(0.45)).frame(width: 18, height: 2) }
            }
        }
        .chartYScale(domain: 0...Double(max(week.max() ?? 0, limits.max() ?? 0, 60)) * 1.08)
        .chartYAxis(.hidden)
        .chartXAxis {
            AxisMarks { v in
                AxisValueLabel {
                    if let s = v.as(String.self) {
                        Text(s).font(.caption2.weight(.medium))
                            .foregroundStyle(s == days.last?.label ? SfPalette.ink : SfPalette.muted)
                    }
                }
            }
        }
        .frame(height: 120)
        .onAppear {
            guard !still, !grown else { return }
            withAnimation(SfEase.outExpo(1.0).delay(0.15)) { grown = true }
        }
    }

    private func colors(_ d: Day, last: Bool) -> [Color] {
        if d.limit > 0 && d.minutes > d.limit { return [SfPalette.negative, SfPalette.negative.opacity(0.4)] }
        return last ? [Color(hex: 0xFFE2B8), SfPalette.ember, SfPalette.emberDeep] : [SfPalette.sageLight.opacity(0.75), SfPalette.sage.opacity(0.35)]
    }
}

/// Chips that wrap onto the next line.
struct FlowLayout: Layout {
    var spacing: CGFloat = 8
    var lineSpacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, rowH: CGFloat = 0, maxX: CGFloat = 0
        for s in subviews {
            let sz = fitted(s, width)
            if x > 0, x + sz.width > width { x = 0; y += rowH + lineSpacing; rowH = 0 }
            x += sz.width + spacing
            rowH = max(rowH, sz.height)
            maxX = max(maxX, x - spacing)
        }
        return CGSize(width: proposal.width ?? maxX, height: y + rowH)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, rowH: CGFloat = 0
        for s in subviews {
            let sz = fitted(s, bounds.width)
            if x > bounds.minX, x + sz.width > bounds.maxX { x = bounds.minX; y += rowH + lineSpacing; rowH = 0 }
            s.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(sz))
            x += sz.width + spacing
            rowH = max(rowH, sz.height)
        }
    }

    /// The item's own size, or wrapped to the line width when it is wider (large Dynamic Type).
    private func fitted(_ s: LayoutSubview, _ width: CGFloat) -> CGSize {
        let ideal = s.sizeThatFits(.unspecified)
        guard width.isFinite, ideal.width > width else { return ideal }
        return s.sizeThatFits(ProposedViewSize(width: width, height: nil))
    }
}

/// Side by side at normal text sizes, stacked at the accessibility sizes (HIG: at AX sizes lay
/// content out vertically instead of squeezing it).
struct AdaptiveStack<Content: View>: View {
    var spacing: CGFloat = 12
    var alignment: VerticalAlignment = .center
    @ViewBuilder var content: Content
    @Environment(\.dynamicTypeSize) private var dts

    var body: some View {
        let layout = dts.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: spacing))
            : AnyLayout(HStackLayout(alignment: alignment, spacing: spacing))
        layout { content }
    }
}

/// An action tile (Ma: +15 perc, Szünet, Alvásidő; the four SOS answers): glass on the night, a faint
/// well on paper, ember while the state it switches is on. Icon over label; side by side at the
/// accessibility text sizes. `SfTile.icon` is the icon's colour on that ground.
struct SfTile<Label: View>: View {
    var active = false
    @ViewBuilder var label: Label
    @Environment(\.dynamicTypeSize) private var dts
    @Environment(\.sfInk) private var ink

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        let layout = dts.isAccessibilitySize ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 6))
        layout { label }
            .foregroundStyle(active ? SfPalette.onTerra : ink.primary)
            .frame(maxWidth: .infinity, minHeight: dts.isAccessibilitySize ? 56 : 72)
            .padding(.horizontal, 6)
            .background {
                if active {
                    shape.fill(LinearGradient(colors: [SfPalette.terraButton, Color(hex: 0x934731)], startPoint: .top, endPoint: .bottom)
                        .shadow(.drop(color: SfPalette.glow.opacity(0.35), radius: 12, y: 5)))
                } else {
                    shape.fill(ink.primary.opacity(0.08))
                }
            }
            .sfRim(shape, strength: active ? 1.6 : ink.isPaper ? 0 : 1)
            .contentShape(shape)
    }
}

/// Press feedback for tiles and cards: a small spring sink.
struct SfPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.955 : 1)
            .brightness(configuration.isPressed ? -0.04 : 0)
            .animation(.spring(response: 0.28, dampingFraction: 0.62), value: configuration.isPressed)
    }
}

/// A selectable chip (quick limits), the site's segment: the chosen one off-white with dark text.
struct Chip: View {
    let title: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.selection()
            action()
        } label: {
            Text(title).font(.subheadline.weight(.semibold)).lineLimit(1)
                .foregroundStyle(selected ? SfPalette.forest : SfPalette.ink)
                .padding(.horizontal, 14)
                .frame(minHeight: 38)
                .background(selected ? SfPalette.ink : SfPalette.ink.opacity(0.12), in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(SfPressStyle())
        .animation(SfEase.spring, value: selected)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// What the screen protection does, drawn: a small phone with a feed, one picture covered by the
/// plate. The plate slides over once when the view first appears.
struct ProtectionPreview: View {
    var width: CGFloat = 118
    var covered = true
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var swept = false

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        VStack(spacing: 10) {
            Capsule().fill(Color.white.opacity(0.10)).frame(width: 34, height: 4)
            post { dusk }
            post {
                ZStack {
                    field
                    if covered {
                        GeometryReader { g in
                            ZStack {
                                SfPalette.plate
                                ShieldShape().fill(SfPalette.ink).frame(width: 15, height: 17)
                            }
                            .frame(width: g.size.width)
                            .offset(x: still || swept ? 0 : -g.size.width - 4)
                        }
                    }
                }
            }
            post(short: true) { dusk }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 12)
        .frame(width: width)
        .background(SfPalette.night, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .sfRim(RoundedRectangle(cornerRadius: 24, style: .continuous), strength: 1.6)
        .onAppear {
            guard !still, !swept else { return }
            withAnimation(SfEase.outExpo(1.0).delay(0.5)) { swept = true }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Egy hírfolyam a gyerek telefonján: az egyik képet fekete négyzet takarja")
    }

    private func post<V: View>(short: Bool = false, @ViewBuilder image: () -> V) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 5) {
                Circle().fill(Color.white.opacity(0.10)).frame(width: 11, height: 11)
                Capsule().fill(Color.white.opacity(0.10)).frame(width: 44, height: 5)
            }
            image().frame(maxWidth: .infinity).frame(height: short ? 34 : 60)
                .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
        }
    }

    private var dusk: some View {
        Canvas { ctx, s in
            let w = s.width, h = s.height
            ctx.fill(Path(CGRect(origin: .zero, size: s)), with: .color(Color(hex: 0x3A3550)))
            ctx.fill(Path(CGRect(x: 0, y: h * 0.35, width: w, height: h)), with: .color(Color(hex: 0x6E5468)))
            ctx.fill(Path(ellipseIn: CGRect(x: w * 0.68 - h * 0.16, y: h * 0.52 - h * 0.16, width: h * 0.32, height: h * 0.32)), with: .color(Color(hex: 0xE8A44A)))
            var p = Path()
            p.move(to: CGPoint(x: 0, y: h * 0.70))
            p.addQuadCurve(to: CGPoint(x: w * 0.52, y: h * 0.68), control: CGPoint(x: w * 0.25, y: h * 0.52))
            p.addQuadCurve(to: CGPoint(x: w, y: h * 0.62), control: CGPoint(x: w * 0.78, y: h * 0.82))
            p.addLine(to: CGPoint(x: w, y: h)); p.addLine(to: CGPoint(x: 0, y: h)); p.closeSubpath()
            ctx.fill(p, with: .color(Color(hex: 0x2B2530)))
        }
    }

    private var field: some View {
        Canvas { ctx, s in
            let w = s.width, h = s.height
            ctx.fill(Path(CGRect(origin: .zero, size: s)), with: .color(Color(hex: 0x8DA3A6)))
            var a = Path()
            a.move(to: CGPoint(x: 0, y: h * 0.62))
            a.addQuadCurve(to: CGPoint(x: w, y: h * 0.58), control: CGPoint(x: w * 0.4, y: h * 0.38))
            a.addLine(to: CGPoint(x: w, y: h)); a.addLine(to: CGPoint(x: 0, y: h)); a.closeSubpath()
            ctx.fill(a, with: .color(Color(hex: 0x5E7A5B)))
        }
    }
}
