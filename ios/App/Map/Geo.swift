// Geometry on routes and the GeoJSON the map reads, the twin of map/Geo.kt.
import Foundation

/// A north-up camera for the part of the map left between the controls.
/// MapLibre uses a 512-point world at zoom zero. Offset the centre in
/// projected space so the sheet can cover more than half of the screen.
func routeCamera(_ points: [LatLon], bounds: CGRect, visible: CGRect) -> (center: LatLon, zoom: Double)? {
    guard !points.isEmpty, visible.width > 0, visible.height > 0 else { return nil }
    var west = 1.0, east = 0.0, north = 1.0, south = 0.0
    for p in points {
        let x = (p[1] + 180) / 360
        let y = (1 - asinh(tan(min(85, max(-85, p[0])) * .pi / 180)) / .pi) / 2
        west = min(west, x)
        east = max(east, x)
        north = min(north, y)
        south = max(south, y)
    }
    let scale = min(Double(visible.width) / max(east - west, 1e-10), Double(visible.height) / max(south - north, 1e-10))
    let zoom = min(18, max(1.5, log2(scale / 512)))
    let world = 512 * exp2(zoom)
    let x = (west + east) / 2 + Double(bounds.midX - visible.midX) / world
    let y = (north + south) / 2 + Double(bounds.midY - visible.midY) / world
    return ([atan(sinh(.pi * (1 - 2 * y))) * 180 / .pi, x * 360 - 180], zoom)
}

/// Metres; for the short distances on a route the flat approximation is enough.
func meters(_ a: LatLon, _ b: LatLon) -> Double {
    hypot(a[0] - b[0], (a[1] - b[1]) * cos((a[0] + b[0]) / 2 * .pi / 180)) * 111_195
}

/// Running metres per point of the line.
func running(_ line: [LatLon]) -> [Double] {
    var at = [Double](repeating: 0, count: line.count)
    for i in line.indices.dropFirst() { at[i] = at[i - 1] + meters(line[i - 1], line[i]) }
    return at
}

/// The first index whose metres are `beyond`, or the count. The marks only ever rise, so a few looks do: a long route has
/// tens of thousands.
private func first(_ at: [Double], _ beyond: (Double) -> Bool) -> Int {
    var lo = 0, hi = at.count
    while lo < hi {
        let mid = (lo + hi) / 2
        if beyond(at[mid]) { hi = mid } else { lo = mid + 1 }
    }
    return lo
}

/// Needs a line of two points or more.
func pointAt(_ line: [LatLon], _ at: [Double], _ m: Double) -> LatLon {
    let i = min(max(first(at) { $0 > m } - 1, 0), line.count - 2)
    let len = at[i + 1] - at[i]
    let t = len > 0 ? min(max((m - at[i]) / len, 0), 1) : 0
    return [line[i][0] + (line[i + 1][0] - line[i][0]) * t, line[i][1] + (line[i + 1][1] - line[i][1]) * t]
}

/// A point on a line: `m` metres from its start, `off` metres away from what was asked.
struct Near: Equatable {
    let m: Double
    let off: Double
    let at: LatLon
}

/// The point of `line` nearest to `p` between `from` and `to` metres; between the points too, shared lines are sparse.
func nearest(_ line: [LatLon], _ p: LatLon, from: Double = 0, to: Double = .greatestFiniteMagnitude) -> Near? {
    if line.count < 2 { return line.first.map { Near(m: 0, off: meters(p, $0), at: $0) } }
    let at = running(line)
    let lo = min(max(from, 0), at[at.count - 1])
    let hi = min(max(to, lo), at[at.count - 1])
    let k = cos(p[0] * .pi / 180)
    var best: Near? = nil
    for i in 1..<line.count {
        if at[i] < lo || at[i - 1] > hi { continue }
        let ax = (line[i - 1][1] - p[1]) * k
        let ay = line[i - 1][0] - p[0]
        let dx = (line[i][1] - line[i - 1][1]) * k
        let dy = line[i][0] - line[i - 1][0]
        let sq = dx * dx + dy * dy
        let f = sq > 0 ? min(max(-(ax * dx + ay * dy) / sq, 0), 1) : 0
        let m = min(max(at[i - 1] + f * (at[i] - at[i - 1]), lo), hi)
        let len = at[i] - at[i - 1]
        let t = len > 0 ? (m - at[i - 1]) / len : 0
        let lat = line[i - 1][0] + dy * t
        // Too far north or south alone: spares the cosine and a new array for nearly all of a long line.
        if let best, abs(p[0] - lat) * 111_195 >= best.off { continue }
        let q = [lat, line[i - 1][1] + (line[i][1] - line[i - 1][1]) * t]
        let off = meters(p, q)
        if best == nil || off < best!.off { best = Near(m: m, off: off, at: q) }
    }
    return best
}

