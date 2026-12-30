// The twin of data/Store.kt: small JSON files in Application Support, each replaced in one step.
import Foundation
import Observation

/// What one likes, from the first start. Each acts on one or two features.
enum Like: String, Codable, CaseIterable, Sendable {
    case sea, green, historic, view, quiet, shade

    var feats: [Int] {
        switch self {
        case .sea: [Feat.sea, Feat.water]
        case .green: [Feat.green, Feat.forest]
        case .historic: [Feat.historic]
        case .view: [Feat.view]
        case .quiet: [Feat.quiet]
        case .shade: [Feat.treeShade, Feat.canyon]
        }
    }
}

/// `auto`: miles and mph only where the device or the place expects them.
enum Units: String, Codable, CaseIterable, Sendable { case auto, metric, milesFeet, milesYards }

/// Destinations one keeps.
enum Spot: String, Codable, CaseIterable, Sendable, CodingKeyRepresentable { case home, work, school }

/// What stands for the own position on the map while driving.
enum Vehicle: String, Codable, CaseIterable, Sendable { case arrow, city, estate, sport, van, snail }

enum VehicleColour: String, Codable, CaseIterable, Sendable { case blue, yellow, green, red, dark, grey }

/// Light or dark for the phone app; CarPlay follows the car.
enum Appearance: String, Codable, CaseIterable, Sendable { case system, light, dark }

/// What the voice says; `warnings` keeps closures, cameras, leaving the route and the arrival.
enum VoiceMode: String, Sendable, CaseIterable { case all, warnings, off }

enum Volume: String, Codable, CaseIterable, Sendable { case soft, normal, loud }

struct Settings: Codable, Sendable, Equatable {
    var welcomed = false
    var profile = Profile.foot
    var likes: Set<Like> = []
    /// Learnt from feedback, per feature −1..1.
    var learned = [Float](repeating: 0, count: Feat.count)
    /// From the picture pairs of the welcome, per feature −1..1.
    var pictures = [Float](repeating: 0, count: Feat.count)
    /// Off keeps `warningsOnly`, so that the mute button brings back what was chosen.
    var voice = true
    var warningsOnly = false
    var volume = Volume.normal
    var speakInCalls = false
    var vehicle = Vehicle.arrow
    var vehicleColour = VehicleColour.blue
    var avoid: Set<Avoid> = []
    /// The map while being guided.
    var mapTilt = true
    var headingUp = true
    var autoZoom = true
    var appearance = Appearance.system
    var gender = Gender.female
    var units = Units.auto
    var satellite = false
    /// What is on by default sends little and only when used; each can be switched off.
    var onlineSearch = true
    var onlinePlaces = true
    /// The line that says whole sentences need an AI key was closed.
    var aiSearchHintClosed = false
    var autoUpdate = true
    var autoRegions = true
    /// Which Android builds the updater offers. Kept so that the file has the same fields; iOS never reads them.
    var ci: Bool? = nil
    var debugApk: Bool? = nil
    /// On-demand maps and roads, off until chosen. A saved choice survives an upgrade.
    var onlineMap = false
    var liveTraffic = false
    /// Camera warning per country; a missing one follows `CameraLaw.enabledByDefault`.
    var cameraWarn: [String: Bool] = [:]

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        c.read(.welcomed, into: &welcomed)
        c.read(.profile, into: &profile)
        c.read(.likes, into: &likes)
        c.read(.learned, into: &learned)
        c.read(.pictures, into: &pictures)
        c.read(.voice, into: &voice)
        c.read(.warningsOnly, into: &warningsOnly)
        c.read(.volume, into: &volume)
        c.read(.speakInCalls, into: &speakInCalls)
        c.read(.vehicle, into: &vehicle)
        c.read(.vehicleColour, into: &vehicleColour)
        c.read(.avoid, into: &avoid)
        c.read(.mapTilt, into: &mapTilt)
        c.read(.headingUp, into: &headingUp)
        c.read(.autoZoom, into: &autoZoom)
        c.read(.appearance, into: &appearance)
        c.read(.gender, into: &gender)
        c.read(.units, into: &units)
        c.read(.satellite, into: &satellite)
        c.read(.onlineSearch, into: &onlineSearch)
        c.read(.onlinePlaces, into: &onlinePlaces)
        c.read(.aiSearchHintClosed, into: &aiSearchHintClosed)
        c.read(.autoUpdate, into: &autoUpdate)
        c.read(.autoRegions, into: &autoRegions)
        c.read(.ci, into: &ci)
        c.read(.debugApk, into: &debugApk)
        c.read(.onlineMap, into: &onlineMap)
        c.read(.liveTraffic, into: &liveTraffic)
        c.read(.cameraWarn, into: &cameraWarn)
    }

    var voiceMode: VoiceMode { !voice ? .off : warningsOnly ? .warnings : .all }

    func withVoice(_ m: VoiceMode) -> Settings {
        var s = self
        s.voice = m != .off
        if m != .off { s.warningsOnly = m == .warnings }
        return s
    }

    /// What a request for `profile` has to stay off.
    func avoiding(_ profile: Profile) -> [Avoid] {
        Avoid.allCases.filter { avoid.contains($0) && (profile == .car || !$0.carOnly) }
    }

    func warnsAt(_ country: String) -> Bool { cameraWarn[country] ?? CameraLaw.enabledByDefault(country) }

    var taste: [Float] {
        (0..<Feat.count).map { f in
            let learnt = f < learned.count ? learned[f] : 0
            let seen = f < pictures.count ? pictures[f] : 0
            let liked: Float = likes.contains { $0.feats.contains(f) } ? 0.6 : 0
            return min(1, max(-1, learnt + 0.5 * seen + liked))
        }
    }
}

