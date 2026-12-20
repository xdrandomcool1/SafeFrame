import SafeFrameParentKit
import SwiftUI

/// "Ma": what needs the parent first (SOS, a time request, protection trouble), then the day's one
/// number on sand paper, the quick actions, the signals and the week. Pull down to sync.
struct TodayScreen: View {
    @Environment(AppModel.self) private var model
    @State private var answering: TimeRequest?
    @State private var seenBefore: Int64 = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.sfZoomNamespace) private var zoom

    var body: some View {
        let s = model.state
        let now = model.now
        let name = model.childName
        let openRequests = s.openRequests(now: now)
        let request = openRequests.first
        let sos = s.signals.first { $0.category == .sos && now - $0.atMillis < 3_600_000 }
        // 1.6.0: cards that come and go (SOS, a request, the protection alert, offline) move only
        // when motion is allowed; with Reduce Motion or Low Power Mode they cross-fade.
        let still = reduceMotion || MotionPolicy.shared.lowPower
        let change: Animation = still ? .easeInOut(duration: 0.15) : SfEase.arrive
        ScrollView {
            VStack(spacing: Sf.gap) {
                if model.offline && !model.isDemo {
                    OfflineNotice(lastSyncAt: s.lastSyncAt, now: now)
                        .transition(still ? .opacity : .move(edge: .top).combined(with: .opacity))
                }
                if let sos {
                    SosCard(signal: sos, name: name)
                        .transition(still ? .opacity : .move(edge: .top).combined(with: .opacity))
                }
                // 4.0 SOS 2.0: shared incidents with responses, chat and location sharing.
                let activeSosIncidents = s.sosIncidents.filter { $0.incident.isActive }
                if !activeSosIncidents.isEmpty {
                    SosIncidentsCard(incidents: activeSosIncidents, now: now, myDeviceId: model.myDeviceId, name: name)
                        .transition(still ? .opacity : .move(edge: .top).combined(with: .opacity))
                }
                ForEach(openRequests) { req in
                    RequestCard(request: req, name: name) { answering = req }
                        .transition(still ? .opacity : .asymmetric(insertion: .move(edge: .top).combined(with: .opacity),
                                                                   removal: .scale(scale: 0.92).combined(with: .opacity)))
                }
                ProtectionAlert(state: s, still: still)
                if s.familyChildren >= 2 { SharedFamilyCard(children: s.familyChildren) }
                DayCard(state: s, name: name, now: now).sfReveal(0)
                QuickActions(state: s, now: now).sfReveal(1)
                if model.isDemo { DemoBanner().sfReveal(2) }
                DaySummaryCard(state: s, now: now).sfReveal(3)
                    .sfZoomSource(.daySummary, zoom)
                ChildPhoneAlerts(state: s, name: name, now: now)
                SignalsCard(state: s, seenBefore: seenBefore).sfReveal(4).sfScrollSettle()
                    .sfZoomSource(.signals, zoom)
                CheckInsCard(checkIns: CheckIns.recent(s.checkIns, now: now, windowMs: CheckInsCard.windowMs)).sfReveal(4).sfScrollSettle()
                if !s.child.week.isEmpty { WeekCard(state: s, now: now).sfReveal(5).sfScrollSettle() }
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.top, 4)
            .padding(.bottom, 24)
            .animation(change, value: openRequests.map(\.id))
            .animation(change, value: sos?.id)
            .animation(change, value: s.sosIncidents.filter { $0.incident.isActive }.map { $0.incident.id })
            .animation(change, value: model.offline)
            .animation(change, value: protectionStatus(s))
        }
        .scrollIndicators(.hidden)
        .refreshable { await model.syncOnce() }
        .sfPageBackground()
        .navigationTitle("Ma")
        .navigationSubtitle(subtitle(s, now))
        .toolbar {
            // The avatar is itself a picture: no glass capsule behind it.
            ToolbarItem(placement: .topBarTrailing) { ChildMenu() }
                .sharedBackgroundVisibility(.hidden)
        }
        .onAppear {
            seenBefore = s.signalsSeenAt
            model.markSignalsSeen()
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

    private func openFromNotification(_ id: Int64?) {
        guard let id else { return }
        if let r = model.state.requests.first(where: { $0.id == id && $0.status == .pending }) { answering = r }
        model.openRequestId = nil
    }

    private func subtitle(_ s: ParentState, _ now: Int64) -> String {
        let midnight = Calendar.current.startOfDay(for: Date(millis: now)).millis
        let n = s.signals.filter { $0.atMillis >= midnight && $0.category != .sos }.count
        let day = Fmt.todayLabel(now)
        switch n {
        case 0: return day
        case 1: return "\(day) · 1 jelzés"
        default: return "\(day) · \(n) jelzés"
        }
    }
}

/// The child's initial in the navigation bar: a menu with what concerns the child's phone (and, in
/// demo mode, the simulated child's buttons).
private struct ChildMenu: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Menu {
            if model.isDemo {
                Section("Bemutató: \(DemoChild.childName) telefonja") {
                    Button("Időt kér", systemImage: "clock.badge.questionmark") { model.demoAskForTime() }
                    Button("SOS-t küld", systemImage: "sos") { model.demoSOS() }
                    Button("Bemutató újraindítása", systemImage: "arrow.counterclockwise") { model.restartDemo() }
                    Button("Kilépés a bemutatóból", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { model.exitDemo() }
                }
            }
            if model.children.count > 1 {
                Section("Gyerek") { ChildPicker() }
            }
            if model.canAddChild {
                Button("Gyerek hozzáadása", systemImage: "plus") { model.addingChild = true }
            }
            Button("A gyerek telefonja", systemImage: "iphone.gen3") { model.open(.childPhone) }
            Button("Szinkronizálás most", systemImage: "arrow.triangle.2.circlepath") { Task { await model.syncOnce() } }
        } label: {
            Avatar(name: model.childName, size: 32)
        }
        .accessibilityLabel("\(model.childName): menü")
    }
}

