import SafeFrameKit
import SwiftUI
import UserNotifications

/// First-run setup. One app for both phones:
/// - "Kié ez a telefon?" first. The child's phone goes straight to the pairing QR code; everything
///   else (name, PIN, limits) is set on the parent's phone and arrives after pairing. A short
///   permission checklist follows the pairing (ChildSetupView).
/// - Parent: name → promise → permissions → PIN (+ recovery code) → ready → scan the child's QR.
/// A progress bar and a back button sit on top; the pairing gate in RootView cannot be skipped.
struct OnboardingView: View {
    @EnvironmentObject private var model: AppModel
    @State private var step = AppFlavor.canChooseRole ? Step.role : Step.welcome
    @State private var forward = true
    @State private var name = ""
    @State private var restoring = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    enum Step: Hashable { case role, welcome, name, promise, permissions, pin, ready }

    private var steps: [Step] {
        AppFlavor.canChooseRole ? [.role, .name, .promise, .permissions, .pin, .ready]
            : [.welcome, .name, .promise, .permissions, .pin, .ready]
    }
    private var index: Int { steps.firstIndex(of: step) ?? 0 }
    /// The PIN is saved once set: after it there is only forward.
    private var canGoBack: Bool { step != steps.first && step != .ready && step != .pin }

    var body: some View {
        ZStack {
            AuroraBackground(kind: .parent)
            VStack(spacing: 0) {
                if step != steps.first {
                    OnboardingProgress(index: index, count: steps.count - 1, onBack: canGoBack ? back : nil)
                }
                ZStack {
                    switch step {
                    case .role:
                        RoleChoiceStep(child: startChild, parent: {
                            AppFlavor.choose(.parent)
                            next()
                        }, restore: ParentAccount.isConfigured ? { AppFlavor.choose(.parent); restoring = true } : nil)
                    case .welcome:
                        WelcomeStep(next: next, restore: ParentAccount.isConfigured ? { restoring = true } : nil)
                    case .name: NameStep(name: $name, next: next)
                    case .promise: PromiseStep(next: next)
                    case .permissions: PermissionsStep(next: next)
                    case .pin: PinSetupView(mode: .onboarding) { next() }
                    case .ready: ReadyStep(name: name.trimmingCharacters(in: .whitespaces), finish: finish)
                    }
                }
                .id(step)
                .transition(reduceMotion ? .opacity : .asymmetric(
                    insertion: .move(edge: forward ? .trailing : .leading).combined(with: .opacity),
                    removal: .move(edge: forward ? .leading : .trailing).combined(with: .opacity)))
            }
        }
        .animation(reduceMotion ? .easeInOut(duration: 0.15) : .smooth(duration: 0.35), value: step)
        .sensoryFeedback(.selection, trigger: step)
        .fullScreenCover(isPresented: $restoring) {
            // New parent phone with a Google backup: the family is back without pairing again.
            RestoreView(restored: { secrets in
                model.pairingCompleted(secrets)
                restoring = false
                finish()
            }, cancel: { restoring = false })
        }
    }

    private func next() {
        forward = true
        if let i = steps.firstIndex(of: step), i + 1 < steps.count { step = steps[i + 1] }
    }

    private func back() {
        forward = false
        if let i = steps.firstIndex(of: step), i > 0 { step = steps[i - 1] }
    }

    /// The child's phone: nothing to fill in here. The pairing QR comes next (RootView's gate).
    private func startChild() {
        AppFlavor.choose(.child)
        AppIcon.apply(parent: false)
        model.completeOnboarding(role: .child, childName: "")
    }

    private func finish() {
        guard !model.state.onboarded else { return }
        AppFlavor.choose(.parent)
        AppIcon.apply(parent: true)
        model.completeOnboarding(role: .parent, childName: name)
    }
}

/// The home-screen icon follows the role: mint with a smile (child) or violet with a heart (parent).
enum AppIcon {
    static func apply(parent: Bool) {
        let wanted: String? = parent ? "AppIconParent" : nil
        guard UIApplication.shared.supportsAlternateIcons, UIApplication.shared.alternateIconName != wanted else { return }
        UIApplication.shared.setAlternateIconName(wanted) { _ in }
    }
}

