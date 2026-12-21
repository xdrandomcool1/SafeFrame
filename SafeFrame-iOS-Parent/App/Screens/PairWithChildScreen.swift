import AVFoundation
import SafeFrameParentKit
import SwiftUI
import VisionKit

/// Pairing with the child's Android phone (docs/PAIRING_PROTOCOL.md §3, §3a):
/// scan its QR → type the family PIN that was set on the child's phone (the relay checks it, with a
/// wrong-PIN limit; the child's phone checks it again) → both phones show four emoji → the parent
/// taps "Egyezik" on the child's phone → this phone receives the family key and keeps the same PIN.
@MainActor
@Observable
final class PairingFlow {
    enum Step: Equatable {
        case scan
        case preparing
        case pin(attemptsLeft: Int, message: String?)
        case checking
        case emoji([String])
        case done
        case failed(String)
    }

    var step: Step = .scan
    /// Bumped on every rejected PIN so the pad shakes again for a second identical mistake.
    var pinErrors = 0
    @ObservationIgnored private var pairing: ParentPairing?
    @ObservationIgnored private var invite: PairingInvite?
    @ObservationIgnored private var provenPin: String?
    @ObservationIgnored private var polling: Task<Void, Never>?

    func start(with invite: PairingInvite, model: AppModel) {
        guard step == .scan else { return }
        step = .preparing
        let relay = RelayService.shared
        guard let api = relay.api else { step = .failed("Nincs beállítva a SafeFrame szerver címe."); return }
        // 1.5.0: every child gets a family of its own (relay 1.14.0; with a child already here an
        // older relay is refused before the claim).
        let p = ParentPairing(api: api, existing: RelayService.family, newFamily: true)
        pairing = p
        self.invite = invite
        Task {
            do {
                try await relay.register()
                let ch = try await p.prepare(invite)
                step = .pin(attemptsLeft: ch.attemptsLeft, message: nil)
            } catch {
                step = .failed(Self.message(error))
            }
        }
    }

    func submit(pin: String, model: AppModel) {
        guard case .pin(let left, _) = step, let pairing, let invite else { return }
        step = .checking
        Task {
            // Already in a family: the typed PIN must be the family PIN this iPhone holds. Saying so
            // here costs no attempt on the relay.
            let alreadyFamily = RelayService.family != nil
            if alreadyFamily, let record = PinVault.record {
                let ok = await Task.detached(priority: .userInitiated) { record.matches(pin) }.value
                if !ok {
                    pinErrors += 1
                    Haptics.warn()
                    step = .pin(attemptsLeft: left, message: "Ez nem a család PIN-kódja. Ezen az iPhone-on már a családi PIN van beállítva: azt add meg.")
                    return
                }
            }
            do {
                let emoji = try await pairing.claim(invite, pin: pin)
                provenPin = pin
                Haptics.tap()
                step = .emoji(emoji)
                poll(model: model)
            } catch let e as RelayError where e.code == "wrong_pin" && (e.attemptsLeft ?? 0) > 0 {
                pinErrors += 1
                Haptics.warn()
                var msg = "Hibás PIN-kód. Még \(e.attemptsLeft ?? 0) próbálkozás maradt."
                if alreadyFamily { msg += " Ha biztosan a családi PIN-t írtad be, a gyerek telefonján más PIN van: ott állítsd át, majd kérj új kódot." }
                step = .pin(attemptsLeft: e.attemptsLeft ?? 0, message: msg)
            } catch {
                step = .failed(Self.message(error))
            }
        }
    }

