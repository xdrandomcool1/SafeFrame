import MapKit
import SafeFrameParentKit
import SwiftUI

/// "Ma": what needs the parent first (SOS, a time request, protection trouble, offline), then the
/// child's day on ONE glass card (state, the time left in the ring, the three quick actions), what
/// waits on the child's phone, and one card with the signals and the way to the day summary. The
/// page is titled with the child's name (the tab says "Ma"). Pull down to sync.
///
/// 4.2.1: the page has one light (`sfAura`), and it stands behind whatever matters most now: an SOS,
/// then the first request, then a protection that is off or stopped, otherwise the child's day.
struct TodayScreen: View {
    @Environment(AppModel.self) private var model
    @State private var answering: TimeRequest?
    @State private var seenBefore: Int64 = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let s = model.state
        let now = model.now
        let name = model.childName
        let openRequests = s.openRequests(now: now)
        let request = openRequests.first
        // 4.0.3: a closed SOS leaves "Ma" at once, not an hour later.
        let sos = SosMapRules.newestSos(in: s, now: now)
            .flatMap { SosRules.signalClosed(atMillis: $0.atMillis, incidents: s.sosIncidents) ? nil : $0 }
        // 4.0 SOS 2.0: active shared incidents (responses, primary claim, chat, location sharing).
        let activeSosIncidents = s.sosIncidents.filter { $0.incident.isActive }
        // 1.6.0: cards that come and go (SOS, a request, the protection alert, offline) move only
        // when motion is allowed; with Reduce Motion or Low Power Mode they cross-fade.
        let still = reduceMotion || MotionPolicy.shared.lowPower
        let change: Animation = still ? .easeInOut(duration: 0.15) : SfEase.arrive
        let lit = lit(sos: sos != nil || !activeSosIncidents.isEmpty, request: request, state: s)
        ScrollView {
            VStack(spacing: Sf.gap) {
                // 4.0: attention first — ONE SOS card (the signal's own map and the active
                // SOS 2.0 incidents together, never two separate SOS cards), then requests,
                // protection, offline.
                if sos != nil || !activeSosIncidents.isEmpty {
                    SosAttentionCard(signal: sos, incidents: activeSosIncidents, name: name)
                        .sfAura(lit == .sos ? .blaze : nil)
                        .transition(still ? .opacity : .move(edge: .top).combined(with: .opacity))
                }
                // 4.1.0 dispatcher demo: a dispatcher incident with no SOS 2.0 incident here gets
                // its own card; resolved ones leave "Ma".
                ForEach(dispatcherCards) { band in
                    DispatcherStandaloneCard(band: band)
                        .transition(still ? .opacity : .move(edge: .top).combined(with: .opacity))
                }
                ForEach(openRequests) { req in
                    RequestCard(request: req, name: name) { answering = req }
                        .sfAura(lit == .request && req.id == request?.id ? .dawn : nil)
                        .transition(still ? .opacity : .asymmetric(insertion: .move(edge: .top).combined(with: .opacity),
                                                                   removal: .scale(scale: 0.92).combined(with: .opacity)))
                }
                ProtectionAlert(state: s, still: still, lit: lit == .protection)
                if model.offline && !model.isDemo {
                    OfflineNotice(lastSyncAt: s.lastSyncAt, now: now)
                        .transition(still ? .opacity : .move(edge: .top).combined(with: .opacity))
                }
                if s.familyChildren >= 2 { SharedFamilyCard(children: s.familyChildren) }
                DayCard(state: s, now: now, lit: lit == .day).sfReveal(0)
                    .zIndex(lit == .day ? -1 : 0)
                ChildPhoneAlerts(state: s, name: name, now: now).sfReveal(1)
                ActivityCard(state: s, seenBefore: seenBefore, now: now).sfReveal(2)
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.top, 4)
            .padding(.bottom, 24)
            .animation(change, value: openRequests.map(\.id))
            .animation(change, value: sos?.id)
            .animation(change, value: s.sosIncidents.filter { $0.incident.isActive }.map { $0.incident.id })
            .animation(change, value: model.offline)
            .animation(change, value: protectionStatus(s))
            .animation(change, value: dispatcherCards.map(\.incidentId))
        }
        .scrollIndicators(.hidden)
        .refreshable { await model.syncOnce() }
        .sfPageBackground()
        .navigationTitle(name)
        .toolbarTitleDisplayMode(.inlineLarge)
        .toolbar {
            // The avatar is itself a picture: no glass capsule behind it.
            ToolbarItem(placement: .topBarTrailing) { ChildMenu() }
                .sharedBackgroundVisibility(.hidden)
        }
        .onAppear {
            seenBefore = s.signalsSeenAt
            model.markSignalsSeen()
            // Simulator screenshots: `-sfSos YES` makes the demo child send an SOS (with its
            // position) at once, so the SOS card and its map can be captured.
            if UserDefaults.standard.bool(forKey: "sfSos"), model.isDemo { model.demoSOS() }
        }
        .onChange(of: s.signals.first?.atMillis) { _, _ in model.markSignalsSeen() }
        .onChange(of: model.openRequestId) { _, id in openFromNotification(id) }
        .onChange(of: request?.id) { _, id in
            // Simulator screenshots: `-sfSheet request` opens the sheet once the demo child asks.
            if id != nil, let r = request, UserDefaults.standard.string(forKey: "sfSheet") == "request" { answering = r }
        }
        .onAppear { openFromNotification(model.openRequestId) }
        .sheet(item: $answering) { r in ApproveRequestSheet(request: r) }
    }

    private enum Lit { case sos, request, protection, day }

    private func lit(sos: Bool, request: TimeRequest?, state: ParentState) -> Lit {
        if sos { return .sos }
        if request != nil { return .request }
        switch protectionStatus(state) {
        case .off, .stopped: return .protection
        case .running, .unknown: return .day
        }
    }

    private var dispatcherCards: [DispatcherBand] { DispatcherPresentation.standalone(in: model.state) }

    private func openFromNotification(_ id: Int64?) {
        guard let id else { return }
        if let r = model.state.requests.first(where: { $0.id == id && $0.status == .pending }) { answering = r }
        model.openRequestId = nil
    }
}

