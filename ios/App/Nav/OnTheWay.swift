// What lies between here and the destination, the twin of nav/OnTheWay.kt: places to stop at and what they cost.
import Foundation

/// A place beside the route: `m` metres from its start, `offM` away from it as the crow flies. `extraS` more seconds
/// for going there and back to the route; nil while no roads are at hand to tell.
struct Stop: Equatable, Sendable {
    var place: Place
    var m: Double
    var offM: Double
    var extraS: Double? = nil
}

/// Farther ahead nobody plans a stop, and the list would never end.
private let AHEAD_M = 40_000.0
private let BOX_M = 4_000.0
/// So far behind a place the way back to the route may end.
private let BACK_M = 5_000.0
/// Of more places than these, in a big town, only those nearest to the route are measured.
private let MEASURED = 100

/// Around the route, in metres, by how fast one can get there and back. What the detour costs says `timed`.
func beside(_ p: Profile) -> Double {
    switch p {
    case .car: 2000
    case .bike, .scooter: 350
    case .foot: 200
    }
}

/// Boxes that together cover the route from `fromM` on, `margin` metres wide on each side.
func boxesAhead(_ line: [LatLon], _ fromM: Double, margin: Double, aheadM: Double = AHEAD_M) -> [BBox] {
    let at = running(line)
    var out: [BBox] = []
    // The point before counts too: one may stand in the middle of a long straight piece.
    var start = max(at.lastIndex { $0 <= fromM } ?? 0, 0)
    for i in line.indices.dropFirst(start + 1) {
        let last = i == line.count - 1 || at[i] >= fromM + aheadM
        if last || at[i] - at[start] >= BOX_M {
            let part = line[start...i]
            let lat = part.map { $0[0] }, lon = part.map { $0[1] }
            let n = margin / 111_195
            let e = n / cos(lat[0] * .pi / 180)
            out.append(BBox(south: lat.min()! - n, west: lon.min()! - e, north: lat.max()! + n, east: lon.max()! + e))
            start = i
        }
        if last { break }
    }
    return out
}

/// Those of `places` close to the route and still ahead, in the order one passes them.
func stops(_ places: [Place], _ line: [LatLon], _ fromM: Double, within: Double, aheadM: Double = AHEAD_M) -> [Stop] {
    var seen = Set<String>()
    return places.filter { seen.insert($0.id).inserted }.compactMap { p in
        guard let near = nearest(line, p.at, from: fromM, to: fromM + aheadM), near.off <= within, near.m > fromM + 50 else { return nil }
        return Stop(place: p, m: near.m, offM: near.off)
    }.sorted { $0.m < $1.m }
}

/// The `n` that cost the least time, in the order one passes them. Those without a figure come after all with one, the nearest to the route first.
func best(_ stops: [Stop], _ n: Int) -> [Stop] {
    stops.sorted { ($0.extraS ?? .infinity, $0.offM) < ($1.extraS ?? .infinity, $1.offM) }.prefix(n).sorted { $0.m < $1.m }
}

/// The route around `stops` with those on each piece, cut where a stop of the trip (`vias`) lies ahead: coming back to the
/// route behind that one would look like time saved.
func pieces(_ line: [LatLon], _ vias: [LatLon], _ stops: [Stop], _ fromM: Double) -> [(road: [LatLon], stops: [Stop])] {
    guard let first = stops.map(\.m).min(), let last = stops.map(\.m).max() else { return [] }
    let at = running(line)
    let start = max(fromM, first - AHEAD_M), end = min(at[at.count - 1], last + BACK_M)
    var m = fromM
    var marks = [start]
    for v in vias {
        guard let near = nearest(line, v, from: m) else { continue }
        m = near.m
        if m > start && m < end { marks.append(m) }
    }
    marks.append(end)
    return zip(marks, marks.dropFirst()).map { a, b in (cut(line, at, a, b), stops.filter { $0.m >= a && ($0.m < b || b == end) }) }
        .filter { !$0.0.isEmpty && !$0.1.isEmpty }
}

/// The stops of the trip still ahead.
func openVias(_ s: Session) -> [LatLon] { remainingVias(s.route.line, s.via, s.state?.m ?? 0) }

/// `stops` with the time each costs. Where the roads are known, one without a way there and back is left out.
private func timed(_ core: Core, _ set: Settings, _ s: GuideState, _ stops: [Stop]) async -> [Stop] {
    let profile = s.session.profile
    var silent = false
    var out: [Stop] = []
    for (road, here) in pieces(s.session.route.line, openVias(s.session), stops, s.view?.state.m ?? 0) {
        var extra: [Double?]? = nil
        if !silent {
            do {
                extra = try await core.detours(
                    DetoursReq(profile: profile, time: Int(Date().timeIntervalSince1970), line: road, at: here.map(\.place.at),
                               live: liveFor(s.traffic), avoid: set.avoiding(profile)),
                    online: set.onlineMap, country: s.session.to?.countryCode ?? "")
            } catch {
                // No roads from the net in time: the next piece would only wait once more.
                silent = (error as? CoreError)?.err == .roads
            }
        }
        guard let extra else {
            out += here
            continue
        }
        for (stop, seconds) in zip(here, extra) where seconds != nil {
            out.append(Stop(place: stop.place, m: stop.m, offM: stop.offM, extraS: seconds))
        }
    }
    return out
}

private func middle(_ b: BBox) -> LatLon { [(b.south + b.north) / 2, (b.west + b.east) / 2] }