    private func poll(model: AppModel) {
        polling?.cancel()
        polling = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                do {
                    if let secrets = try await pairing?.finish() {
                        Haptics.notify()
                        step = .done
                        let pin = provenPin
                        provenPin = nil
                        try? await Task.sleep(nanoseconds: 1_200_000_000)
                        await model.paired(with: secrets, familyPin: pin)
                        return
                    }
                } catch {
                    step = .failed(Self.message(error))
                    return
                }
            }
        }
    }

    func cancel() { polling?.cancel(); provenPin = nil }

    func retry() {
        polling?.cancel()
        pairing = nil
        invite = nil
        provenPin = nil
        step = .scan
    }

    static func message(_ error: Error) -> String {
        if let p = error as? PairingError {
            switch p {
            case .qrKeyMismatch: return "A QR-kód nem egyezik a szerver adataival. Ne folytasd, és kezdjétek újra."
            case .expired: return "A kód lejárt vagy már nem érvényes. Kérj új kódot a gyerek telefonján."
            case .relayTooOld: return "A SafeFrame szerver régebbi, és nem tudja ellenőrizni a PIN-kódot. Biztonsági okból így nem párosítunk. A szervert frissíteni kell (1.11.0 vagy újabb)."
            case .childAppTooOld: return "A gyerek telefonján régi SafeFrame fut. Frissítsd ott a 2.15.0-s vagy újabb változatra, majd kérj új kódot."
            case .relayTooOldForChildren: return "A SafeFrame szerver régebbi, és egy második gyereket az elsővel közös családba tenne. Így nem párosítunk. A szervert frissíteni kell (1.14.0 vagy újabb)."
            default: return "A párosítás nem sikerült. Próbáld újra."
            }
        }
        if let r = error as? RelayError {
            switch r.code {
            case "wrong_code": return "Hibás kód. Kérj új kódot a gyerek telefonján."
            case "already_claimed": return "Ezt a kódot már beolvasta egy másik telefon. Kérj új kódot."
            case "pairing_not_found": return "A kód lejárt vagy már nem érvényes. Kérj újat a gyerek telefonján."
            case "different_families": return "A gyerek telefonja egy másik családhoz tartozik. Előbb ott bontsd a párosítást."
            case "not_parent": return "Ez az iPhone gyerekként van egy családban."
            case "self_pairing": return "Ez a telefon nem párosítható önmagával. A kódot a másik telefonnal olvasd be."
            case "key_mismatch": return "Ez az eszköz más kulccsal van regisztrálva. Telepítsd újra az appot."
            case "no_relay": return "Nincs beállítva a SafeFrame szerver címe."
            case "wrong_pin": return "Hibás PIN-kód. Kérj új kódot a gyerek telefonján."
            case "pin_locked":
                let minutes = max(1, ((r.retryAfter ?? 60) + 59) / 60)
                return "Túl sok hibás PIN-kód. A gyerek telefonján kb. \(minutes) perc múlva kérhetsz új kódot. Ha elfelejtetted a PIN-t, a gyerek telefonján a „PIN-kód módosítása” gombbal állíthatsz újat a helyreállító kóddal."
            case "child_app_too_old": return "A gyerek telefonján régi SafeFrame fut. Frissítsd ott a 2.15.0-s vagy újabb változatra, majd kérj új kódot."
            case "too_many_children": return "Ezen az iPhone-on már \(Household.maxChildren) gyerek van. Előbb távolíts el egyet a Beállításokban."
            case "family_required": return "A szerver nem tudja, melyik családhoz kerüljön a gyerek. Frissítsd az appot."
            default: return "A szerver hibát adott (\(r.status)). Próbáld újra."
            }
        }
        return "Nem sikerült kapcsolódni. Ellenőrizd az internetet, és próbáld újra."
    }
}

