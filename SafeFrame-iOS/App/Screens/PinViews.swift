import SafeFrameKit
import SwiftUI

/// 4–6 digit pad on glass keys; used for setup, change and unlocking the parent view.
struct PinPad: View {
    @Binding var pin: String
    var length = 4
    var onComplete: (String) -> Void

    var body: some View {
        VStack(spacing: 28) {
            HStack(spacing: 16) {
                ForEach(0..<length, id: \.self) { i in
                    Circle()
                        .fill(i < pin.count ? Color.white : Color.white.opacity(0.18))
                        .frame(width: 14, height: 14)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(LF("%d / %d számjegy megadva", pin.count, length))

            GlassGroup(spacing: 14) {
                VStack(spacing: 14) {
                    ForEach([[1, 2, 3], [4, 5, 6], [7, 8, 9]], id: \.self) { row in
                        HStack(spacing: 22) { ForEach(row, id: \.self) { key("\($0)") } }
                    }
                    HStack(spacing: 22) {
                        Color.clear.frame(width: 76, height: 76)
                        key("0")
                        Button { if !pin.isEmpty { pin.removeLast() } } label: {
                            SFIcon(name: "x", size: 22).foregroundStyle(.white).frame(width: 76, height: 76)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(L("Törlés"))
                    }
                }
            }
        }
    }

    private func key(_ digit: String) -> some View {
        Button {
            guard pin.count < length else { return }
            pin.append(digit)
            if pin.count == length { onComplete(pin) }
        } label: {
            Text(digit).font(.system(size: 30, weight: .medium)).foregroundStyle(.white)
                .frame(width: 76, height: 76)
                .sfGlass(Circle(), fill: 0.14, interactive: true)
                .contentShape(Circle())
        }
        .buttonStyle(PressableStyle())
    }
}

/// Opens the parent view on the child's phone; recovery code as a way out.
struct ParentUnlockView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var pin = ""
    @State private var message = ""
    @State private var recovery = false
    @State private var code = ""

    var body: some View {
        ZStack {
            AuroraBackground(kind: .parent)
            VStack(spacing: 24) {
                HStack {
                    Spacer()
                    CircleButton(icon: "x", size: 36, label: L("Bezárás")) { dismiss() }
                }
                Spacer()
                Text(L("Szülői mód")).font(SFFont.largeTitle()).foregroundStyle(.white)
                Text(message.isEmpty ? L("Add meg a szülői PIN-kódot.") : message)
                    .sensoryFeedback(.error, trigger: message) { _, new in !new.isEmpty }
                    .font(SFFont.body).foregroundStyle(message.isEmpty ? SF.text75 : SF.sunset)
                PinPad(pin: $pin) { entered in
                    switch PinVault.check(entered) {
                    case .ok:
                        model.parentUnlocked = true
                        dismiss()
                    case .wrong:
                        message = L("Ez nem a jó PIN-kód.")
                        pin = ""
                    case .locked(let seconds):
                        message = LF("Túl sok próbálkozás. Próbáld újra %d másodperc múlva.", seconds)
                        pin = ""
                    }
                }
                Spacer()
                Button(L("Elfelejtettem a PIN-kódot")) { recovery = true }
                    .font(SFFont.body).foregroundStyle(SF.periwinkle)
            }
            .padding(20)
        }
        .alert(L("Helyreállító kód"), isPresented: $recovery) {
            TextField("ABCD-EFGH", text: $code).textInputAutocapitalization(.characters)
            Button(L("Mégse"), role: .cancel) { code = "" }
            Button(L("Tovább")) {
                if PinVault.checkRecovery(code) {
                    model.parentUnlocked = true
                    dismiss()
                } else {
                    message = L("Ez a kód nem egyezik.")
                }
                code = ""
            }
        } message: {
            Text(L("Az a kód, amit a beállításkor felírtál."))
        }
    }
}

/// PIN setup (onboarding) or change (settings); shows the recovery code once.
struct PinSetupView: View {
    enum Mode { case onboarding, change }
    let mode: Mode
    var finished: () -> Void = {}
    @Environment(\.dismiss) private var dismiss
    @State private var first = ""
    @State private var pin = ""
    @State private var recoveryCode: String?
    @State private var message = ""

    var body: some View {
        ZStack {
            AuroraBackground(kind: .parent)
            VStack(spacing: 22) {
                if let recoveryCode {
                    Spacer()
                    Text(L("Helyreállító kód")).font(SFFont.largeTitle(30)).foregroundStyle(.white)
                    Text(L("Ha elfelejted a PIN-t, ezzel tudod visszaállítani. Írd fel, és tedd el a telefontól távol. Később nem látod újra."))
                        .font(SFFont.body).foregroundStyle(SF.text75).multilineTextAlignment(.center)
                    Text(recoveryCode).font(.system(size: 34, weight: .bold, design: .monospaced)).foregroundStyle(.white)
                        .padding(.horizontal, 24).padding(.vertical, 16)
                        .sfCard(RoundedRectangle(cornerRadius: 22, style: .continuous))
                        .textSelection(.enabled)
                    Spacer()
                    PrimaryButton(title: L("Felírtam")) {
                        finished()
                        if mode == .change { dismiss() }
                    }
                } else {
                    Spacer()
                    Text(L("Szülői PIN-kód")).font(SFFont.largeTitle(30)).foregroundStyle(.white)
                    Text(message.isEmpty
                         ? (first.isEmpty ? L("Ezzel nyitod meg a szülői nézetet. Ne a gyerek születésnapja legyen.") : L("Írd be még egyszer."))
                         : message)
                        .font(SFFont.body).foregroundStyle(message.isEmpty ? SF.text75 : SF.sunset).multilineTextAlignment(.center)
                        .sensoryFeedback(.error, trigger: message) { _, new in !new.isEmpty }
                    PinPad(pin: $pin) { entered in
                        if first.isEmpty {
                            if isWeak(entered) {
                                message = L("Ez túl könnyen kitalálható. Válassz másikat.")
                            } else {
                                first = entered
                                message = ""
                            }
                        } else if entered == first {
                            recoveryCode = PinVault.set(pin: entered)
                            Task { await FamilyActions.sendPin() } // same PIN on every family phone
                        } else {
                            message = L("A két PIN-kód nem egyezik. Kezdjük újra.")
                            first = ""
                        }
                        pin = ""
                    }
                    Spacer()
                }
            }
            .padding(20)
        }
    }

    private func isWeak(_ p: String) -> Bool {
        let digits = p.compactMap { $0.wholeNumberValue }
        let ascending = zip(digits, digits.dropFirst()).allSatisfy { $1 == $0 + 1 }
        let descending = zip(digits, digits.dropFirst()).allSatisfy { $1 == $0 - 1 }
        return Set(digits).count == 1 || ascending || descending
    }
}
