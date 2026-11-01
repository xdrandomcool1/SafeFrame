import AppIntents

/// Siri / Shortcuts entry points (app target only).
struct SafeFrameShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: PlusFifteenIntent(), phrases: ["\(.applicationName) plusz tizenöt perc"],
                    shortTitle: "+15 perc", systemImageName: "plus.circle")
    }
}
