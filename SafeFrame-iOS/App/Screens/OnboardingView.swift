import SafeFrameKit
import SwiftUI

/// Welcome → whose phone → permissions → PIN (child's phone) → done.
struct OnboardingView: View {
    @EnvironmentObject private var model: AppModel
    @State private var step = Step.welcome
    @State private var role: DeviceRole = .child
    @State private var name = ""

    enum Step { case welcome, role, permissions, keyboard, pin }

    var body: some View {
        ZStack {
            AuroraBackground(kind: step == .welcome ? .parent : .child)
            switch step {
            case .welcome: welcome
            case .role: roleStep
            case .permissions: permissions
            case .keyboard: keyboard
            case .pin:
                PinSetupView(mode: .onboarding) { model.completeOnboarding(role: role, childName: name) }
            }
        }
        .animation(.smooth, value: step)
    }

    private var welcome: some View {
        OnboardingPage(title: L("Szülői felügyelet, ami nem kémkedik"),
                       body: L("A SafeFrame a gyerek telefonján, a telefonon belül dolgozik. Segít, amikor kell, és soha nem olvas bele semmibe."),
                       button: L("Kezdjük")) {
            VStack(alignment: .leading, spacing: 14) {
                bullet(L("A tartalom soha nem hagyja el a gyerek telefonját."))
                bullet(L("Csak titkosított jelzések és kérések mennek a családi telefonok között."))
                bullet(L("Te témát és időpontot látsz – soha a szöveget."))
            }
        } next: { step = .role }
    }

    private var roleStep: some View {
        OnboardingPage(title: L("Kié ez a telefon?"), body: L("A beállítás ehhez igazodik. Később módosíthatod."),
                       button: L("Tovább"), enabled: role == .parent || !name.trimmingCharacters(in: .whitespaces).isEmpty) {
            VStack(spacing: 12) {
                RoleCard(title: L("A gyerekem telefonja"), subtitle: L("Itt működnek a korlátok, a billentyűzet és a megállapodás."),
                         icon: "lock", selected: role == .child) { role = .child }
                RoleCard(title: L("Az én telefonom"), subtitle: L("Szülői nézet: kérések, jelzések, korlátok a gyerek telefonjáról."),
                         icon: "id", selected: role == .parent) { role = .parent }
                TextField("", text: $name, prompt: Text(L("A gyerek neve")).foregroundStyle(SF.text60))
                    .font(.system(size: 17)).foregroundStyle(.white)
                    .padding(.horizontal, 18).frame(height: 56)
                    .sfCard(Capsule(), fill: 0.12, shadow: false)
                    .textContentType(.givenName)
            }
        } next: { step = .permissions }
    }

    private var permissions: some View {
        OnboardingPage(title: L("Engedélyek"), body: role == .child
                       ? L("A Képernyőidő-hozzáféréssel tudja a SafeFrame betartatni a korlátokat. Az értesítésekből tudod meg, ha döntöttek a kérésedről.")
                       : L("Az értesítésekből tudod meg azonnal, ha a gyerek több időt kér, vagy jelzés érkezik."),
                       button: L("Tovább")) {
            VStack(spacing: 12) {
                if role == .child {
                    PermissionRow(title: L("Képernyőidő"), done: model.screenTime == .approved,
                                  note: model.screenTime == .entitlementPending ? L("jóváhagyás folyamatban") : nil) {
                        Task { await model.requestScreenTime() }
                    }
                }
                PermissionRow(title: L("Értesítések"), done: false) {
                    Task { _ = await Notifications.requestPermission(); UIApplication.shared.registerForRemoteNotifications() }
                }
            }
        } next: {
            // The parent phone needs no PIN: the parent PIN lives on the child's phone.
            if role == .child { step = .keyboard } else { model.completeOnboarding(role: .parent, childName: name) }
        }
    }

    private var keyboard: some View {
        OnboardingPage(title: L("SafeFrame billentyűzet"),
                       body: L("Írás közben, a telefonon belül felismeri a bántó, veszélyes vagy túl személyes üzeneteket, és küldés előtt finoman szól."),
                       button: L("Tovább")) {
            VStack(alignment: .leading, spacing: 14) {
                bullet(L("A „Teljes hozzáférés” csak azért kell, hogy a billentyűzet a SafeFrame saját tárolójába írhasson egy jelzést (téma + időpont)."))
                bullet(L("A billentyűzet soha nem használ internetet, és nem ment el semmit, amit a gyerek ír."))
                bullet(L("Beállítások → Általános → Billentyűzet → Billentyűzetek → SafeFrame."))
                CapsuleButton(title: L("Beállítások megnyitása")) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
            }
        } next: { step = .pin }
    }

    private func bullet(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            SFIcon(name: "check", size: 18).foregroundStyle(SF.mint).padding(.top, 2)
            Text(text).font(.system(size: 17)).foregroundStyle(SF.text90).fixedSize(horizontal: false, vertical: true)
        }
    }
}

private struct OnboardingPage<Content: View>: View {
    let title: String
    let body_: String
    let button: String
    var enabled = true
    @ViewBuilder var content: Content
    let next: () -> Void

    init(title: String, body: String, button: String, enabled: Bool = true,
         @ViewBuilder content: () -> Content, next: @escaping () -> Void) {
        self.title = title
        body_ = body
        self.button = button
        self.enabled = enabled
        self.content = content()
        self.next = next
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text(title).font(SFFont.largeTitle()).tracking(-0.85).foregroundStyle(.white).padding(.top, 40)
                    Text(body_).font(.system(size: 17)).foregroundStyle(SF.text75)
                    content
                }
            }
            PrimaryButton(title: button, action: next).disabled(!enabled).opacity(enabled ? 1 : 0.5)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 12)
    }
}

private struct RoleCard: View {
    let title: String
    let subtitle: String
    let icon: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                IconTile(icon: icon, color: .white, size: 44, iconSize: 22, alpha: 0.18)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(SFFont.headlineBold).foregroundStyle(.white)
                    Text(subtitle).font(SFFont.footnote).foregroundStyle(SF.text75)
                }
                Spacer()
                if selected { SFIcon(name: "check", size: 20).foregroundStyle(SF.periwinkle) }
            }
            .padding(16)
            .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: selected ? 0.2 : 0.1)
            .overlay {
                if selected { RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(SF.auroraBlue, lineWidth: 2) }
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected, .isButton] : .isButton)
    }
}

private struct PermissionRow: View {
    let title: String
    let done: Bool
    var note: String? = nil
    let action: () -> Void

    var body: some View {
        ListGroup {
            ListRow(title: title, subtitle: note, icon: done ? "check" : "lock", iconColor: done ? SF.mint : .white,
                    value: done ? L("Engedélyezve") : L("Engedélyezés"), chevron: !done, action: done ? nil : action)
        }
    }
}
