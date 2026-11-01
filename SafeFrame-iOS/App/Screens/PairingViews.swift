import AVFoundation
import CoreImage.CIFilterBuiltins
import SafeFrameKit
import SafeFrameSync
import SwiftUI
import UIKit

/// What went wrong, in words a parent can act on (relay error codes: docs/PAIRING_PROTOCOL.md).
enum PairingFailure {
    static func message(_ error: Error) -> String {
        if error is URLError { return L("Nincs internetkapcsolat. Ellenőrizd a Wi-Fit vagy a mobilnetet, és próbáld újra.") }
        if case PairingError.qrKeyMismatch = error { return L("A QR-kód nem egyezik a szerver adataival. Ne folytasd, és kezdjétek újra.") }
        guard let e = error as? RelayError else { return L("Váratlan hiba történt. Próbáld újra.") }
        switch e.code {
        case "rate_limited": return L("Túl sok próbálkozás. Várj egy percet, és próbáld újra.")
        case "pairing_not_found", "pairing_expired": return L("A kód lejárt. Kérj újat a gyerek telefonján.")
        case "already_claimed": return L("Ezt a kódot már beolvasták. Kérj újat a gyerek telefonján.")
        case "wrong_code": return L("A kód nem egyezik. Olvasd be újra a QR-kódot.")
        case "self_pairing": return L("A gyerek és a szülő app ugyanazt az azonosítót használja. Telepítsd újra a legújabb verziót mindkét appból.")
        case "different_families", "not_parent": return L("Ez a telefon már egy másik családhoz tartozik. Előbb töröld az adatokat a Beállításokban.")
        default:
            if e.status == 0 { return L("Nincs internetkapcsolat. Ellenőrizd a Wi-Fit vagy a mobilnetet, és próbáld újra.") }
            return LF("A szerver hibát jelzett (%@). Próbáld újra.", e.code.isEmpty ? String(e.status) : e.code)
        }
    }
}

/// Figma 8:219 "Kösd össze a telefonokat" on the child's phone: QR + code, then the four emoji,
/// then the parent PIN (docs/PAIRING_PROTOCOL.md §3). `closable: false` is the setup gate:
/// nothing else in the app opens before the phones are paired.
struct ChildPairingView: View {
    var closable = true
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var invite: PairingInvite?
    @State private var emoji: [String]?
    @State private var step = Step.qr
    @State private var pin = ""
    @State private var error: String?
    @State private var session: ChildPairing?
    @State private var attempt = 0
    @State private var copied = false

    enum Step { case qr, compare, pin, done }

    var body: some View {
        ZStack {
            AuroraBackground(kind: .pairing)
            ScrollView {
                VStack(spacing: 18) {
                    if closable { HStack { Spacer(); CircleButton(icon: "x", size: 36, label: L("Bezárás")) { dismiss() } } }
                    Text(L("Kösd össze a telefonokat")).font(SFFont.largeTitle(30)).foregroundStyle(.white).multilineTextAlignment(.center)
                        .padding(.top, closable ? 0 : 40)
                    switch step {
                    case .qr: qr
                    case .compare: compare
                    case .pin: pinEntry
                    case .done: done
                    }
                    if let error {
                        Text(error).font(SFFont.footnote).foregroundStyle(SF.sunset).multilineTextAlignment(.center)
                        if step == .qr { CapsuleButton(title: L("Új kód"), height: 46) { restart() } }
                    }
                }
                .padding(20)
            }
        }
        .task(id: attempt) { await start() }
        .modifier(PairingHaptics(matchShown: step == .compare, paired: step == .done, failed: error != nil))
    }

