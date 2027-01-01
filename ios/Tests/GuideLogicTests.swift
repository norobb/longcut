import XCTest
@testable import Longcut

final class GuideLogicTests: XCTestCase {
    private let seg = Seg(i: 0, beauty: 50, lenM: 100, durS: 70, f: [])
    private var route: Route {
        var second = seg
        second.i = 1
        second.push = true
        return Route(kind: .scenic, durS: 140, lenM: 200, upM: 0, downM: 0, beauty: 0.5, line: [], segs: [seg, second])
    }

    func testRerouteIsThrottledAndNeverForRoundTrips() {
        XCTAssertTrue(tooLong(39 * 60, 20 * 60))
        XCTAssertFalse(tooLong(22 * 60, 20 * 60))
        XCTAssertFalse(tooLong(39 * 60, nil))
        XCTAssertTrue(mayReroute(.scenic, offRoute: true, running: false, now: 20_000, last: 5_000))
        XCTAssertFalse(mayReroute(.scenic, offRoute: true, running: false, now: 19_999, last: 5_000))
        XCTAssertFalse(mayReroute(.scenic, offRoute: true, running: true, now: 60_000, last: 0))
        XCTAssertFalse(mayReroute(.scenic, offRoute: false, running: false, now: 60_000, last: 0))
        XCTAssertFalse(mayReroute(.round, offRoute: true, running: false, now: 60_000, last: 0))
    }

    func testAnnouncementsAreOrderedAndArrivalWins() {
        let soon = NavEvent(e: "turn", step: 1, stage: 1, distM: 100)
        let now = NavEvent(e: "turn", step: 1, stage: 2, distM: 10)
        let poi = NavEvent(e: "poi", distM: 50, idx: 0)
        let off = NavEvent(e: "off_route")
        XCTAssertEqual(ordered([poi, soon, now, off]), [off, now, soon, poi])
        XCTAssertEqual(ordered([now, NavEvent(e: "arrived")]), [NavEvent(e: "arrived")])
    }

    func testVibrationTellsSidesApart() {
        XCTAssertEqual(buzz(.sharpLeft), .left)
        XCTAssertEqual(buzz(.slightRight), .right)
        XCTAssertEqual(buzz(.stepsDown), .alert)
        XCTAssertEqual(Set(Buzz.allCases.map(\.ms)).count, Buzz.allCases.count)
    }

    func testDistancesAreRoundedAsSpoken() {
        XCTAssertEqual(spokenMeters(2), 10)
        XCTAssertEqual(spokenMeters(118), 120)
        XCTAssertEqual(spokenMeters(337), 350)
    }

    func testWayBackIsRelativeToHeading() {
        let line = [[0.001, 0.0]]
        XCTAssertEqual(wayBack(line, [0, 0], 0), 0, accuracy: 0.1)
        XCTAssertEqual(wayBack(line, [0, 0], 90), 270, accuracy: 0.1)
    }

    func testSessionExpiresSixHoursAfterTheLastFix() {
        let h = 3_600_000
        var state = NavState()
        state.lastT = 10 * h
        var s = Session(route: route, profile: .foot, state: state, started: h)
        XCTAssertFalse(expired(s, 15 * h))
        XCTAssertTrue(expired(s, 17 * h))
        s.state = nil
        XCTAssertTrue(expired(s, 8 * h))
    }

    func testNewRouteKeepsWhatWasWalked() {
        var old = NavState()
        old.m = 500; old.markM = 490; old.peakM = 510; old.walkedM = 800; old.saidStep = 4; old.offSince = 1; old.started = 7
        var fresh = NavState()
        fresh.walkedM = 800; fresh.started = 7
        XCTAssertEqual(carried(old), fresh)
        XCTAssertNil(carried(nil))
    }

    func testCurrentSegmentFollowsTheMeters() {
        XCTAssertFalse(segAt(route, 50)!.push)
        XCTAssertTrue(segAt(route, 150)!.push)
        XCTAssertTrue(segAt(route, 999)!.push)
    }

