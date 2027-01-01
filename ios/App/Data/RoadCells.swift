// Fixed 1/32-degree road sections from BRouter's indexed RD5 files. Only byte
// ranges go over the wire. The phone chooses the corridor and builds the graph.
import Foundation
import LongcutCore

struct RoadCell: Hashable, Sendable {
    let x: Int
    let y: Int

    var file: String {
        let lon = x / 160 * 5 - 180, lat = y / 160 * 5 - 90
        return "\(lon < 0 ? "W" : "E")\(abs(lon))_\(lat < 0 ? "S" : "N")\(abs(lat)).rd5"
    }

    var degree: Int { (x / 32 % 5) * 5 + y / 32 % 5 }
    var index: Int { y % 32 * 32 + x % 32 }
    var center: LatLon { [(Double(y) + 0.5) / 32 - 90, (Double(x) + 0.5) / 32 - 180] }

    static func containing(_ at: LatLon) throws -> RoadCell {
        guard at.count == 2, (-85...85).contains(at[0]), (-180...180).contains(at[1]) else {
            throw CoreError(err: .badRequest)
        }
        return RoadCell(x: min(Int((at[1] + 180) * 32), 11519), y: Int((at[0] + 90) * 32))
    }

    /// Follow each leg, including intermediate stops. A diagonal trip doesn't
    /// need the whole rectangle between its ends.
    static func corridor(_ points: [LatLon], loopRadius: Double? = nil, wide: Bool = false, profile: Profile = .foot) throws -> [RoadCell] {
        guard let first = points.first, points.count <= 12, loopRadius?.isFinite != false else { throw CoreError(err: .badRequest) }
        for p in points { _ = try containing(p) }
        var cells = Set<RoadCell>()
        var a = first
        for b in (points.count == 1 ? points[...] : points.dropFirst()) {
            let height = 111195.0 / 32, width = height * cos((a[0] + b[0]) * .pi / 360)
            let padding: Double
            if let radius = loopRadius {
                padding = min(sqrt(18 * width * height), max(900, radius) * (wide ? 1.5 : 1))
            } else {
                // By bike and car quicker roads and prettier ways lie well off the straight line: in a narrow strip
                // the fastest drive was often half again as long. Long trips get less, or the roads outgrow a phone.
                let length = meters(a, b)
                let far: Double = switch profile {
                case .foot: min(max(length * 0.19, 550), 1_400)
                case .car: min(max(length * 0.4, 2_500), 9_000)
                default: min(max(length * 0.3, 1_500), 6_000)
                }
                let near = min(far, max(1_400, 1.2e9 / length))
                // The retry widens with the length, but not past what a phone holds.
                padding = wide ? min(12_000, max(near * (profile == .foot ? 3 : 2), length * 0.1)) : near
            }
            let dx = (b[1] - a[1]) * 32, dy = (b[0] - a[0]) * 32
            let steps = max(1, Int(ceil(max(abs(dx), abs(dy)) * 4)))
            guard steps <= 4000 else { throw CoreError(err: .tooFar) }
            for i in 0...steps {
                let cx = (a[1] + 180) * 32 + dx * Double(i) / Double(steps)
                let cy = (a[0] + 90) * 32 + dy * Double(i) / Double(steps)
                for x in max(0, Int(cx - padding / width))...min(11519, Int(cx + padding / width)) {
                    for y in Int(cy - padding / height)...Int(cy + padding / height) {
                        let mx = max(0, abs(Double(x) + 0.5 - cx) - 0.5) * width
                        let my = max(0, abs(Double(y) + 0.5 - cy) - 0.5) * height
                        if mx * mx + my * my > padding * padding { continue }
                        cells.insert(RoadCell(x: x, y: y))
                        if cells.count > 3000 { throw CoreError(err: .tooFar) }
                    }
                }
            }
            a = b
        }
        return cells.sorted { ($0.y, $0.x) < ($1.y, $1.x) }
    }