    private var qr: some View {
        VStack(spacing: 18) {
            Text(L("Olvasd be a SafeFrame Szülő appal anya vagy apa telefonján. Ezután a kérések és jelzések oda is megérkeznek – titkosítva, tartalom nélkül."))
                .font(SFFont.body).foregroundStyle(SF.text75).multilineTextAlignment(.center)
            VStack(spacing: 14) {
                if let invite, let image = QRCode.image(invite.uri) {
                    ZStack {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .padding(14)
                            .background(Color.white, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                        SFIcon(name: "shield", size: 22).foregroundStyle(.white)
                            .frame(width: 38, height: 38).background(SF.primary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }
                    .frame(width: 220, height: 220)
                    .accessibilityLabel(L("Párosító QR-kód"))
                    Text(LF("Kód: %@", formatted(invite.code))).font(.system(size: 17, weight: .semibold)).foregroundStyle(.white)
                } else if error == nil {
                    ProgressView().tint(.white).frame(width: 220, height: 220)
                }
            }
            .padding(24)
            .sfCard(RoundedRectangle(cornerRadius: 32, style: .continuous), fill: 0.12)
            if let invite {
                // Same phone or no camera at hand: the link carries exactly what the QR does.
                HStack(spacing: 10) {
                    ShareLink(item: invite.uri) {
                        Label(L("Küldés"), systemImage: "square.and.arrow.up").font(SFFont.body).foregroundStyle(.white)
                            .frame(maxWidth: .infinity).frame(height: 46)
                            .sfCard(Capsule(), fill: 0.14, shadow: false)
                    }
                    CapsuleButton(title: copied ? L("Kimásolva") : L("Link másolása"), height: 46) {
                        UIPasteboard.general.string = invite.uri
                        copied = true
                    }
                }
            }
            Text(L("A kód 10 percig érvényes, és csak egyszer használható."))
                .font(SFFont.footnote).foregroundStyle(SF.text60)
        }
    }

    private var compare: some View {
        VStack(spacing: 18) {
            Text(L("Ugyanez a négy jel látszik a szülő telefonján?")).font(SFFont.title2).foregroundStyle(.white).multilineTextAlignment(.center)
            EmojiCode(emoji: emoji ?? [])
            Text(L("Ha mind a négy egyezik, a kapcsolat biztonságos. Ha nem, ne folytasd.")).font(SFFont.body).foregroundStyle(SF.text75)
                .multilineTextAlignment(.center)
            HStack(spacing: 10) {
                CapsuleButton(title: L("Nem egyezik"), height: 50) { restart() }
                CapsuleButton(title: L("Egyezik"), icon: "check", filled: true, height: 50) {
                    // A fresh child phone has no PIN yet (it comes from the parent's phone after pairing).
                    if PinVault.isSet { step = .pin } else { Task { await confirm() } }
                }
            }
        }
    }

    private var pinEntry: some View {
        VStack(spacing: 18) {
            Text(L("A szülő adja meg a PIN-kódot ezen a telefonon.")).font(SFFont.body).foregroundStyle(SF.text75)
            PinPad(pin: $pin) { entered in
                pin = ""
                guard PinVault.check(entered) == .ok else { error = L("Ez nem a jó PIN-kód."); return }
                error = nil
                Task { await confirm() }
            }
        }
    }

    private var done: some View {
        VStack(spacing: 18) {
            SFIcon(name: "check", size: 44).foregroundStyle(.white).frame(width: 120, height: 120).background(SF.time, in: Circle())
            Text(L("Összekötve")).font(SFFont.title2).foregroundStyle(.white)
            ListGroup {
                ListRow(title: L("Szülő telefonja"), icon: "phone", iconColor: SF.mint, value: L("Összekötve"))
            }
            if closable { PrimaryButton(title: L("Kész")) { dismiss() } }
        }
    }

    private func formatted(_ code: String) -> String { String(code.prefix(3)) + "-" + String(code.suffix(3)) }

    private func restart() {
        invite = nil; emoji = nil; error = nil; copied = false; step = .qr
        attempt += 1
    }

    private func start() async {
        guard let api = SyncService.shared.api else { error = L("Nincs beállítva szerver."); return }
        let s = ChildPairing(api: api, existing: SyncService.family)
        session = s
        do {
            try await api.register()
            invite = try await s.start()
        } catch is CancellationError {
            return
        } catch {
            self.error = PairingFailure.message(error)
            return
        }
        // Polls every 2 s; a dropped request is retried, a dead session asks for a new code.
        var failures = 0
        while step == .qr, !Task.isCancelled {
            try? await Task.sleep(for: .seconds(2))
            do {
                if let e = try await s.poll() { emoji = e; step = .compare }
                failures = 0
            } catch let e as RelayError where e.status == 404 || e.status == 410 {
                self.error = L("A kód lejárt. Kérj új kódot.")
                return
            } catch {
                failures += 1
                if failures >= 5 { self.error = PairingFailure.message(error); return }
            }
        }
    }

    private func confirm() async {
        guard let session else { return }
        do {
            let secrets = try await session.confirm()
            step = .done
            model.pairingCompleted(secrets)
        } catch {
            self.error = PairingFailure.message(error)
        }
    }
}

/// Parent phone: scan the child's QR (or paste its link), show the emoji, wait for the child's
/// phone to confirm.
struct ParentPairingView: View {
    var closable = true
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var emoji: [String]?
    @State private var finished = false
    @State private var claiming = false
    @State private var error: String?

    var body: some View {
        ZStack {
            AuroraBackground(kind: .pairing)
            VStack(spacing: 18) {
                if closable { HStack { Spacer(); CircleButton(icon: "x", size: 36, label: L("Bezárás")) { dismiss() } } }
                Text(L("Kösd össze a telefonokat")).font(SFFont.largeTitle(30)).foregroundStyle(.white).multilineTextAlignment(.center)
                    .padding(.top, closable ? 0 : 40)
                if finished {
                    SFIcon(name: "check", size: 44).foregroundStyle(.white).frame(width: 120, height: 120).background(SF.time, in: Circle())
                    Text(L("Összekötve. A kérések és jelzések ide érkeznek.")).font(SFFont.body).foregroundStyle(SF.text75)
                    if closable { PrimaryButton(title: L("Kész")) { dismiss() } }
                } else if let emoji {
                    Text(L("Ugyanez a négy jel látszik a gyerek telefonján?")).font(SFFont.title2).foregroundStyle(.white).multilineTextAlignment(.center)
                    EmojiCode(emoji: emoji)
                    Text(L("Ha egyezik, koppints az „Egyezik” gombra a gyerek telefonján, és add meg ott a PIN-kódodat."))
                        .font(SFFont.body).foregroundStyle(SF.text75).multilineTextAlignment(.center)
                    ProgressView().tint(.white)
                } else {
                    Text(L("Olvasd be a QR-kódot a gyerek telefonjáról.")).font(SFFont.body).foregroundStyle(SF.text75)
                    ZStack {
                        QRScanner { code in claim(code) }
                        if claiming {
                            Color.black.opacity(0.45)
                            ProgressView().tint(.white)
                        }
                    }
                    .frame(height: 320)
                    .clipShape(RoundedRectangle(cornerRadius: 32, style: .continuous))
                    .overlay { RoundedRectangle(cornerRadius: 32, style: .continuous).strokeBorder(SF.hairline, lineWidth: 1) }
                    CapsuleButton(title: L("Link beillesztése"), height: 46) {
                        if let text = UIPasteboard.general.string, PairingInvite.parse(text) != nil {
                            claim(text)
                        } else {
                            error = L("A vágólapon nincs SafeFrame párosító link. A gyerek telefonján koppints a „Link másolása” gombra.")
                        }
                    }
                }
                if let error { Text(error).font(SFFont.footnote).foregroundStyle(SF.sunset).multilineTextAlignment(.center) }
                Spacer()
            }
            .padding(20)
        }
        .modifier(PairingHaptics(matchShown: emoji != nil, paired: finished, failed: error != nil))
    }

    /// The camera reports the same QR on every frame: only one claim may run at a time.
    private func claim(_ text: String) {
        guard emoji == nil, !claiming, let invite = PairingInvite.parse(text) else { return }
        claiming = true
        error = nil
        Task {
            defer { claiming = false }
            guard let api = SyncService.shared.api else { error = L("Nincs beállítva szerver."); return }
            let session = ParentPairing(api: api, existing: SyncService.family)
            do {
                try await api.register()
                emoji = try await session.claim(invite)
            } catch {
                self.error = PairingFailure.message(error)
                return
            }
            var failures = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(2))
                do {
                    if let secrets = try await session.finish() {
                        SharedStore.update { $0.role = .parent }
                        model.pairingCompleted(secrets)
                        finished = true
                        return
                    }
                    failures = 0
                } catch {
                    failures += 1
                    if failures >= 5 || (error as? RelayError)?.status == 404 {
                        self.error = PairingFailure.message(error)
                        emoji = nil
                        return
                    }
                }
            }
        }
    }
}