/// The child's initial in the navigation bar: switching and adding a child, nothing else (4.0.0:
/// sync is pull-to-refresh, the child's phone and the demo controls live in Beállítások). Hidden
/// when there is nothing to switch or add (a single-child iPhone, demo mode).
private struct ChildMenu: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if model.children.count > 1 || model.canAddChild {
            Menu {
                if model.children.count > 1 {
                    Section("Gyerek") { ChildPicker() }
                }
                if model.canAddChild {
                    Button("Gyerek hozzáadása", systemImage: "plus") { model.addingChild = true }
                }
            } label: {
                Avatar(name: model.childName, size: 32)
            }
            .accessibilityLabel("\(model.childName): gyerek váltása vagy hozzáadása")
        }
    }
}

/// 4.0: ONE SOS attention card on "Ma" — never two separate SOS cards. It shows the legacy
/// signal's OWN position on a small in-card map (when the signal carries a valid fix, with that
/// fix's freshness said honestly; a tap opens the Térkép tab focused on those same coordinates,
/// Útvonal as the secondary external action on the same point) AND the active SOS 2.0 incidents
/// with their response/primary/chat state. The incident detail sheet (responses, primary claim,
/// chat, location sharing) opens from the „Összes SOS esemény" link (Route.sosIncidents).
private struct SosAttentionCard: View {
    @Environment(AppModel.self) private var model
    let signal: SafetySignal?
    let incidents: [SosIncidentState]
    let name: String

    var body: some View {
        let now = model.now
        let loc = signal.flatMap { SosMapRules.mapLocation(of: $0) }
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: "sos.circle.fill").font(.title2).foregroundStyle(SfPalette.paperSerious)
                    .symbolEffect(.bounce, options: .nonRepeating, value: signal?.atMillis ?? incidents.first?.incident.createdAt ?? 0)
                Text(title).sfDisplay(25, relativeTo: .title2).foregroundStyle(SfPalette.paperInk)
                Spacer(minLength: 0)
                if let signal {
                    Text(Fmt.signalTime(signal.atMillis)).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.paperSerious)
                        .accessibilityLabel("SOS ideje: \(Fmt.signalTime(signal.atMillis))")
                }
            }
            if let loc, let signal {
                Button { model.focusSos(signal) } label: {
                    SosMapPreview(location: loc, name: name)
                }
                .buttonStyle(.plain)
                .accessibilityHint("Megnyitja a Térkép fület az SOS helyszínén")
                Text(freshness(loc, now: now))
                    .font(.footnote)
                    .foregroundStyle(SosMapRules.isStale(loc, now: now) ? SfPalette.paperSerious : SfPalette.paperSec)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: 10) {
                    Button { model.focusSos(signal) } label: {
                        Label("Térképen", systemImage: "map").fontWeight(.semibold).frame(maxWidth: .infinity)
                    }
                    // One red action per card: with an active incident it is the answer below.
                    .buttonStyle(SfCapsuleStyle(kind: incidents.isEmpty ? .prominent(SfPalette.paperSerious) : .quiet))
                    if let url = directionsURL(loc) {
                        Link(destination: url) {
                            Label("Útvonal", systemImage: "arrow.triangle.turn.up.right.diamond")
                                .fontWeight(.medium).frame(maxWidth: .infinity)
                        }
                        .buttonStyle(SfCapsuleStyle(kind: .quiet))
                    }
                }
                .padding(.top, 4)
            }
            if !incidents.isEmpty {
                if loc != nil { Divider().overlay(SfPalette.paperInk.opacity(0.12)) }
                ForEach(incidents.prefix(3), id: \.incident.id) { incident in
                    SosIncidentSummaryLine(incident: incident, now: now, myDeviceId: model.myDeviceId)
                    // 4.1.0 dispatcher demo: the dispatcher band of this incident (status, ETA,
                    // witness line, chat + reply), only when the dispatcher sent a status for it.
                    if let band = DispatcherPresentation.band(for: incident.incident.id, in: model.state), band.status != nil {
                        DispatcherBandView(band: band, onPaper: true)
                            .padding(12)
                            .background(SfPalette.paperInk.opacity(0.05), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                    if incident.incident.id != incidents.prefix(3).last?.incident.id {
                        Divider().overlay(SfPalette.paperInk.opacity(0.12))
                    }
                }
                NavigationLink(value: Route.sosIncidents) {
                    Label("Összes SOS esemény", systemImage: "arrow.right.circle")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(SfCapsuleStyle(kind: .prominent(SfPalette.paperSerious)))
                .padding(.top, 4)
            }
        }
        .sfPaper()
        .accessibilityElement(children: .contain)
    }

    private var title: String {
        if signal != nil { return "\(name) segítséget kért" }
        return incidents.count == 1 ? "\(name) SOS-t küldött" : "\(name): \(incidents.count) aktív SOS"
    }

    /// The freshness of the SOS fix itself — the signal may carry an older position than itself.
    private func freshness(_ loc: ChildLocation, now: Int64) -> String {
        let base = "A jelzés helye: \(Fmt.signalTime(loc.atMillis)) (\(Fmt.relative(loc.atMillis, now: now)))"
        return SosMapRules.isStale(loc, now: now) ? base + " – régi adat, lehet, hogy a telefon azóta máshol van" : base
    }
}

