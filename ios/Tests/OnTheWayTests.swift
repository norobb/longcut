// OnTheWayTest of the Android app, and the search itself against the fixture core and a made-up web.
import XCTest
@testable import Longcut

/// 11 km north in steps of about 1.1 km.
private let line: [LatLon] = (0...10).map { [53.5 + Double($0) * 0.01, 10.0] }
private func place(_ id: String, _ lat: Double, _ lon: Double = 10) -> Place { Place(id: id, name: id, kind: "fuel", at: [lat, lon]) }
private func hit(_ name: String, _ kind: String, _ at: LatLon = [53.54, 10]) -> Hit { Hit(name: name, area: "Town", kind: kind, at: at) }

private actor Asked {
    private(set) var urls: [String] = []
    func add(_ url: String) { urls.append(url) }
}

final class OnTheWayTests: XCTestCase {
    private func contains(_ b: BBox, _ p: LatLon) -> Bool { p[0] >= b.south && p[0] <= b.north && p[1] >= b.west && p[1] <= b.east }

    private func state(_ route: [LatLon] = line, _ profile: Profile = .car, at m: Double = 0, via: [LatLon] = []) -> GuideState {
        let length = running(route).last ?? 0
        let way = Route(kind: .direct, durS: 600, lenM: length, upM: 0, downM: 0, beauty: 50, line: route, segs: [])
        var view = NavView(at: route[0], bearing: 0, step: 0, stepDistM: 0, leftM: length - m, leftS: 600)
        view.state.m = m
        return GuideState(session: Session(route: way, profile: profile, started: 0, via: via), view: view)
    }

    func testBoxesCoverTheRestOfTheRoute() {
        let boxes = boxesAhead(line, 3000, margin: 500)
        XCTAssertTrue((2...4).contains(boxes.count))
        XCTAssertTrue(boxes[0].south < 53.527 && boxes[0].south > 53.51)
        for p in line.dropFirst(3) { XCTAssertTrue(boxes.contains { contains($0, p) }, "\(p)") }
        XCTAssertFalse(boxes.contains { $0.north < 53.52 })
        // The far end of a very long way is left out.
        XCTAssertLessThan(boxesAhead(line, 0, margin: 500, aheadM: 3000).map(\.north).max() ?? 90, 53.56)
        XCTAssertTrue(boxesAhead([], 0, margin: 500).isEmpty)
    }

    func testOnlyPlacesAheadAndNearInPassingOrder() {
        let all = [place("late", 53.58), place("behind", 53.505), place("soon", 53.54, 10.003), place("far", 53.55, 10.05), place("late", 53.58)]
        let found = stops(all, line, 2000, within: 700)
        XCTAssertEqual(found.map(\.place.id), ["soon", "late"])
        XCTAssertEqual(found[0].offM, 200, accuracy: 20)
        XCTAssertEqual(found[0].m, 4448, accuracy: 20)
    }

    func testTheSmallestDetoursInPassingOrder() {
        func stop(_ id: String, _ m: Double, _ off: Double, _ extra: Double?) -> Stop { Stop(place: place(id, 53.5), m: m, offM: off, extraS: extra) }
        let all = [stop("dear", 100, 5, 460), stop("free", 9000, 400, 0), stop("unknown", 200, 1, nil), stop("near", 3000, 90, 120), stop("farther", 50, 2, nil)]
        XCTAssertEqual(best(all, 2).map(\.place.id), ["near", "free"])
        // Without a figure a place comes after all that have one, the one nearest to the route first.
        XCTAssertEqual(best(all, 4).map(\.place.id), ["dear", "unknown", "near", "free"])
    }

    func testTheRouteIsCutWhereStopsLieAhead() throws {
        let hits = stops([place("a", 53.53), place("b", 53.545), place("c", 53.558)], line, 1000, within: 700)
        let cuts = pieces(line, [[53.55, 10]], hits, 1000)
        XCTAssertEqual(cuts.map { $0.stops.map(\.place.id) }, [["a", "b"], ["c"]])
        // From where one is, over the untouched points, to the stop; then on until behind the last hit.
        XCTAssertEqual(meters(line[0], cuts[0].road[0]), 1000, accuracy: 1)
        XCTAssertEqual(Array(cuts[0].road.dropFirst().dropLast()), Array(line[1..<5]))
        XCTAssertEqual(cuts[0].road.last, cuts[1].road.first)
        XCTAssertEqual(meters(try XCTUnwrap(cuts[1].road.last), line[10]), 0, accuracy: 0.01)
        XCTAssertTrue(pieces(line, [], [], 0).isEmpty)
        // A place right at the destination belongs to the last piece.
        XCTAssertEqual(pieces(line, [], stops([place("end", 53.6)], line, 0, within: 700), 0).map(\.stops.count), [1])
    }

    func testANameFindsNoSoundalikesAndAKindFindsAll() {
        let shell = hit("Shell", "fuel")
        XCTAssertEqual(meant("Shell", [shell, hit("La Sella Tennis", "sports"), hit("Sheyla", "shop")]), [shell])
        let stations = [hit("Gasolinera Lowcost", "fuel"), hit("Repsol", "fuel"), hit("Q8", "fuel")]
        XCTAssertEqual(meant("gasolinera", stations), stations)
        XCTAssertEqual(meant("Tankstelle", stations), stations)
    }

