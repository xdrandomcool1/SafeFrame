import SwiftUI

private let midnight = Color(red: 7 / 255, green: 9 / 255, blue: 20 / 255)
private let mint = Color(red: 46 / 255, green: 230 / 255, blue: 184 / 255)
private let blue = Color(red: 74 / 255, green: 125 / 255, blue: 1)
private let violet = Color(red: 155 / 255, green: 92 / 255, blue: 1)
private let rose = Color(red: 1, green: 77 / 255, blue: 109 / 255)
private let primary = LinearGradient(colors: [blue, violet], startPoint: .leading, endPoint: .trailing)
private let time = LinearGradient(colors: [mint, blue], startPoint: .leading, endPoint: .trailing)

struct WatchRoot: View {
    @EnvironmentObject private var model: WatchModel

    var body: some View {
        NavigationStack {
            if model.snapshot.isParent { ParentWatchView() } else { ChildWatchView() }
        }
    }
}

/// 9:22 parent Ma, and 9:3 when a request waits.
struct ParentWatchView: View {
    @EnvironmentObject private var model: WatchModel

    var body: some View {
        let s = model.snapshot
        ScrollView {
            VStack(spacing: 10) {
                if let minutes = s.requestMinutes {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("SAFEFRAME", image: "sf.shield.16").font(.system(size: 12, weight: .semibold)).foregroundStyle(.secondary)
                        Text(LF("%@ +%d percet kér", s.childName, minutes)).font(.system(size: 17, weight: .bold))
                        if let r = s.requestReason, !r.isEmpty { Text("„\(r)”").font(.system(size: 14)).foregroundStyle(.secondary) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Button { model.approve() } label: {
                        Label(L("Mehet"), image: "sf.check.18").font(.system(size: 17, weight: .semibold)).foregroundStyle(Color(red: 27 / 255, green: 22 / 255, blue: 64 / 255))
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent).tint(.white)
                    Button(L("+15 perc")) { model.plus15() }.buttonStyle(.bordered)
                } else {
                    RingView(progress: s.progress, size: 110, lineWidth: 10) {
                        VStack(spacing: 0) {
                            Text(String(format: "%d:%02d", s.used / 60, s.used % 60)).font(.system(size: 26, weight: .bold))
                            Text(s.childName).font(.system(size: 12)).foregroundStyle(.secondary)
                        }
                    }
                    if let title = s.signalTitle {
                        HStack(spacing: 8) {
                            Circle().fill(s.signalSeverity == "HIGH" ? rose : mint).frame(width: 8, height: 8)
                            VStack(alignment: .leading, spacing: 0) {
                                Text(title).font(.system(size: 15, weight: .semibold))
                                Text(s.signalSub ?? "").font(.system(size: 12)).foregroundStyle(.secondary)
                            }
                            Spacer()
                        }
                        .padding(10)
                        .background(Color.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                }
            }
        }
        .navigationTitle(L("Ma"))
        .containerBackground(LinearGradient(colors: [blue.opacity(0.7), midnight], startPoint: .top, endPoint: .bottom), for: .navigation)
    }
}

/// 9:40 time ring + "Több időt kérek" → 9:57 Digital Crown picker.
struct ChildWatchView: View {
    @EnvironmentObject private var model: WatchModel
    @State private var picking = false

    var body: some View {
        let s = model.snapshot
        VStack(spacing: 8) {
            RingView(progress: s.progress, size: 118, lineWidth: 11) {
                VStack(spacing: 0) {
                    Text("\(s.left ?? 0)").font(.system(size: 34, weight: .bold))
                    Text(L("perc maradt")).font(.system(size: 11)).foregroundStyle(.secondary)
                }
            }
            Button { picking = true } label: {
                Label(L("Több időt kérek"), image: "sf.clock.18").font(.system(size: 15, weight: .semibold))
                    .frame(maxWidth: .infinity, minHeight: 40)
                    .background(primary, in: Capsule())
            }
            .buttonStyle(.plain)
            .disabled(s.requestMinutes != nil)
        }
        .containerBackground(LinearGradient(colors: [mint.opacity(0.55), midnight], startPoint: .top, endPoint: .bottom), for: .navigation)
        .sheet(isPresented: $picking) { MinutePickerView { model.request($0); picking = false } }
    }
}

struct MinutePickerView: View {
    let send: (Int) -> Void
    @State private var crown = 25.0

    var body: some View {
        let minutes = Int((crown / 5).rounded()) * 5
        VStack(spacing: 6) {
            Text(L("Mennyi idő?")).font(.system(size: 15, weight: .semibold)).foregroundStyle(.secondary)
            HStack {
                Button { crown = max(5, crown - 5) } label: { Image("sf.minus.18") }.buttonStyle(.bordered).clipShape(Circle())
                Text("\(minutes)").font(.system(size: 40, weight: .bold)).foregroundStyle(mint).frame(minWidth: 70)
                Button { crown = min(120, crown + 5) } label: { Image("sf.plus.18") }.buttonStyle(.bordered).clipShape(Circle())
            }
            Text(L("perc")).font(.system(size: 13)).foregroundStyle(.secondary)
            Button { send(minutes) } label: {
                Label(L("Küldés"), image: "sf.send.18").font(.system(size: 16, weight: .semibold))
                    .frame(maxWidth: .infinity, minHeight: 40)
                    .background(primary, in: Capsule())
            }
            .buttonStyle(.plain)
        }
        .focusable()
        .digitalCrownRotation($crown, from: 5, through: 120, by: 5, sensitivity: .medium, isContinuous: false, isHapticFeedbackEnabled: true)
        .accessibilityElement(children: .contain)
        .accessibilityValue(LF("%d perc", minutes))
    }
}

struct RingView<Center: View>: View {
    let progress: Double
    let size: CGFloat
    let lineWidth: CGFloat
    @ViewBuilder var center: Center

    var body: some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.15), lineWidth: lineWidth)
            Circle().trim(from: 0, to: progress).stroke(time, style: StrokeStyle(lineWidth: lineWidth, lineCap: .butt))
                .rotationEffect(.degrees(-90))
            center
        }
        .frame(width: size, height: size)
    }
}
