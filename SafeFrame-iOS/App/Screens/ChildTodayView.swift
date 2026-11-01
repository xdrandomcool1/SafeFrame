import SafeFrameKit
import SwiftUI

/// Figma 6:123 "iOS · Gyerek · Ma".
struct ChildTodayView: View {
    @EnvironmentObject private var model: AppModel
    @State private var unlocking = false
    @State private var showProtectionInfo = false

    var body: some View {
        Page(aurora: .child, spacing: 18) {
            LargeTitle(title: model.state.childName.isEmpty ? L("Ma") : LF("Szia, %@!", model.state.childName), eyebrow: eyebrow)

            TimeLeftCard()

            if let latest = model.state.requests.first, Date().millis - latest.requestedAt < 24 * 3_600_000, latest.status != .pending {
                RequestOutcomeRow(request: latest)
            }
            if let pending = model.pendingRequest {
                RequestPendingRow(request: pending)
            } else {
                PrimaryButton(title: L("Több időt kérek"), icon: "clock") { model.showRequestSheet = true }
            }

            ListGroup {
                ListRow(title: L("Kék Vonal · 116-111"), subtitle: L("Ha baj van · ingyenes, névtelen"),
                        icon: "phone", iconColor: SF.mint, chevron: true, action: {
                    if let url = URL(string: "tel:116111") { UIApplication.shared.open(url) }
                })
                RowSeparator()
                ListRow(title: L("Szülői mód"), subtitle: L("PIN-kóddal nyitható"), icon: "lock", iconColor: SF.lilac,
                        chevron: true, action: { unlocking = true })
            }
        }
        .fullScreenCover(isPresented: $unlocking) { ParentUnlockView() }
        .refreshable { await model.refresh() }
        // The parent's answer arriving while the child watches.
        .sensoryFeedback(trigger: model.state.requests.first?.status) { old, new in
            guard old == .pending else { return nil }
            return new == .approved ? .success : new == .denied ? .warning : nil
        }
    }

    /// "PÉNTEK · PIHENŐIDŐ 21:00-KOR"
    private var eyebrow: String {
        let day = Date().formatted(.dateTime.weekday(.wide))
        guard model.state.limits.downtime.enabled else { return day }
        return day + " · " + LF("Pihenőidő %@-kor", Fmt.clock(model.state.limits.downtime.startMinute))
    }
}

/// Ring 220 with minutes left, two stats (p24 gap18 r40 w11).
struct TimeLeftCard: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        let used = model.usage.usedMinutes
        let limit = model.limitToday
        VStack(spacing: 18) {
            TimeRing(progress: limit > 0 ? Double(used) / Double(limit) : 0, size: 220) {
                VStack(spacing: 0) {
                    if let status {
                        Text(status).font(SFFont.headline).foregroundStyle(.white).multilineTextAlignment(.center)
                            .padding(.horizontal, 34)
                    } else {
                        Text("\(model.minutesLeft ?? 0)").font(SFFont.numeral(64)).tracking(-1.6).foregroundStyle(.white)
                        Text(L("perc maradt")).font(SFFont.footnoteMedium).foregroundStyle(SF.text65)
                    }
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(status ?? LF("%@ maradt mára", Fmt.minutes(model.minutesLeft ?? 0)))

            HStack(spacing: 10) {
                StatTile(label: L("Ma eddig"), value: Fmt.minutes(used))
                StatTile(label: L("Időkeret"), value: model.state.limits.dailyLimitMinutes > 0 ? Fmt.minutes(limit) : L("nincs"))
            }
        }
        .padding(24)
        .frame(maxWidth: .infinity)
        .sfCard(RoundedRectangle(cornerRadius: 40, style: .continuous), fill: 0.11)
    }

    private var status: String? {
        if model.isPaused { return L("Most szünet van.") }
        if LimitPolicy.isDowntime(model.state, now: model.now) {
            return LF("Pihenőidő van, %@-ig.", Fmt.clock(model.state.limits.downtime.endMinute))
        }
        if model.minutesLeft == nil { return L("Ma nincs időkeret.") }
        if model.minutesLeft == 0 { return L("Mára ennyi volt") }
        return nil
    }
}

/// While a request waits: the "Elküldve → megnézte → döntés" steps in short.
struct RequestPendingRow: View {
    let request: TimeRequest

    var body: some View {
        ListGroup {
            ListRow(title: LF("Kérésed elküldve: %@", Fmt.minutes(request.minutes)),
                    subtitle: L("A szüleid értesítést kaptak. Ha döntöttek, itt látod."),
                    icon: "clock", iconColor: SF.periwinkle)
        }
    }
}

struct RequestOutcomeRow: View {
    let request: TimeRequest

    var body: some View {
        ListGroup {
            if request.status == .approved {
                ListRow(title: LF("Megkaptad: +%@", Fmt.minutes(request.grantedMinutes ?? request.minutes)), icon: "check", iconColor: SF.mint)
            } else {
                ListRow(title: L("A szüleid most nem adtak több időt."), icon: "x", iconColor: .white)
            }
        }
    }
}
