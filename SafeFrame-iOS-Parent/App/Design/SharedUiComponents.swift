import Charts
import SafeFrameParentKit
import SwiftUI

// Small SafeFrame pieces on top of the native controls. Lists, toggles, pickers, steppers, date
// pickers, sheets, alerts, menus and the tab bar are the system's own.

/// Section header: the site's short terracotta rule before a quiet label (mixed case, as iOS).
struct SfHeader: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        HStack(spacing: 8) {
            Capsule().fill(SfPalette.terra).frame(width: 14, height: 2).accessibilityHidden(true)
            Text(text).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink2)
        }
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

/// The one primary action of a screen: terracotta, full width. Glass prominent in a bar, bordered
/// prominent in the content.
struct PrimaryButton: View {
    let title: String
    var symbol: String?
    var enabled = true
    var tint: Color = SfPalette.terraButton
    let action: () -> Void
    @Environment(\.sfButtonSurface) private var surface

    var body: some View {
        let button = Button {
            Haptics.tap()
            action()
        } label: {
            Label {
                Text(title).fontWeight(.semibold)
            } icon: {
                if let symbol { Image(systemName: symbol) }
            }
            .frame(maxWidth: .infinity)
        }
        .tint(tint)
        .controlSize(.large)
        .disabled(!enabled)
        if surface == .bar {
            button.buttonStyle(.glassProminent)
                .shadow(color: enabled ? tint.opacity(0.40) : .clear, radius: 16, y: 6)
        } else {
            button.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
                .shadow(color: enabled ? tint.opacity(0.35) : .clear, radius: 12, y: 5)
        }
    }
}

/// A secondary full-width button: glass in a bar, bordered in the content.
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
        .controlSize(.large)
        if surface == .bar {
            button.buttonStyle(.glass).tint(role == .destructive ? SfPalette.negative : SfPalette.ink)
        } else {
            button.buttonStyle(.bordered).buttonBorderShape(.capsule).tint(role == .destructive ? SfPalette.negative : SfPalette.ink)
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

/// The day ring (site `.kid__ring`): twelve faint ticks, a soft track, the used time as a terracotta
/// arc with a lamp at its head. Sweeps from zero once (1.2 s); later changes glide. Amber in the last
/// tenth, red at the limit.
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
        let arc: Color = progress >= 1 ? ink.serious : target >= 0.9 ? ink.attention : SfPalette.terra
        // 2.0: the arc deepens from a warm sand tail to its colour at the head, and the lamp glows.
        let tail: Color = progress >= 1 ? arc.opacity(0.55) : SfPalette.sandLight
        let line = size * 0.075
        let radius = size / 2 - size * 0.08
        ZStack {
            ForEach(0..<12, id: \.self) { i in
                Capsule().fill(ink.primary.opacity(i % 3 == 0 ? 0.30 : 0.14)).frame(width: 1.5, height: size * 0.035)
                    .offset(y: -size / 2 + size * 0.018).rotationEffect(.degrees(Double(i) * 30))
            }
            Circle().stroke(ink.track, lineWidth: line).padding(size * 0.08)
            Circle().trim(from: 0, to: shown)
                .stroke(AngularGradient(gradient: Gradient(colors: [tail, arc]), center: .center,
                                        startAngle: .degrees(0), endAngle: .degrees(max(360 * shown, 1))),
                        style: StrokeStyle(lineWidth: line, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .padding(size * 0.08)
                .shadow(color: arc.opacity(ink.isPaper ? 0.30 : 0.45), radius: line * 0.8)
            if shown > 0.02 {
                Circle().fill(Color.white).frame(width: line * 0.5, height: line * 0.5)
                    .shadow(color: SfPalette.sandLight, radius: line * 0.5)
                    .shadow(color: arc.opacity(0.8), radius: line)
                    .offset(y: -radius)
                    .rotationEffect(.degrees(360 * shown))
            }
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

/// Seven days as bars (Swift Charts): today terracotta, a day over its limit red, the limit a tick.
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
                .foregroundStyle(LinearGradient(colors: [color(d, last: d.id == days.count - 1),
                                                         color(d, last: d.id == days.count - 1).opacity(0.45)],
                                                startPoint: .top, endPoint: .bottom))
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

    private func color(_ d: Day, last: Bool) -> Color {
        if d.limit > 0 && d.minutes > d.limit { return SfPalette.negative }
        return last ? SfPalette.terra : SfPalette.sage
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

/// An action tile on sand paper (Ma: +15 perc, Szünet, Alvásidő): a faint well, terracotta while the
/// state it switches is on. Icon over label; side by side at the accessibility text sizes.
struct SfPaperTile<Label: View>: View {
    var active = false
    @ViewBuilder var label: Label
    @Environment(\.dynamicTypeSize) private var dts

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        let layout = dts.isAccessibilitySize ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 6))
        layout { label }
            .foregroundStyle(active ? SfPalette.onTerra : SfPalette.paperInk)
            .frame(maxWidth: .infinity, minHeight: dts.isAccessibilitySize ? 56 : 68)
            .padding(.horizontal, 6)
            .background {
                if active {
                    shape.fill(LinearGradient(colors: [SfPalette.terra, SfPalette.terraButton], startPoint: .top, endPoint: .bottom))
                        .shadow(color: SfPalette.terra.opacity(0.35), radius: 10, y: 4)
                } else {
                    shape.fill(SfPalette.paperInk.opacity(0.07))
                }
            }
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

/// A selectable chip (quick limits): a native bordered capsule, sand with a check when selected.
struct Chip: View {
    let title: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.selection()
            action()
        } label: {
            HStack(spacing: 4) {
                if selected { Image(systemName: "checkmark").font(.caption.weight(.bold)) }
                Text(title).font(.subheadline.weight(.medium)).lineLimit(1)
            }
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .tint(selected ? SfPalette.sand : SfPalette.ink2)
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
                                Image(systemName: "checkmark.shield.fill").font(.system(size: 13)).foregroundStyle(SfPalette.sand)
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
        .background(SfPalette.deep, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(SfPalette.ink.opacity(0.16), lineWidth: 1) }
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
