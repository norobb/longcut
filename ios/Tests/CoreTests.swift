// The Swift types against the real core: the fixture graph of wasm/src/bin/fixture.rs.
import XCTest
@testable import Longcut

final class CoreTests: XCTestCase {
    private struct Fixture: Decodable { let graph, search: Data; let requests, expected: [String] }

    func testAnswersOfTheCoreDecode() async throws {
        // `Data` reads base64 by itself.
        let fixture = try JSONDecoder().decode(Fixture.self, from: resource("fixture.json"))
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let region = root.appending(path: "test", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: region, withIntermediateDirectories: true)
        try fixture.graph.write(to: region.appending(path: "graph.bin"))
        try fixture.search.write(to: region.appending(path: "search.bin"))
        let core = Core(root: root)

        let metas = try core.regions()
        XCTAssertEqual(metas.map(\.id), ["test"])
        XCTAssertEqual(try core.reload(), metas)

        let from = [53.55002, 9.99002], to = [53.55998, 10.0], time = 1_782_040_000
        let taste = [Float](repeating: 0, count: Feat.count)
        let routes = try await core.route(RouteReq(from: from, to: to, profile: .foot, taste: taste, time: time, only: .direct), online: true)
        XCTAssertEqual(routes.region, "test")
        let expected: Routes = try XCTUnwrap(Core.decode(Data(fixture.expected[1].utf8)))
        XCTAssertEqual(routes.routes, expected.routes)
        XCTAssertEqual(routes.routes.first?.kind, .direct)

        // Stops and roads to stay off are understood.
        let detour = try await core.route(RouteReq(from: from, to: to, profile: .foot, taste: taste, time: time,
                                                   via: [[53.555, 9.995]], avoid: [.unpaved, .ferry]))
        XCTAssertFalse(detour.routes.isEmpty)
        XCTAssertEqual(detour.skippedVia, [])

        // What going to a place beside the route costs: nothing on it, some time beside it, nil where no way leads.
        let along = try XCTUnwrap(routes.routes.first).line
        let on = along[along.count / 2]
        let extra = try await core.detours(DetoursReq(profile: .foot, time: time, line: along, at: [on, [53.555, 9.995], [53.9, 9.0]]))
        XCTAssertEqual(extra.count, 3)
        XCTAssertEqual(try XCTUnwrap(extra[0]), 0, accuracy: 30)
        XCTAssertNil(extra[2])
        do {
            _ = try await core.detours(DetoursReq(profile: .foot, time: time, line: [[10, 10], [10.01, 10]], at: [[10, 10]]))
            XCTFail("no region there")
        } catch let error as CoreError {
            XCTAssertEqual(error.err, .outsideRegion)
        }

        let hits = try await core.search(SearchReq(q: "Hamburg", limit: 5))
        XCTAssertEqual(hits.first?.name, "Hamburg")

        // The fixture has no places with details: the answers are empty, but they decode.
        let places = try await core.places(PlacesReq(at: from, time: time, tzS: 3600))
        for p in places {
            let one = try await core.place(PlaceReq(id: p.id, time: time, tzS: 3600))
            XCTAssertEqual(one?.id, p.id)
        }
        let none = try await core.place(PlaceReq(id: "test:999"))
        XCTAssertNil(none)
        _ = try await core.reverse(from)
        let nowhere = try await core.reverse([0, 0])
        XCTAssertNil(nowhere)
        let sun = try await core.sun(from, time: time)
        XCTAssertTrue((0...360).contains(sun.az))
        let cameras = try await core.cameras(CameraReq(bbox: [53.5, 9.9, 53.7, 10.1]))
        XCTAssertEqual(cameras, [])

        // Into a link and back.
        let route = try XCTUnwrap(routes.routes.first)
        let code = try await core.share(ShareReq(route: route, profile: .foot, title: "Home"))
        let trip = try await core.openShare(code)
        XCTAssertEqual(trip.title, "Home")
        XCTAssertEqual(trip.profile, .foot)
        XCTAssertEqual(trip.route.kind, route.kind)
        XCTAssertEqual(trip.route.line.count, route.line.count)
        do {
            _ = try await core.openShare(String(code.dropLast(4)))
            XCTFail("cut off")
        } catch let error as CoreError {
            XCTAssertEqual(error.err, .badRequest)
        }

        // The route goes back into the core: every field it needs has to survive Swift.
        // No view before the first fix: a plain null, not an error.
        let unseen = try await core.navStart(route, profile: .foot)
        XCTAssertNil(unseen)
        let moved = try core.navFix(Fix(at: from, acc: 5, t: 1_782_040_000_000))
        XCTAssertGreaterThan(moved.leftM, 1000)

        // So does the state: guidance goes on where it was after a restart.
        core.navStop()
        let resumed = try await core.navStart(route, profile: .foot, state: moved.state)
        XCTAssertEqual(resumed?.state, moved.state)
        XCTAssertEqual(moved.state.lastT, 1_782_040_000_000)
        core.navStop()

        do {
            _ = try await core.route(RouteReq(from: [0, 0], to: to, profile: .foot, taste: taste, time: 0))
            XCTFail("outside every region")
        } catch let error as CoreError {
            XCTAssertEqual(error.err, .outsideRegion)
        }
    }

    func testARoundaboutStepDecodesWithAndWithoutItsAngle() throws {
        let new: Step = try XCTUnwrap(Core.decode(Data(#"{"ok":{"i":3,"m":120.5,"turn":"roundabout","exit":2,"angle":180,"ring_m":36.5}}"#.utf8)))
        XCTAssertEqual([new.exit, new.angle], [2, 180])
        XCTAssertEqual(new.ringM, 36.5)
        // Saved by an older version.
        let old: Step = try XCTUnwrap(Core.decode(Data(#"{"ok":{"i":3,"m":120.5,"turn":"roundabout","exit":2}}"#.utf8)))
        XCTAssertEqual(old.angle, 0)
        XCTAssertEqual(old.ringM, 0)
    }
}