/// The piece between two metre marks.
func cut(_ line: [LatLon], _ at: [Double], _ from: Double, _ to: Double) -> [LatLon] {
    if line.count < 2 || to <= from { return [] }
    return [pointAt(line, at, from)] + line[first(at) { $0 > from }..<first(at) { $0 >= to }] + [pointAt(line, at, to)]
}

/// `n` points of a longer line, both ends among them: enough for a small picture or a rough figure.
func thinned(_ line: [LatLon], _ n: Int) -> [LatLon] {
    line.count <= n ? line : (0..<n).map { line[$0 * (line.count - 1) / (n - 1)] }
}

/// A route on the map. `from`/`to` in metres: before it is walked already, after it not drawn yet.
struct MapRoute: Equatable {
    var route: Route
    var selected: Bool
    var from: Double = 0
    var to: Double = .greatestFiniteMagnitude
    var push = false
}

/// A route for a small picture: few points, the stretches still told apart, and nothing else that lies along it.
func sketch(_ route: Route) -> Route {
    let n = 300, last = route.line.count - 1
    if last < n { return route }
    var out = route
    out.line = thinned(route.line, n)
    out.segs = []
    for s in route.segs where (0...last).contains(s.i) {
        var seg = s
        seg.i = (s.i * (n - 1) + last - 1) / last
        // Shorter than what is left between two points.
        if out.segs.last?.i == seg.i { out.segs.removeLast() }
        out.segs.append(seg)
    }
    out.pois = []
    out.steps = []
    return out
}

/// How far along to draw a route of `lenM` metres as done, `m` metres from its start. Each step writes the whole route anew:
/// twenty metres are not worth that. A long route, which takes longest to write, gets wider steps, though never more than
/// fifty: in guidance it is seen from just as close.
func drawnFrom(_ m: Double, _ lenM: Double) -> Double {
    let step = min(max(20, lenM / 10_000), 50)
    return (m / step).rounded(.down) * step
}

/// The stretches that have to be pushed, each as its own line.
func pushLines(_ route: Route) -> [[LatLon]] {
    route.segs.indices.compactMap { n -> [LatLon]? in
        let s = route.segs[n]
        let end = n + 1 < route.segs.count ? route.segs[n + 1].i : route.line.count - 1
        guard s.push, s.i >= 0, s.i <= end, end < route.line.count else { return nil }
        return Array(route.line[s.i...end])
    }
}

func geoFeature(_ type: String, _ coordinates: Any, _ properties: [String: Any]) -> [String: Any] {
    ["type": "Feature", "properties": properties, "geometry": ["type": type, "coordinates": coordinates]]
}

private func lineFeature(_ line: [LatLon], _ properties: [String: Any]) -> [String: Any]? {
    line.count < 2 ? nil : geoFeature("LineString", line.map { [$0[1], $0[0]] }, properties)
}

func collection(_ features: [[String: Any]]) -> Data {
    (try? JSONSerialization.data(withJSONObject: ["type": "FeatureCollection", "features": features] as [String: Any])) ?? Data()
}

/// The routes as the style reads them: the others as thin lines, the chosen one by section.
func routesJson(_ routes: [MapRoute]) -> Data {
    var features: [[String: Any]] = []
    // The chosen one last, so that it lies on top.
    for r in routes.filter({ !$0.selected }) + routes.filter({ $0.selected }) {
        let line = r.route.line
        if line.count < 2 { continue }
        let at = running(line)
        let end = min(at[at.count - 1], r.to)
        if !r.selected {
            if let f = lineFeature(cut(line, at, 0, end), ["role": "other"]) { features.append(f) }
            continue
        }
        for (n, s) in r.route.segs.enumerated() {
            let next = n + 1 < r.route.segs.count ? r.route.segs[n + 1].i : line.count - 1
            guard s.i >= 0, s.i < line.count, next >= 0, next < line.count else { continue }
            let a = max(at[s.i], r.from)
            let b = min(at[next], end)
            if let f = lineFeature(cut(line, at, a, b), ["role": "main", "b": s.beauty]) { features.append(f) }
        }
        if r.from > 0, let f = lineFeature(cut(line, at, 0, r.from), ["role": "done"]) { features.append(f) }
        if r.push { features += pushLines(r.route).compactMap { lineFeature($0, ["role": "push"]) } }
    }
    return collection(features)
}

