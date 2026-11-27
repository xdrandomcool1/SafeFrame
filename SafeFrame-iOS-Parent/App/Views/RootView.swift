import SafeFrameParentKit
import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        ZStack {
            switch model.phase {
            case .welcome:
                WelcomeView()
                    .transition(.opacity)
            case .ready:
                MainTabs()
                    .transition(.opacity)
            }
            if model.locked {
                LockView()
                    .transition(.opacity)
                    .zIndex(1)
            }
        }
        .animation(.smooth, value: model.phase)
        .animation(.smooth, value: model.locked)
        .toast($model.toast)
        .tint(Brand.accent)
    }
}

enum AppTab: Hashable { case today, map, limits, protection, settings }

struct MainTabs: View {
    @Environment(AppModel.self) private var model
    @State private var tab: AppTab = .today

    var body: some View {
        TabView(selection: $tab) {
            Tab("Ma", systemImage: "sun.max", value: AppTab.today) {
                TodayView()
            }
            .badge(model.state.unreadSignals() + (model.state.openRequest(now: model.now) == nil ? 0 : 1))

            Tab("Hol van?", systemImage: "location", value: AppTab.map) {
                LocationView()
            }

            Tab("Korlátok", systemImage: "hourglass", value: AppTab.limits) {
                LimitsView()
            }

            Tab("Védelem", systemImage: "checkmark.shield", value: AppTab.protection) {
                ProtectionView()
            }

            Tab("Beállítások", systemImage: "gearshape", value: AppTab.settings) {
                SettingsView()
            }
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .onChange(of: model.openRequestId) { _, id in if id != nil { tab = .today } }
    }
}
