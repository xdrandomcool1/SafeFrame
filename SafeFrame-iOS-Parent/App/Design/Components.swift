import SafeFrameParentKit
import SwiftUI

// The Android components (ui/components/Components.kt) in SwiftUI, same sizes and colours.

/// Scrollable page: a sub-page back row, mono eyebrow, serif title (44), mono subtitle, content.
struct Page<Content: View, Trailing: View>: View {
    let title: String
    var subtitle: String?
    var eyebrow: String?
    var titleSize: CGFloat = 44
    var backLabel: String?
    var onBack: (() -> Void)?
    @ViewBuilder var trailing: Trailing
    @ViewBuilder var content: Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                if let onBack {
                    Button(action: onBack) {
                        HStack(spacing: 2) {
                            Image(systemName: "chevron.left").font(.system(size: 17, weight: .medium))
                            Text(backLabel ?? "").font(SfFont.bodyLarge)
                        }
                        .foregroundStyle(SfPalette.ink)
                        .frame(minHeight: Sf.minTouch)
                        .padding(.trailing, 12)
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .padding(.top, 4)
                } else {
                    Spacer().frame(height: 24)
                }
                HStack(alignment: .center) {
                    VStack(alignment: .leading, spacing: 4) {
                        if let eyebrow { Text(eyebrow).font(SfFont.label).foregroundStyle(SfPalette.ink2) }
                        Text(title)
                            .font(SfFont.serif(titleSize))
                            .tracking(-titleSize * 0.015)
                            .foregroundStyle(SfPalette.ink)
                            .accessibilityAddTraits(.isHeader)
                    }
                    Spacer(minLength: 8)
                    trailing
                }
                if let subtitle {
                    Text(subtitle)
                        .font(SfFont.mono(13, .regular))
                        .lineSpacing(5)
                        .foregroundStyle(SfPalette.ink2)
                        .padding(.top, 12)
                }
                Spacer().frame(height: 20)
                content
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.bottom, 24)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
        // CI screenshots: `-sfScrollBottom YES` shows the end of every page.
        .defaultScrollAnchor(UserDefaults.standard.bool(forKey: "sfScrollBottom") ? .bottom : .top)
    }
}

extension Page where Trailing == EmptyView {
    init(title: String, subtitle: String? = nil, eyebrow: String? = nil, titleSize: CGFloat = 44,
         backLabel: String? = nil, onBack: (() -> Void)? = nil, @ViewBuilder content: () -> Content) {
        self.init(title: title, subtitle: subtitle, eyebrow: eyebrow, titleSize: titleSize, backLabel: backLabel, onBack: onBack,
                  trailing: { EmptyView() }, content: content)
    }
}

/// "• Jelzések": mono label with a small dot; [large] makes the dot coral.
struct SectionHeader<Trailing: View>: View {
    let text: String
    var large = false
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 8) {
            Circle().fill(large ? SfPalette.primary : SfPalette.ink).frame(width: 5, height: 5)
            Text(text).font(SfFont.label).foregroundStyle(SfPalette.ink).frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)
            trailing
        }
        .padding(.horizontal, 4)
        .padding(.bottom, 12)
    }
}

extension SectionHeader where Trailing == EmptyView {
    init(_ text: String, large: Bool = false) { self.init(text: text, large: large, trailing: { EmptyView() }) }
}

/// A burner card: glass frame (radius 28, 8 pt padding) around a navy card, or a paper card.
struct SurfaceCard<Content: View>: View {
    var paper = false
    var raised = false
    var padding: EdgeInsets = EdgeInsets(top: 20, leading: 20, bottom: 20, trailing: 20)
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) { content }
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .modifier(CardFill(paper: paper, raised: raised))
            .environment(\.sf, paper ? .paper : .night)
            .padding(8)
            .sfFrame()
    }
}

private struct CardFill: ViewModifier {
    let paper: Bool
    let raised: Bool
    func body(content: Content) -> some View {
        if paper { content.sfPaper() } else { content.sfSurface(raised: raised) }
    }
}

extension EdgeInsets {
    static func all(_ v: CGFloat) -> EdgeInsets { EdgeInsets(top: v, leading: v, bottom: v, trailing: v) }
    static func vertical(_ v: CGFloat) -> EdgeInsets { EdgeInsets(top: v, leading: 0, bottom: v, trailing: 0) }
}

