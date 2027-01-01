// The shapes of core/src/api.rs, the twin of core/Api.kt.
// Keys are snake_case on the wire; the coders in Core.swift convert them.
import Foundation

/// Latitude and longitude in degrees.
typealias LatLon = [Double]

// MARK: - Defaults

/// A type whose empty value is the default of a field.
protocol Blank: Codable, Equatable { init() }
extension Bool: Blank {}
extension Int: Blank {}
extension Double: Blank {}
extension String: Blank {}
extension Array: Blank where Element: Codable & Equatable {}
extension Set: Blank where Element: Codable & Hashable {}

/// A field with a default: the core and older saved files may leave it out.
@propertyWrapper struct Or<T: Blank & Sendable>: Codable, Sendable, Equatable {
    var wrappedValue: T
    init(wrappedValue: T) { self.wrappedValue = wrappedValue }
    init(from decoder: Decoder) throws { wrappedValue = try decoder.singleValueContainer().decode(T.self) }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        try c.encode(wrappedValue)
    }
}

extension Or: Hashable where T: Hashable {}

extension KeyedDecodingContainer {
    func decode<T: Blank & Sendable>(_ type: Or<T>.Type, forKey key: Key) throws -> Or<T> {
        Or(wrappedValue: try decodeIfPresent(T.self, forKey: key) ?? T())
    }

    /// Keeps the value when the key is missing or cannot be read: one broken field never loses the rest.
    func read<T: Decodable>(_ key: Key, into value: inout T) {
        if let found = try? decodeIfPresent(T.self, forKey: key) { value = found }
    }
}

// MARK: - Requests and answers

enum Profile: String, Codable, CaseIterable, Sendable { case foot, bike, scooter, car }
enum Kind: String, Codable, Sendable { case scenic, balanced, direct, round }

/// Index of the features in `Seg.f` and in the taste, as `format::feat`.
enum Feat {
    static let sea = 0, water = 1, green = 2, forest = 3, historic = 4, view = 5
    static let quiet = 6, treeShade = 7, canyon = 8, lively = 9, remote = 10, ugly = 11
    static let count = 12
}

/// Roads to stay off.
enum Avoid: String, Codable, CaseIterable, Sendable {
    case toll, motorway, ferry, unpaved, stairs
    func fits(_ profile: Profile) -> Bool { profile == .car ? self != .stairs : self != .toll && self != .motorway }
}

struct RouteReq: Encodable, Sendable {
    var from: LatLon
    var to: LatLon
    var profile: Profile
    var taste: [Float]
    var time: Int
    var maxS: Double? = nil
    var only: Kind? = nil
    var heading: Double? = nil
    /// Current traffic, only affects cars.
    var live: [Live] = []
    /// Stops in this order, at most 10.
    var via: [LatLon] = []
    var avoid: [Avoid] = []
    /// Offset of local time to UTC, filled in by `Core`: opening hours of gates and parks count with it.
    var tzS: Int? = nil
}

/// What going to each of `at` and back costs beside driving on along `line`.
struct DetoursReq: Encodable, Sendable {
    var profile: Profile
    var time: Int
    /// The route from here on, uncut points.
    var line: [LatLon]
    /// At most 200.
    var at: [LatLon]
    var live: [Live] = []
    var avoid: [Avoid] = []
    /// As in `RouteReq`.
    var tzS: Int? = nil
}

/// Jam or closure as a line in the direction of travel.
struct Live: Codable, Sendable, Equatable {
    var line: [LatLon]
    @Or var closed = false
    @Or var delayS = 0.0
    /// Counts when a way is chosen, never as time.
    @Or var weightS = 0.0
}

/// A whole trip as it travels in a link. Its segments carry no scenery features.
struct SharedTrip: Codable, Sendable, Equatable {
    var route: Route
    var profile: Profile
    @Or var title = ""
}

/// Without `fromM`/`toM` the whole route.
struct ShareReq: Encodable, Sendable, Equatable {
    var route: Route
    var profile: Profile
    var title = ""
    var fromM: Double? = nil
    var toM: Double? = nil
}

struct Code: Codable, Sendable { var code: String }

/// Of the route only the line counts.
struct Line: Codable, Sendable { var line: [LatLon] }

struct CameraReq: Encodable, Sendable {
    var bbox: [Double]? = nil
    var route: Line? = nil
}

enum CameraType: String, Blank {
    case fixed, redLight = "red_light", section
    init() { self = .fixed }
}

/// `kmh` 0 = unknown, `m` from the start only for requests with a route.
struct Camera: Codable, Sendable, Equatable {
    var at: LatLon
    @Or var kmh = 0
    @Or var kind = CameraType.fixed
    var dir: Int? = nil
    var m: Double? = nil
}

