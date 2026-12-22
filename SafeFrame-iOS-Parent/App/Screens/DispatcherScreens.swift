import SafeFrameParentKit
import SwiftUI
import UIKit

// 4.1.0 dispatcher demo (docs/PAIRING_PROTOCOL.md §11, §11a). SIMULÁCIÓ – DEMÓ: the "dispatcher" is
// a simulated service for a competition demo — no real police, ambulance or fire department is
// involved, and every surface here says so.

extension DispatcherInvite: @retroactive Identifiable {
    public var id: String { inviteId }
}

/// The label every dispatcher surface carries.
struct DispatcherDemoPill: View {
    var onPaper = false

    var body: some View {
        Text(DispatcherPresentation.demoLabel)
            .font(.caption2.weight(.heavy))
            .tracking(0.6)
            .foregroundStyle(onPaper ? SfPalette.cream : SfPalette.paperInk)
            .padding(.horizontal, 8).padding(.vertical, 3)
            .background(onPaper ? SfPalette.paperAttention : SfPalette.attention, in: Capsule())
            .accessibilityLabel("Szimuláció, demó: nem valódi segélyhívó szolgálat")
    }
}

// MARK: Band (SOS card, incident detail, map, standalone card)

/// One incident's simulated dispatcher at a glance: the two steps, ETA, witness line, and the last
/// message, which opens the conversation (DispatcherChatScreen). `compact` leaves the chat out (the map).
struct DispatcherBandView: View {
    @Environment(AppModel.self) private var model
    let band: DispatcherBand
    var onPaper = false
    var compact = false
    @State private var chatting = false

    private var ink: SfInk { onPaper ? .paper : .forest }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            AdaptiveStack(spacing: 8) {
                Label("Diszpécser", systemImage: "light.beacon.max.fill")
                    .font(.headline).foregroundStyle(ink.primary)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 4)
                DispatcherDemoPill(onPaper: onPaper)
            }
            if band.isRequest {
                Text("Nem SOS: \(model.childName) kérte, hogy látszódjon a diszpécser térképén.")
                    .font(.subheadline).foregroundStyle(ink.secondary).fixedSize(horizontal: false, vertical: true)
            }
            if let status = band.status {
                DispatcherSteps(current: DispatcherPresentation.stepIndex(status.status), ink: ink)
                Text(status.message == nil && band.etaText == nil ? "Visszajelzett: \(Fmt.signalTime(status.atMillis))"
                     : [Fmt.signalTime(status.atMillis), band.etaText, status.message].compactMap { $0 }.joined(separator: " · "))
                    .font(.subheadline).foregroundStyle(ink.secondary).fixedSize(horizontal: false, vertical: true)
            } else if band.isRequest {
                Text("A diszpécser még nem jelzett vissza.").font(.subheadline.weight(.medium)).foregroundStyle(ink.primary)
            }
            if let line = band.witnessLine {
                Label(line, systemImage: band.witnesses.contains { $0.hasPhoto } ? "camera.fill" : "person.wave.2.fill")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(ink.primary)
            }
            if !compact { chatRow }
        }
        .accessibilityElement(children: .contain)
        .sheet(isPresented: $chatting) { DispatcherChatScreen(incidentId: band.incidentId) }
    }

    private var chatRow: some View {
        Button { chatting = true } label: {
            HStack(spacing: 12) {
                Image(systemName: "bubble.left.and.bubble.right.fill").font(.body).foregroundStyle(onPaper ? SfPalette.terraButton : SfPalette.terra)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    if let last = band.chat.last {
                        Text(DispatcherChatScreen.sender(last, model)).font(.footnote.weight(.semibold)).foregroundStyle(ink.secondary)
                        Text(last.message).font(.subheadline).foregroundStyle(ink.primary).lineLimit(2).multilineTextAlignment(.leading)
                    } else {
                        Text(band.canReply ? "Üzenet a diszpécsernek" : "Nem volt üzenet").font(.subheadline.weight(.semibold)).foregroundStyle(ink.primary)
                    }
                }
                Spacer(minLength: 4)
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(ink.muted).accessibilityHidden(true)
            }
            .padding(.horizontal, 14).padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
            .background(ink.primary.opacity(0.07), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .contentShape(.rect)
        }
        .buttonStyle(SfPressStyle())
        .accessibilityHint("Megnyitja a beszélgetést a szimulált diszpécserrel")
    }
}