/// One line in the Today card: time, my response, primary responder, message count.
private struct SosIncidentSummaryLine: View {
    let incident: SosIncidentState
    let now: Int64
    let myDeviceId: String

    var body: some View {
        let latest = incident.latestResponses()
        let mine = latest.first { $0.senderId == myDeviceId }
        let primary = incident.primaryResponderId
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(Fmt.signalTime(incident.incident.createdAt))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(SfPalette.paperInk)
                Text(summary(latest: latest, mine: mine, primary: primary))
                    .font(.footnote)
                    .foregroundStyle(SfPalette.paperSec)
                    .lineLimit(2)
            }
            Spacer(minLength: 4)
            if incident.incident.isActive {
                Text("AKTÍV")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(SfPalette.cream)
                    .padding(.horizontal, 6).padding(.vertical, 2)
                    .background(SfPalette.paperSerious, in: Capsule())
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func summary(latest: [SosResponseEvent], mine: SosResponseEvent?, primary: String?) -> String {
        var parts: [String] = []
        if let mine { parts.append("Te: \(SosLabels.response(mine.response))") }
        let others = latest.filter { $0.senderId != myDeviceId }.count
        if others > 0 { parts.append("\(others) másik szülő") }
        if let primary {
            parts.append(primary == myDeviceId ? "Te viszed" : "Más viszi")
        } else if incident.competingClaims.count > 1 {
            parts.append("\(incident.competingClaims.count) versengő igénylés")
        }
        if !incident.chat.isEmpty { parts.append("\(incident.chat.count) üzenet") }
        return parts.isEmpty ? "Még nincs válasz" : parts.joined(separator: " · ")
    }
}

/// The SOS position on a small, fixed map: the signal's own fix with its accuracy circle, on the
/// sand card's light style. Not interactive — the whole preview is one button.
private struct SosMapPreview: View {
    let location: ChildLocation
    let name: String

    var body: some View {
        let c = CLLocationCoordinate2D(latitude: location.latitude, longitude: location.longitude)
        let region = MKCoordinateRegion(center: c, latitudinalMeters: 700, longitudinalMeters: 700)
        Map(position: .constant(.region(region)), interactionModes: []) {
            MapCircle(center: c, radius: max(location.accuracy, 10))
                .foregroundStyle(SfPalette.paperSerious.opacity(0.16))
                .stroke(SfPalette.paperSerious.opacity(0.55), lineWidth: 1.5)
            Annotation(name, coordinate: c, anchor: .center) {
                Avatar(name: name, size: 30)
                    .overlay { Circle().strokeBorder(SfPalette.paperSerious, lineWidth: 3) }
                    .shadow(color: .black.opacity(0.35), radius: 5, y: 2)
            }
            .annotationTitles(.hidden)
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
        .mapControls { }
        .frame(height: 150)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .accessibilityLabel("Térkép: az SOS jelzés helyszíne")
    }
}

/// Apple Maps directions to one exact position (the SOS one when that is what is shown). The
/// coordinates leave the phone only in this explicit action.
func directionsURL(_ l: ChildLocation) -> URL? {
    guard l.isValid else { return nil }
    return URL(string: "https://maps.apple.com/?daddr=\(l.latitude),\(l.longitude)")
}

/// A waiting request on sand: either extra time ("Bence több időt kér") or a protection break
/// ("Bence szünetet kér · A szünetnél kikapcsolódik a védelem.").
private struct RequestCard: View {
    @Environment(AppModel.self) private var model
    let request: TimeRequest
    let name: String
    let onOpen: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Button(action: onOpen) {
                AdaptiveStack(spacing: 14) {
                    if request.isProtectionPause {
                        Image(systemName: "pause.circle.fill")
                            .font(.title)
                            .foregroundStyle(SfPalette.paperSerious)
                            .frame(minWidth: 44)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("\(name) szünetet kér").sfDisplay(22, relativeTo: .title2).foregroundStyle(SfPalette.paperInk)
                            Text("A szünetnél kikapcsolódik a védelem.")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(SfPalette.paperSerious)
                                .fixedSize(horizontal: false, vertical: true)
                            Text(timeText).font(.footnote).foregroundStyle(SfPalette.paperSec)
                        }
                    } else {
                        VStack(spacing: -2) {
                            Text("+\(request.minutes)").sfNumeral(42, relativeTo: .title1).foregroundStyle(SfPalette.terraButton)
                            Text("perc").font(.caption.weight(.semibold)).foregroundStyle(SfPalette.paperMuted)
                        }
                        .frame(minWidth: 56)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(name) több időt kér").sfDisplay(22, relativeTo: .title2).foregroundStyle(SfPalette.paperInk)
                            Text(meta).font(.subheadline).foregroundStyle(SfPalette.paperSec)
                        }
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.paperMuted)
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityHint(request.isProtectionPause ? "Részletek: a védelem kikapcsolása" : "Részletek és más időtartam")
            AdaptiveStack(spacing: 10) {
                Button {
                    Haptics.tap()
                    model.answer(request.id, approve: false)
                } label: { Text("Most nem").fontWeight(.medium).frame(maxWidth: .infinity) }
                    .buttonStyle(SfCapsuleStyle(kind: .quiet))
                Button {
                    Haptics.notify()
                    model.answer(request.id, approve: true)
                } label: {
                    Label(request.isProtectionPause ? "Kikapcsolom" : "Mehet", systemImage: "checkmark")
                        .fontWeight(.semibold).frame(maxWidth: .infinity)
                }
                    .buttonStyle(SfCapsuleStyle(kind: .prominent(request.isProtectionPause ? SfPalette.paperSerious : SfPalette.terraButton)))
            }
        }
        .sfPaper()
    }