/// First screen: whose phone is this? The two cards show the icon the app will get.
private struct RoleChoiceStep: View {
    let child: () -> Void
    let parent: () -> Void
    let restore: (() -> Void)?
    @State private var choice: DeviceRole?

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 0) {
                    HeroEmblem().padding(.top, 20)
                    Text(L("Kié ez a telefon?"))
                        .font(SFFont.largeTitle(34)).tracking(-0.85).foregroundStyle(.white)
                        .multilineTextAlignment(.center).padding(.top, 18)
                        .accessibilityAddTraits(.isHeader)
                    Text(L("Mindkét telefonra a SafeFrame kerül. Itt döntöd el, melyik melyik."))
                        .font(.system(size: 17)).foregroundStyle(SF.text75).multilineTextAlignment(.center).padding(.top, 10)
                    VStack(spacing: 14) {
                        card(.child, title: L("A gyerek telefonja"),
                             body: L("Egyből megkapod a párosító QR-kódot. Minden mást a szülő telefonján állítasz be."))
                        card(.parent, title: L("A szülő telefonja"),
                             body: L("Itt adod meg a gyerek nevét, a PIN-kódot és a korlátokat, és innen olvasod be a QR-kódot."))
                    }
                    .padding(.top, 24)
                }
                .padding(.horizontal, 20).padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
            VStack(spacing: 10) {
                PrimaryButton(title: L("Tovább")) {
                    if choice == .child { child() } else if choice == .parent { parent() }
                }
                .disabled(choice == nil).opacity(choice == nil ? 0.45 : 1)
                if let restore, choice == .parent {
                    CapsuleButton(title: L("Visszaállítás Google-fiókból"), height: 50, action: restore)
                } else {
                    Text(L("Nincs fiók, nincs reklám, nincs követés.")).font(SFFont.footnote).foregroundStyle(SF.text60)
                }
            }
            .padding(.horizontal, 20).padding(.bottom, 12)
        }
        .sensoryFeedback(.selection, trigger: choice)
    }

    private func card(_ role: DeviceRole, title: String, body: String) -> some View {
        let selected = choice == role
        return Button { choice = role } label: {
            HStack(spacing: 16) {
                AppIconBadge(parent: role == .parent, size: 60)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.system(size: 19, weight: .semibold)).foregroundStyle(.white)
                    Text(body).font(.system(size: 14)).foregroundStyle(SF.text75).fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                ZStack {
                    Circle().strokeBorder(Color.white.opacity(selected ? 0 : 0.35), lineWidth: 2)
                    if selected { Circle().fill(SF.primary); SFIcon(name: "check", size: 14).foregroundStyle(.white) }
                }
                .frame(width: 26, height: 26)
            }
            .padding(16)
            .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: selected ? 0.18 : 0.08)
            .overlay { RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(selected ? SF.primary : LinearGradient(colors: [.clear], startPoint: .top, endPoint: .bottom), lineWidth: 2) }
            .scaleEffect(selected ? 1 : 0.98)
            .animation(.spring(response: 0.35, dampingFraction: 0.7), value: selected)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected, .isButton] : .isButton)
    }
}

/// The child's phone right after pairing: the few permissions only this phone can give.
struct ChildSetupView: View {
    @AppStorage("child_setup_done") private var done = false

    var body: some View {
        ZStack {
            AuroraBackground(kind: .child)
            PermissionsStep(next: {
                done = true
                LocationReporter.shared.start()
                LocationReporter.shared.sendNow()
            })
            .padding(.top, 8)
        }
    }
}

// MARK: - frame

private struct OnboardingProgress: View {
    let index: Int
    let count: Int
    let onBack: (() -> Void)?

