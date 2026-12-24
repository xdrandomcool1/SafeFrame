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
        .sfPageBackground(quiet: true)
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
        return parts.isEmpty ? (incident.incident.isActive ? "Még nincs válasz" : "Nem érkezett válasz") : parts.joined(separator: " · ")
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

/// One incident: who asks and my four answers on one sand card, who helps (everyone's latest response
/// with the primary claims, competing ones always visible), the dispatcher demo, the opt-in one-shot
/// location, the messages. Writing is pinned to the foot of the page while the incident is active.
struct SosIncidentDetailScreen: View {
    @Environment(AppModel.self) private var model
    let incidentId: String
    @State private var showLocationPermissionHelp = false
    @State private var scroll = ScrollPosition(edge: .top)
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
                SosStatusCard(incident: incident, childName: model.childName, myDeviceId: model.myDeviceId)
                    .sfReveal(0)

                SosHelpersCard(incident: incident, myDeviceId: model.myDeviceId, now: now)
                    .sfReveal(1)

                // 4.1.0 dispatcher demo (SIMULÁCIÓ – DEMÓ): status, ETA, witness line, chat.
                if let band = DispatcherPresentation.band(for: inc.id, in: model.state), band.status != nil {
                    DispatcherBandView(band: band).sfCard()
                        .sfReveal(2)
                }

                if isActive {
                    SosLocationCard(incident: incident, myDeviceId: model.myDeviceId,
                                    now: now, showPermissionHelp: $showLocationPermissionHelp)
                        .sfReveal(3)

                    SosMessages(incident: incident, myDeviceId: model.myDeviceId)
                        .sfReveal(4)
                }
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.top, 4)
            .padding(.bottom, 24)
            .animation(still ? .easeInOut(duration: 0.15) : SfEase.arrive, value: incident.responses.count)
            .animation(still ? .easeInOut(duration: 0.15) : SfEase.arrive, value: incident.chat.count)
        }
        .scrollPosition($scroll)
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .sfPageBackground()
        .safeAreaBar(edge: .bottom, spacing: 0) {
            if isActive {
                SosReplyBar(incidentId: inc.id, freeTextAllowed: freeTextAllowed) {
                    // My message lands at the foot of the page: show it.
                    if still { scroll.scrollTo(edge: .bottom) } else { withAnimation(SfEase.soft(0.5)) { scroll.scrollTo(edge: .bottom) } }
                }
                .id(inc.id) // never carry a free-text draft into another child's incident
            }
        }
        .navigationTitle(inc.isActive ? "SOS" : "SOS lezárva")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await model.syncOnce() }
    }
}

// MARK: Status and my answer

