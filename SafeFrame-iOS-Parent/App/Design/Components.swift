import SafeFrameParentKit
import SwiftUI

// The Android components (ui/components/Components.kt) in SwiftUI, same sizes and colours.

/// Scrollable page (Android `Page`): back pill on sub-pages, upper-case eyebrow on a terracotta
/// rule, a tight Inter headline, the lede, then the content. The header drifts up a little slower
/// than the content while scrolling (parallax, off with Reduce Motion / Low Power Mode).
struct Page<Content: View, Trailing: View>: View {
    let title: String
    var subtitle: String?
    var eyebrow: String?
    var titleSize: CGFloat = 40
    var backLabel: String?
    var onBack: (() -> Void)?
    @ViewBuilder var trailing: Trailing
    @ViewBuilder var content: Content
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    if let onBack {
                        Button { Haptics.tap(); onBack() } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "chevron.left").font(.system(size: 14, weight: .semibold))
                                Text(backLabel ?? "").font(SfFont.inter(14, .medium))
                            }
                            .foregroundStyle(SfPalette.ink)
                            .padding(.horizontal, 14)
                            .frame(minHeight: 38)
                            .sfGlass(in: Capsule(), interactive: true)
                            .frame(minHeight: Sf.minTouch)
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                        .padding(.top, 2)
                        .accessibilityLabel("Vissza: \(backLabel ?? "")")
                        Spacer().frame(height: 10)
                    } else {
                        Spacer().frame(height: 22)
                    }
                    if let eyebrow { Eyebrow(text: eyebrow).padding(.bottom, 10) }
                    HStack(alignment: .center) {
                        Text(title)
                            .font(SfFont.display(titleSize))
                            .tracking(-titleSize * 0.045)
                            .foregroundStyle(SfPalette.ink)
                            .lineLimit(2)
                            .minimumScaleFactor(0.7)
                            .accessibilityAddTraits(.isHeader)
                        Spacer(minLength: 8)
                        trailing
                    }
                    if let subtitle {
                        Text(subtitle)
                            .font(SfFont.inter(15))
                            .lineSpacing(4)
                            .foregroundStyle(SfPalette.ink2)
                            .padding(.top, 10)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .sfEntrance(0)
                .visualEffect { c, proxy in
                    let up: CGFloat = max(-proxy.frame(in: .scrollView).minY, 0)
                    let fade: Double = Double(min(up / 220, 0.6))
                    return c.offset(y: still ? 0 : up * 0.35).opacity(still ? 1 : 1 - fade)
                }
                Spacer().frame(height: 22)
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
    init(title: String, subtitle: String? = nil, eyebrow: String? = nil, titleSize: CGFloat = 40,
         backLabel: String? = nil, onBack: (() -> Void)? = nil, @ViewBuilder content: () -> Content) {
        self.init(title: title, subtitle: subtitle, eyebrow: eyebrow, titleSize: titleSize, backLabel: backLabel, onBack: onBack,
                  trailing: { EmptyView() }, content: content)
    }
}

/// Site `.eyebrow`: a short terracotta rule and an upper-case tracked label.
struct Eyebrow: View {
    let text: String
    var color: Color = SfPalette.ink2
    var body: some View {
        HStack(spacing: 10) {
            Capsule().fill(SfPalette.terra).frame(width: 18, height: 2)
            Text(text).font(SfFont.label).textCase(.uppercase).tracking(1.8).foregroundStyle(color).lineLimit(1)
        }
    }
}

/// Section label: terracotta rule + tracked upper-case text; [large] makes the label ink.
struct SectionHeader<Trailing: View>: View {
    let text: String
    var large = false
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 10) {
            Capsule().fill(SfPalette.terra).frame(width: large ? 18 : 12, height: 2)
            Text(text).font(SfFont.label).textCase(.uppercase).tracking(1.8)
                .foregroundStyle(large ? SfPalette.ink : SfPalette.ink2)
                .frame(maxWidth: .infinity, alignment: .leading)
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

/// A card: forest (top-lit green) or sand paper for the light moments.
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
            .sfEntrance(1)
    }
}