    var body: some View {
        HStack(spacing: 8) {
            Button { onBack?() } label: {
                SFIcon(name: "chev", size: 22).foregroundStyle(.white)
                    .scaleEffect(x: -1, y: 1)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .opacity(onBack == nil ? 0 : 1)
            .disabled(onBack == nil)
            .accessibilityLabel(L("Vissza"))
            HStack(spacing: 6) {
                ForEach(0..<count, id: \.self) { i in
                    Capsule().fill(Color.white.opacity(0.14))
                        .overlay(alignment: .leading) {
                            GeometryReader { g in
                                Capsule().fill(SF.time).frame(width: i < index ? g.size.width : 0)
                            }
                        }
                        .frame(height: 6)
                }
            }
            .animation(.smooth(duration: 0.4), value: index)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(LF("%d. lépés a %d-ből", index, count))
        }
        .padding(.leading, 8).padding(.trailing, 20).padding(.top, 6)
    }
}

private struct StepPage<Top: View, Content: View>: View {
    let title: String
    var text: String? = nil
    let button: String
    var enabled = true
    var footnote: String? = nil
    @ViewBuilder var top: Top
    @ViewBuilder var content: Content
    let next: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    top
                    Text(title).font(SFFont.largeTitle(32)).tracking(-0.8).foregroundStyle(.white)
                        .padding(.top, 20).accessibilityAddTraits(.isHeader)
                    if let text {
                        Text(text).font(.system(size: 17)).foregroundStyle(SF.text75).padding(.top, 10)
                    }
                    content.padding(.top, 24)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
            VStack(spacing: 10) {
                PrimaryButton(title: button, action: next).disabled(!enabled).opacity(enabled ? 1 : 0.45)
                if let footnote {
                    Text(footnote).font(SFFont.footnote).foregroundStyle(SF.text60).multilineTextAlignment(.center)
                }
            }
            .padding(.horizontal, 20).padding(.bottom, 12)
        }
    }
}

extension StepPage where Top == EmptyView {
    init(title: String, text: String? = nil, button: String, enabled: Bool = true, footnote: String? = nil,
         @ViewBuilder content: () -> Content, next: @escaping () -> Void) {
        self.init(title: title, text: text, button: button, enabled: enabled, footnote: footnote,
                  top: { EmptyView() }, content: content, next: next)
    }
}

// MARK: - steps

private struct WelcomeStep: View {
    let next: () -> Void
    var restore: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 0) {
                    HeroEmblem().padding(.top, 28)
                    Text(L("Szülői felügyelet, ami nem kémkedik"))
                        .font(SFFont.largeTitle(34)).tracking(-0.85).foregroundStyle(.white)
                        .multilineTextAlignment(.center).padding(.top, 24)
                        .accessibilityAddTraits(.isHeader)
                    Text(AppFlavor.isParentApp
                         ? L("Ez a szülői app. A kérések és jelzések ide érkeznek a gyerek telefonjáról, végponttól végpontig titkosítva.")
                         : L("A SafeFrame a gyerek telefonján, a telefonon belül dolgozik. Segít, amikor kell, és soha nem olvas bele semmibe."))
                        .font(.system(size: 17)).foregroundStyle(SF.text75).multilineTextAlignment(.center).padding(.top, 12)
                    VStack(spacing: 0) {
                        point("clock", SF.mint, L("Időkeret és „több időt kérek”"), L("A gyerek kér, te egy érintéssel válaszolsz."))
                        Divider().overlay(SF.separator).padding(.leading, 64)
                        point("chat", SF.sunset, L("Jelzések, tartalom nélkül"), L("Te témát és időpontot látsz – soha a szöveget."))
                        Divider().overlay(SF.separator).padding(.leading, 64)
                        point("lock", SF.lilac, L("Titkosítva a családon belül"), L("A tartalom soha nem hagyja el a gyerek telefonját."))
                    }
                    .padding(.horizontal, 16).padding(.vertical, 4)
                    .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: 0.1)
                    .padding(.top, 28)
                }
                .padding(.horizontal, 20).padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
            VStack(spacing: 10) {
                PrimaryButton(title: L("Kezdjük"), action: next)
                if let restore {
                    CapsuleButton(title: L("Visszaállítás Google-fiókból"), height: 50, action: restore)
                } else {
                    Text(L("Nincs fiók, nincs reklám, nincs követés.")).font(SFFont.footnote).foregroundStyle(SF.text60)
                }
            }
            .padding(.horizontal, 20).padding(.bottom, 12)
        }
    }

    private func point(_ icon: String, _ color: Color, _ title: String, _ sub: String) -> some View {
        HStack(spacing: 14) {
            IconTile(icon: icon, color: color)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(SFFont.rowTitle).foregroundStyle(.white)
                Text(sub).font(SFFont.footnote).foregroundStyle(SF.text62).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
    }
}

private struct NameStep: View {
    @Binding var name: String
    let next: () -> Void
    @FocusState private var focused: Bool

    private var trimmed: String { name.trimmingCharacters(in: .whitespaces) }

