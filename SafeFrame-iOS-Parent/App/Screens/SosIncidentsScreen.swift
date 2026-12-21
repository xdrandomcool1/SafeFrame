import MapKit
import SafeFrameParentKit
import SwiftUI

// SOS 2.0 (4.0): the shared incident list and detail. Native SwiftUI on the forest design system:
// system lists, navigation stacks, sheets and controls, so Dynamic Type, VoiceOver, Reduce Motion
// and the back swipe all come from the system. Wire actions go through AppModel → ParentReducer;
// incoming effects arrive through the sync loop (ParentAppState.apply).
//
// Rules implemented here (docs/PAIRING_PROTOCOL.md §10, SosIncidentModels.swift):
// - All active incidents, newest first; resolved ones kept for `SosRules.resolvedRetentionMs`.
// - Latest response per parent (SEEN / CAN_GO / CANNOT_GO / GOING); my own shown as "Te".
// - Primary claim (PENDING only; the child's phone explicitly approves); competing PENDING
//   claims stay visible, never overwritten. Parents cannot hand off or take over (4.0 hardening).
// - Quick-reply chat; free text only when the child announced `sos2_free_text` (new builds
//   announce it; older children without it stay blocked).
// - Parent→child location: explicit per-incident opt-in, ACTIVE only, expiring, latest-only,
//   foreground-only (say so), stopped on resolve/opt-out; permission asked only at opt-in.
// - No chat content in notifications (the Notifier never includes message text).

// MARK: Labels

enum SosLabels {
    static func response(_ r: SosResponse) -> String {
        switch r {
        case .seen: "Láttam"
        case .canGo: "Tudok menni"
        case .cannotGo: "Nem tudok menni"
        case .going: "Úton vagyok"
        }
    }

    static func responseSymbol(_ r: SosResponse) -> String {
        switch r {
        case .seen: "eye.fill"
        case .canGo: "checkmark.circle.fill"
        case .cannotGo: "xmark.circle.fill"
        case .going: "figure.walk"
        }
    }

    static func responseColor(_ r: SosResponse, ink: SfInk = .forest) -> Color {
        switch r {
        case .seen: ink.secondary
        case .canGo: ink.ok
        case .cannotGo: ink.serious
        case .going: SfPalette.terra
        }
    }

    static func quickReply(_ q: SosQuickReply) -> String {
        switch q {
        case .onMyWay: "Úton vagyok"
        case .callingYou: "Hívlak"
        case .stayCalm: "Maradj nyugodt"
        case .helpComing: "Jön a segítség"
        case .okSeen: "Rendben, láttam"
        }
    }

    static func claimStatus(_ s: SosPrimaryClaimStatus) -> String {
        switch s {
        case .pending: "Függő"
        case .accepted: "Elfogadva"
        case .superseded: "Átadva"
        case .withdrawn: "Visszavonva"
        }
    }

    static func claimStatusColor(_ s: SosPrimaryClaimStatus, ink: SfInk = .forest) -> Color {
        switch s {
        case .pending: ink.attention
        case .accepted: ink.ok
        case .superseded, .withdrawn: ink.muted
        }
    }
}

// MARK: Incident list

