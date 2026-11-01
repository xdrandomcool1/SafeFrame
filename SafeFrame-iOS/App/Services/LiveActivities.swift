import ActivityKit
import Foundation
import SafeFrameKit

/// Child: "Még 36 perc" on the lock screen and in the Dynamic Island, updated locally only.
/// Parent: "Kérés vár · +N perc" while a request is pending. No push updates.
enum LiveActivities {
    static func sync(state: FamilyState, usage: UsageSnapshot) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        switch state.role {
        case .child: syncTimeLeft(state, usage)
        case .parent: syncPending(state)
        }
    }

    private static func syncTimeLeft(_ state: FamilyState, _ usage: UsageSnapshot) {
        let now = Date().millis
        guard state.onboarded, let left = LimitPolicy.minutesLeft(state, usedMinutes: usage.usedMinutes, now: now) else {
            endAll(); return
        }
        let content = TimeLeftAttributes.ContentState(
            minutesLeft: left,
            usedMinutes: usage.usedMinutes,
            limitMinutes: state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now: now),
            downtimeStart: state.limits.downtime.enabled ? Fmt.clock(state.limits.downtime.startMinute) : "",
            pendingMinutes: state.requests.first { $0.status == .pending }?.minutes)
        let staleDate = Date().addingTimeInterval(15 * 60)
        if let activity = Activity<TimeLeftAttributes>.activities.first {
            Task { await activity.update(ActivityContent(state: content, staleDate: staleDate)) }
        } else {
            _ = try? Activity.request(attributes: TimeLeftAttributes(childName: state.childName),
                                      content: ActivityContent(state: content, staleDate: staleDate))
        }
    }

    private static func syncPending(_ state: FamilyState) {
        let pending = state.requests.first { $0.status == .pending }
        let current = Activity<PendingRequestAttributes>.activities
        guard let pending else {
            for a in current { Task { await a.end(nil, dismissalPolicy: .immediate) } }
            return
        }
        let content = PendingRequestAttributes.ContentState(requestId: pending.id, minutes: pending.minutes,
                                                            reason: pending.reason?.title, requestedAt: Date(millis: pending.requestedAt))
        if let a = current.first {
            Task { await a.update(ActivityContent(state: content, staleDate: nil)) }
        } else {
            _ = try? Activity.request(attributes: PendingRequestAttributes(childName: state.childName),
                                      content: ActivityContent(state: content, staleDate: nil))
        }
    }

    static func endAll() {
        for a in Activity<TimeLeftAttributes>.activities { Task { await a.end(nil, dismissalPolicy: .immediate) } }
        for a in Activity<PendingRequestAttributes>.activities { Task { await a.end(nil, dismissalPolicy: .immediate) } }
    }
}