    func testGpsJumpsAreNotWalked() {
        func state(_ walked: Double, _ t: Int) -> NavState {
            var s = NavState()
            s.walkedM = walked
            s.markT = t
            return s
        }
        // 2 km in a minute without signal cannot be done on foot.
        XCTAssertEqual(jumped(.foot, state(500, 0), state(2500, 60_000), speed: nil), 2000)
        XCTAssertEqual(jumped(.foot, state(500, 0), state(580, 60_000), speed: nil), 0)
        // By car through the tunnel it can, and on the ferry GPS itself says how fast it goes.
        XCTAssertEqual(jumped(.car, state(500, 0), state(2500, 60_000), speed: nil), 0)
        XCTAssertEqual(jumped(.foot, state(0, 0), state(400, 30_000), speed: 12), 0)
        XCTAssertEqual(jumped(.foot, nil, state(0, 5_000), speed: nil), 0)
    }

    func testRerouteKeepsTheWayAlreadyWalked() {
        let step = 111.195
        func part(_ from: Int, _ to: Int) -> Route {
            let n = Double(to - from)
            return Route(kind: .scenic, durS: n * 80, lenM: n * step, upM: 0, downM: 0, beauty: 40,
                         line: (from...to).map { [38 + Double($0) * 0.001, 0] },
                         segs: [Seg(i: 0, beauty: 40, lenM: n * step, durS: n * 80, f: [])])
        }
        let walked = head(part(0, 4), 2.5 * step)
        XCTAssertEqual(walked.lenM, 2.5 * step, accuracy: 0.5)
        XCTAssertEqual(walked.durS, 200, accuracy: 0.5)
        XCTAssertEqual(walked.line.last![0], 38.0025, accuracy: 1e-6)
        let all = joined(walked, part(10, 12))
        XCTAssertEqual(all.lenM, 4.5 * step, accuracy: 0.5)
        XCTAssertEqual(all.durS, 360, accuracy: 0.5)
        XCTAssertEqual(all.segs.last!.i, walked.line.count)
        XCTAssertEqual(all.segs.reduce(0) { $0 + $1.lenM }, all.lenM, accuracy: 0.5)
        XCTAssertEqual(joined(nil, part(0, 1)), part(0, 1))
        // Known to be dark outweighs the estimate, whichever comes first.
        var dark = part(0, 1), guess = part(0, 1)
        dark.warn = [.dark]
        guess.warn = [.darkEstimated]
        XCTAssertEqual(joined(dark, guess).warn, [.dark])
        XCTAssertEqual(joined(guess, dark).warn, [.dark])
        XCTAssertEqual(joined(guess, guess).warn, [.darkEstimated])
    }

    func testOnlyWhatLiesBehindCountsAsPassed() {
        var done = route
        done.lenM = 100
        var state = NavState()
        state.m = 40; state.peakM = 50; state.walkedM = 900
        var s = Session(route: route, profile: .foot, state: state, started: 0, done: done)
        // Detours add to what was walked, not to what was passed.
        XCTAssertEqual(passed(s), 150)
        func poi(_ m: Double) -> RoutePoi { RoutePoi(at: [0, 0], m: m, offM: 0, kind: "castle", name: "p\(m)", rank: 1) }
        var with = route
        with.pois = [poi(120), poi(400)]
        var walk = Walk(id: 0, end: 0, profile: .foot, to: "x", route: with, walkedM: 900, arrived: false, passedM: passed(s))
        XCTAssertEqual(walk.highlights(3).map(\.name), ["p120.0"])
        walk.arrived = true
        XCTAssertEqual(walk.highlights(3).count, 2)
        s.state = nil
        s.done = nil
        XCTAssertEqual(passed(s), 0)
    }

    /// 2 km east with points only at the ends, as sparse as a shared line can be.
    private let straight = [[0.0, 0.0], [0.0, 2000 / 111_195.0]]
    private func east(_ m: Double, _ north: Double = 0) -> LatLon { [north / 111_195, m / 111_195] }