/// The conversation with the simulated dispatcher, in a sheet: the label that it is a demo stays in
/// view, the messages end at the bottom, the field is pinned under them.
struct DispatcherChatScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let incidentId: String

    var body: some View {
        let band = DispatcherPresentation.band(for: incidentId, in: model.state)
        let chat = (band?.chat ?? []).suffix(60)
        NavigationStack {
            Group {
                if chat.isEmpty {
                    ContentUnavailableView("Még nincs üzenet", systemImage: "bubble.left.and.bubble.right",
                                           description: Text("Amit ide írsz, a szimulált diszpécser olvassa."))
                        .foregroundStyle(SfPalette.ink2)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background { ForestBackground(branch: false) }
                } else {
                    ScrollView {
                        VStack(spacing: 14) {
                            ForEach(chat, id: \.id) { m in
                                ChatBubble(text: m.message, sender: Self.sender(m, model), mine: Self.isMine(m, model), time: Fmt.signalTime(m.atMillis))
                            }
                        }
                        .padding(.horizontal, Sf.gutter)
                        .padding(.vertical, 12)
                    }
                    .defaultScrollAnchor(.bottom)
                    .defaultScrollAnchor(.top, for: .alignment)
                    .scrollDismissesKeyboard(.interactively)
                    .sfPageBackground(branch: false)
                }
            }
            .safeAreaBar(edge: .top) { DispatcherDemoPill().padding(.bottom, 8) }
            .safeAreaBar(edge: .bottom) {
                Group {
                    if band?.canReply == true {
                        ChatComposer(placeholder: "Üzenet a diszpécsernek", limit: DispatcherRules.maxChatChars,
                                     sendLabel: "Válasz küldése a diszpécsernek") { model.dispatcherReply(incidentId: incidentId, text: $0) }
                    } else {
                        Text("A szimulált diszpécser lezárta az esetet.").font(.footnote).foregroundStyle(SfPalette.ink2)
                    }
                }
                .padding(.horizontal, Sf.gutter).padding(.vertical, 8)
            }
            .navigationTitle("Diszpécser")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Bezárás", systemImage: "xmark") { dismiss() }.tint(SfPalette.ink)
                }
            }
        }
        .preferredColorScheme(.dark)
        .environment(\.colorScheme, .dark)
        .environment(\.sfInk, .forest)
        .presentationDragIndicator(.visible)
    }

    static func isMine(_ m: DispatcherChatMessage, _ model: AppModel) -> Bool {
        m.senderRole == .parent && (m.senderId == "local" || m.senderId == model.myDeviceId)
    }

    static func sender(_ m: DispatcherChatMessage, _ model: AppModel) -> String {
        switch m.senderRole {
        case .dispatcher: return m.senderName
        case .child: return model.childName
        case .parent: return isMine(m, model) ? "Te" : m.senderName
        }
    }
}

/// Beérkezett → Lezárva (no units since 2026-12-21).
struct DispatcherSteps: View {
    let current: Int
    let ink: SfInk

