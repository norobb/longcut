import XCTest
@testable import Longcut

final class DriveTests: XCTestCase {
    // Northwards, about 2.2 km.
    private let line = [[53.50, 10.0], [53.51, 10.0], [53.52, 10.0]]

    private func event(_ id: String, _ at: [LatLon], delay: Int? = nil, closed: Bool = false) -> LiveEvent {
        LiveEvent(id: id, kind: closed ? .closure : .jam, line: at, delayS: delay, closed: closed)
    }

    func testOnlyEventsInDrivingDirectionAheadCount() {
        let found = ahead(
            [
                event("here", [[53.512, 10.0001], [53.515, 10.0001]], delay: 400),
                event("oncoming", [[53.515, 9.9998], [53.512, 9.9998]], delay: 900),
                event("crossing", [[53.513, 9.99], [53.513, 10.01]], delay: 900),
                event("behind", [[53.501, 10.0], [53.503, 10.0]], delay: 900),
                event("shut", [[53.518, 10.0]], closed: true),
            ],
            line, 900
        )
        XCTAssertEqual(found.delayS, 400)
        XCTAssertEqual(found.closedIds, ["shut"])
    }

    func testAskOnlyForNewClosuresOrClearlyMoreJam() {
        XCTAssertFalse(worthAsking(Ahead(delayS: 299), baselineS: 0, knownClosed: [], leftS: 600))
        XCTAssertTrue(worthAsking(Ahead(delayS: 300), baselineS: 0, knownClosed: [], leftS: 600))
        // Long drive: only a tenth of the time left counts.
        XCTAssertFalse(worthAsking(Ahead(delayS: 600), baselineS: 0, knownClosed: [], leftS: 7200))
        XCTAssertFalse(worthAsking(Ahead(delayS: 700), baselineS: 500, knownClosed: [], leftS: 600))
        XCTAssertTrue(worthAsking(Ahead(closedIds: ["a"]), baselineS: 0, knownClosed: [], leftS: 600))
        XCTAssertFalse(worthAsking(Ahead(closedIds: ["a"]), baselineS: 0, knownClosed: ["a"], leftS: 600))
    }

    func testALongWayWithoutARegionIsPlannedRarely() {
        func plan(_ delayS: Int, sudden: Bool = false, costly: Bool = true, rested: Bool = true) -> Bool {
            worthPlanning(sudden: sudden, Ahead(delayS: delayS), baselineS: 100, costly: costly, rested: rested)
        }
        // Where it is cheap, whatever is worth asking about.
        XCTAssertTrue(plan(0, sudden: true, costly: false, rested: false))
        XCTAssertFalse(plan(5_000, costly: false))
        // Where it is costly, something new or a much longer jam, and not again for a while.
        XCTAssertFalse(plan(999))
        XCTAssertTrue(plan(1_000))
        XCTAssertTrue(plan(0, sudden: true))
        XCTAssertFalse(plan(5_000, sudden: true, rested: false))
    }

    func testOfferOnlyWhenItReallyHelps() {
        XCTAssertEqual(gain(Ahead(delayS: 600), leftS: 1500, Ahead(), otherS: 1200), 300)
        XCTAssertNil(gain(Ahead(delayS: 600), leftS: 1500, Ahead(), otherS: 1400))
        XCTAssertEqual(gain(Ahead(closedIds: ["a"]), leftS: 900, Ahead(), otherS: 1100), -200)
        // An old core ignores the situation and gives the same closed way.
        XCTAssertNil(gain(Ahead(closedIds: ["a"]), leftS: 900, Ahead(closedIds: ["a"]), otherS: 900))
    }

