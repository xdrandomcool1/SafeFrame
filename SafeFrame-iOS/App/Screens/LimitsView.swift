import FamilyControls
import SafeFrameKit
import SwiftUI

/// Figma 8:2 "iOS · Szülő · Korlátok".
struct LimitsView: View {
    @EnvironmentObject private var model: AppModel
    @State private var editing: DowntimeEdge?
    @State private var picker: PickerKind?
    @State private var selections = ScreenTimeSelections.load()

    enum DowntimeEdge: Identifiable { case start, end; var id: Self { self } }
    enum PickerKind: Identifiable { case allowed, blocked, tracked; var id: Self { self } }

    var body: some View {
        let limits = model.state.limits
        Page(aurora: .limits) {
            LargeTitle(title: L("Korlátok"))

            DailyLimitCard(limit: limits.dailyLimitMinutes, week: model.usage.week + [model.usage.usedMinutes]) { new in
                var l = limits
                l.dailyLimitMinutes = new
                model.setLimits(l)
            }

            ListGroup {
                ListRow(title: L("Pihenőidő"), icon: "moon", iconColor: SF.lilac, trailing: {
                    Toggle("", isOn: Binding(get: { limits.downtime.enabled }, set: { on in
                        var l = limits
                        l.downtime.enabled = on
                        model.setLimits(l)
                    }))
                    .labelsHidden()
                    .tint(SF.mint)
                })
                RowSeparator()
                ListRow(title: L("Kezdete"), icon: "clock", iconColor: SF.periwinkle, value: Fmt.clock(limits.downtime.startMinute),
                        chevron: true, action: { editing = .start })
                RowSeparator()
                ListRow(title: L("Vége"), icon: "sun", iconColor: SF.sunset, value: Fmt.clock(limits.downtime.endMinute),
                        chevron: true, action: { editing = .end })
            }

            if model.state.role == .child {
                if model.screenTime == .approved {
                    ListGroup {
                        ListRow(title: L("Mindig engedélyezett"), icon: "check", iconColor: SF.mint,
                                value: LF("%d app", selections.alwaysAllowed.applicationTokens.count), chevron: true,
                                action: { picker = .allowed })
                        RowSeparator()
                        ListRow(title: L("Letiltott kategóriák"), icon: "game", iconColor: SF.rose,
                                value: selections.blocked.categoryTokens.isEmpty ? L("nincs") : LF("%d", selections.blocked.categoryTokens.count),
                                chevron: true, action: { picker = .blocked })
                        RowSeparator()
                        ListRow(title: L("Ebbe számít bele"), icon: "play", iconColor: SF.sunset,
                                value: selections.tracked.categoryTokens.isEmpty ? L("válassz") : L("kiválasztva"), chevron: true,
                                action: { picker = .tracked })
                    }
                } else {
                    ScreenTimePendingCard()
                }
            } else {
                Text(L("Az appok listáját a gyerek telefonján, Szülői módban állíthatod be: az appok azonosítói nem hagyják el azt a telefont."))
                    .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 4)
            }
        }
        .sheet(item: $editing) { edge in
            DowntimePicker(minute: edge == .start ? limits.downtime.startMinute : limits.downtime.endMinute,
                           title: edge == .start ? L("Kezdete") : L("Vége")) { m in
                var l = limits
                if edge == .start { l.downtime.startMinute = m } else { l.downtime.endMinute = m }
                model.setLimits(l)
            }
        }
        .familyActivityPicker(isPresented: Binding(get: { picker != nil }, set: { if !$0 { picker = nil } }),
                              selection: pickerBinding)
    }

    private var pickerBinding: Binding<FamilyActivitySelection> {
        Binding(
            get: {
                switch picker {
                case .allowed: selections.alwaysAllowed
                case .blocked: selections.blocked
                default: selections.tracked
                }
            },
            set: { new in
                switch picker {
                case .allowed: selections.alwaysAllowed = new
                case .blocked: selections.blocked = new
                default: selections.tracked = new
                }
                selections.save()
                ActivitySchedules.start(limits: model.state.limits)
                ShieldPolicy.apply(state: model.state, usage: model.usage)
            })
    }
}

