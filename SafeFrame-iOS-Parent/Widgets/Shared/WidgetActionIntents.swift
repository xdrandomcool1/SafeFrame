import AppIntents
import Foundation
import SafeFrameParentKit
import WidgetKit

// The buttons of the widgets, the Live Activities and the Control Center control. Compiled into both
// the app and the extension, so the system knows them in both, but the work is the app's: a
// `LiveActivityIntent` runs `perform()` in the app's process (launched in the background if it is
// not running), where `WidgetActionRouter.handler` hands the action to `AppModel` – the same
// `answer` / `quick` the "Ma" screen uses, with the family keys only the app holds. The extension
// never encrypts or sends anything; if the system ever runs `perform()` there, the action is queued in
// the App Group and the app runs it when it is next active (see WidgetSharedStore.enqueue).

/// Set by the app at launch; nil in the extension.
@MainActor
enum WidgetActionRouter {
    static var handler: (@MainActor (WidgetAction) async -> Void)?

    static func run(_ action: WidgetAction) async {
        if let handler {
            await handler(action)
        } else {
            WidgetSharedStore.enqueue(action, now: Date().millis)
            WidgetCenter.shared.reloadAllTimelines()
        }
    }
}

/// Jóváhagyom / Elutasítom on a request. Needs an unlocked iPhone, like the notification buttons.
struct AnswerRequestIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Kérés megválaszolása"
    static let description = IntentDescription("Jóváhagyja vagy elutasítja a gyerek kérését.")
    static let isDiscoverable = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication

    @Parameter(title: "Gyerek") var childId: String
    /// Int64 does not fit an App Intent parameter: the request id travels as text.
    @Parameter(title: "Kérés") var requestId: String
    @Parameter(title: "Jóváhagyom") var approve: Bool

    init() {}

    init(childId: String, requestId: Int64, approve: Bool) {
        self.childId = childId
        self.requestId = String(requestId)
        self.approve = approve
    }

    func perform() async throws -> some IntentResult {
        guard let id = Int64(requestId) else { return .result() }
        // `note`: kept open for the optional answer note (not sent yet).
        await WidgetActionRouter.run(.answer(childId: childId, requestId: id, approve: approve, minutes: nil, note: nil))
        return .result()
    }
}

/// "+15 perc" for one child (nil = the first one).
struct AddFifteenMinutesIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "+15 perc"
    static let description = IntentDescription("Negyedórát ad a gyerek mai idejéhez.")
    static let isDiscoverable = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication

    @Parameter(title: "Gyerek") var childId: String?

    init() {}

    init(childId: String?) { self.childId = childId }

    func perform() async throws -> some IntentResult {
        await WidgetActionRouter.run(.plus15(childId: childId))
        return .result()
    }
}