/// "SOS": every shared incident, active first (newest on top), then recently resolved.
struct SosIncidentsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var selectedIncidentId: String?

    var body: some View {
        let s = model.state
        let now = model.now
        let active = s.sosIncidents.filter { $0.incident.isActive }
        let resolved = s.sosIncidents.filter { !$0.incident.isActive }
        List {
            if active.isEmpty && resolved.isEmpty {
                Section {
                    ContentUnavailableView {
                        Label("Nincs SOS esemény", systemImage: "sos.circle")
                    } description: {
                        Text("Amikor \(model.childName) SOS-t küld, itt látod: ki látta, ki megy, és itt tudsz válaszolni.")
                    }
                    .foregroundStyle(SfPalette.ink2)
                }
                .sfRows()
            }
            if !active.isEmpty {
                Section {
                    ForEach(active, id: \.incident.id) { incident in
                        Button { selectedIncidentId = incident.incident.id } label: {
                            SosIncidentRow(incident: incident, now: now, myDeviceId: model.myDeviceId,
                                           childName: model.childName)
                        }
                        .buttonStyle(.plain)
                        .swipeActions {
                            // Quick "Úton vagyok" from the list.
                            Button {
                                model.sosRespond(incidentId: incident.incident.id, response: .going)
                            } label: { Label("Úton", systemImage: "figure.walk") }
                                .tint(SfPalette.terra)
                        }
                    }
                } header: {
                    SfHeader("Aktív")
                } footer: {
                    SfFooter("Érintsd meg a részletekért: válasz, üzenet, helymegosztás.")
                }
                .sfRows()
            }
            if !resolved.isEmpty {
                Section {
                    ForEach(resolved, id: \.incident.id) { incident in
                        Button { selectedIncidentId = incident.incident.id } label: {
                            SosIncidentRow(incident: incident, now: now, myDeviceId: model.myDeviceId,
                                           childName: model.childName)
                        }
                        .buttonStyle(.plain)
                    }
                } header: {
                    SfHeader("Lezárt")
                } footer: {
                    SfFooter("A lezárt eseményeket a telefon \(Fmt.minutes(Int(SosRules.resolvedRetentionMs / 60_000))) után elfelejti.")
                }
                .sfRows()
            }
        }
        .sfPageBackground(branch: false)
        .navigationTitle("SOS")
        .navigationBarTitleDisplayMode(.large)
        .childSwitcher(model)
        .refreshable { await model.syncOnce() }
        .sheet(isPresented: Binding(
            get: { selectedIncidentId != nil },
            set: { if !$0 { selectedIncidentId = nil } }
        )) {
            if let id = selectedIncidentId {
                NavigationStack {
                    SosIncidentDetailScreen(incidentId: id)
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("Kész") { selectedIncidentId = nil }
                            }
                        }
                }
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
            }
        }
        // 4.0: a notification was tapped → open that incident's detail directly.
        .onAppear { openFromNotification(model.openSosIncidentId) }
        .onChange(of: model.openSosIncidentId) { _, id in openFromNotification(id) }
    }

    private func openFromNotification(_ id: String?) {
        guard let id else { return }
        if model.state.sosIncidents.contains(where: { $0.incident.id == id }) {
            selectedIncidentId = id
        }
        model.openSosIncidentId = nil
    }
}

// MARK: Incident row

struct SosIncidentRow: View {
    let incident: SosIncidentState
    let now: Int64
    let myDeviceId: String
    let childName: String

    var body: some View {
        let inc = incident.incident
        let latest = incident.latestResponses()
        let myResponse = latest.first { $0.senderId == myDeviceId }
        let primary = incident.primaryResponderId
        let competing = incident.competingClaims
        HStack(spacing: 12) {
            Image(systemName: inc.isActive ? "sos.circle.fill" : "checkmark.circle.fill")
                .font(.title2)
                .foregroundStyle(inc.isActive ? SfPalette.negative : SfPalette.positive)
                .symbolEffect(.bounce, options: .nonRepeating, value: inc.isActive ? inc.createdAt : 0)
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(inc.isActive ? "\(childName) SOS" : "SOS lezárva")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(SfPalette.ink)
                    if inc.isActive {
                        Text("AKTÍV")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(SfPalette.onTerra)
                            .padding(.horizontal, 6).padding(.vertical, 2)
                            .background(SfPalette.negative, in: Capsule())
                    }
                }
                Text(meta(latest: latest, myResponse: myResponse, primary: primary, competing: competing))
                    .font(.footnote)
                    .foregroundStyle(SfPalette.ink2)
                    .lineLimit(2)
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 2) {
                Text(Fmt.signalTime(inc.createdAt))
                    .font(.caption)
                    .foregroundStyle(SfPalette.muted)
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(SfPalette.muted)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilityLabel(latest: latest, myResponse: myResponse, primary: primary, competing: competing))
    }

    private func meta(latest: [SosResponseEvent], myResponse: SosResponseEvent?,
                      primary: String?, competing: [SosPrimaryClaim]) -> String {
        var parts: [String] = []
        if let myResponse {
            parts.append("Te: \(SosLabels.response(myResponse.response))")
        }
        let others = latest.filter { $0.senderId != myDeviceId }
        if !others.isEmpty {
            parts.append("\(others.count) másik szülő válaszolt")
        }
        if let primary {
            let name = displayName(for: primary)
            parts.append("Elsődleges: \(name)")
        } else if competing.count > 1 {
            parts.append("\(competing.count) függő igénylés")
        } else if competing.count == 1 {
            parts.append("1 függő igénylés")
        }
        if !incident.chat.isEmpty {
            parts.append("\(incident.chat.count) üzenet")
        }
        return parts.isEmpty ? "Még nincs válasz" : parts.joined(separator: " · ")
    }

    private func accessibilityLabel(latest: [SosResponseEvent], myResponse: SosResponseEvent?,
                                    primary: String?, competing: [SosPrimaryClaim]) -> String {
        var parts: [String] = [incident.incident.isActive ? "Aktív SOS esemény" : "Lezárt SOS esemény",
                               Fmt.signalTime(incident.incident.createdAt)]
        if let myResponse { parts.append("Saját válasz: \(SosLabels.response(myResponse.response))") }
        if let primary { parts.append("Elsődleges segítő: \(displayName(for: primary))") }
        if competing.count > 1 { parts.append("\(competing.count) versengő igénylés") }
        return parts.joined(separator: ", ")
    }

    private func displayName(for deviceId: String) -> String {
        if deviceId == myDeviceId { return "Te" }
        // Try to find an alias from responses or claims.
        if let alias = incident.responses.first(where: { $0.senderId == deviceId })?.senderAlias {
            return alias
        }
        if let alias = incident.primaryClaims.first(where: { $0.claimantId == deviceId })?.claimantAlias {
            return alias
        }
        return "Másik szülő"
    }
}

