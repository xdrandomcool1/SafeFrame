import SafeFrameKit
import SwiftUI

/// Figma 7:2 (child picks minutes) → 7:85 (sent state).
struct RequestTimeSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var minutes = 15
    @State private var reason: RequestReason?
    @State private var sent = false

    private let quick = [10, 15, 30, 45, 60]

    var body: some View {
        SheetContainer {
            if sent {
                RequestSentView { dismiss() }
            } else {
                HStack {
                    Text(L("Mennyi időt kérsz?")).font(SFFont.title2).tracking(-0.11).foregroundStyle(.white)
                    Spacer()
                    CircleButton(icon: "x", size: 36, label: L("Bezárás")) { dismiss() }
                }
                MinuteStepper(minutes: $minutes, numeral: 88, buttonSize: 60, unit: L("perc"))
                MinuteSlider(minutes: $minutes)
                ChipRow(values: quick, selected: $minutes)
                VStack(alignment: .leading, spacing: 10) {
                    Text(L("Mire kell? (nem kötelező)")).font(.system(size: 15, weight: .semibold)).foregroundStyle(SF.text70)
                    FlowLayout(spacing: 8) {
                        ForEach(RequestReason.allCases, id: \.self) { r in
                            Chip(title: r.title, icon: r.icon, iconColor: Color(hex: r.iconColorHex), selected: reason == r) {
                                reason = reason == r ? nil : r
                            }
                        }
                    }
                }
                PrimaryButton(title: LF("Kérés küldése · %@", Fmt.minutes(minutes)), icon: "send", height: 58) {
                    model.requestMoreTime(minutes, reason: reason)
                    withAnimation(.smooth) { sent = true }
                }
                Text(L("A szüleid értesítést kapnak a telefonjukon. Csak a perc és az ok megy át, semmi más."))
                    .font(SFFont.footnote).foregroundStyle(SF.text60).multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
            }
        }
    }
}

/// Figma 7:85: big check, "Elküldve!", the three steps and "Rendben".
struct RequestSentView: View {
    @EnvironmentObject private var model: AppModel
    let done: () -> Void

    var body: some View {
        VStack(spacing: 18) {
            SFIcon(name: "check", size: 52)
                .foregroundStyle(.white)
                .frame(width: 148, height: 148)
                .background(SF.time.opacity(0.85), in: Circle())
                .overlay { Circle().strokeBorder(SF.hairline, lineWidth: 1) }
                .shadow(color: SF.mint.opacity(0.45), radius: 24)
                .padding(.top, 8)
            Text(L("Elküldve!")).font(SFFont.largeTitle(30)).foregroundStyle(.white)
            Text(LF("A szüleid most kaptak értesítést a +%d percről. Ha döntöttek, itt látod.", model.pendingRequest?.minutes ?? 0))
                .font(.system(size: 17)).foregroundStyle(SF.text75).multilineTextAlignment(.center)
            ListGroup {
                StepRow(title: L("Elküldve"), value: model.pendingRequest.map { Fmt.time($0.requestedAt) } ?? "", done: true)
                RowSeparator()
                StepRow(title: L("Döntés"), value: L("várakozás…"), done: false)
            }
            CapsuleButton(title: L("Rendben"), height: 50, action: done)
        }
    }
}

private struct StepRow: View {
    let title: String
    let value: String
    let done: Bool

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                if done {
                    Circle().fill(SF.time)
                    SFIcon(name: "check", size: 13).foregroundStyle(.white)
                } else {
                    Circle().strokeBorder(Color.white.opacity(0.35), style: StrokeStyle(lineWidth: 1.5, dash: [3, 3]))
                }
            }
            .frame(width: 26, height: 26)
            Text(title).font(SFFont.rowTitle).foregroundStyle(.white)
            Spacer()
            Text(value).font(SFFont.footnote).foregroundStyle(SF.text62)
        }
        .padding(.vertical, 10)
        .accessibilityElement(children: .combine)
    }
}

