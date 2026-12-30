// Guidance on a real route of the fixture core, with a clock and a phone of our own.
import XCTest
@testable import Longcut

@MainActor final class GuideServiceTests: XCTestCase {
    private struct Fixture: Decodable { let graph, search: Data }

    private final class Phone: GuidePlatform, Announcing {
        var canLocate = true
        var said: [String] = []
        var running = false
        var announcer: any Announcing { self }
        func begin(_ profile: Profile, fix: @escaping @MainActor (Fix) -> Void, tick: @escaping @MainActor () -> Void) { running = true }
        func end() { running = false }
        func say(_ text: String, urgent: Bool) { said.append(text) }
        func prepare(_ text: String) {}
        func tryOut(_ text: String) {}
        func hush() {}
        func buzz(_ b: Buzz) {}
    }

    private final class Clock {
        var ms = 1_000_000
        let epoch = 1_782_040_000_000
    }

    private let phone = Phone()
    private let clock = Clock()
    private let from = [53.55002, 9.99002], to = [53.55998, 10.0]

    private func setUp() async throws -> (Core, URL, Route) {
        let fixture = try JSONDecoder().decode(Fixture.self, from: resource("fixture.json"))
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let region = root.appending(path: "test", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: region, withIntermediateDirectories: true)
        try fixture.graph.write(to: region.appending(path: "graph.bin"))
        try fixture.search.write(to: region.appending(path: "search.bin"))
        let core = Core(root: root)
        _ = try core.reload()
        let taste = [Float](repeating: 0, count: Feat.count)
        let routes = try await core.route(RouteReq(from: from, to: to, profile: .foot, taste: taste,
                                                   time: clock.epoch / 1000, only: .direct))
        return (core, root.appending(path: "files", directoryHint: .isDirectory), try XCTUnwrap(routes.routes.first))
    }

    private func guide(_ core: Core, _ files: URL) -> Guide {
        let clock = clock
        return Guide(core: core, store: Store(dir: files), platform: phone, now: { clock.ms }, wall: { clock.epoch + clock.ms })
    }

    /// `seconds` later at `m` metres of the route, `east` metres beside it.
    private func go(_ guide: Guide, _ route: Route, _ m: Double, east: Double = 0, after seconds: Int = 10, speed: Double = 3) {
        clock.ms += seconds * 1000
        var at = pointAt(route.line, running(route.line), m)
        at[1] += east / (111_195 * cos(at[0] * .pi / 180))
        guide.service?.onFix(Fix(at: at, acc: 5, t: clock.epoch + clock.ms, speed: speed, bearing: 30, elapsedMs: clock.ms))
    }

    private func stored(_ files: URL) async throws -> Session {
        let session = await Store(dir: files).session()
        return try XCTUnwrap(session)
    }

