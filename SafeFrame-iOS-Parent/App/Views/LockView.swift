import SafeFrameParentKit
import SwiftUI

/// The parent view's lock: Face ID first, the family PIN as fallback (same PIN as on the child's
/// phone; it arrives from there right after pairing).
struct LockView: View {
    @Environment(AppModel.self) private var model
    @State private var pin = ""
    @State private var message: String?
    @State private var checking = false

    var body: some View {
        VStack(spacing: 28) {
            Spacer()
            Image(systemName: "lock.shield.fill")
                .font(.system(size: 52))
                .foregroundStyle(Brand.accent)
            Text("Szülői nézet").font(.title.bold())
            PinDots(count: pin.count)
            Text(message ?? "Írd be a családi PIN-t")
                .font(.subheadline)
                .foregroundStyle(message == nil ? Color.secondary : Brand.danger)
            PinPad(pin: $pin, maxLength: 8, biometry: PinVault.biometryName, onBiometry: biometry, onSubmit: submit)
                .disabled(checking)
            Spacer()
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemGroupedBackground))
        .task { await biometry() }
    }

    private func biometry() async {
        if await PinVault.unlockWithBiometrics() { model.locked = false }
    }

    private func submit() {
        guard pin.count >= 4 else { return }
        checking = true
        Task {
            let r = await PinVault.check(pin)
            checking = false
            switch r {
            case .ok, .noPin: model.locked = false
            case .wrong: message = "Hibás PIN"; Haptics.warn()
            case .locked(let s): message = "Túl sok próbálkozás. Várj \(s) mp-et."; Haptics.warn()
            }
            pin = ""
        }
    }
}

struct PinDots: View {
    let count: Int
    var body: some View {
        HStack(spacing: 14) {
            ForEach(0..<max(4, count), id: \.self) { i in
                Circle()
                    .fill(i < count ? Color.primary : Color(.tertiarySystemFill))
                    .frame(width: 14, height: 14)
            }
        }
        .animation(.snappy, value: count)
        .accessibilityLabel("\(count) számjegy beírva")
    }
}

/// A numeric keypad. "OK" submits; the biometry key appears when Face ID is available.
struct PinPad: View {
    @Binding var pin: String
    var maxLength = 8
    var biometry: String?
    var onBiometry: (() async -> Void)?
    var onSubmit: () -> Void

    private static let rows = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"]]

    var body: some View {
        // One container: twelve glass keys next to each other render and sample together.
        GlassEffectContainer(spacing: 6) {
            keys
        }
    }

    private var keys: some View {
        VStack(spacing: 14) {
            ForEach(Self.rows, id: \.self) { row in
                HStack(spacing: 22) { ForEach(row, id: \.self) { key($0) } }
            }
            HStack(spacing: 22) {
                if let biometry, let onBiometry {
                    round(systemImage: biometry == "Face ID" ? "faceid" : "touchid", label: biometry) { Task { await onBiometry() } }
                } else {
                    round(systemImage: "delete.left", label: "Törlés") { if !pin.isEmpty { pin.removeLast() } }
                }
                key("0")
                round(systemImage: pin.count >= 4 ? "checkmark" : "delete.left", label: pin.count >= 4 ? "OK" : "Törlés") {
                    if pin.count >= 4 { onSubmit() } else if !pin.isEmpty { pin.removeLast() }
                }
            }
        }
    }

    private func key(_ digit: String) -> some View {
        Button {
            guard pin.count < maxLength else { return }
            pin.append(digit)
            Haptics.tap()
        } label: {
            Text(digit).font(.title.weight(.medium)).frame(width: 76, height: 76)
        }
        .buttonStyle(.glass)
        .buttonBorderShape(.circle)
    }

    private func round(systemImage: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage).font(.title2).frame(width: 76, height: 76)
        }
        .buttonStyle(.glass)
        .buttonBorderShape(.circle)
        .accessibilityLabel(label)
    }
}
