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
        let p = ParentPairing(api: api, existing: RelayService.family)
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
            default: return "A szerver hibát adott (\(r.status)). Próbáld újra."
            }
        }
        return "Nem sikerült kapcsolódni. Ellenőrizd az internetet, és próbáld újra."
    }
}

/// Android ParentPairingScreen: "Kösd össze a telefonokat", the scanner, the family PIN, then the four emoji.
struct PairingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var flow = PairingFlow()
    @State private var pasteHint = false
    @State private var pin = ""

    var body: some View {
        ZStack {
            CurtainBackground()
            ScrollView {
                VStack(spacing: 18) {
                    HStack {
                        Spacer()
                        CapsuleButton(title: "Bezárás", height: 40) { flow.cancel(); dismiss() }
                    }
                    Text("Kösd össze a telefonokat").font(SfFont.serif(30)).foregroundStyle(SfPalette.ink)
                        .multilineTextAlignment(.center).frame(maxWidth: .infinity)
                    content
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
            }
            .scrollIndicators(.hidden)
        }
        .preferredColorScheme(.dark)
        .onAppear(perform: takePending)
        .onChange(of: model.pendingInvite) { _, _ in takePending() }
        .onChange(of: model.phase) { _, p in if p == .ready { dismiss() } }
        .onChange(of: pin) { _, p in
            guard p.count == PinPad.length else { return }
            pin = ""
            flow.submit(pin: p, model: model)
        }
    }

    @ViewBuilder private var content: some View {
        switch flow.step {
        case .scan, .preparing:
            body16("Olvasd be a QR-kódot a gyerek telefonjáról.")
            QRScanner { text in accept(text) }
                .frame(maxWidth: .infinity)
                .frame(height: 320)
                .clipShape(RoundedRectangle(cornerRadius: 32, style: .continuous))
            CapsuleButton(title: "Link beillesztése", fullWidth: true) {
                pasteHint = !accept(UIPasteboard.general.string ?? "")
            }
            if pasteHint {
                Text("A vágólapon nincs párosító link. A gyerek telefonján koppints a „Link küldése” gombra, és küldd át ide.")
                    .font(SfFont.bodySmall).foregroundStyle(SfPalette.ink2).multilineTextAlignment(.center)
            }
            if flow.step == .preparing { ProgressView().tint(SfPalette.primary).controlSize(.large) }
        case .pin(let left, let message):
            body16("Ugyanazt a PIN-kódot add meg, amelyet a gyerek telefonján állítottál be a telepítéskor.")
            PinPad(title: "Add meg a családi PIN-kódot", entered: $pin,
                   message: message ?? ((1...4).contains(left) ? "Még \(left) próbálkozás" : nil),
                   isError: message != nil)
            CapsuleButton(title: "Mégse", fullWidth: true) { pin = ""; flow.retry() }
        case .checking:
            body16("PIN-kód ellenőrzése…")
            ProgressView().tint(SfPalette.primary).controlSize(.large)
        case .emoji(let emoji):
            Text("Ugyanez a négy jel látszik a gyerek telefonján?").font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink)
                .multilineTextAlignment(.center).frame(maxWidth: .infinity)
            HStack(spacing: 12) {
                ForEach(Array(emoji.enumerated()), id: \.offset) { pair in
                    Text(pair.element).font(.system(size: 36))
                        .frame(width: 64, height: 64)
                        .background(SfPalette.raised, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(emoji.joined(separator: " "))
            body16("Ha egyezik, koppints az „Egyezik” gombra a gyerek telefonján.")
            ProgressView().tint(SfPalette.primary).controlSize(.large)
        case .done:
            SfIcon.check.image.resizable().renderingMode(.template).frame(width: 56, height: 56)
                .foregroundStyle(SfPalette.onButton).padding(20).background(SfPalette.button, in: Circle())
            Text("Összekötve").font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink)
        case .failed(let msg):
            body16(msg, color: SfPalette.attention)
            PrimaryButton(title: "Újra") { flow.retry() }
        }
    }

    private func body16(_ text: String, color: Color = SfPalette.ink2) -> some View {
        Text(text).font(SfFont.sans(16)).foregroundStyle(color).multilineTextAlignment(.center).frame(maxWidth: .infinity)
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

/// VisionKit QR scanner (live camera). Falls back to a hint where scanning is unavailable.
struct QRScanner: View {
    let onCode: (String) -> Void

    var body: some View {
        if DataScannerViewController.isSupported && DataScannerViewController.isAvailable {
            DataScannerRepresentable(onCode: onCode)
        } else {
            ContentUnavailableView("A kamera nem érhető el", systemImage: "camera.badge.ellipsis",
                                   description: Text("Engedélyezd a kamerát a Beállításokban, vagy olvasd be a QR-kódot az iPhone Kamera appjával."))
                .background(SfPalette.card)
        }
    }
}

private struct DataScannerRepresentable: UIViewControllerRepresentable {
    let onCode: (String) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let vc = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], qualityLevel: .balanced,
                                           recognizesMultipleItems: false, isHighFrameRateTrackingEnabled: false,
                                           isPinchToZoomEnabled: true, isGuidanceEnabled: true, isHighlightingEnabled: true)
        vc.delegate = context.coordinator
        try? vc.startScanning()
        return vc
    }

    func updateUIViewController(_ vc: DataScannerViewController, context: Context) {}

    static func dismantleUIViewController(_ vc: DataScannerViewController, coordinator: Coordinator) {
        vc.stopScanning()
    }

    func makeCoordinator() -> Coordinator { Coordinator(onCode: onCode) }

    @MainActor
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onCode: (String) -> Void
        private var done = false
        init(onCode: @escaping (String) -> Void) { self.onCode = onCode }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            guard !done else { return }
            for item in addedItems {
                if case .barcode(let code) = item, let text = code.payloadStringValue, PairingInvite.parse(text) != nil {
                    done = true
                    dataScanner.stopScanning()
                    onCode(text)
                    return
                }
            }
        }
    }
}