    private var timeText: String {
        model.now - request.requestedAt < 2 * 60_000 ? "épp most" : Fmt.signalTime(request.requestedAt)
    }

    private var meta: String {
        [request.reason.map(Labels.reason), timeText].compactMap { $0 }.joined(separator: " · ")
    }
}

private enum ProtectionStatus { case running, stopped, unknown, off }

private func protectionStatus(_ s: ParentState) -> ProtectionStatus {
    if !s.protection.enabled { return .off }
    switch s.childProtectionRunning {
    case true?: return .running
    case false?: return .stopped
    case nil: return .unknown
    }
}

/// Only when the protection is off or stopped: the card says so and offers the fix. When it runs,
/// the day card's status line says it quietly.
private struct ProtectionAlert: View {
    @Environment(AppModel.self) private var model
    let state: ParentState
    var still = false
    var lit = false

    var body: some View {
        switch protectionStatus(state) {
        case .off:
            card(title: "A védelem ki van kapcsolva",
                 text: "Amíg nincs bekapcsolva, a gyerek telefonján semmi nem takaródik el.",
                 action: "Védelem bekapcsolása") {
                if state.protectionPauseActive {
                    model.resumeAllProtection()
                } else {
                    var p = state.protection; p.enabled = true; model.updateProtection(p)
                }
            }
        case .stopped:
            card(title: "A védelem leállt a gyerek telefonján",
                 text: "Be van kapcsolva, de a gyerek telefonján most nem fut. Ott egyszer újra engedélyezni kell a képernyő elemzését.",
                 action: "Beállítás újraküldése") { model.updateProtection(state.protection) }
        case .running, .unknown:
            EmptyView()
        }
    }

    private func card(title: String, text: String, action: String, run: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: "exclamationmark.shield.fill").foregroundStyle(SfPalette.attention).font(.title3)
                Text(title).sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
            }
            Text(text).font(.subheadline).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
            PrimaryButton(title: action, action: run).padding(.top, 2)
        }
        .sfCard()
        .sfAura(lit ? .ash : nil)
        .sfReveal(0)
        .zIndex(lit ? -1 : 0)
        // 1.6.0: off -> stopped -> running swaps in place (the parent's `.animation` drives it).
        .transition(still ? .opacity : .asymmetric(insertion: .move(edge: .top).combined(with: .opacity),
                                                   removal: .scale(scale: 0.95).combined(with: .opacity)))
        .id(title)
    }
}

/// 1.6.0: the relay could not be reached at the last sync. What the parent changes is kept and goes
/// out with the next connection; the figures below are the last ones the child's phone sent.
private struct OfflineNotice: View {
    let lastSyncAt: Int64
    let now: Int64

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            RowIcon(symbol: "icloud.slash", tint: SfPalette.attention)
            VStack(alignment: .leading, spacing: 2) {
                Text("Nincs kapcsolat a szerverrel").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                Text(detail).font(.footnote).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .sfCard()
        .accessibilityElement(children: .combine)
    }

    private var detail: String {
        let since = lastSyncAt > 0 ? " Utoljára \(Fmt.relative(lastSyncAt, now: now)) sikerült." : ""
        return "Amit most beállítasz, a következő kapcsolatnál megy el. Addig a legutóbb kapott adatokat látod." + since
    }
}

/// The child's phone as its heartbeat reports it, only when something is wrong.
private struct ChildPhoneAlerts: View {
    @Environment(AppModel.self) private var model
    let state: ParentState
    let name: String
    let now: Int64

    var body: some View {
        let stale = state.child.isStale(now: now)
        let noUsage = state.childUsageAccess == false
        let outdated = (state.child.versionCode ?? Int.max) < 60
        let todo = state.childNeedsAttentionCount
        if stale || noUsage || outdated || todo > 0 {
            VStack(alignment: .leading, spacing: 14) {
                if stale {
                    line("wifi.slash", "\(name) telefonja régóta nem jelentkezett",
                         "Utoljára \(Fmt.relative(state.child.lastSeenAt, now: now)). Lehet, hogy ki van kapcsolva vagy nincs neten.")
                }
                if noUsage {
                    line("chart.bar.xaxis", "Nincs használati hozzáférés",
                         "Így nem működnek a korlátok, és a védelem minden appot néz. A gyerek telefonján, a szülői módban kapcsolható be.")
                }
                if outdated {
                    line("arrow.down.app", "Régebbi SafeFrame a gyerek telefonján",
                         "Verzió: \(state.child.versionName ?? "?"). Megnyitáskor magától frissül.")
                }
                if todo > 0 && !noUsage {
                    Button { model.open(.childPhone) } label: {
                        HStack {
                            line("checklist", "\(todo) dolog vár beállításra", "A gyerek telefonján kell bekapcsolni.")
                            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.muted)
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                }
            }
            .sfCard()
        }
    }

    private func line(_ symbol: String, _ title: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            RowIcon(symbol: symbol, tint: SfPalette.attention)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                Text(text).font(.footnote).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }
}

/// The child's day on one glass card, read top to bottom in one glance: the phone's state in a word,
/// the time left in the ring (the one hero number), what it is out of, and the three quick actions.
/// A number this phone does not know is a dash, never 0.
private struct DayCard: View {
    let state: ParentState
    let now: Int64
    /// The page's light stands here: nothing more urgent is on the page.
    var lit = true
    /// Grows with every quick action: one wave of light leaves the card, like the envelope does.
    @State private var sent = 0

    /// Today's minutes were reported, and the child's phone can measure them.
    private var known: Bool {
        state.child.lastSeenAt > 0 && state.childUsageAccess != false && state.usedDayKey == LimitPolicy.dayKey(now)
    }