    func testLimitsRoadsAndCameras() {
        let steps = [
            Step(i: 0, m: 0, turn: .depart, name: "Hauptstraße", speeds: [Speed(m: 0, kmh: 50), Speed(m: 400, kmh: 255)]),
            Step(i: 1, m: 900, turn: .right, name: "A 7;E 45", destination: "Hannover (A1)", speeds: [Speed(m: 900, kmh: 120)]),
        ]
        let route = Route(kind: .direct, durS: 1, lenM: 2000, upM: 0, downM: 0, beauty: 0, line: line, segs: [], steps: steps)
        XCTAssertEqual(limitAt(route, 100).limitKmh, 50)
        XCTAssertEqual(limitAt(route, 500).limitKmh, 0)
        XCTAssertEqual(limitAt(route, 1500).limitKmh, 120)
        XCTAssertEqual(roads(route, 0), ["A7", "A1"])
        let points = cameraPoints([Camera(at: line[1], kmh: 60, kind: .section, m: 700), Camera(at: line[2])])
        XCTAssertEqual(points.count, 1)
        XCTAssertEqual(points[0].kind, .average)
        XCTAssertEqual(countryAt([Meta(id: "h", name: "Hamburg", country: "DE", bbox: [53.3, 9.5, 53.8, 10.4])], line[0]), "DE")
    }