/// Demo mode, said once, compact: a label and the two things a presenter needs as small buttons.
private struct DemoBanner: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { label; Spacer(minLength: 4); buttons }
            VStack(alignment: .leading, spacing: 10) { label; HStack(spacing: 8) { buttons } }
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .controlSize(.small)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            RoundedRectangle(cornerRadius: 22, style: .continuous).fill(SfPalette.sand.opacity(0.06))
                .overlay { RoundedRectangle(cornerRadius: 22, style: .continuous).strokeBorder(SfPalette.sand.opacity(0.22), style: StrokeStyle(lineWidth: 1, dash: [4, 4])) }
        }
    }

    private var label: some View {
        Label {
            Text("Bemutató mód").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
        } icon: {
            Image(systemName: "theatermasks.fill").foregroundStyle(SfPalette.sand)
        }
        .accessibilityHint("\(DemoChild.childName) telefonját az app szimulálja.")
    }

    @ViewBuilder private var buttons: some View {
        Button { model.demoAskForTime() } label: {
            Label("Időkérés", systemImage: "clock.badge.questionmark").fontWeight(.medium).lineLimit(1)
        }
        .tint(SfPalette.sand)
        .accessibilityLabel("Időkérés a gyerektől")
        Button { model.demoSOS() } label: {
            // 1.6.1: the "sos" symbol is the letters themselves, so the chip read "SOS SOS".
            Label("SOS", systemImage: "hand.raised.fill").fontWeight(.medium).lineLimit(1)
        }
        .tint(SfPalette.negative)
        .accessibilityLabel("SOS a gyerektől")
    }
}

