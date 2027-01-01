// The twin of nav/GuideLogic.kt: what guidance decides, without the system.
import Foundation

private let RESUME_MS = 6 * 3_600_000
let REROUTE_MS = 15_000
let NO_GPS_MS = 15_000
/// From here on a car's position is estimated: fixes come every second.
let COAST_AFTER_MS = 3_000

/// A fix without a place, `now` on the clock of `elapsedMs`: the core then goes on from the last one by itself, as in a tunnel.
func placeless(_ last: Fix, _ now: Int) -> Fix { Fix(at: [999, 999], acc: 0, t: last.t + (now - last.elapsedMs)) }

/// Last walked, not only started: a long tour stays resumable.
func lastActive(_ s: Session) -> Int { max(s.started, s.state?.lastT ?? 0) }

func expired(_ s: Session, _ now: Int) -> Bool { now - lastActive(s) > RESUME_MS }

/// As near as this, straight and along the way, letting go of the car means having parked.
private let PARKED_M = 300.0
private let PARKED_LEFT_M = 1000.0
/// Faster than this, in m/s, nobody has parked: only the connection is gone.
private let PARKED_SPEED = 3.0
/// Older than this, a position says nothing about standing: the garage has no GPS.
private let PARKED_FIX_MS = 10_000
/// A position vaguer than this, in metres, says nothing about where the car stands: in the garage only the network has one.
private let PARKED_ACC_M = 50.0

/// `fix` if it is exact enough, else the `last` one that was. Without a measured speed the way since then gives it.
func sure(_ fix: Fix, _ last: Fix?) -> Fix? {
    if !(fix.acc < PARKED_ACC_M) { return last }
    guard fix.speed == nil, let last else { return fix }
    let s = Double(fix.elapsedMs - last.elapsedMs) / 1000
    if s <= 0 { return last }
    var moved = fix
    moved.speed = meters(last.at, fix.at) / s
    return moved
}

/// The car lets go here, `now` on the clock of `elapsedMs`: is that the end of the drive?
func parkedAt(_ s: GuideState, _ now: Int) -> Bool {
    guard s.session.profile == .car, s.session.walkedM > 100, let fix = s.sure, let view = s.view, let end = s.session.route.line.last,
          view.leftM <= PARKED_LEFT_M, meters(fix.at, end) <= PARKED_M else { return false }
    return (fix.speed ?? 0) < PARKED_SPEED || now - fix.elapsedMs > PARKED_FIX_MS
}

/// Round trips are never recomputed: the destination would be the start and the loop gone. A shared one only gets led back to.
func mayReroute(_ kind: Kind, offRoute: Bool, running: Bool, now: Int, last: Int, shared: Bool = false) -> Bool {
    (kind != .round || shared) && offRoute && !running && now - last >= REROUTE_MS
}

/// How far ahead of the progress one may be led back to a shared route.
private let REJOIN_M = 1000.0
/// This close to a shared route one is on it: nothing to lead to.
let ON_ROUTE_M = 40.0

/// Where, in metres along `line`, to lead back to: the start of the shared part, or the nearest point just ahead of the progress.
func rejoin(_ line: [LatLon], _ at: LatLon, passed: Double, lead: Double) -> Double {
    passed <= lead ? lead : nearest(line, at, from: passed, to: passed + REJOIN_M)?.m ?? passed
}

/// The turn where the way leading there runs into the shared route.
private func junction(_ there: [LatLon], _ rest: [LatLon]) -> Turn {
    if there.count < 2 || rest.count < 2 { return .straight }
    let a = running(there), b = running(rest)
    let out = heading(rest[0], pointAt(rest, b, 15))
    let into = heading(pointAt(there, a, a[a.count - 1] - 15), there[there.count - 1])
    let angle = (out - into + 540).truncatingRemainder(dividingBy: 360) - 180
    let left = angle < 0
    switch abs(angle) {
    case ...25: return .straight
    case ...60: return left ? .slightLeft : .slightRight
    case ...135: return left ? .left : .right
    case ...170: return left ? .sharpLeft : .sharpRight
    default: return .uTurn
    }
}

/// With this much left of a way loaded from the net, a wrong turn leads back to it: planning it anew takes long.
private let LONG_M = 50_000.0
/// How far ahead the way is joined again: far enough for the router to leave the old one for a faster street.
private let AHEAD_M = 50_000.0
/// With less than this left after the joining point the way is planned afresh.
private let REST_M = 10_000.0
/// Farther off than this the old way is given up.
private let LOST_M = 20_000.0