// MARK: Incident detail

/// One incident: status, my response buttons, everyone's latest response, the primary claim with
/// competing claims, the chat, and the opt-in location sharing.
struct SosIncidentDetailScreen: View {
    @Environment(AppModel.self) private var model
    let incidentId: String
    @State private var showLocationPermissionHelp = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let s = model.state
        let now = model.now
        if let incident = s.sosIncidents.first(where: { $0.incident.id == incidentId }) {
            detailContent(incident, now: now)
                .alert("Helymeghatározás szükséges", isPresented: $showLocationPermissionHelp) {
                    Button("Beállítások megnyitása") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    Button("Mégse", role: .cancel) { }
                } message: {
                    Text("A helymegosztáshoz engedélyezd a helymeghatározást a SafeFrame Szülő számára a Beállításokban. Csak akkor kérünk helyzetet, amikor te magad megosztod egy aktív SOS eseménynél.")
                }
        } else {
            ContentUnavailableView("Az esemény nem található",
                                   systemImage: "exclamationmark.triangle",
                                   description: Text("Lehet, hogy a telefon már elfelejtette."))
                .foregroundStyle(SfPalette.ink2)
        }
    }

    @ViewBuilder
    private func detailContent(_ incident: SosIncidentState, now: Int64) -> some View {
        let inc = incident.incident
        let isActive = inc.isActive
        let freeTextAllowed = inc.isActive &&
            !inc.createdBy.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            model.state.sosFreeTextChildIds.contains(inc.createdBy) &&
            (model.state.sosFreeTextHeartbeatAt[inc.createdBy] ?? 0) > 0 &&
            (model.state.sosFreeTextHeartbeatAt[inc.createdBy] ?? 0) <= now
        let still = reduceMotion || MotionPolicy.shared.lowPower

        ScrollView {
            VStack(spacing: Sf.gap) {
                // Status header
                SosStatusHeader(incident: incident, now: now, childName: model.childName)
                    .sfReveal(0)

                // 4.1.0 dispatcher demo (SIMULÁCIÓ – DEMÓ): status, ETA, witness line, chat.
                if let band = DispatcherPresentation.band(for: inc.id, in: model.state), band.status != nil {
                    DispatcherBandView(band: band).sfCard()
                }

                if isActive {
                    // My response
                    SosMyResponseSection(incident: incident, myDeviceId: model.myDeviceId)
                        .sfReveal(1)

                    // Everyone's latest responses
                    if !incident.latestResponses().isEmpty {
                        SosResponsesSection(incident: incident, myDeviceId: model.myDeviceId)
                            .sfReveal(2)
                    }

                    // Primary claim
                    SosPrimaryClaimSection(incident: incident, myDeviceId: model.myDeviceId)
                        .sfReveal(3)

                    // Location sharing (opt-in)
                    SosLocationSection(incident: incident, myDeviceId: model.myDeviceId,
                                       now: now, showPermissionHelp: $showLocationPermissionHelp)
                        .sfReveal(4)

                    // Chat
                    SosChatSection(incident: incident, myDeviceId: model.myDeviceId,
                                   freeTextAllowed: freeTextAllowed)
                        .id(inc.id) // never carry a free-text draft into another child's incident
                        .sfReveal(5)
                } else {
                    // Resolved: read-only summary
                    SosResolvedSummary(incident: incident, myDeviceId: model.myDeviceId, now: now)
                        .sfReveal(1)
                }
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.top, 4)
            .padding(.bottom, 24)
            .animation(still ? .easeInOut(duration: 0.15) : SfEase.arrive, value: incident.responses.count)
            .animation(still ? .easeInOut(duration: 0.15) : SfEase.arrive, value: incident.chat.count)
        }
        .scrollIndicators(.hidden)
        .sfPageBackground()
        .navigationTitle(inc.isActive ? "SOS" : "SOS lezárva")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await model.syncOnce() }
    }
}