    var body: some View {
        HStack(alignment: .top, spacing: 6) {
            ForEach(Array(DispatcherPresentation.steps.enumerated()), id: \.offset) { i, name in
                VStack(alignment: .leading, spacing: 6) {
                    Capsule()
                        .fill(i <= current ? ink.ok : ink.primary.opacity(0.14))
                        .frame(height: 5)
                    Text(name)
                        .font(.footnote.weight(i == current ? .bold : .regular))
                        .foregroundStyle(i <= current ? ink.primary : ink.muted)
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Állapot: \(DispatcherPresentation.steps[min(max(current, 0), DispatcherPresentation.steps.count - 1)]), \(current + 1). lépés a \(DispatcherPresentation.steps.count)-ből")
    }
}

/// "Ma": a dispatcher incident with no SOS 2.0 incident on this phone (it leaves once resolved).
struct DispatcherStandaloneCard: View {
    let band: DispatcherBand

    var body: some View {
        DispatcherBandView(band: band, onPaper: true).sfPaper()
    }
}

// MARK: Beállítások → the child → Diszpécser (DEMÓ)

struct DispatcherSettingsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var inviting = false
    @State private var confirmRemove = false
    @State private var removing = false

    var body: some View {
        let link = model.dispatcherLink(for: model.selectedFamilyId)
        ScrollView {
            VStack(spacing: Sf.gap) {
                VStack(alignment: .leading, spacing: 12) {
                    AdaptiveStack(spacing: 8) {
                        Image(systemName: "light.beacon.max.fill")
                            .font(.title2).foregroundStyle(link == nil ? SfPalette.paperMuted : SfPalette.terraButton)
                            .accessibilityHidden(true)
                        Spacer(minLength: 4)
                        DispatcherDemoPill(onPaper: true)
                    }
                    Text(link?.dispatcherName ?? "Nincs bevonva").sfDisplay(28, relativeTo: .title1).foregroundStyle(SfPalette.paperInk)
                        .accessibilityAddTraits(.isHeader)
                    if let link {
                        Text(["Bevonva \(Fmt.relative(link.invitedAt, now: model.now))", URL(string: link.baseUrl)?.host].compactMap { $0 }.joined(separator: " · "))
                            .font(.subheadline).foregroundStyle(SfPalette.paperSec)
                    }
                    Text("Szimulált szolgálat a bemutatóhoz, nem valódi rendőrség, mentő vagy tűzoltóság. SOS esetén nem érkezik valódi segítség.")
                        .font(.subheadline).foregroundStyle(SfPalette.paperSec)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .sfPaper()
                .sfReveal(0)

                VStack(alignment: .leading, spacing: 14) {
                    SfHeader(link == nil ? "Mit látna?" : "Mit lát?")
                    DispatcherAccessRow(allowed: true, text: "\(model.childName) SOS jelzésének helye")
                    DispatcherAccessRow(allowed: true, text: "\(model.childName) jelentkezése a térképen, a helyével")
                    DispatcherAccessRow(allowed: true, text: "A diszpécser-csevegés")
                    DispatcherAccessRow(allowed: false, text: "Korlátok, appok és más jelzések")
                }
                .sfCard()
                .sfReveal(1)
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.top, 8)
            .padding(.bottom, 24)
        }
        .scrollIndicators(.hidden)
        .sfPageBackground(branch: false)
        .sfActionBar {
            if link != nil {
                SecondaryButton(title: removing ? "Eltávolítás…" : "Diszpécser eltávolítása", symbol: "person.badge.minus", role: .destructive) { confirmRemove = true }
                    .disabled(removing)
            } else {
                PrimaryButton(title: "Meghívás QR-kóddal", symbol: "qrcode.viewfinder",
                              enabled: !model.isDemo && model.selectedFamilyId != nil) { inviting = true }
                Text(model.isDemo ? "Bemutató módban a diszpécser nem hívható meg."
                                  : "Az iPhone Kamera appjával is beolvasható. Gyerekenként külön kell meghívni.")
                    .font(.footnote).foregroundStyle(SfPalette.muted).multilineTextAlignment(.center)
            }
        }
        .navigationTitle("Diszpécser")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $inviting) {
            DispatcherInviteSheet(invite: nil, fixedFamilyId: model.selectedFamilyId)
        }
        .confirmationDialog("Eltávolítod a diszpécsert?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Eltávolítás", role: .destructive) {
                guard let id = model.selectedFamilyId else { return }
                Task {
                    removing = true
                    await model.removeDispatcher(familyId: id)
                    removing = false
                }
            }
        } message: {
            Text("Nem kap több üzenetet ebből a családból, és nem látja \(model.childName) új SOS jelzéseit. Amit már letöltött, azt nem tudjuk visszavonni.")
        }
    }
}

/// One line of what the dispatcher sees, or does not.
private struct DispatcherAccessRow: View {
    let allowed: Bool
    let text: String

