import SafeFrameKit
import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var model: AppModel
    @State private var renaming = false
    @State private var name = ""
    @State private var changingPin = false
    @State private var confirmWipe = false
    @State private var pairing = false
    @State private var showProtection = false
    @State private var showTransparency = false
    @State private var showDeleteLock = false
    @AppStorage("delete_lock_confirmed", store: AppGroup.defaults) private var deleteLock = false
    @ObservedObject private var location = LocationReporter.shared

    var body: some View {
        Page(aurora: .parent) {
            LargeTitle(title: L("Beállítások"))

            ListGroup {
                ListRow(title: L("A gyerek neve"), icon: "id", iconColor: SF.periwinkle, value: model.state.childName,
                        chevron: true, action: { name = model.state.childName; renaming = true })
                RowSeparator()
                ListRow(title: L("Ez a telefon"), icon: "lock", iconColor: SF.lilac,
                        value: model.state.role == .parent ? L("Szülő telefonja") : L("Gyerek telefonja"))
            }

            ListGroup {
                ListRow(title: L("Párosítás"), subtitle: model.paired ? L("Összekötve, titkosítva") : L("Még nincs összekötve"),
                        icon: "scan", iconColor: SF.mint, chevron: true, action: { pairing = true })
            }

            if AppFlavor.isParentApp && ParentAccount.isConfigured { AccountSection() }

            DiagnosticsSection()

            if model.state.role == .child {
                ListGroup {
                    ListRow(title: L("Szólás küldés előtt"), subtitle: L("Kockázatos üzenetnél egy rövid kérdés jelenik meg"),
                            icon: "chat", iconColor: SF.periwinkle, trailing: {
                        Toggle("", isOn: Binding(get: { model.state.keyboardNudges }, set: { model.setKeyboardNudges($0) }))
                            .labelsHidden().tint(SF.mint)
                    })
                    RowSeparator()
                    ListRow(title: L("SafeFrame billentyűzet"), subtitle: L("Beállítások → Általános → Billentyűzet"),
                            icon: "doc", iconColor: SF.lilac, chevron: true, action: openSettings)
                    RowSeparator()
                    ListRow(title: L("Helyzet megosztása"), subtitle: locationSubtitle, icon: "pin", iconColor: SF.mint,
                            chevron: true, action: { LocationReporter.shared.requestAccess() })
                    RowSeparator()
                    ListRow(title: L("Törlés elleni védelem"), subtitle: L("Képernyőidővel letiltható az appok törlése"), icon: "lock",
                            iconColor: SF.rose, value: deleteLock ? L("Be") : nil, chevron: true, action: { showDeleteLock = true })
                    RowSeparator()
                    ListRow(title: L("Képernyővédelem"), subtitle: L("Felnőtt tartalmú képek eltakarása"),
                            icon: "eye", iconColor: SF.sunset, value: L("Androidon"), chevron: true, action: { showProtection = true })
                }
                Text(L("A billentyűzet a telefonon belül dolgozik, és nem kér internetet. A gyerek mindig elküldheti az üzenetet."))
                    .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 4)
            }

            ListGroup {
                ListRow(title: L("PIN-kód módosítása"), icon: "lock", iconColor: SF.periwinkle, chevron: true, action: { changingPin = true })
                if model.state.role == .child && model.parentUnlocked {
                    RowSeparator()
                    ListRow(title: L("Kilépés a szülői módból"), icon: "x", iconColor: .white, action: { model.parentUnlocked = false })
                }
            }

            ListGroup {
                ListRow(title: L("Mit lát a SafeFrame?"), icon: "eye", iconColor: SF.mint, chevron: true, action: { showTransparency = true })
                RowSeparator()
                ListRow(title: L("Minden adat törlése"), subtitle: L("Ezen a telefonon és a szerveren is"),
                        icon: "x", iconColor: SF.rose, action: { confirmWipe = true })
            }
            Text(LF("SafeFrame %@", Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""))
                .font(SFFont.caption).foregroundStyle(SF.text50).frame(maxWidth: .infinity)
        }
        .alert(L("A gyerek neve"), isPresented: $renaming) {
            TextField(L("Név"), text: $name)
            Button(L("Mégse"), role: .cancel) {}
            Button(L("Mentés")) { model.setChildName(name) }
        }
        .confirmationDialog(L("Minden adat törlése?"), isPresented: $confirmWipe, titleVisibility: .visible) {
            Button(L("Törlés"), role: .destructive) { Task { await model.wipeAll() } }
        } message: {
            Text(L("Törli a beállításokat, a jelzéseket, a PIN-kódot és a párosítást ezen a telefonon és a szerveren."))
        }
        .sheet(isPresented: $changingPin) { PinSetupView(mode: .change) }
        .sheet(isPresented: $pairing) {
            if model.state.role == .child { ChildPairingView() } else { ParentPairingView() }
        }
        .sheet(isPresented: $showDeleteLock) { DeleteLockGuide() }
        .sheet(isPresented: $showProtection) { ScreenProtectionInfoView() }
        .sheet(isPresented: $showTransparency) { NavigationStack { TransparencyView() } }
    }

    private var locationSubtitle: String {
        switch location.access {
        case .always: L("Bekapcsolva – a szüleid látják, hol vagy")
        case .whileUsing: L("Csak amíg az app nyitva van")
        case .denied: L("Kikapcsolva")
        case .notDetermined: L("Még nincs engedélyezve")
        }
    }

    private func openSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }
}

