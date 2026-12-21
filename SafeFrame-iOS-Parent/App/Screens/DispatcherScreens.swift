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

/// One incident's simulated dispatcher: status steps, ETA, witness line, then the chat thread
/// with a reply composer. `compact` leaves the chat out (the map).
struct DispatcherBandView: View {
    @Environment(AppModel.self) private var model
    let band: DispatcherBand
    var onPaper = false
    var compact = false
    @State private var draft = ""

    private var ink: Color { onPaper ? SfPalette.paperInk : SfPalette.ink }
    private var sec: Color { onPaper ? SfPalette.paperSec : SfPalette.ink2 }
    private var accent: Color { onPaper ? SfPalette.paperSerious : SfPalette.terra }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Image(systemName: "light.beacon.max.fill").foregroundStyle(accent)
                Text(band.isRequest ? "Diszpécser · \(model.childName) jelentkezett" : "Diszpécser")
                    .font(.subheadline.weight(.bold)).foregroundStyle(ink)
                Spacer(minLength: 4)
                DispatcherDemoPill(onPaper: onPaper)
            }
            if band.isRequest {
                Text("Nem SOS: \(model.childName) kérte, hogy megjelenjen a diszpécser térképén. Itt írhatsz a diszpécsernek.")
                    .font(.footnote).foregroundStyle(sec).fixedSize(horizontal: false, vertical: true)
            }
            if band.status == nil && band.isRequest {
                Text("A diszpécser még nem jelzett vissza.").font(.footnote.weight(.medium)).foregroundStyle(ink)
            }
            if let status = band.status {
                DispatcherSteps(current: DispatcherPresentation.stepIndex(status.status), ink: ink, sec: sec, accent: accent)
                HStack(spacing: 6) {
                    Text(DispatcherPresentation.stepName(status.status)).fontWeight(.semibold)
                    if let eta = band.etaText { Text("· \(eta)") }
                    Spacer(minLength: 4)
                    Text(Fmt.signalTime(status.atMillis)).font(.caption).foregroundStyle(sec)
                }
                .font(.subheadline)
                .foregroundStyle(ink)
                if let message = status.message {
                    Text(message).font(.footnote).foregroundStyle(sec).fixedSize(horizontal: false, vertical: true)
                }
            }
            if let line = band.witnessLine {
                Label(line, systemImage: band.witnesses.contains { $0.hasPhoto } ? "camera.fill" : "person.wave.2.fill")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(ink)
            }
            if !compact { chat }
        }
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private var chat: some View {
        if !band.chat.isEmpty {
            Divider().overlay(ink.opacity(0.12))
            ForEach(band.chat.suffix(20), id: \.id) { msg in bubble(msg) }
        }
        if band.canReply {
            HStack(spacing: 8) {
                TextField("Válasz a diszpécsernek", text: $draft, axis: .vertical)
                    .textFieldStyle(.roundedBorder)
                    .lineLimit(1...4)
                    .onChange(of: draft) { _, v in
                        if v.count > DispatcherRules.maxChatChars { draft = String(v.prefix(DispatcherRules.maxChatChars)) }
                    }
                Button {
                    let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !text.isEmpty else { return }
                    model.dispatcherReply(incidentId: band.incidentId, text: text)
                    draft = ""
                } label: {
                    Image(systemName: "paperplane.fill")
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.circle)
                .tint(onPaper ? SfPalette.paperSerious : SfPalette.terraButton)
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityLabel("Válasz küldése a diszpécsernek")
            }
            if draft.count > DispatcherRules.maxChatChars - 40 {
                Text("\(draft.count)/\(DispatcherRules.maxChatChars)").font(.caption2).foregroundStyle(sec)
            }
        } else {
            Text("A szimulált diszpécser lezárta az esetet.").font(.footnote).foregroundStyle(sec)
        }
    }

    private func isMine(_ m: DispatcherChatMessage) -> Bool {
        m.senderRole == .parent && (m.senderId == "local" || m.senderId == model.myDeviceId)
    }

    private func sender(_ m: DispatcherChatMessage) -> String {
        switch m.senderRole {
        case .dispatcher: return m.senderName
        case .child: return model.childName
        case .parent: return isMine(m) ? "Te" : m.senderName
        }
    }

    @ViewBuilder private func bubble(_ m: DispatcherChatMessage) -> some View {
        let mine = isMine(m)
        HStack {
            if mine { Spacer(minLength: 36) }
            VStack(alignment: mine ? .trailing : .leading, spacing: 2) {
                if !mine {
                    Text(sender(m)).font(.caption.weight(.semibold)).foregroundStyle(sec)
                }
                Text(m.message)
                    .font(.subheadline)
                    .foregroundStyle(mine ? SfPalette.onTerra : ink)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background {
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .fill(mine ? (onPaper ? SfPalette.paperSerious : SfPalette.terraButton)
                                       : (onPaper ? SfPalette.paperInk.opacity(0.08) : SfPalette.raised))
                    }
                Text(Fmt.signalTime(m.atMillis)).font(.caption2).foregroundStyle(sec)
            }
            if !mine { Spacer(minLength: 36) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(sender(m)): \(m.message), \(Fmt.signalTime(m.atMillis))")
    }
}

/// Beérkezett → Lezárva (no units since 2026-12-21).
struct DispatcherSteps: View {
    let current: Int
    let ink: Color
    let sec: Color
    let accent: Color

    var body: some View {
        HStack(alignment: .top, spacing: 4) {
            ForEach(Array(DispatcherPresentation.steps.enumerated()), id: \.offset) { i, name in
                VStack(spacing: 4) {
                    Capsule()
                        .fill(i <= current ? accent : sec.opacity(0.25))
                        .frame(height: 4)
                    Text(name)
                        .font(.caption2.weight(i == current ? .bold : .regular))
                        .foregroundStyle(i <= current ? ink : sec)
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                }
                .frame(maxWidth: .infinity)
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
        List {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    DispatcherDemoPill()
                    Text("A diszpécser egy szimulált segélyhívó szolgálat a bemutatóhoz. Nem valódi rendőrség, mentő vagy tűzoltóság: SOS esetén nem érkezik valódi segítség.")
                        .font(.subheadline).foregroundStyle(SfPalette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("Ha meghívod, \(model.childName) SOS jelzésének helyét és a diszpécser-csevegést látja, amíg el nem távolítod. Más adatot (korlátok, appok, jelzések) nem olvas.")
                        .font(.footnote).foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 4)
            }
            .sfRows()

            if let link {
                Section {
                    FactRow(title: "Bevonva", value: link.dispatcherName, symbol: "light.beacon.max", tint: SfPalette.sageLight)
                    FactRow(title: "Mióta", value: Fmt.relative(link.invitedAt, now: model.now), symbol: "clock")
                    if let host = URL(string: link.baseUrl)?.host {
                        FactRow(title: "Felület", value: host, symbol: "globe")
                    }
                } header: {
                    SfHeader("Diszpécser")
                }
                .sfRows()
                Section {
                    Button(role: .destructive) { confirmRemove = true } label: {
                        HStack {
                            RowLabel(title: "Diszpécser eltávolítása", symbol: "person.badge.minus", tint: SfPalette.negative, titleColor: SfPalette.negative)
                            Spacer()
                            if removing { ProgressView().controlSize(.small) }
                        }
                    }
                    .disabled(removing)
                } footer: {
                    SfFooter("Eltávolítás után a diszpécser nem kap új üzenetet ebből a családból. A már letöltött régi üzeneteket a bemutató egyszerűsége miatt nem tudjuk visszavonni.")
                }
                .sfRows()
            } else {
                Section {
                    Button { inviting = true } label: {
                        RowLabel(title: "Meghívás", subtitle: "A diszpécser felületén látható QR-kód beolvasásával",
                                 symbol: "qrcode.viewfinder", tint: SfPalette.terra, titleColor: SfPalette.terra)
                    }
                    .disabled(model.isDemo || model.selectedFamilyId == nil)
                } footer: {
                    SfFooter(model.isDemo
                             ? "Bemutató módban (szimulált gyerekkel) a diszpécser nem hívható meg."
                             : "Az iPhone Kamera appjával is beolvashatod a meghívót: a link ide nyílik. Gyerekenként külön kell meghívni.")
                }
                .sfRows()
            }
        }
        .sfPageBackground(branch: false)
        .navigationTitle("Diszpécser (DEMÓ)")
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
            Text("A szimulált diszpécser többé nem látja \(model.childName) SOS jelzéseit.")
        }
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
    @State private var step: Step = .scan
    @State private var scanHint: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) { content }
                    .padding(.horizontal, 20)
                    .padding(.top, 8)
                    .padding(.bottom, 24)
                    .frame(maxWidth: 560)
                    .frame(maxWidth: .infinity)
                    .animation(.smooth(duration: 0.3), value: step)
            }
            .scrollIndicators(.hidden)
            .scrollBounceBehavior(.basedOnSize)
            .background { ForestBackground() }
            .navigationTitle("Diszpécser (DEMÓ)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Bezárás", systemImage: "xmark") { dismiss() }.disabled(step == .working)
                }
            }
        }
        .preferredColorScheme(.dark)
        .interactiveDismissDisabled(step == .working)
        .onAppear { if let invite { take(invite) } }
    }

    @ViewBuilder private var content: some View {
        DispatcherDemoPill()
        switch step {
        case .scan:
            lede("Olvasd be a diszpécser felületén látható meghívó QR-kódot.")
            QRScanner(accepts: { DispatcherInvite.looksLikeInvite($0) }) { text in scanned(text) }
                .frame(maxWidth: .infinity)
                .frame(height: 300)
                .clipShape(RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
            SecondaryButton(title: "Meghívó link beillesztése", symbol: "doc.on.clipboard") {
                scanned(UIPasteboard.general.string ?? "")
            }
            if let scanHint {
                Text(scanHint).font(.footnote).foregroundStyle(SfPalette.attention).multilineTextAlignment(.center)
                    .transition(.opacity)
            }
        case .pickChild(let inv):
            lede("Melyik gyerekhez hívod meg a diszpécsert?")
            VStack(spacing: 10) {
                ForEach(model.children) { c in
                    Button { step = .confirm(inv, familyId: c.familyId) } label: {
                        HStack(spacing: 12) {
                            Avatar(name: c.name, size: 34)
                            Text(c.name).font(.body.weight(.semibold)).foregroundStyle(SfPalette.ink)
                            Spacer()
                            if model.dispatcherLink(for: c.familyId) != nil {
                                Text("már bevonva").font(.caption).foregroundStyle(SfPalette.ink2)
                            }
                            Image(systemName: "chevron.right").foregroundStyle(SfPalette.muted)
                        }
                        .padding(14)
                        .background(SfPalette.row, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                    .buttonStyle(.plain)
                }
            }
        case .confirm(let inv, let familyId):
            let name = model.childDisplayName(familyId)
            VStack(alignment: .leading, spacing: 12) {
                Text("Meghívod a diszpécsert \(name) mellé?").sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                bullet("location.fill", "Látja \(name) SOS jelzésének helyét.")
                bullet("bubble.left.and.bubble.right.fill", "Látja a diszpécser-csevegést, és írhat bele.")
                bullet("hand.raised.fill", "Csak amíg bevonva marad: a Beállításokban bármikor eltávolíthatod.")
                bullet("exclamationmark.triangle.fill", "Szimuláció: nem valódi segélyhívó szolgálat, valódi segítség nem érkezik.")
                if let host = inv.baseUrl.host {
                    Text("Diszpécser felület: \(host)").font(.footnote).foregroundStyle(SfPalette.muted)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .sfCard()
            PrimaryButton(title: "Meghívás", symbol: "checkmark") { run(inv, familyId: familyId) }
            Button("Mégse") { dismiss() }.font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.ink2)
        case .working:
            HStack(spacing: 10) {
                ProgressView().tint(SfPalette.sand)
                Text("A diszpécser bevonása…").font(.subheadline).foregroundStyle(SfPalette.ink2)
            }
            .padding(.top, 60)
        case .exists(let inv, let familyId):
            VStack(spacing: 14) {
                Image(systemName: "person.2.badge.gearshape.fill").font(.system(size: 40)).foregroundStyle(SfPalette.attention)
                Text("Ebben a családban már van diszpécser.").font(.headline).foregroundStyle(SfPalette.ink)
                Text("Eltávolítod a mostanit, és meghívod az újat?").font(.subheadline).foregroundStyle(SfPalette.ink2)
                    .multilineTextAlignment(.center)
            }
            .padding(.top, 30)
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
            Button("Mégse") { dismiss() }.font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.ink2)
        case .done(let name):
            VStack(spacing: 16) {
                SuccessMark(size: 96)
                Text("Bevonva: \(name)").sfDisplay(26, relativeTo: .title1).foregroundStyle(SfPalette.ink)
                    .multilineTextAlignment(.center)
                Text("SOS esetén a szimulált diszpécser állapota és üzenetei a Ma fülön, az SOS kártyán látszanak.")
                    .font(.subheadline).foregroundStyle(SfPalette.ink2).multilineTextAlignment(.center)
            }
            .padding(.top, 40)
            PrimaryButton(title: "Kész", symbol: "checkmark") { dismiss() }
        case .failed(let msg):
            VStack(spacing: 14) {
                Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 40)).foregroundStyle(SfPalette.attention)
                Text(msg).font(.body).foregroundStyle(SfPalette.ink).multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.top, 40)
            PrimaryButton(title: "Újra", symbol: "qrcode.viewfinder") { scanHint = nil; step = .scan }
        }
    }

    private func lede(_ text: String) -> some View {
        Text(text).font(.body).foregroundStyle(SfPalette.ink2).multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity)
    }

    private func bullet(_ symbol: String, _ text: String) -> some View {
        Label {
            Text(text).font(.subheadline).foregroundStyle(SfPalette.ink).fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: symbol).foregroundStyle(SfPalette.terra)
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
