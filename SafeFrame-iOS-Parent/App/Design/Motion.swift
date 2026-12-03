import SwiftUI
import UIKit

// Motion (1.3.0). The rule, as on Android 2.16 (docs/DESIGN_SYSTEM.md, `ui/components/Motion.kt`):
// - Only one-shot motion: an entrance, a reply to a tap, a state change. Nothing loops forever.
// - Reduce Motion or Low Power Mode: every effect becomes a short cross-fade or nothing.
// - Content is fully visible and readable without any motion (the start state of an entrance is
//   only a small offset and fade, and it is skipped entirely when motion is reduced).

enum SfEase {
    /// Site --ease-out-expo (0.16, 1, 0.3, 1).
    static func outExpo(_ d: Double) -> Animation { .timingCurve(0.16, 1, 0.3, 1, duration: d) }
    /// Site --ease-soft (0.2, 0.7, 0.2, 1).
    static func soft(_ d: Double) -> Animation { .timingCurve(0.2, 0.7, 0.2, 1, duration: d) }
    /// The springy knob / tab indicator.
    static let spring = Animation.spring(response: 0.42, dampingFraction: 0.78)
}

/// Whether decorative motion may run: off with Reduce Motion and in Low Power Mode.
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
    /// Staggered entrance (site `.reveal`): rises 14 pt and fades in once, [index] × 60 ms later.
    func sfEntrance(_ index: Int = 0) -> some View { modifier(Entrance(index: index)) }

    /// A one-shot animation that respects Reduce Motion and Low Power Mode (falls back to a 0.15 s fade).
    func sfAnimation<V: Equatable>(_ animation: Animation, value: V) -> some View { modifier(GatedAnimation(animation: animation, value: value)) }
}

private struct Entrance: ViewModifier {
    let index: Int
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown = false

    func body(content: Content) -> some View {
        let still = reduce || MotionPolicy.shared.lowPower
        content
            .opacity(still || shown ? 1 : 0)
            .offset(y: still || shown ? 0 : 14)
            .onAppear {
                guard !still, !shown else { return }
                withAnimation(SfEase.outExpo(0.7).delay(Double(min(index, 8)) * 0.06)) { shown = true }
            }
    }
}

private struct GatedAnimation<V: Equatable>: ViewModifier {
    let animation: Animation
    let value: V
    @Environment(\.accessibilityReduceMotion) private var reduce
    func body(content: Content) -> some View {
        content.animation(reduce || MotionPolicy.shared.lowPower ? .easeOut(duration: 0.15) : animation, value: value)
    }
}

/// A number that counts up to its value once when it appears (the minutes on "Ma").
struct CountUpText: View {
    let value: Int
    var format: (Int) -> String = { "\($0)" }
    var font: Font
    var color: Color
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown: Double = 0

    var body: some View {
        Text(format(Int(shown.rounded())))
            .font(font)
            .foregroundStyle(color)
            .monospacedDigit()
            .contentTransition(.numericText(value: shown))
            .onAppear { animate(to: value) }
            .onChange(of: value) { _, v in animate(to: v) }
            .accessibilityLabel(format(value))
    }

    private func animate(to v: Int) {
        if reduce || MotionPolicy.shared.lowPower { shown = Double(v); return }
        withAnimation(SfEase.outExpo(1.1)) { shown = Double(v) }
    }
}

/// The success moment: a ring closes, a check draws, a few sand grains burst. Plays once.
struct SuccessMark: View {
    var size: CGFloat = 64
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var t: CGFloat = 0

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        ZStack {
            Circle().trim(from: 0, to: still ? 1 : t).stroke(SfPalette.sageLight, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .rotationEffect(.degrees(-90))
            CheckShape().trim(from: 0, to: still ? 1 : max(0, t * 1.4 - 0.4))
                .stroke(SfPalette.sageLight, style: StrokeStyle(lineWidth: 3.5, lineCap: .round, lineJoin: .round))
                .padding(size * 0.28)
            if !still {
                ForEach(0..<8, id: \.self) { i in
                    let a = Double(i) / 8 * 2 * .pi
                    Circle().fill(SfPalette.sandLight).frame(width: 4, height: 4)
                        .offset(x: cos(a) * size * 0.75 * t, y: sin(a) * size * 0.75 * t)
                        .opacity(Double(1 - t))
                }
            }
        }
        .frame(width: size, height: size)
        .onAppear {
            guard !still else { return }
            withAnimation(SfEase.outExpo(0.9)) { t = 1 }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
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