/// Pairing as a full-screen flow: scan the child's QR → family PIN → four matching emoji → done.
struct PairingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var flow = PairingFlow()
    @State private var pasteHint = false
    @State private var pin = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    content
                }
                .padding(.horizontal, 20)
                .padding(.top, 8)
                .padding(.bottom, 24)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
                .animation(.smooth(duration: 0.35), value: flow.step)
            }
            .scrollIndicators(.hidden)
            .scrollBounceBehavior(.basedOnSize)
            .background { ForestBackground() }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Bezárás", systemImage: "xmark") { flow.cancel(); dismiss() }
                }
            }
        }
        .preferredColorScheme(.dark)
        .onAppear(perform: takePending)
        .onChange(of: model.pendingInvite) { _, _ in takePending() }
        .onChange(of: model.phase) { _, p in if p == .ready { dismiss() } }
        .onChange(of: model.pairedAt) { _, _ in dismiss() }
        .onChange(of: pin) { _, p in
            guard p.count == PinPad.length else { return }
            pin = ""
            flow.submit(pin: p, model: model)
        }
    }

    private var title: String {
        switch flow.step {
        case .scan, .preparing: "1. QR-kód"
        case .pin, .checking: "2. Családi PIN"
        case .emoji: "3. Egyeztetés"
        case .done: "Kész"
        case .failed: "Párosítás"
        }
    }

    @ViewBuilder private var content: some View {
        switch flow.step {
        case .scan, .preparing:
            lede("A gyerek telefonján nyisd meg a SafeFrame-et, válaszd a párosítást, és olvasd be az ott látható QR-kódot.")
            QRScanner { text in accept(text) }
                .frame(maxWidth: .infinity)
                .frame(height: 300)
                .clipShape(RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
                .overlay {
                    if flow.step == .preparing {
                        ZStack {
                            RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous).fill(.black.opacity(0.55))
                            VStack(spacing: 12) {
                                ProgressView().controlSize(.large).tint(SfPalette.sand)
                                Text("Kapcsolódás…").font(.subheadline.weight(.medium)).foregroundStyle(SfPalette.ink)
                            }
                        }
                        .transition(.opacity)
                    }
                }
            SecondaryButton(title: "Párosító link beillesztése", symbol: "doc.on.clipboard") {
                pasteHint = !accept(UIPasteboard.general.string ?? "")
                if pasteHint { Haptics.warn() }
            }
            if pasteHint {
                Text("A vágólapon nincs párosító link. A gyerek telefonján koppints a „Link küldése” gombra, és küldd át ide.")
                    .font(.footnote).foregroundStyle(SfPalette.attention).multilineTextAlignment(.center)
                    .transition(.opacity)
            }
            Text("Az iPhone Kamera appjával is beolvashatod: a link ide nyílik.")
                .font(.footnote).foregroundStyle(SfPalette.muted).multilineTextAlignment(.center)
        case .pin(let left, let message):
            lede("Ugyanazt a PIN-kódot add meg, amelyet a gyerek telefonján állítottál be. A szerver és a gyerek telefonja is ellenőrzi.")
            PinPad(title: "Családi PIN-kód", entered: $pin,
                   message: message ?? ((1...4).contains(left) ? "Még \(left) próbálkozás" : nil),
                   isError: message != nil, errors: flow.pinErrors)
            Button("Másik kód beolvasása") { pin = ""; flow.retry() }
                .font(.subheadline.weight(.medium))
                .foregroundStyle(SfPalette.ink2)
        case .checking:
            waiting("A PIN-kód ellenőrzése…")
        case .emoji(let emoji):
            lede("Ugyanez a négy jel látszik a gyerek telefonján? Ha igen, ott koppints az „Egyezik” gombra.")
            EmojiRow(emoji: emoji)
            waiting("Várakozás a gyerek telefonjára…")
        case .done:
            VStack(spacing: 16) {
                SuccessMark(size: 96)
                Text("Összekötve").sfDisplay(30, relativeTo: .title1).foregroundStyle(SfPalette.ink)
                Text("Mostantól innen látod és állítod a gyerek telefonját.").font(.subheadline).foregroundStyle(SfPalette.ink2)
                    .multilineTextAlignment(.center)
            }
            .padding(.top, 60)
            .onAppear { Haptics.notify() }
        case .failed(let msg):
            VStack(spacing: 14) {
                Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 40)).foregroundStyle(SfPalette.attention)
                    .symbolEffect(.bounce, options: .nonRepeating)
                Text(msg).font(.body).foregroundStyle(SfPalette.ink).multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.top, 40)
            PrimaryButton(title: "Újrakezdés", symbol: "arrow.counterclockwise") { flow.retry() }
        }
    }

    private func lede(_ text: String) -> some View {
        Text(text).font(.body).foregroundStyle(SfPalette.ink2).multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity)
    }

    private func waiting(_ text: String) -> some View {
        HStack(spacing: 10) {
            ProgressView().tint(SfPalette.sand)
            Text(text).font(.subheadline).foregroundStyle(SfPalette.ink2)
        }
        .padding(.top, 8)
    }

    @discardableResult
    private func accept(_ text: String) -> Bool {
        guard let invite = PairingInvite.parse(text) else { return false }
        if flow.step == .scan { flow.start(with: invite, model: model) }
        return true
    }

    private func takePending() {
        guard let invite = model.pendingInvite else { return }
        model.pendingInvite = nil
        flow.start(with: invite, model: model)
    }
}

/// The four verification emoji on sand tiles; they pop in one after another, once.
private struct EmojiRow: View {
    let emoji: [String]
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown = false

