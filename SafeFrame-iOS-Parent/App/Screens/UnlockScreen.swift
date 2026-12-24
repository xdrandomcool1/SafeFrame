import SafeFrameParentKit
import SwiftUI

/// The app's own lock: the family PIN, Face ID / Touch ID as the shortcut.
struct UnlockScreen: View {
    @Environment(AppModel.self) private var model
    @State private var pin = ""
    @State private var message: String?
    @State private var lockedFor = 0
    @State private var errors = 0
    @State private var checking = false

    var body: some View {
        VStack(spacing: 0) {
            Spacer(minLength: 12)
            AuraDisc(size: 104, mood: .sage) { ShieldMark(width: 46) }.padding(.bottom, 30)
            Text("SafeFrame Szülő").sfDisplay(34, relativeTo: .title1).foregroundStyle(SfPalette.ink)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 20)
            PinPad(title: "Add meg a családi PIN-kódot", entered: $pin,
                   message: lockedFor > 0 ? "Túl sok próbálkozás. Próbáld újra \(lockedFor) mp múlva." : message,
                   isError: lockedFor > 0 || message != nil, enabled: lockedFor == 0 && !checking, errors: errors)
            Spacer(minLength: 12)
            if let bio = PinVault.biometryName {
                Button {
                    Task { await biometry() }
                } label: {
                    Label("Feloldás \(bio)-szel", systemImage: bio == "Face ID" ? "faceid" : "touchid")
                        .font(.body.weight(.medium))
                }
                .buttonStyle(.glass)
                .controlSize(.large)
                .padding(.bottom, 12)
            }
        }
        .padding(.horizontal, Sf.gutter)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background { NightBackground() }
        .task { await biometry() }
        .task(id: lockedFor) {
            guard lockedFor > 0 else { return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            lockedFor -= 1
        }
        .onChange(of: pin) { _, p in
            if p.count == PinPad.length, !checking { check(p) } else if !p.isEmpty { message = nil }
        }
    }

    private func biometry() async {
        if await PinVault.unlockWithBiometrics() { model.locked = false }
    }

    private func check(_ p: String) {
        guard !checking else { return }
        checking = true
        Task {
            defer { checking = false; pin = "" }
            switch await PinVault.check(p) {
            case .ok, .noPin: model.locked = false
            case .wrong: message = "Hibás PIN-kód"; errors += 1; Haptics.warn()
            case .locked(let s): lockedFor = s; errors += 1; Haptics.warn()
            case .unavailable: message = "A kulcstartó nem érhető el. Próbáld újra."; errors += 1; Haptics.warn()
            }
        }
    }
}

/// Title, four dots, a message line and a 3 × 4 keypad of glass keys (the iOS passcode layout).
/// The dots fill with a spring; a wrong PIN shakes them once.
struct PinPad: View {
    static let length = 4
    let title: String
    @Binding var entered: String
    var message: String?
    var isError = false
    var enabled = true
    var errors = 0
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        VStack(spacing: 0) {
            if !title.isEmpty {
                Text(title).font(.headline).foregroundStyle(SfPalette.ink).multilineTextAlignment(.center)
            }
            HStack(spacing: 20) {
                ForEach(0..<Self.length, id: \.self) { i in
                    let filled = i < entered.count
                    Circle()
                        .fill(filled ? SfPalette.amber : Color.clear)
                        .overlay { Circle().strokeBorder(filled ? SfPalette.amber : SfPalette.ink.opacity(0.4), lineWidth: 1.5) }
                        .frame(width: 14, height: 14)
                        .scaleEffect(filled && !reduce ? 1.12 : 1)
                        .animation(reduce ? nil : SfEase.spring, value: filled)
                }
            }
            .padding(.top, 20)
            .sfShake(errors)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(entered.count) / \(Self.length) számjegy megadva")
            Text(message ?? " ")
                .font(.footnote)
                .foregroundStyle(isError ? SfPalette.negative : SfPalette.ink2)
                .multilineTextAlignment(.center)
                .frame(minHeight: 36)
                .padding(.horizontal, 24)
                .padding(.top, 10)
            GlassEffectContainer(spacing: 2) {
                VStack(spacing: 14) {
                    ForEach([["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"], ["", "0", "<"]], id: \.self) { row in
                        HStack(spacing: 22) {
                            ForEach(row, id: \.self) { key in keyView(key) }
                        }
                    }
                }
            }
            .padding(.top, 8)
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder private func keyView(_ key: String) -> some View {
        switch key {
        case "": Color.clear.frame(width: 76, height: 76)
        case "<":
            Button {
                Haptics.tap()
                if !entered.isEmpty { entered.removeLast() }
            } label: {
                Image(systemName: "delete.backward").font(.title3).foregroundStyle(SfPalette.ink)
                    .frame(width: 76, height: 76).contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(!enabled || entered.isEmpty)
            .opacity(entered.isEmpty ? 0.35 : 1)
            .accessibilityLabel("Törlés")
        default:
            Button {
                guard entered.count < Self.length else { return }
                Haptics.tap()
                entered.append(key)
            } label: {
                Text(key).font(SfFont.numeral(28)).foregroundStyle(SfPalette.ink)
                    .frame(width: 60, height: 60)
            }
            .buttonStyle(.glass)
            .buttonBorderShape(.circle)
            .disabled(!enabled)
        }
    }
}
