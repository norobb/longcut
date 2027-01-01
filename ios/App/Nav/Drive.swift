// Car guidance without the system, the twin of nav/Drive.kt: traffic on the route, speed limit, cameras.
import Foundation

let TRAFFIC_MS = 180_000
/// How often what is left of the known traffic is counted again.
let COUNT_MS = 20_000
let COSTLY_REST_MS = 900_000

/// From this much additional delay, in seconds, asking is worth it; on long drives a tenth of the time left.
private let JAM_S = 300
private let GAIN_S = 120
private let BIG_JAM_S = 900
/// Farther away a message is not on the road of the route.
private let NEAR_M = 40.0

/// What lies on the route between here and the destination.
struct Ahead: Equatable {
    var delayS = 0
    var closedIds: Set<String> = []
    /// Part of `delayS` from jams one is in or just before.
    var hereS = 0
    var closed: Bool { !closedIds.isEmpty }
}

/// Side of a cell of `RouteIndex` in degrees, about 2 km.
private let CELL = 0.02
/// `NEAR_M` in degrees, enough for east and west up to 80° of latitude.
private let MARGIN = 0.0021

/// The route sorted into cells. The reports for a trip across a continent have tens of thousands of points, and comparing
/// each with every piece of the route froze the app.
struct RouteIndex {
    private let route: [LatLon]
    private let at: [Double]
    /// Per cell the pieces, by the number of their end point and in order, that pass through it or close by.
    private var cells: [Int: [Int]] = [:]

    init(_ route: [LatLon]) {
        self.route = route
        at = running(route)
        for i in route.indices.dropFirst() {
            let a = route[i - 1], b = route[i]
            for y in Self.cell(min(a[0], b[0]) - MARGIN)...Self.cell(max(a[0], b[0]) + MARGIN) {
                for x in Self.cell(min(a[1], b[1]) - MARGIN)...Self.cell(max(a[1], b[1]) + MARGIN) {
                    cells[Self.key(y, x), default: []].append(i)
                }
            }
        }
    }

    /// The last one built: every few minutes the same route is asked about again.
    private static let last = Last()
    private final class Last: @unchecked Sendable {
        let lock = NSLock()
        var index: RouteIndex?
    }

    static func of(_ route: [LatLon]) -> RouteIndex {
        last.lock.withLock {
            if let index = last.index, index.route == route { return index }
            let new = RouteIndex(route)
            last.index = new
            return new
        }
    }

    private static func cell(_ deg: Double) -> Int { Int((deg / CELL).rounded(.down)) }

    private static func key(_ y: Int, _ x: Int) -> Int { y * 100_000 + x }

    /// Metres from the start at which `p` lies on the route, not before `fromM`, or nil.
    func project(_ p: LatLon, _ fromM: Double) -> Double? {
        var best = NEAR_M
        var found: Double? = nil
        let east = cos(p[0] * .pi / 180)
        for i in cells[Self.key(Self.cell(p[0]), Self.cell(p[1]))] ?? [] {
            if at[i] < fromM { continue }
            let ax = (route[i - 1][1] - p[1]) * east * 111_195
            let ay = (route[i - 1][0] - p[0]) * 111_195
            let dx = (route[i][1] - route[i - 1][1]) * east * 111_195
            let dy = (route[i][0] - route[i - 1][0]) * 111_195
            let len = dx * dx + dy * dy
            let t = len > 0 ? min(max(-(ax * dx + ay * dy) / len, 0), 1) : 0
            let off = hypot(ax + t * dx, ay + t * dy)
            let m = at[i - 1] + t * (at[i] - at[i - 1])
            if off <= best && m >= fromM {
                best = off
                found = m
            }
        }
        return found
    }

    /// A line only counts if it runs along in driving direction: the other carriageway and a crossing road are not meant.
    func covers(_ line: [LatLon], _ fromM: Double) -> Bool {
        let hits = line.compactMap { project($0, fromM) }
        return line.count == 1 ? hits.count == 1 : hits.count >= 2 && hits[hits.count - 1] > hits[0]
    }