    var body: some View {
        HStack(spacing: 12) {
            ForEach(Array(emoji.enumerated()), id: \.offset) { pair in
                Text(pair.element).font(.system(size: 38))
                    .frame(width: 68, height: 68)
                    .background(LinearGradient(colors: [SfPalette.cream, SfPalette.creamBottom], startPoint: .top, endPoint: .bottom),
                                in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .scaleEffect(reduce || shown ? 1 : 0.4)
                    .opacity(reduce || shown ? 1 : 0)
                    .animation(reduce ? nil : .spring(response: 0.45, dampingFraction: 0.6).delay(Double(pair.offset) * 0.09), value: shown)
            }
        }
        .padding(.vertical, 8)
        .onAppear { shown = true }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Egyeztető jelek: " + emoji.joined(separator: " "))
    }
}

/// VisionKit QR scanner (live camera). Falls back to a hint where scanning is unavailable.
///
/// 1.7.3: the camera permission is asked for here first. `DataScannerViewController.isAvailable` is
/// false until the user has granted camera access, and nothing asked for it, so a fresh install only
/// ever showed "A kamera nem érhető el" and the app never appeared under Settings → Camera.
struct QRScanner: View {
    /// 4.1.0: which codes the scanner takes (the child's pairing QR by default; the dispatcher
    /// screen passes its own check).
    var accepts: (String) -> Bool = { PairingInvite.parse($0) != nil }
    let onCode: (String) -> Void
    @State private var access = AVCaptureDevice.authorizationStatus(for: .video)
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        content
            .task {
                guard access == .notDetermined else { return }
                _ = await AVCaptureDevice.requestAccess(for: .video)
                access = AVCaptureDevice.authorizationStatus(for: .video)
            }
            // Back from Settings with the camera switched on: show the scanner without reopening.
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { access = AVCaptureDevice.authorizationStatus(for: .video) }
            }
    }

    @ViewBuilder private var content: some View {
        switch access {
        case .authorized:
            if DataScannerViewController.isSupported && DataScannerViewController.isAvailable {
                DataScannerRepresentable(accepts: accepts, onCode: onCode)
            } else {
                unavailable("A kamera nem érhető el",
                            "Ezen az eszközön nem indul a beolvasó. Másold be a párosító linket, vagy olvasd be a QR-kódot az iPhone Kamera appjával.")
            }
        case .notDetermined:
            ProgressView().tint(SfPalette.sand)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(SfPalette.row)
        default:
            ContentUnavailableView {
                Label("Nincs hozzáférés a kamerához", systemImage: "camera.badge.ellipsis")
            } description: {
                Text("A QR-kód beolvasásához engedélyezd a kamerát a SafeFrame Szülő beállításaiban.")
            } actions: {
                Button("Beállítások megnyitása") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                .buttonStyle(.borderedProminent)
                .tint(SfPalette.terra)
            }
            .foregroundStyle(SfPalette.ink2)
            .background(SfPalette.row)
        }
    }

    private func unavailable(_ title: String, _ text: String) -> some View {
        ContentUnavailableView(title, systemImage: "camera.badge.ellipsis", description: Text(text))
            .foregroundStyle(SfPalette.ink2)
            .background(SfPalette.row)
    }
}

private struct DataScannerRepresentable: UIViewControllerRepresentable {
    let accepts: (String) -> Bool
    let onCode: (String) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let vc = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], qualityLevel: .balanced,
                                           recognizesMultipleItems: false, isHighFrameRateTrackingEnabled: false,
                                           isPinchToZoomEnabled: true, isGuidanceEnabled: true, isHighlightingEnabled: true)
        vc.delegate = context.coordinator
        try? vc.startScanning()
        return vc
    }

    /// 1.7.3: a start that did not take in `makeUIViewController` (controller not in place yet) is
    /// tried again here; never again after a code was taken.
    func updateUIViewController(_ vc: DataScannerViewController, context: Context) {
        guard !vc.isScanning, !context.coordinator.done else { return }
        try? vc.startScanning()
    }

    static func dismantleUIViewController(_ vc: DataScannerViewController, coordinator: Coordinator) {
        vc.stopScanning()
    }

    func makeCoordinator() -> Coordinator { Coordinator(accepts: accepts, onCode: onCode) }

    @MainActor
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let accepts: (String) -> Bool
        let onCode: (String) -> Void
        private(set) var done = false
        init(accepts: @escaping (String) -> Bool, onCode: @escaping (String) -> Void) { self.accepts = accepts; self.onCode = onCode }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            guard !done else { return }
            for item in addedItems {
                if case .barcode(let code) = item, let text = code.payloadStringValue, accepts(text) {
                    done = true
                    dataScanner.stopScanning()
                    onCode(text)
                    return
                }
            }
        }
    }
}