extension Hit {
    /// Found by words, a hit has no id of the map: name and point stand in.
    func place(_ kind: String? = nil) -> Place { Place(id: id ?? "\(name) \(at)", name: name, kind: kind ?? self.kind, area: area, at: at) }
}

/// `hits` without those that only sound like `q`, as "La Sella" does for "Shell". Are they the most and all of one kind,
/// the word meant that kind: "gasolinera" is any filling station, not just the few called so.
func meant(_ q: String, _ hits: [Hit]) -> [Hit] {
    let named = hits.filter { covers(q, $0) }, rest = hits.filter { !covers(q, $0) }
    return named.isEmpty || rest.count > named.count && rest.allSatisfy { $0.kind == rest[0].kind } ? hits : named
}

/// The `n` places on the way that cost the least time: of the kinds `cats`, or found by the words `q`. Every box is one
/// question to the core; the answer is the same as for one large box, but near the route. Where no region lies, the web is
/// asked. nil: nothing was found, and not all of the way could be searched.
func along(_ core: Core, _ set: Settings, _ s: GuideState, cats: [String], q: String = "", _ n: Int,
           fetch: @escaping Fetch = { try await get($0) }) async -> [Stop]? {
    let line = s.session.route.line
    let from = s.view?.state.m ?? 0
    let run = running(line)
    // Only what lies ahead: a long trip has a hundred thousand points.
    let road = cut(line, run, from, min(run.last ?? 0, from + AHEAD_M))
    let margin = beside(s.session.profile)
    let regions = (try? core.regions()) ?? []
    let boxes = boxesAhead(road, 0, margin: margin)
    let open = boxes.filter { b in !regions.contains { $0.covers(middle(b)) } }
    var found: [Place] = []
    var hits: [Hit] = []
    for b in boxes where !open.contains(b) {
        if q.isEmpty {
            for c in cats {
                found += (try? await core.places(PlacesReq(at: middle(b), cat: c, limit: 60, bbox: [b.south, b.west, b.north, b.east]))) ?? []
            }
        } else {
            hits += ((try? await core.search(SearchReq(q: q, near: middle(b), limit: 50))) ?? [])
                .filter { !$0.partial && (b.south...b.north).contains($0.at[0]) && (b.west...b.east).contains($0.at[1]) }
        }
    }
    found += meant(q, hits).map { $0.place() }
    var web: [Place] = []
    var whole = open.isEmpty
    if !open.isEmpty && set.onlineSearch { (web, whole) = await alongOnline(open, cats, q, fetch) }
    let near = stops(found + web, road, 0, within: margin).sorted { $0.offM < $1.offM }.prefix(MEASURED).map { stop in
        Stop(place: stop.place, m: stop.m + from, offM: stop.offM)
    }
    let out = best(await timed(core, set, s, near), n)
    return out.isEmpty && !whole ? nil : out
}

/// The most hits asked for by words.
private let NAMED_MOST = 30

/// Whether the answer `hits` to a question around `at` holds all there is within `NEAR_KM`. One cut off at `most` does not:
/// in a big town fifty restaurants lie within a kilometre of the rounded point, and the route passes farther away.
func complete(_ hits: [Hit], _ at: LatLon, _ most: Int) -> Bool {
    hits.count < most || hits.contains { meters(at, $0.at) > Double(NEAR_KM) * 1_000 }
}

/// The same for `boxes` outside the regions, around three points of them, and whether that is all there is: not where an
/// answer is missing or not `complete`.
private func alongOnline(_ boxes: [BBox], _ cats: [String], _ q: String, _ fetch: @escaping Fetch) async -> (places: [Place], whole: Bool) {
    var points: [LatLon] = []
    for i in [1, 3, 5] {
        let at = coarse(middle(boxes[boxes.count * i / 6]))
        if !points.contains(at) { points.append(at) }
    }
    let lang = appLanguage
    let most = q.isEmpty ? NEAR_MOST : NAMED_MOST
    let urls: [(url: String, at: LatLon, kind: String?)] = points.flatMap { at -> [(url: String, at: LatLon, kind: String?)] in
        if !q.isEmpty { return [(photonUrl(q, at, lang, limit: most), at, nil)] }
        return cats.compactMap { c in
            photonTag(c).map { (photonNear(at, tag: $0, lang), at, String(c.prefix { $0 != "=" })) }
        }
    }
    return await withTaskGroup(of: (places: [Place], whole: Bool)?.self) { group in
        for (url, at, kind) in urls {
            group.addTask {
                guard let bytes = try? await fetch(url) else { return nil }
                let hits = parsePhoton(bytes)
                return ((kind == nil ? meant(q, hits) : hits).map { $0.place(kind) }, complete(hits, at, most))
            }
        }
        var all: [Place] = []
        var whole = !urls.isEmpty
        for await answer in group {
            all += answer?.places ?? []
            if answer?.whole != true { whole = false }
        }
        return (all, whole)
    }
}

/// `stop` among the stops still ahead, in the order the route passes them. The core takes ten; the new one is always among them.
func withStop(_ line: [LatLon], _ vias: [LatLon], _ stop: LatLon, _ fromM: Double) -> [LatLon] {
    (vias.filter { $0 != stop }.prefix(9) + [stop]).map { ($0, nearest(line, $0, from: fromM)?.m ?? 0) }.sorted { $0.1 < $1.1 }.map(\.0)
}