private struct SosCard: View {
    let signal: SafetySignal
    let name: String

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: "sos.circle.fill").font(.title2).foregroundStyle(SfPalette.paperSerious)
                    .symbolEffect(.bounce, options: .nonRepeating, value: signal.atMillis)
                Text("\(name) segítséget kért").sfDisplay(22, relativeTo: .title2).foregroundStyle(SfPalette.paperInk)
            }
            Text("SOS · \(Fmt.signalTime(signal.atMillis))").font(.subheadline).foregroundStyle(SfPalette.paperSec)
            if let l = signal.location, let url = mapsURL(l, name) {
                Link(destination: url) {
                    Label("Megnyitás a Térképben", systemImage: "map").fontWeight(.semibold).frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .tint(SfPalette.paperSerious)
                .controlSize(.large)
                .padding(.top, 4)
            }
        }
        .sfPaper()
        .accessibilityElement(children: .contain)
    }
}

/// 4.0 SOS 2.0: active shared incidents on "Ma". Each row shows the latest state; a tap opens the
/// full SOS list (Route.sosIncidents), where the detail sheet has responses, chat and location.
private struct SosIncidentsCard: View {
    @Environment(AppModel.self) private var model
    let incidents: [SosIncidentState]
    let now: Int64
    let myDeviceId: String
    let name: String

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                Image(systemName: "sos.circle.fill")
                    .font(.title2)
                    .foregroundStyle(SfPalette.paperSerious)
                    .symbolEffect(.bounce, options: .nonRepeating, value: incidents.first?.incident.createdAt ?? 0)
                Text(incidents.count == 1 ? "\(name) SOS-t küldött" : "\(name): \(incidents.count) aktív SOS")
                    .sfDisplay(22, relativeTo: .title2)
                    .foregroundStyle(SfPalette.paperInk)
            }
            ForEach(incidents.prefix(3), id: \.incident.id) { incident in
                SosIncidentSummaryLine(incident: incident, now: now, myDeviceId: myDeviceId)
                if incident.incident.id != incidents.prefix(3).last?.incident.id {
                    Divider().overlay(SfPalette.paperInk.opacity(0.12))
                }
            }
            NavigationLink(value: Route.sosIncidents) {
                Label("Összes SOS esemény", systemImage: "arrow.right.circle")
                    .fontWeight(.semibold)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .buttonBorderShape(.capsule)
            .tint(SfPalette.paperSerious)
            .controlSize(.large)
        }
        .sfPaper()
        .accessibilityElement(children: .contain)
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

func mapsURL(_ l: ChildLocation, _ name: String) -> URL? {
    URL(string: "https://maps.apple.com/?ll=\(l.latitude),\(l.longitude)&q=\(name.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "")")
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
                            Text("\(name) szünetet kér").font(.headline).foregroundStyle(SfPalette.paperInk)
                            Text("A szünetnél kikapcsolódik a védelem.")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(SfPalette.paperSerious)
                                .fixedSize(horizontal: false, vertical: true)
                            Text(timeText).font(.footnote).foregroundStyle(SfPalette.paperSec)
                        }
                    } else {
                        VStack(spacing: -2) {
                            Text("+\(request.minutes)").sfNumeral(34, relativeTo: .title1).foregroundStyle(SfPalette.terraButton)
                            Text("perc").font(.caption.weight(.semibold)).foregroundStyle(SfPalette.paperMuted)
                        }
                        .frame(minWidth: 56)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(name) több időt kér").font(.headline).foregroundStyle(SfPalette.paperInk)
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
                    .buttonStyle(.bordered)
                    .tint(SfPalette.paperInk)
                Button {
                    Haptics.notify()
                    model.answer(request.id, approve: true)
                } label: {
                    Label(request.isProtectionPause ? "Kikapcsolom" : "Mehet", systemImage: "checkmark")
                        .fontWeight(.semibold).frame(maxWidth: .infinity)
                }
                    .buttonStyle(.borderedProminent)
                    .tint(request.isProtectionPause ? SfPalette.paperSerious : SfPalette.terraButton)
            }
            .buttonBorderShape(.capsule)
            .controlSize(.large)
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

    var body: some View {
        switch protectionStatus(state) {
        case .off:
            card(title: "A védelem ki van kapcsolva",
                 text: "Amíg nincs bekapcsolva, a gyerek telefonján semmi nem takaródik el.",
                 action: "Védelem bekapcsolása") { var p = state.protection; p.enabled = true; model.updateProtection(p) }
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
                Text(title).sfDisplay(21, relativeTo: .title2).foregroundStyle(SfPalette.ink)
            }
            Text(text).font(.subheadline).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
            PrimaryButton(title: action, action: run).padding(.top, 2)
        }
        .sfCard()
        .sfReveal(0)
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
                            line("checklist", "\(todo) dolog vár beállításra", "A gyerek telefonján kell bekapcsolni. Megnézem, mi.")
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

