import ActivityKit
import Foundation
import SafeFrameParentKit
import UIKit
import WidgetKit

/// Hands the app's state to the widget extension: the App Group snapshot (Home / Lock Screen
/// widgets, the Control Center control's child picker) and the Live Activities. `AppModel` calls
/// `schedule` after every change; bursts (a sync round touching several children) collapse into
/// one write 0.4 s later, and the file and the widget reloads happen only when the content changed.
@MainActor
final class WidgetPublisher {
    static let shared = WidgetPublisher()

    private var pending: Task<Void, Never>?
    private var lastWritten: WidgetSnapshot?

    func schedule(_ make: @escaping @MainActor () -> WidgetSnapshot) {
        pending?.cancel()
        pending = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 400_000_000)
            guard !Task.isCancelled else { return }
            self?.publish(make())
        }
    }

    /// At once (the app goes to the background, a widget button finished).
    func publishNow(_ snapshot: WidgetSnapshot) {
        pending?.cancel()
        pending = nil
        publish(snapshot)
    }

    private func publish(_ snapshot: WidgetSnapshot) {
        LiveActivities.sync(snapshot)
        if let lastWritten, lastWritten.sameContent(as: snapshot) { return }
        // No App Group (free provisioning refused it): nothing to write, the app works as before.
        guard WidgetSharedStore.write(snapshot) else { return }
        lastWritten = snapshot
        WidgetCenter.shared.reloadAllTimelines()
        if #available(iOS 18.0, *) { ControlCenter.shared.reloadAllControls() }
    }
}

/// Starts, updates and ends the request and SOS Live Activities to match the snapshot
/// (`WidgetSnapshot.liveActivityWants`).
///
/// The limit, honestly: there is no push (a free Apple ID has no APNs), and without push iOS lets
/// an app START a Live Activity only while it is in the foreground. So a request or SOS that arrives
/// while the app is closed (picked up by a background refresh) gets its notification at once and its
/// Live Activity when the parent next opens the app. Updating and ending work from the background
/// (a background refresh, a button's App Intent), and every activity carries a stale date (request
/// expiry, the SOS hour), so the system marks it out of date even if the app never runs again.
@MainActor
enum LiveActivities {
    /// Activities this iPhone already started, so one the parent swiped away is not started again.
    private static let startedKey = "live_activity_started"

    private static var started: [String] {
        get { UserDefaults.standard.stringArray(forKey: startedKey) ?? [] }
        set { UserDefaults.standard.set(Array(newValue.suffix(60)), forKey: startedKey) }
    }

