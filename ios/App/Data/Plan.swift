// What is planned, `Plan` of ui/AppModel.kt and the changes one can make to it.
import Foundation

enum PlanStatus: Equatable { case locating, loading, ready, failed }

enum LocationAsk: Equatable { case none, request, waiting, denied }

/// A way to a destination or, with `roundMin`, a round trip.
struct Plan: Equatable {
    var to: Hit? = nil
    /// nil = the own position.
    var from: Hit? = nil
    var roundMin: Int? = nil
    /// Wanted arrival in Unix seconds.
    var arriveBy: Int? = nil
    var status = PlanStatus.locating
    var routes: [Route] = []
    var picked = 0
    /// When failed; nil = no position.
    var err: Err? = nil
    /// Likes for this planning only, such as from a wish in words.
    var likes: Set<Like> = []
    /// Round trip: another number, other suggestions.
    var seed = 0
    /// Stops in this order; without a destination the way leads over them back to the start.
    var via: [Hit] = []
    /// Numbers in `via` to which no way leads.
    var skipped: [Int] = []
    /// A route received in a link, with the profile it was made for: shown as it is and never recalculated.
    var received: Profile? = nil
    /// While roads load from the net: 0 to 1, or `RoadPlanner.computing` once they are there.
    var progress: Double? = nil

    var roadCountry: String { from?.countryCode ?? to?.countryCode ?? "" }

    var route: Route? { routes.indices.contains(picked) ? routes[picked] : nil }

    private func changed(_ change: (inout Plan) -> Void) -> Plan {
        var p = self
        change(&p)
        return p
    }

    func otherRound() -> Plan { changed { $0.seed += 1 } }
    /// Another duration keeps the start and what was chosen for this trip.
    func round(for min: Int) -> Plan { changed { $0.roundMin = min; $0.seed = 0 } }
    func toggling(_ like: Like) -> Plan { changed { $0.likes.formSymmetricDifference([like]); $0.seed = 0 } }
    func dropping(via i: Int) -> Plan { changed { p in p.via = p.via.enumerated().filter { $0.offset != i }.map(\.element) } }
    func starting(from hit: Hit?) -> Plan { changed { $0.from = hit } }
    func arriving(by unix: Int?) -> Plan { changed { $0.arriveBy = unix } }

    /// A wish about the planned way: what it adds counts for this trip; new stops replace the old ones.
    func wished(likes added: Set<Like>, via stops: [Hit], minutes: Int?, now: Int) -> Plan {
        changed { p in
            p.likes.formUnion(added)
            if p.roundMin != nil {
                p.roundMin = minutes ?? p.roundMin
                p.seed = 0
            } else {
                if !stops.isEmpty { p.via = stops }
                if let minutes { p.arriveBy = now + minutes * 60 }
            }
        }
    }

    private func taste(_ settings: Settings) -> [Float] {
        var s = settings
        s.likes.formUnion(likes)
        return s.taste
    }

    func routeRequest(from: LatLon, settings s: Settings, now: Int) -> RouteReq {
        RouteReq(from: from, to: to?.at ?? from, profile: s.profile, taste: taste(s), time: now,
                 maxS: arriveBy.map { max(Double($0 - now), 0) }, via: via.map(\.at), avoid: s.avoiding(s.profile))
    }

    func roundRequest(from: LatLon, settings s: Settings, now: Int) -> RoundReq {
        RoundReq(from: from, profile: s.profile, taste: taste(s), time: now, durS: Double(roundMin ?? 30) * 60,
                 seed: seed, avoid: s.avoiding(s.profile))
    }
}
