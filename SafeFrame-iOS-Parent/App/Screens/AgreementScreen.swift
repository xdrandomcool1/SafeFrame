import SafeFrameParentKit
import SwiftUI

/// "Megállapodás" (Android AgreementScreen): the parent writes the rules, both accept. Any edit
/// clears both acceptances, so nobody is held to rules they did not see.
struct AgreementScreen: View {
    @Environment(AppModel.self) private var model
    @State private var editing: Int?   // -1 = new rule

    var body: some View {
        let a = model.state.agreement
        Page(title: "Megállapodás", subtitle: "Közösen írjátok meg, és mindketten elfogadjátok") {
            InsetGroup(header: "Szabályok", footer: "Ha módosítasz egy szabályt, mindkettőtöknek újra el kell fogadnia.") {
                ForEach(Array(a.rules.enumerated()), id: \.offset) { pair in
                    if pair.offset > 0 { RowDivider(inset: false) }
                    GroupRow("\(pair.offset + 1). \(pair.element)", action: { editing = pair.offset })
                }
                if a.rules.count < Agreement.maxRules {
                    if !a.rules.isEmpty { RowDivider(inset: false) }
                    GroupRow("Szabály hozzáadása", glyph: .symbol("plus"), titleColor: SfPalette.primary, action: { editing = -1 })
                }
            }
            InsetGroup(header: "Elfogadás") {
                confirmRow("Szülő", a.parentConfirmedAt)
                RowDivider()
                confirmRow("Gyerek", a.childConfirmedAt)
            }
            if a.parentConfirmedAt == nil && !a.rules.isEmpty {
                PrimaryButton(title: "Elfogadom szülőként") { model.confirmAgreement() }
                Spacer().frame(height: 12)
            }
            if a.isConfirmedByBoth {
                Text("Mindketten elfogadtátok. Bármikor újra leülhettek módosítani.").font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
            }
        }
        .sheet(item: Binding(get: { editing.map(RuleIndex.init) }, set: { editing = $0?.index })) { box in
            RuleEditor(index: box.index)
        }
    }

    private func confirmRow(_ who: String, _ at: Int64?) -> some View {
        GroupRow(who, subtitle: at.map { "Elfogadta: \(Fmt.date($0))" } ?? "Még nem fogadta el",
                 glyph: .symbol(at != nil ? "checkmark.circle" : "clock"), iconTint: at != nil ? SfPalette.positive : nil)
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

    var body: some View {
        let rules = model.state.agreement.rules
        let isNew = index < 0 || index >= rules.count
        let suggestions = Labels.agreementSuggestions.filter { s in !rules.contains { $0.caseInsensitiveCompare(s) == .orderedSame } }
        SfSheet {
            Text(isNew ? "Szabály hozzáadása" : "Szabály módosítása").font(SfFont.serif(24)).foregroundStyle(SfPalette.ink)
            Spacer().frame(height: 16)
            TextField("", text: $text, prompt: Text("Például: Vacsoránál nincs telefon").foregroundStyle(SfPalette.muted), axis: .vertical)
                .lineLimit(2...5)
                .font(SfFont.bodyLarge)
                .foregroundStyle(SfPalette.ink)
                .padding(16)
                .background(SfPalette.card, in: RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous).strokeBorder(SfPalette.ink.opacity(0.16), lineWidth: 1) }
                .onChange(of: text) { _, t in if t.count > Agreement.maxRuleChars { text = String(t.prefix(Agreement.maxRuleChars)) } }
            Text("\(text.count) / \(Agreement.maxRuleChars)").font(SfFont.labelSmall).foregroundStyle(SfPalette.muted).padding(.top, 6)
            if isNew && !suggestions.isEmpty {
                Spacer().frame(height: 12)
                Text("Ötletek").font(SfFont.labelMedium).foregroundStyle(SfPalette.ink2)
                Spacer().frame(height: 8)
                FlowLayout {
                    ForEach(Array(suggestions.prefix(4)), id: \.self) { s in GlassChip(title: s, selected: text == s) { text = s } }
                }
            }
            Spacer().frame(height: 24)
            PrimaryButton(title: "Mentés", enabled: !text.trimmingCharacters(in: .whitespaces).isEmpty) {
                var r = rules
                let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
                if isNew { r.append(t) } else { r[index] = t }
                model.updateAgreement(Agreement(rules: r))
                dismiss()
            }
            Spacer().frame(height: 8)
            if isNew {
                SecondaryButton(title: "Mégse", color: SfPalette.ink2) { dismiss() }
            } else {
                SecondaryButton(title: "Törlés", color: SfPalette.negative) {
                    var r = rules
                    r.remove(at: index)
                    model.updateAgreement(Agreement(rules: r))
                    dismiss()
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear { if !isNew { text = rules[index] } }
    }
}
