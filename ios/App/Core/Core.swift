// The Rust core behind its C ABI (ffi/): JSON in, JSON out. The twin of core/Core.kt.
import Foundation
import LongcutCore

struct CoreError: Error { let err: Err }

struct Nothing: Codable, Sendable {}

final class Core: Sendable {
    private let handle: Int64

    /// `root` holds one folder per region.
    init(root: URL) { handle = longcut_open(root.path(percentEncoded: false)) }
    fileprivate init(packet: Data) throws {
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
    func reverse(_ at: LatLon) async throws -> Hit? { try await maybe("reverse", At(at: at)) }
    func sun(_ at: LatLon, time: Int) async throws -> Sun { try await call("sun", At(at: at, time: time)) }

    // Guidance is quick and stays on the caller.
    func navStart(_ route: Route, profile: Profile, state: NavState? = nil) throws -> NavView? {
        try ask("nav_start", NavStart(route: route, profile: profile, state: state))
    }
    func navFix(_ fix: Fix) throws -> NavView { try need(ask("nav_fix", fix)) }
    func navStop() throws { let _: Nothing? = try ask("nav_stop", Nothing()) }

    private func offset(_ at: LatLon, _ time: Int) throws -> Int {
        zoneFor(try regions().first { $0.covers(at) }?.country ?? "", at[1], .current).offset(at: time)
    }

    func route(_ request: RouteReq, online: Bool = false, country: String = "") async throws -> Routes {
        var timed = request
        timed.tzS = try offset(request.from, request.time)
        let r = timed
        do { return try await call("route", r) }
        catch let e as CoreError where online && e.err == .outsideRegion {
            return try await RoadPlanner.shared.plan(points: [r.from] + r.via + [r.to], profile: r.profile, country: country) {
                try await $0.route(r)
            }
        }
    }
    func cameras(_ r: CameraReq) async throws -> [Camera] { try await call("cameras", r) }
    func round(_ request: RoundReq, online: Bool = false, country: String = "") async throws -> Routes {
        var timed = request
        timed.tzS = try offset(request.from, request.time)
        let r = timed
        do { return try await call("round", r) }
        catch let e as CoreError where online && e.err == .outsideRegion {
            let speed: Double = switch r.profile { case .foot: 0.48; case .bike, .scooter: 1.15; case .car: 2.2 }
            return try await RoadPlanner.shared.plan(points: [r.from], profile: r.profile, country: country, radius: r.durS * speed) {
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
    let store: RoadStore
    private var previous: (Data, Core)?

    init(store: RoadStore = RoadStore()) { self.store = store }

    func warm(_ at: LatLon) async {
        guard let id = try? RoadCell.containing(at) else { return }
        _ = try? await store.cell(id)
    }

    func plan(points: [LatLon], profile: Profile, country: String, radius: Double? = nil,
              run: @Sendable (Core) async throws -> Routes) async throws -> Routes {
        for wide in [false, true] {
            try Task.checkCancellation()
            let cells = try RoadCell.corridor(points, loopRadius: radius, wide: wide)
            do {
                let packet = try await store.packet(cells, profile: profile, country: country)
                try Task.checkCancellation()
                let engine: Core
                if let previous, previous.0 == packet {
                    engine = previous.1
                } else {
                    previous = nil
                    engine = try Core(packet: packet)
                    previous = (packet, engine)
                }
                try Task.checkCancellation()
                let answer = try await run(engine)
                guard !answer.routes.isEmpty else { throw CoreError(err: .noRoute) }
                return answer
            } catch let e as CoreError {
                // A river, railway or one-way system can force a longer detour.
                if wide || ![Err.noRoute, .noWayStart, .noWayEnd].contains(e.err) { throw e }
            } catch {
                try Task.checkCancellation()
                throw CoreError(err: .roads)
            }
        }
        throw CoreError(err: .noRoute)
    }
}
