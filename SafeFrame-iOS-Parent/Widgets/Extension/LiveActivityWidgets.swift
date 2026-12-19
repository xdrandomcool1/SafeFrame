import ActivityKit
import AppIntents
import SafeFrameParentKit
import SwiftUI
import WidgetKit

// Lock Screen + Dynamic Island for a request and for an SOS. Drawn here, started / updated / ended
// by the app (App/Services/WidgetBridge.swift). The SOS elapsed time is the system's own timer
// text (`Text(timerInterval:)`), the only moving part; nothing else animates.

struct RequestLiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RequestActivityAttributes.self) { context in
            RequestLockScreenView(attributes: context.attributes, state: context.state)
                .activityBackgroundTint(SfWidgetPalette.page.opacity(0.92))
                .activitySystemActionForegroundColor(SfWidgetPalette.ink)
                .widgetURL(todayURL(context.attributes))
        } dynamicIsland: { context in
            let a = context.attributes
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label(a.childName, systemImage: a.isProtectionPause ? "pause.circle.fill" : "hourglass")
                        .font(.headline).lineLimit(1).foregroundStyle(SfWidgetPalette.ink)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(a.isProtectionPause ? "szünet" : "+\(a.minutes) p")
                        .font(WidgetFont.numeral(22)).foregroundStyle(SfWidgetPalette.terra)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(subtitle(a)).font(.caption).foregroundStyle(a.isProtectionPause ? SfWidgetPalette.attention : SfWidgetPalette.ink2)
                            .lineLimit(2)
                        RequestActivityButtons(attributes: a, state: s)
                    }
                }
            } compactLeading: {
                Image(systemName: a.isProtectionPause ? "pause.circle.fill" : "hourglass").foregroundStyle(SfWidgetPalette.terra)
            } compactTrailing: {
                Text(compactText(a, s)).font(.caption.weight(.semibold)).foregroundStyle(SfWidgetPalette.ink)
            } minimal: {
                Image(systemName: s.phase == .waiting ? "hourglass" : "checkmark").foregroundStyle(SfWidgetPalette.terra)
            }
            .widgetURL(todayURL(a))
            .keylineTint(SfWidgetPalette.terra)
        }
    }

    private func todayURL(_ a: RequestActivityAttributes) -> URL {
        WidgetDeepLink.today(child: a.childId, request: a.requestId).url
    }

    private func subtitle(_ a: RequestActivityAttributes) -> String {
        if a.isProtectionPause { return RequestActivityAttributes.pauseWarning }
        return a.reason ?? "Több időt kér"
    }

    private func compactText(_ a: RequestActivityAttributes, _ s: RequestActivityAttributes.ContentState) -> String {
        switch s.phase {
        case .waiting: a.isProtectionPause ? "szünet" : "+\(a.minutes)"
        case .approved: "kész"
        case .denied: "nem"
        case .expired, .closed: "–"
        }
    }
}

struct RequestLockScreenView: View {
    let attributes: RequestActivityAttributes
    let state: RequestActivityAttributes.ContentState

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Image(systemName: attributes.isProtectionPause ? "pause.circle.fill" : "hourglass")
                    .foregroundStyle(SfWidgetPalette.terra)
                Text(attributes.title).font(.headline).foregroundStyle(SfWidgetPalette.ink).lineLimit(1)
                Spacer(minLength: 4)
                Text(attributes.requestedAt, style: .time).font(.caption).foregroundStyle(SfWidgetPalette.ink2)
            }
            if attributes.isProtectionPause {
                Text(RequestActivityAttributes.pauseWarning).font(.subheadline).foregroundStyle(SfWidgetPalette.attention)
            } else if let reason = attributes.reason {
                Text(reason).font(.subheadline).foregroundStyle(SfWidgetPalette.ink2)
            }
            RequestActivityButtons(attributes: attributes, state: state)
        }
        .padding(16)
    }
}

/// While waiting: Jóváhagyom / Elutasítom (`AnswerRequestIntent`, run in the app). Afterwards the outcome.
struct RequestActivityButtons: View {
    let attributes: RequestActivityAttributes
    let state: RequestActivityAttributes.ContentState

