import DeviceActivity
import Foundation
import ManagedSettings
import SafeFrameKit

/// Counts today's use (threshold events every 5/15 minutes) and keeps the shields in step with
/// the limits and the downtime window, even while the app is not running.
final class ActivityMonitor: DeviceActivityMonitor {
    override func intervalDidStart(for activity: DeviceActivityName) {
        super.intervalDidStart(for: activity)
        if activity == ActivitySchedules.daily {
            var usage = SharedStore.loadUsage() // rolls the week over on a new day
            usage.usedMinutes = 0
            SharedStore.saveUsage(usage)
        }
        evaluate()
    }

    override func intervalDidEnd(for activity: DeviceActivityName) {
        super.intervalDidEnd(for: activity)
        evaluate()
    }

    override func eventDidReachThreshold(_ event: DeviceActivityEvent.Name, activity: DeviceActivityName) {
        super.eventDidReachThreshold(event, activity: activity)
        guard let minutes = ActivitySchedules.minutes(of: event) else { return }
        var usage = SharedStore.loadUsage()
        usage.usedMinutes = max(usage.usedMinutes, minutes)
        SharedStore.saveUsage(usage)
        let state = SharedStore.loadState()
        if ShieldPolicy.apply(state: state, usage: usage) == .dailyLimit,
           !state.signals.contains(where: { $0.category == .limitReached && Calendar.current.isDateInToday(Date(millis: $0.atMillis)) }) {
            SharedStore.recordSignal(.limitReached, .low)
        }
    }

    private func evaluate() {
        ShieldPolicy.apply(state: SharedStore.loadState(), usage: SharedStore.loadUsage())
    }
}