private struct CardFill: ViewModifier {
    let paper: Bool
    let raised: Bool
    func body(content: Content) -> some View {
        if paper { content.sfPaper() } else if raised { content.sfSurface(raised: true) } else { content.sfFrame(radius: Sf.cardRadius) }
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
                .padding(.vertical, 4)
                .frame(maxWidth: .infinity)
                .modifier(CardFill(paper: paper, raised: false))
                .environment(\.sf, paper ? .paper : .night)
            if let footer {
                Text(footer)
                    .font(SfFont.bodySmall)
                    .lineSpacing(3)
                    .foregroundStyle(SfPalette.muted)
                    .padding(.horizontal, 8)
                    .padding(.top, 10)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer().frame(height: Sf.groupGap)
        }
        .sfEntrance(1)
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
                Image(systemName: "chevron.right").font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(sf.muted).padding(.leading, 10)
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

/// A row lights up a little while pressed.
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(configuration.isPressed ? SfPalette.sand.opacity(0.08) : .clear)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

/// Buttons sink a little under the finger and spring back (one-shot reply to a tap).
struct SinkStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduce
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduce ? 0.965 : 1)
            .opacity(configuration.isPressed ? 0.92 : 1)
            .animation(reduce ? nil : SfEase.spring, value: configuration.isPressed)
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

/// The switch: sage track and an off-white knob that springs across; off = hairline track.
struct SfSwitch: View {
    let isOn: Bool
    @Environment(\.sf) private var sf
    var body: some View {
        ZStack(alignment: isOn ? .trailing : .leading) {
            Capsule()
                .fill(isOn ? (sf.isDark ? SfPalette.sage : sf.ok) : sf.raised)
                .overlay { if !isOn { Capsule().strokeBorder(sf.isDark ? SfPalette.line2 : sf.separator, lineWidth: 1.5) } }
                .frame(width: 52, height: 32)
            Circle()
                .fill(isOn ? SfPalette.ink : (sf.isDark ? SfPalette.ink2 : sf.muted))
                .frame(width: isOn ? 24 : 18, height: isOn ? 24 : 18)
                .shadow(color: .black.opacity(isOn ? 0.25 : 0), radius: 3, y: 1)
                .padding(isOn ? 4 : 7)
        }
        .sfAnimation(SfEase.spring, value: isOn)
        .accessibilityHidden(true)
    }
}

/// The one primary action of a screen: a terracotta pill (site `.btn--terra`) with a warm shadow.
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
            .foregroundStyle(SfPalette.onTerra)
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(LinearGradient(colors: [SfPalette.terra, SfPalette.terraButton], startPoint: .top, endPoint: .bottom), in: Capsule())
            .overlay { Capsule().strokeBorder(Color.white.opacity(0.14), lineWidth: 1) }
            .shadow(color: SfPalette.terra.opacity(enabled ? 0.35 : 0), radius: 14, y: 6)
            .contentShape(Capsule())
        }
        .buttonStyle(SinkStyle())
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
        let fg: Color = filled ? (onPaper ? SfPalette.cream : SfPalette.onButton) : sf.ink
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
                    Capsule().fill(sf.raised).overlay { Capsule().strokeBorder(onPaper ? Color(argb: 0x332E3A2F) : SfPalette.line2, lineWidth: 1) }
                }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(SinkStyle())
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

/// Choice chip: hairline ring; selected = sand pill with forest text and a check.
struct GlassChip: View {
    let title: String
    let selected: Bool
    var glyph: Glyph?
    let action: () -> Void