    var body: some View {
        switch state.phase {
        case .waiting:
            HStack(spacing: 8) {
                Button(intent: AnswerRequestIntent(childId: attributes.childId, requestId: attributes.requestId, approve: true)) {
                    Label("Jóváhagyom", systemImage: "checkmark").font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(SfWidgetPalette.terraButton)
                Button(intent: AnswerRequestIntent(childId: attributes.childId, requestId: attributes.requestId, approve: false)) {
                    Label("Elutasítom", systemImage: "xmark").font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .tint(SfWidgetPalette.ink)
            }
        case .approved:
            Label(attributes.isProtectionPause ? "Szünet jóváhagyva – a védelem kikapcsol" : "Jóváhagyva: +\(state.grantedMinutes ?? attributes.minutes) perc",
                  systemImage: "checkmark.circle.fill").font(.subheadline.weight(.semibold)).foregroundStyle(SfWidgetPalette.positive)
        case .denied:
            Label("Elutasítva", systemImage: "xmark.circle.fill").font(.subheadline.weight(.semibold)).foregroundStyle(SfWidgetPalette.ink2)
        case .expired:
            Label("Lejárt, nem érkezett válasz", systemImage: "clock.badge.xmark").font(.subheadline).foregroundStyle(SfWidgetPalette.ink2)
        case .closed:
            Label("Lezárva", systemImage: "checkmark.circle").font(.subheadline).foregroundStyle(SfWidgetPalette.ink2)
        }
    }
}

struct SosLiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: SosActivityAttributes.self) { context in
            SosLockScreenView(attributes: context.attributes, state: context.state)
                .activityBackgroundTint(SfWidgetPalette.page.opacity(0.94))
                .activitySystemActionForegroundColor(SfWidgetPalette.ink)
                .widgetURL(WidgetDeepLink.location(child: context.attributes.childId).url)
        } dynamicIsland: { context in
            let a = context.attributes
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label("SOS", systemImage: "sos.circle.fill").font(.headline).foregroundStyle(SfWidgetPalette.negative)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    elapsed(a).font(.headline.monospacedDigit()).foregroundStyle(SfWidgetPalette.ink)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text("\(a.childName) segítséget kér").font(.subheadline.weight(.semibold)).lineLimit(1)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 8) {
                        SosFacts(state: s).font(.caption).foregroundStyle(SfWidgetPalette.ink2)
                        SosActivityLinks(attributes: a, state: s)
                    }
                }
            } compactLeading: {
                Image(systemName: "sos.circle.fill").foregroundStyle(SfWidgetPalette.negative)
            } compactTrailing: {
                elapsed(a).font(.caption.monospacedDigit()).frame(maxWidth: 52).foregroundStyle(SfWidgetPalette.ink)
            } minimal: {
                Image(systemName: "sos.circle.fill").foregroundStyle(SfWidgetPalette.negative)
            }
            .widgetURL(WidgetDeepLink.location(child: a.childId).url)
            .keylineTint(SfWidgetPalette.negative)
        }
    }

    /// Counts up from the SOS for the hour the app treats it as active, driven by the system.
    private func elapsed(_ a: SosActivityAttributes) -> Text {
        Text(timerInterval: a.startedAt...a.startedAt.addingTimeInterval(TimeInterval(WidgetSnapshot.sosActiveMs / 1000)), countsDown: false)
    }
}

struct SosLockScreenView: View {
    let attributes: SosActivityAttributes
    let state: SosActivityAttributes.ContentState

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Image(systemName: "sos.circle.fill").font(.title2).foregroundStyle(SfWidgetPalette.negative)
                Text("\(attributes.childName) segítséget kér").font(.headline).foregroundStyle(SfWidgetPalette.ink).lineLimit(1)
                Spacer(minLength: 4)
                Text(timerInterval: attributes.startedAt...attributes.startedAt.addingTimeInterval(TimeInterval(WidgetSnapshot.sosActiveMs / 1000)),
                     countsDown: false)
                    .font(.subheadline.monospacedDigit()).foregroundStyle(SfWidgetPalette.ink2)
                    .multilineTextAlignment(.trailing).frame(maxWidth: 70)
            }
            SosFacts(state: state).font(.subheadline).foregroundStyle(SfWidgetPalette.ink2)
            SosActivityLinks(attributes: attributes, state: state)
        }
        .padding(16)
    }
}

struct SosFacts: View {
    let state: SosActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 10) {
            Label(state.placeName ?? (state.hasLocation ? "Ismeretlen hely" : "Nincs helyadat"), systemImage: "mappin.and.ellipse").lineLimit(1)
            if let battery = WidgetText.battery(state.batteryPct, charging: state.charging) {
                Label(battery, systemImage: WidgetText.batterySymbol(state.batteryPct, charging: state.charging))
            }
        }
    }
}

/// Térkép opens the app's "Hol van?" tab; Útvonal asks the app to open Apple Maps directions.
struct SosActivityLinks: View {
    let attributes: SosActivityAttributes
    let state: SosActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 8) {
            Link(destination: WidgetDeepLink.location(child: attributes.childId).url) {
                Label("Térkép", systemImage: "map.fill").font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity)
                    .padding(.vertical, 9).background(SfWidgetPalette.terraButton, in: Capsule()).foregroundStyle(SfWidgetPalette.onTerra)
            }
            if state.hasLocation {
                Link(destination: WidgetDeepLink.directions(child: attributes.childId).url) {
                    Label("Útvonal", systemImage: "arrow.triangle.turn.up.right.diamond.fill").font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity).padding(.vertical, 9)
                        .background(SfWidgetPalette.ink.opacity(0.14), in: Capsule()).foregroundStyle(SfWidgetPalette.ink)
                }
            }
        }
    }
}