/// Figma 7:170: the parent approves, changes the amount or declines.
struct ApproveRequestSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let request: TimeRequest
    @State private var granted: Int

    init(request: TimeRequest) {
        self.request = request
        _granted = State(initialValue: request.minutes)
    }

    var body: some View {
        SheetContainer {
            HStack(spacing: 12) {
                Avatar(initial: String(model.childName.prefix(1)).uppercased(), size: 48, bordered: false)
                VStack(alignment: .leading, spacing: 2) {
                    Text(LF("%@ kérése", model.childName)).font(SFFont.title2).foregroundStyle(.white)
                    Text([Fmt.time(request.requestedAt), request.reason?.title].compactMap { $0 }.joined(separator: " · "))
                        .font(.system(size: 14, weight: .medium)).foregroundStyle(SF.text65)
                }
            }
            MinuteStepper(minutes: $granted, numeral: 72, buttonSize: 56, unit: L("perc ma"), prefix: "+")
            let smaller = max(TimeRequest.minMinutes, request.minutes / 2 / 5 * 5)
            ChipRow(values: [request.minutes - 10, request.minutes, request.minutes + 5]
                        .filter { $0 >= TimeRequest.minMinutes && $0 <= TimeRequest.maxMinutes && $0 != smaller },
                    selected: $granted, extra: (smaller, LF("Csak %d", smaller)))
            HStack(spacing: 10) {
                SFIcon(name: "hourglass", size: 18).foregroundStyle(SF.mint)
                Text(context).font(.system(size: 14, weight: .medium)).foregroundStyle(SF.text80)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .sfCard(RoundedRectangle(cornerRadius: 22, style: .continuous), fill: 0.1, shadow: false)
            PrimaryButton(title: LF("Jóváhagyom · +%@", Fmt.minutes(granted)), icon: "check", height: 58) {
                model.answer(request, approve: true, granted: granted)
                UINotificationFeedbackGenerator().notificationOccurred(.success) // the sheet closes at once, so not .sensoryFeedback
                dismiss()
            }
            CapsuleButton(title: L("Most nem"), height: 50) {
                model.answer(request, approve: false)
                UINotificationFeedbackGenerator().notificationOccurred(.warning)
                dismiss()
            }
        }
    }

    private var context: String {
        let limits = model.state.limits
        var parts = [LF("Ma eddig %@", Fmt.minutes(model.usage.usedMinutes))]
        if limits.dailyLimitMinutes > 0 { parts.append(LF("keret %@", Fmt.minutes(model.limitToday))) }
        if limits.downtime.enabled { parts.append(LF("pihenőidő %@", Fmt.clock(limits.downtime.startMinute))) }
        return parts.joined(separator: " · ")
    }
}

// MARK: - Sheet building blocks

/// Figma sheet: grabber 38×5, px20 py12, gap 18, top radius 44 (system sheet with a glass/material background).
struct SheetContainer<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) { content }
                .padding(.horizontal, 20)
                .padding(.top, 24)
                .padding(.bottom, 12)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(44)
        .presentationBackground { SheetBackground() }
        .preferredColorScheme(.dark)
    }
}

private struct SheetBackground: View {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    var body: some View {
        if reduceTransparency {
            Color(hex: 0x1B1D2E)
        } else {
            ZStack {
                Rectangle().fill(.ultraThinMaterial)
                Color.white.opacity(0.14)
            }
        }
    }
}

/// − [ 25 perc ] + in 5-minute steps (5–120).
struct MinuteStepper: View {
    @Binding var minutes: Int
    var numeral: CGFloat
    var buttonSize: CGFloat
    var unit: String
    var prefix = ""

