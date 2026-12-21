import BackgroundTasks
import SafeFrameParentKit
import SwiftUI
import UIKit
import UserNotifications

@main
struct SafeFrameParentApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @Environment(\.scenePhase) private var scenePhase

    init() {
        SfFont.styleNavigationBars()
        // Widget, Live Activity and Control Center buttons run their App Intent here, in the app's
        // process (launched in the background if needed), with the keys only the app holds.
        WidgetActionRouter.handler = { action in await AppDelegate.model.performWidgetAction(action) }
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(AppDelegate.model)
                .onOpenURL { url in
                    // The iPhone camera app opens safeframe://pair links from the child's QR code.
                    if let invite = PairingInvite.parse(url.absoluteString) {
                        AppDelegate.model.pendingInvite = invite
                    } else if DispatcherInvite.looksLikeInvite(url.absoluteString) {
                        // 4.1.0 dispatcher demo: safeframe://dispatcher?… from the dashboard's QR code.
                        AppDelegate.model.openDispatcherLink(url.absoluteString)
                    } else if let link = WidgetDeepLink.parse(url) {
                        // Widgets and Live Activities: safeframe://today|location|directions?child=…
                        AppDelegate.model.openDeepLink(link)
                    }
                }
        }
        .onChange(of: scenePhase) { _, p in AppDelegate.model.scenePhaseChanged(p) }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    @MainActor static let model = AppModel()

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        Notifier.registerCategories()
        BackgroundRefresh.register()
        return true
    }

    // Banners also while the app is open: a request should be seen even on another tab.
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    /// "Mehet / +15 perc / Most nem" straight from the notification.
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let info = response.notification.request.content.userInfo
        let family = info[Notifier.familyKey] as? String
        // 4.0 SOS 2.0: an SOS incident notification was tapped → open the incident.
        if let sosIncidentId = info[Notifier.sosIncidentIdKey] as? String {
            await MainActor.run {
                AppDelegate.model.openSosIncident(sosIncidentId, familyId: family)
            }
            return
        }
        guard let id = (info[Notifier.requestIdKey] as? NSNumber)?.int64Value else {
            // 1.5.0: any other notification about one of several children opens that child.
            if let family { await MainActor.run { AppDelegate.model.select(family) } }
            return
        }
        await MainActor.run {
            let model = AppDelegate.model
            switch response.actionIdentifier {
            case Notifier.approveAction: model.answer(id, approve: true, familyId: family)
            case Notifier.approve15Action: model.answer(id, approve: true, minutes: 15, familyId: family)
            case Notifier.denyAction: model.answer(id, approve: false, familyId: family)
            default: model.openRequest(id, familyId: family)
            }
        }
        // Give the outbox a moment to reach the relay before iOS suspends the app again.
        try? await Task.sleep(nanoseconds: 2_000_000_000)
    }
}

/// A background refresh now and then (iOS decides when). Without APNs this is how requests
/// and signals reach a closed app; while the app is open it syncs every 5 seconds.
enum BackgroundRefresh {
    static let id = "com.childsafety.parent.refresh"

    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: nil) { task in
            guard let task = task as? BGAppRefreshTask else { return }
            schedule()
            let work = Task { @MainActor in
                await AppDelegate.model.backgroundRound()
                task.setTaskCompleted(success: true)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: id)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }
}

/// Short vibrations; Settings → Rezgés switches them off (Android `haptics`).
enum Haptics {
    private static var on: Bool { UserDefaults.standard.object(forKey: "haptics") as? Bool ?? true }
    @MainActor static func tap() { if on { UIImpactFeedbackGenerator(style: .light).impactOccurred() } }
    @MainActor static func notify() { if on { UINotificationFeedbackGenerator().notificationOccurred(.success) } }
    @MainActor static func warn() { if on { UINotificationFeedbackGenerator().notificationOccurred(.warning) } }
    @MainActor static func selection() { if on { UISelectionFeedbackGenerator().selectionChanged() } }
}
