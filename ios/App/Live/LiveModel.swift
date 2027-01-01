// The twin of live/LiveModel.kt.
import Foundation

enum LiveKind: Sendable { case jam, works, closure, accident, hazard }

struct LiveEvent: Equatable, Sendable {
    var id: String
    var kind: LiveKind
    var line: [LatLon]
    var delayS: Int? = nil
    var closed = false
    var from: Date? = nil
    var until: Date? = nil
    var road: String? = nil
    var text: String? = nil
    var source = ""
    var updated: Date? = nil
}

struct BBox: Equatable, Sendable {
    var south: Double
    var west: Double
    var north: Double
    var east: Double

    /// Outwards to 0.1 degrees; no finer does the box leave the phone.
    func rounded() -> BBox {
        BBox(south: (south * 10).rounded(.down) / 10, west: (west * 10).rounded(.down) / 10,
             north: (north * 10).rounded(.up) / 10, east: (east * 10).rounded(.up) / 10)
    }

    func intersects(_ o: BBox) -> Bool { south <= o.north && north >= o.south && west <= o.east && east >= o.west }

    /// By the surrounding rectangle, so that lines that only run through count too.
    func touches(_ line: [LatLon]) -> Bool {
        if line.isEmpty { return false }
        let lat = line.map { $0[0] }, lon = line.map { $0[1] }
        return intersects(BBox(south: lat.min()!, west: lon.min()!, north: lat.max()!, east: lon.max()!))
    }
}

enum FetchResult: Sendable {
    case data([LiveEvent], at: Date)
    case failure(SourceFailure)
}

enum SourceFailure: Sendable { case network, http, tooLarge, invalid, timeout, missingKey }

protocol LiveSource: Sendable {
    var id: String { get }
    func covers(_ box: BBox) -> Bool
    func fetch(_ box: BBox) async -> FetchResult
}

struct SourceState: Equatable, Sendable {
    var updated: Date? = nil
    var failure: SourceFailure? = nil
}

struct LiveState: Equatable, Sendable {
    var events: [LiveEvent] = []
    var sources: [String: SourceState] = [:]
}

/// `LiveRepository` as guidance and planning see it.
@MainActor protocol LiveFeed: AnyObject {
    var events: [LiveEvent] { get }
    /// A source did not answer the last time.
    var failed: Bool { get }
    /// Motorways along the way, such as `A7`: some sources are asked per road.
    var motorways: [String] { get set }
    func refresh(_ box: BBox) async
}

/// The motorways, readable from wherever a source is fetching.
final class Roads: @unchecked Sendable {
    private let lock = NSLock()
    private var list: [String] = []
    var value: [String] {
        get { lock.withLock { list } }
        set { lock.withLock { list = newValue } }
    }
}

/// The order of the sources is their rank: of doubles the message of the earlier one stays.
@MainActor final class LiveRepository: LiveFeed {
    private let sources: [any LiveSource]
    private let roads: Roads
    private(set) var state = LiveState()
    private var last: Task<Void, Never>?

    init(_ sources: [any LiveSource], roads: Roads = Roads()) {
        self.sources = sources
        self.roads = roads
    }

    var events: [LiveEvent] { state.events }
    var failed: Bool { state.sources.values.contains { $0.failure != nil && $0.failure != .missingKey } }
    var motorways: [String] {
        get { roads.value }
        set { roads.value = newValue }
    }

    /// One after the other; a cancelled one changes nothing.
    func refresh(_ box: BBox) async {
        let previous = last
        let task = Task {
            await previous?.value
            if Task.isCancelled { return }
            let next = await merged(sources, box, state)
            if !Task.isCancelled { state = next }
        }
        last = task
        await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
    }
}

/// Off the main thread: the national feeds are large.
private func merged(_ sources: [any LiveSource], _ box: BBox, _ before: LiveState) async -> LiveState {
    let asked = sources.filter { $0.covers(box) }
    let results = await withTaskGroup(of: (Int, FetchResult).self) { group in
        for (i, source) in asked.enumerated() { group.addTask { (i, await source.fetch(box)) } }
        var all = [FetchResult](repeating: .failure(.network), count: asked.count)
        for await (i, result) in group { all[i] = result }
        return all
    }
    var next = LiveState()
    for (source, result) in zip(asked, results) {
        let found: [LiveEvent]
        switch result {
        case .data(let events, let at):
            found = events
            next.sources[source.id] = SourceState(updated: at)
        // Better the old state with a note of the error than a road that is suddenly free.
        case .failure(let reason):
            next.sources[source.id] = SourceState(updated: before.sources[source.id]?.updated, failure: reason)
            let area = box.rounded()
            found = before.events.filter { $0.source == source.id && area.touches($0.line) }
        }
        next.events += found.filter { event in !next.events.contains { same($0, event) } }
    }
    return next
}

private func same(_ a: LiveEvent, _ b: LiveEvent) -> Bool {
    if a.source == b.source { return a.id == b.id }
    guard a.kind == b.kind, let a0 = a.line.first, let a1 = a.line.last, let b0 = b.line.first, let b1 = b.line.last else { return false }
    return near(a0, b0) && near(a1, b1)
}

private func near(_ a: LatLon, _ b: LatLon) -> Bool {
    let north = (a[0] - b[0]) * 111_000
    let east = (a[1] - b[1]) * 111_000 * cos(a[0] * .pi / 180)
    return hypot(north, east) < 100
}