/// `kmh` 255 = no limit, 0 = not given.
struct Speed: Codable, Sendable, Equatable {
    var m: Double
    var kmh: Int
    @Or var assumed = false
}

struct RoundReq: Encodable, Sendable {
    var from: LatLon
    var profile: Profile
    var taste: [Float]
    var time: Int
    var durS: Double
    var seed = 0
    var live: [Live] = []
    var avoid: [Avoid] = []
    /// As in `RouteReq`.
    var tzS: Int? = nil
}

// `nav_start` sends a route back to the core, so every field is kept.
struct Route: Codable, Sendable, Equatable {
    var kind: Kind
    var durS: Double
    var lenM: Double
    var upM: Double
    var downM: Double
    var beauty: Double
    var line: [LatLon]
    var segs: [Seg]
    @Or var why = [Why]()
    @Or var pois = [RoutePoi]()
    @Or var steps = [Step]()
    @Or var warn = [Warn]()
}

struct Seg: Codable, Sendable, Equatable {
    var i: Int
    var beauty: Int
    var lenM: Double
    var durS: Double
    @Or var push = false
    @Or var steps = false
    var f: [Int]
    /// Part of `durS` that is traffic as known when planning.
    @Or var jamS = 0.0
}

struct Why: Codable, Sendable, Equatable {
    var k: String
    var m: Double
}

struct RoutePoi: Codable, Sendable, Equatable {
    var at: LatLon
    var m: Double
    var offM: Double
    var kind: String
    var name: String
    var rank: Int
}

enum Turn: String, Codable, Sendable {
    case depart, straight, left, right, roundabout, push, ride, ferry, arrive
    case slightLeft = "slight_left", sharpLeft = "sharp_left"
    case slightRight = "slight_right", sharpRight = "sharp_right"
    case uTurn = "u_turn", stepsUp = "steps_up", stepsDown = "steps_down"
}

struct Step: Codable, Sendable, Equatable {
    var i: Int
    var m: Double
    var turn: Turn
    @Or var name = ""
    @Or var `class` = 0
    @Or var exit = 0
    /// Roundabout: degrees driven around it, 90 = right, 180 = straight on, 270 = left; 0 = not known.
    @Or var angle = 0
    /// Metres from the entry of the roundabout to its exit.
    @Or var ringM = 0.0
    /// Number of the motorway exit; only for cars.
    var exitRef: String? = nil
    /// Signpost, else empty.
    @Or var destination = ""
    /// Cars only: speed limits up to the next step.
    @Or var speeds = [Speed]()
}

enum Warn: String, Codable, Sendable {
    case danger, dark, stairs, push, ferry, mountain, late, closed
    case farSnap = "far_snap"
    /// Instead of `dark` when it rests on ways without a `lit` tag.
    case darkEstimated = "dark_estimated"
}

struct Routes: Codable, Sendable {
    var routes: [Route]
    @Or var gap = 0.0
    @Or var ms = 0.0
    @Or var region = ""
    /// Indices in `via` of the stops that were left out.
    @Or var skippedVia = [Int]()
}

enum Err: String, Codable, Sendable {
    case outsideRegion = "outside_region", noWayStart = "no_way_start", noWayEnd = "no_way_end"
    case noRoute = "no_route", tooClose = "too_close", tooFar = "too_far", badRequest = "bad_request"
    case `internal`, roads
}

struct SearchReq: Encodable, Sendable {
    var q: String
    var near: LatLon? = nil
    var limit = 20
}

struct Hit: Codable, Sendable, Hashable {
    var name: String
    @Or var area = ""
    @Or var kind = ""
    var at: LatLon
    var distM: Double? = nil
    /// Id for `place`, only for entries with details; valid only for the loaded region.
    var id: String? = nil
    /// Part of the query the map lacks, such as the house number.
    var missing: String? = nil
    /// An essential query word matches nothing here.
    @Or var partial = false
    /// Country rules for on-demand roads when the search source knows them.
    var countryCode: String? = nil
}

struct PlacesReq: Encodable, Sendable {
    var at: LatLon
    /// Category (`bakery`) or OSM value (`shop=convenience`), empty = all.
    var cat = ""
    var openAt: Int? = nil
    var time: Int? = nil
    var tzS = 0
    var limit = 50
    /// South, west, north, east.
    var bbox: [Double]? = nil
}

struct HoursReq: Encodable, Sendable {
    var spec: String
    var time: Int
    var tzS: Int
    var country: String
    var at: LatLon
}

struct Status: Decodable, Sendable {
    var open: Open
    var next: String? = nil
}