// MARK: Status header

private struct SosStatusHeader: View {
    let incident: SosIncidentState
    let now: Int64
    let childName: String

    var body: some View {
        let inc = incident.incident
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: inc.isActive ? "sos.circle.fill" : "checkmark.circle.fill")
                    .font(.largeTitle)
                    .foregroundStyle(inc.isActive ? SfPalette.paperSerious : SfPalette.paperOk)
                    .symbolEffect(.bounce, options: .nonRepeating, value: inc.isActive ? inc.createdAt : 0)
                VStack(alignment: .leading, spacing: 2) {
                    Text(inc.isActive ? "\(childName) segítséget kér" : "Az SOS lezárult")
                        .sfDisplay(22, relativeTo: .title2)
                        .foregroundStyle(SfPalette.paperInk)
                    Text(inc.isActive ? "AKTÍV · \(Fmt.signalTime(inc.createdAt))"
                                      : "Lezárva · \(Fmt.signalTime(inc.resolvedAt ?? inc.createdAt))")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(inc.isActive ? SfPalette.paperSerious : SfPalette.paperSec)
                }
            }
            if !inc.isActive, let resolvedBy = inc.resolvedBy {
                Text("Lezárta: \(resolvedBy == inc.createdBy ? childName : "a család")")
                    .font(.footnote)
                    .foregroundStyle(SfPalette.paperMuted)
            }
        }
        .sfPaper()
        .accessibilityElement(children: .contain)
    }
}

// MARK: My response section

private struct SosMyResponseSection: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String

    var body: some View {
        let myLatest = incident.latestResponses().first { $0.senderId == myDeviceId }
        VStack(alignment: .leading, spacing: 12) {
            SfHeader("A te válaszod")
            if let myLatest {
                HStack(spacing: 8) {
                    Image(systemName: SosLabels.responseSymbol(myLatest.response))
                        .foregroundStyle(SosLabels.responseColor(myLatest.response))
                    Text("Jelenleg: \(SosLabels.response(myLatest.response))")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(SfPalette.ink)
                    Spacer()
                    Text(Fmt.relative(myLatest.atMillis, now: model.now))
                        .font(.footnote)
                        .foregroundStyle(SfPalette.muted)
                }
                .accessibilityElement(children: .combine)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 10)], spacing: 10) {
                ForEach(SosResponse.allCases, id: \.self) { response in
                    Button {
                        model.sosRespond(incidentId: incident.incident.id, response: response)
                    } label: {
                        Label(SosLabels.response(response), systemImage: SosLabels.responseSymbol(response))
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .controlSize(.large)
                    .tint(myLatest?.response == response ? SosLabels.responseColor(response) : SfPalette.ink2)
                    .accessibilityAddTraits(myLatest?.response == response ? .isSelected : [])
                }
            }
        }
        .sfCard()
    }
}

// MARK: Responses section (everyone)

private struct SosResponsesSection: View {
    let incident: SosIncidentState
    let myDeviceId: String

