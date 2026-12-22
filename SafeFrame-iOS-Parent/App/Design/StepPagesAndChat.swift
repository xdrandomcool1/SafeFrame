import SwiftUI

// Pieces shared by the step-by-step pages (onboarding, pairing, the dispatcher invite) and by the
// two conversations (SOS, dispatcher), so they read as one app.

// MARK: Step pages

/// One step: the content centred on the night while it fits, scrolling when it does not (large
/// text), its actions pinned in the bar.
struct StepPage<Content: View, Actions: View>: View {
    var spacing: CGFloat = 24
    @ViewBuilder var content: Content
    @ViewBuilder var actions: Actions

    var body: some View {
        ScrollView {
            VStack(spacing: spacing) { content }
                .padding(.horizontal, Sf.gutter + 4)
                .padding(.vertical, 16)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
        }
        .defaultScrollAnchor(.center, for: .alignment)
        .scrollIndicators(.hidden)
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .sfPageBackground()
        .scrollEdgeEffectStyle(.soft, for: .bottom)
        .sfActionBar { actions }
    }
}

/// What this step is, in one line, and at most one sentence under it.
struct StepHeadline: View {
    let title: String
    var text: String?
    init(_ title: String, _ text: String? = nil) { self.title = title; self.text = text }

    var body: some View {
        VStack(spacing: 10) {
            Text(title).sfDisplay(38, relativeTo: .largeTitle, tracking: -0.055).foregroundStyle(SfPalette.ink)
                .accessibilityAddTraits(.isHeader)
            if let text { Text(text).font(.body).foregroundStyle(SfPalette.ink2) }
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 8)
    }
}

/// Where the parent is in a short flow: the site's progress bars, filled up to the current step.
struct StepDots: View {
    let current: Int
    let count: Int
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        HStack(spacing: 6) {
            ForEach(0..<count, id: \.self) { i in
                Capsule()
                    .fill(i <= current ? SfPalette.amber : SfPalette.ink.opacity(0.22))
                    .frame(width: 34, height: 5)
            }
        }
        .animation(reduce || MotionPolicy.shared.lowPower ? nil : SfEase.spring, value: current)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(count) lépésből a \(current + 1).")
    }
}

/// A single line that waits for something.
struct WaitingLine: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        HStack(spacing: 10) {
            ProgressView().tint(SfPalette.sand)
            Text(text).font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.ink2)
        }
        .frame(maxWidth: .infinity, minHeight: 44)
        .accessibilityElement(children: .combine)
    }
}

/// The scanner's frame: a rounded window with four sand corners, for both QR scanners.
struct ScannerWindow<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 34, style: .continuous)
        content
            .frame(maxWidth: 330)
            .frame(height: 330)
            .background(SfPalette.row)
            .clipShape(shape)
            .overlay { shape.strokeBorder(SfPalette.ink.opacity(0.10), lineWidth: 1) }
            .overlay {
                ScannerCorners(radius: 44, arm: 34)
                    .stroke(SfPalette.amber, style: StrokeStyle(lineWidth: 4, lineCap: .round))
                    .padding(-10)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            .padding(10)
            .frame(maxWidth: .infinity)
    }
}

private struct ScannerCorners: Shape {
    let radius: CGFloat
    let arm: CGFloat

    func path(in r: CGRect) -> Path {
        var p = Path()
        func corner(_ a: CGPoint, _ c: CGPoint, _ b: CGPoint) {
            p.move(to: a)
            p.addArc(tangent1End: c, tangent2End: b, radius: radius)
            p.addLine(to: b)
        }
        let l = radius + arm
        corner(CGPoint(x: r.minX, y: r.minY + l), CGPoint(x: r.minX, y: r.minY), CGPoint(x: r.minX + l, y: r.minY))
        corner(CGPoint(x: r.maxX - l, y: r.minY), CGPoint(x: r.maxX, y: r.minY), CGPoint(x: r.maxX, y: r.minY + l))
        corner(CGPoint(x: r.maxX, y: r.maxY - l), CGPoint(x: r.maxX, y: r.maxY), CGPoint(x: r.maxX - l, y: r.maxY))
        corner(CGPoint(x: r.minX + l, y: r.maxY), CGPoint(x: r.minX, y: r.maxY), CGPoint(x: r.minX, y: r.maxY - l))
        return p
    }
}