/// Metres along `line` to lead back to after a wrong turn on a long way, nil: plan afresh. A stop ahead is not skipped.
func wayBackOn(_ line: [LatLon], _ at: LatLon, passed: Double, vias: [LatLon]) -> Double? {
    guard let total = running(line).last,
          let near = nearest(line, at, from: passed, to: passed + 2 * LOST_M), near.off <= LOST_M else { return nil }
    let stop = vias.first.flatMap { nearest(line, $0, from: passed)?.m }
    let to = min(near.m + AHEAD_M, stop ?? total)
    return total - passed >= LONG_M && total - to >= REST_M ? to : nil
}

/// Steps this close to the start of the rest belong to the junction.
private let JUNCTION_M = 5.0

/// `there` followed by `rest` as one route to guide: one arrival, and one turn where the second departure was.
func spliced(_ there: Route, _ rest: Route) -> Route {
    let shift = there.line.count
    func moved(_ s: Step) -> Step {
        var n = s
        n.i += shift
        n.m += there.lenM
        n.speeds = s.speeds.map { var v = $0; v.m += there.lenM; return v }
        return n
    }
    // Also the junction of an earlier way back, which a cut can leave a hair behind the start.
    let start = Array(rest.steps.prefix { $0.m < JUNCTION_M && $0.turn != .arrive })
    var turn: [Step] = []
    if let last = start.last {
        var t = moved(last)
        t.i = shift
        t.m = there.lenM
        t.turn = junction(there.line, rest.line)
        turn = [t]
    }
    var out = joined(there, rest)
    out.steps = there.steps.filter { $0.turn != .arrive } + turn + rest.steps.dropFirst(start.count).map(moved)
    return out
}

func tooLong(_ newS: Double, _ leftS: Double?) -> Bool {
    guard let leftS else { return false }
    return newS > leftS * 1.3 + 180
}

/// The state for the new route: what was walked and the pace stay, position and announcements start over.
func carried(_ old: NavState?) -> NavState? {
    guard var s = old else { return nil }
    // Without `markM = 0` the core would count the old distance a second time as walked.
    s.m = 0
    s.markM = 0
    s.peakM = 0
    s.offSince = nil
    s.saidStep = 0
    s.saidStage = 0
    s.saidPoi = 0
    s.arrived = false
    return s
}

private let JUMP_SLACK_M = 100.0

/// One is not faster than this, in m/s, with the profile, as long as GPS does not measure more itself (ferry).
private func fastest(_ p: Profile) -> Double {
    switch p {
    case .foot: 6
    case .bike: 17
    case .scooter: 10
    case .car: 70
    }
}

/// Growth of the walked distance that could not be made in the time since the last mark; else 0.
func jumped(_ profile: Profile, _ old: NavState?, _ new: NavState, speed: Double?) -> Double {
    let gained = new.walkedM - (old?.walkedM ?? 0)
    let seconds = max(Double(new.markT - (old?.markT ?? new.markT)) / 1000, 0)
    let measured = speed.flatMap { (0.0...90.0).contains($0) ? $0 : nil } ?? 0
    let limit = max(fastest(profile), measured * 1.5)
    return gained > limit * seconds + JUMP_SLACK_M ? gained : 0
}

/// Metres of the joined way that lie behind: what was walked before a new route, plus the progress on this one.
func passed(_ s: Session) -> Double { (s.done?.lenM ?? 0) + (s.state?.peakM ?? 0) }

/// The first `upTo` metres of a route.
func head(_ route: Route, _ upTo: Double) -> Route {
    let at = running(route.line)
    let len = min(max(upTo, 0), at.last ?? 0)
    let line = cut(route.line, at, 0, len)
    var start = 0.0
    var segs: [Seg] = []
    for s in route.segs {
        let left = len - start
        start += s.lenM
        if left <= 0 || line.isEmpty { continue }
        var part = s
        part.i = min(s.i, line.count - 1)
        if left < s.lenM {
            part.lenM = left
            part.durS = s.durS * left / s.lenM
        }
        segs.append(part)
    }
    // shortcut: climb and reasons by share; exact only in the core.
    let share = route.lenM > 0 ? min(len / route.lenM, 1) : 0
    var out = route
    out.line = line
    out.segs = segs
    out.lenM = len
    out.durS = segs.reduce(0) { $0 + $1.durS }
    out.upM = route.upM * share
    out.downM = route.downM * share
    out.why = route.why.map { Why(k: $0.k, m: $0.m * share) }
    out.pois = route.pois.filter { $0.m <= len }
    out.steps = []
    return out
}