/// The day's one number on sand: the ring with the used time counting up, the name, what is left,
/// and one line with the phone's state.
private struct DayCard: View {
    let state: ParentState
    let name: String
    let now: Int64

    var body: some View {
        let used = state.usedToday(now: now)
        let limit = LimitPolicy.limitToday(state, now: now)
        let left = LimitPolicy.minutesLeft(state, now: now)
        let waiting = state.child.lastSeenAt == 0
        VStack(alignment: .leading, spacing: 16) {
            AdaptiveStack(spacing: 18) {
                TimeRing(progress: limit > 0 ? Double(used) / Double(limit) : 0, size: 138) {
                    VStack(spacing: 0) {
                        CountUpText(value: used, format: { String(format: "%d:%02d", $0 / 60, $0 % 60) })
                            .sfNumeral(33, relativeTo: .title1)
                            .foregroundStyle(SfPalette.paperInk)
                        Text("ma").font(.caption.weight(.medium)).foregroundStyle(SfPalette.paperMuted)
                    }
                    // The ring has a fixed size; its figure stops growing where it would hit the arc.
                    // VoiceOver reads the full sentence below, and the card repeats it in words.
                    .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Ma \(Fmt.minutes(used)) használva, keret: \(limit > 0 ? Fmt.minutes(limit) : "nincs")")
                VStack(alignment: .leading, spacing: 6) {
                    Text(name).sfDisplay(26, relativeTo: .title1).foregroundStyle(SfPalette.paperInk)
                        .lineLimit(1).minimumScaleFactor(0.7)
                    Text(headline(left: left, waiting: waiting))
                        .font(.subheadline).foregroundStyle(SfPalette.paperSec)
                        .fixedSize(horizontal: false, vertical: true)
                    if let mode = modeLine {
                        Label(mode.text, systemImage: mode.symbol)
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(SfPalette.terraButton)
                            .padding(.top, 2)
                    }
                }
                Spacer(minLength: 0)
            }
            Divider().overlay(SfPalette.paperInk.opacity(0.12))
            FlowLayout(spacing: 16, lineSpacing: 8) { facts }
            .font(.footnote)
            .foregroundStyle(SfPalette.paperSec)
        }
        .sfPaper(padding: 20)
        .sfSheenOnce(delay: 1.2, strength: 0.45)
    }

    @ViewBuilder private var facts: some View {
        let limit = LimitPolicy.limitToday(state, now: now)
        Label(limit > 0 ? "Keret \(Fmt.minutes(limit))" : "Nincs keret", systemImage: "hourglass")
        if let b = state.child.batteryPct {
            Label(state.child.charging == true ? "Tölt · \(b)%" : "\(b)%",
                  systemImage: state.child.charging == true ? "battery.100percent.bolt" : state.child.batteryLow ? "battery.25percent" : "battery.75percent")
                .foregroundStyle(state.child.batteryLow ? SfPalette.paperSerious : SfPalette.paperSec)
        }
        if state.child.lastSeenAt > 0 {
            Label(Fmt.relative(state.child.lastSeenAt, now: now), systemImage: "dot.radiowaves.left.and.right")
        }
        if state.protection.enabled && state.childProtectionRunning == true {
            Label("Védelem fut", systemImage: "checkmark.shield").foregroundStyle(SfPalette.paperOk)
        }
    }

    private func headline(left: Int?, waiting: Bool) -> String {
        if waiting { return "Várjuk az első jelentést a telefonjáról." }
        guard let left else { return "Ma nincs időkeret." }
        return left == 0 ? "A mai idő elfogyott." : "Még \(Fmt.minutes(left)) van mára."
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

/// +15 perc, Szünet (a menu of durations), Alvásidő: three tiles in the content. Not glass: they
/// scroll under the navigation bar, where only non-glass content is blurred by the edge effect.
/// At the accessibility text sizes they stack as full-width rows.
private struct QuickActions: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dts
    let state: ParentState
    let now: Int64
    @State private var taps: [String: Int] = [:]

    var body: some View {
        let paused = state.pauseUntil > now
        let bedtime = state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now: now)
        AdaptiveStack(spacing: 10) {
            Button {
                Haptics.notify()
                taps["plus", default: 0] += 1
                model.quick(.plus15)
            } label: { tile("plus", "+15 perc", active: false, key: "plus") }

            if paused {
                Button {
                    Haptics.notify()
                    model.quick(.pauseEnd)
                } label: { tile("play.fill", "Szünet vége", active: true, key: "pause") }
            } else {
                Menu {
                    ForEach(pauseOptions, id: \.0) { option in
                        Button(option.0) { Haptics.notify(); taps["pause", default: 0] += 1; model.quick(.pauseNow, minutes: option.1) }
                    }
                } label: { tile("pause.fill", "Szünet", active: false, key: "pause") }
                    .menuStyle(.button)
                    .accessibilityHint("Meddig tartson")
            }

            Button {
                Haptics.notify()
                taps["bed", default: 0] += 1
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
            let icon = Image(systemName: symbol).font(.title3.weight(.semibold))
                .foregroundStyle(active ? SfPalette.onTerra : SfPalette.terra)
                .symbolEffect(.bounce, options: .nonRepeating, value: active)
                .symbolEffect(.bounce.up.byLayer, options: .nonRepeating, value: taps[key, default: 0])
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 40, height: 40)
                .background(Circle().fill(active ? Color.white.opacity(0.18) : SfPalette.terra.opacity(0.14)))
            if dts.isAccessibilitySize {
                HStack(spacing: 12) {
                    icon
                    Text(label).font(.body.weight(.semibold))
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 10)
            } else {
                VStack(spacing: 6) {
                    icon
                    Text(label).font(.footnote.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.8)
                }
                .padding(.vertical, 8)
            }
        }
    }
}

/// The latest signals, and the way to all of them.
private struct SignalsCard: View {
    let state: ParentState
    let seenBefore: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                SfHeader("Jelzések")
                Spacer()
                if !state.signals.isEmpty {
                    NavigationLink(value: Route.signals) {
                        Text("Összes (\(state.signals.count))").font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.terra)
                    }
                }
            }
            if state.signals.isEmpty {
                HStack(alignment: .top, spacing: 12) {
                    RowIcon(symbol: "bell.slash")
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Nincs jelzés").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                        Text("Ha a SafeFrame valami fontosat észlel, itt látod: a témát, az időpontot és a súlyosságot, a tartalmat soha.")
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
        }
        .sfCard()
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
                Text("\(Labels.severity(signal.severity)) · \(Fmt.signalTime(signal.atMillis))").font(.footnote).foregroundStyle(SfPalette.ink2)
            }
            Spacer(minLength: 8)
            if isNew {
                Text("Új").font(.caption.weight(.bold)).foregroundStyle(SfPalette.onTerra)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(SfPalette.terraButton, in: Capsule())
            }
            StatusDot(color: severityColor(signal.severity))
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
                            Text("\(pair.offset + 1).").font(.body.weight(.semibold)).foregroundStyle(SfPalette.terra)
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
            .sfPageBackground(branch: false)
            .navigationTitle(Labels.signal(signal.category))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Kész") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// The week: total and average, seven bars, the busiest day, share as text.