    /// The sections within `radius` metres of a way that is already known.
    static func beside(_ line: [LatLon], radius: Double) throws -> [RoadCell] {
        var cells = Set<RoadCell>()
        for (a, b) in zip(line, line.dropFirst()) { cells.formUnion(try corridor([a, b], loopRadius: radius)) }
        return cells.sorted { ($0.y, $0.x) < ($1.y, $1.x) }
    }

    /// A rough way over land, for trips a straight strip cannot hold. RD5's directories tell how
    /// many bytes of roads each section has, none is water; more of them make better country.
    static func overland(_ a: LatLon, _ b: LatLon, progress: @Sendable (Double) -> Void = { _ in },
                         size: @Sendable (RoadCell) async throws -> Int) async throws -> [RoadCell] {
        let start = try containing(a), goal = try containing(b)
        var best = [start: 0.0]
        var came = [RoadCell: RoadCell]()
        var sizes = [RoadCell: Int]()
        var open = Nearest()
        open.push(0, start)
        var seen = 0
        // How near the goal the search has come, for the progress bar.
        let length = meters(start.center, goal.center)
        var nearest = length
        func roads(_ m: RoadCell) async throws -> Int {
            if let known = sizes[m] { return known }
            let n = try await size(m)
            sizes[m] = n
            return n
        }
        // The goal's side is searched towards the start too, only to notice an island: it runs out long before a continent does.
        var back = Nearest()
        back.push(0, goal)
        var reached: Set<RoadCell> = [goal]
        var joined = false
        while true {
            guard let c = open.pop() else { throw CoreError(err: .noRoute) }
            if c == goal { break }
            let left = meters(c.center, goal.center)
            if left < nearest - length / 100 {
                nearest = left
                progress(1 - left / length)
            }
            seen += 1
            guard seen <= 400_000 else { throw CoreError(err: .tooFar) }
            try Task.checkCancellation()
            for dx in -1...1 {
                for dy in -1...1 {
                    let m = RoadCell(x: c.x + dx, y: c.y + dy)
                    if m == c || !(0...11519).contains(m.x) || !(0...5759).contains(m.y) { continue }
                    let n = try await roads(m)
                    if n == 0 && m != goal { continue }
                    let cost = best[c, default: 0] + meters(c.center, m.center) * (1 + 3 * max(0, 1 - Double(n) / 20_000))
                    if cost < best[m, default: .infinity] {
                        best[m] = cost
                        came[m] = c
                        open.push(cost + meters(m.center, goal.center), m)
                    }
                }
            }
            if joined { continue }
            guard let d = back.pop() else { throw CoreError(err: .noRoute) }
            for dx in -1...1 {
                for dy in -1...1 {
                    let m = RoadCell(x: d.x + dx, y: d.y + dy)
                    if !(0...11519).contains(m.x) || !(0...5759).contains(m.y) { continue }
                    if best[m] != nil {
                        joined = true
                    } else if !reached.contains(m) {
                        if try await roads(m) > 0 {
                            reached.insert(m)
                            back.push(meters(m.center, start.center), m)
                        }
                    }
                }
            }
        }
        var way = [goal]
        while let before = came[way[way.count - 1]] { way.append(before) }
        return way.reversed()
    }

    /// The sections around the legs of a rough way, `wide[leg][i]` of them to each side of its i-th one.
    static func around(_ legs: [[RoadCell]], _ wide: [[Int]]) throws -> [RoadCell] {
        var cells = Set<RoadCell>()
        for (leg, way) in legs.enumerated() {
            for (i, c) in way.enumerated() {
                let r = wide[leg][i]
                for x in max(0, c.x - r)...min(11519, c.x + r) {
                    for y in (c.y - r)...(c.y + r) { cells.insert(RoadCell(x: x, y: y)) }
                }
                if cells.count > 8000 { throw CoreError(err: .tooFar) }
            }
        }
        return cells.sorted { ($0.y, $0.x) < ($1.y, $1.x) }
    }