/// Who asks for help and since when; while it is active, my answer as four tiles (as on "Ma").
private struct SosStatusCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dts
    let incident: SosIncidentState
    let childName: String
    let myDeviceId: String

    var body: some View {
        let inc = incident.incident
        let mine = incident.latestResponses().first { $0.senderId == myDeviceId }?.response
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 14) {
                Image(systemName: inc.isActive ? "sos.circle.fill" : "checkmark.circle.fill")
                    .font(.system(size: 46))
                    .foregroundStyle(inc.isActive ? SfPalette.paperSerious : SfPalette.paperOk)
                    .symbolEffect(.bounce, options: .nonRepeating, value: inc.isActive ? inc.createdAt : 0)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(inc.isActive ? "\(childName) segítséget kér" : "Az SOS lezárult")
                        .sfDisplay(28, relativeTo: .title1)
                        .foregroundStyle(SfPalette.paperInk)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Text(meta(inc))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(inc.isActive ? SfPalette.paperSerious : SfPalette.paperSec)
                }
            }
            if inc.isActive {
                let layout = dts.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    ForEach([SosResponse.going, .canGo, .cannotGo, .seen], id: \.self) { response in
                        tile(response, active: mine == response)
                    }
                }
            }
        }
        .sfPaper()
        .sfAura(inc.isActive ? .blaze : .sage)
        .accessibilityElement(children: .contain)
    }

    private func meta(_ inc: SosIncident) -> String {
        if inc.isActive { return "Aktív · \(Fmt.signalTime(inc.createdAt))" }
        let when = "Lezárva · \(Fmt.signalTime(inc.resolvedAt ?? inc.createdAt))"
        guard let by = inc.resolvedBy else { return when }
        return "\(when) · \(by == inc.createdBy ? childName : "a család")"
    }

    private func tile(_ response: SosResponse, active: Bool) -> some View {
        Button { model.sosRespond(incidentId: incident.incident.id, response: response) } label: {
            SfTile(active: active) {
                Image(systemName: SosLabels.responseSymbol(response)).font(.title3.weight(.semibold))
                    .foregroundStyle(active ? SfPalette.onTerra : SfPalette.terraButton)
                    .symbolEffect(.bounce, options: .nonRepeating, value: active)
                    .frame(width: dts.isAccessibilitySize ? nil : 26, height: dts.isAccessibilitySize ? nil : 24)
                Text(SosLabels.response(response))
                    .font(dts.isAccessibilitySize ? .body.weight(.semibold) : .caption.weight(.semibold))
                    .multilineTextAlignment(.center)
                    .lineLimit(2, reservesSpace: !dts.isAccessibilitySize)
                    .minimumScaleFactor(0.85)
            }
        }
        .buttonStyle(SfPressStyle())
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

// MARK: Who helps

/// Everyone's latest response and the primary claims in one list, one row per parent. Only the
/// child's phone accepts a claim (4.0 hardening): parents can apply, never hand off or take over, and
/// every pending claim keeps its label, so competing ones are always visible.
private struct SosHelpersCard: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String
    let now: Int64

    private struct Helper: Identifiable {
        let id: String
        let name: String
        let response: SosResponseEvent?
        let claim: SosPrimaryClaimStatus?
    }

    var body: some View {
        let claims = incident.primaryClaims
        let accepted = claims.first { $0.status == .accepted }
        let pending = claims.filter { $0.status == .pending }
        let list = helpers(accepted: accepted, pending: pending)
        VStack(alignment: .leading, spacing: 14) {
            SfHeader(incident.incident.isActive ? "Ki segít?" : "Ki segített?")
            if list.isEmpty {
                Text(incident.incident.isActive ? "Még senki nem válaszolt." : "Nem érkezett válasz.")
                    .font(.body).foregroundStyle(SfPalette.ink2)
            }
            ForEach(list) { row($0) }
            if incident.incident.isActive { claim(accepted: accepted, pending: pending) }
        }
        .sfCard()
    }

    private func helpers(accepted: SosPrimaryClaim?, pending: [SosPrimaryClaim]) -> [Helper] {
        let responses = incident.latestResponses()
        let open = (accepted.map { [$0] } ?? []) + pending
        var ids: [String] = []
        for id in open.map(\.claimantId) + responses.map(\.senderId) where !ids.contains(id) { ids.append(id) }
        return ids.map { id in
            let r = responses.first { $0.senderId == id }
            let c = open.first { $0.claimantId == id }
            return Helper(id: id, name: id == myDeviceId ? "Te" : r?.senderAlias ?? c?.claimantAlias ?? "Másik szülő",
                          response: r, claim: c?.status)
        }
    }

    private func row(_ h: Helper) -> some View {
        HStack(spacing: 12) {
            Image(systemName: h.response.map { SosLabels.responseSymbol($0.response) } ?? "person.fill")
                .font(.body.weight(.semibold))
                .foregroundStyle(h.response.map { SosLabels.responseColor($0.response) } ?? SfPalette.ink2)
                .frame(width: 38, height: 38)
                .background(SfPalette.raised, in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(h.name).font(.body.weight(.semibold)).foregroundStyle(SfPalette.ink)
                if let r = h.response {
                    Text("\(SosLabels.response(r.response)) · \(incident.incident.isActive ? Fmt.relative(r.atMillis, now: now) : Fmt.signalTime(r.atMillis))")
                        .font(.subheadline).foregroundStyle(SfPalette.ink2)
                }
            }
            Spacer(minLength: 4)
            if let claim = h.claim {
                let color = SosLabels.claimStatusColor(claim)
                Text(claim == .accepted ? "Elsődleges" : "Jelentkezett")
                    .font(.caption.weight(.semibold)).foregroundStyle(color)
                    .padding(.horizontal, 10).padding(.vertical, 5)
                    .background(color.opacity(0.15), in: Capsule())
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// Claim button only — no handoff, no takeover (4.0 hardening).
    @ViewBuilder private func claim(accepted: SosPrimaryClaim?, pending: [SosPrimaryClaim]) -> some View {
        let mine = pending.contains { $0.claimantId == myDeviceId }
        if accepted?.claimantId == myDeviceId {
            note("Te vagy az elsődleges segítő.", "checkmark.shield.fill", SfPalette.positive)
        } else {
            if !mine {
                SecondaryButton(title: accepted == nil ? "Én megyek elsődlegesen" : "Én is jelentkezem", symbol: "person.fill.checkmark") {
                    model.sosClaimPrimary(incidentId: incident.incident.id)
                }
            }
            note(pending.count > 1 ? "Többen jelentkeztek. A gyerek telefonja választ."
                                   : "Az elsődleges segítőt a gyerek telefonja hagyja jóvá.",
                 "checkmark.shield", pending.count > 1 ? SfPalette.attention : SfPalette.muted)
        }
    }

    private func note(_ text: String, _ symbol: String, _ color: Color) -> some View {
        Label(text, systemImage: symbol).font(.footnote).foregroundStyle(color)
            .fixedSize(horizontal: false, vertical: true)
    }
}

// MARK: Location section

/// This iPhone's position for the child's phone: one fix per tap, only with the app open, expiring.
private struct SosLocationCard: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String
    let now: Int64
    @Binding var showPermissionHelp: Bool

    var body: some View {
        let sharing = model.sosLocationSharing
        let on = sharing.sharingIncidentId == incident.incident.id && sharing.sharingFamilyId == model.selectedFamilyId
        let latest = incident.locationShares.filter { $0.senderId == myDeviceId && !$0.isExpired(now: now) }
            .max { $0.atMillis < $1.atMillis }
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                Image(systemName: "location.fill")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(on && latest != nil ? SfPalette.positive : SfPalette.ink2)
                    .frame(width: 38, height: 38)
                    .background(SfPalette.raised, in: Circle())
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title(on: on, latest: latest)).font(.body.weight(.semibold)).foregroundStyle(SfPalette.ink)
                    Text(detail(on: on, latest: latest)).font(.subheadline).foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityElement(children: .combine)
            AdaptiveStack(spacing: 10) {
                SecondaryButton(title: on ? "Frissítem" : "Helyzetem elküldése", symbol: on ? "arrow.clockwise" : "paperplane.fill") { shareNow() }
                    .accessibilityHint("Egyetlen helyzetet küld a gyerek telefonjára; nem kezd folyamatos megosztást")
                if on {
                    SecondaryButton(title: "Leállítom", symbol: "stop.fill") { model.sosStopLocationSharing() }
                        .accessibilityHint("Több helyzetet nem osztasz meg; a korábbi a lejáratáig látható marad")
                }
            }
            if let error = sharing.lastError {
                AdaptiveStack(spacing: 8) {
                    Label(error, systemImage: "exclamationmark.triangle.fill").font(.footnote).foregroundStyle(SfPalette.attention)
                    if !sharing.isAuthorized {
                        Button("Beállítások") { showPermissionHelp = true }
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(SfPalette.terra)
                    }
                }
            }
        }
        .sfCard()
    }

    private func title(on: Bool, latest: SosLocationShare?) -> String {
        guard on else { return "Küldd el, hol vagy" }
        return latest == nil ? "Helyzet lekérése…" : "Elküldve \(model.childName) telefonjára"
    }

    private func detail(on: Bool, latest: SosLocationShare?) -> String {
        if on, let latest { return "\(Fmt.relative(latest.atMillis, now: now)) · \(Fmt.signalTime(latest.expiresAt))-ig látszik, magától nem frissül" }
        return "Egyetlen helyzet, amíg nyitva van az app. Nem követés, és magától lejár."
    }

    private func shareNow() {
        let incidentId = incident.incident.id
        let targetFamilyId = model.selectedFamilyId
        let started = model.sosLocationSharing.startSharing(incidentId: incidentId, familyId: targetFamilyId) { location in
            model.sosShareLocation(incidentId: incidentId,
                                   latitude: location.coordinate.latitude,
                                   longitude: location.coordinate.longitude,
                                   accuracy: max(location.horizontalAccuracy, 0),
                                   familyId: targetFamilyId)
        }
        if !started, !model.sosLocationSharing.isAuthorized {
            showPermissionHelp = true
        }
    }
}

