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
            case .qrKeyMismatch: return "A QR-kód nem egyezik azzal, amit a szerver mutat. Kérj új kódot a gyerek telefonján."
            case .expired: return "A párosítás lejárt (10 perc). Kérj új kódot a gyerek telefonján."
            default: return "A párosítás nem sikerült. Próbáld újra."
            }
        }
        if let r = error as? RelayError {
            switch r.code {
            case "wrong_code": return "Hibás kód. Kérj új kódot a gyerek telefonján."
            case "already_claimed": return "Ezt a kódot már beolvasta egy másik telefon."
            case "pairing_not_found": return "A kód lejárt vagy már nem érvényes. Kérj újat a gyerek telefonján."
            case "different_families": return "A gyerek telefonja egy másik családhoz tartozik. Előbb ott bontsd a párosítást."
            case "not_parent": return "Ez az iPhone gyerekként van egy családban."
            case "self_pairing": return "Saját magával nem párosítható a telefon."
            case "key_mismatch": return "Ez az eszköz más kulccsal van regisztrálva. Telepítsd újra az appot."
            case "no_relay": return "Nincs beállítva a SafeFrame szerver címe."
            default: return "A szerver hibát adott (\(r.status)). Próbáld újra."
            }
        }
        return "Nem érem el a SafeFrame szervert. Ellenőrizd az internetkapcsolatot."
    }
}

struct PairingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var flow = PairingFlow()
    @State private var manual = ""
    @State private var showManual = false

    var body: some View {
        NavigationStack {
            Group {
                switch flow.step {
                case .scan: scanStep
                case .claiming: ProgressView("Kapcsolódás…").controlSize(.large)
                case .emoji(let e): emojiStep(e)
                case .done: doneStep
                case .failed(let msg): failedStep(msg)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .navigationTitle("Párosítás")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Bezárás", systemImage: "xmark") { flow.cancel(); dismiss() }
                }
            }
        }
        .onAppear(perform: takePending)
        .onChange(of: model.pendingInvite) { _, _ in takePending() }
        .onChange(of: model.phase) { _, p in if p == .ready { dismiss() } }
    }

    private func takePending() {
        guard let invite = model.pendingInvite else { return }
        model.pendingInvite = nil
        flow.start(with: invite, model: model)
    }

    private var scanStep: some View {
        VStack(spacing: 20) {
            Text("A gyerek telefonján nyisd meg a SafeFrame-et, és válaszd a párosítást. Olvasd be a megjelenő QR-kódot.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .padding(.horizontal)
            QRScanner { text in
                if let invite = PairingInvite.parse(text) { flow.start(with: invite, model: model) }
            }
            .clipShape(.rect(cornerRadius: 28, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 28, style: .continuous).stroke(Brand.accent.opacity(0.6), lineWidth: 2) }
            .aspectRatio(1, contentMode: .fit)
            .padding(.horizontal, 24)
            Button("Kód beillesztése", systemImage: "doc.on.clipboard") { showManual = true }
                .buttonStyle(.glass)
        }
        .padding(.vertical)
        .alert("Párosító link", isPresented: $showManual) {
            TextField("safeframe://pair?…", text: $manual)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            Button("Mehet") {
                if let invite = PairingInvite.parse(manual) { flow.start(with: invite, model: model) }
                else { flow.step = .failed("Ez nem SafeFrame párosító link.") }
            }
            Button("Mégse", role: .cancel) {}
        } message: {
            Text("Ha a kamera nem működik, másold be a gyerek telefonján megosztott párosító linket.")
        }
    }

    private func emojiStep(_ emoji: [String]) -> some View {
        VStack(spacing: 28) {
            Text("Ugyanez a négy jel látszik a gyerek telefonján?")
                .font(.title2.bold())
                .multilineTextAlignment(.center)
            HStack(spacing: 14) {
                ForEach(Array(emoji.enumerated()), id: \.offset) { _, e in
                    Text(e)
                        .font(.system(size: 48))
                        .frame(width: 72, height: 72)
                        .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 20, style: .continuous))
                }
            }
            .accessibilityElement(children: .combine)
            VStack(spacing: 8) {
                Text("Ha egyezik, a gyerek telefonján koppints az „Egyezik” gombra, és írd be ott a szülői PIN-t.")
                Text("Ha nem egyezik, ne folytasd: zárd be, és kérj új kódot.")
                    .foregroundStyle(Brand.danger)
            }
            .font(.subheadline)
            .multilineTextAlignment(.center)
            .padding(.horizontal)
            ProgressView("Várakozás a gyerek telefonjára…")
        }
        .padding()
    }

    private var doneStep: some View {
        VStack(spacing: 16) {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 72))
                .foregroundStyle(Brand.ok)
                .symbolEffect(.bounce, value: flow.step)
            Text("Párosítva").font(.title.bold())
            Text("Innen irányíthatod a gyerek telefonját.").foregroundStyle(.secondary)
        }
    }

    private func failedStep(_ msg: String) -> some View {
        VStack(spacing: 16) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 56))
                .foregroundStyle(Brand.warn)
            Text(msg)
                .multilineTextAlignment(.center)
                .padding(.horizontal)
            Button("Újra", systemImage: "arrow.clockwise") { flow.retry() }
                .buttonStyle(.glassProminent)
        }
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
                .background(Color(.secondarySystemGroupedBackground))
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
