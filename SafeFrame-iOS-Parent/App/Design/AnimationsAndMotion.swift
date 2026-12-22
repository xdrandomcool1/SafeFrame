import SwiftUI
import UIKit

// Motion (1.4.0). The rule is the Android app's (AGENTS.md 8, docs/DESIGN_SYSTEM.md): nothing loops.
// Every animation is an entrance, a reply to a touch, a state change or follows the scroll, and
// settles within a few seconds. Reduce Motion or Low Power Mode show the final state at once (a short
// fade at most); content never depends on motion to be visible or readable.

enum SfEase {
    /// Site --ease-out-expo (0.16, 1, 0.3, 1).
    static func outExpo(_ d: Double) -> Animation { .timingCurve(0.16, 1, 0.3, 1, duration: d) }
    /// Site --ease-soft (0.2, 0.7, 0.2, 1).
    static func soft(_ d: Double) -> Animation { .timingCurve(0.2, 0.7, 0.2, 1, duration: d) }
    /// Presses, toggles, chips.
    static let spring = Animation.spring(response: 0.42, dampingFraction: 0.78)
    /// Cards arriving or leaving (a time request, an SOS).
    static let arrive = Animation.spring(response: 0.55, dampingFraction: 0.82)
}

/// Whether decorative motion may run: off with Reduce Motion (checked per view) and in Low Power Mode.
@MainActor
@Observable
final class MotionPolicy {
    static let shared = MotionPolicy()
    private(set) var lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
    @ObservationIgnored private var observer: NSObjectProtocol?

    private init() {
        observer = NotificationCenter.default.addObserver(forName: .NSProcessInfoPowerStateDidChange, object: nil, queue: .main) { _ in
            Task { @MainActor in MotionPolicy.shared.lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled }
        }
    }
}

extension View {
    /// Rises 16 pt and fades in once, [index] × 70 ms after the first appearance (site `.a-rise`).
    /// Plays once per view lifetime: switching tabs back does not replay it.
    func sfReveal(_ index: Int = 0) -> some View { modifier(Reveal(index: index)) }

    /// Cards ease in as they scroll into view and settle; driven by the scroll position only.
    func sfScrollSettle() -> some View { modifier(ScrollSettle()) }

    /// A one-shot horizontal shake when [trigger] changes (wrong PIN).
    func sfShake(_ trigger: Int) -> some View { modifier(Shake(trigger: trigger)) }
}

private struct Reveal: ViewModifier {
    let index: Int
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown = false

    func body(content: Content) -> some View {
        let still = reduce || MotionPolicy.shared.lowPower
        // 2.0: the card also grows the last 2 %, so the page assembles itself instead of merely
        // fading in. One shot, ~0.9 s, nothing repeats. 4.2.2: no blur, it re-filtered whole cards
        // on every frame of the first second.
        content
            .opacity(still || shown ? 1 : 0)
            .offset(y: still || shown ? 0 : 22)
            .scaleEffect(still || shown ? 1 : 0.975, anchor: .top)
            .onAppear {
                guard !still, !shown else { return }
                withAnimation(SfEase.outExpo(0.9).delay(Double(min(index, 8)) * 0.075)) { shown = true }
            }
    }
}

private struct ScrollSettle: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduce

    func body(content: Content) -> some View {
        if reduce || MotionPolicy.shared.lowPower {
            content
        } else {
            content.scrollTransition(.interactive(timingCurve: .easeOut), axis: .vertical) { c, phase in
                c.scaleEffect(phase == .bottomTrailing ? 0.96 : 1, anchor: .top)
                    .opacity(phase == .bottomTrailing ? 0.55 : 1)
            }
        }
    }
}

private struct Shake: ViewModifier {
    let trigger: Int
    @Environment(\.accessibilityReduceMotion) private var reduce

    func body(content: Content) -> some View {
        if reduce {
            content
        } else {
            content.keyframeAnimator(initialValue: CGFloat(0), trigger: trigger) { c, x in
                c.offset(x: x)
            } keyframes: { _ in
                KeyframeTrack {
                    SpringKeyframe(-12, duration: 0.07)
                    SpringKeyframe(10, duration: 0.08)
                    SpringKeyframe(-6, duration: 0.08)
                    SpringKeyframe(3, duration: 0.08)
                    SpringKeyframe(0, duration: 0.12)
                }
            }
        }
    }
}

/// A number that counts up to its value once when it first appears, then glides on changes.
struct CountUpText: View {
    let value: Int
    var format: (Int) -> String = { "\($0)" }
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown: Double = 0
    @State private var played = false

    var body: some View {
        Text(format(Int(shown.rounded())))
            .monospacedDigit()
            .contentTransition(.numericText(value: shown))
            .onAppear {
                guard !played else { return }
                played = true
                animate(to: value, first: true)
            }
            .onChange(of: value) { _, v in animate(to: v, first: false) }
            .accessibilityLabel(format(value))
    }

    private func animate(to v: Int, first: Bool) {
        if reduce || MotionPolicy.shared.lowPower { shown = Double(v); return }
        withAnimation(first ? SfEase.outExpo(1.2).delay(0.15) : SfEase.soft(0.5)) { shown = Double(v) }
    }
}

/// The success moment: a ring closes, a check writes in, sand grains burst once.
struct SuccessMark: View {
    var size: CGFloat = 72
    var color: Color = SfPalette.sageLight
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var t: CGFloat = 0

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        ZStack {
            Circle().trim(from: 0, to: still ? 1 : t).stroke(color, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .rotationEffect(.degrees(-90))
            CheckShape().trim(from: 0, to: still ? 1 : max(0, t * 1.4 - 0.4))
                .stroke(color, style: StrokeStyle(lineWidth: 3.5, lineCap: .round, lineJoin: .round))
                .padding(size * 0.28)
            if !still {
                ForEach(0..<10, id: \.self) { i in
                    let a = Double(i) / 10 * 2 * .pi
                    Circle().fill(SfPalette.sandLight).frame(width: 4, height: 4)
                        .offset(x: cos(a) * size * 0.8 * t, y: sin(a) * size * 0.8 * t)
                        .opacity(Double(1 - t))
                }
            }
        }
        .frame(width: size, height: size)
        .onAppear {
            guard !still else { return }
            withAnimation(SfEase.outExpo(1.0)) { t = 1 }
        }
        .accessibilityHidden(true)
    }
}

struct CheckShape: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path()
        p.move(to: CGPoint(x: r.minX, y: r.midY + r.height * 0.05))
        p.addLine(to: CGPoint(x: r.minX + r.width * 0.38, y: r.maxY - r.height * 0.12))
        p.addLine(to: CGPoint(x: r.maxX, y: r.minY + r.height * 0.12))
        return p
    }
}