    /// Widens a leg where the core found it broken: `from` is the last section reached from its
    /// start, `to` the first one that reaches its end. False: not broken, or wide enough already.
    static func widen(_ wide: inout [Int], from: Int, to: Int) -> Bool {
        if from == wide.count - 1 && to == 0 { return false }
        var more = false
        for i in Set((from - 15)...(from + 15)).union((to - 15)...(to + 15)) where wide.indices.contains(i) && wide[i] < 11 {
            wide[i] += 3
            more = true
        }
        return more
    }
}

/// A binary heap: the section with the lowest estimate comes first.
private struct Nearest {
    private var items = [(Double, RoadCell)]()

    mutating func push(_ cost: Double, _ cell: RoadCell) {
        items.append((cost, cell))
        var i = items.count - 1
        while i > 0 && items[i].0 < items[(i - 1) / 2].0 {
            items.swapAt(i, (i - 1) / 2)
            i = (i - 1) / 2
        }
    }

    mutating func pop() -> RoadCell? {
        guard let first = items.first else { return nil }
        let last = items.removeLast()
        if !items.isEmpty {
            items[0] = last
            var i = 0
            while true {
                var least = i
                for child in [2 * i + 1, 2 * i + 2] where child < items.count && items[child].0 < items[least].0 { least = child }
                if least == i { break }
                items.swapAt(i, least)
                i = least
            }
        }
        return first.1
    }
}

private extension Data {
    func bigEndian(_ at: Int, _ count: Int) -> Int {
        self[at..<(at + count)].reduce(0) { ($0 << 8) | Int($1) }
    }
}

typealias RoadFetch = @Sendable (String, [String: String], Int) async throws -> HttpReply

