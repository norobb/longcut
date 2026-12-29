// What connects to the car, the twin of car/LongcutCarSession.kt. iOS only offers Longcut to CarPlay when it is
// signed with the carplay-maps entitlement (CarPlay.entitlements); without it none of this ever runs.
import CarPlay
import UIKit

@MainActor final class CarPlaySceneDelegate: UIResponder, @preconcurrency CPTemplateApplicationSceneDelegate {
    private var car: CarController?

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController, to window: CPWindow) {
        car = CarController(AppModel.shared, interfaceController, window, dark: templateApplicationScene.contentStyle == .dark)
    }

    /// Guidance goes on on the phone, only the car is let go. Near the destination one has arrived.
    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didDisconnect interfaceController: CPInterfaceController, from window: CPWindow) {
        AppModel.shared.guide.carGone()
        car?.close()
        car = nil
    }

    func contentStyleDidChange(_ contentStyle: UIUserInterfaceStyle) {
        car?.style(dark: contentStyle == .dark)
    }
}

/// The dashboard beside other apps, in place of the Android cluster: map and route only.
@MainActor final class CarDashboardDelegate: UIResponder, @preconcurrency CPTemplateApplicationDashboardSceneDelegate {
    private var map: CarMapController?

    func templateApplicationDashboardScene(_ templateApplicationDashboardScene: CPTemplateApplicationDashboardScene,
                                           didConnect dashboardController: CPDashboardController, to window: UIWindow) {
        let next = CarMapController(model: AppModel.shared, dashboard: true)
        window.rootViewController = next
        map = next
        AppModel.shared.location.start()
    }

    func templateApplicationDashboardScene(_ templateApplicationDashboardScene: CPTemplateApplicationDashboardScene,
                                           didDisconnect dashboardController: CPDashboardController, from window: UIWindow) {
        map?.close()
        map = nil
        window.rootViewController = nil
    }
}
