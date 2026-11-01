import AVFoundation
import CoreImage.CIFilterBuiltins
import SafeFrameKit
import SafeFrameSync
import SwiftUI

/// Figma 8:219 "Kösd össze a telefonokat" on the child's phone: QR + code, then the four emoji,
/// then the parent PIN (docs/PAIRING_PROTOCOL.md §3).
struct ChildPairingView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var invite: PairingInvite?
    @State private var emoji: [String]?
    @State private var step = Step.qr
    @State private var pin = ""
    @State private var error: String?
    @State private var session: ChildPairing?

    enum Step { case qr, compare, pin, done }

    var body: some View {
        ZStack {
            AuroraBackground(kind: .pairing)
            ScrollView {
                VStack(spacing: 18) {
                    HStack { Spacer(); CircleButton(icon: "x", size: 36, label: L("Bezárás")) { dismiss() } }
                    Text(L("Kösd össze a telefonokat")).font(SFFont.largeTitle(30)).foregroundStyle(.white).multilineTextAlignment(.center)
                    switch step {
                    case .qr: qr
                    case .compare: compare
                    case .pin: pinEntry
                    case .done: done
                    }
                    if let error { Text(error).font(SFFont.footnote).foregroundStyle(SF.sunset).multilineTextAlignment(.center) }
                }
                .padding(20)
            }
        }
        .task { await start() }
    }

    private var qr: some View {
        VStack(spacing: 18) {
            Text(L("Olvasd be anya vagy apa telefonjával. Ezután a kérések és jelzések oda is megérkeznek – titkosítva, tartalom nélkül."))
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
                } else {
                    ProgressView().tint(.white).frame(width: 220, height: 220)
                }
            }
            .padding(24)
            .sfCard(RoundedRectangle(cornerRadius: 32, style: .continuous), fill: 0.12)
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
                CapsuleButton(title: L("Nem egyezik"), height: 50) { dismiss() }
                CapsuleButton(title: L("Egyezik"), icon: "check", filled: true, height: 50) { step = .pin }
            }
        }
    }

    private var pinEntry: some View {
        VStack(spacing: 18) {
            Text(L("A szülő adja meg a PIN-kódot ezen a telefonon.")).font(SFFont.body).foregroundStyle(SF.text75)
            PinPad(pin: $pin) { entered in
                pin = ""
                guard PinVault.check(entered) == .ok else { error = L("Ez nem a jó PIN-kód."); return }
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
            PrimaryButton(title: L("Kész")) { dismiss() }
        }
    }

    private func formatted(_ code: String) -> String { String(code.prefix(3)) + "-" + String(code.suffix(3)) }

    private func start() async {
        guard let api = SyncService.shared.api else { error = L("Nincs beállítva szerver."); return }
        let s = ChildPairing(api: api, existing: SyncService.family)
        session = s
        do {
            try await api.register()
            invite = try await s.start()
            while step == .qr {
                try await Task.sleep(for: .seconds(2))
                if let e = try await s.poll() { emoji = e; step = .compare }
            }
        } catch is CancellationError {
        } catch {
            self.error = L("Nem sikerült kapcsolódni. Ellenőrizd az internetet, és próbáld újra.")
        }
    }

    private func confirm() async {
        guard let session else { return }
        do {
            let secrets = try await session.confirm()
            model.pairingCompleted(secrets)
            step = .done
        } catch {
            self.error = L("A párosítás nem fejeződött be. Kezdjétek újra.")
        }
    }
}

/// Parent phone: scan the child's QR, show the emoji, wait for the child's phone to confirm.
struct ParentPairingView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var emoji: [String]?
    @State private var finished = false
    @State private var error: String?

    var body: some View {
        ZStack {
            AuroraBackground(kind: .pairing)
            VStack(spacing: 18) {
                HStack { Spacer(); CircleButton(icon: "x", size: 36, label: L("Bezárás")) { dismiss() } }
                Text(L("Kösd össze a telefonokat")).font(SFFont.largeTitle(30)).foregroundStyle(.white).multilineTextAlignment(.center)
                if finished {
                    SFIcon(name: "check", size: 44).foregroundStyle(.white).frame(width: 120, height: 120).background(SF.time, in: Circle())
                    Text(L("Összekötve. A kérések és jelzések ide érkeznek.")).font(SFFont.body).foregroundStyle(SF.text75)
                    PrimaryButton(title: L("Kész")) { dismiss() }
                } else if let emoji {
                    Text(L("Ugyanez a négy jel látszik a gyerek telefonján?")).font(SFFont.title2).foregroundStyle(.white).multilineTextAlignment(.center)
                    EmojiCode(emoji: emoji)
                    Text(L("Ha egyezik, koppints az „Egyezik” gombra a gyerek telefonján, és add meg ott a PIN-kódodat."))
                        .font(SFFont.body).foregroundStyle(SF.text75).multilineTextAlignment(.center)
                    ProgressView().tint(.white)
                } else {
                    Text(L("Olvasd be a QR-kódot a gyerek telefonjáról.")).font(SFFont.body).foregroundStyle(SF.text75)
                    QRScanner { code in Task { await claim(code) } }
                        .frame(height: 320)
                        .clipShape(RoundedRectangle(cornerRadius: 32, style: .continuous))
                        .overlay { RoundedRectangle(cornerRadius: 32, style: .continuous).strokeBorder(SF.hairline, lineWidth: 1) }
                }
                if let error { Text(error).font(SFFont.footnote).foregroundStyle(SF.sunset).multilineTextAlignment(.center) }
                Spacer()
            }
            .padding(20)
        }
    }

    private func claim(_ text: String) async {
        guard emoji == nil, let invite = PairingInvite.parse(text) else { return }
        guard let api = SyncService.shared.api else { error = L("Nincs beállítva szerver."); return }
        let session = ParentPairing(api: api, existing: SyncService.family)
        do {
            try await api.register()
            emoji = try await session.claim(invite)
            while true {
                try await Task.sleep(for: .seconds(2))
                if let secrets = try await session.finish() {
                    SharedStore.update { $0.role = .parent }
                    model.pairingCompleted(secrets)
                    finished = true
                    return
                }
            }
        } catch PairingError.qrKeyMismatch {
            error = L("A QR-kód nem egyezik a szerver adataival. Ne folytasd, és kezdjétek újra.")
        } catch {
            self.error = L("Nem sikerült a párosítás. A kód lejárhatott – kérj újat a gyerek telefonján.")
        }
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
