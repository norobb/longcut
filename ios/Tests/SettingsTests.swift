// SettingsTest and the units and map request cases of the Android app, plus the files of `Store`.
import XCTest
@testable import Longcut

final class SettingsTests: XCTestCase {
    func testLearnedShowsOnlyClearTastesStrongestFirst() {
        var l = [Float](repeating: 0, count: Feat.count)
        l[Feat.view] = 0.2; l[Feat.sea] = 0.5; l[Feat.green] = 0.09; l[Feat.ugly] = -0.1; l[Feat.lively] = -0.4
        XCTAssertEqual(learnedFeats(l).more, [Feat.sea, Feat.view])
        XCTAssertEqual(learnedFeats(l).less, [Feat.lively, Feat.ugly])
        XCTAssertEqual(learnedFeats([Float](repeating: 0.05, count: Feat.count)).more, [])
        XCTAssertEqual(learnedFeats([Float](repeating: 0.05, count: Feat.count)).less, [])
    }

    #if canImport(Darwin)
    @MainActor func testTheStoreStaysOutOfBackups() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        _ = Store(dir: dir)
        let fresh = URL(fileURLWithPath: dir.path)
        XCTAssertEqual(try fresh.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
    }
    #endif

    func testAStoredMuteStaysAndComesBackAsChosen() throws {
        // A file from before the three voice modes.
        let old = try JSONDecoder().decode(Settings.self, from: Data(#"{"voice":false}"#.utf8))
        XCTAssertEqual(old.voiceMode, .off)
        XCTAssertEqual(old.vehicle, .arrow)
        XCTAssertEqual(old.vehicleColour, .blue)
        XCTAssertEqual([old.mapTilt, old.headingUp, old.autoZoom], [true, true, true])
        let warnings = old.withVoice(.warnings)
        var muted = warnings
        muted.voice = false
        XCTAssertEqual(muted.voiceMode, .off)
        var back = warnings.withVoice(.off)
        back.voice = true
        XCTAssertEqual(back.voiceMode, .warnings)
        XCTAssertEqual(warnings.withVoice(.all).voiceMode, .all)
    }

    func testTollAndMotorwayOnlyBindCarsAndGoOutInTheCoresWords() throws {
        var s = Settings()
        s.avoid = [.ferry, .toll, .unpaved, .motorway, .stairs]
        XCTAssertEqual(s.avoiding(.foot), [.ferry, .unpaved, .stairs])
        XCTAssertEqual(s.avoiding(.car), [.toll, .motorway, .ferry, .unpaved])
        let req = RouteReq(from: [0, 0], to: [0, 0], profile: .car, taste: [], time: 0, maxS: 60, avoid: s.avoiding(.car), tzS: 3600)
        let wire = try Core.encode("route", req)
        XCTAssertTrue(wire.contains(#""avoid":["toll","motorway","ferry","unpaved"]"#), wire)
        // Defaults are sent, nulls are left out, names are the core's.
        XCTAssertTrue(wire.contains(#""max_s":60"#) && wire.contains(#""tz_s":3600"#), wire)
        XCTAssertTrue(wire.contains(#""via":[]"#), wire)
        XCTAssertFalse(wire.contains("heading"), wire)
        let places = try Core.encode("places", PlacesReq(at: [0, 0], openAt: 5, tzS: 3600))
        XCTAssertTrue(places.contains(#""tz_s":3600"#) && places.contains(#""open_at":5"#) && places.contains(#""cat":"""#), places)
    }

    func testMissingAndBrokenFieldsKeepTheRest() throws {
        let file = #"{"profile":"hovercraft","welcomed":true,"units":"milesFeet","voice":"loud","new":1,"learned":[1]}"#
        let s = try JSONDecoder().decode(Settings.self, from: Data(file.utf8))
        XCTAssertEqual(s.profile, .foot)
        XCTAssertTrue(s.welcomed)
        XCTAssertEqual(s.units, .milesFeet)
        XCTAssertTrue(s.voice)
        // A short list of an older file.
        XCTAssertEqual(s.taste.count, Feat.count)
        let walk = #"{"id":1,"end":2,"profile":"foot","to":"","walkedM":7,"arrived":true,"route":{"kind":"round","durS":1,"lenM":2,"upM":0,"downM":0,"beauty":0,"line":[],"segs":[]}}"#
        let w = try JSONDecoder().decode(Walk.self, from: Data(walk.utf8))
        XCTAssertEqual(w.passedM, 7)
        XCTAssertFalse(w.shared)
        XCTAssertEqual(w.route.steps, [])
    }

    @MainActor func testStoreKeepsItsFiles() async throws {
        let dir = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { units = .auto }
        let store = Store(dir: dir)
        var s = store.settings
        s.units = .metric
        s.likes = [.sea]
        s.cameraWarn = ["DE": true]
        store.save(s)
        let home = Hit(name: "Home", at: [1, 2], distM: 5, id: "test:1")
        store.setSpot(.home, home)
        store.setFavourite([1, 2], home)
        for i in 0..<14 { store.remember(Hit(name: "\(i)", at: [Double(i), 0])) }
        let route = Route(kind: .direct, durS: 1, lenM: 2, upM: 0, downM: 0, beauty: 0, line: [[0, 0]], segs: [])
        store.save(Session(route: route, profile: .car, started: 3, likes: [.view]))
        store.save(Walk(id: 1, end: 2, profile: .foot, to: "a", route: route, walkedM: 1, arrived: true))
        store.save(Walk(id: 9, end: 10, profile: .foot, to: "b", route: route, walkedM: 1, arrived: false))
        store.keepAsked(MapRequest(q: "Vik", time: 4))

        let again = Store(dir: dir)
        XCTAssertEqual(again.settings, s)
        XCTAssertEqual(units, .metric)
        XCTAssertTrue(again.settings.warnsAt("DE"))
        XCTAssertFalse(again.settings.warnsAt("FR"))
        XCTAssertEqual(again.spots[.home]?.name, "Home")
        XCTAssertNil(again.spots[.home]?.id)
        XCTAssertNil(again.favourites.first?.distM)
        XCTAssertEqual(again.recents().count, 12)
        XCTAssertEqual(again.recents().first?.name, "13")
        let session = await again.session(), walks = await again.walks()
        XCTAssertEqual(session?.likes, [.view])
        XCTAssertEqual(walks.map(\.id), [9, 1])
        XCTAssertEqual(again.asked.first?.q, "Vik")
        again.setFavourite([1, 2], nil)
        again.save(Session?.none)
        XCTAssertEqual(Store(dir: dir).favourites, [])
        let left = await Store(dir: dir).session()
        XCTAssertNil(left)
    }

    @MainActor func testOfSeveralSavesTheLastCountsAndTheLookBackReplacesTheSession() async throws {
        let dir = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent(UUID().uuidString, isDirectory: true)
        let store = Store(dir: dir)
        // Long enough that writing it takes longer than asking for it.
        let line = (0..<20_000).map { [38 + Double($0) * 1e-4, 0.1] }
        let segs = (0..<2_000).map { Seg(i: $0 * 10, beauty: $0 % 100, lenM: 1, durS: 1, f: []) }
        let route = Route(kind: .direct, durS: 1, lenM: 2, upM: 0, downM: 0, beauty: 0, line: line, segs: segs)
        for i in 1...20 { store.save(Session(route: route, profile: .car, started: i)) }
        var session = await store.session()
        XCTAssertEqual(session?.started, 20)

        let walk = Walk(id: 5, end: 6, profile: .car, to: "a", route: route, walkedM: 1, arrived: true)
        store.finish(walk)
        session = await store.session()
        XCTAssertNil(session)
        // A guidance started right after is not the one that ended.
        store.finish(walk)
        store.save(Session(route: route, profile: .car, started: 21))
        session = await store.session()
        XCTAssertEqual(session?.started, 21)
        store.save(Session(route: route, profile: .car, started: 22))
        store.save(nil as Session?)
        session = await store.session()
        XCTAssertNil(session)

        // Whole on its own page, small in the list, with its ends and in order.
        let whole = await store.walk(5)
        XCTAssertEqual(whole, walk)
        let list = await store.walks()
        let small = try XCTUnwrap(list.first).route
        XCTAssertEqual(small.line.count, 300)
        XCTAssertEqual([small.line.first, small.line.last], [line.first, line.last])
        let starts = small.segs.map(\.i)
        XCTAssertEqual(starts.first, 0)
        XCTAssertTrue(zip(starts, starts.dropFirst()).allSatisfy { $0 < $1 } && starts.allSatisfy(small.line.indices.contains))
        store.delete(walk)
        let gone = await store.walks()
        XCTAssertEqual(gone, [])

        // On a disk that takes no look back the session stays.
        try FileManager.default.removeItem(at: dir.appendingPathComponent("walks"))
        store.save(Session(route: route, profile: .car, started: 23))
        store.finish(walk)
        session = await store.session()
        XCTAssertEqual(session?.started, 23)
    }

    func testChosenUnitsBeatTheLanguage() {
        let us = Locale(identifier: "en_US"), germany = Locale(identifier: "de_DE")
        XCTAssertNil(smallImperial(us, .metric))
        XCTAssertEqual(smallImperial(germany, .milesFeet)?.unit, 0.3048)
        XCTAssertEqual(smallImperial(germany, .milesFeet)?.feet, true)
        XCTAssertEqual(smallImperial(us, .milesYards)?.unit, 0.9144)
        XCTAssertEqual(smallImperial(us, .milesYards)?.feet, false)
        XCTAssertEqual(smallImperial(us, .auto)?.unit, 0.3048)
        XCTAssertNil(smallImperial(germany, .auto))
    }

    func testDistancesAreRoundedAsSpoken() {
        XCTAssertEqual(spokenMeters(2), 10)
        XCTAssertEqual(spokenMeters(118), 120)
        XCTAssertEqual(spokenMeters(337), 350)
    }

    /// The stand-in for LocalesTest; keys and placeholders are checked by tools/ios-strings.py --check.
    #if !os(Linux)
    func testTheAppComesInTenLanguages() {
        XCTAssertTrue(Set(Bundle.main.localizations).isSuperset(of: ["en", "de", "es", "fr", "it", "pt", "nl", "pl", "tr", "ca"]))
    }
    #endif
}