/// Appends the new route to what was already walked.
func joined(_ done: Route?, _ next: Route) -> Route {
    guard let done, !done.line.isEmpty else { return next }
    let time = done.durS + next.durS
    var out = next
    out.line = done.line + next.line
    out.segs = done.segs + next.segs.map { var s = $0; s.i += done.line.count; return s }
    out.lenM = done.lenM + next.lenM
    out.durS = time
    out.upM = done.upM + next.upM
    out.downM = done.downM + next.downM
    out.beauty = time > 0 ? (done.beauty * done.durS + next.beauty * next.durS) / time : next.beauty
    var order: [String] = []
    var sum: [String: Double] = [:]
    for w in done.why + next.why {
        if sum[w.k] == nil { order.append(w.k) }
        sum[w.k, default: 0] += w.m
    }
    // Stable, so that equal shares keep their order.
    out.why = order.enumerated()
        .sorted { sum[$0.element]! != sum[$1.element]! ? sum[$0.element]! > sum[$1.element]! : $0.offset < $1.offset }
        .map { Why(k: $0.element, m: sum[$0.element]!) }
    out.pois = done.pois + next.pois.map { var p = $0; p.m += done.lenM; return p }
    var warn = done.warn
    for w in next.warn where !warn.contains(w) { warn.append(w) }
    // One part certainly dark: the estimate about the other adds nothing.
    if warn.contains(.dark) { warn.removeAll { $0 == .darkEstimated } }
    out.warn = warn
    out.steps = next.steps
    return out
}

/// Order of the announcements; after the arrival nothing else matters.
func ordered(_ events: [NavEvent]) -> [NavEvent] {
    if let arrived = events.first(where: { $0.e == "arrived" }) { return [arrived] }
    func rank(_ e: NavEvent) -> Int {
        switch e.e {
        case "off_route": 1
        case "turn": (e.stage ?? 0) >= 2 ? 2 : 4
        case "back_on_route": 3
        case "poi": 5
        default: 6
        }
    }
    return events.enumerated().sorted { rank($0.element) != rank($1.element) ? rank($0.element) < rank($1.element) : $0.offset < $1.offset }.map(\.element)
}

/// Vibration patterns (pause, on, pause, …) in ms, told apart in a pocket.
enum Buzz: CaseIterable {
    case left, right, alert, arrive, tick

    var ms: [Int] {
        switch self {
        case .left: [0, 90, 120, 90]
        case .right: [0, 450]
        case .alert: [0, 180, 90, 180, 90, 180]
        case .arrive: [0, 70, 80, 70, 80, 600]
        case .tick: [0, 40]
        }
    }
}

func buzz(_ turn: Turn) -> Buzz {
    switch turn {
    case .slightLeft, .left, .sharpLeft: .left
    case .slightRight, .right, .sharpRight: .right
    case .uTurn, .stepsUp, .stepsDown, .push, .ferry: .alert
    case .depart, .straight, .ride, .roundabout, .arrive: .tick
    }
}

/// Rounded as one would say it: up to 200 m to tens, above to fifties.
func spokenMeters(_ m: Double) -> Int {
    m < 200 ? max(1, Int((m / 10).rounded())) * 10 : Int((m / 50).rounded()) * 50
}

/// Direction from a to b in degrees, 0 = north.
func heading(_ a: LatLon, _ b: LatLon) -> Double {
    (atan2((b[1] - a[1]) * cos(a[0] * .pi / 180), b[0] - a[0]) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
}

/// Angle to the nearest point of the line, seen from the direction one looks: 0 = ahead, 90 = right.
func wayBack(_ line: [LatLon], _ at: LatLon, _ looking: Double) -> Double {
    guard let near = nearest(line, at) else { return 0 }
    return (heading(at, near.at) - looking + 360).truncatingRemainder(dividingBy: 360)
}

/// The piece of way on which one stands `m` metres after the start.
func segAt(_ route: Route, _ m: Double) -> Seg? {
    var end = 0.0
    for s in route.segs {
        end += s.lenM
        if end > m { return s }
    }
    return route.segs.last
}