    static func sync(_ snapshot: WidgetSnapshot) {
        let now = Date().millis
        let wants = snapshot.liveActivityWants(now: now)
        var wantedRequests: [String: (childId: String, name: String, request: WidgetRequest)] = [:]
        var wantedSos: [String: (childId: String, name: String, sos: WidgetSos, state: SosActivityAttributes.ContentState)] = [:]
        for w in wants {
            switch w {
            case .request(let c, let n, let r): wantedRequests[w.key] = (c, n, r)
            case .sos(let c, let n, let s, let place, let battery, let charging):
                wantedSos[w.key] = (c, n, s, .init(placeName: place, batteryPct: battery, charging: charging, hasLocation: s.hasLocation))
            }
        }

        for activity in Activity<RequestActivityAttributes>.activities where activity.activityState == .active || activity.activityState == .stale {
            let a = activity.attributes
            if wantedRequests.removeValue(forKey: a.key) != nil {
                let state = RequestActivityAttributes.ContentState(phase: .waiting, grantedMinutes: nil)
                if activity.content.state != state {
                    Task { await activity.update(ActivityContent(state: state, staleDate: activity.content.staleDate)) }
                }
            } else {
                let r = snapshot.child(a.childId)?.requests.first { $0.id == a.requestId }
                let final = RequestActivityAttributes.ContentState(snapshot.finalStatus(childId: a.childId, requestId: a.requestId),
                                                                   granted: r?.grantedMinutes)
                Task { await activity.end(ActivityContent(state: final, staleDate: nil), dismissalPolicy: .after(Date().addingTimeInterval(120))) }
            }
        }

        for activity in Activity<SosActivityAttributes>.activities where activity.activityState == .active || activity.activityState == .stale {
            if let want = wantedSos.removeValue(forKey: activity.attributes.key) {
                if activity.content.state != want.state {
                    Task { await activity.update(ActivityContent(state: want.state, staleDate: activity.content.staleDate, relevanceScore: 100)) }
                }
            } else {
                Task { await activity.end(nil, dismissalPolicy: .immediate) }
            }
        }

        // Starting: foreground only (see above), and never twice for the same request or SOS.
        guard UIApplication.shared.applicationState == .active, ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        var done = Set(started)
        for (key, w) in wantedSos where !done.contains(key) {
            let a = SosActivityAttributes(childId: w.childId, childName: w.name, startedAt: Date(millis: w.sos.at))
            let stale = Date(millis: w.sos.at + WidgetSnapshot.sosActiveMs)
            if (try? Activity.request(attributes: a, content: ActivityContent(state: w.state, staleDate: stale, relevanceScore: 100), pushType: nil)) != nil {
                done.insert(key)
                started.append(key)
            }
        }
        for (key, w) in wantedRequests where !done.contains(key) {
            let r = w.request
            let a = RequestActivityAttributes(childId: w.childId, childName: w.name, requestId: r.id, minutes: r.minutes,
                                              isProtectionPause: r.isProtectionPause, reason: r.reason.map(Labels.reason),
                                              requestedAt: Date(millis: r.requestedAt))
            let stale = Date(millis: r.requestedAt + TimeRequest.expiryMs)
            let content = ActivityContent(state: RequestActivityAttributes.ContentState(phase: .waiting, grantedMinutes: nil), staleDate: stale, relevanceScore: 50)
            if (try? Activity.request(attributes: a, content: content, pushType: nil)) != nil {
                done.insert(key)
                started.append(key)
            }
        }
    }
}

extension AppModel {
    /// `safeframe://today|location|directions?child=…` from a widget or a Live Activity.
    /// 4.0: the links are unchanged; every one of them shows the child's newest state. The SOS
    /// focus from the SOS card is cleared in `show` — which all three branches call first — so
    /// no widget or Live Activity link silently keeps or shows an old SOS point, not even one
    /// for the child already on screen.
    func openDeepLink(_ link: WidgetDeepLink) {
        guard phase == .ready else { return }
        func show(_ child: String?) {
            // Single clearing point for all three link kinds (review fix): it runs even when the
            // guard below returns early (same child, demo), where a per-branch clear was missed.
            clearSosFocus()
            guard let child, !isDemo, child != selectedFamilyId, RelayService.secrets(for: child) != nil else { return }
            select(child)
        }
        switch link {
        case .today(let child, let request):
            show(child)
            tab = .today
            todayPath = []
            if let request, state.requests.contains(where: { $0.id == request && $0.isOpen(now: now) }) { openRequestId = request }
        case .location(let child):
            show(child)
            tab = .location
            locationPath = []
        case .directions(let child):
            show(child)
            tab = .location
            locationPath = []
            // The app lock guards the child's position: directions open only on an unlocked app
            // (after unlocking, "Térkép" has the same Útvonal button).
            guard !locked, let url = newestDirectionsURL() else { return }
            UIApplication.shared.open(url)
        }
    }

    /// Apple Maps directions to the newest known position: the SOS one when it is newer.
    /// Named distinctly from the global `directionsURL(_:)` (directions to one exact position,
    /// TodayScreen.swift) so the two never shadow each other (review fix).
    private func newestDirectionsURL() -> URL? {
        let sosLocation = state.signals.filter { $0.category == .sos }.max { $0.atMillis < $1.atMillis }?.location
        let candidates = [sosLocation, state.location].compactMap { $0 }.filter(\.isValid)
        guard let l = candidates.max(by: { $0.atMillis < $1.atMillis }) else { return nil }
        return directionsURL(l)
    }
}
