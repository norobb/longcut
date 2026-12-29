// The whole walk in the simulator: install the region of web/data through the catalogue,
// search, look at the routes, start guidance. Screenshots land in ios/build/shots.
import CoreLocation
import CryptoKit
import XCTest

final class WalkTests: XCTestCase {
    /// Times Square.
    private let start = CLLocationCoordinate2D(latitude: 40.7580, longitude: -73.9855)
    private static let repo = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()

    override func setUp() { continueAfterFailure = false }

    // The workflow switches the simulator to light or dark before it runs each of them.
    func testLightEnglish() throws { try walk("light-en", "en") }
    func testDarkGerman() throws { try walk("dark-de", "de") }

    /// Two explicit endpoints on a fresh install, without granting location or installing a region.
    func testAddressPair() {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchEnvironment = ["LONGCUT_RESET": "1"]
        app.launch()
        XCTAssert(app.buttons["welcome.skip"].waitForExistence(timeout: 60))
        app.buttons["welcome.skip"].tap()
        XCTAssert(app.buttons["search.start"].waitForExistence(timeout: 15))
        // Off on a new install: the hint on the home screen turns it on.
        let live = app.buttons["Live map and routes"]
        XCTAssert(live.waitForExistence(timeout: 10), "the live map is on without being asked for")
        live.tap()
        sleep(3)
        shot(app, "live-home")
        app.buttons["search.start"].tap()
        func select(_ address: String, fallback point: String) -> String {
            let field = app.textFields["search"]
            XCTAssert(field.waitForExistence(timeout: 10))
            field.tap()
            field.typeText(address + " Berlin")
            let match = app.buttons.matching(NSPredicate(format: "identifier == 'hit' AND label BEGINSWITH %@", address)).firstMatch
            if match.waitForExistence(timeout: 8) {
                if address == "Alexanderplatz 1" { shot(app, "live-matches") }
                match.tap()
                return address
            }
            // Public geocoding can be unavailable. Still exercise both fields and routing.
            app.buttons["Clear input"].tap()
            field.tap()
            field.typeText(point)
            let result = app.buttons.matching(NSPredicate(format: "identifier == 'hit' AND label CONTAINS %@", point)).firstMatch
            XCTAssert(result.waitForExistence(timeout: 15))
            result.tap()
            return point
        }
        let from = select("Pariser Platz 1", fallback: "52.51627, 13.37770")
        let destination = app.textFields.matching(NSPredicate(format: "placeholderValue == %@", "Search destination")).firstMatch
        XCTAssert(destination.waitForExistence(timeout: 10))
        shot(app, "live-destination")
        let to = select("Alexanderplatz 1", fallback: "52.52193, 13.41320")
        XCTAssert(app.buttons["plan.start"].waitForExistence(timeout: 15))
        XCTAssert(app.buttons["plan.start"].label.contains(from))
        XCTAssert(app.buttons["plan.dest"].label.contains(to))
        // The remote data source may be unavailable in CI. The core tests
        // exercise routing across a pair of fixed cells without the network.
        if app.buttons["start"].waitForExistence(timeout: 15) {
            sleep(3)
            shot(app, "live-routes")
            XCUIDevice.shared.orientation = .landscapeLeft
            sleep(2)
            shot(app, "live-landscape")
            XCUIDevice.shared.orientation = .portrait
        } else {
            shot(app, "live-unavailable")
        }
    }

    /// A link as it arrives from a message: the received way is shown, without any region for it.
    func testTripLink() {
        let code = "AQFLALT_AAAAC0JyeWFudCBQYXJrlAXtCgwIRgAGsMTxA6uShwfnAtsBhwT7Ar8C5AXwAYgE1AKYAgEAOKgKAAAB7wbXBKcEFAAEcGFyawEBb_Y"
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchEnvironment = ["LONGCUT_RESET": "1"]
        app.open(URL(string: "longcut://go/#\(code)")!)
        // A new app first says hello; the link waits for it.
        let skip = app.buttons["welcome.skip"]
        XCTAssert(skip.waitForExistence(timeout: 60), "no welcome")
        skip.tap()
        XCTAssert(app.buttons["start"].waitForExistence(timeout: 60), "no received plan")
        sleep(6)
        shot(app, "light-en-9-shared")
    }