// MARK: Messages

/// The family's messages in this incident. Writing is in the bar under the page (SosReplyBar).
private struct SosMessages: View {
    @Environment(AppModel.self) private var model
    let incident: SosIncidentState
    let myDeviceId: String

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            SfHeader("Üzenetek")
            if incident.chat.isEmpty {
                Text("Amit itt írsz, a gyerek telefonján is megjelenik.")
                    .font(.subheadline).foregroundStyle(SfPalette.muted)
            }
            ForEach(incident.chat, id: \.id) { msg in
                ChatBubble(text: text(msg), sender: sender(msg), mine: msg.senderId == myDeviceId, time: Fmt.signalTime(msg.atMillis))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 4)
        .padding(.top, 10)
    }

    private func text(_ msg: SosChatMessage) -> String {
        switch msg.kind {
        case .quickReply:
            return SosQuickReply.fromWire(msg.text).map(SosLabels.quickReply) ?? msg.text
        case .freeText:
            return msg.text
        }
    }

    private func sender(_ msg: SosChatMessage) -> String {
        msg.senderAlias ?? (msg.senderId == incident.incident.createdBy ? model.childName : "Másik szülő")
    }
}

/// Always within reach while the incident is active: the fixed quick replies in one row, and the text
/// field when the incident creator's phone takes free text (`sos2_free_text`, checked again in AppModel).
private struct SosReplyBar: View {
    @Environment(AppModel.self) private var model
    let incidentId: String
    let freeTextAllowed: Bool
    let sent: () -> Void