    func testAStopIsVisitedWhereTheRoutePassesIt() {
        let a = [53.53, 10.0], b = [53.57, 10.0], new = [53.55, 10.001]
        XCTAssertEqual(withStop(line, [a, b], new, 0), [a, new, b])
        XCTAssertEqual(withStop(line, [a, b], a, 0), [a, b])
        // Ten are the most the core takes.
        let many = (0..<10).map { [53.51 + Double($0) * 0.001, 10.0] }
        XCTAssertEqual(withStop(line, many, b, 0), many.prefix(9) + [b])
    }

    func testAStopSaysWhereItLiesAndWhatItCosts() {
        var stop = Stop(place: place("Shell", 53.54, 10.003), m: 4448, offM: 200)
        XCTAssertEqual(detour(stop), text("stop_beside", distance(200)))
        XCTAssertEqual(stopMark(stop), Mark(at: stop.place.at, icon: "shop-fuel", name: "Shell, \(detour(stop))"))
        stop.extraS = 200
        XCTAssertEqual(onTheWay(stop, 1448), "\(text("stop_in", distance(3000))), \(text("route_extra", minutes(180)))")
        XCTAssertEqual(differs(-250), text("way_quicker", minutes(240)))
        XCTAssertEqual(differs(-20), text("route_same"))
        stop.place.area = "Town"
        XCTAssertEqual(stopLines(stop, 0).last, "Town")
    }

    func testACutOffAnswerIsNotAllThereIs() {
        let asked = [53.6, 10.0]
        func hits(_ n: Int, _ lat: Double) -> [Hit] { (0..<n).map { hit("Café \($0)", "cafe", [lat, 10]) } }
        // Fifty in the next streets: the route a few kilometres on may have its own.
        XCTAssertFalse(complete(hits(50, 53.61), asked, 50))
        XCTAssertTrue(complete(hits(49, 53.61), asked, 50))
        // By words there is no radius: a chain found in another country has no branch here.
        XCTAssertTrue(complete(hits(20, 53.61) + hits(10, 48.1), asked, 30))
    }

    func testWithoutARegionTheWebIsAskedAroundRoundedPoints() async throws {
        let core = Core(root: URL.temporaryDirectory.appending(path: UUID().uuidString))
        let asked = Asked()
        let web: Fetch = { url in
            await asked.add(url)
            return Data(#"""
            {"features":[
              {"geometry":{"coordinates":[10.004,53.54]},"properties":{"name":"Shell","osm_key":"amenity","osm_value":"fuel","type":"house"}},
              {"geometry":{"coordinates":[10.3,53.54]},"properties":{"name":"Far","osm_key":"amenity","osm_value":"fuel","type":"house"}}]}
            """#.utf8)
        }
        var settings = Settings()
        let found = await along(core, settings, state(at: 1000), cats: ["fuel"], 5, fetch: web)
        // No roads are at hand to measure, so there is no figure.
        XCTAssertEqual(found?.map(\.place.title), ["Shell"])
        XCTAssertNil(try XCTUnwrap(found?.first).extraS)
        XCTAssertEqual(try XCTUnwrap(found?.first).m, 4448, accuracy: 20)
        let urls = await asked.urls
        XCTAssertTrue((1...3).contains(urls.count))
        for url in urls {
            XCTAssertTrue(url.hasPrefix("https://photon.komoot.io/reverse?") && url.contains("osm_tag=%3Afuel"), url)
            XCTAssertTrue(url.contains("lat=53.5&lon=10.0") || url.contains("lat=53.6&lon=10.0"), url)
        }
        let words = await along(core, settings, state(), cats: [], q: "Shell", 5, fetch: web)
        XCTAssertEqual(words?.map(\.place.title), ["Shell"])
        // Could not be searched is not the same as nothing there.
        let silent = await along(core, settings, state(), cats: ["fuel"], 5) { _ in throw HttpError() }
        XCTAssertNil(silent)
        let nothing = await along(core, settings, state(), cats: ["fuel"], 5) { _ in Data(#"{"features":[]}"#.utf8) }
        XCTAssertEqual(nothing, [])
        // Nor is an answer cut off before it reached the route, or one request of several that failed.
        let full = Array(repeating: #"{"geometry":{"coordinates":[10.1,53.54]},"properties":{"name":"Off","osm_key":"amenity","osm_value":"fuel","type":"house"}}"#,
                         count: NEAR_MOST).joined(separator: ",")
        let cutOff = await along(core, settings, state(), cats: ["fuel"], 5) { _ in Data(#"{"features":[\#(full)]}"#.utf8) }
        XCTAssertNil(cutOff)
        let half = await along(core, settings, state(), cats: ["fuel", "cafe"], 5) { url in
            if url.contains("cafe") { throw HttpError() }
            return Data(#"{"features":[]}"#.utf8)
        }
        XCTAssertNil(half)
        settings.onlineSearch = false
        let off = await along(core, settings, state(), cats: ["fuel"], 5) { _ in
            XCTFail("asked although it is off")
            return nil
        }
        XCTAssertNil(off)
    }
}
