import SafeFrameKit
import SwiftUI

/// "Megállapodás": rules written together, confirmed by both. Editing resets both confirmations.
struct AgreementView: View {
    @EnvironmentObject private var model: AppModel
    @State private var adding = false
    @State private var draft = ""

    var body: some View {
        let agreement = model.state.agreement
        Page(aurora: model.isParentView ? .parent : .child) {
            LargeTitle(title: L("Megállapodás"))
            Text(L("Közösen írjátok meg, és mindketten elfogadjátok.")).font(SFFont.body).foregroundStyle(SF.text75)

            ListGroup {
                ForEach(Array(agreement.rules.enumerated()), id: \.offset) { i, rule in
                    if i > 0 { RowSeparator() }
                    HStack(alignment: .top, spacing: 12) {
                        Text("\(i + 1).").font(SFFont.rowTitle).foregroundStyle(SF.periwinkle)
                        Text(rule).font(SFFont.rowTitle).foregroundStyle(.white).frame(maxWidth: .infinity, alignment: .leading)
                        if model.isParentView {
                            Button { remove(i) } label: { SFIcon(name: "x", size: 16).foregroundStyle(SF.text60) }
                                .buttonStyle(.plain)
                                .accessibilityLabel(L("Szabály törlése"))
                        }
                    }
                    .padding(.vertical, 12)
                }
                if model.isParentView {
                    if !agreement.rules.isEmpty { RowSeparator() }
                    ListRow(title: L("Szabály hozzáadása"), icon: "plus", iconColor: SF.periwinkle, action: { adding = true })
                }
            }
            Text(L("Ha módosítasz egy szabályt, mindkettőtöknek újra el kell fogadnia."))
                .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 4)

            ListGroup {
                ConfirmRow(title: L("Szülő"), at: agreement.parentConfirmedAt)
                RowSeparator()
                ConfirmRow(title: L("Gyerek"), at: agreement.childConfirmedAt)
            }

            let mine = model.isParentView ? agreement.parentConfirmedAt : agreement.childConfirmedAt
            if mine == nil && !agreement.rules.isEmpty {
                PrimaryButton(title: model.isParentView ? L("Elfogadom szülőként") : L("Elfogadom"), icon: "check") {
                    model.confirmAgreement(asParent: model.isParentView)
                }
            }
        }
        .alert(L("Új szabály"), isPresented: $adding) {
            TextField(L("Például: vacsoránál nincs telefon"), text: $draft)
            Button(L("Mégse"), role: .cancel) { draft = "" }
            Button(L("Hozzáadás")) { add() }
        }
    }

    private func add() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        draft = ""
        guard !text.isEmpty else { return }
        model.setAgreement(Agreement(rules: model.state.agreement.rules + [text]))
    }

    private func remove(_ index: Int) {
        var rules = model.state.agreement.rules
        rules.remove(at: index)
        model.setAgreement(Agreement(rules: rules))
    }
}

private struct ConfirmRow: View {
    let title: String
    let at: Int64?

    var body: some View {
        ListRow(title: title,
                subtitle: at.map { LF("Elfogadta: %@", Date(millis: $0).formatted(date: .abbreviated, time: .shortened)) } ?? L("Még nem fogadta el"),
                icon: at == nil ? "clock" : "check", iconColor: at == nil ? .white : SF.mint)
    }
}
