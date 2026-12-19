import AppIntents
import SwiftUI
import WidgetKit

/// SafeFrame Szülő's widget extension (com.childsafety.parent.widgets): Home and Lock Screen
/// widgets, the request and SOS Live Activities, and the Control Center "+15 perc".
@main
struct SafeFrameWidgetsBundle: WidgetBundle {
    var body: some Widget {
        ChildStatusWidget()
        ChildGlanceWidget()
        RequestLiveActivityWidget()
        SosLiveActivityWidget()
        PlusFifteenControl()
    }
}

/// Control Center (iOS 18+): "+15 perc" for the picked child, else the first one. Runs
/// `AddFifteenMinutesIntent` in the app, the same `quick(.plus15)` as the "Ma" screen's tile.
struct PlusFifteenControl: ControlWidget {
    static let kind = "SafeFramePlus15"

    var body: some ControlWidgetConfiguration {
        AppIntentControlConfiguration(kind: Self.kind, intent: SelectChildControlIntent.self) { configuration in
            ControlWidgetButton(action: AddFifteenMinutesIntent(childId: configuration.child?.id)) {
                Label(configuration.child.map { "+15 perc · \($0.name)" } ?? "+15 perc", systemImage: "plus.circle.fill")
            }
        }
        .displayName("+15 perc")
        .description("Negyedóra a gyereked mai idejéhez.")
    }
}
