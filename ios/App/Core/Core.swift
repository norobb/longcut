// The Rust core behind its C ABI (ffi/): JSON in, JSON out. The twin of core/Core.kt.
import Foundation
import LongcutCore

struct CoreError: Error { let err: Err }

/// `work` away from the main thread: a route across a continent has tens of thousands of points.
func offMain<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
    await Task.detached(priority: .userInitiated, operation: work).value
}

struct Nothing: Codable, Sendable {}
private struct GapReq: Encodable, Sendable { let profile: Profile; let line: [LatLon] }

final class Core: Sendable {
    private let handle: Int64
    /// Who answers where no region lies. The planner's own engines have none: they would only ask it, and it them, without end.
    private let planner: RoadPlanner?
    /// Starts and stops of guidance, in the order they were asked for.
    private let nav = DispatchQueue(label: "nav", qos: .userInitiated)

    /// `root` holds one folder per region.
    init(root: URL, planner: RoadPlanner = .shared) {
        self.planner = planner
        handle = longcut_open(root.path(percentEncoded: false))
    }
    fileprivate init(packet: Data) throws {
        planner = nil
        handle = packet.withUnsafeBytes { longcut_open_cells($0.bindMemory(to: UInt8.self).baseAddress, $0.count) }
        guard handle != 0 else { throw CoreError(err: .roads) }
    }
    deinit { longcut_close(handle) }

    // MARK: Methods

    // Quick: the core only maps the files.
    func regions() throws -> [Meta] { try need(ask("regions", Nothing())) }
    func reload() throws -> [Meta] { try need(ask("reload", Nothing())) }

    func search(_ r: SearchReq) async throws -> [Hit] { try await call("search", r) }
    func places(_ r: PlacesReq) async throws -> [Place] { try await call("places", r) }
    func place(_ r: PlaceReq) async throws -> Place? { try await maybe("place", r) }
    func hours(_ r: HoursReq) async throws -> Status { try await call("hours", r) }
    func reverse(_ at: LatLon) async throws -> Hit? { try await maybe("reverse", At(at: at)) }
    func sun(_ at: LatLon, time: Int) async throws -> Sun { try await call("sun", At(at: at, time: time)) }
    func gap(_ profile: Profile, _ line: [LatLon]) async throws -> [Int] { try await call("gap", GapReq(profile: profile, line: line)) }

    /// Writing and reading a long route takes a while. On the main actor, so that nothing overtakes it on the way to the queue.
    @MainActor func navStart(_ route: Route, profile: Profile, state: NavState? = nil) async throws -> NavView? {
        try await withCheckedThrowingContinuation { next in
            nav.async {
                next.resume(with: Result { try self.ask("nav_start", NavStart(route: route, profile: profile, state: state)) })
            }
        }
    }
    /// Quick, and stays on the caller.
    func navFix(_ fix: Fix) throws -> NavView { try need(ask("nav_fix", fix)) }
    func navStop() { nav.async { let _: Nothing? = try? self.ask("nav_stop", Nothing()) } }

    private func offset(_ at: LatLon, _ time: Int) throws -> Int {
        zoneFor(try regions().first { $0.covers(at) }?.country ?? "", at[1], .current).offset(at: time)
    }