/// iOS has no screen capture API for a parental app: say so plainly.
struct ScreenProtectionInfoView: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SheetContainer {
            Text(L("Képernyővédelem iPhone-on")).font(SFFont.title2).foregroundStyle(.white)
            Text(L("Androidon a SafeFrame a telefonon belül felismeri és eltakarja a felnőtt tartalmú képeket. iPhone-on az Apple nem enged egy appnak ilyen hozzáférést a képernyőhöz, ezért ez a funkció itt nem érhető el."))
                .font(.system(size: 17)).foregroundStyle(SF.text75)
            Text(L("Amit iPhone-on ajánlunk: Beállítások → Képernyőidő → Tartalom és adatvédelem → Kommunikációs biztonság, ami az Apple saját, telefonon belüli érzékeny-kép szűrője."))
                .font(SFFont.footnote).foregroundStyle(SF.text62)
            CapsuleButton(title: L("Rendben"), height: 50) { dismiss() }
        }
    }
}

/// "Mit lát a SafeFrame?" — always open to the child.
struct TransparencyView: View {
    @ObservedObject private var location = LocationReporter.shared

    var body: some View {
        Page(aurora: .child) {
            LargeTitle(title: L("Mit lát a SafeFrame?"))
            Text(L("Röviden és őszintén: mit figyel, mit nem, és mit kapnak meg a szüleid."))
                .font(SFFont.body).foregroundStyle(SF.text75)
            if AppFlavor.role == .child, location.access == .always || location.access == .whileUsing {
                ListGroup {
                    ListRow(title: L("A helyzeted meg van osztva a szüleiddel"), subtitle: L("Csak a legutolsó helyzet és a sebesség, titkosítva"),
                            icon: "pin", iconColor: SF.mint)
                }
            }
            section(L("Amit figyel"), icon: "check", color: SF.mint, items: [
                L("Mennyi ideig van nyitva egy app"),
                L("Írás közben: bántás, titkolózás, személyes adatok, önbántás – csak a telefonon belül")
            ])
            section(L("Amit a szüleid megkapnak"), icon: "eye", color: SF.periwinkle, items: [
                L("Témát, időpontot és súlyosságot – soha a szöveget"),
                L("A kéréseidet: hány percet és miért"),
                L("A mai használt időt"),
                L("Hol vagy és milyen gyorsan haladsz – ha engedélyezted a helymeghatározást")
            ])
            section(L("Amit soha nem lát és nem küld el"), icon: "x", color: .white, items: [
                L("Üzenetek és begépelt szöveg"),
                L("Képernyőképek, fotók, videók"),
                L("Jelszavak"),
                L("Merre jártál korábban: csak a legutolsó helyzet látszik, előzmény nincs")
            ])
            Text(L("Ami a telefonok között megy, végponttól végpontig titkosítva megy: a szerver sem tudja elolvasni."))
                .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 4)
        }
    }

    private func section(_ title: String, icon: String, color: Color, items: [String]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.system(size: 15, weight: .semibold)).foregroundStyle(SF.text70).padding(.horizontal, 4)
            ListGroup {
                ForEach(Array(items.enumerated()), id: \.offset) { i, item in
                    if i > 0 { RowSeparator() }
                    ListRow(title: item, icon: icon, iconColor: color)
                }
            }
        }
    }
}
