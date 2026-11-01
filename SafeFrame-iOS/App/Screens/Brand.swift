import SwiftUI

// App only (uses UIApplication). The SafeFrame marks drawn natively from the icon artwork (docs/design/icons/*.svg, 1024 space):
// the shield, the child's smile and the parent's heart. Used by onboarding and settings.

/// The white shield of both app icons.
struct ShieldShape: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 1024
        let ox = rect.midX - 512 * s, oy = rect.midY - 529 * s
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: ox + x * s, y: oy + y * s) }
        var path = Path()
        path.move(to: p(512, 196))
        path.addCurve(to: p(796, 272), control1: p(624, 250), control2: p(716, 268))
        path.addLine(to: p(796, 516))
        path.addCurve(to: p(512, 862), control1: p(796, 690), control2: p(676, 800))
        path.addCurve(to: p(228, 516), control1: p(348, 800), control2: p(228, 690))
        path.addLine(to: p(228, 272))
        path.addCurve(to: p(512, 196), control1: p(308, 268), control2: p(400, 250))
        path.closeSubpath()
        return path
    }
}

private struct HeartShape: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 1024
        let ox = rect.midX - 512 * s, oy = rect.midY - 529 * s
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: ox + x * s, y: oy + y * s) }
        var path = Path()
        path.move(to: p(512, 700))
        path.addCurve(to: p(372, 520), control1: p(430, 640), control2: p(372, 590))
        path.addCurve(to: p(450, 440), control1: p(372, 474), control2: p(406, 440))
        path.addCurve(to: p(512, 476), control1: p(478, 440), control2: p(500, 454))
        path.addCurve(to: p(574, 440), control1: p(524, 454), control2: p(546, 440))
        path.addCurve(to: p(652, 520), control1: p(618, 440), control2: p(652, 474))
        path.addCurve(to: p(512, 700), control1: p(652, 590), control2: p(594, 640))
        path.closeSubpath()
        return path
    }
}

private struct SmileShape: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 1024
        let ox = rect.midX - 512 * s, oy = rect.midY - 529 * s
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: ox + x * s, y: oy + y * s) }
        var path = Path()
        path.addEllipse(in: CGRect(origin: p(380, 440), size: CGSize(width: 80 * s, height: 80 * s)))
        path.addEllipse(in: CGRect(origin: p(564, 440), size: CGSize(width: 80 * s, height: 80 * s)))
        var mouth = Path()
        mouth.move(to: p(396, 600))
        mouth.addQuadCurve(to: p(628, 600), control: p(512, 712))
        path.addPath(mouth.strokedPath(StrokeStyle(lineWidth: 46 * s, lineCap: .round)))
        return path
    }
}

/// The app's own icon: SafeFrame (mint → blue, smile) or SafeFrame Szülő (blue → violet, heart).
struct AppIconBadge: View {
    let parent: Bool
    var size: CGFloat = 64

    var body: some View {
        let colors = parent ? [SF.auroraBlue, SF.violet] : [SF.mint, SF.auroraBlue]
        ZStack {
            LinearGradient(colors: colors, startPoint: .topLeading, endPoint: .bottomTrailing)
            RadialGradient(colors: [.white.opacity(0.32), .clear], center: UnitPoint(x: 0.28, y: 0.18), startRadius: 0, endRadius: size * 0.8)
            ShieldShape().fill(.white)
            if parent {
                HeartShape().fill(LinearGradient(colors: [SF.auroraBlue, SF.violet], startPoint: .topLeading, endPoint: .bottomTrailing))
            } else {
                SmileShape().fill(LinearGradient(colors: [Color(hex: 0x1FC7A6), Color(hex: 0x3D6BF0)], startPoint: .topLeading, endPoint: .bottomTrailing))
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size * 0.225, style: .continuous))
        .accessibilityHidden(true)
    }
}

/// Welcome hero: the shield in a glass disc with a slowly turning aurora ring.
struct HeroEmblem: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var turning = false
    @State private var shown = false

    var body: some View {
        ZStack {
            Circle().fill(RadialGradient(colors: [SF.auroraBlue.opacity(0.55), .clear], center: .center, startRadius: 0, endRadius: 98))
            Circle()
                .strokeBorder(AngularGradient(colors: [SF.mint, SF.auroraBlue, SF.violet, SF.mint], center: .center), lineWidth: 5)
                .frame(width: 164, height: 164)
                .rotationEffect(.degrees(turning ? 360 : 0))
            Circle().fill(.white.opacity(0.14))
                .overlay { Circle().strokeBorder(SF.hairline, lineWidth: 1) }
                .frame(width: 140, height: 140)
            ShieldShape().fill(.white).frame(width: 112, height: 112)
        }
        .frame(width: 196, height: 196)
        .scaleEffect(shown || reduceMotion ? 1 : 0.85)
        .onAppear {
            withAnimation(.spring(response: 0.6, dampingFraction: 0.55)) { shown = true }
            guard !reduceMotion else { return }
            withAnimation(.linear(duration: 14).repeatForever(autoreverses: false)) { turning = true }
        }
        .accessibilityHidden(true)
    }
}

/// iPhone has no app-side uninstall lock without the paid Family Controls entitlement, but Screen
/// Time can forbid deleting apps behind its own passcode. Step-by-step guide for the parent.
struct DeleteLockGuide: View {
    @Environment(\.dismiss) private var dismiss
    @AppStorage("delete_lock_confirmed", store: AppGroup.defaults) private var confirmed = false

    private let steps = [
        L("Nyisd meg: Beállítások → Képernyőidő."),
        L("Ha még nincs, kapcsold be, és válaszd: „Ez a gyermekem iPhone-ja”."),
        L("„Képernyőidő-kód használata”: adj meg egy kódot, amit a gyerek nem ismer."),
        L("Tartalom és adatvédelem korlátozásai → kapcsold be."),
        L("iTunes és App Store vásárlások → Appok törlése → Tiltás.")
    ]

    var body: some View {
        ZStack {
            AuroraBackground(kind: .child)
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text(L("Törlés elleni védelem")).font(SFFont.largeTitle(30)).foregroundStyle(.white).padding(.top, 32)
                    Text(L("iPhone-on a Képernyőidővel tilthatod le az appok törlését. Így a SafeFrame sem törölhető a Képernyőidő-kód nélkül."))
                        .font(.system(size: 17)).foregroundStyle(SF.text75)
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(Array(steps.enumerated()), id: \.offset) { i, step in
                            HStack(alignment: .top, spacing: 12) {
                                Text("\(i + 1)").font(.system(size: 15, weight: .bold)).foregroundStyle(.white)
                                    .frame(width: 28, height: 28).background(SF.primary, in: Circle())
                                Text(step).font(.system(size: 16)).foregroundStyle(SF.text90).fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                    .padding(18)
                    .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: 0.11)
                    CapsuleButton(title: L("Beállítások megnyitása")) {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                    Toggle(L("Beállítottam"), isOn: $confirmed)
                        .font(SFFont.headline).foregroundStyle(.white).tint(SF.mint)
                        .padding(.horizontal, 18).frame(minHeight: 56)
                        .sfCard(Capsule(), fill: 0.1, shadow: false)
                        .sensoryFeedback(.success, trigger: confirmed) { _, new in new }
                    PrimaryButton(title: L("Kész")) { dismiss() }
                }
                .padding(.horizontal, 20).padding(.bottom, 24)
            }
        }
    }
}
