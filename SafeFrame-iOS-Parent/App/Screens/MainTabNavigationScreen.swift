import SafeFrameParentKit
import SwiftUI

/// Welcome → (lock) → the tabs. The forest is drawn by each page itself, behind its own navigation
/// bar, so the system's Liquid Glass bars always have the forest to refract.
///
/// Parent onboarding gates (app-level UX policy, not relay enforcement): a non-demo user who is not
/// signed in with Google sees ParentGoogleRequiredView first; once signed in, QR/PIN pairing
/// (phase .welcome) comes BEFORE the name/profile onboarding, and a paired parent whose profile is
/// not completed sees ParentProfileOnboardingView instead of MainTabs — existing parents do NOT
/// pair again. Explicit demo mode bypasses both gates and stays local.
struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        let account = ParentAccount.shared
        let profile = ParentProfile.shared
        ZStack {
            #if DEBUG
            if let stage = DebugStage.current, stage.isFullScreen { DebugStageView(stage: stage) } else { gates }
            #else
            gates
            #endif
        }
        .background(SfPalette.page)
        .overlay(alignment: .top) { Toast(text: $model.toast) }
        .animation(.smooth(duration: 0.35), value: model.phase)
        .animation(.smooth(duration: 0.3), value: model.locked)
        .animation(.smooth(duration: 0.35), value: account.signedIn)
        .animation(.smooth(duration: 0.35), value: profile.completed)
        .tint(SfPalette.terra)
        .preferredColorScheme(.dark)
        .task { await ScreenshotScroll.run() }
    }

    @ViewBuilder private var gates: some View {
        let account = ParentAccount.shared
        let profile = ParentProfile.shared
        // The lock replaces the app instead of covering it: as an overlay the system tab bar
        // stayed visible and tappable above it (1.4.0 screenshot 60). The tab paths live in
        // AppModel, so unlocking returns to the same page.
        if model.locked {
            UnlockScreen().transition(.opacity.combined(with: .scale(scale: 1.04)))
        } else if model.isDemo {
            switch model.phase {
            case .welcome: WelcomeScreen().transition(.opacity)
            case .ready: MainTabs().transition(.opacity)
            }
        } else if !account.signedIn {
            ParentGoogleRequiredView().transition(.opacity)
        } else {
            switch model.phase {
            case .welcome: WelcomeScreen().transition(.opacity)
            case .ready:
                if profile.completed {
                    MainTabs().transition(.opacity)
                } else {
                    ParentProfileOnboardingView(initialLimits: model.state.limits).transition(.opacity)
                }
            }
        }
    }
}

/// 4.0.0: three tabs (was five). Védelem and Korlátok are pushed pages under Beállítások now
/// (Route.protection / Route.limits); their old launch names still open them there.
enum AppTab: Hashable, CaseIterable {
    case today, location, settings

    init?(launchName: String) {
        switch launchName {
        case "today": self = .today
        case "location": self = .location
        case "settings": self = .settings
        default: return nil
        }
    }
}

/// Every page that is pushed onto a tab's navigation stack.
enum Route: String, Hashable {
    case signals, daySummary, protection, limits, allowedApps, watchedApps, childPhone, pairing, changePin, notifications, connection, account, sosIncidents, dispatcher

    /// Launch names stay valid across the 4.0 IA change: "protection"/"ai" and "limits" open the
    /// page under Beállítások instead of a tab of their own; "sosIncidents" (SOS 2.0) opens the
    /// incident list on Ma. "agreement" never existed as a page.
    init?(launchName: String) {
        if launchName == "ai" { self = .protection }
        else if let route = Route(rawValue: launchName) { self = route }
        else { return nil }
    }

    var tab: AppTab {
        switch self {
        case .signals, .daySummary, .sosIncidents: .today
        case .protection, .limits, .allowedApps, .watchedApps, .childPhone, .pairing, .changePin, .notifications, .connection, .account, .dispatcher: .settings
        }
    }

    /// The path a launch argument or a deep link opens: a page that lives under another page opens
    /// through it, so Back walks down from Beállítások as the user would.
    var launchPath: [Route] {
        switch self {
        case .watchedApps: [.protection, .watchedApps]
        case .allowedApps: [.limits, .allowedApps]
        default: [self]
        }
    }

    @MainActor @ViewBuilder var destination: some View {
        switch self {
        case .signals: SignalsScreen()
        case .daySummary: DaySummaryScreen()
        case .protection: ProtectionScreen()
        case .limits: LimitsScreen()
        case .allowedApps: AllowedAppsScreen()
        case .watchedApps: WatchedAppsScreen()
        case .childPhone: ChildPhoneScreen()
        case .pairing: PairingStatusScreen()
        case .changePin: ChangePinScreen()
        case .notifications: NotificationsScreen()
        case .connection: ConnectionScreen()
        case .account: AccountScreen()
        case .sosIncidents: SosIncidentsScreen()
        case .dispatcher: DispatcherSettingsScreen()
        }
    }
}