    var body: some View {
        StepPage(title: L("Hogy hívják a gyereket?"), text: L("Így szólítja meg az app, és így látod a szülői telefonon. Elég a becenév is."),
                 button: L("Tovább"), enabled: !trimmed.isEmpty) {
            VStack(spacing: 24) {
                Text(trimmed.isEmpty ? "?" : String(trimmed.prefix(1)).uppercased())
                    .font(.system(size: 44, weight: .semibold)).foregroundStyle(.white)
                    .frame(width: 104, height: 104)
                    .background(SF.avatar, in: Circle())
                    .contentTransition(.numericText())
                    .animation(.snappy, value: trimmed.prefix(1))
                    .accessibilityHidden(true)
                TextField("", text: $name, prompt: Text(L("Keresztnév vagy becenév")).foregroundStyle(SF.text60))
                    .font(.system(size: 22, weight: .semibold)).foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18).frame(height: 60)
                    .sfCard(Capsule(), fill: 0.12, shadow: false)
                    .overlay { Capsule().strokeBorder(focused ? SF.auroraBlue : .clear, lineWidth: 2) }
                    .textContentType(.givenName)
                    .textInputAutocapitalization(.words)
                    .submitLabel(.next)
                    .focused($focused)
                    .onSubmit { if !trimmed.isEmpty { next() } }
                    .onChange(of: name) { _, new in if new.count > 30 { name = String(new.prefix(30)) } }
            }
            .frame(maxWidth: .infinity)
        } next: { next() }
        .onAppear { focused = true }
    }
}

private struct PromiseStep: View {
    let next: () -> Void

    var body: some View {
        StepPage(title: L("Mit figyel, és mit nem"), text: L("Ezt a gyerek is bármikor megnézheti a „Mit lát?” fülön."), button: L("Értem")) {
            VStack(alignment: .leading, spacing: 10) {
                Text(L("Amit a SafeFrame figyel")).font(SFFont.footnoteMedium).foregroundStyle(SF.text60).padding(.leading, 6)
                ListGroup {
                    row("check", SF.mint, L("Mennyi ideig van nyitva egy app"))
                    row("check", SF.mint, L("Írás közben: bántás, titkolózás, személyes adatok, önbántás"))
                    row("check", SF.mint, L("Hol vagy és milyen gyorsan haladsz, ha engedélyezted"))
                }
                Text(L("Amit soha nem lát és nem küld el")).font(SFFont.footnoteMedium).foregroundStyle(SF.text60).padding(.leading, 6).padding(.top, 14)
                ListGroup {
                    row("x", SF.rose, L("Üzenetek és begépelt szöveg"))
                    row("x", SF.rose, L("Képernyőképek, fotók, videók"))
                    row("x", SF.rose, L("Jelszavak és jelszómezők"))
                    row("x", SF.rose, L("Merre jártál korábban: csak a legutolsó helyzet megy át, előzmény nincs"))
                }
                Text(L("A tartalom a telefonon marad. Ami a családi telefonok között megy, végponttól végpontig titkosított: a szerver sem tudja elolvasni."))
                    .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 6)
            }
        } next: { next() }
    }

    private func row(_ icon: String, _ color: Color, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            SFIcon(name: icon, size: 20).foregroundStyle(color).padding(.top, 1)
            Text(text).font(.system(size: 16)).foregroundStyle(SF.text90).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 10)
    }
}

/// One checklist for every permission, like Android. Rows turn mint when granted.
struct PermissionsStep: View {
    @EnvironmentObject private var model: AppModel
    @ObservedObject private var location = LocationReporter.shared
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("delete_lock_confirmed", store: AppGroup.defaults) private var deleteLock = false
    @State private var notifications = false
    @State private var keyboard = false
    @State private var showKeyboard = false
    @State private var showDeleteLock = false
    let next: () -> Void

    private struct Item: Identifiable {
        let id: String
        let icon: String
        let color: Color
        let title: String
        let why: String
        var note: String? = nil
        let done: Bool
        let action: () -> Void
    }