    func testASavedLiveMapChoiceSurvivesUpgrade() throws {
        for on in [true, false] {
            let old = try JSONDecoder().decode(Settings.self, from: Data(#"{"onlineMap":\#(on)}"#.utf8))
            XCTAssertEqual(old.onlineMap, on)
            // Written even where it equals the default, so a later change of the default cannot flip it.
            let saved = try JSONSerialization.jsonObject(with: JSONEncoder().encode(old)) as? [String: Any]
            XCTAssertEqual(saved?["onlineMap"] as? Bool, on)
        }
        let without = try JSONDecoder().decode(Settings.self, from: Data(#"{"welcomed":true}"#.utf8))
        XCTAssertTrue(without.welcomed)
        XCTAssertFalse(without.onlineMap)
    }

    func testCamerasOnlyWhereTheyMayBeShown() {
        let es = Meta(id: "es", name: "Girona", country: "ES", bbox: [41.5, 2, 42.5, 3.4])
        let fr = Meta(id: "fr", name: "Perpignan", country: "FR", bbox: [42.4, 2, 43, 3.4])
        let girona = Camera(at: [42, 2.8]), both = Camera(at: [42.45, 2.9]), perpignan = Camera(at: [42.7, 2.9]), madrid = Camera(at: [40.4, -3.7])
        let all = [girona, both, perpignan, madrid]
        func shown(_ at: LatLon, _ regions: [Meta], _ warn: [String: Bool] = [:]) -> [Camera] {
            var s = Settings()
            s.cameraWarn = warn
            return allowedCameras(all, regions, at, s.warnsAt)
        }
        // Neither what stands in France, nor where the boxes overlap, nor what no region covers.
        XCTAssertEqual(shown(girona.at, [es, fr]), [girona])
        XCTAssertEqual(shown(perpignan.at, [es, fr]), [])
        XCTAssertEqual(shown(madrid.at, [es, fr]), [])
        XCTAssertEqual(shown(girona.at, []), [])
        XCTAssertEqual(shown(girona.at, [es, fr], ["ES": false]), [])
        XCTAssertEqual(shown(perpignan.at, [es, fr], ["FR": true]), [girona, both, perpignan])
        XCTAssertEqual(shown(perpignan.at, [es, fr], ["FR": true, "ES": false]), [perpignan])
        // A damaged package covers nothing.
        XCTAssertEqual(shown(girona.at, [Meta(id: "es", name: "Girona", country: "ES", bbox: [])]), [])
    }

    func testWarningsStayOffWhereForbidden() {
        var s = Settings()
        for c in ["DE", "FR", "CH", "IT", "XX", ""] { XCTAssertFalse(s.warnsAt(c), c) }
        XCTAssertTrue(s.warnsAt("ES"))
        XCTAssertFalse(s.liveTraffic)
        XCTAssertFalse(s.onlineMap)
        s.cameraWarn = ["DE": true]
        XCTAssertTrue(s.warnsAt("DE"))
    }

    func testOldLibraryIsAnErrorNotACrash() {
        XCTAssertThrowsError(try { let _: [Camera]? = try Core.decode(Data(#"{"err":"bad_request"}"#.utf8)) }()) {
            XCTAssertEqual(($0 as? CoreError)?.err, .badRequest)
        }
    }

    func testMilesOnlyForEnglishInUsAndGb() {
        XCTAssertNil(smallImperial(Locale(identifier: "de_DE"), .auto))
        XCTAssertNil(smallImperial(Locale(identifier: "en_CA"), .auto))
        XCTAssertEqual(small(152, smallImperial(Locale(identifier: "en_US"), .auto)!.unit), 500)
        XCTAssertEqual(small(82, smallImperial(Locale(identifier: "en_GB"), .auto)!.unit), 90)
        // The signs: 25, 40, 55, 65, 70 mph are in the map rounded to km/h.
        XCTAssertEqual([40, 64, 89, 105, 113].map { shown($0, mph: true) }, [25, 40, 55, 65, 70])
        XCTAssertEqual(shown(50, mph: false), 50)
    }

    func testTestDriveFollowsTheRoute() {
        // 2.2 km in 160 s, so just under 14 m/s northwards.
        let route = Route(kind: .direct, durS: 160, lenM: 2224, upM: 0, downM: 0, beauty: 50, line: line, segs: [])
        let start = simulatedFix(route, 0, t: 1, elapsedMs: 2)
        XCTAssertEqual(start.at, line.first)
        XCTAssertEqual(start.speed!, 13.9, accuracy: 0.1)
        XCTAssertEqual(start.bearing!, 0, accuracy: 0.1)
        XCTAssertEqual(simulatedFix(route, 1112, t: 1, elapsedMs: 2).at[0], 53.51, accuracy: 0.0001)
        let end = simulatedFix(route, 9_999, t: 1, elapsedMs: 2)
        XCTAssertEqual(end.at[0], 53.52, accuracy: 0.000001)
        XCTAssertNil(end.bearing)
    }

    // The camera cases of live/LiveTest.kt.

    func testCameraStagesToneAndSpeed() {
        let logic = CameraAlerts()
        let camera = CameraPoint(id: "c1", routeM: 300, limitKmh: 50, kind: .fixed, direction: .both)
        func at(_ position: Double, _ speed: Double) -> CameraAlert? {
            logic.next([camera], positionM: position, speedKmh: speed, limitKmh: 0, timeS: 0)
        }
        XCTAssertEqual(at(0, 100)?.stage, .early)
        XCTAssertEqual(at(0, 100)?.playTone, false)
        let close = at(260, 61)!
        XCTAssertEqual(close.stage, .near)
        XCTAssertTrue(close.speeding)
        XCTAssertTrue(close.playTone)
        XCTAssertEqual(at(380, 40)?.stage, .passed)
        logic.reset()
        XCTAssertNil(at(380, 40))
    }

    func testSectionControlUsesAverageSpeed() {
        let logic = CameraAlerts()
        let section = CameraPoint(id: "s", routeM: 100, limitKmh: 70, kind: .average, direction: .forward, endM: 2100)
        _ = logic.next([section], positionM: 100, speedKmh: 90, limitKmh: 70, timeS: 0)
        let inside = logic.next([section], positionM: 1100, speedKmh: 60, limitKmh: 70, timeS: 50)!
        XCTAssertEqual(inside.averageKmh!, 72, accuracy: 0.01)
        XCTAssertTrue(inside.speeding)
        XCTAssertEqual(inside.distanceM, 1000, accuracy: 0.01)
        XCTAssertEqual(logic.next([section], positionM: 2150, speedKmh: 60, limitKmh: 70, timeS: 120)?.stage, .passed)
    }
}