    var body: some View {
        let latest = incident.latestResponses()
        VStack(alignment: .leading, spacing: 12) {
            SfHeader("Válaszok")
            ForEach(latest, id: \.id) { event in
                HStack(spacing: 10) {
                    Image(systemName: SosLabels.responseSymbol(event.response))
                        .foregroundStyle(SosLabels.responseColor(event.response))
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(displayName(for: event.senderId, alias: event.senderAlias))
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(SfPalette.ink)
                        Text(SosLabels.response(event.response))
                            .font(.footnote)
                            .foregroundStyle(SfPalette.ink2)
                    }
                    Spacer()
                    Text(Fmt.relative(event.atMillis, now: Date().millis))
                        .font(.caption)
                        .foregroundStyle(SfPalette.muted)
                }
                .accessibilityElement(children: .combine)
                if event.id != latest.last?.id {
                    Divider().overlay(SfPalette.hairline)
                }
            }
        }
        .sfCard()
    }

    private func displayName(for deviceId: String, alias: String?) -> String {
        if deviceId == myDeviceId { return "Te" }
        return alias ?? "Másik szülő"
    }
}

// MARK: Primary claim section

private struct SosPrimaryClaimSection: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String

    var body: some View {
        let claims = incident.primaryClaims
        let accepted = claims.first { $0.status == .accepted }
        let pending = claims.filter { $0.status == .pending }
        let myPending = pending.first { $0.claimantId == myDeviceId }
        let iAmPrimary = accepted?.claimantId == myDeviceId

        VStack(alignment: .leading, spacing: 12) {
            SfHeader("Elsődleges segítő")

            // 4.0 hardening: only the child's phone can mark a claim ACCEPTED.
            // Parents create PENDING claims; they cannot accept, hand off, or take over.
            Label("A gyerek telefonja hagyja jóvá az elsődleges segítőt",
                  systemImage: "checkmark.shield")
                .font(.footnote)
                .foregroundStyle(SfPalette.muted)
                .accessibilityHint("A szülők csak jelentkezhetnek. Az elsődleges segítőt a gyerek telefonja fogadja el explicit módon; a szülők nem vehetik át egymástól.")

            if let accepted {
                HStack(spacing: 10) {
                    Image(systemName: "person.fill.checkmark")
                        .foregroundStyle(SfPalette.positive)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(displayName(for: accepted.claimantId, alias: accepted.claimantAlias))
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(SfPalette.ink)
                        Text("A gyerek telefonja által elfogadott elsődleges segítő")
                            .font(.footnote)
                            .foregroundStyle(SfPalette.ink2)
                    }
                    Spacer()
                }
                .accessibilityElement(children: .combine)
            } else if pending.isEmpty {
                Text("Még senki nem jelentkezett elsődleges segítőnek.")
                    .font(.subheadline)
                    .foregroundStyle(SfPalette.ink2)
            }

            // Competing pending claims — always visible, never silently overwritten.
            // Only the child's explicit sos_primary_accept resolves the conflict.
            if pending.count > 1 {
                VStack(alignment: .leading, spacing: 8) {
                    Label("Versengő igénylések", systemImage: "exclamationmark.triangle.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(SfPalette.attention)
                    Text("Többen is jelentkeztek. A gyerek telefonja fogadja el az egyiket explicit módon; a szülők nem vehetik át egymástól a szerepet.")
                        .font(.footnote)
                        .foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                    ForEach(pending, id: \.id) { claim in
                        HStack(spacing: 8) {
                            Image(systemName: "person.crop.circle.badge.questionmark")
                                .foregroundStyle(SfPalette.attention)
                            Text(displayName(for: claim.claimantId, alias: claim.claimantAlias))
                                .font(.subheadline)
                                .foregroundStyle(SfPalette.ink)
                            Spacer()
                            Text(SosLabels.claimStatus(claim.status))
                                .font(.caption)
                                .foregroundStyle(SosLabels.claimStatusColor(claim.status))
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
                .padding(.top, 4)
            } else if let single = pending.first {
                HStack(spacing: 8) {
                    Image(systemName: "person.crop.circle.badge.questionmark")
                        .foregroundStyle(SfPalette.attention)
                    Text("\(displayName(for: single.claimantId, alias: single.claimantAlias)) jelentkezett")
                        .font(.subheadline)
                        .foregroundStyle(SfPalette.ink)
                    Spacer()
                    Text(SosLabels.claimStatus(single.status))
                        .font(.caption)
                        .foregroundStyle(SosLabels.claimStatusColor(single.status))
                }
                .accessibilityElement(children: .combine)
            }

            // Claim button only — no handoff, no takeover (4.0 hardening).
            if incident.incident.isActive {
                VStack(spacing: 8) {
                    if iAmPrimary {
                        Text("Te vagy az elsődleges segítő — a gyerek telefonja fogadott el.")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(SfPalette.positive)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    } else if myPending != nil {
                        Text("Jelentkezésed függőben van — a gyerek telefonja dönt.")
                            .font(.subheadline)
                            .foregroundStyle(SfPalette.attention)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    } else if accepted != nil {
                        // Someone else is the accepted primary. Parents cannot take over;
                        // they can still send a PENDING claim for the child to consider.
                        Text("Más szülő az elfogadott elsődleges segítő. Jelentkezhetsz te is — a gyerek telefonja dönt.")
                            .font(.footnote)
                            .foregroundStyle(SfPalette.ink2)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        PrimaryButton(title: "Én is jelentkezem", symbol: "person.fill.questionmark") {
                            model.sosClaimPrimary(incidentId: incident.incident.id)
                        }
                    } else {
                        PrimaryButton(title: "Én megyek elsődlegesen", symbol: "person.fill.checkmark") {
                            model.sosClaimPrimary(incidentId: incident.incident.id)
                        }
                    }
                }
            }
        }
        .sfCard()
    }

    private func displayName(for deviceId: String, alias: String?) -> String {
        if deviceId == myDeviceId { return "Te" }
        return alias ?? "Másik szülő"
    }
}

// MARK: Location section

private struct SosLocationSection: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String
    let now: Int64
    @Binding var showPermissionHelp: Bool

    var body: some View {
        let sharing = model.sosLocationSharing
        let isSharingThis = sharing.sharingIncidentId == incident.incident.id
        let myShares = incident.locationShares.filter { $0.senderId == myDeviceId && !$0.isExpired(now: now) }
        let latestMine = myShares.max { $0.atMillis < $1.atMillis }
        let isActive = incident.incident.isActive

        VStack(alignment: .leading, spacing: 12) {
            SfHeader("Helymegosztás")

            if !isActive {
                Text("A lezárt eseményhez már nem lehet helyzetet megosztani.")
                    .font(.subheadline)
                    .foregroundStyle(SfPalette.ink2)
            } else {
                // Honest one-shot + foreground-only label.
                Label("Egyszeri helyzet · csak előtérben", systemImage: "info.circle")
                    .font(.footnote)
                    .foregroundStyle(SfPalette.muted)
                    .accessibilityHint("Minden megosztás egyetlen helyzetet küld, amíg az app nyitva van. Háttérben nem küldünk helyzetet; frissítéshez érintsd meg újra.")

                if isSharingThis {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Image(systemName: "location.fill")
                                .foregroundStyle(SfPalette.positive)
                            Text("Legutóbbi helyzeted megosztva")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(SfPalette.ink)
                            Spacer()
                            if sharing.lastSharedAt > 0 {
                                Text(Fmt.relative(sharing.lastSharedAt, now: now))
                                    .font(.caption)
                                    .foregroundStyle(SfPalette.muted)
                            }
                        }
                        if let latest = latestMine {
                            Text("Egyszeri helyzet · érvényes \(Fmt.signalTime(latest.expiresAt))-ig · nincs folyamatos követés, nincs előzmény")
                                .font(.footnote)
                                .foregroundStyle(SfPalette.ink2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Text("A helyzet nem frissül magától. Ha újabb helyzetet szeretnél küldeni, érintsd meg a Frissítem gombot.")
                            .font(.caption)
                            .foregroundStyle(SfPalette.muted)
                            .fixedSize(horizontal: false, vertical: true)
                        HStack(spacing: 10) {
                            Button {
                                shareNow()
                            } label: {
                                Label("Frissítem", systemImage: "arrow.clockwise")
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.bordered)
                            .buttonBorderShape(.capsule)
                            .tint(SfPalette.ink2)
                            .accessibilityHint("Újabb egyszeri helyzetet küld")
                            Button {
                                model.sosStopLocationSharing()
                            } label: {
                                Label("Leállítom", systemImage: "stop.circle")
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.bordered)
                            .buttonBorderShape(.capsule)
                            .tint(SfPalette.negative)
                            .accessibilityHint("Több helyzetet nem osztasz meg; a korábbi a lejáratáig látható marad")
                        }
                    }
                } else {
                    Text("Egyetlen helyzetet oszthatsz meg \(model.childName) telefonjával, hogy tudja, közeledsz. Nem folyamatos követés: minden megosztás egy külön koppintás, és csak addig érvényes, amíg le nem jár. Alapértelmezetten ki van kapcsolva; csak te kapcsolhatod be, eseményenként.")
                        .font(.subheadline)
                        .foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                    PrimaryButton(title: "Egyszeri helyzet megosztása", symbol: "location.fill") {
                        shareNow()
                    }
                    .accessibilityHint("Egyetlen helyzetet küld a gyerek telefonjára; nem kezd folyamatos megosztást")
                }

                if let error = sharing.lastError {
                    HStack(spacing: 8) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(SfPalette.attention)
                        Text(error)
                            .font(.footnote)
                            .foregroundStyle(SfPalette.ink2)
                        if !sharing.isAuthorized {
                            Button("Beállítások") { showPermissionHelp = true }
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(SfPalette.terra)
                        }
                    }
                    .accessibilityElement(children: .combine)
                }

            }
        }
        .sfCard()
    }

    private func shareNow() {
        let incidentId = incident.incident.id
        let started = model.sosLocationSharing.startSharing(incidentId: incidentId) { location in
            model.sosShareLocation(incidentId: incidentId,
                                   latitude: location.coordinate.latitude,
                                   longitude: location.coordinate.longitude,
                                   accuracy: max(location.horizontalAccuracy, 0))
        }
        if !started, !model.sosLocationSharing.isAuthorized {
            showPermissionHelp = true
        }
    }

    private func displayName(for deviceId: String) -> String {
        if deviceId == myDeviceId { return "Te" }
        if let alias = incident.responses.first(where: { $0.senderId == deviceId })?.senderAlias {
            return alias
        }
        if let alias = incident.primaryClaims.first(where: { $0.claimantId == deviceId })?.claimantAlias {
            return alias
        }
        return "Másik szülő"
    }

}