/// The native tab bar (Liquid Glass on iOS 26), one navigation stack per tab. The tab bar shrinks
/// while scrolling down and comes back on the way up. 4.0.0: Ma · Térkép · Beállítások.
struct MainTabs: View {
    @Environment(AppModel.self) private var model
    @Namespace private var zoom

    var body: some View {
        @Bindable var model = model
        let s = model.state
        let unread = s.unreadSignals()
        let attention = s.childNeedsAttentionCount
        TabView(selection: $model.tab) {
            Tab("Ma", systemImage: "sun.max", value: AppTab.today) {
                NavigationStack(path: $model.todayPath) {
                    // 2.0: the day summary and the signals open by zooming out of their cards.
                    TodayScreen().navigationDestination(for: Route.self) { route in
                        route.destination.sfZoomDestination(route, [.daySummary, .signals].contains(route) ? zoom : nil)
                    }
                }
            }
            .badge(model.tab == .today ? 0 : unread)

            Tab("Térkép", systemImage: "map", value: AppTab.location) {
                NavigationStack(path: $model.locationPath) {
                    LocationScreen().navigationDestination(for: Route.self) { $0.destination }
                }
            }

            Tab("Beállítások", systemImage: "gearshape", value: AppTab.settings) {
                NavigationStack(path: $model.settingsPath) {
                    SettingsScreen().navigationDestination(for: Route.self) { $0.destination }
                }
            }
            .badge(attention)
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .environment(\.sfZoomNamespace, zoom)
        // 1.5.0: another child, from Settings or a pairing link opened from the camera app.
        .fullScreenCover(isPresented: $model.addingChild) { PairingView() }
        .onChange(of: model.pendingInvite) { _, invite in if invite != nil, model.canAddChild { model.addingChild = true } }
        // 4.1.0 dispatcher demo: a safeframe://dispatcher link → child pick + confirmation sheet.
        .sheet(item: $model.pendingDispatcherInvite) { invite in DispatcherInviteSheet(invite: invite, fixedFamilyId: nil) }
        .onChange(of: model.tab) { _, _ in Haptics.selection() }
        .onChange(of: model.openRequestId) { _, id in if id != nil { model.tab = .today; model.todayPath = [] } }
        // 4.0 SOS 2.0: a notification tapped → open the SOS list on the Today tab.
        .onChange(of: model.openSosIncidentId) { _, id in
            if id != nil { model.tab = .today; model.todayPath = [.sosIncidents] }
        }
    }
}

/// One-line confirmation after an action: a glass capsule under the Dynamic Island that slides in,
/// stays 2.6 s and leaves. VoiceOver reads it as an announcement.
struct Toast: View {
    @Binding var text: String?
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        Group {
            if let text {
                Label(text, systemImage: "checkmark.circle.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(SfPalette.ink)
                    .symbolRenderingMode(.hierarchical)
                    .multilineTextAlignment(.leading)
                    .padding(.horizontal, 18).padding(.vertical, 12)
                    .glassEffect(.regular.tint(SfPalette.deep.opacity(0.5)), in: Capsule())
                    .padding(.horizontal, 24)
                    .padding(.top, 6)
                    .transition(reduce ? .opacity : .move(edge: .top).combined(with: .opacity))
                    .onAppear { UIAccessibility.post(notification: .announcement, argument: text) }
                    .task(id: text) {
                        try? await Task.sleep(nanoseconds: 2_600_000_000)
                        withAnimation(.smooth) { self.text = nil }
                    }
                    .onTapGesture { withAnimation(.smooth) { self.text = nil } }
            }
        }
        .animation(reduce ? .easeOut(duration: 0.15) : SfEase.arrive, value: text)
    }
}

/// 2.0: the namespace for zoom transitions from a card on a tab's root page to the page it opens.
private struct SfZoomNamespaceKey: EnvironmentKey { static let defaultValue: Namespace.ID? = nil }

extension EnvironmentValues {
    var sfZoomNamespace: Namespace.ID? {
        get { self[SfZoomNamespaceKey.self] }
        set { self[SfZoomNamespaceKey.self] = newValue }
    }
}

extension View {
    /// The card a page zooms out of (no-op without a namespace).
    @ViewBuilder func sfZoomSource(_ route: Route, _ ns: Namespace.ID?) -> some View {
        if let ns { matchedTransitionSource(id: route, in: ns) { $0.clipShape(RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous)) } } else { self }
    }

    /// The page that zooms out of its card (the system's zoom; it respects Reduce Motion itself).
    @ViewBuilder func sfZoomDestination(_ route: Route, _ ns: Namespace.ID?) -> some View {
        if let ns { navigationTransition(.zoom(sourceID: route, in: ns)) } else { self }
    }
}
