import SafeFrameParentKit
import SwiftUI
import VisionKit

/// Pairing with the child's Android phone (docs/PAIRING_PROTOCOL.md §3):
/// scan its QR → claim → both phones show four emoji → the parent taps "Egyezik" and types the PIN
/// on the child's phone → this phone receives the family key.
@MainActor
@Observable
final class PairingFlow {
    enum Step: Equatable {
        case scan
        case claiming
        case emoji([String])
        case done
        case failed(String)
    }

    var step: Step = .scan
    @ObservationIgnored private var pairing: ParentPairing?
    @ObservationIgnored private var polling: Task<Void, Never>?

    func start(with invite: PairingInvite, model: AppModel) {
        guard step != .claiming else { return }
        step = .claiming
        let relay = RelayService.shared
        guard let api = relay.api else { step = .failed("Nincs beállítva a SafeFrame szerver címe."); return }
        let p = ParentPairing(api: api, existing: RelayService.family)
        pairing = p
        Task {
            do {
                try await relay.register()
                let emoji = try await p.claim(invite)
                Haptics.tap()
                step = .emoji(emoji)
                poll(model: model)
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
                        try? await Task.sleep(nanoseconds: 1_200_000_000)
                        model.paired(with: secrets)
                        return
                    }
                } catch {
                    step = .failed(Self.message(error))
                    return
                }
            }
        }
    }

    func cancel() { polling?.cancel() }

    func retry() {
        polling?.cancel()
        pairing = nil
        step = .scan
    }

    static func message(_ error: Error) -> String {
        if let p = error as? PairingError {
            switch p {
            case .qrKeyMismatch: return "A QR-kód nem egyezik a szerver adataival. Ne folytasd, és kezdjétek újra."
            case .expired: return "A kód lejárt vagy már nem érvényes. Kérj új kódot a gyerek telefonján."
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
            default: return "A szerver hibát adott (\(r.status)). Próbáld újra."
            }
        }
        return "Nem sikerült kapcsolódni. Ellenőrizd az internetet, és próbáld újra."
    }
}

/// Android ParentPairingScreen: "Kösd össze a telefonokat", the scanner, then the four emoji.
struct PairingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var flow = PairingFlow()
    @State private var pasteHint = false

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
    }

    @ViewBuilder private var content: some View {
        switch flow.step {
        case .scan, .claiming:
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
            if flow.step == .claiming { ProgressView().tint(SfPalette.primary).controlSize(.large) }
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
            body16("Ha egyezik, koppints az „Egyezik” gombra a gyerek telefonján, és add meg ott a PIN-kódodat.")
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