    private var items: [Item] {
        var list: [Item] = []
        if !AppFlavor.isParentApp {
            list.append(Item(id: "st", icon: "hourglass", color: SF.mint, title: L("Képernyőidő"),
                             why: L("Ezzel tudja a SafeFrame betartatni a korlátokat."),
                             note: model.screenTime == .entitlementPending ? L("ebben a telepítésben nem érhető el – az appzároláshoz fizetős Apple-fiók kell") : nil,
                             done: model.screenTime == .approved) { Task { await model.requestScreenTime() } })
            list.append(Item(id: "loc", icon: "pin", color: SF.auroraBlue, title: L("Helymeghatározás"),
                             why: L("Hol vagy és milyen gyorsan haladsz – titkosítva, előzmények nélkül."),
                             note: location.access == .whileUsing ? L("csak amíg az app nyitva van – válaszd a „Mindig” lehetőséget")
                                 : location.access == .denied ? L("kikapcsolva – a Beállításokban engedélyezheted") : nil,
                             done: location.access == .always) { location.requestAccess() })
        }
        list.append(Item(id: "notif", icon: "phone", color: SF.sunset, title: L("Értesítések"),
                         why: AppFlavor.isParentApp ? L("Így szólunk azonnal, ha a gyerek több időt kér, vagy jelzés érkezik.")
                             : L("Így tudod meg, ha döntöttek a kérésedről."),
                         done: notifications) {
            Task {
                _ = await Notifications.requestPermission()
                UIApplication.shared.registerForRemoteNotifications()
                await refresh()
            }
        })
        if !AppFlavor.isParentApp {
            list.append(Item(id: "kb", icon: "chat", color: SF.lilac, title: L("SafeFrame billentyűzet"),
                             why: L("Küldés előtt finoman szól, ha valami bántó vagy túl személyes."),
                             done: keyboard) { showKeyboard = true })
            list.append(Item(id: "del", icon: "lock", color: SF.rose, title: L("Törlés elleni védelem"),
                             why: L("A Képernyőidővel letiltható az appok törlése."),
                             done: deleteLock) { showDeleteLock = true })
        }
        return list
    }

    var body: some View {
        let list = items
        let done = list.filter(\.done).count
        StepPage(title: L("Engedélyek"),
                 text: AppFlavor.isParentApp ? L("Csak az értesítés kell, hogy azonnal szóljunk, ha a gyerek kér valamit.")
                     : L("Koppints a sorokra egyenként. Mindegyiknél leírjuk, mire kell."),
                 button: L("Tovább"),
                 footnote: done < list.count ? L("Ami kimarad, a Beállításokban bármikor megadható.") : nil) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 12) {
                    Text(LF("%d / %d kész", done, list.count)).font(SFFont.headline).foregroundStyle(SF.mint)
                    Capsule().fill(Color.white.opacity(0.14)).frame(height: 6)
                        .overlay(alignment: .leading) {
                            GeometryReader { g in
                                Capsule().fill(SF.time).frame(width: g.size.width * (list.isEmpty ? 1 : Double(done) / Double(list.count)))
                            }
                        }
                        .animation(.smooth, value: done)
                }
                VStack(spacing: 0) {
                    ForEach(Array(list.enumerated()), id: \.element.id) { i, item in
                        if i > 0 { Divider().overlay(SF.separator).padding(.leading, 52) }
                        row(item)
                    }
                }
                .padding(.horizontal, 16).padding(.vertical, 4)
                .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: 0.1)
                Text(L("Bármikor visszavonhatod a telefon Beállításaiban.")).font(SFFont.footnote).foregroundStyle(SF.text60)
            }
            .sensoryFeedback(.success, trigger: done) { old, new in new > old }
        } next: { next() }
        .task { await refresh() }
        .onChange(of: scenePhase) { _, phase in if phase == .active { Task { await refresh() } } }
        .sheet(isPresented: $showKeyboard, onDismiss: { Task { await refresh() } }) { KeyboardGuide() }
        .sheet(isPresented: $showDeleteLock) { DeleteLockGuide() }
    }

    private func row(_ item: Item) -> some View {
        Button(action: item.action) {
            HStack(spacing: 12) {
                IconTile(icon: item.icon, color: item.color)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.title).font(SFFont.rowTitle).foregroundStyle(.white)
                    Text(item.why).font(SFFont.footnote).foregroundStyle(SF.text62).fixedSize(horizontal: false, vertical: true)
                    if let note = item.note {
                        Text(note).font(SFFont.footnote).foregroundStyle(SF.sunset).fixedSize(horizontal: false, vertical: true)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if item.done {
                    HStack(spacing: 4) {
                        SFIcon(name: "check", size: 13)
                        Text(L("Kész")).font(.system(size: 13, weight: .semibold))
                    }
                    .foregroundStyle(SF.mint)
                    .padding(.horizontal, 10).padding(.vertical, 6)
                    .background(SF.mint.opacity(0.18), in: Capsule())
                } else {
                    Text(L("Bekapcsolás")).font(.system(size: 13, weight: .semibold)).foregroundStyle(.white)
                        .padding(.horizontal, 12).padding(.vertical, 7)
                        .background(SF.primary, in: Capsule())
                }
            }
            .padding(.vertical, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(item.done && item.id != "del")
        .accessibilityElement(children: .combine)
    }

    private func refresh() async {
        let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        notifications = status == .authorized || status == .provisional || status == .ephemeral
        // The keyboard extension is listed in the user's keyboards once added in Settings.
        let keyboards = UserDefaults.standard.array(forKey: "AppleKeyboards") as? [String] ?? []
        keyboard = keyboards.contains { $0.hasPrefix("com.childsafety.engine.Keyboard") }
    }
}

/// The keyboard step from before, now as a sheet of the checklist.
private struct KeyboardGuide: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ZStack {
            AuroraBackground(kind: .keyboard)
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text(L("SafeFrame billentyűzet")).font(SFFont.largeTitle(30)).foregroundStyle(.white).padding(.top, 32)
                    Text(L("Írás közben, a telefonon belül felismeri a bántó, veszélyes vagy túl személyes üzeneteket, és küldés előtt finoman szól."))
                        .font(.system(size: 17)).foregroundStyle(SF.text75)
                    VStack(alignment: .leading, spacing: 14) {
                        bullet(L("A „Teljes hozzáférés” csak azért kell, hogy a billentyűzet a SafeFrame saját tárolójába írhasson egy jelzést (téma + időpont)."))
                        bullet(L("A billentyűzet soha nem használ internetet, és nem ment el semmit, amit a gyerek ír."))
                        bullet(L("Beállítások → Általános → Billentyűzet → Billentyűzetek → SafeFrame."))
                    }
                    CapsuleButton(title: L("Beállítások megnyitása")) {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                    PrimaryButton(title: L("Kész")) { dismiss() }
                }
                .padding(.horizontal, 20).padding(.bottom, 24)
            }
        }
    }

    private func bullet(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            SFIcon(name: "check", size: 18).foregroundStyle(SF.mint).padding(.top, 2)
            Text(text).font(.system(size: 17)).foregroundStyle(SF.text90).fixedSize(horizontal: false, vertical: true)
        }
    }
}

