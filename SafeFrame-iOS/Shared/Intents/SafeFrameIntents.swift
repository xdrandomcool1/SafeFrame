import AppIntents
import Foundation
import SafeFrameKit

// App Intents behind widget buttons, Control Center controls, notification actions and the
// Live Activity. They change local state and queue an encrypted message; nothing else.

struct ApproveRequestIntent: AppIntent {
    static let title: LocalizedStringResource = "Kérés jóváhagyása"
    static let isDiscoverable = false

    @Parameter(title: "Kérés") var requestId: Int
    @Parameter(title: "Perc") var minutes: Int

    init() {}
    init(requestId: Int64, minutes: Int) {
        self.requestId = Int(requestId)
        self.minutes = minutes
    }

    func perform() async throws -> some IntentResult {
        await FamilyActions.answer(requestId: Int64(requestId), approve: true, granted: minutes)
        return .result()
    }
}

struct DenyRequestIntent: AppIntent {
    static let title: LocalizedStringResource = "Kérés elutasítása"
    static let isDiscoverable = false

    @Parameter(title: "Kérés") var requestId: Int

    init() {}
    init(requestId: Int64) { self.requestId = Int(requestId) }

    func perform() async throws -> some IntentResult {
        await FamilyActions.answer(requestId: Int64(requestId), approve: false)
        return .result()
    }
}

struct PlusFifteenIntent: AppIntent {
    static let title: LocalizedStringResource = "+15 perc"
    static let description = IntentDescription("Ad 15 perc pluszt mára.")

    func perform() async throws -> some IntentResult {
        await FamilyActions.quick(.plus15)
        return .result()
    }
}

struct PauseIntent: SetValueIntent {
    static let title: LocalizedStringResource = "Szünet most"

    @Parameter(title: "Szünet") var value: Bool

    func perform() async throws -> some IntentResult {
        await FamilyActions.quick(value ? .pauseNow : .pauseEnd)
        return .result()
    }
}

struct BedtimeIntent: SetValueIntent {
    static let title: LocalizedStringResource = "Alvásidő"

    @Parameter(title: "Alvásidő") var value: Bool

    func perform() async throws -> some IntentResult {
        await FamilyActions.quick(value ? .bedtimeNow : .bedtimeEnd)
        return .result()
    }
}

struct OpenRequestSheetIntent: AppIntent {
    static let title: LocalizedStringResource = "Több időt kérek"
    static let openAppWhenRun = true

    func perform() async throws -> some IntentResult {
        AppGroup.defaults.set(true, forKey: "open_request_sheet")
        return .result()
    }
}