struct PlaceReq: Encodable, Sendable {
    var id: String
    var time: Int? = nil
    var tzS = 0
}

enum Open: String, Codable, Sendable { case open, closed, unknown }

/// Empty texts: not given in OSM.
struct Place: Codable, Sendable, Equatable {
    var id: String
    @Or var name = ""
    @Or var kind = ""
    @Or var sub = ""
    @Or var area = ""
    var at: LatLon
    var distM: Double? = nil
    @Or var addr = ""
    @Or var brand = ""
    @Or var openingHours = ""
    @Or var phone = ""
    @Or var website = ""
    @Or var wheelchair = ""
    var open: Open? = nil
    /// Next change in local time, `YYYY-MM-DDThh:mm`.
    var next: String? = nil
}

/// Of a loaded region.
struct Meta: Codable, Sendable, Equatable {
    var id: String
    var name: String
    @Or var country = ""
    /// South, west, north, east.
    var bbox: [Double]
    @Or var osmDate = ""
    @Or var attribution = [String]()

    func covers(_ at: LatLon) -> Bool {
        bbox.count == 4 && at[0] >= bbox[0] && at[0] <= bbox[2] && at[1] >= bbox[1] && at[1] <= bbox[3]
    }
}

struct Sun: Codable, Sendable {
    var az: Double
    var alt: Double
    var sunset: Int? = nil
}

struct Fix: Encodable, Sendable, Equatable {
    var at: LatLon
    /// Meters.
    var acc: Double
    /// Unix time in milliseconds.
    var t: Int
    var speed: Double? = nil
    var bearing: Double? = nil
    /// Monotonic time of the measurement, the wall clock can jump. Does not go to the core.
    var elapsedMs = 0

    private enum CodingKeys: String, CodingKey { case at, acc, t, speed, bearing }
}

struct NavStart: Encodable, Sendable {
    var route: Route
    var profile: Profile
    var state: NavState? = nil
}

struct NavState: Blank {
    var m = 0.0
    var offSince: Int? = nil
    var lastT = 0
    var saidStep = 0
    var saidStage = 0
    var saidPoi = 0
    var walkedM = 0.0
    var started = 0
    var arrived = false
    var pace = 1.0
    var lastAt: LatLon? = nil
    var markT = 0
    var markM = 0.0
    var peakM = 0.0
    var weak = false
    /// Smoothed measured speed in m/s.
    var speed: Double? = nil
    /// Standing without a break since then.
    var stillSince: Int? = nil

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        c.read(.m, into: &m)
        c.read(.offSince, into: &offSince)
        c.read(.lastT, into: &lastT)
        c.read(.saidStep, into: &saidStep)
        c.read(.saidStage, into: &saidStage)
        c.read(.saidPoi, into: &saidPoi)
        c.read(.walkedM, into: &walkedM)
        c.read(.started, into: &started)
        c.read(.arrived, into: &arrived)
        c.read(.pace, into: &pace)
        c.read(.lastAt, into: &lastAt)
        c.read(.markT, into: &markT)
        c.read(.markM, into: &markM)
        c.read(.peakM, into: &peakM)
        c.read(.weak, into: &weak)
        c.read(.speed, into: &speed)
        c.read(.stillSince, into: &stillSince)
    }
}

/// `e`: `turn`, `poi`, `off_route`, `back_on_route`, `weak_gps`, `arrived`.
struct NavEvent: Codable, Sendable, Equatable {
    var e: String
    var step: Int? = nil
    var stage: Int? = nil
    var distM: Double? = nil
    var idx: Int? = nil
}

struct NavView: Codable, Sendable, Equatable {
    var at: LatLon
    var bearing: Double
    @Or var offRoute = false
    @Or var offM = 0.0
    var step: Int
    var stepDistM: Double
    var leftM: Double
    var leftS: Double
    @Or var events = [NavEvent]()
    @Or var state = NavState()
    /// Part of `leftS` that is traffic as known when planning.
    @Or var jamS = 0.0
    /// Part of `leftS` that the present slowness adds.
    @Or var slowS = 0.0
    /// What `withJam` has put on top of the core's `leftS`.
    @Or var addedS = 0.0

    /// `leftS` with the traffic known now in place of the planned one; `nil` where nothing is known. `hereS` of it is
    /// the jam one stands in: the slow pace there and its report tell of the same delay, so only the larger counts.
    func withJam(_ nowS: Int?, _ hereS: Int = 0) -> NavView {
        var view = self
        var add = nowS.map { Double($0) - jamS } ?? 0
        if add > 0 { add -= min(add, slowS, Double(hereS)) }
        view.addedS = add
        view.leftS += view.addedS - addedS
        return view
    }
}