    /// How much of `line` is still ahead of `fromM`, by length, and how many metres off it begins; nil if none of it
    /// is. Also a jam one is in counts when only one of its few points is left ahead.
    func stretch(_ line: [LatLon], _ fromM: Double) -> (share: Double, startsIn: Double)? {
        let whole = line.compactMap { project($0, 0) }
        // The report may begin behind the start of the route: a new route often starts in the middle of the jam.
        var inside = false
        if line.count >= 2, project(line[0], 0) == nil, let end = project(line[line.count - 1], 0), end > NEAR_M {
            inside = RouteIndex(line).project(route[0], 0) != nil
        }
        if let first = inside ? 0 : whole.first, let last = whole.last, last > first, last > fromM {
            // Against the report's own length too: the route may hold only a piece of it.
            let length = running(line).last ?? 0
            return (min(1, (last - max(first, fromM)) / max(last - first, length)), first - fromM)
        }
        // A report of a single point, or the later pass of a road driven twice.
        guard covers(line, fromM), let first = line.lazy.compactMap({ self.project($0, fromM) }).first else { return nil }
        return (1, first - fromM)
    }
}

/// A jam beginning this close is the one that already slows the car.
private let HERE_M = 500.0

func ahead(_ events: [LiveEvent], _ route: [LatLon], _ fromM: Double) -> Ahead {
    if events.isEmpty { return Ahead() }
    let index = RouteIndex.of(route)
    var delay = 0.0
    var here = 0.0
    let mine = events.filter { e in
        guard let at = index.stretch(e.line, fromM) else { return false }
        // Of a jam one is already in, only what lies ahead still counts.
        let s = Double(e.delayS ?? 0) * at.share
        delay += s
        if at.startsIn <= HERE_M { here += s }
        return true
    }
    return Ahead(delayS: Int(delay.rounded()), closedIds: Set(mine.filter(\.closed).map(\.id)), hereS: Int(here.rounded()))
}

/// A new closure or clearly more delay than last time.
func worthAsking(_ now: Ahead, baselineS: Int, knownClosed: Set<String>, leftS: Double) -> Bool {
    !now.closedIds.subtracting(knownClosed).isEmpty || Double(now.delayS - baselineS) >= max(Double(JAM_S), leftS / 10)
}

/// Whether another way is to be computed now, `sudden` being `worthAsking`. `costly`: a long way with no region here, so only
/// for something new or a much longer jam, and only when `rested` since the last plan.
func worthPlanning(sudden: Bool, _ now: Ahead, baselineS: Int, costly: Bool, rested: Bool) -> Bool {
    costly ? rested && (sudden || now.delayS - baselineS >= BIG_JAM_S) : sudden
}

/// Seconds the new way saves, or nil if it shall not be offered.
func gain(_ current: Ahead, leftS: Double, _ other: Ahead, otherS: Double) -> Int? {
    if other.closed { return nil }
    // Both durations hold the traffic already: the one left as `withJam` counts it, the other one as planned.
    let saved = Int(leftS - otherS)
    // Around a closure one leads even if it takes longer.
    return current.closed || saved >= GAIN_S ? saved : nil
}

/// An accident or jam without a figure still counts when a route is chosen, as much as this. It is a weight, not a
/// measurement: it is never shown and never part of a saving. Most sources give no figure.
private let UNKNOWN_S = 180.0

func liveFor(_ events: [LiveEvent]) -> [Live] {
    events.compactMap { e in
        let delay = Double(max(e.delayS ?? 0, 0))
        let weight = delay == 0 && (e.kind == .accident || e.kind == .jam) ? UNKNOWN_S : 0
        return e.closed || delay > 0 || weight > 0 ? Live(line: e.line, closed: e.closed, delayS: delay, weightS: weight) : nil
    }
}

/// Motorway numbers from names and signposts, as `A7`.
func roads(_ route: Route, _ fromStep: Int) -> [String] {
    guard let pattern = try? NSRegularExpression(pattern: "\\bA ?([0-9]{1,3})\\b") else { return [] }
    var out: [String] = []
    for step in route.steps.dropFirst(fromStep) {
        let s = "\(step.name) \(step.destination)"
        for m in pattern.matches(in: s, range: NSRange(s.startIndex..., in: s)) {
            guard let r = Range(m.range(at: 1), in: s) else { continue }
            let road = "A" + s[r]
            if !out.contains(road) { out.append(road) }
        }
    }
    return out
}

/// Box around the rest of the route.
func boxAhead(_ line: [LatLon], _ fromM: Double) -> BBox? {
    var box: BBox?
    for (m, p) in zip(running(line), line) where m >= fromM {
        let b = box ?? BBox(south: p[0], west: p[1], north: p[0], east: p[1])
        box = BBox(south: min(b.south, p[0]), west: min(b.west, p[1]), north: max(b.north, p[0]), east: max(b.east, p[1]))
    }
    return box
}