extension View {
    /// The actions pinned to the foot of a page, with the night fading in behind them so nothing
    /// runs through the glass buttons.
    func sfActionBar<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        safeAreaBar(edge: .bottom, spacing: 0) {
            VStack(spacing: 10) { content() }
                .environment(\.sfButtonSurface, .bar)
                .padding(.horizontal, Sf.gutter + 4)
                .padding(.top, 20)
                .padding(.bottom, 8)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
                .background {
                    LinearGradient(stops: [.init(color: SfPalette.page.opacity(0), location: 0),
                                           .init(color: SfPalette.page.opacity(0.88), location: 0.35),
                                           .init(color: SfPalette.page, location: 1)],
                                   startPoint: .top, endPoint: .bottom)
                        .ignoresSafeArea(edges: .bottom)
                        .allowsHitTesting(false)
                }
        }
    }
}

// MARK: Conversations

/// One message. Mine on terracotta at the right, everyone else's at the left with their name.
struct ChatBubble: View {
    let text: String
    let sender: String
    let mine: Bool
    let time: String

    var body: some View {
        VStack(alignment: mine ? .trailing : .leading, spacing: 4) {
            Text(mine ? time : "\(sender) · \(time)")
                .font(.caption).foregroundStyle(SfPalette.muted)
                .padding(.horizontal, 6)
            Text(text)
                .font(.body)
                .foregroundStyle(mine ? SfPalette.onTerra : SfPalette.ink)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 15).padding(.vertical, 10)
                .background(mine ? AnyShapeStyle(LinearGradient(colors: [Color(hex: 0xB45C40), SfPalette.terraButton], startPoint: .top, endPoint: .bottom))
                                 : AnyShapeStyle(SfPalette.ink.opacity(0.11)),
                            in: UnevenRoundedRectangle(topLeadingRadius: 20, bottomLeadingRadius: mine ? 20 : 6,
                                                       bottomTrailingRadius: mine ? 6 : 20, topTrailingRadius: 20, style: .continuous))
        }
        .frame(maxWidth: .infinity, alignment: mine ? .trailing : .leading)
        .padding(mine ? .leading : .trailing, 44)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(mine ? "Te" : sender): \(text), \(time)")
    }
}

/// The message field of a conversation, pinned to the foot of its page: a glass field and a round
/// send button. Trims, never sends an empty text, stops at [limit] and counts the last 40.
struct ChatComposer: View {
    let placeholder: String
    let limit: Int
    let sendLabel: String
    let send: (String) -> Void
    @State private var draft = ""

    private var clean: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        GlassEffectContainer(spacing: 4) {
            HStack(alignment: .bottom, spacing: 8) {
                HStack(alignment: .lastTextBaseline, spacing: 8) {
                    TextField(placeholder, text: $draft, prompt: Text(placeholder).foregroundStyle(SfPalette.ink2), axis: .vertical)
                        .lineLimit(1...4)
                        .foregroundStyle(SfPalette.ink)
                        .onChange(of: draft) { _, v in if v.count > limit { draft = String(v.prefix(limit)) } }
                    if draft.count > limit - 40 {
                        Text("\(draft.count)/\(limit)").font(.caption2.monospacedDigit()).foregroundStyle(SfPalette.ink2)
                    }
                }
                .padding(.horizontal, 18).padding(.vertical, 12)
                .frame(minHeight: 48)
                .glassEffect(.regular.tint(SfPalette.deep.opacity(0.5)).interactive(), in: RoundedRectangle(cornerRadius: 24, style: .continuous))
                Button {
                    guard !clean.isEmpty else { return }
                    send(clean)
                    draft = ""
                } label: {
                    Image(systemName: "arrow.up").font(.body.weight(.bold)).frame(width: 34, height: 34)
                }
                .buttonStyle(.glassProminent)
                .buttonBorderShape(.circle)
                .tint(SfPalette.terraButton)
                .disabled(clean.isEmpty)
                .accessibilityLabel(sendLabel)
            }
        }
    }
}