/// Pairing felt in the hand: a tick when the four emoji appear, success when paired, an error buzz.
/// A separate modifier keeps the screens' bodies simple enough for the type checker.
private struct PairingHaptics: ViewModifier {
    let matchShown: Bool
    let paired: Bool
    let failed: Bool

    func body(content: Content) -> some View {
        content
            .sensoryFeedback(.selection, trigger: matchShown) { _, new in new }
            .sensoryFeedback(.success, trigger: paired) { _, new in new }
            .sensoryFeedback(.error, trigger: failed) { _, new in new }
    }
}

struct EmojiCode: View {
    let emoji: [String]

    var body: some View {
        HStack(spacing: 12) {
            ForEach(Array(emoji.enumerated()), id: \.offset) { _, e in
                Text(e).font(.system(size: 40)).frame(width: 64, height: 64)
                    .sfCard(RoundedRectangle(cornerRadius: 18, style: .continuous), fill: 0.14, shadow: false)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

enum QRCode {
    static func image(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "H" // room for the logo in the middle
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// AVFoundation QR reader (camera permission: NSCameraUsageDescription).
struct QRScanner: UIViewControllerRepresentable {
    let found: (String) -> Void

    func makeUIViewController(context: Context) -> ScannerController {
        let c = ScannerController()
        c.found = found
        return c
    }

    func updateUIViewController(_: ScannerController, context _: Context) {}

    final class ScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
        var found: ((String) -> Void)?
        private let session = AVCaptureSession()

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .black
            guard let device = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: device),
                  session.canAddInput(input) else { return }
            session.addInput(input)
            let output = AVCaptureMetadataOutput()
            guard session.canAddOutput(output) else { return }
            session.addOutput(output)
            output.setMetadataObjectsDelegate(self, queue: .main)
            output.metadataObjectTypes = [.qr]
            let preview = AVCaptureVideoPreviewLayer(session: session)
            preview.videoGravity = .resizeAspectFill
            preview.frame = view.layer.bounds
            view.layer.addSublayer(preview)
            DispatchQueue.global(qos: .userInitiated).async { [session] in session.startRunning() }
        }

        override func viewDidLayoutSubviews() {
            super.viewDidLayoutSubviews()
            view.layer.sublayers?.first { $0 is AVCaptureVideoPreviewLayer }?.frame = view.bounds
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            session.stopRunning()
        }

        func metadataOutput(_: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from _: AVCaptureConnection) {
            guard let text = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
            found?(text)
        }
    }
}