private struct WeekCard: View {
    let state: ParentState
    let now: Int64

    var body: some View {
        let week = state.child.week
        let dates = (0..<week.count).map { now - Int64(week.count - 1 - $0) * 86_400_000 }
        let limits = dates.map { LimitPolicy.dailyLimitFor(state.limits, now: $0) }
        let total = week.reduce(0, +)
        let average = week.isEmpty ? 0 : total / week.count
        let busiest = week.indices.max(by: { week[$0] < week[$1] }) ?? 0
        let labels = Fmt.weekLabels(count: week.count, now: now)
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                SfHeader("Az elmúlt 7 nap")
                Spacer()
                ShareLink(item: shareText(week: week, labels: labels, total: total, average: average)) {
                    Image(systemName: "square.and.arrow.up").font(.subheadline.weight(.medium))
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.circle)
                .tint(SfPalette.ink2)
                .accessibilityLabel("Heti összesítő megosztása")
            }
            AdaptiveStack(spacing: 18, alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(Fmt.minutes(total)).sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                    Text("összesen").font(.footnote).foregroundStyle(SfPalette.ink2)
                }
                VStack(alignment: .leading, spacing: 0) {
                    Text(Fmt.minutes(average)).sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                    Text("átlag naponta").font(.footnote).foregroundStyle(SfPalette.ink2)
                }
            }
            .accessibilityElement(children: .combine)
            WeekChart(week: week, limits: limits, labels: labels)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Napi képernyőidő: " + week.indices.map { "\(labels[$0]) \(Fmt.minutes(week[$0]))" }.joined(separator: ", "))
            if week.indices.contains(busiest), week[busiest] > 0 {
                Text("Legtöbb: \(Fmt.weekdayName(dates[busiest])), \(Fmt.minutes(week[busiest])). A vonás a napi keret.")
                    .font(.footnote).foregroundStyle(SfPalette.muted)
            }
        }
        .sfCard()
    }

    private func shareText(week: [Int], labels: [String], total: Int, average: Int) -> String {
        let days = week.indices.map { "\(labels[$0]) \(Fmt.minutes(week[$0]))" }.joined(separator: " · ")
        let head = state.childName.isEmpty ? "SafeFrame – heti összesítő" : "SafeFrame – heti összesítő: \(state.childName)"
        return [head, days, "Összesen \(Fmt.minutes(total)), átlag \(Fmt.minutes(average)) naponta."].joined(separator: "\n")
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
        .sfPageBackground(branch: false)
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

/// 1.7.2: "Megérkeztem" / "Elindultam" of the last 12 hours, at most three. Nothing without one.
private struct CheckInsCard: View {
    static let windowMs: Int64 = 12 * 3_600_000
    let checkIns: [CheckIn]

    var body: some View {
        if !checkIns.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Text("Jelentkezések").font(.headline).foregroundStyle(SfPalette.ink)
                ForEach(checkIns.prefix(3)) { c in
                    HStack(spacing: 10) {
                        Image(systemName: c.kind == .arrived ? "checkmark.circle.fill" : "figure.walk")
                            .foregroundStyle(SfPalette.sand).frame(width: 24)
                        Text([Labels.checkIn(c.kind), c.place].compactMap { $0 }.joined(separator: " · "))
                            .font(.subheadline).foregroundStyle(SfPalette.ink)
                        Spacer(minLength: 4)
                        Text(Fmt.signalTime(c.atMillis)).font(.footnote).foregroundStyle(SfPalette.ink2)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .sfCard()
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
                                Text("+\(granted)").sfNumeral(72, relativeTo: .largeTitle).foregroundStyle(SfPalette.ink)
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
