// The cases of GeoTest of the Android app about drawing a plan.
import XCTest
@testable import Longcut

final class GeoTests: XCTestCase {
    // Straight north, a good 111 m per step.
    private let line: [LatLon] = (0...4).map { [38.84 + Double($0) * 0.001, 0.1] }
    private var at: [Double] { running(line) }

    private func seg(_ i: Int, _ b: Int, push: Bool = false) -> Seg {
        var s = Seg(i: i, beauty: b, lenM: 0, durS: 0, f: [Int](repeating: 0, count: 12))
        s.push = push
        return s
    }

    private func route(_ segs: [Seg]) -> Route {
        Route(kind: .scenic, durS: 300, lenM: at[4], upM: 0, downM: 0, beauty: 50, line: line, segs: segs)
    }

    func testTheChosenVehicleStandsOnlyForADriverWithAHeading() throws {
        func icon(_ bearing: Double?, _ vehicle: Bool) throws -> String? {
            let features = try objects(meJson(Me(at: [38.84, 0.1], acc: 5, bearing: bearing, vehicle: vehicle)))
            return (features.first?["properties"] as? [String: Any])?["icon"] as? String
        }
        XCTAssertEqual(try icon(90, true), vehicleImageName)
        XCTAssertEqual(try icon(90, false), "me-dir")
        XCTAssertEqual(try icon(nil, true), "me")
    }

    func testLength() { XCTAssertEqual(at[4], 444.8, accuracy: 0.5) }

    func testBerlinRouteFitsAboveSheetAndBesideLandscapePanel() throws {
        let points = [[52.51627, 13.37770], [52.5146, 13.386], [52.52193, 13.41320]]
        let layouts = [(CGRect(x: 0, y: 0, width: 402, height: 874), CGRect(x: 32, y: 220, width: 338, height: 160)),
                       (CGRect(x: 0, y: 0, width: 874, height: 402), CGRect(x: 438, y: 56, width: 340, height: 300))]
        for (bounds, visible) in layouts {
            let fit = try XCTUnwrap(routeCamera(points, bounds: bounds, visible: visible))
            let world = 512 * exp2(fit.zoom)
            func y(_ lat: Double) -> Double { log(tan(.pi / 4 + lat * .pi / 360)) }
            for p in points {
                let x = bounds.midX + world * (p[1] - fit.center[1]) / 360
                let yPoint = bounds.midY - world * (y(p[0]) - y(fit.center[0])) / (2 * .pi)
                XCTAssertTrue(visible.insetBy(dx: -0.01, dy: -0.01).contains(CGPoint(x: x, y: yPoint)))
            }
        }
    }

    func testCut() {
        let c = cut(line, at, 50, 250)
        XCTAssertEqual(running(c).last!, 200, accuracy: 0.01)
        XCTAssertEqual(c.count, 4)
        XCTAssertTrue(cut(line, at, 100, 100).isEmpty)
        XCTAssertEqual(cut(line, at, 0, at[4]), line)
    }

    /// As it was before the binary search.
    private func slowCut(_ line: [LatLon], _ at: [Double], _ from: Double, _ to: Double) -> [LatLon] {
        func point(_ m: Double) -> LatLon {
            let i = min(max(at.lastIndex { $0 <= m } ?? -1, 0), line.count - 2)
            let len = at[i + 1] - at[i]
            let t = len > 0 ? min(max((m - at[i]) / len, 0), 1) : 0
            return [line[i][0] + (line[i + 1][0] - line[i][0]) * t, line[i][1] + (line[i + 1][1] - line[i][1]) * t]
        }
        if line.count < 2 || to <= from { return [] }
        return [point(from)] + line.indices.filter { at[$0] > from && at[$0] < to }.map { line[$0] } + [point(to)]
    }

