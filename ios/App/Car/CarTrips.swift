// What the car screens need before guidance, the twin of car/CarTrips.kt, and the rows car/CarScreens.kt lists.
import Foundation

/// Position, search, planning. Throws `CoreError`.
@MainActor protocol CarTrips {
    func here() async -> LatLon?
    func search(_ q: String) async throws -> [Hit]
    /// Without `to` a round trip of `roundMin` minutes.
    func routes(from: LatLon, to: Hit?, roundMin: Int?) async throws -> [Route]
    /// Web hits where the own maps lack something; empty if switched off.
    func online(_ q: String, _ local: [Hit]) async -> Web
}

@MainActor struct AppTrips: CarTrips {
    let core: Core
    let store: Store
    let live: (any LiveFeed)?
    /// A fresh position, and the last known one.
    let position: @MainActor () async -> LatLon?
    let last: @MainActor () -> LatLon?

    func here() async -> LatLon? { await position() }

    func search(_ q: String) async throws -> [Hit] {
        try await core.search(SearchReq(q: q, near: last(), limit: 6)).map { $0.named() }
    }

    func online(_ q: String, _ local: [Hit]) async -> Web {
        if !store.settings.onlineSearch || !wantsOnline(q, local) { return Web(q: q) }
        // As on the phone: the text only leaves once typing rests.
        do { try await Task.sleep(for: .milliseconds(450)) } catch { return Web(q: q) }
        return await askOnline(q, last(), appLanguage, local)
    }

    /// At most `n` places on the way, of a kind or found by words, see `along`.
    func along(_ s: GuideState, _ kind: Category?, _ q: String, _ n: Int) async -> [Stop]? {
        await Longcut.along(core, store.settings, s, cats: kind?.cats ?? [], q: q, n)
    }

    func routes(from: LatLon, to: Hit?, roundMin: Int?) async throws -> [Route] {
        let first = try await ask(from, to, roundMin, [])
        // As on the phone: once more with the traffic along the ways found; the first ones stay if that brings nothing.
        // shortcut: the car shows them only afterwards (the sources get 15 s); show the first at once if that is too long a wait.
        let better = try? await withTraffic(live, store.settings, .car, first) { try await ask(from, to, roundMin, $0) }
        return better ?? first
    }

    private func ask(_ from: LatLon, _ to: Hit?, _ roundMin: Int?, _ jams: [Live]) async throws -> [Route] {
        let s = store.settings
        let now = unixMs() / 1000
        let avoid = s.avoiding(.car)
        guard let to else {
            return try await core.round(RoundReq(from: from, profile: .car, taste: s.taste, time: now,
                                                 durS: Double(roundMin ?? 30) * 60, live: jams, avoid: avoid), online: s.onlineMap).routes
        }
        return try await core.route(RouteReq(from: from, to: to.at, profile: .car, taste: s.taste, time: now, live: jams,
                                             avoid: avoid), online: s.onlineMap, country: to.countryCode ?? "").routes
    }
}

/// What has to happen on the phone before the car can do anything; nil = nothing.
func carBlock(precise: Bool, region: Bool) -> String? {
    if !precise { return "\(text("home_ask")) \(text("car_phone_safe"))" }
    if !region { return "\(text("home_no_region")) \(text("car_phone_safe"))" }
    return nil
}

struct CarRow: Equatable {
    var title: String
    var detail: String? = nil
    var icon: String? = nil
    /// The destination, or else a round trip of `roundMin` minutes.
    var hit: Hit? = nil
    var roundMin: Int? = nil
}

struct CarSection: Equatable {
    var header: String
    var rows: [CarRow]
}

/// Saved places, recent destinations and round trips. The car shows few rows; saved ones and rounds always stay in.
@MainActor func carHome(_ store: Store, limit: Int) -> [CarSection] {
    let place = { (h: Hit) -> CarRow in
        CarRow(title: h.named().name, detail: h.area.trimmingCharacters(in: .whitespaces).isEmpty ? nil : h.area, hit: h)
    }
    var saved = Spot.allCases.compactMap { spot in
        store.spots[spot].map { CarRow(title: text(spot.label), detail: $0.named().name, icon: spot.icon, hit: $0) }
    }
    saved += store.favourites.map(place)
    saved = Array(saved.prefix(max(limit - ROUND_MINUTES.count, 0)))
    let recents = store.recents().prefix(max(limit - ROUND_MINUTES.count - saved.count, 0)).map(place)
    var sections: [CarSection] = []
    if !saved.isEmpty { sections.append(CarSection(header: text("car_saved"), rows: saved)) }
    if !recents.isEmpty { sections.append(CarSection(header: text("search_recents"), rows: recents)) }
    sections.append(CarSection(header: text("home_round"),
                               rows: ROUND_MINUTES.map { CarRow(title: text("home_minutes", $0), roundMin: $0) }))
    return sections
}