// MARK: Chat section

private struct SosChatSection: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String
    let freeTextAllowed: Bool
    @State private var freeText = ""

    var body: some View {
        let isActive = incident.incident.isActive
        let messages = incident.chat

        VStack(alignment: .leading, spacing: 12) {
            SfHeader("Üzenetek")

            if messages.isEmpty {
                Text("Még nincs üzenet. A gyorsválaszok a gyerek telefonján is megjelennek.")
                    .font(.subheadline)
                    .foregroundStyle(SfPalette.ink2)
            } else {
                ForEach(messages, id: \.id) { msg in
                    chatBubble(msg)
                }
            }

            if isActive {
                Divider().overlay(SfPalette.hairline)
                Text("Gyorsválasz")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(SfPalette.ink2)
                FlowLayout(spacing: 8, lineSpacing: 8) {
                    ForEach(SosQuickReply.allCases, id: \.self) { reply in
                        Button {
                            model.sosSendChat(incidentId: incident.incident.id,
                                              kind: .quickReply, text: reply.rawValue)
                        } label: {
                            Text(SosLabels.quickReply(reply))
                                .font(.subheadline.weight(.medium))
                        }
                        .buttonStyle(.bordered)
                        .buttonBorderShape(.capsule)
                        .controlSize(.small)
                        .tint(SfPalette.sand)
                    }
                }

                if freeTextAllowed {
                    HStack(spacing: 8) {
                        TextField("Szabad szöveg (max \(SosRules.maxFreeTextChars))", text: $freeText, axis: .vertical)
                            .textFieldStyle(.roundedBorder)
                            .lineLimit(1...4)
                            .onChange(of: freeText) { _, v in
                                if v.count > SosRules.maxFreeTextChars {
                                    freeText = String(v.prefix(SosRules.maxFreeTextChars))
                                }
                            }
                        Button {
                            let text = freeText.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !text.isEmpty else { return }
                            model.sosSendChat(incidentId: incident.incident.id,
                                              kind: .freeText, text: text)
                            freeText = ""
                        } label: {
                            Image(systemName: "paperplane.fill")
                        }
                        .buttonStyle(.borderedProminent)
                        .buttonBorderShape(.circle)
                        .tint(SfPalette.terraButton)
                        .disabled(freeText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityLabel("Üzenet küldése")
                    }
                    Text("A szabad szöveg azért érhető el, mert a gyerek telefonja jelzi, hogy fogadja (sos2_free_text). Az új verziók ezt alapból jelzik; régebbi gyerektelefonon továbbra is csak a gyorsválaszok mennek.")
                        .font(.caption)
                        .foregroundStyle(SfPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            } else {
                Text("A lezárt eseményhez már nem lehet üzenetet küldeni.")
                    .font(.footnote)
                    .foregroundStyle(SfPalette.muted)
            }
        }
        .sfCard()
    }

    @ViewBuilder
    private func chatBubble(_ msg: SosChatMessage) -> some View {
        let isMine = msg.senderId == myDeviceId
        HStack {
            if isMine { Spacer(minLength: 40) }
            VStack(alignment: isMine ? .trailing : .leading, spacing: 2) {
                HStack(spacing: 4) {
                    if !isMine {
                        Text(displayName(for: msg.senderId, alias: msg.senderAlias))
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(SfPalette.ink2)
                    }
                    Text(chatText(msg))
                        .font(.subheadline)
                        .foregroundStyle(isMine ? SfPalette.onTerra : SfPalette.ink)
                }
                .padding(.horizontal, 12).padding(.vertical, 8)
                .background {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(isMine ? SfPalette.terraButton : SfPalette.raised)
                }
                Text(Fmt.signalTime(msg.atMillis))
                    .font(.caption2)
                    .foregroundStyle(SfPalette.muted)
            }
            if !isMine { Spacer(minLength: 40) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(isMine ? "Te" : displayName(for: msg.senderId, alias: msg.senderAlias)): \(chatText(msg)), \(Fmt.signalTime(msg.atMillis))")
    }

    private func chatText(_ msg: SosChatMessage) -> String {
        switch msg.kind {
        case .quickReply:
            return SosQuickReply.fromWire(msg.text).map(SosLabels.quickReply) ?? msg.text
        case .freeText:
            return msg.text
        }
    }

    private func displayName(for deviceId: String, alias: String?) -> String {
        if deviceId == myDeviceId { return "Te" }
        return alias ?? (deviceId == incident.incident.createdBy ? model.childName : "Másik szülő")
    }
}

// MARK: Resolved summary

private struct SosResolvedSummary: View {
    let incident: SosIncidentState
    let myDeviceId: String
    let now: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SfHeader("Összefoglaló")
            let latest = incident.latestResponses()
            if !latest.isEmpty {
                Text("Válaszok")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(SfPalette.ink2)
                ForEach(latest, id: \.id) { event in
                    HStack(spacing: 8) {
                        Image(systemName: SosLabels.responseSymbol(event.response))
                            .foregroundStyle(SosLabels.responseColor(event.response))
                            .frame(width: 20)
                        Text(event.senderId == myDeviceId ? "Te" : (event.senderAlias ?? "Másik szülő"))
                            .font(.subheadline)
                            .foregroundStyle(SfPalette.ink)
                        Text(SosLabels.response(event.response))
                            .font(.subheadline)
                            .foregroundStyle(SfPalette.ink2)
                        Spacer()
                        Text(Fmt.signalTime(event.atMillis))
                            .font(.caption)
                            .foregroundStyle(SfPalette.muted)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            if let primary = incident.primaryClaims.first(where: { $0.status == .accepted }) {
                Divider().overlay(SfPalette.hairline)
                HStack(spacing: 8) {
                    Image(systemName: "person.fill.checkmark")
                        .foregroundStyle(SfPalette.positive)
                    Text("Elsődleges segítő: \(primary.claimantId == myDeviceId ? "Te" : (primary.claimantAlias ?? "Másik szülő"))")
                        .font(.subheadline)
                        .foregroundStyle(SfPalette.ink)
                }
                .accessibilityElement(children: .combine)
            }
        }
        .sfCard()
    }
}