    func testASharedRouteIsOnlyLedBackToAlsoOnARoundTrip() {
        XCTAssertTrue(mayReroute(.round, offRoute: true, running: false, now: 60_000, last: 0, shared: true))
        XCTAssertFalse(mayReroute(.round, offRoute: false, running: false, now: 60_000, last: 0, shared: true))
    }

    func testBackToTheStartThenToJustAheadOfTheProgress() {
        // Not reached yet: the start, however close some later part is.
        XCTAssertEqual(rejoin(straight, east(900, 100), passed: 0, lead: 0), 0, accuracy: 0.1)
        // Still on the way there: the start of the shared part.
        XCTAssertEqual(rejoin(straight, east(900, 100), passed: 120, lead: 300), 300, accuracy: 0.1)
        XCTAssertEqual(rejoin(straight, east(900, 100), passed: 500, lead: 0), 900, accuracy: 1)
        // Never back over what is done, never more than a kilometre ahead.
        XCTAssertEqual(rejoin(straight, east(100, 50), passed: 500, lead: 0), 500, accuracy: 0.1)
        XCTAssertEqual(rejoin(straight, east(1900, 50), passed: 200, lead: 0), 1200, accuracy: 1)
    }

    func testALongWayIsJoinedAgainFurtherOnAfterAWrongTurn() {
        let long = [east(0, 0), east(100_000, 0)]
        XCTAssertEqual(wayBackOn(long, east(11_000, 1000), passed: 0, vias: [])!, 61_000, accuracy: 100)
        // Hardly anything left behind the joining point.
        XCTAssertNil(wayBackOn(long, east(45_000, 1000), passed: 10_000, vias: []))
        // A stop still ahead is not skipped.
        XCTAssertEqual(wayBackOn(long, east(11_000, 1000), passed: 0, vias: [east(15_000, 0)])!, 15_000, accuracy: 100)
        // Far off, or little left: plan afresh.
        XCTAssertNil(wayBackOn(long, east(11_000, 30_000), passed: 0, vias: []))
        XCTAssertNil(wayBackOn(long, east(70_000, 1000), passed: 60_000, vias: []))
    }

    func testTheNearestPointLiesBetweenThePointsToo() {
        let near = nearest(straight, east(1000, 30))!
        XCTAssertEqual(near.m, 1000, accuracy: 1)
        XCTAssertEqual(near.off, 30, accuracy: 0.5)
        // Looking north, 30 m north of the middle: the line is behind.
        XCTAssertEqual(wayBack(straight, east(1000, 30), 0), 180, accuracy: 1)
    }

    func testTheWayThereEndsInATurnInsteadOfAnArrivalAndASecondStart() {
        func step(_ i: Int, _ m: Double, _ turn: Turn) -> Step { Step(i: i, m: m, turn: turn) }
        var short = seg
        short.lenM = 100
        var long = seg
        long.lenM = 2000
        // North into the shared route, which then runs east.
        let there = Route(kind: .direct, durS: 80, lenM: 100, upM: 0, downM: 0, beauty: 0.5, line: [east(0, -100), east(0)],
                          segs: [short], steps: [step(0, 0, .depart), step(1, 100, .arrive)])
        var rest = Route(kind: .round, durS: 1600, lenM: 2000, upM: 0, downM: 0, beauty: 0.5, line: straight,
                         segs: [long], steps: [step(0, 0, .depart), step(1, 2000, .arrive)])
        let r = spliced(there, rest)
        XCTAssertEqual(r.steps.map(\.turn), [.depart, .right, .arrive])
        XCTAssertEqual(r.steps.map(\.i), [0, 2, 3])
        XCTAssertEqual(r.steps.map(\.m), [0, 100, 2100])
        XCTAssertEqual(r.segs.map(\.i), [0, 2])
        XCTAssertEqual(r.kind, .round)
        XCTAssertEqual(r.lenM, 2100, accuracy: 0.1)
        // A cut through an earlier junction leaves its step at the start: there is still only one turn.
        var straightOn = step(0, 0.01, .straight)
        straightOn.name = "Carrer Major"
        rest.steps = [step(0, 0, .depart), straightOn, step(1, 2000, .arrive)]
        let cut = spliced(there, rest)
        XCTAssertEqual(cut.steps.map(\.turn), [.depart, .right, .arrive])
        XCTAssertEqual(cut.steps.map(\.name), ["", "Carrer Major", ""])
    }