    var body: some View {
        HStack {
            CircleButton(icon: "minus", size: buttonSize, label: L("Kevesebb perc"), enabled: minutes > TimeRequest.minMinutes) {
                minutes = max(TimeRequest.minMinutes, minutes - TimeRequest.stepMinutes)
            }
            Spacer()
            VStack(spacing: -6) {
                Text("\(prefix)\(minutes)").font(SFFont.numeral(numeral)).tracking(-numeral * 0.025).foregroundStyle(.white)
                    .contentTransition(.numericText(value: Double(minutes)))
                Text(unit).font(SFFont.headline).foregroundStyle(SF.text65)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Fmt.minutes(minutes))
            .accessibilityAdjustableAction { dir in
                switch dir {
                case .increment: minutes = min(TimeRequest.maxMinutes, minutes + TimeRequest.stepMinutes)
                case .decrement: minutes = max(TimeRequest.minMinutes, minutes - TimeRequest.stepMinutes)
                @unknown default: break
                }
            }
            Spacer()
            CircleButton(icon: "plus", size: buttonSize, label: L("Több perc"), enabled: minutes < TimeRequest.maxMinutes) {
                minutes = min(TimeRequest.maxMinutes, minutes + TimeRequest.stepMinutes)
            }
            // Every 5-minute step is felt, whichever control moved it (stepper, slider, chips).
            .sensoryFeedback(.selection, trigger: minutes)
        }
        .animation(.snappy, value: minutes)
    }
}

/// Figma slider: 8 pt track w14, Mint→Blue fill, 30 pt white thumb; scale labels below.
struct MinuteSlider: View {
    @Binding var minutes: Int

    var body: some View {
        VStack(spacing: 8) {
            GeometryReader { geo in
                let w = geo.size.width
                let f = CGFloat(minutes - TimeRequest.minMinutes) / CGFloat(TimeRequest.maxMinutes - TimeRequest.minMinutes)
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.white.opacity(0.14)).frame(height: 8)
                    Capsule().fill(SF.time).frame(width: max(8, f * (w - 30) + 15), height: 8)
                    Circle().fill(.white).frame(width: 30, height: 30)
                        .shadow(color: .black.opacity(0.25), radius: 5, y: 4)
                        .offset(x: f * (w - 30))
                }
                .frame(height: 30)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0).onChanged { g in
                    let p = min(max((g.location.x - 15) / (w - 30), 0), 1)
                    let raw = Double(TimeRequest.minMinutes) + p * Double(TimeRequest.maxMinutes - TimeRequest.minMinutes)
                    minutes = Int((raw / 5).rounded()) * 5
                })
            }
            .frame(height: 30)
            .accessibilityElement()
            .accessibilityLabel(L("Percek"))
            .accessibilityValue(Fmt.minutes(minutes))
            .accessibilityAdjustableAction { dir in
                minutes = dir == .increment ? min(120, minutes + 5) : max(5, minutes - 5)
            }
            HStack {
                ForEach(["5", "30", "60", "90", L("120 perc")], id: \.self) { t in
                    Text(t).font(SFFont.caption).foregroundStyle(SF.text50)
                    if t != L("120 perc") { Spacer() }
                }
            }
            .accessibilityHidden(true)
        }
    }
}

/// Quick amounts; a custom amount shows up selected in its sorted place; `extra` ("Csak 10") goes last.
struct ChipRow: View {
    let values: [Int]
    @Binding var selected: Int
    var extra: (Int, String)? = nil

    var body: some View {
        let numbers = Array(Set(values + (extra == nil || selected != extra?.0 ? [selected] : []))).sorted()
        FlowLayout(spacing: 8) {
            ForEach(numbers, id: \.self) { m in
                Chip(title: "\(m)", selected: selected == m) { selected = m }
                    .accessibilityLabel(Fmt.minutes(m))
            }
            if let extra {
                Chip(title: extra.1, selected: selected == extra.0) { selected = extra.0 }
            }
        }
    }
}

/// Wrapping row of chips (iOS 16+ Layout).
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache _: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, rowHeight: CGFloat = 0, width: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(.unspecified)
            if x > 0 && x + s.width > maxWidth { x = 0; y += rowHeight + spacing; rowHeight = 0 }
            x += s.width + spacing
            rowHeight = max(rowHeight, s.height)
            width = max(width, x - spacing)
        }
        return CGSize(width: proposal.width ?? width, height: y + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal _: ProposedViewSize, subviews: Subviews, cache _: inout ()) {
        var x = bounds.minX, y = bounds.minY, rowHeight: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(.unspecified)
            if x > bounds.minX && x + s.width > bounds.maxX { x = bounds.minX; y += rowHeight + spacing; rowHeight = 0 }
            v.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(s))
            x += s.width + spacing
            rowHeight = max(rowHeight, s.height)
        }
    }
}