func limitAt(_ route: Route, _ m: Double) -> Speed? { route.steps.flatMap(\.speeds).last { $0.m <= m } }

/// What is shown: the chosen unit, else that of the signs on site.
var mphShown: Bool {
    switch units {
    case .auto: signsMph
    case .metric: false
    case .milesFeet, .milesYards: true
    }
}

/// Signs in miles per hour: holds for the place, not the device. Guidance sets it with every position.
var signsMph: Bool {
    get { UnitChoice.shared.signsMph }
    set { if UnitChoice.shared.signsMph != newValue { UnitChoice.shared.signsMph = newValue } }
}

func shown(_ kmh: Int, mph: Bool = mphShown) -> Int { mph ? Int((Double(kmh) / 1.609344).rounded()) : kmh }

var speedUnit: String { mphShown ? "drive_speed_mph" : "drive_speed" }

extension Optional where Wrapped == Speed {
    /// `kmh` 255 (no limit) and 0 (not given) are no good to compare with.
    var limitKmh: Int { flatMap { (1...254).contains($0.kmh) ? $0.kmh : nil } ?? 0 }
}

/// The core has filtered by direction already; sections come without an end, so like fixed installations.
func cameraPoints(_ cameras: [Camera]) -> [CameraPoint] {
    cameras.compactMap { c in
        guard let m = c.m else { return nil }
        return CameraPoint(id: "\(c.at)", routeM: m, limitKmh: c.kmh, kind: c.kind == .section ? .average : .fixed, direction: .both)
    }
}

let MPH: Set<String> = ["US", "GB"]

func countryAt(_ regions: [Meta], _ at: LatLon) -> String {
    regions.first { $0.covers(at) }?.country ?? ""
}

/// The cameras that may be shown and announced to a driver at `at`: none where that is off, and never one that stands
/// where it is off. In overlapping regions every country has to allow it; one outside all of them counts as of no country.
func allowedCameras(_ all: [Camera], _ regions: [Meta], _ at: LatLon, _ warns: (String) -> Bool) -> [Camera] {
    if !warns(countryAt(regions, at)) { return [] }
    return all.filter { c in
        let here = regions.filter { $0.covers(c.at) }.map(\.country)
        return (here.isEmpty ? [""] : here).allSatisfy(warns)
    }
}

/// Test drive: where a car on `route` is after `m` metres.
func simulatedFix(_ route: Route, _ m: Double, t: Int, elapsedMs: Int) -> Fix {
    let at = running(route.line)
    let end = at.last ?? 0
    let here = min(max(m, 0), end)
    let a = pointAt(route.line, at, here)
    let b = pointAt(route.line, at, min(here + 5, end))
    let pace = route.lenM / route.durS
    return Fix(at: a, acc: 5, t: t, speed: pace.isFinite && pace > 0 ? pace : 13.9, bearing: a == b ? nil : heading(a, b), elapsedMs: elapsedMs)
}

/// For the map.
func mapTraffic(_ events: [LiveEvent]) -> [Traffic] {
    events.map { Traffic(line: $0.line, kind: $0.closed ? .closed : $0.kind == .works ? .roadworks : .jam) }
}

/// Gets traffic along the found ways and plans once more with it. nil if nothing is in the way, the user does not
/// want live traffic or the sources take too long: then the first suggestion stays.
@MainActor
func withTraffic(_ live: LiveFeed?, _ settings: Settings, _ profile: Profile, _ first: [Route],
                 _ again: ([Live]) async throws -> [Route]) async rethrows -> [Route]? {
    guard let live, profile == .car, !first.isEmpty, settings.liveTraffic else { return nil }
    let (motorways, box) = await offMain { (Array(Set(first.flatMap { roads($0, 0) })), boxAhead(first.flatMap(\.line), 0)) }
    live.motorways = motorways
    guard let box else { return nil }
    let inTime = await withTaskGroup(of: Bool.self) { group in
        group.addTask { await live.refresh(box); return true }
        group.addTask { try? await Task.sleep(for: .seconds(15)); return false }
        let done = await group.next() ?? false
        group.cancelAll()
        return done
    }
    let events = live.events
    guard inTime else { return nil }
    let slowed = await offMain {
        let counting = events.filter { !liveFor([$0]).isEmpty }
        return first.contains { let index = RouteIndex.of($0.line); return counting.contains { index.covers($0.line, 0) } }
    }
    guard slowed else { return nil }
    let better = try await again(liveFor(events))
    return better.isEmpty ? nil : better
}