/// Grouped rows in a frame: label above, rows on one card, mono footer below.
struct InsetGroup<Content: View>: View {
    var header: String?
    var footer: String?
    var paper = false
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let header { SectionHeader(header) }
            VStack(spacing: 0) { content }
                .frame(maxWidth: .infinity)
                .modifier(CardFill(paper: paper, raised: false))
                .environment(\.sf, paper ? .paper : .night)
                .padding(8)
                .sfFrame()
            if let footer {
                Text(footer)
                    .font(SfFont.bodySmall)
                    .lineSpacing(3)
                    .foregroundStyle(SfPalette.muted)
                    .padding(.horizontal, 8)
                    .padding(.top, 8)
            }
            Spacer().frame(height: Sf.groupGap)
        }
    }
}

struct RowDivider: View {
    var inset = true
    @Environment(\.sf) private var sf
    var body: some View {
        Rectangle().fill(sf.separator).frame(height: 1).padding(.leading, inset ? 64 : Sf.rowPadding)
    }
}

/// Icon well: glyph on the raised surface (32 pt, r12).
struct IconTile: View {
    let glyph: Glyph
    var tint: Color?
    var size: CGFloat = 32
    var iconSize: CGFloat = 18
    @Environment(\.sf) private var sf

    var body: some View {
        glyph.view(size: iconSize)
            .foregroundStyle(tint ?? sf.secondary)
            .frame(width: size, height: size)
            .background(sf.raised, in: RoundedRectangle(cornerRadius: Sf.iconTileRadius, style: .continuous))
    }
}

/// A list row: icon well (or a custom leading view), title + mono subtitle, value, chevron.
struct GroupRow<Leading: View, Trailing: View>: View {
    let title: String
    var subtitle: String?
    var glyph: Glyph?
    var iconTint: Color?
    var value: String?
    var showChevron = false
    var titleColor: Color?
    var action: (() -> Void)?
    @ViewBuilder var leading: Leading
    @ViewBuilder var trailing: Trailing
    @Environment(\.sf) private var sf

    var body: some View {
        let row = HStack(spacing: 0) {
            if Leading.self != EmptyView.self {
                leading
                Spacer().frame(width: 16)
            } else if let glyph {
                IconTile(glyph: glyph, tint: iconTint)
                Spacer().frame(width: 16)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(SfFont.titleMedium).foregroundStyle(titleColor ?? sf.ink)
                if let subtitle {
                    Text(subtitle).font(SfFont.bodySmall).lineSpacing(2).foregroundStyle(sf.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let value {
                Text(value).font(SfFont.bodyLarge).foregroundStyle(sf.secondary).lineLimit(1).padding(.leading, 8)
            }
            trailing
            if showChevron {
                SfIcon.chevron.image.resizable().renderingMode(.template).frame(width: 18, height: 18)
                    .foregroundStyle(sf.muted).padding(.leading, 8)
            }
        }
        .padding(.horizontal, Sf.rowPadding)
        .padding(.vertical, 12)
        .frame(minHeight: Sf.rowHeight)
        .contentShape(.rect)

        if let action {
            Button { Haptics.tap(); action() } label: { row }.buttonStyle(PressStyle())
        } else {
            row.accessibilityElement(children: .combine)
        }
    }
}

extension GroupRow where Leading == EmptyView, Trailing == EmptyView {
    init(_ title: String, subtitle: String? = nil, glyph: Glyph? = nil, iconTint: Color? = nil, value: String? = nil,
         showChevron: Bool = false, titleColor: Color? = nil, action: (() -> Void)? = nil) {
        self.init(title: title, subtitle: subtitle, glyph: glyph, iconTint: iconTint, value: value, showChevron: showChevron,
                  titleColor: titleColor, action: action, leading: { EmptyView() }, trailing: { EmptyView() })
    }
}

extension GroupRow where Leading == EmptyView {
    init(_ title: String, subtitle: String? = nil, glyph: Glyph? = nil, iconTint: Color? = nil, value: String? = nil,
         showChevron: Bool = false, titleColor: Color? = nil, action: (() -> Void)? = nil, @ViewBuilder trailing: () -> Trailing) {
        self.init(title: title, subtitle: subtitle, glyph: glyph, iconTint: iconTint, value: value, showChevron: showChevron,
                  titleColor: titleColor, action: action, leading: { EmptyView() }, trailing: trailing)
    }
}

extension GroupRow where Trailing == EmptyView {
    init(_ title: String, subtitle: String? = nil, value: String? = nil, showChevron: Bool = false,
         action: (() -> Void)? = nil, @ViewBuilder leading: () -> Leading) {
        self.init(title: title, subtitle: subtitle, glyph: nil, iconTint: nil, value: value, showChevron: showChevron,
                  titleColor: nil, action: action, leading: leading, trailing: { EmptyView() })
    }
}

/// Dims a row a little while pressed (Compose ripple stand-in).
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(configuration.isPressed ? Color.white.opacity(0.06) : .clear)
    }
}

/// Row with a coral switch; the whole row toggles.
struct ToggleRow: View {
    let title: String
    var subtitle: String?
    var glyph: Glyph?
    let isOn: Bool
    var enabled = true
    let onChange: (Bool) -> Void
    @Environment(\.sf) private var sf