private struct ReadyStep: View {
    let name: String
    let finish: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown = false
    @State private var celebrate = false

    var body: some View {
        StepPage(title: !AppFlavor.isParentApp && !name.isEmpty ? LF("Majdnem kész, %@!", name) : L("Majdnem kész!"),
                 text: AppFlavor.isParentApp
                     ? L("Utolsó lépés a párosítás: olvasd be a QR-kódot, ami a gyerek telefonján a beállítás végén megjelenik.")
                     : L("Utolsó lépés a párosítás: itt megjelenik egy QR-kód, amit a szülő telefonja a SafeFrame Szülő appal beolvas."),
                 button: AppFlavor.isParentApp ? L("QR-kód beolvasása") : L("Párosítás indítása")) {
            ZStack(alignment: .bottomTrailing) {
                AppIconBadge(parent: AppFlavor.isParentApp, size: 112)
                SFIcon(name: "check", size: 22).foregroundStyle(SF.midnight)
                    .frame(width: 40, height: 40)
                    .background(SF.mint, in: Circle())
                    .overlay { Circle().strokeBorder(SF.midnight, lineWidth: 3) }
                    .offset(x: 10, y: 10)
            }
            .scaleEffect(shown || reduceMotion ? 1 : 0.4)
            .frame(maxWidth: .infinity)
            .padding(.bottom, 8)
        } content: {
            ListGroup {
                ListRow(title: L("Ez a telefon"), value: AppFlavor.isParentApp ? L("SafeFrame Szülő") : L("SafeFrame"))
                if !AppFlavor.isParentApp {
                    RowSeparator()
                    ListRow(title: L("Szülői PIN-kód"), value: L("Beállítva"))
                }
                RowSeparator()
                ListRow(title: L("Párosítás"), value: L("Következik"))
            }
        } next: { finish() }
        .onAppear {
            withAnimation(.spring(response: 0.5, dampingFraction: 0.5)) { shown = true }
            celebrate = true
        }
        .sensoryFeedback(.success, trigger: celebrate) { _, new in new }
    }
}
