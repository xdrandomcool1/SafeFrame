import SafeFrameKit
import SwiftUI

/// Child app (SafeFrame): welcome → name → permissions → keyboard → parent PIN → pairing.
/// Parent app (SafeFrame Szülő): welcome → notifications → pairing (scan the child's QR).
/// The last step hands over to RootView's pairing gate, which cannot be skipped.
struct OnboardingView: View {
    @EnvironmentObject private var model: AppModel
    @State private var step = Step.welcome
    @State private var name = ""
    @ObservedObject private var location = LocationReporter.shared

    enum Step { case welcome, name, permissions, keyboard, pin, pair }

    var body: some View {
        ZStack {
            AuroraBackground(kind: AppFlavor.isParentApp ? .parent : (step == .welcome ? .parent : .child))
            switch step {
            case .welcome: welcome
            case .name: nameStep
            case .permissions: permissions
            case .keyboard: keyboard
            case .pin: PinSetupView(mode: .onboarding) { step = .pair }
            case .pair: pairStep
            }
        }
        .animation(.smooth, value: step)
    }

    private var welcome: some View {
        OnboardingPage(title: L("Szülői felügyelet, ami nem kémkedik"),
                       body: AppFlavor.isParentApp
                       ? L("Ez a szülői app. A kérések és jelzések ide érkeznek a gyerek telefonjáról, végponttól végpontig titkosítva.")
                       : L("A SafeFrame a gyerek telefonján, a telefonon belül dolgozik. Segít, amikor kell, és soha nem olvas bele semmibe."),
                       button: L("Kezdjük")) {
            VStack(alignment: .leading, spacing: 14) {
                bullet(L("A tartalom soha nem hagyja el a gyerek telefonját."))
                bullet(L("Csak titkosított jelzések és kérések mennek a családi telefonok között."))
                bullet(L("Te témát és időpontot látsz – soha a szöveget."))
            }
        } next: { step = AppFlavor.isParentApp ? .permissions : .name }
    }

    private var nameStep: some View {
        OnboardingPage(title: L("Hogy hívják a gyereket?"), body: L("Így szólítja meg az app, és így látod a szülői telefonon."),
                       button: L("Tovább"), enabled: !name.trimmingCharacters(in: .whitespaces).isEmpty) {
            TextField("", text: $name, prompt: Text(L("A gyerek neve")).foregroundStyle(SF.text60))
                .font(.system(size: 17)).foregroundStyle(.white)
                .padding(.horizontal, 18).frame(height: 56)
                .sfCard(Capsule(), fill: 0.12, shadow: false)
                .textContentType(.givenName)
                .submitLabel(.next)
        } next: { step = .permissions }
    }

    private var permissions: some View {
        OnboardingPage(title: L("Engedélyek"), body: AppFlavor.isParentApp
                       ? L("Az értesítésekből tudod meg azonnal, ha a gyerek több időt kér, vagy jelzés érkezik.")
                       : L("A Képernyőidő-hozzáféréssel tudja a SafeFrame betartatni a korlátokat. A helyzeted és a sebességed a szüleid telefonjára megy, titkosítva. Az értesítésekből tudod meg, ha döntöttek a kérésedről."),
                       button: L("Tovább")) {
            VStack(spacing: 12) {
                if !AppFlavor.isParentApp {
                    PermissionRow(title: L("Képernyőidő"), done: model.screenTime == .approved,
                                  note: model.screenTime == .entitlementPending ? L("ebben a telepítésben nem érhető el – az appzároláshoz fizetős Apple-fiók kell") : nil) {
                        Task { await model.requestScreenTime() }
                    }
                }
                if !AppFlavor.isParentApp {
                    PermissionRow(title: L("Helymeghatározás"), done: location.access == .always,
                                  note: location.access == .whileUsing ? L("csak amíg az app nyitva van – válaszd a „Mindig” lehetőséget")
                                      : location.access == .denied ? L("kikapcsolva – a Beállításokban engedélyezheted") : nil) {
                        location.requestAccess()
                    }
                }
                PermissionRow(title: L("Értesítések"), done: false) {
                    Task { _ = await Notifications.requestPermission(); UIApplication.shared.registerForRemoteNotifications() }
                }
            }
        } next: { step = AppFlavor.isParentApp ? .pair : .keyboard }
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

    private var pairStep: some View {
        OnboardingPage(title: AppFlavor.isParentApp ? L("Kösd össze a gyerek telefonjával") : L("Kösd össze a szülő telefonjával"),
                       body: AppFlavor.isParentApp
                       ? L("Nyisd meg a gyerek telefonján a SafeFrame-et, és olvasd be a QR-kódot. Mindkét telefonon ugyanaz a négy jel jelenik meg.")
                       : L("A szülő telefonján a SafeFrame Szülő appal olvassátok be a QR-kódot. Mindkét telefonon ugyanaz a négy jel jelenik meg."),
                       button: AppFlavor.isParentApp ? L("QR-kód beolvasása") : L("QR-kód mutatása")) {
            EmptyView()
        } next: { finish() }
    }

    private func finish() {
        guard !model.state.onboarded else { return }
        model.completeOnboarding(childName: name)
        if !AppFlavor.isParentApp { LocationReporter.shared.start() }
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