    var body: some View {
        let used = state.usedToday(now: now)
        let limit = LimitPolicy.limitToday(state, now: now)
        let left = LimitPolicy.minutesLeft(state, now: now)
        VStack(spacing: 16) {
            AdaptiveStack(spacing: 8) {
                let status = status
                Label(status.text, systemImage: status.symbol)
                    .font(.subheadline.weight(.semibold)).foregroundStyle(status.color)
                    .contentTransition(.opacity)
                Spacer(minLength: 4)
                phone
            }
            TimeRing(progress: known && limit > 0 ? Double(used) / Double(limit) : 0, size: 232) {
                VStack(spacing: 2) {
                    if known {
                        CountUpText(value: left ?? used, format: Self.figure)
                            .sfNumeral(78, relativeTo: .largeTitle)
                            .foregroundStyle(left == 0 ? SfPalette.negative : SfPalette.figure)
                    } else {
                        Text("–").sfNumeral(78, relativeTo: .largeTitle).foregroundStyle(SfPalette.muted)
                    }
                    Text(unit(left: left, used: used)).font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.ink2)
                }
                // The ring has a fixed size; its figure stops growing where it would hit the arc.
                // The line under it repeats the meaning in words at every text size.
                .dynamicTypeSize(...DynamicTypeSize.large)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spoken(left: left, used: used))
            VStack(spacing: 8) {
                Text(caption(used: used, limit: limit))
                    .font(.subheadline).foregroundStyle(SfPalette.ink2)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                if let mode = modeLine {
                    Label(mode.text, systemImage: mode.symbol)
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(SfPalette.amber)
                        .padding(.horizontal, 12).padding(.vertical, 6)
                        .background(SfPalette.amber.opacity(0.14), in: Capsule())
                }
            }
            QuickActions(state: state, now: now, sent: $sent)
        }
        .frame(maxWidth: .infinity)
        .sfCard(padding: 16)
        .sfAura(lit ? mood : nil, wave: sent)
    }

    /// What the light says about the day: ember while the protection runs, dusk while a pause,
    /// bedtime or school time holds or the time is up, ash without a fresh report.
    private var mood: AuraMood {
        if protectionStatus(state) != .running || state.child.isStale(now: now) || !known { return .ash }
        return modeLine != nil || LimitPolicy.minutesLeft(state, now: now) == 0 ? .dusk : .ember
    }

    /// Battery and last report, quietly in the corner.
    private var phone: some View {
        HStack(spacing: 10) {
            if let b = state.child.batteryPct {
                HStack(spacing: 4) {
                    Image(systemName: state.child.charging == true ? "battery.100percent.bolt" : state.child.batteryLow ? "battery.25percent" : "battery.75percent")
                    Text("\(b)%")
                }
                .foregroundStyle(state.child.batteryLow ? SfPalette.negative : SfPalette.ink2)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Akku: \(b) százalék\(state.child.charging == true ? ", tölt" : "")")
            }
            if state.child.lastSeenAt > 0 {
                Text(Fmt.relative(state.child.lastSeenAt, now: now))
                    .accessibilityLabel("Utolsó jelentés: \(Fmt.relative(state.child.lastSeenAt, now: now))")
            }
        }
        .font(.footnote)
        .foregroundStyle(SfPalette.ink2)
        .lineLimit(1)
    }

    /// The state in a word. "Fut" only when a recent report says so.
    private var status: (text: String, symbol: String, color: Color) {
        if state.child.lastSeenAt == 0 { return ("Még nem jelentkezett", "hourglass", SfPalette.muted) }
        switch protectionStatus(state) {
        case .off: return ("Védelem kikapcsolva", "xmark.shield.fill", SfPalette.negative)
        case .stopped: return ("A védelem leállt", "exclamationmark.shield.fill", SfPalette.negative)
        case _ where state.child.isStale(now: now): return ("Régóta nem jelentkezett", "wifi.slash", SfPalette.attention)
        case .unknown: return ("Védelem: nincs adat", "questionmark.circle", SfPalette.muted)
        case .running: return ("Védelem fut", "checkmark.shield.fill", SfPalette.positive)
        }
    }

    private static func figure(_ m: Int) -> String { m < 60 ? "\(m)" : String(format: "%d:%02d", m / 60, m % 60) }

    private func unit(left: Int?, used: Int) -> String {
        guard known else { return "nincs adat" }
        let u = (left ?? used) < 60 ? "perc" : "óra"
        return left == nil ? "\(u) ma" : "\(u) maradt"
    }

    private func caption(used: Int, limit: Int) -> String {
        if state.child.lastSeenAt == 0 { return "Várjuk az első jelentést a telefonjáról." }
        let allowance = limit > 0 ? "Keret: \(Fmt.minutes(limit))" : "Ma nincs időkeret"
        guard known else { return "A mai idő még nem ismert · \(allowance)" }
        return limit > 0 ? "\(Fmt.minutes(used)) használva · keret \(Fmt.minutes(limit))" : allowance
    }

    private func spoken(left: Int?, used: Int) -> String {
        guard known else { return "A mai képernyőidő még nem ismert" }
        guard let left else { return "Ma \(Fmt.minutes(used)) használva" }
        return left == 0 ? "A mai idő elfogyott" : "Még \(Fmt.minutes(left)) maradt mára"
    }

    private var modeLine: (text: String, symbol: String)? {
        if state.pauseUntil > now {
            return ("Szünet \(Fmt.time(state.pauseUntil))-ig", "pause.circle.fill")
        }
        if state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now: now) { return ("Alvásidő", "moon.fill") }
        if LimitPolicy.isSchoolTime(state.limits, now: now) { return ("Iskolaidő", "graduationcap.fill") }
        return nil
    }
}