    var body: some View {
        VStack(spacing: 10) {
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(SosQuickReply.allCases, id: \.self) { reply in
                        Button(SosLabels.quickReply(reply)) {
                            model.sosSendChat(incidentId: incidentId, kind: .quickReply, text: reply.rawValue)
                            sent()
                        }
                        .font(.subheadline.weight(.medium))
                        .buttonStyle(.glass)
                        .buttonBorderShape(.capsule)
                        .tint(SfPalette.ink)
                        .accessibilityHint("Gyorsválasz küldése")
                    }
                }
                .padding(.horizontal, Sf.gutter)
            }
            .scrollIndicators(.hidden)
            .scrollClipDisabled()
            Group {
                if freeTextAllowed {
                    ChatComposer(placeholder: "Üzenet a családnak", limit: SosRules.maxFreeTextChars, sendLabel: "Üzenet küldése") {
                        model.sosSendChat(incidentId: incidentId, kind: .freeText, text: $0)
                        sent()
                    }
                } else {
                    Text("A gyerek telefonja most csak gyorsválaszt fogad.").font(.footnote).foregroundStyle(SfPalette.ink2)
                }
            }
            .padding(.horizontal, Sf.gutter)
        }
        .padding(.top, 24)
        .padding(.bottom, 8)
        .background {
            LinearGradient(stops: [.init(color: SfPalette.page.opacity(0), location: 0),
                                   .init(color: SfPalette.page.opacity(0.92), location: 0.18),
                                   .init(color: SfPalette.page, location: 0.5)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea(edges: .bottom)
                .allowsHitTesting(false)
        }
    }
}
