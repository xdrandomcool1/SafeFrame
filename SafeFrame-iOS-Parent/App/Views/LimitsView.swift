import SafeFrameParentKit
import SwiftUI

/// "Korlátok": daily and weekend limit, bedtime, school time, blocked app categories. Edits are
/// collected in a draft and sent together with "Küldés", so a slider drag is one message.
struct LimitsView: View {
    @Environment(AppModel.self) private var model
    @State private var draft = Limits()
    @State private var loaded = false

    private var dirty: Bool { loaded && draft != model.state.limits }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("Napi korlát", isOn: Binding(get: { draft.dailyLimitMinutes > 0 }, set: { draft.dailyLimitMinutes = $0 ? 120 : 0 }))
                    if draft.dailyLimitMinutes > 0 {
                        minutesStepper("Hétköznap", $draft.dailyLimitMinutes)
                    }
                    Toggle("Külön hétvégi korlát", isOn: Binding(
                        get: { draft.weekendLimitMinutes != Limits.sameAsWeekday },
                        set: { draft.weekendLimitMinutes = $0 ? max(draft.dailyLimitMinutes, 60) + 60 : Limits.sameAsWeekday }))
                    if draft.weekendLimitMinutes != Limits.sameAsWeekday {
                        minutesStepper("Szombat, vasárnap", $draft.weekendLimitMinutes)
                    }
                } header: {
                    SectionTitle(text: "Képernyőidő", systemImage: "hourglass")
                } footer: {
                    Text("A korlátot \(model.childName) telefonja tartatja be, akkor is, ha nincs internet.")
                }

                Section {
                    Toggle("Alvásidő", isOn: $draft.downtime.enabled)
                    if draft.downtime.enabled {
                        MinuteOfDayPicker(title: "Kezdete", minute: $draft.downtime.startMinute)
                        MinuteOfDayPicker(title: "Vége", minute: $draft.downtime.endMinute)
                        Toggle("Péntek és szombat éjjel is", isOn: $draft.downtimeWeekends)
                    }
                } header: {
                    SectionTitle(text: "Alvásidő", systemImage: "moon")
                } footer: {
                    Text("Alvásidőben csak a mindig engedélyezett appok nyílnak meg.")
                }

                Section {
                    Toggle("Iskolaidő hétköznap", isOn: $draft.school.enabled)
                    if draft.school.enabled {
                        MinuteOfDayPicker(title: "Kezdete", minute: $draft.school.startMinute)
                        MinuteOfDayPicker(title: "Vége", minute: $draft.school.endMinute)
                        categoryToggles($draft.schoolBlocked)
                    }
                } header: {
                    SectionTitle(text: "Iskolaidő", systemImage: "graduationcap")
                } footer: {
                    Text("Hétfőtől péntekig a kiválasztott kategóriák szünetelnek. Hétvégén soha.")
                }

                Section {
                    categoryToggles($draft.blockedCategories)
                } header: {
                    SectionTitle(text: "Mindig tiltott kategóriák", systemImage: "nosign")
                }
            }
            .navigationTitle("Korlátok")
            .toolbar {
                if dirty {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Elvetés") { draft = model.state.limits }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Küldés") {
                            model.updateLimits(draft)
                            model.toast = "Korlátok elküldve \(model.childName) telefonjára"
                        }
                        .buttonStyle(.glassProminent)
                    }
                }
            }
            .onAppear {
                if !loaded { draft = model.state.limits; loaded = true }
            }
            .onChange(of: model.state.limits) { old, new in
                // The child's heartbeat updates the daily limit; keep the draft in step when untouched.
                if draft == old { draft = new }
            }
        }
    }

    private func minutesStepper(_ title: String, _ value: Binding<Int>) -> some View {
        Stepper(value: value, in: 15...Limits.maxLimitMinutes, step: 15) {
            LabeledContent(title, value: Fmt.minutes(value.wrappedValue))
        }
    }

    @ViewBuilder
    private func categoryToggles(_ set: Binding<Set<AppCategory>>) -> some View {
        ForEach(AppCategory.allCases, id: \.self) { c in
            Toggle(isOn: Binding(
                get: { set.wrappedValue.contains(c) },
                set: { on in if on { set.wrappedValue.insert(c) } else { set.wrappedValue.remove(c) } })) {
                Label(Labels.category(c), systemImage: Labels.categoryIcon(c))
            }
        }
    }
}