/// +15 perc, Szünet (a menu of durations), Alvásidő, at the foot of the day card. Not glass: they
/// are content. At the accessibility text sizes they stack as full-width rows.
private struct QuickActions: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dts
    let state: ParentState
    let now: Int64
    @Binding var sent: Int
    @State private var taps: [String: Int] = [:]

    var body: some View {
        let paused = state.pauseUntil > now
        let bedtime = state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now: now)
        AdaptiveStack(spacing: 8) {
            Button {
                Haptics.notify()
                taps["plus", default: 0] += 1
                sent += 1
                model.quick(.plus15)
            } label: { tile("plus", "+15 perc", active: false, key: "plus") }

            if paused {
                Button {
                    Haptics.notify()
                    sent += 1
                    model.quick(.pauseEnd)
                } label: { tile("play.fill", "Szünet vége", active: true, key: "pause") }
            } else {
                Menu {
                    ForEach(pauseOptions, id: \.0) { option in
                        Button(option.0) { Haptics.notify(); taps["pause", default: 0] += 1; sent += 1; model.quick(.pauseNow, minutes: option.1) }
                    }
                } label: { tile("pause.fill", "Szünet", active: false, key: "pause") }
                    .menuStyle(.button)
                    .accessibilityHint("Meddig tartson")
            }

            Button {
                Haptics.notify()
                taps["bed", default: 0] += 1
                sent += 1
                model.quick(bedtime ? .bedtimeEnd : .bedtimeNow)
            } label: { tile(bedtime ? "sun.max.fill" : "moon.fill", bedtime ? "Alvásidő vége" : "Alvásidő", active: bedtime, key: "bed") }
        }
        .buttonStyle(SfPressStyle())
    }

    private var pauseOptions: [(String, Int?)] {
        let s = model.state
        let morning = s.limits.downtime.enabled ? s.limits.downtime.endMinute : 7 * 60
        let m = LimitPolicy.minuteOfDay(model.now)
        let untilMorning = min(max(m < morning ? morning - m : 24 * 60 - m + morning, 5), ParentReducer.maxPauseMinutes)
        return [("30 percig", 30), ("1 óráig", 60), ("2 óráig", 120), ("Reggel \(Fmt.clock(morning))-ig", untilMorning), ("Amíg ki nem kapcsolom", nil)]
    }

    private func tile(_ symbol: String, _ label: String, active: Bool, key: String) -> some View {
        SfTile(active: active) {
            Image(systemName: symbol).font(.title3.weight(.semibold))
                .foregroundStyle(active ? SfPalette.onTerra : SfPalette.amber)
                .symbolEffect(.bounce, options: .nonRepeating, value: active)
                .symbolEffect(.bounce.up.byLayer, options: .nonRepeating, value: taps[key, default: 0])
                .contentTransition(.symbolEffect(.replace))
                .frame(width: dts.isAccessibilitySize ? nil : 26, height: dts.isAccessibilitySize ? nil : 24)
            Text(label).font(dts.isAccessibilitySize ? .body.weight(.semibold) : .footnote.weight(.semibold))
                .lineLimit(1).minimumScaleFactor(0.8)
        }
    }
}

/// What happened: the latest signals, and one row to the day's summary (the week, the check-ins).
private struct ActivityCard: View {
    let state: ParentState
    let seenBefore: Int64
    let now: Int64
    @Environment(\.sfZoomNamespace) private var zoom

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                SfHeader("Jelzések")
                Spacer()
                if !state.signals.isEmpty {
                    NavigationLink(value: Route.signals) {
                        Text("Összes (\(state.signals.count))").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.amber)
                    }
                }
            }
            if state.signals.isEmpty {
                HStack(alignment: .top, spacing: 12) {
                    RowIcon(symbol: "bell.slash")
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Nincs jelzés").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                        Text("Ha történik valami fontos, itt látod: a témát, sosem a tartalmat.")
                            .font(.footnote).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
                    }
                }
                .accessibilityElement(children: .combine)
            } else {
                ForEach(Array(state.signals.prefix(3).enumerated()), id: \.element.id) { pair in
                    if pair.offset > 0 { Divider().overlay(SfPalette.hairline) }
                    SignalLine(signal: pair.element, isNew: pair.element.atMillis > seenBefore)
                }
            }
            Divider().overlay(SfPalette.hairline)
            NavigationLink(value: Route.daySummary) {
                HStack(spacing: 12) {
                    RowIcon(symbol: "chart.bar.fill", tint: SfPalette.sageLight)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Mai összefoglaló").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                        Text("A nap, a hét és a jelentkezések").font(.footnote).foregroundStyle(SfPalette.ink2)
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.muted)
                }
                .contentShape(.rect)
            }
            .buttonStyle(SfPressStyle())
            .modifier(RowZoomSource(ns: zoom))
        }
        .sfCard()
        .sfZoomSource(.signals, zoom)
    }
}

/// The summary row as the zoom's source: a row, so without the card's rounded clip.
private struct RowZoomSource: ViewModifier {
    let ns: Namespace.ID?
    func body(content: Content) -> some View {
        if let ns { content.matchedTransitionSource(id: Route.daySummary, in: ns) } else { content }
    }
}

struct SignalLine: View {
    let signal: SafetySignal
    var isNew = false
    /// 3.0.0: a tap opens what the signal means and what to do next (SignalGuide).
    @State private var guideOpen = false

    var body: some View {
        Button { guideOpen = true } label: { line }
            .buttonStyle(.plain)
            .accessibilityHint("Mit jelent, és mit tehetsz")
            .sheet(isPresented: $guideOpen) { SignalGuideSheet(signal: signal) }
    }