    var body: some View {
        Label {
            Text(text).font(.body).foregroundStyle(allowed ? SfPalette.ink : SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: allowed ? "eye.fill" : "eye.slash.fill").foregroundStyle(allowed ? SfPalette.positive : SfPalette.muted)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(allowed ? "Látja" : "Nem látja"): \(text)")
    }
}

// MARK: Invite sheet: scan → (child) → confirm → progress → result

struct DispatcherInviteSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    enum Step: Equatable {
        case scan
        case pickChild(DispatcherInvite)
        case confirm(DispatcherInvite, familyId: String)
        case working
        case exists(DispatcherInvite, familyId: String)
        case done(String)
        case failed(String)
    }

    let invite: DispatcherInvite?
    /// Settings → the child: that child. nil (a link from outside): picked when there are several.
    let fixedFamilyId: String?
    @State private var step: Step
    @State private var scanHint: String?

    init(invite: DispatcherInvite?, fixedFamilyId: String?, step: Step = .scan) {
        self.invite = invite
        self.fixedFamilyId = fixedFamilyId
        _step = State(initialValue: step)
    }

    var body: some View {
        NavigationStack {
            StepPage { content } actions: { actions }
                .safeAreaBar(edge: .top) { DispatcherDemoPill().padding(.bottom, 8) }
                .animation(.smooth(duration: 0.3), value: step)
                .navigationTitle("Diszpécser")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Bezárás", systemImage: "xmark") { dismiss() }.tint(SfPalette.ink).disabled(step == .working)
                    }
                }
        }
        .preferredColorScheme(.dark)
        .interactiveDismissDisabled(step == .working)
        .onAppear { if let invite { take(invite) } }
    }

    @ViewBuilder private var content: some View {
        switch step {
        case .scan:
            StepHeadline("Olvasd be a meghívót", "A diszpécser felületén látható QR-kód.")
            ScannerWindow { QRScanner(accepts: { DispatcherInvite.looksLikeInvite($0) }) { text in scanned(text) } }
            if let scanHint {
                Text(scanHint).font(.footnote).foregroundStyle(SfPalette.attention).multilineTextAlignment(.center)
                    .transition(.opacity)
            }
        case .pickChild(let inv):
            StepHeadline("Melyik gyerekhez?")
            VStack(spacing: 10) {
                ForEach(model.children) { c in
                    Button { step = .confirm(inv, familyId: c.familyId) } label: {
                        HStack(spacing: 14) {
                            Avatar(name: c.name, size: 40)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(c.name).font(.body.weight(.semibold)).foregroundStyle(SfPalette.ink)
                                if model.dispatcherLink(for: c.familyId) != nil {
                                    Text("Már bevonva").font(.footnote).foregroundStyle(SfPalette.ink2)
                                }
                            }
                            Spacer()
                            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.muted)
                        }
                        .sfCard(padding: 14)
                    }
                    .buttonStyle(SfPressStyle())
                }
            }
        case .confirm(let inv, let familyId):
            Avatar(name: model.childDisplayName(familyId), size: 76)
            StepHeadline("Bevonod a diszpécsert?", [model.childDisplayName(familyId), inv.baseUrl.host].compactMap { $0 }.joined(separator: " · "))
            VStack(alignment: .leading, spacing: 14) {
                DispatcherAccessRow(allowed: true, text: "Az SOS jelzések helye")
                DispatcherAccessRow(allowed: true, text: "Ha a gyerek jelentkezik a térképen, a helye")
                DispatcherAccessRow(allowed: true, text: "A diszpécser-csevegés, és írhat is bele")
                DispatcherAccessRow(allowed: false, text: "Korlátok, appok és más jelzések")
            }
            .sfCard()
            Text("Szimuláció: nem valódi segélyhívó szolgálat, valódi segítség nem érkezik. A Beállításokban bármikor eltávolíthatod.")
                .font(.footnote).foregroundStyle(SfPalette.attention).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        case .working:
            WaitingLine("A diszpécser bevonása…")
        case .exists:
            Image(systemName: "person.2.badge.gearshape.fill").font(.system(size: 52)).foregroundStyle(SfPalette.attention)
                .accessibilityHidden(true)
            StepHeadline("Már van diszpécser", "Eltávolítod a mostanit, és meghívod az újat?")
        case .done(let name):
            SuccessMark(size: 112)
            StepHeadline("\(name) bevonva", "SOS esetén a Ma oldalon látod, mit üzen a szimulált diszpécser.")
        case .failed(let msg):
            Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 52)).foregroundStyle(SfPalette.attention)
                .accessibilityHidden(true)
            StepHeadline("Nem sikerült", msg)
        }
    }

    @ViewBuilder private var actions: some View {
        switch step {
        case .scan:
            SecondaryButton(title: "Meghívó link beillesztése", symbol: "doc.on.clipboard") {
                scanned(UIPasteboard.general.string ?? "")
            }
        case .pickChild, .working:
            EmptyView()
        case .confirm(let inv, let familyId):
            PrimaryButton(title: "Meghívás", symbol: "checkmark") { run(inv, familyId: familyId) }
            SecondaryButton(title: "Mégse") { dismiss() }
        case .exists(let inv, let familyId):
            PrimaryButton(title: "Csere az újra", symbol: "arrow.triangle.2.circlepath") {
                Task {
                    step = .working
                    if await model.removeDispatcher(familyId: familyId, announce: false) {
                        run(inv, familyId: familyId)
                    } else {
                        step = .failed("Nem sikerült eltávolítani a mostani diszpécsert. Próbáld újra.")
                    }
                }
            }
            SecondaryButton(title: "Mégse") { dismiss() }
        case .done:
            PrimaryButton(title: "Kész", symbol: "checkmark") { dismiss() }
        case .failed:
            PrimaryButton(title: "Újra", symbol: "qrcode.viewfinder") { scanHint = nil; step = .scan }
        }
    }

    private func scanned(_ text: String) {
        switch model.parseDispatcherLink(text) {
        case .success(let inv): scanHint = nil; take(inv)
        case .failure(let e):
            Haptics.warn()
            scanHint = e == .notDispatcherLink ? "A vágólapon nincs diszpécser-meghívó." : AppModel.dispatcherLinkMessage(e)
        }
    }

    private func take(_ inv: DispatcherInvite) {
        if let fixedFamilyId { step = .confirm(inv, familyId: fixedFamilyId); return }
        let kids = model.children
        if kids.count == 1, let only = kids.first { step = .confirm(inv, familyId: only.familyId) }
        else if kids.isEmpty, let id = model.selectedFamilyId { step = .confirm(inv, familyId: id) }
        else { step = .pickChild(inv) }
    }

    private func run(_ inv: DispatcherInvite, familyId: String) {
        step = .working
        Task {
            switch await model.inviteDispatcher(inv, familyId: familyId) {
            case .invited(let name): step = .done(name)
            case .dispatcherExists: step = .exists(inv, familyId: familyId)
            case .failed(let msg): step = .failed(msg)
            }
        }
    }
}
