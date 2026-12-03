import SafeFrameParentKit
import SwiftUI

/// "Családi megállapodás": the parent writes the rules, both accept. Any edit clears both
/// acceptances, so nobody is held to rules they did not see.
struct AgreementScreen: View {
    @Environment(AppModel.self) private var model
    @State private var editing: RuleIndex?

    var body: some View {
        let a = model.state.agreement
        List {
            Section {
                if a.rules.isEmpty {
                    Text("Még nincs szabály. Írjátok le együtt, mire figyeltek: vacsoránál nincs telefon, lefekvés előtt leteszitek.")
                        .font(.subheadline).foregroundStyle(SfPalette.ink2)
                }
                ForEach(Array(a.rules.enumerated()), id: \.offset) { pair in
                    Button { editing = RuleIndex(index: pair.offset) } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 12) {
                            Text("\(pair.offset + 1).").sfNumeral(18, relativeTo: .body).foregroundStyle(SfPalette.terra)
                                .frame(minWidth: 22, alignment: .trailing)
                            Text(pair.element).foregroundStyle(SfPalette.ink).multilineTextAlignment(.leading)
                        }
                        .contentShape(.rect)
                    }
                    .swipeActions {
                        Button("Törlés", systemImage: "trash", role: .destructive) {
                            var r = a.rules
                            r.remove(at: pair.offset)
                            model.updateAgreement(Agreement(rules: r))
                        }
                    }
                }
                if a.rules.count < Agreement.maxRules {
                    Button { editing = RuleIndex(index: -1) } label: {
                        RowLabel(title: "Szabály hozzáadása", symbol: "plus", tint: SfPalette.terra, titleColor: SfPalette.terra)
                    }
                }
            } header: {
                SfHeader("Szabályok")
            } footer: {
                SfFooter("Ha módosítasz egy szabályt, mindkettőtöknek újra el kell fogadnia.")
            }
            .sfRows()

            Section {
                confirmRow("Szülő", a.parentConfirmedAt)
                confirmRow("Gyerek", a.childConfirmedAt)
            } header: {
                SfHeader("Elfogadás")
            } footer: {
                if a.isConfirmedByBoth { SfFooter("Mindketten elfogadtátok. Bármikor újra leülhettek módosítani.") }
            }
            .sfRows()
        }
        .sfPageBackground(branch: false)
        .navigationTitle("Megállapodás")
        // A bar, not an inset: the list gets the system's scroll edge effect behind the button.
        .safeAreaBar(edge: .bottom) {
            if a.parentConfirmedAt == nil && !a.rules.isEmpty {
                PrimaryButton(title: "Elfogadom szülőként", symbol: "signature") { model.confirmAgreement() }
                    .environment(\.sfButtonSurface, .bar)
                    .padding(.horizontal, 20)
                    .padding(.bottom, 8)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(SfEase.arrive, value: a.parentConfirmedAt == nil)
        .sheet(item: $editing) { box in RuleEditor(index: box.index) }
    }

    private func confirmRow(_ who: String, _ at: Int64?) -> some View {
        LabeledContent {
            Text(at.map { Fmt.date($0) } ?? "Még nem").foregroundStyle(at != nil ? SfPalette.positive : SfPalette.ink2)
        } label: {
            RowLabel(title: who, symbol: at != nil ? "checkmark.seal.fill" : "clock", tint: at != nil ? SfPalette.positive : SfPalette.ink2)
        }
        .accessibilityElement(children: .combine)
    }
}

private struct RuleIndex: Identifiable {
    let index: Int
    var id: Int { index }
}

private struct RuleEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let index: Int
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        let rules = model.state.agreement.rules
        let isNew = index < 0 || index >= rules.count
        let suggestions = Labels.agreementSuggestions.filter { s in !rules.contains { $0.caseInsensitiveCompare(s) == .orderedSame } }
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        NavigationStack {
            List {
                Section {
                    TextField("Például: Vacsoránál nincs telefon.", text: $text, axis: .vertical)
                        .lineLimit(2...5)
                        .focused($focused)
                        .onChange(of: text) { _, t in if t.count > Agreement.maxRuleChars { text = String(t.prefix(Agreement.maxRuleChars)) } }
                } footer: {
                    Text("\(text.count) / \(Agreement.maxRuleChars)").font(.caption).foregroundStyle(SfPalette.muted).monospacedDigit()
                }
                .listRowBackground(Color.white.opacity(0.06))
                if isNew && !suggestions.isEmpty {
                    Section {
                        ForEach(Array(suggestions.prefix(4)), id: \.self) { s in
                            Button { Haptics.selection(); text = s } label: {
                                Label(s, systemImage: "lightbulb").foregroundStyle(SfPalette.ink)
                            }
                        }
                    } header: {
                        SfHeader("Ötletek")
                    }
                    .listRowBackground(Color.white.opacity(0.06))
                }
                if !isNew {
                    Section {
                        Button("Szabály törlése", systemImage: "trash", role: .destructive) {
                            var r = rules
                            r.remove(at: index)
                            model.updateAgreement(Agreement(rules: r))
                            dismiss()
                        }
                    }
                    .listRowBackground(Color.white.opacity(0.06))
                }
            }
            .scrollContentBackground(.hidden)
            .navigationTitle(isNew ? "Új szabály" : "Szabály módosítása")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Mégse", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Mentés", systemImage: "checkmark") {
                        var r = rules
                        if isNew { r.append(clean) } else { r[index] = clean }
                        model.updateAgreement(Agreement(rules: r))
                        dismiss()
                    }
                    .disabled(clean.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            if !isNew { text = rules[index] }
            focused = true
        }
    }
}