    private var line: some View {
        HStack(spacing: 12) {
            if signal.category == .explicitImage { PlateMark() } else { RowIcon(symbol: Labels.signalSymbol(signal.category), tint: severityColor(signal.severity)) }
            VStack(alignment: .leading, spacing: 2) {
                Text(Labels.signal(signal.category)).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                HStack(spacing: 0) {
                    Text(Labels.severity(signal.severity)).foregroundStyle(severityColor(signal.severity))
                    Text(" · \(Fmt.signalTime(signal.atMillis))").foregroundStyle(SfPalette.ink2)
                }
                .font(.footnote)
            }
            Spacer(minLength: 8)
            if isNew {
                Text("Új").font(.caption.weight(.bold)).foregroundStyle(SfPalette.onTerra)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(SfPalette.terraButton, in: Capsule())
            }
            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.muted)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

/// 3.0.0: the guide for one signal, from its category alone (the message and the picture never
/// reach this phone). Static text: nothing animates beyond the system sheet.
struct SignalGuideSheet: View {
    @Environment(\.dismiss) private var dismiss
    let signal: SafetySignal

    var body: some View {
        let guide = SignalGuide.of(signal.category)
        NavigationStack {
            List {
                Section {
                    Text(guide.what).foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                } footer: {
                    SfFooter("\(Labels.severity(signal.severity)) · \(Fmt.signalTime(signal.atMillis))")
                }
                .sfRows()
                Section(SignalGuide.stepsTitle) {
                    ForEach(Array(guide.steps.enumerated()), id: \.offset) { pair in
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Text("\(pair.offset + 1).").font(.body.weight(.semibold)).foregroundStyle(SfPalette.amber)
                            Text(pair.element).foregroundStyle(SfPalette.ink).fixedSize(horizontal: false, vertical: true)
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
                .sfRows()
                Section {
                    Text(guide.ask).italic().foregroundStyle(SfPalette.ink).fixedSize(horizontal: false, vertical: true)
                } header: {
                    Text(SignalGuide.askTitle)
                } footer: {
                    SfFooter(SignalGuide.footer)
                }
                .sfRows()
            }
            .sfPageBackground(quiet: true)
            .navigationTitle(Labels.signal(signal.category))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Kész") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// "Jelzések": every signal of the last 30 days, filtered by topic from the toolbar.
struct SignalsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var filter: SignalCategory?
    @State private var confirmClear = false
    @State private var seenBefore: Int64 = 0

    var body: some View {
        let signals = model.state.signals
        let present = SignalCategory.allCases.filter { c in signals.contains { $0.category == c } }
        let shown = signals.filter { filter == nil || $0.category == filter }
        List {
            Section {
                if shown.isEmpty {
                    ContentUnavailableView("Nincs jelzés", systemImage: "bell.slash",
                                           description: Text("Ha a SafeFrame valami fontosat észlel, itt látod: témát, időpontot, súlyosságot."))
                        .foregroundStyle(SfPalette.ink2)
                } else {
                    ForEach(shown) { SignalLine(signal: $0, isNew: $0.atMillis > seenBefore) }
                }
            } footer: {
                SfFooter("Csak téma, időpont és súlyosság, a tartalom soha. A 30 napnál régebbieket a telefon magától elfelejti.")
            }
            .sfRows()
        }
        .sfPageBackground(quiet: true)
        .navigationTitle("Jelzések")
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            if present.count > 1 {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Picker("Téma", selection: $filter) {
                            Text("Mind").tag(SignalCategory?.none)
                            ForEach(present, id: \.self) { Text(Labels.signal($0)).tag(SignalCategory?.some($0)) }
                        }
                    } label: {
                        Image(systemName: filter == nil ? "line.3.horizontal.decrease" : "line.3.horizontal.decrease.circle.fill")
                    }
                    .accessibilityLabel("Szűrés téma szerint")
                }
            }
            if !signals.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Előzmények törlése", systemImage: "trash", role: .destructive) { confirmClear = true }
                }
            }
        }
        .onAppear { seenBefore = model.state.signalsSeenAt }
        .confirmationDialog("Törlöd a jelzéseket erről az iPhone-ról?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Jelzések törlése", role: .destructive) { model.clearSignals() }
        } message: {
            Text("Csak ezen a telefonon törlődnek; az újak ugyanúgy megérkeznek. Ez nem vonható vissza.")
        }
    }
}

/// 1.7.2: the optional note with a "no": four quick texts or an own one, at most `AnswerNote.maxChars`.
private struct DeclineWithNote: View {
    let onBack: () -> Void
    let onSend: (String?) -> Void
    @State private var note = ""
    private static let quick = ["Most nem, vacsora van", "Holnap több lesz", "Előbb a házi", "Beszéljük meg"]

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Üzensz mellé valamit? (nem kötelező)").font(.headline).foregroundStyle(SfPalette.ink)
            VStack(spacing: 8) {
                ForEach(Self.quick, id: \.self) { text in
                    Button { note = note == text ? "" : text } label: {
                        HStack {
                            Text(text).font(.subheadline.weight(.medium))
                            Spacer(minLength: 4)
                            if note == text { Image(systemName: "checkmark") }
                        }
                        .frame(maxWidth: .infinity, minHeight: 28)
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .tint(note == text ? SfPalette.sand : SfPalette.ink2)
                    .accessibilityAddTraits(note == text ? .isSelected : [])
                }
            }
            VStack(alignment: .trailing, spacing: 4) {
                TextField("Saját üzenet", text: $note)
                    .textFieldStyle(.roundedBorder)
                    .submitLabel(.done)
                    .onChange(of: note) { _, v in if v.count > AnswerNote.maxChars { note = String(v.prefix(AnswerNote.maxChars)) } }
                Text("\(note.count) / \(AnswerNote.maxChars)").font(.caption).monospacedDigit().foregroundStyle(SfPalette.muted)
            }
            VStack(spacing: 10) {
                PrimaryButton(title: AnswerNote.clean(note) == nil ? "Most nem – elküldöm" : "Elküldöm az üzenettel", symbol: "paperplane.fill") {
                    onSend(AnswerNote.clean(note))
                }
                SecondaryButton(title: "Vissza", action: onBack)
            }
        }
    }
}