    func testTheNewestFixWaitsForTheCoreToReadTheRoute() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        go(guide, route, 0, after: 1)
        go(guide, route, 30)
        XCTAssertNil(guide.state?.view)
        await guide.service?.starting?.value
        XCTAssertEqual(try XCTUnwrap(guide.state?.view?.state.m), 30, accuracy: 5)
    }

    func testLeavingTheRouteTriggersAReroute() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        XCTAssertTrue(phone.running)
        go(guide, route, 0)
        go(guide, route, 100)
        for i in 0..<4 where guide.state?.session.done == nil {
            go(guide, route, 130 + Double(i) * 10, east: 250)
            await guide.service?.rerouting?.value
        }
        let session = try XCTUnwrap(guide.state?.session)
        XCTAssertNotNil(session.done, "no new route")
        XCTAssertEqual(session.lead, 0)
        XCTAssertTrue(phone.said.contains(text("guide_new_route")), "\(phone.said)")
        guide.stop()
        XCTAssertFalse(phone.running)
    }

    func testTakingAnOfferKeepsTheTurnsUntilTheNewRouteIsThere() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        go(guide, route, 0)
        go(guide, route, 100)
        guide.state?.offer = Offer(savedS: 300, closed: false)
        guide.answer(true)
        XCTAssertEqual(guide.state?.rerouting, false)
        XCTAssertNil(guide.state?.offer)
        await guide.service?.rerouting?.value
        XCTAssertNotNil(guide.state?.session.done, "no new route")
    }

    func testAStopIsAddedOnTheWayAndTheLastOneAskedForCounts() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        go(guide, route, 0)
        go(guide, route, 100)
        let line = running(route.line)
        let far = pointAt(route.line, line, route.lenM * 0.8), near = pointAt(route.line, line, route.lenM * 0.5)
        guide.stopAt(far)
        let first = guide.service?.rerouting
        // Asked for while the first is still being computed: both are on the way, in passing order.
        guide.stopAt(near)
        await first?.value
        await guide.service?.rerouting?.value
        let session = try XCTUnwrap(guide.state?.session)
        XCTAssertEqual(session.via, [near, far])
        XCTAssertEqual(try XCTUnwrap(session.route.line.last), try XCTUnwrap(route.line.last))
        XCTAssertNotNil(session.done, "no new route")
        XCTAssertEqual(phone.said.filter { $0 == text("guide_new_route") }.count, 1)
        XCTAssertEqual(guide.state?.failed, false)
        XCTAssertEqual(guide.state?.rerouting, false)
    }

    func testAStopWithoutAWaySaysSoAndLeavesTheRoute() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        // Its end lies where no region is.
        var lost = route
        lost.line.append([10, 10])
        guide.start(Session(route: lost, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        go(guide, route, 0)
        guide.stopAt(pointAt(route.line, running(route.line), 500))
        await guide.service?.rerouting?.value
        XCTAssertEqual(guide.state?.failed, true)
        XCTAssertEqual(guide.state?.session.route, lost)
        XCTAssertEqual(guide.state?.session.via, [])
        XCTAssertTrue(phone.said.contains(text("err_internal")), "\(phone.said)")
        guide.stop()
        // In the region, but far from every road: the core leaves it out and routes all the same.
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        go(guide, route, 0)
        let island = [53.555, 9.97]
        let answer = try await core.route(RouteReq(from: from, to: to, profile: .foot, taste: [Float](repeating: 0, count: Feat.count),
                                                   time: clock.epoch / 1000, only: .direct, via: [island]))
        XCTAssertEqual(answer.skippedVia, [0])
        XCTAssertFalse(answer.routes.isEmpty)
        guide.stopAt(island)
        await guide.service?.rerouting?.value
        XCTAssertEqual(guide.state?.failed, true)
        XCTAssertEqual(guide.state?.session.route, route)
        XCTAssertEqual(guide.state?.session.via, [])
        guide.stop()
        // A shared route is not to be changed.
        guide.start(Session(route: route, profile: .foot, started: clock.epoch, shared: true))
        await guide.service?.starting?.value
        go(guide, route, 0)
        guide.stopAt(pointAt(route.line, running(route.line), 500))
        XCTAssertNil(guide.service?.rerouting)
    }

    func testASharedRouteIsLedBackToAndNotReplaced() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch, shared: true))
        await guide.service?.starting?.value
        go(guide, route, 0)
        go(guide, route, 100)
        go(guide, route, 200)
        // Off the way and behind: the fixture has a single street, so the way back runs along it.
        for i in 0..<4 where guide.state?.session.done == nil {
            go(guide, route, 80 + Double(i) * 5, east: -250)
            await guide.service?.rerouting?.value
        }
        let session = try XCTUnwrap(guide.state?.session)
        XCTAssertNotNil(session.done, "no way back")
        XCTAssertGreaterThan(session.lead, 0)
        // It ends where the shared route ends, and what is after the way back is the shared route.
        let end = try XCTUnwrap(session.route.line.last)
        XCTAssertEqual(meters(end, route.line[route.line.count - 1]), 0, accuracy: 3)
        let joinAt = try XCTUnwrap(nearest(session.route.line, pointAt(route.line, running(route.line), 900)))
        XCTAssertEqual(joinAt.off, 0, accuracy: 3)
        XCTAssertTrue(phone.said.contains(text("guide_to_shared")), "\(phone.said)")
    }

    func testKillingAndResumingKeepsWhatWasWalked() async throws {
        let (core, files, route) = try await setUp()
        let first = guide(core, files)
        first.start(Session(route: route, profile: .foot, started: clock.epoch))
        await first.service?.starting?.value
        for m in stride(from: 0.0, through: 300, by: 30) { go(first, route, m) }
        let walked = try XCTUnwrap(first.state?.session.walkedM)
        XCTAssertGreaterThan(walked, 250)

        // The process is gone: only the files are left.
        clock.ms += 60_000
        let second = guide(core, files)
        second.resume(try await stored(files))
        await second.service?.starting?.value
        XCTAssertEqual(second.state?.session.walkedM, walked)
        go(second, route, 400)
        XCTAssertGreaterThan(try XCTUnwrap(second.state?.session.walkedM), walked)

        // Too old: it becomes a walk in the look back instead.
        clock.ms += 7 * 3_600_000
        let third = guide(core, files)
        third.resume(try await stored(files))
        XCTAssertNil(third.state)
        let store = Store(dir: files)
        let left = await store.session(), walks = await store.walks()
        XCTAssertNil(left)
        XCTAssertEqual(walks.count, 1)
        XCTAssertEqual(walks.first?.arrived, false)
    }

    func testEndingAnInterruptedGuidanceHoldsWhileTheAppComesUp() async throws {
        let (core, files, route) = try await setUp()
        let first = guide(core, files)
        first.start(Session(route: route, profile: .foot, started: clock.epoch))
        await first.service?.starting?.value
        for m in stride(from: 0.0, through: 300, by: 30) { go(first, route, m) }
        // The app had read the session before the end came.
        let session = try await stored(files)
        let second = guide(core, files)
        await second.endInterrupted()
        second.resume(session)
        XCTAssertNil(second.state)
        XCTAssertEqual(second.finished?.id, session.started)

        // Going on was faster.
        let third = guide(core, files)
        third.resume(session)
        XCTAssertNotNil(third.state)
        await third.endInterrupted()
        XCTAssertNil(third.state)
        XCTAssertEqual(third.finished?.id, session.started)
        let left = await Store(dir: files).session()
        XCTAssertNil(left)
    }

    func testTheCoreForgetsARouteStillBeingPreparedAtTheEnd() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        let starting = guide.service?.starting
        guide.stop()
        await starting?.value
        XCTAssertThrowsError(try core.navFix(Fix(at: from, acc: 5, t: clock.epoch, elapsedMs: clock.ms)))
    }

    func testArrivalEndsAndKeepsTheWalk() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        for m in stride(from: 0.0, to: route.lenM, by: 30) where guide.state != nil { go(guide, route, m) }
        if guide.state != nil { go(guide, route, route.lenM, speed: 0) }
        XCTAssertNil(guide.state)
        XCTAssertEqual(guide.finished?.arrived, true)
        let left = await Store(dir: files).session(), walks = await Store(dir: files).walks()
        XCTAssertNil(left)
        XCTAssertEqual(walks.count, 1)
    }

    func testAShortWayIsNotKept() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .foot, started: clock.epoch))
        await guide.service?.starting?.value
        go(guide, route, 0)
        go(guide, route, 60)
        guide.stop()
        XCTAssertNil(guide.finished)
        let left = await Store(dir: files).session(), walks = await Store(dir: files).walks()
        XCTAssertNil(left)
        XCTAssertEqual(walks, [])
    }

    func testACarCoastsWithoutGps() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .car, started: clock.epoch))
        await guide.service?.starting?.value
        for i in 0..<20 { go(guide, route, Double(i) * 15, after: 1, speed: 15) }
        let before = try XCTUnwrap(guide.state?.view?.leftM)
        // Two seconds are just the pace of the fixes.
        clock.ms += 2_000
        guide.service?.tick()
        XCTAssertEqual(guide.state?.coasting, false)
        for _ in 0..<5 {
            clock.ms += 4_000
            guide.service?.tick()
        }
        XCTAssertEqual(guide.state?.coasting, true)
        XCTAssertEqual(guide.state?.weakGps, true)
        XCTAssertLessThan(try XCTUnwrap(guide.state?.view?.leftM), before - 200)
        // The receiver is back.
        go(guide, route, 700, after: 1, speed: 15)
        XCTAssertEqual(guide.state?.coasting, false)
        XCTAssertEqual(guide.state?.weakGps, false)
    }

    func testTheCarLettingGoEndsOnlyNearTheDestination() async throws {
        let (core, files, route) = try await setUp()
        let guide = guide(core, files)
        guide.start(Session(route: route, profile: .car, started: clock.epoch))
        await guide.service?.starting?.value
        for m in stride(from: 0.0, to: 300, by: 15) { go(guide, route, m, after: 1, speed: 15) }
        go(guide, route, 300, after: 1, speed: 0)
        guide.carGone()
        XCTAssertNotNil(guide.state)
        for m in stride(from: 300, to: route.lenM - 150, by: 15) { go(guide, route, m, after: 1, speed: 15) }
        guide.carGone()
        XCTAssertNotNil(guide.state, "still driving")
        go(guide, route, route.lenM - 150, after: 1, speed: 0)
        guide.carGone()
        XCTAssertNil(guide.state)
        XCTAssertEqual(guide.finished?.arrived, true)
        XCTAssertFalse(phone.running)
    }
}
