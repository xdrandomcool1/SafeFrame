import SafeFrameParentKit
import SwiftUI

/// Answer a time request with a different amount than asked.
struct RequestSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let request: TimeRequest
    @State private var minutes: Int

    init(request: TimeRequest) {
        self.request = request
        _minutes = State(initialValue: request.minutes)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("Kért idő", value: Fmt.minutes(request.minutes))
                    if let r = request.reason { LabeledContent("Indok", value: Labels.reason(r)) }
                    LabeledContent("Kérte", value: Fmt.relative(request.requestedAt))
                }
                Section("Ennyit adok") {
                    Stepper(value: $minutes, in: TimeRequest.minMinutes...TimeRequest.maxMinutes, step: TimeRequest.stepMinutes) {
                        Text(Fmt.minutes(minutes)).font(.title3.weight(.semibold)).contentTransition(.numericText())
                    }
                    HStack {
                        ForEach([10, 15, 30, 60], id: \.self) { m in
                            Button("\(m)") { minutes = m }
                                .buttonStyle(.bordered)
                                .tint(minutes == m ? Brand.accent : .secondary)
                        }
                    }
                }
            }
            .navigationTitle("\(model.childName) kérése")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Most nem", role: .destructive) { model.answer(request.id, approve: false); dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Mehet: \(minutes) perc") { model.answer(request.id, approve: true, minutes: minutes); dismiss() }
                        .buttonStyle(.glassProminent)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

struct SignalsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var seenAt: Int64 = 0

    var body: some View {
        NavigationStack {
            List {
                let week = WeeklySummary.of(week: model.state.child.week, signals: model.state.signals, now: model.now)
                Section("A héten") {
                    LabeledContent("Képernyőidő összesen", value: Fmt.minutes(week.totalMinutes))
                    LabeledContent("Eltakart képek", value: "\(week.coveredImages)")
                    ForEach(week.signals.sorted { $0.value > $1.value }, id: \.key) { pair in
                        LabeledContent(Labels.signal(pair.key), value: "\(pair.value)")
                    }
                }
                Section {
                    if model.state.signals.isEmpty {
                        Text("Még nincs jelzés.").foregroundStyle(.secondary)
                    }
                    ForEach(model.state.signals) { s in SignalRow(signal: s, isNew: s.atMillis > seenAt) }
                } header: {
                    Text("Összes jelzés")
                } footer: {
                    Text("A szülő csak a kategóriát, az időt és a súlyosságot látja. Az üzenetek és a képek a gyerek telefonján maradnak.")
                }
            }
            .navigationTitle("Jelzések")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Kész") { dismiss() } }
            }
        }
        .onAppear {
            seenAt = model.state.signalsSeenAt
            model.markSignalsSeen()
        }
    }
}

struct AgreementView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var rules: [String] = []
    @State private var newRule = ""

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(rules.indices, id: \.self) { i in
                        TextField("Szabály", text: $rules[i], axis: .vertical)
                    }
                    .onDelete { rules.remove(atOffsets: $0) }
                    .onMove { rules.move(fromOffsets: $0, toOffset: $1) }
                    HStack {
                        TextField("Új szabály…", text: $newRule)
                            .onSubmit(add)
                        Button("Hozzáadás", systemImage: "plus.circle.fill", action: add)
                            .labelStyle(.iconOnly)
                            .disabled(newRule.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                } footer: {
                    Text("Legfeljebb \(Agreement.maxRules) szabály, egyenként \(Agreement.maxRuleChars) karakter. A gyerek a saját telefonján fogadja el.")
                }
                Section("Elfogadás") {
                    LabeledContent("Szülő", value: model.state.agreement.parentConfirmedAt.map { Fmt.dayTime($0) } ?? "még nem")
                    LabeledContent(model.childName, value: model.state.agreement.childConfirmedAt.map { Fmt.dayTime($0) } ?? "még nem")
                    Button("Elfogadom", systemImage: "checkmark.seal") { save(confirm: true) }
                }
            }
            .navigationTitle("Megállapodás")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Mégse") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Küldés") { save(confirm: false); dismiss() }.buttonStyle(.glassProminent)
                }
            }
        }
        .onAppear { rules = model.state.agreement.rules }
    }

    private func add() {
        let t = newRule.trimmingCharacters(in: .whitespaces)
        guard !t.isEmpty, rules.count < Agreement.maxRules else { return }
        rules.append(t)
        newRule = ""
    }

    private func save(confirm: Bool) {
        var a = model.state.agreement
        let changed = a.rules != rules
        a.rules = rules
        if changed { a.childConfirmedAt = nil } // new rules: the child accepts them again
        if confirm || changed { a.parentConfirmedAt = model.now }
        model.updateAgreement(a)
    }
}
