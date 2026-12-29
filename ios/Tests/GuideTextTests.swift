// The pure part of the guidance screen, the Live Activity's words and the look back.
import XCTest
@testable import Longcut

final class GuideTextTests: XCTestCase {
    private let steps = [
        Step(i: 0, m: 0, turn: .depart),
        Step(i: 1, m: 300, turn: .left, name: "Main Street"),
        Step(i: 1, m: 340, turn: .arrive),
    ]

    private func state(dist: Double = 250, off: Bool = false) -> GuideState {
        var route = Route(kind: .scenic, durS: 400, lenM: 400, upM: 0, downM: 0, beauty: 40, line: [[38, 0], [38.004, 0]],
                          segs: [Seg(i: 0, beauty: 40, lenM: 400, durS: 400, f: [])])
        route.steps = steps
        var view = NavView(at: [38, 0], bearing: 0, step: 1, stepDistM: dist, leftM: 300, leftS: 300)
        view.offRoute = off
        view.state.saidStage = 1
        return GuideState(session: Session(route: route, profile: .foot, started: 0), view: view)
    }

    func testThePlatePointsWhereTheWayGoes() {
        XCTAssertEqual(turnSign(state()), TurnSign(point: .left, icon: "ic_t_left", big: distance(250), action: turnText(steps[1])))
        XCTAssertEqual(turnSign(state(dist: 10)).look, .now)
        XCTAssertEqual(turnSign(state(dist: 10)).big, text("guide_now"))
        XCTAssertEqual(turnSign(state(off: true)).look, .off)
        var waiting = state()
        waiting.view = nil
        XCTAssertEqual(turnSign(waiting), TurnSign(big: text("guide_waiting")))
        XCTAssertEqual(point(angle: 90), .right)
        XCTAssertEqual(point(angle: 270), .left)
        XCTAssertEqual(point(angle: 180), Point.none)
        XCTAssertEqual(point(angle: 0), .ahead)
    }

    func testStreetAndTheTurnRightBehind() {
        let note = turnNote(state())
        XCTAssertEqual(note?.street, "Main Street")
        XCTAssertEqual(note?.then?.turn, .arrive)
        XCTAssertNil(turnNote(state(off: true)))
    }

    func testTooFastIsSaidFromTwoAboveTheLimit() {
        var s = state()
        XCTAssertNil(speedSign(s))
        s.session.profile = .car
        s.session.route.steps[0].speeds = [Speed(m: 0, kmh: 50, assumed: false)]
        s.fix = Fix(at: [38, 0], acc: 5, t: 0, speed: 51 / 3.6)
        XCTAssertEqual(speedSign(s)?.over, false)
        s.fix?.speed = 52 / 3.6
        XCTAssertEqual(speedSign(s)?.over, true)
    }

    func testOnlyASignpostedLimitIsDrawnAsASign() {
        var s = state()
        s.session.profile = .car
        s.fix = Fix(at: [38, 0], acc: 5, t: 0, speed: 10)
        s.session.route.steps[0].speeds = [Speed(m: 0, kmh: 50, assumed: false)]
        XCTAssertEqual(speedSign(s)?.disc, 50)
        XCTAssertNil(speedSign(s)?.limit)
        s.session.route.steps[0].speeds = [Speed(m: 0, kmh: 255, assumed: false)]
        XCTAssertEqual(speedSign(s)?.disc, 255)
        XCTAssertEqual(limitWords(255), text("drive_no_limit"))
        s.session.route.steps[0].speeds = [Speed(m: 0, kmh: 50, assumed: true)]
        XCTAssertNil(speedSign(s)?.disc)
        XCTAssertEqual(speedSign(s)?.limit, text("drive_limit_assumed") + " \(shown(50))")
        s.session.route.steps[0].speeds = [Speed(m: 0, kmh: 255, assumed: true)]
        XCTAssertNil(speedSign(s)?.disc)
        XCTAssertEqual(speedSign(s)?.limit, text("drive_no_limit"))
    }

    func testTheLiveActivitySaysWhatTheNotificationSaid() {
        var s = state()
        let note = guideNote(s, now: 0)
        XCTAssertEqual(note.title, text("guide_note_step", distance(250), instruction(steps[1])))
        XCTAssertEqual(note.icon, "ic_t_left")
        XCTAssertEqual(note.short, distance(250))
        XCTAssertEqual(note.percent, 25)
        XCTAssertNil(note.takeLabel)
        s.weakGps = true
        XCTAssertEqual(guideNote(s, now: 0).text, text("guide_weak_gps"))
        s.offer = Offer(savedS: 300, closed: false)
        XCTAssertEqual(guideNote(s, now: 0).text, offerSentence(s.offer!))
        XCTAssertEqual(guideNote(state(off: true), now: 0).icon, "ic_warning")
    }
}