/// `pin` stands with its tip on the point, `poi` lies centred and carries a name.
struct Mark: Equatable {
    var at: LatLon
    var icon: String
    var name = ""
    var pin = false
}

func marksJson(_ marks: [Mark]) -> Data {
    collection(marks.map { geoFeature("Point", [$0.at[1], $0.at[0]], ["role": $0.pin ? "pin" : "poi", "icon": $0.icon, "name": $0.name]) })
}

/// Map picture of the chosen vehicle.
let vehicleImageName = "vehicle"

/// The own position. `vehicle`: being driven, so the chosen vehicle stands for it once there is a heading.
struct Me: Equatable {
    var at: LatLon
    var acc: Double
    var bearing: Double?
    var vehicle = false

    /// On the way to `to`, `t` from 0 to 1; the bearing turns the short way round.
    func toward(_ to: Me, _ t: Double) -> Me {
        var out = to
        out.at = [at[0] + (to.at[0] - at[0]) * t, at[1] + (to.at[1] - at[1]) * t]
        if let a = bearing, let b = to.bearing {
            let turn = (b - a + 540).truncatingRemainder(dividingBy: 360) - 180
            out.bearing = (a + turn * t + 360).truncatingRemainder(dividingBy: 360)
        }
        return out
    }
}

func meJson(_ me: Me?) -> Data {
    guard let me else { return collection([]) }
    let lat = me.at[0], lon = me.at[1]
    var features: [[String: Any]] = []
    if me.acc > 12 {
        let ring = (0...40).map { i -> [Double] in
            let a = Double(i) * .pi / 20
            return [lon + me.acc * sin(a) / (111_195 * cos(lat * .pi / 180)), lat + me.acc * cos(a) / 111_195]
        }
        features.append(geoFeature("Polygon", [ring], [:]))
    }
    let icon = me.bearing == nil ? "me" : me.vehicle ? vehicleImageName : "me-dir"
    features.append(geoFeature("Point", [lon, lat], ["icon": icon, "bearing": me.bearing ?? 0]))
    return collection(features)
}

/// Is `p` inside the ring? A ray to the east, an odd number of crossings = inside.
func inside(_ ring: [LatLon], _ p: LatLon) -> Bool {
    var odd = false
    for i in ring.indices {
        let a = ring[i], b = ring[(i + 1) % ring.count]
        if (a[0] > p[0]) != (b[0] > p[0]) && p[1] < a[1] + (b[1] - a[1]) * (p[0] - a[0]) / (b[0] - a[0]) { odd.toggle() }
    }
    return odd
}

/// Centre of area of a building; for an area without extent the mean. The ring is not empty.
func centroid(_ ring: [LatLon]) -> LatLon {
    // Counted around the first point, else the rounding eats the small area.
    let o = ring[0]
    var area = 0.0, lat = 0.0, lon = 0.0
    for i in ring.indices {
        let a = ring[i], b = ring[(i + 1) % ring.count]
        let cross = (a[1] - o[1]) * (b[0] - o[0]) - (b[1] - o[1]) * (a[0] - o[0])
        area += cross
        lat += (a[0] - o[0] + b[0] - o[0]) * cross
        lon += (a[1] - o[1] + b[1] - o[1]) * cross
    }
    if abs(area) < 1e-14 {
        return [ring.reduce(0) { $0 + $1[0] } / Double(ring.count), ring.reduce(0) { $0 + $1[1] } / Double(ring.count)]
    }
    return [o[0] + lat / (3 * area), o[1] + lon / (3 * area)]
}

/// The outline of the chosen building for the map; nothing below three points.
func polygonJson(_ ring: [LatLon]) -> Data {
    collection(ring.count < 3 ? [] : [geoFeature("Polygon", [(ring + [ring[0]]).map { [$0[1], $0[0]] }], [:])])
}

/// The stops still ahead at metre `atM` of the line; they are visited in order.
func remainingVias(_ line: [LatLon], _ vias: [LatLon], _ atM: Double) -> [LatLon] {
    if vias.isEmpty { return vias }
    let run = running(line)
    var from = 0
    return vias.filter { v in
        guard let i = (from..<max(from, line.count)).min(by: { meters(line[$0], v) < meters(line[$1], v) }) else { return true }
        from = i
        return run[i] > atM
    }
}