/// Share in-flight reads between neighbouring cells and the first-pin prefetch.
/// The cache is memory-only. Every offset is tied to one version of its file.
actor RoadStore {
    private struct RangeKey: Hashable {
        let file: String
        let start: Int
        let size: Int
        let etag: String?
    }
    private struct Entry {
        let task: Task<HttpReply, Error>
        let expires: Date
    }
    private var cache = [RangeKey: Entry]()
    private var bytes = 0
    private let fetch: RoadFetch

    init(fetch: @escaping RoadFetch = { try await request($0, headers: $1, max: $2, redirects: false) }) {
        self.fetch = fetch
    }

    private func remove(_ key: RangeKey) {
        if cache.removeValue(forKey: key) != nil { bytes -= key.size }
    }

    private func read(_ file: String, _ start: Int, _ size: Int, _ etag: String? = nil) async throws -> HttpReply {
        try await read([RangeKey(file: file, start: start, size: size, etag: etag)])[0]
    }

    /// Cuts sorted ranges into runs that one request can fetch: neighbours in a file, half a megabyte at most.
    private static func runs(_ keys: [RangeKey]) -> [[RangeKey]] {
        var out = [[RangeKey]]()
        for key in keys {
            if let run = out.last, let last = run.last, key.file == last.file, key.etag == last.etag,
               (0...4096).contains(key.start - last.start - last.size), key.start + key.size - run[0].start <= 524_288 {
                out[out.count - 1].append(key)
            } else {
                out.append([key])
            }
        }
        return out
    }

    private static func get(_ key: RangeKey, _ fetch: RoadFetch) async throws -> HttpReply {
        let span = "\(key.start)-\(key.start + key.size - 1)"
        var headers = ["Range": "bytes=\(span)", "Accept-Encoding": "identity"]
        headers["If-Match"] = key.etag
        let reply = try await fetch("https://brouter.de/brouter/segments4/" + key.file, headers, key.size)
        if key.start == 0 && reply.status == 404 { return reply } // open water
        guard reply.status == 206, reply.body.count == key.size,
              reply.headers["content-range"]?.hasPrefix("bytes \(span)/") == true,
              let version = reply.headers["etag"], !version.isEmpty, key.etag == nil || key.etag == version else {
            throw HttpError()
        }
        return reply
    }

    /// Ranges of one file. What is missing and lies together travels in one request.
    private func read(_ keys: [RangeKey]) async throws -> [HttpReply] {
        try Task.checkCancellation()
        let now = Date()
        var jobs = [RangeKey: Task<HttpReply, Error>]()
        for key in keys { if let prior = cache[key], prior.expires > now { jobs[key] = prior.task } }
        for run in Self.runs(keys.filter { jobs[$0] == nil }) {
            let first = run[0], last = run[run.count - 1]
            let whole = RangeKey(file: first.file, start: first.start,
                                 size: last.start + last.size - first.start, etag: first.etag)
            guard (1...2_097_152).contains(whole.size) else { throw HttpError() }
            let load = Task { [fetch] in try await Self.get(whole, fetch) }
            for key in run {
                remove(key)
                while cache.count >= 6000 || bytes + key.size > 32_000_000 {
                    guard let oldest = cache.min(by: { $0.value.expires < $1.value.expires }) else { break }
                    remove(oldest.key)
                }
                let from = key.start - whole.start
                let job = key == whole ? load : Task {
                    let reply = try await load.value
                    return HttpReply(status: reply.status, headers: reply.headers,
                                     body: Data(reply.body.dropFirst(from).prefix(key.size)))
                }
                cache[key] = Entry(task: job, expires: now.addingTimeInterval(3600))
                bytes += key.size
                jobs[key] = job
            }
        }
        do {
            var replies = [HttpReply]()
            for key in keys {
                guard let job = jobs[key] else { throw HttpError() }
                replies.append(try await job.value)
            }
            return replies
        } catch {
            // A daily update invalidates both offset tables. Retry starts with a fresh header.
            for k in cache.keys where k.file == keys.first?.file && (k.etag == nil || keys.contains(k)) { remove(k) }
            throw error
        }
    }

    /// Where the roads of a section lie; nil: there are none.
    private func locate(_ id: RoadCell) async throws -> RangeKey? {
        let file = id.file
        let head = try await read(file, 0, 200)
        if head.status == 404 { return nil }
        guard head.body.bigEndian(0, 2) == 11 else { throw HttpError() }
        let version = head.headers["etag"]
        func degreeEnd(_ i: Int) -> Int { i < 0 ? 200 : head.body.bigEndian(8 * i + 2, 6) }
        let base = degreeEnd(id.degree - 1), end = degreeEnd(id.degree)
        if base == end { return nil }
        guard base >= 200, end >= base + 4096 else { throw HttpError() }
        let block = try await read(file, base, 4096, version).body
        func cellEnd(_ i: Int) -> Int { i < 0 ? 4096 : block.bigEndian(i * 4, 4) }
        let offset = cellEnd(id.index - 1), limit = cellEnd(id.index)
        guard cellEnd(1023) == end - base, offset >= 4096, limit >= offset, limit <= end - base else { throw HttpError() }
        if offset == limit { return nil }
        return RangeKey(file: file, start: base + offset, size: limit - offset, etag: version)
    }

    private var asked = Set<Int>()

    /// Bytes of roads in a section. The directories around it are asked for before the search gets
    /// there: one after another is slow.
    private func size(_ id: RoadCell) async throws -> Int {
        if asked.insert(id.x / 32 * 1000 + id.y / 32).inserted {
            for dx in [-32, 0, 32] {
                for dy in [-32, 0, 32] {
                    let next = RoadCell(x: id.x + dx, y: id.y + dy)
                    // The search asks again if it needs one that failed.
                    if (0...11519).contains(next.x) && (0...5759).contains(next.y) { Task { _ = try? await self.locate(next) } }
                }
            }
        }
        do { return try await locate(id)?.size ?? 0 }
        catch { return try await locate(id)?.size ?? 0 }
    }

    func guide(_ a: LatLon, _ b: LatLon, progress: @Sendable (Double) -> Void = { _ in }) async throws -> [RoadCell] {
        // The cache forgets directories: fetch them ahead again for every search.
        asked.removeAll()
        return try await RoadCell.overland(a, b, progress: progress) { try await self.size($0) }
    }

    func cell(_ id: RoadCell) async throws -> Data {
        guard let key = try await locate(id) else { return Data() }
        return try checked(key, try await read([key])[0].body)
    }

    private func checked(_ key: RangeKey, _ data: Data) throws -> Data {
        guard data.withUnsafeBytes({ longcut_valid_cell($0.bindMemory(to: UInt8.self).baseAddress, $0.count) }) == 1 else {
            remove(key)
            throw HttpError()
        }
        return data.dropLast(4)
    }

    /// Keep a stable order regardless of which request completed first.
    func packet(_ ids: [RoadCell], profile: Profile, country: String) async throws -> Data {
        try Self.packet(ids, try await sections(ids), profile: profile, country: country)
    }

    /// The roads of each section. `have` spares a repeated plan the ones it has read.
    /// `progress` goes from 0 to 1 while the missing ones arrive.
    func sections(_ ids: [RoadCell], have: [RoadCell: Data] = [:],
                  progress: @Sendable (Double) -> Void = { _ in }) async throws -> [RoadCell: Data] {
        var parts = have
        var wanted = [RangeKey: RoadCell]()
        var total = 4 + ids.reduce(0) { $0 + (have[$1].map { 12 + $0.count } ?? 0) }
        // Where everything lies comes first: the size is known before anything big is loaded.
        try await withThrowingTaskGroup(of: (RoadCell, RangeKey?).self) { group in
            var remaining = ids.filter { have[$0] == nil }.makeIterator()
            func next() {
                if let id = remaining.next() { group.addTask {
                    // A long trip needs hundreds of reads: one dropped connection must not end it.
                    do { return (id, try await self.locate(id)) }
                    catch { return (id, try await self.locate(id)) }
                } }
            }
            for _ in 0..<6 { next() }
            for try await (id, key) in group {
                try Task.checkCancellation()
                total += 12 + (key.map { $0.size - 4 } ?? 0)
                if let key { wanted[key] = id } else { parts[id] = Data() }
                next()
            }
        }
        guard total <= 96_000_000 else { throw CoreError(err: .tooFar) }
        var done = 0
        try await withThrowingTaskGroup(of: [(RoadCell, Data)].self) { group in
            var remaining = Self.runs(wanted.keys.sorted { ($0.file, $0.start) < ($1.file, $1.start) }).makeIterator()
            func next() {
                if let run = remaining.next() {
                    let cells = run.compactMap { wanted[$0] }
                    group.addTask { try await self.load(run, cells) }
                }
            }
            for _ in 0..<6 { next() }
            for try await loaded in group {
                try Task.checkCancellation()
                for (id, data) in loaded { parts[id] = data }
                done += loaded.count
                progress(Double(done) / Double(wanted.count))
                next()
            }
        }
        return parts
    }

    private func load(_ run: [RangeKey], _ ids: [RoadCell]) async throws -> [(RoadCell, Data)] {
        do {
            let replies = try await read(run)
            return try run.indices.map { (ids[$0], try checked(run[$0], replies[$0].body)) }
        } catch {
            // One by one, with fresh offsets: a dropped connection or the daily update.
            var out = [(RoadCell, Data)]()
            for id in ids { out.append((id, try await cell(id))) }
            return out
        }
    }

    /// `far` sections keep only their bigger roads: the core sees that in the top bit of x.
    static func packet(_ ids: [RoadCell], _ parts: [RoadCell: Data], profile: Profile, country: String,
                       far: (RoadCell) -> Bool = { _ in false }) throws -> Data {
        let mode: UInt8 = switch profile { case .foot: 0; case .bike: 1; case .car: 2; case .scooter: 3 }
        let iso = country.uppercased().utf8
        var packet = Data([0] + (iso.count == 2 ? Array(iso) : [45, 45]) + [mode])
        packet.reserveCapacity(ids.reduce(4) { $0 + 12 + (parts[$1]?.count ?? 0) })
        for id in ids {
            guard let data = parts[id] else { throw HttpError() }
            for n in [far(id) ? id.x | 1 << 31 : id.x, id.y, data.count] {
                withUnsafeBytes(of: UInt32(n).littleEndian) { packet.append(contentsOf: $0) }
            }
            packet.append(data)
        }
        return packet
    }
}