    private func walk(_ tag: String, _ language: String) throws {
        move(to: start)
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", language == "de" ? "de_DE" : "en_US"]
        app.launchEnvironment = ["LONGCUT_CATALOG": try catalog().absoluteString, "LONGCUT_RESET": "1"]
        app.launch()
        welcome(app, tag)

        let regions = app.buttons["regions"]
        XCTAssert(regions.waitForExistence(timeout: 60))
        shot(app, "\(tag)-1-empty")
        // Who skipped the welcome is asked at the first locate.
        if tag == "dark-de" {
            app.buttons["locate"].tap()
            allowLocation()
        }
        regions.tap()
        app.buttons["catalog.load"].tap()
        let download = app.buttons["download.new-york"]
        XCTAssert(download.waitForExistence(timeout: 20))
        download.tap()
        let installed = app.descendants(matching: .any)["installed.new-york"]
        XCTAssert(installed.waitForExistence(timeout: 120), "region not installed")
        shot(app, "\(tag)-2-regions")
        back(app)
        sleep(8)
        shot(app, "\(tag)-3-map")

        settingsPages(app, tag)

        // A category, then its places on the map.
        app.buttons["search.open"].tap()
        let cafes = app.buttons["category.cafe"]
        XCTAssert(cafes.waitForExistence(timeout: 20), "no categories")
        for _ in 0..<4 where !cafes.isHittable { app.scrollViews["search.scroll"].swipeUp() }
        cafes.tap()
        let onMap = app.buttons["places.map"]
        XCTAssert(onMap.waitForExistence(timeout: 30), "no places of the category")
        onMap.tap()
        XCTAssert(app.buttons["places.close"].waitForExistence(timeout: 20), "no places on the map")
        sleep(5)
        shot(app, "\(tag)-3b-category-map")
        app.buttons["places.close"].tap()

        app.buttons["search.open"].tap()
        let search = app.textFields["search"]
        XCTAssert(search.waitForExistence(timeout: 20), "no search page")
        search.tap()
        search.typeText("Washington Square")
        let hit = app.buttons.matching(NSPredicate(format: "identifier == 'hit' AND label CONTAINS %@", "Washington Square Park")).firstMatch
        XCTAssert(hit.waitForExistence(timeout: 30), "no hit")
        shot(app, "\(tag)-4-search")
        hit.tap()

        // A park has a page of its own.
        let go = app.buttons["place.go"]
        XCTAssert(go.waitForExistence(timeout: 30), "no place page")
        sleep(3)
        shot(app, "\(tag)-4b-place")
        go.tap()

        XCTAssert(app.buttons["route.scenic"].waitForExistence(timeout: 60), "no route")
        sleep(6)
        shot(app, "\(tag)-5-routes")

        // Scenery along the way and climb, in the sheet pulled up.
        app.buttons["sheet.handle"].tap()
        let climb = app.descendants(matching: .any)["climb"].firstMatch
        let sheet = app.scrollViews["plan.scroll"]
        for _ in 0..<5 where !climb.isHittable { sheet.swipeUp() }
        sleep(1)
        shot(app, "\(tag)-5b-details")

        app.buttons["start"].tap()
        let turn = app.descendants(matching: .any)["turnPlate"].firstMatch
        XCTAssert(turn.waitForExistence(timeout: 20), "guidance did not start")
        // Allow for a late first fix and dropped samples. The core filters
        // jumps and the walk is kept only after 100 m of recorded progress.
        move(to: start, speed: 3.5)
        sleep(3)
        for i in 1...20 {
            move(to: CLLocationCoordinate2D(latitude: start.latitude - 0.00009 * Double(i), longitude: start.longitude - 0.00004 * Double(i)), speed: 3.5)
            sleep(3)
        }
        sleep(4)
        shot(app, "\(tag)-6-guidance")
        // The first tap only asks, for 4 s: a slow runner takes longer than that between two separate taps,
        // and now and then only one tap of a double tap arrives.
        let end = app.buttons["end"]
        let close = app.buttons["walk.close"]
        for _ in 0..<3 where end.exists {
            end.doubleTap()
            if close.waitForExistence(timeout: 10) { break }
        }
        // A way long enough to be kept asks how it was, and stands in the look back.
        XCTAssertFalse(end.exists, "guidance did not end")
        XCTAssert(close.exists, "the way was not kept")
        shot(app, "\(tag)-6b-ended")
        close.tap()
        app.buttons["walks"].tap()
        let row = app.buttons["walk.row"].firstMatch
        XCTAssert(row.waitForExistence(timeout: 20), "the way is not in the look back")
        shot(app, "\(tag)-6c-walks")
        row.tap()
        XCTAssert(app.buttons["walk.delete"].waitForExistence(timeout: 20), "no page of the way")
        sleep(5)
        shot(app, "\(tag)-6d-walk")

        // The same at a large text size, region kept.
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
        app.launchEnvironment["LONGCUT_RESET"] = nil
        app.launch()
        let rounds = app.buttons["round.menu"]
        XCTAssert(rounds.waitForExistence(timeout: 60))
        XCTAssertFalse(app.buttons["welcome.next"].exists, "the welcome came again")
        sleep(3)
        rounds.tap()
        app.buttons["round.30"].tap()
        XCTAssert(app.buttons["route.round"].firstMatch.waitForExistence(timeout: 60), "no round trip")
        sleep(6)
        shot(app, "\(tag)-7-round-large-text")

        // The link of the home screen widget plans a round trip.
        if tag == "light-en" {
            app.buttons["clear"].tap()
            app.open(URL(string: "longcut://round/30")!)
            XCTAssert(app.buttons["route.round"].firstMatch.waitForExistence(timeout: 60), "no round trip from the link")
            sleep(6)
            shot(app, "\(tag)-7b-round-link")
        }

        // Delete the region again: the app is as new.
        app.buttons["clear"].tap()
        app.buttons["regions"].tap()
        let delete = app.buttons["delete.new-york"]
        XCTAssert(delete.waitForExistence(timeout: 20))
        for _ in 0..<4 where !delete.isHittable { app.swipeUp() }
        delete.tap()
        let word = language == "de" ? "Löschen" : "Delete"
        app.buttons.matching(NSPredicate(format: "label == %@ AND identifier != 'delete.new-york'", word)).firstMatch.tap()
        XCTAssert(app.descendants(matching: .any)["installed.new-york"].waitForNonExistence(timeout: 20), "region not deleted")
        back(app)
        // The core has let go of it: with the live map off no round trip is offered any more.
        XCTAssert(app.buttons["round.menu"].waitForNonExistence(timeout: 20), "the core still holds the region")
        sleep(3)
        shot(app, "\(tag)-8-deleted-large-text")

        if tag == "light-en" { aiPages(app) }
    }

