import AppIntents
import SafeFrameParentKit
import WidgetKit

/// A child on this iPhone, as the widget's "Gyerek" picker lists them (from the App Group snapshot,
/// in the household order). No choice = the first child (and, on the larger widgets, everyone).
struct ChildEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Gyerek"
    static let defaultQuery = ChildEntityQuery()

    var id: String
    var name: String

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct ChildEntityQuery: EntityQuery {
    private var all: [ChildEntity] {
        (WidgetSharedStore.read()?.children ?? []).map { ChildEntity(id: $0.id, name: $0.name) }
    }

    func entities(for identifiers: [ChildEntity.ID]) async throws -> [ChildEntity] {
        all.filter { identifiers.contains($0.id) }
    }

    func suggestedEntities() async throws -> [ChildEntity] { all }
}

/// Home and Lock Screen widgets: which child.
struct SelectChildIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Gyerek kiválasztása"
    static let description = IntentDescription("Melyik gyerek adatait mutassa a widget. Üresen: az első gyereket (a nagyobb widgeteken mindenkit).")

    @Parameter(title: "Gyerek") var child: ChildEntity?

    init() {}
    init(child: ChildEntity?) { self.child = child }
}

/// Control Center "+15 perc": which child.
struct SelectChildControlIntent: ControlConfigurationIntent {
    static let title: LocalizedStringResource = "Gyerek kiválasztása"
    static let description = IntentDescription("Kinek adjon +15 percet a gomb. Üresen: az első gyereknek.")

    @Parameter(title: "Gyerek") var child: ChildEntity?

    init() {}
}
