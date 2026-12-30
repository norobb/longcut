import SwiftUI

@main
struct LongcutApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var model: AppModel

    init() {
        #if DEBUG
        // Before the model reads anything.
        if ProcessInfo.processInfo.environment["LONGCUT_RESET"] != nil { startAsNew() }
        #endif
        // The car may have made it already.
        let model = AppModel.shared
        _model = State(initialValue: model)
        CrashLog.shared.keep { model.crashFound() }
        // Also when iOS starts the app for a button of the Live Activity.
        GuideIntent.handler = { await model.guideAction($0) }
    }

    var body: some Scene {
        WindowGroup {
            RootView(model: model)
                .tint(Sign.ink.color)
                .preferredColorScheme(scheme)
        }
    }

    /// The chosen appearance for the whole app; nil follows the phone.
    private var scheme: ColorScheme? {
        switch model.store.settings.appearance {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
}

#if DEBUG
/// For the UI tests: settings, walks, regions and the closed hint are gone, as after installing.
private func startAsNew() {
    let files = FileManager.default
    let dir = URL.applicationSupportDirectory
    for name in (try? files.contentsOfDirectory(atPath: dir.path)) ?? [] {
        try? files.removeItem(at: dir.appending(path: name))
    }
    UserDefaults.standard.removeObject(forKey: "hint")
}
#endif

final class AppDelegate: NSObject, UIApplicationDelegate {
    /// iOS woke the app because a region download has news. The session exists already: the model made it.
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
                     completionHandler: @escaping () -> Void) {
        if identifier == BackgroundTransport.identifier {
            BackgroundTransport.woken = completionHandler
        } else {
            completionHandler()
        }
    }
}
