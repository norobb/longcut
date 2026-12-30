// The buttons of the Live Activity. iOS runs a LiveActivityIntent in the app's process; the widget only names it.
import AppIntents

struct GuideIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "guide_end"
    static var isDiscoverable = false
    /// Set by the app at its start.
    @MainActor static var handler: (@MainActor (GuideAction) async -> Void)?

    @Parameter(title: "Action") var action: String

    init() {}

    init(_ action: GuideAction) { self.action = action.rawValue }

    /// Returns only once it is done: iOS may suspend the app right after.
    @MainActor func perform() async throws -> some IntentResult {
        if let asked = GuideAction(rawValue: action) { await GuideIntent.handler?(asked) }
        return .result()
    }
}
