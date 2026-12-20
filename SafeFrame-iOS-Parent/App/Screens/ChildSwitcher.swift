import SafeFrameParentKit
import SwiftUI

/// 1.5.0, several children: which child the tabs show. A system menu with a picker in the
/// navigation bar (GEMINI.md §25: system controls only), behind the child's avatar. Nothing at all
/// with one child, so a single-child iPhone looks exactly as before.
struct ChildPicker: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Picker("Gyerek", selection: Binding(get: { model.selectedFamilyId ?? "" }, set: { model.select($0) })) {
            ForEach(model.children) { c in
                Text(c.name).tag(c.familyId)
            }
        }
        .pickerStyle(.inline)
    }
}

struct ChildSwitcherMenu: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Menu {
            if model.children.count > 1 {
                Section("Gyerekek") { ChildPicker() }
            }
            if model.canAddChild {
                Button("Gyerek hozzáadása", systemImage: "plus") { model.addingChild = true }
            }
        } label: {
            Avatar(name: model.childName, size: 32)
        }
        .accessibilityLabel("Gyerek váltása vagy hozzáadása, most: \(model.childName)")
    }
}

extension View {
    /// The child switcher in the navigation bar of a tab's first page (not on "Ma", whose child menu
    /// carries the picker and add-child action itself).
    func childSwitcher(_ model: AppModel) -> some View {
        toolbar {
            if !model.children.isEmpty {
                ToolbarItem(placement: .topBarTrailing) { ChildSwitcherMenu() }
                    .sharedBackgroundVisibility(.hidden)
            }
        }
    }
}

/// 1.5.0: a family paired before 1.5.0 / Android 2.18.0 that holds two children. They share the
/// limits, the settings and the family key (each could read the other's position). The fix is on
/// the second child's phone: unpair it there and pair it again from here as a new child.
struct SharedFamilyCard: View {
    let children: Int

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label {
                Text("\(children) gyerek egy közös családban").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
            } icon: {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(SfPalette.attention)
            }
            Text("Ezeket a gyerekeket az 1.5.0 előtt párosítottad, ezért közös korlátokat kapnak, és a telefonjaik elvileg egymás adatait is olvashatnák. Bontsd a párosítást a második gyerek telefonján (Beállítások, PIN-kóddal), majd add hozzá újra itt: Beállítások, Gyerek hozzáadása.")
                .font(.footnote).foregroundStyle(SfPalette.ink2)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .sfCard(padding: 16)
        .accessibilityElement(children: .combine)
    }
}