/// Features the app clearly likes more or less, strongest first. Small noise does not count.
/// The twin of `learnedFeats` in ui/settings/SettingsPage.kt.
func learnedFeats(_ learned: [Float]) -> (more: [Int], less: [Int]) {
    let clear = learned.indices.filter { abs(learned[$0]) >= 0.1 }.sorted { abs(learned[$0]) > abs(learned[$1]) }
    return (clear.filter { learned[$0] > 0 }, clear.filter { learned[$0] <= 0 })
}

/// A way in the look back.
struct Walk: Codable, Sendable, Equatable {
    /// Start in Unix milliseconds, also the key.
    var id: Int
    var end: Int
    var profile: Profile
    /// Empty for a round trip.
    var to: String
    var route: Route
    var walkedM: Double
    var arrived: Bool
    var liked: Bool? = nil
    /// How far along `route` one got; `walkedM` also counts detours. Older walks only have the latter.
    var passedM: Double
    /// Followed from a link: no scenery features, so it teaches nothing about taste.
    var shared = false

    init(id: Int, end: Int, profile: Profile, to: String, route: Route, walkedM: Double, arrived: Bool,
         liked: Bool? = nil, passedM: Double? = nil, shared: Bool = false) {
        self.id = id
        self.end = end
        self.profile = profile
        self.to = to
        self.route = route
        self.walkedM = walkedM
        self.arrived = arrived
        self.liked = liked
        self.passedM = passedM ?? walkedM
        self.shared = shared
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int.self, forKey: .id)
        end = try c.decode(Int.self, forKey: .end)
        profile = try c.decode(Profile.self, forKey: .profile)
        to = try c.decode(String.self, forKey: .to)
        route = try c.decode(Route.self, forKey: .route)
        walkedM = try c.decode(Double.self, forKey: .walkedM)
        arrived = try c.decode(Bool.self, forKey: .arrived)
        c.read(.liked, into: &liked)
        passedM = walkedM
        c.read(.passedM, into: &passedM)
        c.read(.shared, into: &shared)
    }
}

/// The running guidance, so that it survives the end of the process.
struct Session: Codable, Sendable, Equatable {
    var route: Route
    var profile: Profile
    var to: Hit? = nil
    var state: NavState? = nil
    var started: Int
    /// What was walked on earlier routes; after a reroute `route` only starts there.
    var done: Route? = nil
    /// Metres the core counts although they were only a GPS jump.
    @Or var skippedM = 0.0
    /// Stops on `route`; a reroute keeps the open ones.
    @Or var via = [LatLon]()
    /// A route received in a link: leaving it leads back to it instead of replacing it.
    @Or var shared = false
    /// Metres at the start of `route` that only lead to the shared route.
    @Or var lead = 0.0
    /// What was wished for this trip only; a reroute asks for it again.
    @Or var likes = Set<Like>()

    /// A round trip and a shared route are not to be swapped for another way.
    var swappable: Bool { !shared && route.kind != .round }
    var walkedM: Double { max(0, (state?.walkedM ?? 0) - skippedM) }
}

@MainActor @Observable
final class Store {
    @ObservationIgnored private let dir: URL
    @ObservationIgnored private let walksDir: URL
    /// Trips are written and read here, one after the other: a long route takes too long for the main thread. One for all
    /// stores, so that each sees what another has written.
    nonisolated private static let trips = DispatchQueue(label: "trips", qos: .userInitiated)
    /// The running guidance on its way to the disk.
    @ObservationIgnored private var saving: DispatchWorkItem?
    /// One copy for screens and guidance, so that no stale one overwrites the other.
    private(set) var settings: Settings
    /// Home, work, school. They stay on the device.
    private(set) var spots: [Spot: Hit]
    /// Places saved under an own name. They stay on the device.
    private(set) var favourites: [Hit]
    /// Maps asked for, newest first.
    private(set) var asked: [MapRequest]
    /// The signed-in Google account, or none.
    private(set) var google: GoogleAccount?