    var body: some View {
        Button { Haptics.tap(); action() } label: {
            HStack(spacing: 6) {
                if selected { Image(systemName: "checkmark").font(.system(size: 12, weight: .bold)).transition(.scale.combined(with: .opacity)) }
                else if let glyph { glyph.view(size: 16) }
                Text(title).font(SfFont.inter(14, .medium)).lineLimit(1)
            }
            .foregroundStyle(selected ? SfPalette.onButton : SfPalette.ink)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .frame(minHeight: 36)
            .background {
                if selected { Capsule().fill(SfPalette.sand2) }
                else { Capsule().fill(SfPalette.raised).overlay { Capsule().strokeBorder(SfPalette.line2, lineWidth: 1) } }
            }
            .contentShape(Capsule())
            .sfAnimation(SfEase.spring, value: selected)
        }
        .buttonStyle(SinkStyle())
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

/// The day ring (site `.kid__ring`): twelve faint hour ticks, a soft track and the used time as a
/// terracotta arc with a round end and a small lamp at its head. On first show the arc sweeps from
/// zero (1.2 s, once); later changes glide. Amber in the last tenth, red at the limit.
struct TimeRing<Content: View>: View {
    let progress: Double
    let size: CGFloat
    @ViewBuilder var content: Content
    @Environment(\.sf) private var sf
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown: Double = 0

    var body: some View {
        let target = min(max(progress, 0), 1)
        let arc: Color = progress >= 1 ? sf.serious : target >= 0.9 ? sf.attention : SfPalette.terra
        let track = sf.isDark ? Color.white.opacity(0.10) : SfPalette.paperInk.opacity(0.10)
        ZStack {
            ForEach(0..<12, id: \.self) { i in
                Capsule().fill((sf.isDark ? Color.white : SfPalette.paperInk).opacity(i % 3 == 0 ? 0.32 : 0.16)).frame(width: 2, height: size * 0.035)
                    .offset(y: -size / 2 + size * 0.02).rotationEffect(.degrees(Double(i) * 30))
            }
            Circle().stroke(track, lineWidth: size * 0.06).padding(size * 0.075)
            Circle().trim(from: 0, to: shown)
                .stroke(arc, style: StrokeStyle(lineWidth: size * 0.06, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .padding(size * 0.075)
            if shown > 0.01 {
                Circle().fill(SfPalette.sandLight).frame(width: size * 0.045, height: size * 0.045)
                    .shadow(color: SfPalette.sandLight.opacity(0.9), radius: 6)
                    .offset(y: -(size / 2 - size * 0.075))
                    .rotationEffect(.degrees(360 * shown))
            }
            content
        }
        .frame(width: size, height: size)
        .onAppear { sweep(to: target, first: true) }
        .onChange(of: target) { _, t in sweep(to: t, first: false) }
    }

    private func sweep(to t: Double, first: Bool) {
        if reduce || MotionPolicy.shared.lowPower { shown = t; return }
        withAnimation(first ? SfEase.outExpo(1.2).delay(0.15) : SfEase.soft(0.6)) { shown = t }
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
            VStack(spacing: 10) {
                Image(systemName: glyph.name).font(.system(size: 18, weight: .medium))
                    .symbolEffect(.bounce, value: active)
                    .foregroundStyle(active ? SfPalette.onTerra : SfPalette.ink)
                    .frame(width: 46, height: 46)
                    .background(active ? AnyShapeStyle(SfPalette.terraButton) : AnyShapeStyle(SfPalette.raised), in: Circle())
                    .overlay { Circle().strokeBorder(SfPalette.hairline, lineWidth: 1) }
                Text(label).font(SfFont.inter(13, .medium)).foregroundStyle(SfPalette.ink)
                    .multilineTextAlignment(.center).lineLimit(2)
            }
            .padding(.vertical, 16)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity)
            .sfFrame(radius: Sf.tileRadius)
            .contentShape(.rect)
        }
        .buttonStyle(SinkStyle())
        .accessibilityValue(active ? "aktív" : "")
    }
}

/// A stat: an Anton figure over an upper-case label, on a raised well.
struct StatTile: View {
    let label: String
    let value: String
    @Environment(\.sf) private var sf
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).font(SfFont.numeral(30)).foregroundStyle(sf.ink)
            Text(label).font(SfFont.labelMedium).textCase(.uppercase).tracking(1.2).foregroundStyle(sf.secondary)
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
            .font(SfFont.numeral(22))
            .foregroundStyle(SfPalette.paperInk)
            .frame(width: 46, height: 46)
            .background(LinearGradient(colors: [SfPalette.sand2, SfPalette.sand], startPoint: .top, endPoint: .bottom), in: Circle())
            .overlay { Circle().strokeBorder(Color.white.opacity(0.4), lineWidth: 1) }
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

/// 2.7.0: a small terracotta "ÚJ" pill.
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
                    let color: Color = limit > 0 && week[i] > limit ? sf.serious : i == n - 1 ? SfPalette.terra : (sf.isDark ? SfPalette.sage : sf.ok.opacity(0.55))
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

/// Tab bar: a floating Liquid Glass pill (a dark material before iOS 26); the off-white indicator
/// springs between tabs (matched geometry), the selected tab shows its label, a selection haptic.
struct TabBar: View {
    struct Item { let label: String; let glyph: Glyph; var badge = false }
    let items: [Item]
    @Binding var selected: Int
    @Namespace private var ns
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        HStack(spacing: 2) {
            ForEach(Array(items.enumerated()), id: \.offset) { pair in
                let i = pair.offset, item = pair.element, isSel = i == selected
                Button {
                    guard !isSel else { return }
                    UISelectionFeedbackGenerator().selectionChanged()
                    if reduce || MotionPolicy.shared.lowPower { selected = i } else { withAnimation(SfEase.spring) { selected = i } }
                } label: {
                    HStack(spacing: 7) {
                        Image(systemName: item.glyph.name).font(.system(size: 17, weight: isSel ? .semibold : .regular))
                            .symbolEffect(.bounce, value: isSel)
                            .foregroundStyle(isSel ? SfPalette.onButton : SfPalette.ink.opacity(0.78))
                            .overlay(alignment: .topTrailing) {
                                if item.badge {
                                    Circle().fill(SfPalette.terra).frame(width: 8, height: 8)
                                        .overlay { Circle().stroke(SfPalette.deep, lineWidth: 1) }
                                        .offset(x: 3, y: -2)
                                }
                            }
                        if isSel {
                            Text(item.label).font(SfFont.inter(13, .semibold)).foregroundStyle(SfPalette.onButton).lineLimit(1).fixedSize()
                                .transition(.opacity.combined(with: .scale(scale: 0.9, anchor: .leading)))
                        }
                    }
                    .padding(.horizontal, isSel ? 16 : 13)
                    .padding(.vertical, 12)
                    .frame(minHeight: 48)
                    .background {
                        if isSel { Capsule().fill(SfPalette.button).matchedGeometryEffect(id: "tab", in: ns) }
                    }
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(item.label)
                .accessibilityAddTraits(isSel ? [.isSelected, .isButton] : .isButton)
            }
        }
        .padding(6)
        .sfGlass(in: Capsule(), tint: SfPalette.deep.opacity(0.55))
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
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
        .presentationBackground(LinearGradient(colors: [SfPalette.forest, SfPalette.page], startPoint: .top, endPoint: .bottom))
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
                Text("\(prefix)\(minutes)").font(SfFont.numeral(72)).foregroundStyle(SfPalette.ink).contentTransition(.numericText(value: Double(minutes)))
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
        .buttonStyle(SinkStyle())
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
                    .foregroundStyle(SfPalette.sand)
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