    /// `progress` is told how far the loading of roads is, 0 to 1, and `RoadPlanner.computing` while the core works on them.
    /// `along`: a known way toward `to`; from the net its roads are loaded too, not only those near the straight line.
    func route(_ request: RouteReq, online: Bool = false, country: String = "", along: [LatLon] = [],
               progress: @escaping @Sendable (Double) -> Void = { _ in }) async throws -> Routes {
        var timed = request
        timed.tzS = try offset(request.from, request.time)
        let r = timed
        do { return try await call("route", r) }
        catch let e as CoreError where online && e.err == .outsideRegion {
            guard let planner else { throw e }
            return try await planner.plan(points: [r.from] + r.via + [r.to], profile: r.profile, country: country,
                                          along: along, progress: progress) {
                try await $0.route(r)
            }
        }
    }
    /// Seconds each place beside a route costs, nil where no way leads there and back. Where no region knows the way,
    /// the roads of the trip answer or, with `online`, those loaded around this piece alone.
    func detours(_ request: DetoursReq, online: Bool = false, country: String = "") async throws -> [Double?] {
        guard let first = request.line.first else { throw CoreError(err: .badRequest) }
        var timed = request
        timed.tzS = try offset(first, request.time)
        let r = timed
        do { return try await call("detours", r) }
        catch let e as CoreError where e.err == .outsideRegion {
            guard let planner else { throw e }
            return try await planner.detours(r, online: online, country: country)
        }
    }
    func cameras(_ r: CameraReq) async throws -> [Camera] { try await call("cameras", r) }
    func round(_ request: RoundReq, online: Bool = false, country: String = "",
               progress: @escaping @Sendable (Double) -> Void = { _ in }) async throws -> Routes {
        var timed = request
        timed.tzS = try offset(request.from, request.time)
        let r = timed
        do { return try await call("round", r) }
        catch let e as CoreError where online && e.err == .outsideRegion {
            let speed: Double = switch r.profile { case .foot: 0.48; case .bike, .scooter: 1.15; case .car: 2.2 }
            guard let planner else { throw e }
            return try await planner.plan(points: [r.from], profile: r.profile, country: country, radius: r.durS * speed,
                                          progress: progress) {
                try await $0.round(r)
            }
        }
    }

    /// The code for a link.
    func share(_ r: ShareReq) async throws -> String {
        let code: Code = try await call("share", r)
        return code.code
    }
    /// Throws for anything damaged, cut off or from a newer version.
    func openShare(_ code: String) async throws -> SharedTrip { try await call("open_share", Code(code: code)) }

    // MARK: Wire

    private struct At: Encodable, Sendable {
        var at: LatLon
        var time: Int? = nil
    }
    private struct Request<P: Encodable>: Encodable { let m: String; let p: P }
    private struct Reply<R: Decodable>: Decodable { let ok: R?; let err: String? }

    /// nil is a valid answer of some methods (`nav_start`, `place`). What cannot be read, such as
    /// a new value of a newer core, is a `CoreError` and no crash.
    static func decode<R: Decodable>(_ data: Data) throws -> R? {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let reply: Reply<R>
        do { reply = try decoder.decode(Reply<R>.self, from: data) } catch { throw CoreError(err: .internal) }
        if let err = reply.err { throw CoreError(err: Err(rawValue: err) ?? .internal) }
        return reply.ok
    }

    /// Android's wire format: defaults are sent, nulls are left out.
    static func encode<P: Encodable>(_ method: String, _ p: P) throws -> String {
        let encoder = JSONEncoder()
        encoder.keyEncodingStrategy = .convertToSnakeCase
        return String(decoding: try encoder.encode(Request(m: method, p: p)), as: UTF8.self)
    }

    private func need<R>(_ answer: R?) throws -> R {
        guard let answer else { throw CoreError(err: .internal) }
        return answer
    }

    private func ask<P: Encodable, R: Decodable>(_ method: String, _ p: P) throws -> R? {
        guard let reply = longcut_call(handle, try Self.encode(method, p)) else { throw CoreError(err: .internal) }
        defer { longcut_free(reply) }
        return try Self.decode(Data(bytes: reply, count: strlen(reply)))
    }

    /// Off the main thread; routing takes up to two seconds.
    private func maybe<P: Encodable & Sendable, R: Decodable & Sendable>(_ method: String, _ p: P) async throws -> R? {
        try await Task.detached(priority: .userInitiated) { () throws -> R? in
            try self.ask(method, p)
        }.value
    }

    private func call<P: Encodable & Sendable, R: Decodable & Sendable>(_ method: String, _ p: P) async throws -> R {
        try need(await maybe(method, p))
    }
}