    init(dir: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]) {
        let walks = dir.appendingPathComponent("walks", isDirectory: true)
        try? FileManager.default.createDirectory(at: walks, withIntermediateDirectories: true)
        // allowBackup="false" of the Android app: ways, home and settings leave the phone in no backup.
        // On the folder, not the files: an atomic write would drop the mark from a file.
        var own = dir
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? own.setResourceValues(values)
        self.dir = dir
        walksDir = walks
        settings = Self.read(dir.appendingPathComponent("settings.json")) ?? Settings()
        spots = Self.read(dir.appendingPathComponent("spots.json")) ?? [:]
        favourites = Self.read(dir.appendingPathComponent("favourites.json")) ?? []
        asked = Self.read(dir.appendingPathComponent("asked.json")) ?? []
        google = Self.read(dir.appendingPathComponent("google.json"))
        units = settings.units
    }

    private func file(_ name: String) -> URL { dir.appendingPathComponent(name) }

    func save(_ s: Settings) {
        settings = s
        units = s.units
        Self.write(file("settings.json"), s)
    }

    func recents() -> [Hit] { Self.read(file("recents.json")) ?? [] }

    @discardableResult
    func remember(_ h: Hit) -> [Hit] {
        var first = h
        first.distM = nil
        let list = Array(([first] + recents().filter { $0.at != h.at }).prefix(12))
        Self.write(file("recents.json"), list)
        return list
    }

    func clearRecents() { try? FileManager.default.removeItem(at: file("recents.json")) }

    private func kept(_ h: Hit) -> Hit {
        var k = h
        k.id = nil
        k.distM = nil
        k.missing = nil
        return k
    }

    func setSpot(_ s: Spot, _ h: Hit?) {
        spots[s] = h.map(kept)
        Self.write(file("spots.json"), spots)
    }

    /// Puts `h` in place of the favourite at `at`, or at the end; nil removes it.
    func setFavourite(_ at: LatLon, _ h: Hit?) {
        let new = h.map(kept)
        if favourites.contains(where: { $0.at == at }) {
            favourites = favourites.compactMap { $0.at == at ? new : $0 }
        } else if let new {
            favourites.append(new)
        }
        Self.write(file("favourites.json"), favourites)
    }

    func keepAsked(_ r: MapRequest) {
        asked = [r] + openRequests(asked, now: r.time, offers: [])
        Self.write(file("asked.json"), asked)
    }

    func keepGoogle(_ a: GoogleAccount?) {
        google = a
        if let a {
            Self.write(file("google.json"), a)
        } else {
            try? FileManager.default.removeItem(at: file("google.json"))
        }
    }

    /// What `work` finds once everything asked for before is on the disk.
    private func written<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
        await withCheckedContinuation { next in Self.trips.async { next.resume(returning: work()) } }
    }

    func session() async -> Session? {
        let url = file("session.json")
        return await written { Self.read(url) }
    }

    /// Of several that wait only the newest is written.
    func save(_ s: Session?) {
        let url = file("session.json")
        let job: @Sendable () -> Void = {
            if let s {
                Self.write(url, s)
            } else {
                try? FileManager.default.removeItem(at: url)
            }
        }
        saving?.cancel()
        let item = DispatchWorkItem(block: job)
        saving = item
        Self.trips.async(execute: item)
    }

    /// The look back of the guidance that has ended. The session only goes once it is on the disk.
    func finish(_ w: Walk) {
        let walk = file(w.id), session = file("session.json")
        Self.trips.async {
            if Self.write(walk, w) { try? FileManager.default.removeItem(at: session) }
        }
        // Without guidance nothing keeps the app awake in the pocket any more.
        ProcessInfo.processInfo.performExpiringActivity(withReason: "trip") { expired in
            if !expired { Self.trips.sync {} }
        }
    }

    private func file(_ walk: Int) -> URL { walksDir.appendingPathComponent("\(walk).json") }

    /// For the list: the routes are only good for a small picture.
    func walks() async -> [Walk] {
        let dir = walksDir
        return await written {
            let names = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
            let all = names.filter { $0.hasSuffix(".json") }.compactMap { name -> Walk? in
                var walk: Walk? = Self.read(dir.appendingPathComponent(name))
                if let route = walk?.route { walk?.route = sketch(route) }
                return walk
            }
            return all.sorted { $0.id > $1.id }
        }
    }

    func walk(_ id: Int) async -> Walk? {
        let url = file(id)
        return await written { Self.read(url) }
    }

    func save(_ w: Walk) {
        let url = file(w.id)
        Self.trips.async { Self.write(url, w) }
    }

    func delete(_ w: Walk) {
        let url = file(w.id)
        Self.trips.async { try? FileManager.default.removeItem(at: url) }
    }

    nonisolated private static func read<T: Decodable>(_ url: URL) -> T? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }

    /// False if nothing was written, for example on a full disk; the old file then stays.
    @discardableResult
    nonisolated private static func write<T: Encodable>(_ url: URL, _ value: T) -> Bool {
        do {
            try JSONEncoder().encode(value).write(to: url, options: .atomic)
            return true
        } catch {
            return false
        }
    }
}