    var body: some View {
        Button {
            Haptics.tap()
            onChange(!isOn)
        } label: {
            HStack(spacing: 0) {
                if let glyph { IconTile(glyph: glyph); Spacer().frame(width: 16) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(SfFont.titleMedium).foregroundStyle(sf.ink)
                    if let subtitle { Text(subtitle).font(SfFont.bodySmall).lineSpacing(2).foregroundStyle(sf.secondary) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Spacer().frame(width: 12)
                SfSwitch(isOn: isOn)
            }
            .padding(.horizontal, Sf.rowPadding)
            .padding(.vertical, 12)
            .frame(minHeight: Sf.rowHeight)
            .contentShape(.rect)
        }
        .buttonStyle(PressStyle())
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityValue(isOn ? "Be" : "Ki")
        .accessibilityAddTraits(.isToggle)
    }
}

/// Material 3 switch in SafeFrame colours: coral track, white thumb; off = raised track, ink2 thumb.
struct SfSwitch: View {
    let isOn: Bool
    var body: some View {
        ZStack(alignment: isOn ? .trailing : .leading) {
            Capsule()
                .fill(isOn ? SfPalette.primary : SfPalette.raised)
                .overlay { if !isOn { Capsule().strokeBorder(SfPalette.line2, lineWidth: 2) } }
                .frame(width: 52, height: 32)
            Circle()
                .fill(isOn ? Color.white : SfPalette.ink2)
                .frame(width: isOn ? 24 : 16, height: isOn ? 24 : 16)
                .padding(isOn ? 4 : 8)
        }
        .animation(.snappy(duration: 0.18), value: isOn)
        .accessibilityHidden(true)
    }
}

/// The one primary action of a screen: a white pill with navy text.
struct PrimaryButton: View {
    let title: String
    var glyph: Glyph?
    var enabled = true
    var height: CGFloat = 52
    let action: () -> Void

    var body: some View {
        Button { Haptics.tap(); action() } label: {
            HStack(spacing: 8) {
                if let glyph { glyph.view(size: 18) }
                Text(title).font(SfFont.labelLarge).multilineTextAlignment(.center)
            }
            .foregroundStyle(SfPalette.onButton)
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(SfPalette.button, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
    }
}

/// Pill button: white fill ("Mehet"), or raised with a hairline ring ("Most nem").
struct CapsuleButton: View {
    let title: String
    var filled = false
    var glyph: Glyph?
    var height: CGFloat = 44
    var fullWidth = false
    let action: () -> Void
    @Environment(\.sf) private var sf

    var body: some View {
        let onPaper = !sf.isDark
        let fg: Color = filled ? (onPaper ? .white : SfPalette.onButton) : sf.ink
        Button { Haptics.tap(); action() } label: {
            HStack(spacing: 6) {
                if let glyph { glyph.view(size: 18) }
                Text(title).font(SfFont.labelLarge)
            }
            .foregroundStyle(fg)
            .padding(.horizontal, 18)
            .padding(.vertical, 10)
            .frame(maxWidth: fullWidth ? .infinity : nil, minHeight: height)
            .background {
                if filled {
                    Capsule().fill(onPaper ? SfPalette.paperInk : SfPalette.button)
                } else {
                    Capsule().fill(sf.raised).overlay { Capsule().strokeBorder(onPaper ? Color(argb: 0x2921140C) : SfPalette.line2, lineWidth: 1) }
                }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

/// Text-only pill ("Elfelejtettem a PIN-t", "Mégse").
struct SecondaryButton: View {
    let title: String
    var color: Color = SfPalette.ink
    let action: () -> Void
    var body: some View {
        Button { Haptics.tap(); action() } label: {
            Text(title).font(SfFont.labelLarge).foregroundStyle(color)
                .frame(maxWidth: .infinity, minHeight: Sf.minTouch).contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

/// Choice chip: hairline ring; selected = white pill with navy text and a check.
struct GlassChip: View {
    let title: String
    let selected: Bool
    var glyph: Glyph?
    let action: () -> Void

    var body: some View {
        Button { Haptics.tap(); action() } label: {
            HStack(spacing: 6) {
                if selected { SfIcon.check16.image.resizable().renderingMode(.template).frame(width: 16, height: 16) }
                else if let glyph { glyph.view(size: 16) }
                Text(title).font(SfFont.mono(13, .medium)).lineLimit(1)
            }
            .foregroundStyle(selected ? SfPalette.onButton : SfPalette.ink)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .frame(minHeight: 36)
            .background {
                if selected { Capsule().fill(SfPalette.button) }
                else { Capsule().fill(SfPalette.raised).overlay { Capsule().strokeBorder(SfPalette.line2, lineWidth: 1) } }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Quiet fact inside a card ("Keret: 2 óra"): mono on a raised pill.
struct InfoChip: View {
    let text: String
    let glyph: Glyph
    @Environment(\.sf) private var sf
    var body: some View {
        HStack(spacing: 6) {
            glyph.view(size: 14).foregroundStyle(sf.secondary)
            Text(text).font(SfFont.labelMedium).foregroundStyle(sf.ink).lineLimit(1)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .frame(minHeight: 30)
        .background(sf.raised, in: Capsule())
    }
}

/// The day ring: 48 quarter-hour ticks, a hairline track and the used time as a coral arc.
struct TimeRing<Content: View>: View {
    let progress: Double
    let size: CGFloat
    @ViewBuilder var content: Content

    var body: some View {
        let p = min(max(progress, 0), 1)
        let arc: Color = progress >= 1 ? SfPalette.negative : p >= 0.9 ? SfPalette.attention : SfPalette.primary
        ZStack {
            Canvas { ctx, sz in
                let d = min(sz.width, sz.height)
                let stroke = d * 0.055
                let tickOuter = d / 2
                let tickZone = d * 0.05
                let ring = tickOuter - tickZone - stroke
                let c = CGPoint(x: sz.width / 2, y: sz.height / 2)
                for i in 0..<48 {
                    let major = i % 4 == 0
                    let a = (Double(i) * 7.5 - 90) * .pi / 180
                    let len = major ? tickZone : tickZone * 0.55
                    var path = Path()
                    path.move(to: CGPoint(x: c.x + cos(a) * (tickOuter - len), y: c.y + sin(a) * (tickOuter - len)))
                    path.addLine(to: CGPoint(x: c.x + cos(a) * tickOuter, y: c.y + sin(a) * tickOuter))
                    ctx.stroke(path, with: .color(.white.opacity(major ? 0.40 : 0.16)), style: StrokeStyle(lineWidth: d * 0.008, lineCap: .round))
                }
                let circle = Path(ellipseIn: CGRect(x: c.x - ring, y: c.y - ring, width: ring * 2, height: ring * 2))
                ctx.stroke(circle, with: .color(.white.opacity(0.10)), lineWidth: stroke)
                if p > 0 {
                    var arcPath = Path()
                    arcPath.addArc(center: c, radius: ring, startAngle: .degrees(-90), endAngle: .degrees(-90 + 360 * p), clockwise: false)
                    ctx.stroke(arcPath, with: .color(arc), style: StrokeStyle(lineWidth: stroke, lineCap: .round))
                }
            }
            content
        }
        .frame(width: size, height: size)
    }
}

/// Quick action ("+15 perc"): a small frame with a navy well; active = coral well.
struct QuickTile: View {
    let glyph: Glyph
    let label: String
    var active = false
    let action: () -> Void

    var body: some View {
        Button { Haptics.notify(); action() } label: {
            VStack(spacing: 8) {
                glyph.view(size: 20)
                    .foregroundStyle(active ? SfPalette.onPrimary : SfPalette.ink)
                    .frame(width: 44, height: 44)
                    .background(active ? SfPalette.primary : SfPalette.card, in: Circle())
                Text(label).font(SfFont.mono(12, .medium)).foregroundStyle(SfPalette.ink)
                    .multilineTextAlignment(.center).lineLimit(2)
            }
            .padding(.vertical, 16)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity)
            .sfFrame(radius: Sf.tileRadius)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityValue(active ? "aktív" : "")
    }
}

/// A stat: serif figure over a mono label, on a raised well.
struct StatTile: View {
    let label: String
    let value: String
    @Environment(\.sf) private var sf
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).font(SfFont.headlineSmall).foregroundStyle(sf.ink)
            Text(label).font(SfFont.labelMedium).foregroundStyle(sf.secondary)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .sfSurface(raised: true)
        .accessibilityElement(children: .combine)
    }
}

/// The child's initial on a raised circle (44 pt).
struct Avatar: View {
    let initial: String
    var body: some View {
        Text(initial)
            .font(SfFont.serif(22))
            .foregroundStyle(SfPalette.ink)
            .frame(width: 44, height: 44)
            .background(SfPalette.raised, in: Circle())
            .overlay { Circle().strokeBorder(SfPalette.line2, lineWidth: 1) }
            .accessibilityHidden(true)
    }
}

/// The signature: the black plate the screen protection draws, small.
struct PlateMark: View {
    var size: CGFloat = 32
    @Environment(\.sf) private var sf
    var body: some View {
        RoundedRectangle(cornerRadius: 3)
            .fill(SfPalette.plate)
            .overlay { RoundedRectangle(cornerRadius: 3).strokeBorder(SfPalette.ink.opacity(0.22), lineWidth: 1) }
            .frame(width: size * 0.56, height: size * 0.40)
            .frame(width: size, height: size)
            .background(sf.raised, in: RoundedRectangle(cornerRadius: Sf.iconTileRadius, style: .continuous))
            .accessibilityHidden(true)
    }
}

struct StatusDot: View {
    let color: Color
    var body: some View { Circle().fill(color).frame(width: 8, height: 8).accessibilityHidden(true) }
}

func severityColor(_ s: Severity, _ sf: SfColors) -> Color {
    switch s { case .high: sf.serious; case .medium: sf.attention; case .low: sf.ok }
}

struct EmptyState: View {
    let glyph: Glyph
    let title: String
    let text: String
    @Environment(\.sf) private var sf
    var body: some View {
        VStack(spacing: 8) {
            glyph.view(size: 24).foregroundStyle(sf.muted)
            Text(title).font(SfFont.titleMedium).foregroundStyle(sf.ink)
            Text(text).font(SfFont.bodyMedium).foregroundStyle(sf.secondary)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 24)
        .padding(.vertical, 32)
    }
}

/// 2.7.0: a small coral "ÚJ" pill.
struct NewPill: View {
    var text = "ÚJ"
    var body: some View {
        Text(text).font(SfFont.labelSmall).foregroundStyle(SfPalette.onPrimary)
            .padding(.horizontal, 8).padding(.vertical, 2)
            .background(SfPalette.primary, in: Capsule())
    }
}

/// Seven bars, oldest first, today last in coral; a day over its limit red, the limit a tick.
struct WeekBars: View {
    let week: [Int]
    let limits: [Int]
    let dayLabels: [String]
    @Environment(\.sf) private var sf

    var body: some View {
        let top = CGFloat(max(week.max() ?? 0, limits.max() ?? 0, 60))
        VStack(spacing: 6) {
            Canvas { ctx, size in
                let n = week.count
                guard n > 0 else { return }
                let slot = size.width / CGFloat(n)
                let barW = slot * 0.46
                for i in 0..<n {
                    let limit = i < limits.count ? limits[i] : 0
                    let h = min(max(CGFloat(week[i]) / top, 0), 1) * size.height
                    let color: Color = limit > 0 && week[i] > limit ? SfPalette.negative : i == n - 1 ? SfPalette.primary : SfPalette.ink2.opacity(0.45)
                    let x = slot * CGFloat(i) + (slot - barW) / 2
                    ctx.fill(Path(roundedRect: CGRect(x: x, y: 0, width: barW, height: size.height), cornerRadius: barW / 2), with: .color(.white.opacity(0.06)))
                    if h > 0 {
                        ctx.fill(Path(roundedRect: CGRect(x: x, y: size.height - h, width: barW, height: h), cornerRadius: min(barW / 2, h / 2)), with: .color(color))
                    }
                    if limit > 0 {
                        let y = size.height - min(max(CGFloat(limit) / top, 0), 1) * size.height
                        var line = Path()
                        line.move(to: CGPoint(x: x - 1.5, y: y))
                        line.addLine(to: CGPoint(x: x + barW + 1.5, y: y))
                        ctx.stroke(line, with: .color(.white.opacity(0.35)), lineWidth: 1)
                    }
                }
            }
            .frame(height: 96)
            HStack(spacing: 0) {
                ForEach(Array(dayLabels.enumerated()), id: \.offset) { pair in
                    Text(pair.element).font(SfFont.labelSmall)
                        .foregroundStyle(pair.offset == dayLabels.count - 1 ? sf.ink : sf.muted)
                        .lineLimit(1).frame(maxWidth: .infinity)
                }
            }
        }
    }
}

/// Burner pill tab bar: a floating pill, the selected tab a white pill with icon and mono label.
struct TabBar: View {
    struct Item { let label: String; let glyph: Glyph; var badge = false }
    let items: [Item]
    @Binding var selected: Int

    var body: some View {
        HStack(spacing: 2) {
            ForEach(Array(items.enumerated()), id: \.offset) { pair in
                let i = pair.offset, item = pair.element, isSel = i == selected
                Button {
                    if !isSel { Haptics.tap() }
                    selected = i
                } label: {
                    HStack(spacing: 8) {
                        item.glyph.view(size: 20)
                            .foregroundStyle(isSel ? SfPalette.onButton : Color.white.opacity(0.78))
                            .overlay(alignment: .topTrailing) {
                                if item.badge {
                                    Circle().fill(SfPalette.primary).frame(width: 8, height: 8)
                                        .overlay { Circle().stroke(SfPalette.deep, lineWidth: 1) }
                                        .offset(x: 2, y: -2)
                                }
                            }
                        if isSel {
                            Text(item.label).font(SfFont.label).foregroundStyle(SfPalette.onButton).lineLimit(1).fixedSize()
                        }
                    }
                    .padding(.horizontal, isSel ? 18 : 14)
                    .padding(.vertical, 12)
                    .frame(minHeight: 48)
                    .background { if isSel { Capsule().fill(SfPalette.button) } }
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(item.label)
                .accessibilityAddTraits(isSel ? [.isSelected, .isButton] : .isButton)
            }
        }
        .padding(6)
        .background(SfPalette.deep.opacity(0.92), in: RoundedRectangle(cornerRadius: 32, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 32, style: .continuous).strokeBorder(.white.opacity(0.28), lineWidth: 1) }
        .animation(.snappy(duration: 0.22), value: selected)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}

/// Bottom sheet (Android GlassSheet): #11141C, top radius 36, left grabber, 45 % scrim.
struct SfSheet<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Capsule().fill(SfPalette.ink.opacity(0.16)).frame(width: 32, height: 4).padding(.top, 14)
                VStack(alignment: .leading, spacing: 0) { content }
                    .padding(.top, 20)
                    .padding(.bottom, 36)
            }
            .padding(.horizontal, 24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationBackground(SfPalette.sheet)
        .presentationCornerRadius(36)
        .presentationDragIndicator(.hidden)
        .preferredColorScheme(.dark)
    }
}

/// − [ 25 perc ] + in 5-minute steps.
struct MinuteStepper: View {
    @Binding var minutes: Int
    var prefix = ""
    var unit = "perc"

    var body: some View {
        HStack {
            step(.sf(.minus26), "Kevesebb", enabled: minutes > TimeRequest.minMinutes) {
                minutes = max(minutes - TimeRequest.stepMinutes, TimeRequest.minMinutes)
            }
            Spacer()
            VStack(spacing: 0) {
                Text("\(prefix)\(minutes)").font(SfFont.serif(64)).foregroundStyle(SfPalette.ink).contentTransition(.numericText())
                Text(unit).font(SfFont.sans(16, .medium)).foregroundStyle(SfPalette.ink2)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(minutes) perc")
            Spacer()
            step(.sf(.plus26), "Több", enabled: minutes < TimeRequest.maxMinutes) {
                minutes = min(minutes + TimeRequest.stepMinutes, TimeRequest.maxMinutes)
            }
        }
        .animation(.snappy, value: minutes)
    }

    private func step(_ glyph: Glyph, _ label: String, enabled: Bool, _ action: @escaping () -> Void) -> some View {
        Button { Haptics.tap(); action() } label: {
            glyph.view(size: 26).foregroundStyle(SfPalette.ink)
                .frame(width: 64, height: 64)
                .background(SfPalette.raised, in: Circle())
                .overlay { Circle().strokeBorder(SfPalette.hairline, lineWidth: 1) }
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityLabel(label)
    }
}

/// Chips that wrap onto the next line (Compose FlowRow).
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, rowH: CGFloat = 0, maxX: CGFloat = 0
        for s in subviews {
            let sz = s.sizeThatFits(.unspecified)
            if x > 0, x + sz.width > width { x = 0; y += rowH + spacing; rowH = 0 }
            x += sz.width + spacing
            rowH = max(rowH, sz.height)
            maxX = max(maxX, x - spacing)
        }
        return CGSize(width: proposal.width ?? maxX, height: y + rowH)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, rowH: CGFloat = 0
        for s in subviews {
            let sz = s.sizeThatFits(.unspecified)
            if x > bounds.minX, x + sz.width > bounds.maxX { x = bounds.minX; y += rowH + spacing; rowH = 0 }
            s.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(sz))
            x += sz.width + spacing
            rowH = max(rowH, sz.height)
        }
    }
}

/// What the screen protection does, drawn: a small phone with a feed, one photo covered by the plate.
struct ProtectionPreview: View {
    var width: CGFloat = 132

    var body: some View {
        VStack(spacing: 12) {
            Capsule().fill(SfPalette.raised).frame(width: 40, height: 4)
            post { dusk }
            post {
                ZStack {
                    SfPalette.plate
                    HStack(spacing: 4) {
                        Image(systemName: "shield").font(.system(size: 10))
                        Text("Takarva").font(SfFont.mono(10, .medium))
                    }
                    .foregroundStyle(Color(hex: 0xCBD5E1))
                }
            }
            post(short: true) { field }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 14)
        .frame(width: width)
        .background(SfPalette.deep, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(SfPalette.ink.opacity(0.14), lineWidth: 1) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Egy hírfolyam a gyerek telefonján: két kép látszik, a harmadikat fekete négyzet takarja")
    }

    private func post<V: View>(short: Bool = false, @ViewBuilder image: () -> V) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Circle().fill(SfPalette.raised).frame(width: 14, height: 14)
                Capsule().fill(SfPalette.raised).frame(width: 56, height: 6)
            }
            image().frame(maxWidth: .infinity).frame(height: short ? 44 : 72)
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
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
            var b = Path()
            b.move(to: CGPoint(x: 0, y: h * 0.82))
            b.addQuadCurve(to: CGPoint(x: w, y: h * 0.80), control: CGPoint(x: w * 0.6, y: h * 0.62))
            b.addLine(to: CGPoint(x: w, y: h)); b.addLine(to: CGPoint(x: 0, y: h)); b.closeSubpath()
            ctx.fill(b, with: .color(Color(hex: 0x465E45)))
        }
    }
}