/// Only the previous temporary graph is kept. Each call retains its own engine
/// even if another plan replaces it while the Rust search is running.
actor RoadPlanner {
    static let shared = RoadPlanner()
    /// As progress: the roads are there, the core works and cannot say how far it is.
    static let computing = -1.0
    /// Sections from which only the bigger roads are kept far from the stops.
    private static let thinFrom = 1200
    let store: RoadStore
    /// With the hash of its packet, which itself takes tens of megabytes.
    private var previous: (Int, Core)?
    /// The graph of the last way over land: asked again about that trip (traffic, a wish) it answers without loading anew.
    private var kept: (trip: Trip, engine: Core)?
    private struct Trip: Equatable {
        let points: [LatLon]
        let profile: Profile
        let country: String
    }
    private var guiding: Task<Routes, Error>?

    private let hours: HoursFetch

    init(store: RoadStore = RoadStore(), hours: @escaping HoursFetch = overpass) {
        self.store = store
        self.hours = hours
    }

    /// Frees the graph of a long way once nobody will ask again: it takes hundreds of megabytes. That of a shorter trip
    /// stays for `detours` during guidance, also without a connection.
    func release() { kept = nil }

    /// So long a list waits for roads before it does without the time of a detour.
    private static let patience = Duration.seconds(4)
    /// Roads loaded to each side of a way to measure detours from it.
    private static let detourM = 2000.0

    /// Outside every region: by the roads of the trip, else by those around this piece alone. Throws `roads` if they take too long.
    func detours(_ r: DetoursReq, online: Bool, country: String) async throws -> [Double?] {
        for engine in [kept?.engine, previous?.1].compactMap({ $0 }) {
            do { return try await engine.detours(r) } catch let e as CoreError where e.err == .outsideRegion {}
        }
        if !online { throw CoreError(err: .outsideRegion) }
        // shortcut: without the hours of gates and parks, the figure would wait for another service; load them once walkers miss it.
        let store = store
        let (answers, feed) = AsyncStream.makeStream(of: Data?.self)
        let load = Task {
            var packet: Data?
            if let cells = try? RoadCell.beside(r.line, radius: Self.detourM) {
                packet = try? await store.packet(cells, profile: r.profile, country: country)
            }
            feed.yield(packet)
        }
        // No task group: it would wait for a download that does not stop at once.
        let clock = Task {
            try? await Task.sleep(for: Self.patience)
            feed.yield(nil)
        }
        defer {
            load.cancel()
            clock.cancel()
        }
        var answer = answers.makeAsyncIterator()
        guard let packet = await answer.next() ?? nil else { throw CoreError(err: .roads) }
        // On its own: the trip's roads stay for the next question about it.
        return try await Core(packet: packet).detours(r)
    }

    func warm(_ at: LatLon) async {
        guard let id = try? RoadCell.containing(at) else { return }
        _ = try? await store.cell(id)
    }

    func plan(points: [LatLon], profile: Profile, country: String, radius: Double? = nil, along: [LatLon] = [],
              progress: @escaping @Sendable (Double) -> Void = { _ in },
              run: @escaping @Sendable (Core) async throws -> Routes) async throws -> Routes {
        do {
            if let kept, kept.trip == Trip(points: points, profile: profile, country: country) {
                progress(Self.computing)
                do {
                    let answer = try await run(kept.engine)
                    if !answer.routes.isEmpty { return answer }
                } catch let e as CoreError where e.err == .noRoute {} // A closure on the way: load anew.
            }
            // Past a few hundred kilometres a straight strip runs into sea or mountains: look for the way over land first.
            if radius != nil || zip(points, points.dropFirst()).reduce(0, { $0 + meters($1.0, $1.1) }) < 400_000 {
                for wide in [false, true] {
                    try Task.checkCancellation()
                    do {
                        var cells = try RoadCell.corridor(points, loopRadius: radius, wide: wide, profile: profile)
                        if along.count > 1 {
                            cells = Set(cells).union(try RoadCell.beside(along, radius: 1_400)).sorted { ($0.y, $0.x) < ($1.y, $1.x) }
                        }
                        // A broad strip with every small road outgrows a phone: the way over land keeps only the big ones far off.
                        if radius == nil && cells.count > Self.thinFrom { break }
                        var packet = try RoadStore.packet(cells, try await store.sections(cells) { progress($0 * 0.95) },
                                                          profile: profile, country: country)
                        // Gates and parks close for whoever walks or rides there.
                        if profile != .car { packet.append(await hoursSection(cells, near: try points.map { try RoadCell.containing($0) }, fetch: hours)) }
                        try Task.checkCancellation()
                        progress(Self.computing)
                        var hasher = Hasher()
                        packet.withUnsafeBytes { hasher.combine(bytes: $0) }
                        let hash = hasher.finalize()
                        let engine: Core
                        if let previous, previous.0 == hash {
                            engine = previous.1
                        } else {
                            previous = nil
                            engine = try Core(packet: packet)
                            previous = (hash, engine)
                        }
                        // The engine has read it, and the search needs the memory.
                        packet = Data()
                        try Task.checkCancellation()
                        let answer = try await run(engine)
                        guard !answer.routes.isEmpty else { throw CoreError(err: .noRoute) }
                        return answer
                    } catch let e as CoreError {
                        // No strip will do: a coast or a range lies between. Loops stay strips.
                        if radius == nil && (e.err == .tooFar || wide && e.err == .noRoute) { break }
                        // A river, railway or one-way system can force a longer detour.
                        if wide || ![Err.noRoute, .noWayStart, .noWayEnd].contains(e.err) { throw e }
                    }
                }
            }
            // One at a time: each holds tens of megabytes of roads.
            let before = guiding
            let mine = Task {
                _ = await before?.result
                return try await self.guided(points: points, profile: profile, country: country, progress: progress, run: run)
            }
            guiding = mine
            return try await withTaskCancellationHandler { try await mine.value } onCancel: { mine.cancel() }
        } catch let e as CoreError {
            throw e
        } catch {
            try Task.checkCancellation()
            throw CoreError(err: .roads)
        }
    }

    /// Along a rough way over land, see `RoadStore.guide`. Where the roads break, load more around
    /// that place and try again.
    private func guided(points: [LatLon], profile: Profile, country: String, progress: @Sendable (Double) -> Void,
                        run: @Sendable (Core) async throws -> Routes) async throws -> Routes {
        previous = nil
        kept = nil
        var legs = [[RoadCell]]()
        for (a, b) in zip(points, points.dropFirst()) {
            let i = Double(legs.count), all = Double(points.count - 1)
            legs.append(try await store.guide(a, b) { progress(0.2 * (i + $0) / all) })
        }
        var wide = legs.map { [Int](repeating: 2, count: $0.count) }
        // Around the stops, and later around each break, every way counts: a port is reached by small ones.
        var full = try points.map { try RoadCell.containing($0) }
        var have = [RoadCell: Data]()
        // The best answer so far that had to leave out a stop.
        var partial: Routes?
        for _ in 0..<8 {
            try Task.checkCancellation()
            let ids = try RoadCell.around(legs, wide)
            have = try await store.sections(ids, have: have) { progress(0.2 + 0.75 * $0) }
            progress(Self.computing)
            // A short way fits whole.
            let thin = ids.count > Self.thinFrom
            var packet = try RoadStore.packet(ids, have, profile: profile, country: country) { id in
                thin && full.allSatisfy { max(abs($0.x - id.x), abs($0.y - id.y)) > 5 }
            }
            if profile != .car { packet.append(await hoursSection(ids, near: full, fetch: hours)) }
            let engine = try Core(packet: packet)
            packet = Data()
            try Task.checkCancellation()
            var answer: Routes?
            do {
                let found = try await run(engine)
                if !found.routes.isEmpty { answer = found }
            } catch let e as CoreError where e.err == .noRoute {}
            // A stop left out may lie behind a break too: load more there before giving up on it.
            var more = false
            if answer?.skippedVia.isEmpty != true {
                for (i, way) in legs.enumerated() {
                    let line = [points[i]] + way.dropFirst().dropLast().map(\.center) + [points[i + 1]]
                    let gap = try await engine.gap(profile, line)
                    // The line has two points even where the way has one section.
                    let a = min(gap[0], way.count - 1), b = min(gap[1], way.count - 1)
                    if RoadCell.widen(&wide[i], from: a, to: b) {
                        full += [way[a], way[b]]
                        more = true
                    }
                }
            }
            if more {
                partial = answer ?? partial
            } else if let answer {
                kept = (Trip(points: points, profile: profile, country: country), engine)
                return answer
            } else {
                break
            }
        }
        if let partial { return partial }
        throw CoreError(err: .noRoute)
    }
}
