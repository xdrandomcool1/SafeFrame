import SafeFrameKit
import SwiftUI

struct RootView: View {
    @EnvironmentObject private var model: AppModel
    @AppStorage("child_setup_done") private var childSetupDone = false

    var body: some View {
        Group {
            if !model.state.onboarded {
                OnboardingView()
            } else if !model.paired {
                // Nothing to show, change or request before the two phones are paired.
                if model.state.role == .parent { ParentPairingView(closable: false) } else { ChildPairingView(closable: false) }
            } else if model.state.role == .child && !childSetupDone {
                ChildSetupView()
            } else if model.isParentView {
                MainTabs(tabs: [.today, .location, .limits, .agreement, .settings])
            } else {
                MainTabs(tabs: [.today, .agreement, .transparency])
            }
        }
        .animation(.smooth(duration: 0.25), value: model.isParentView)
        .animation(.smooth(duration: 0.25), value: model.paired)
    }
}

enum AppTab: Hashable {
    case today, location, limits, agreement, settings, transparency

    var title: String {
        switch self {
        case .today: L("Ma")
        case .location: L("Hol van?")
        case .limits: L("Korlátok")
        case .agreement: L("Megállapodás")
        case .settings: L("Beállítások")
        case .transparency: L("Mit lát?")
        }
    }

    var icon: String {
        switch self {
        case .today: "sun"
        case .location: "pin"
        case .limits: "hourglass"
        case .agreement: "doc"
        case .settings: "gear"
        case .transparency: "eye"
        }
    }
}

/// iOS 26: the system TabView, which is the floating Liquid Glass bar from the Figma frames.
/// iOS 17–25: the same bar drawn by `FloatingTabBar` over a material fallback.
struct MainTabs: View {
    let tabs: [AppTab]
    @EnvironmentObject private var model: AppModel
    @State private var selection: AppTab = .today

    var body: some View {
        Group {
            if #available(iOS 26.0, *) {
                TabView(selection: $selection) {
                    ForEach(tabs, id: \.self) { tab in
                        Tab(tab.title, image: "sf.\(tab.icon).22", value: tab) { screen(tab) }
                    }
                }
                .tint(SF.tabSelected)
            } else {
                ZStack(alignment: .bottom) {
                    screen(selection)
                    FloatingTabBar(items: tabs.map { .init(tab: $0, title: $0.title, icon: $0.icon) }, selection: $selection)
                        .padding(.horizontal, 15)
                        .padding(.bottom, 8)
                }
                .ignoresSafeArea(.keyboard)
            }
        }
        .onChange(of: tabs) { _, new in if !new.contains(selection) { selection = .today } }
        .sensoryFeedback(.selection, trigger: selection)
        .sheet(isPresented: $model.showRequestSheet) { RequestTimeSheet() }
    }

    @ViewBuilder
    private func screen(_ tab: AppTab) -> some View {
        switch tab {
        case .today: if model.isParentView { ParentTodayView() } else { ChildTodayView() }
        case .location: LocationView()
        case .limits: LimitsView()
        case .agreement: AgreementView()
        case .settings: SettingsView()
        case .transparency: TransparencyView()
        }
    }
}

/// Scrolling page on the aurora: 16 pt gutters, a large title, content gap 14 (parent) / 18 (child).
struct Page<Content: View>: View {
    let aurora: Aurora
    var spacing: CGFloat = 14
    @ViewBuilder var content: Content

    var body: some View {
        ZStack {
            AuroraBackground(kind: aurora)
            ScrollView {
                VStack(alignment: .leading, spacing: spacing) { content }
                    .padding(.horizontal, SF.gutter)
                    .padding(.top, 8)
                    .padding(.bottom, 110)
                    .frame(maxWidth: 640)
                    .frame(maxWidth: .infinity)
            }
            .scrollIndicators(.hidden)
        }
    }
}