    /// The first start: in English through every step, in German skipped at once.
    private func welcome(_ app: XCUIApplication, _ tag: String) {
        let next = app.buttons["welcome.next"]
        XCTAssert(next.waitForExistence(timeout: 60), "no welcome")
        sleep(2)
        shot(app, "\(tag)-0-welcome")
        if tag == "dark-de" {
            app.buttons["welcome.skip"].tap()
            return
        }
        next.tap()
        let pair = app.buttons["pair.left"]
        XCTAssert(pair.waitForExistence(timeout: 20), "no picture pair")
        sleep(1)
        shot(app, "\(tag)-0b-pairs")
        pair.tap()
        XCTAssert(app.buttons["pair.right"].exists)
        next.tap()  // practice
        sleep(1)
        next.tap()  // wish
        sleep(1)
        next.tap()  // more
        sleep(1)
        next.tap()  // region
        XCTAssert(app.buttons["catalog.load"].waitForExistence(timeout: 20), "no region step")
        sleep(1)
        shot(app, "\(tag)-0c-welcome-region")
        next.tap()  // keys
        sleep(1)
        next.tap()  // location
        // Allowed already when an earlier run left the permission behind.
        let allow = app.buttons["welcome.location"]
        if allow.waitForExistence(timeout: 5) {
            for _ in 0..<3 where !allow.isHittable { app.swipeUp() }
            allow.tap()
            allowLocation()
        }
        next.tap()
    }