    func testASharedRouteIsApproachedUntilTheCoreHasBeenOnIt() {
        var line = route
        line.line = straight
        let view = NavView(at: east(0), bearing: 90, step: 0, stepDistM: 0, leftM: 2000, leftS: 1600)
        let session = Session(route: line, profile: .foot, started: 1, shared: true)
        let s = GuideState(session: session, view: view, fix: Fix(at: east(0, 500), acc: 5, t: 1))
        XCTAssertTrue(s.approaching && s.aside)
        XCTAssertEqual(s.toStart, 500, accuracy: 1)
        var own = session
        own.shared = false
        XCTAssertFalse(GuideState(session: own, view: view).approaching)
        var on = s
        on.view!.state.saidStage = 4
        XCTAssertFalse(on.approaching)
        // On the way there that was computed, it is guided like any route.
        var led = s
        led.session.done = route
        led.session.done!.line = []
        XCTAssertFalse(led.approaching)
    }

    func testWithoutGpsTheClockGoesOnFromTheLastFixThePlaceCountsAsNone() {
        let f = placeless(Fix(at: [38.8, 0.1], acc: 5, t: 1_000_000, speed: 20, elapsedMs: 50_000), 57_000)
        XCTAssertEqual(f.t, 1_007_000)
        XCTAssertTrue(f.at[0] > 90)
        XCTAssertNil(f.speed)
    }

    func testOnlyAnExactPositionSaysWhereTheCarStands() {
        let last = Fix(at: east(1700), acc: 5, t: 1, speed: 8, elapsedMs: 50_000)
        // Network and garage: vague, without a speed.
        XCTAssertEqual(sure(Fix(at: east(1900), acc: 250, t: 2, elapsedMs: 55_000), last), last)
        XCTAssertNil(sure(Fix(at: east(1900), acc: 250, t: 2, elapsedMs: 55_000), nil))
        // No speed measured is not standing.
        XCTAssertEqual(sure(Fix(at: east(1800), acc: 20, t: 2, elapsedMs: 55_000), last)?.speed ?? 0, 20, accuracy: 0.1)
        XCTAssertEqual(sure(Fix(at: east(1700), acc: 20, t: 2, elapsedMs: 55_000), last)?.speed ?? -1, 0, accuracy: 0.1)
    }

    func testLettingGoOfTheCarNearTheDestinationIsArriving() {
        // 2 km east; `m` along the way, `north` beside it.
        func gone(_ m: Double, _ north: Double = 0, left: Double? = nil, speed: Double? = 0, age: Int = 1_000, walked: Double = 1500,
                  profile: Profile = .car) -> Bool {
            var line = route
            line.line = straight
            var view = NavView(at: east(m), bearing: 90, step: 0, stepDistM: 0, leftM: left ?? 2000 - m, leftS: 100)
            view.state.walkedM = walked
            let session = Session(route: line, profile: profile, state: view.state, started: 1)
            return parkedAt(GuideState(session: session, view: view, sure: Fix(at: east(m, north), acc: 5, t: 1, speed: speed, elapsedMs: 50_000)), 50_000 + age)
        }
        XCTAssertTrue(gone(1800))
        XCTAssertTrue(gone(1900, 200))
        XCTAssertTrue(gone(1800, speed: nil))
        XCTAssertFalse(gone(1600))
        XCTAssertFalse(gone(1800, 280))
        // Driving on: only the connection is gone. In the garage the last position is from the street.
        XCTAssertFalse(gone(1800, speed: 8))
        XCTAssertTrue(gone(1800, speed: 8, age: 11_000))
        // Just set off on a round trip, or passing by the destination of a longer way.
        XCTAssertFalse(gone(1990, walked: 20))
        XCTAssertFalse(gone(1900, left: 5000))
        XCTAssertFalse(gone(1800, profile: .foot))
    }
}