/// "Napi időkeret / 2 óra" with − / + (15-minute steps) and the week bars.
struct DailyLimitCard: View {
    let limit: Int
    /// Last 7 days including today (today last).
    let week: [Int]
    let change: (Int) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(L("Napi időkeret")).font(.system(size: 15, weight: .semibold)).foregroundStyle(SF.text70)
                    Text(limit == 0 ? L("Nincs") : Fmt.minutes(limit)).font(SFFont.numeral(40)).tracking(-1).foregroundStyle(.white)
                        .contentTransition(.numericText())
                }
                Spacer()
                HStack(spacing: 10) {
                    CircleButton(icon: "minus", size: 46, label: L("Kevesebb"), enabled: limit > 0) { change(max(0, limit - 15)) }
                    CircleButton(icon: "plus", size: 46, label: L("Több"), enabled: limit < 12 * 60) { change(limit + 15) }
                }
            }
            WeekBars(minutes: Array(week.suffix(7)))
        }
        .padding(20)
        .sfCard(RoundedRectangle(cornerRadius: 32, style: .continuous), fill: 0.12)
        .animation(.snappy, value: limit)
    }
}

/// Seven bars (30 wide, r10, max 70 tall); today Mint→Blue.
struct WeekBars: View {
    let minutes: [Int]

    var body: some View {
        let letters = weekdayLetters()
        let maxValue = max(minutes.max() ?? 1, 1)
        HStack(alignment: .bottom, spacing: 10) {
            ForEach(Array(minutes.enumerated()), id: \.offset) { i, m in
                VStack(spacing: 6) {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(i == minutes.count - 1 ? AnyShapeStyle(SF.time) : AnyShapeStyle(Color.white.opacity(0.2)))
                        .frame(width: 30, height: max(12, 70 * CGFloat(m) / CGFloat(maxValue)))
                    Text(letters[i]).font(.system(size: 11, weight: .semibold)).foregroundStyle(SF.text60)
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(letters[i]): \(Fmt.minutes(m))")
            }
        }
    }

    /// Short weekday letters for the last seven days, today last.
    private func weekdayLetters() -> [String] {
        let cal = Calendar.current
        let symbols = cal.veryShortStandaloneWeekdaySymbols // Sunday first; Hungarian: V H K Sz Cs P Sz
        return (0..<7).reversed().map { back in
            let d = cal.date(byAdding: .day, value: -back, to: Date()) ?? Date()
            return symbols[cal.component(.weekday, from: d) - 1]
        }
    }
}

struct DowntimePicker: View {
    let minute: Int
    let title: String
    let save: (Int) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var date = Date()

    var body: some View {
        NavigationStack {
            DatePicker(title, selection: $date, displayedComponents: .hourAndMinute)
                .datePickerStyle(.wheel)
                .labelsHidden()
                .padding()
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button(L("Mégse")) { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(L("Kész")) {
                            let c = Calendar.current.dateComponents([.hour, .minute], from: date)
                            save((c.hour ?? 0) * 60 + (c.minute ?? 0))
                            dismiss()
                        }
                    }
                }
        }
        .presentationDetents([.height(320)])
        .onAppear {
            date = Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: Date()) ?? Date()
        }
    }
}

/// FamilyControls not authorized (or the entitlement is still waiting for Apple).
struct ScreenTimePendingCard: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(model.screenTime == .entitlementPending ? L("Appzárolás: ebben a telepítésben nem érhető el") : L("Képernyőidő-hozzáférés kell"))
                .font(SFFont.rowTitle).foregroundStyle(.white)
            Text(model.screenTime == .entitlementPending
                 ? L("Az appok zárolásához az Apple Family Controls jogosultsága kell, ami csak fizetős fejlesztői fiókkal érhető el. Ebben a változatban a korlátok, kérések, jelzések és a helyzet működnek, az appok zárolása nem.")
                 : L("Ezzel tudja a SafeFrame betartatni a korlátokat ezen a telefonon."))
                .font(SFFont.footnote).foregroundStyle(SF.text62)
            if model.screenTime != .entitlementPending {
                CapsuleButton(title: L("Engedélyezés")) { Task { await model.requestScreenTime() } }
            }
        }
        .padding(16)
        .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: 0.11)
    }
}
