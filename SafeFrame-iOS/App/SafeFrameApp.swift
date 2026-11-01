import SafeFrameKit
import SwiftUI
import UIKit
import UserNotifications

@main
struct SafeFrameApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var model = AppModel.shared
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // Before anything reads the Keychain (AppModel, SyncService).
        FreshInstall.clearLeftovers()
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .preferredColorScheme(.dark)
                .tint(SF.auroraBlue)
                .onOpenURL { url in if !ParentAccount.handle(url) { model.open(url) } }
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                model.becameActive()
                model.startPolling()
                if !AppFlavor.isParentApp && model.state.onboarded { LocationReporter.shared.start() }
            case .background:
                // The parent view on the child's phone locks again when the app leaves the screen.
                model.parentUnlocked = false
                model.stopPolling()
                BackgroundRefresh.schedule()
            default:
                break
            }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions _: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.setNotificationCategories(Notifications.categories)
        application.registerForRemoteNotifications()
        BackgroundRefresh.register()
        if AppFlavor.isParentApp { WatchBridge.shared.activate() }
        // Also runs when iOS relaunches the child app in the background for a location change.
        else if AppModel.shared.state.onboarded { LocationReporter.shared.start() }
        return true
    }

    func application(_: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        let token = deviceToken.map { String(format: "%02x", $0) }.joined()
        Task { await SyncService.shared.register(pushToken: token) }
    }

    /// Silent pushes (and the NSE's alert pushes when the app is running) trigger a pull.
    func application(_: UIApplication, didReceiveRemoteNotification _: [AnyHashable: Any]) async -> UIBackgroundFetchResult {
        await AppModel.shared.refresh()
        return .newData
    }

    func userNotificationCenter(_: UNUserNotificationCenter, willPresent _: UNNotification) async -> UNNotificationPresentationOptions {
        await AppModel.shared.refresh()
        return [.banner, .sound, .list]
    }

    /// "Mehet", "+15", "Most nem" from the lock screen, a banner or the watch.
    func userNotificationCenter(_: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        await Notifications.handle(response)
        await AppModel.shared.refresh()
    }
}