    func testCutIsTheSameAsLookingAtEveryPoint() {
        var random = SystemRandomNumberGenerator()
        // Some points twice, as where two pieces of a route meet.
        var line: [LatLon] = [[38, 0]]
        for _ in 0..<60 {
            let p = line[line.count - 1]
            line.append(Bool.random(using: &random) ? p : [p[0] + .random(in: -0.001...0.001), p[1] + .random(in: -0.001...0.001)])
        }
        let at = running(line)
        let marks = [-5, 0, .greatestFiniteMagnitude] + at + (0..<40).map { _ in Double.random(in: 0...at[at.count - 1]) }
        for from in marks {
            for to in marks { XCTAssertEqual(cut(line, at, from, to), slowCut(line, at, from, to), "\(from) \(to)") }
        }
        XCTAssertEqual(cut([[1, 2], [1, 2]], [0, 0], 0, 1), slowCut([[1, 2], [1, 2]], [0, 0], 0, 1))
        XCTAssertEqual(cut([[1, 2]], [0], 0, 1), [])
    }

    func testNearestIsTheSameAsMeasuringEveryPiece() throws {
        let line = (0..<500).map { [38 + sin(Double($0) * 0.7) * 0.01, Double($0) * 0.0003] }
        let at = running(line)
        for i in 0..<200 {
            let p = [38 + cos(Double(i)) * 0.012, Double(i) * 0.0008]
            let near = try XCTUnwrap(nearest(line, p))
            let k = cos(p[0] * .pi / 180)
            let off = (1..<line.count).map { i -> Double in
                let a = line[i - 1], b = line[i]
                let dx = (b[1] - a[1]) * k, dy = b[0] - a[0]
                let t = min(max(((p[1] - a[1]) * k * dx + (p[0] - a[0]) * dy) / (dx * dx + dy * dy), 0), 1)
                return meters(p, [a[0] + dy * t, a[1] + (b[1] - a[1]) * t])
            }.min()!
            XCTAssertEqual(near.off, off, accuracy: 1e-6)
            XCTAssertEqual(meters(pointAt(line, at, near.m), near.at), 0, accuracy: 0.01)
        }
    }

    func testProgressIsDrawnInSteps() {
        XCTAssertEqual(drawnFrom(59, 5000), 40)
        XCTAssertEqual(drawnFrom(19, 5000), 0)
        XCTAssertEqual(drawnFrom(1099, 3_000_000), 1050)
    }

    private func objects(_ data: Data) throws -> [[String: Any]] {
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        return try XCTUnwrap(json["features"] as? [[String: Any]])
    }

    private func features(_ r: MapRoute) throws -> [String] {
        try objects(routesJson([r])).map { f in
            let p = f["properties"] as? [String: Any]
            let b = (p?["b"] as? Int).map { " \($0)" } ?? ""
            return (p?["role"] as? String ?? "") + b
        }
    }

    func testPushStretchesOnlyWhenAsked() throws {
        let walk = route([seg(0, 20), seg(1, 20, push: true), seg(2, 90)])
        XCTAssertEqual(pushLines(walk), [Array(line[1...2])])
        XCTAssertFalse(try features(MapRoute(route: walk, selected: true)).contains("push"))
        XCTAssertEqual(try features(MapRoute(route: walk, selected: true, push: true)).filter { $0 == "push" }.count, 1)
    }

    func testSectionsAndProgress() throws {
        let r = route([seg(0, 20), seg(2, 90)])
        XCTAssertEqual(try features(MapRoute(route: r, selected: true)), ["main 20", "main 90"])
        // Appearing: only 100 m drawn. Guidance: 300 m walked.
        XCTAssertEqual(try features(MapRoute(route: r, selected: true, to: 100)), ["main 20"])
        XCTAssertEqual(try features(MapRoute(route: r, selected: true, from: 300)), ["main 90", "done"])
        XCTAssertEqual(try features(MapRoute(route: r, selected: false)), ["other"])
    }

    func testNamesWithSpecialCharacters() throws {
        let name = "Café \"L'Hort\"\\"
        let marks = try objects(marksJson([Mark(at: line[0], icon: "poi-park", name: name)]))
        XCTAssertEqual((marks[0]["properties"] as? [String: Any])?["name"] as? String, name)
    }

    func testStyleDrawsThePlan() throws {
        let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(MapStyle.json(dark: false, regions: []).utf8)) as? [String: Any])
        let ids = try XCTUnwrap(style["layers"] as? [[String: Any]]).compactMap { $0["id"] as? String }
        for id in ["r-other", "r-edge", "r-main", "r-push", "m-poi", "m-pin", "m-dot-start", "m-dot-pin"] { XCTAssertTrue(ids.contains(id), id) }
    }
}