/// A time request in detail: grant what was asked or another amount, or say not now.
struct ApproveRequestSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let request: TimeRequest
    @State private var granted: Int
    /// 1.7.2: "Most nem" first offers a short note for the child.
    @State private var declining = false

    init(request: TimeRequest) {
        self.request = request
        _granted = State(initialValue: request.minutes)
    }

    var body: some View {
        let s = model.state
        let now = model.now
        let limit = LimitPolicy.limitToday(s, now: now)
        let limitText = s.limits.dailyLimitMinutes == 0 ? "nincs" : Fmt.minutes(limit)
        let used = Fmt.minutes(s.usedToday(now: now))
        let presets = Array(Set([max(request.minutes / 2 / 5 * 5, TimeRequest.minMinutes), request.minutes, min(request.minutes + 15, TimeRequest.maxMinutes)])).sorted()
        NavigationStack {
            ScrollView {
                VStack(spacing: 22) {
                    if declining {
                        DeclineWithNote(onBack: { declining = false }) { note in
                            model.answer(request.id, approve: false, note: note)
                            dismiss()
                        }
                    } else if request.isProtectionPause {
                        VStack(spacing: 6) {
                            Text(Fmt.signalTime(request.requestedAt))
                                .font(.subheadline).foregroundStyle(SfPalette.ink2)
                        }
                        HStack(alignment: .top, spacing: 12) {
                            Image(systemName: "shield.slash.fill").font(.title3).foregroundStyle(SfPalette.attention)
                            Text("A szünetnél kikapcsolódik a védelem. A gyerek telefonján nem fut a képernyővédelem, amíg újra be nem kapcsolod.")
                                .font(.subheadline)
                                .foregroundStyle(SfPalette.ink)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .sfCard()
                        VStack(spacing: 10) {
                            PrimaryButton(title: "Védelem kikapcsolása", symbol: "checkmark") {
                                model.answer(request.id, approve: true)
                                dismiss()
                            }
                            SecondaryButton(title: "Most nem") { declining = true }
                        }
                    } else {
                        VStack(spacing: 4) {
                            Text([Fmt.signalTime(request.requestedAt), request.reason.map(Labels.reason)].compactMap { $0 }.joined(separator: " · "))
                                .font(.subheadline).foregroundStyle(SfPalette.ink2)
                            Text("Ma eddig \(used) · keret \(limitText)").font(.footnote).foregroundStyle(SfPalette.muted)
                        }
                        HStack(spacing: 18) {
                            stepButton("minus", "Kevesebb", enabled: granted > TimeRequest.minMinutes) {
                                granted = max(granted - TimeRequest.stepMinutes, TimeRequest.minMinutes)
                            }
                            VStack(spacing: 0) {
                                Text("+\(granted)").sfNumeral(88, relativeTo: .largeTitle).foregroundStyle(SfPalette.figure)
                                    .contentTransition(.numericText(value: Double(granted)))
                                    .monospacedDigit()
                                Text("perc ma").font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.ink2)
                            }
                            .frame(minWidth: 130)
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel("\(granted) perc")
                            .accessibilityAdjustableAction { dir in
                                switch dir {
                                case .increment: granted = min(granted + TimeRequest.stepMinutes, TimeRequest.maxMinutes)
                                case .decrement: granted = max(granted - TimeRequest.stepMinutes, TimeRequest.minMinutes)
                                @unknown default: break
                                }
                            }
                            stepButton("plus", "Több", enabled: granted < TimeRequest.maxMinutes) {
                                granted = min(granted + TimeRequest.stepMinutes, TimeRequest.maxMinutes)
                            }
                        }
                        .animation(SfEase.spring, value: granted)
                        Picker("Gyors választás", selection: $granted) {
                            ForEach(presets, id: \.self) { m in Text(m == request.minutes ? "\(m) (kért)" : "\(m)").tag(m) }
                            if !presets.contains(granted) { Text("\(granted)").tag(granted) }
                        }
                        .pickerStyle(.segmented)
                        VStack(spacing: 10) {
                            PrimaryButton(title: "Jóváhagyom · +\(granted) perc", symbol: "checkmark") {
                                model.answer(request.id, approve: true, minutes: granted)
                                dismiss()
                            }
                            SecondaryButton(title: "Most nem") { declining = true }
                        }
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 8)
                .padding(.bottom, 20)
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle(request.isProtectionPause ? "\(model.childName) szünetet kér" : "\(model.childName) kérése")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Bezárás", systemImage: "xmark") { dismiss() }
                }
            }
        }
        .presentationDetents([.fraction(0.72), .large])
        // Opaque: the sand card's ring shone through the glass behind the figure and the grey text.
        .presentationBackground(SfPalette.deep)
        .presentationDragIndicator(.visible)
    }

    private func stepButton(_ symbol: String, _ label: String, enabled: Bool, _ action: @escaping () -> Void) -> some View {
        Button {
            Haptics.selection()
            action()
        } label: {
            Image(systemName: symbol).font(.title2.weight(.medium)).frame(width: 40, height: 40)
        }
        .buttonStyle(.bordered)
        .tint(SfPalette.ink)
        .buttonBorderShape(.circle)
        .disabled(!enabled)
        .accessibilityLabel(label)
    }
}
