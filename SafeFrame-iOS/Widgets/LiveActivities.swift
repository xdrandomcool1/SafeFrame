import ActivityKit
import AppIntents
import SafeFrameKit
import SwiftUI
import WidgetKit

/// Figma 8:478 (lock screen) and 8:516 (Dynamic Island) on the child's phone.
struct TimeLeftLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TimeLeftAttributes.self) { context in
            let s = context.state
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                    MiniRing(progress: progress(s), size: 44, lineWidth: 6)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(LF("Még %d perc", s.minutesLeft)).font(.system(size: 22, weight: .bold)).foregroundStyle(.white)
                        Text(LF("Ma eddig %@ · keret %@", Fmt.minutes(s.usedMinutes), Fmt.minutes(s.limitMinutes)))
                            .font(.system(size: 12)).foregroundStyle(SF.text75)
                    }
                    Spacer()
                    SFIcon(name: "shield", size: 18).foregroundStyle(.white)
                        .frame(width: 30, height: 30).background(SF.primary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                ProgressView(value: progress(s)).progressViewStyle(.linear).tint(SF.mint)
                HStack {
                    if !s.downtimeStart.isEmpty {
                        Text(LF("Pihenőidő %@", s.downtimeStart)).font(.system(size: 12, weight: .medium)).foregroundStyle(SF.text75)
                    }
                    Spacer()
                    if let p = s.pendingMinutes {
                        Text(LF("+%d perc kérés: várakozik", p)).font(.system(size: 12, weight: .semibold)).foregroundStyle(SF.sunset)
                    }
                }
            }
            .padding(16)
            .activityBackgroundTint(SF.midnight.opacity(0.55))
            .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    MiniRing(progress: progress(s), size: 46, lineWidth: 6).padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(LF("Még %d perc", s.minutesLeft)).font(.system(size: 22, weight: .bold))
                        if !s.downtimeStart.isEmpty {
                            Text(LF("Pihenőidő %@-kor", s.downtimeStart)).font(.system(size: 12)).foregroundStyle(SF.text75)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Button(intent: OpenRequestSheetIntent()) {
                        HStack(spacing: 8) {
                            SFIcon(name: "clock", size: 18)
                            Text(L("Több időt kérek")).font(.system(size: 16, weight: .semibold))
                        }
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(SF.primary, in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
            } compactLeading: {
                MiniRing(progress: progress(s), size: 22, lineWidth: 3.5)
            } compactTrailing: {
                Text(LF("%dp", s.minutesLeft)).font(.system(size: 14, weight: .bold)).foregroundStyle(SF.mint)
            } minimal: {
                MiniRing(progress: progress(s), size: 22, lineWidth: 3.5)
            }
            .keylineTint(SF.mint)
        }
    }

    private func progress(_ s: TimeLeftAttributes.ContentState) -> Double {
        s.limitMinutes > 0 ? min(1, Double(s.usedMinutes) / Double(s.limitMinutes)) : 0
    }
}

/// Parent's phone while a request waits (Dynamic Island "Kibontva · szülő").
struct PendingRequestLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PendingRequestAttributes.self) { context in
            let s = context.state
            HStack(spacing: 12) {
                Avatar(initial: String(context.attributes.childName.prefix(1)).uppercased(), size: 40, bordered: false)
                VStack(alignment: .leading, spacing: 2) {
                    Text(LF("%@ +%d percet kér", context.attributes.childName, s.minutes)).font(.system(size: 17, weight: .bold)).foregroundStyle(.white)
                    Text([s.reason, s.requestedAt.formatted(.relative(presentation: .named))].compactMap { $0 }.joined(separator: " · "))
                        .font(.system(size: 12)).foregroundStyle(SF.text75)
                }
                Spacer()
            }
            .padding(16)
            .activityBackgroundTint(SF.midnight.opacity(0.55))
        } dynamicIsland: { context in
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Avatar(initial: String(context.attributes.childName.prefix(1)).uppercased(), size: 40, bordered: false)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(LF("%@ +%d percet kér", context.attributes.childName, s.minutes)).font(.system(size: 17, weight: .bold))
                        if let reason = s.reason { Text(reason).font(.system(size: 12)).foregroundStyle(SF.text75) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack(spacing: 8) {
                        IslandButton(title: L("Mehet"), icon: "check", filled: true, intent: ApproveRequestIntent(requestId: s.requestId, minutes: s.minutes))
                        IslandButton(title: L("+15"), intent: ApproveRequestIntent(requestId: s.requestId, minutes: 15))
                        IslandButton(title: L("Most nem"), intent: DenyRequestIntent(requestId: s.requestId))
                    }
                }
            } compactLeading: {
                SFIcon(name: "clock", size: 16).foregroundStyle(SF.sunset)
            } compactTrailing: {
                Text("+\(s.minutes)").font(.system(size: 14, weight: .bold)).foregroundStyle(SF.sunset)
            } minimal: {
                SFIcon(name: "clock", size: 16).foregroundStyle(SF.sunset)
            }
        }
    }
}

private struct IslandButton: View {
    let title: String
    var icon: String?
    var filled = false
    let intent: any AppIntent

    var body: some View {
        Button(intent: intent) {
            HStack(spacing: 6) {
                if let icon { SFIcon(name: icon, size: 16) }
                Text(title).font(.system(size: 15, weight: .semibold))
            }
            .foregroundStyle(filled ? SF.onWhite : .white)
            .frame(maxWidth: .infinity, minHeight: 40)
            .background(filled ? Color.white : Color.white.opacity(0.16), in: Capsule())
        }
        .buttonStyle(.plain)
    }
}

struct MiniRing: View {
    let progress: Double
    let size: CGFloat
    let lineWidth: CGFloat

    var body: some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.2), lineWidth: lineWidth)
            Circle().trim(from: 0, to: max(0, 1 - progress))
                .stroke(SF.time, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .frame(width: size, height: size)
    }
}

// MARK: - Control Center (iOS 18): "Szünet most", "Alvásidő", "+15"

@available(iOS 18.0, *)
struct PauseControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "safeframe.control.pause") {
            ControlWidgetToggle(L("Szünet most"), isOn: SharedStore.loadState().pauseUntil > Date().millis, action: PauseIntent()) { on in
                Label(on ? L("Be") : L("Ki"), image: "sf.pause.20")
            }
            .tint(SF.sunset)
        }
        .displayName(LocalizedStringResource("Szünet most"))
    }
}

@available(iOS 18.0, *)
struct BedtimeControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "safeframe.control.bedtime") {
            ControlWidgetToggle(L("Alvásidő"), isOn: SharedStore.loadState().bedtimeFrom > 0, action: BedtimeIntent()) { on in
                Label(on ? L("Be") : L("Ki"), image: "sf.moon.20")
            }
            .tint(SF.lilac)
        }
        .displayName(LocalizedStringResource("Alvásidő"))
    }
}

@available(iOS 18.0, *)
struct PlusFifteenControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "safeframe.control.plus15") {
            ControlWidgetButton(action: PlusFifteenIntent()) {
                Label(L("+15 perc"), image: "sf.plus.20")
            }
            .tint(SF.mint)
        }
        .displayName(LocalizedStringResource("+15 perc"))
    }
}