    /// The settings from the home screen; in English also the drive page and the sources.
    private func settingsPages(_ app: XCUIApplication, _ tag: String) {
        app.buttons["settings"].tap()
        let drive = app.buttons["settings.drive"]
        XCTAssert(drive.waitForExistence(timeout: 20), "no settings page")
        shot(app, "\(tag)-3c-settings")
        if tag == "light-en" {
            for _ in 0..<5 where !drive.isHittable { app.swipeUp() }
            drive.tap()
            XCTAssert(app.buttons["drive.try"].waitForExistence(timeout: 20), "no drive page")
            sleep(1)
            shot(app, "\(tag)-3d-drive")
            back(app)
            let version = app.buttons["settings.version"]
            for _ in 0..<8 where !version.isHittable { app.swipeUp() }
            sleep(1)
            shot(app, "\(tag)-3e-settings-end")
            app.buttons["settings.sources"].tap()
            let osm = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'OpenStreetMap'")).firstMatch
            XCTAssert(osm.waitForExistence(timeout: 20), "no sources page")
            sleep(1)
            shot(app, "\(tag)-3f-sources")
            back(app)
        }
        back(app)
    }

    /// The keys page, reached from the hint of the search, and the wish page, reached from the home screen.
    private func aiPages(_ app: XCUIApplication) {
        app.terminate()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        let open = app.buttons["search.open"]
        XCTAssert(open.waitForExistence(timeout: 60))
        open.tap()
        let search = app.textFields["search"]
        XCTAssert(search.waitForExistence(timeout: 20), "no search page")
        search.tap()
        search.typeText("where can I get coffee")
        let hint = app.buttons["search.aiKey"]
        XCTAssert(hint.waitForExistence(timeout: 20), "no hint about a key")
        hint.tap()
        XCTAssert(app.buttons["keys.openrouter"].waitForExistence(timeout: 20), "no keys page")
        sleep(1)
        shot(app, "light-en-9a-keys")

        // An account held in memory only, so that the home screen offers the wish.
        app.terminate()
        app.launchEnvironment["LONGCUT_AI"] = "1"
        app.launch()
        let wish = app.buttons["wish.open"]
        XCTAssert(wish.waitForExistence(timeout: 60), "no wish on the home screen")
        wish.tap()
        XCTAssert(app.descendants(matching: .any)["wish.words"].waitForExistence(timeout: 20), "no wish page")
        sleep(1)
        shot(app, "light-en-9b-wish")
    }

    /// The system back button of a full page.
    private func back(_ app: XCUIApplication) { app.navigationBars.buttons.element(boundBy: 0).tap() }

    /// With a speed also a course down Broadway, as a phone under way reports it: only then the map turns.
    private func move(to at: CLLocationCoordinate2D, speed: Double = -1) {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(
            coordinate: at, altitude: 10, horizontalAccuracy: 5, verticalAccuracy: 5, course: speed < 0 ? -1 : 197, speed: speed, timestamp: Date()))
    }

    private func allowLocation() {
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow While Using App"]
        if allow.waitForExistence(timeout: 15) { allow.tap() }
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let folder = Self.repo.appending(path: "ios/build/shots")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let png = XCUIScreen.main.screenshot().pngRepresentation
        XCTAssertNoThrow(try png.write(to: folder.appending(path: "\(name).png")))
    }

    /// web/data/new-york as a release with catalog.json, on the disk of the Mac.
    private func catalog() throws -> URL {
        let fm = FileManager.default
        let release = fm.temporaryDirectory.appending(path: "release")
        try? fm.removeItem(at: release)
        try fm.createDirectory(at: release, withIntermediateDirectories: true)
        let data = Self.repo.appending(path: "web/data/new-york")
        let files = try [("graph.bin", "graph.bin"), ("search.bin", "search.bin"), ("map.pmtiles", "map-20261225.pmtiles")].map { source, name in
            let bytes = try Data(contentsOf: data.appending(path: source))
            try bytes.write(to: release.appending(path: "new-york-\(name)"))
            let sha = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            return ["name": "new-york-\(name)", "size": bytes.count, "sha256": sha] as [String: Any]
        }
        let region: [String: Any] = [
            "id": "new-york", "name": ["en": "New York", "de": "New York"], "osm_date": "2026-12-18",
            "bbox": [40.57, -74.05, 40.88, -73.86], "format": 2, "files": files,
        ]
        let url = release.appending(path: "catalog.json")
        try JSONSerialization.data(withJSONObject: ["format": 1, "regions": [region]]).write(to: url)
        return url
    }
}