/// Empty field: saved places and recents. Typed: "home" or an own name finds the saved place, then the hits in the phone's order.
@MainActor func carFound(_ q: String, _ store: Store, hits: [Hit], web: Web, limit: Int) -> [CarRow] {
    var found: [(Hit, String?)]
    if q.trimmingCharacters(in: .whitespaces).isEmpty {
        let saved = Spot.allCases.compactMap { store.spots[$0] } + store.favourites + store.recents()
        found = saved.map { ($0, nil) }
    } else {
        var names: [Spot: String] = [:]
        for spot in Spot.allCases { names[spot] = "\(text(spot.label)) \(text(spot.words))" }
        let own = matchSpots(q, names).compactMap { store.spots[$0] } + matchFavourites(q, store.favourites)
        found = own.map { ($0, nil) }
        found += ranked(q, hits, web).map { ($0.0, $0.1?.title) }
    }
    var seen = Set<LatLon>()
    let unique = found.filter { seen.insert($0.0.at).inserted }
    return unique.prefix(limit).map { stored, source in
        let hit = stored.named()
        let detail = [hit.area, source ?? ""].filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.joined(separator: ", ")
        return CarRow(title: hit.name, detail: detail.isEmpty ? nil : detail, hit: hit)
    }
}

/// Places on the way at metre `m` of the route, with what each costs.
func carStops(_ found: [Stop], _ m: Double) -> [CarRow] {
    found.map { CarRow(title: $0.place.title, detail: stopLines($0, m).joined(separator: ", "), icon: placeIcon($0.place.kind)) }
}

/// The key of what went wrong.
struct CarFail: Error, Equatable {
    var key: String
}

/// The ways to `to`, scenic first; without `to` round trips.
@MainActor func carRoutes(_ trips: any CarTrips, to: Hit?, roundMin: Int?) async -> Result<[Route], CarFail> {
    guard let from = await trips.here() else { return .failure(CarFail(key: "route_no_location")) }
    do {
        let order: [Kind] = [.scenic, .balanced, .direct, .round]
        let found = try await trips.routes(from: from, to: to, roundMin: roundMin)
            .sorted { (order.firstIndex(of: $0.kind) ?? 0) < (order.firstIndex(of: $1.kind) ?? 0) }
        if found.isEmpty { return .failure(CarFail(key: to == nil ? "route_err_round" : "err_no_route")) }
        return .success(found)
    } catch {
        return .failure(CarFail(key: ((error as? CoreError)?.err ?? .internal).textKey))
    }
}

struct CarChoice: Equatable {
    var title: String
    var detail: String
    /// The time on top of the direct way; nil for it and for round trips.
    var extra: String? = nil
}

func carChoices(_ routes: [Route], to: Hit?) -> [CarChoice] {
    let base = (routes.first { $0.kind == .direct } ?? routes.min { $0.durS < $1.durS })?.durS ?? 0
    return routes.map { r in
        var choice = CarChoice(title: text(r.kind.label), detail: "\(minutes(r.durS)), \(distance(r.lenM))")
        if to != nil && r.kind != .direct {
            let extra = Int(((r.durS - base) / 60).rounded())
            choice.extra = extra <= 0 ? text("route_same") : text("route_extra", minutes(Double(extra * 60)))
        }
        return choice
    }
}

/// The one shared guidance, started in the car. False: it did not start.
@MainActor func carStart(_ guide: Guide, _ route: Route, to: Hit?) -> Bool {
    // A running guidance is closed first, so that it stays in the look back.
    if guide.state != nil { guide.stop() }
    // In the car it is a car, whatever the phone was last set to: rerouting, cameras and traffic depend on it.
    guide.start(Session(route: route, profile: .car, to: to, started: unixMs()))
    return guide.state != nil
}
