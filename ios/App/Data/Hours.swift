// The twin of data/Hours.kt: opening hours where no downloaded region has them, from OpenStreetMap through
// Overpass. It is only ever asked for a box, never for the point or a name.
import Foundation

/// Nil if it cannot be had: then nothing is known, and nothing is claimed.
typealias HoursFetch = @Sendable (String) async -> Data?

private actor Overpass {
    static let shared = Overpass()
    private var answers: [String: Data] = [:]

    func ask(_ query: String) async -> Data? {
        if let known = answers[query] { return known }
        var safe = CharacterSet.alphanumerics
        safe.insert(charactersIn: "-._~")
        let body = Data("data=\(query.addingPercentEncoding(withAllowedCharacters: safe) ?? "")".utf8)
        guard let reply = try? await request("https://overpass-api.de/api/interpreter", max: 4 << 20, method: "POST", body: body),
              reply.status == 200 else { return nil }
        if answers.count >= 20 { answers = [:] }
        answers[query] = reply.body
        return reply.body
    }
}

@Sendable func overpass(_ query: String) async -> Data? { await Overpass.shared.ask(query) }

/// Gates people walk through, and parks and cemeteries, as the packer takes them.
private let CLOSABLE = [
    #"node["barrier"~"^(gate|sliding_gate|wicket_gate|kissing_gate|turnstile|full-height_turnstile|entrance)$"]"#,
    #"node[!"barrier"]["entrance"]"#, #"node[!"barrier"]["door"]"#,
    #"wr["leisure"~"^(park|garden|nature_reserve)$"]"#, #"wr["landuse"="cemetery"]"#, #"wr["amenity"="grave_yard"]"#,
]

/// One box per half degree of sections. Far too many: only around `near`. Nil if even that is too much.
func closableQuery(_ ids: [RoadCell], near: [RoadCell]) -> String? {
    func tiles(_ list: [RoadCell]) -> [[RoadCell]] {
        Dictionary(grouping: list) { [$0.x / 16, $0.y / 16] }.sorted { ($0.key[1], $0.key[0]) < ($1.key[1], $1.key[0]) }.map(\.value)
    }
    var found = tiles(ids)
    if found.count > 40 { found = tiles(ids.filter { c in near.contains { abs($0.x - c.x) <= 5 && abs($0.y - c.y) <= 5 } }) }
    if found.isEmpty || found.count > 40 { return nil }
    let asked = found.map { tile in
        let x = tile.map(\.x), y = tile.map(\.y)
        let box = "(\(Double(y.min()!) / 32 - 90),\(Double(x.min()!) / 32 - 180),\(Double(y.max()! + 1) / 32 - 90),\(Double(x.max()! + 1) / 32 - 180))"
        return CLOSABLE.map { "\($0)[\"opening_hours\"]\(box);" }.joined()
    }
    return "[out:json][timeout:10];(\(asked.joined()));out geom;"
}

/// The section of a cell packet that tells the core which gates and parks along `ids` close (cells/src/cells.rs).
func hoursSection(_ ids: [RoadCell], near: [RoadCell], fetch: HoursFetch) async -> Data {
    guard let query = closableQuery(ids, near: near), let data = await fetch(query) else { return Data() }
    var section = Data()
    for n in [0, UInt32.max, UInt32(data.count)] { withUnsafeBytes(of: n.littleEndian) { section.append(contentsOf: $0) } }
    section.append(data)
    return section
}

/// A square of about 2 km around the place, its middle rounded to a few hundred metres.
func placesQuery(_ at: LatLon) -> String {
    let lat = (at[0] * 200).rounded() / 200, lon = (at[1] * 200).rounded() / 200
    return "[out:json][timeout:10];nwr[\"name\"][~\"^(opening_hours|website|contact:website)$\"~\".\"](\(lat - 0.01),\(lon - 0.015),\(lat + 0.01),\(lon + 0.015));out center tags;"
}

/// The very same name close by: a café or another branch must not speak for the place.
private func sameName(_ a: String, _ b: String) -> Bool {
    func words(_ s: String) -> Set<Substring> { Set(folded(s).split { !$0.isLetter && !$0.isNumber }) }
    let first = words(a)
    return !first.isEmpty && first == words(b)
}

private let SAME_M = 300.0

private func parsed(_ data: Data) -> [String: Any]? { (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] }

/// What OpenStreetMap says about a destination: its hours, or else at least where to look them up.
struct Mapped: Equatable {
    var spec: String?
    var website: String?
}

func matching(_ to: Hit, _ answer: Data) -> Mapped? {
    if to.kind == "address" || to.kind == "street" { return nil }
    guard let elements = parsed(answer)?["elements"] as? [[String: Any]] else { return nil }
    let found: [(away: Double, mapped: Mapped)] = elements.compactMap { e in
        let place = e["center"] as? [String: Any] ?? e
        guard let tags = e["tags"] as? [String: Any], let title = tags["name"] as? String, sameName(title, to.name),
              let lat = place["lat"] as? Double, let lon = place["lon"] as? Double else { return nil }
        let away = meters(to.at, [lat, lon])
        let mapped = Mapped(spec: tags["opening_hours"] as? String, website: tags["website"] as? String ?? tags["contact:website"] as? String)
        return away < SAME_M ? (away, mapped) : nil
    }
    return found.min { ($0.mapped.spec == nil ? 1 : 0, $0.away) < ($1.mapped.spec == nil ? 1 : 0, $1.away) }?.mapped
}

private let DAYS = ["Monday": "Mo", "Tuesday": "Tu", "Wednesday": "We", "Thursday": "Th", "Friday": "Fr", "Saturday": "Sa", "Sunday": "Su", "PublicHolidays": "PH"]
/// For hours that are there but cannot be taken at their word.
private let UNSURE = "?"

/// `openingHoursSpecification` of schema.org as `opening_hours`. Seasons and special days are not guessed at.
private func weekly(_ entries: [Any]) -> String {
    var order: [String] = []
    var days: [String: [String]] = [:]
    func clock(_ value: Any?) -> String? {
        guard let s = (value as? String).map({ String($0.prefix(5)) }), s.wholeMatch(of: #/\d\d:\d\d/#) != nil else { return nil }
        return s
    }
    for e in entries {
        guard let o = e as? [String: Any], o["validFrom"] == nil, o["validThrough"] == nil,
              let opens = clock(o["opens"]), let closes = clock(o["closes"]) else { return UNSURE }
        let on = o["dayOfWeek"] as? [String] ?? (o["dayOfWeek"] as? String).map { [$0] } ?? []
        if on.isEmpty { return UNSURE }
        for day in on {
            guard let short = DAYS[String(day.split(separator: "/").last ?? "")] else { return UNSURE }
            if days[short] == nil { order.append(short); days[short] = [] }
            // 00:00 to 00:00 is how a closed day is written.
            if opens != "00:00" || closes != "00:00" { days[short]?.append("\(opens)-\(closes == "00:00" || closes == "23:59" ? "24:00" : closes)") }
        }
    }
    if order.isEmpty { return UNSURE }
    return order.map { day in "\(day) \(days[day]!.isEmpty ? "off" : days[day]!.joined(separator: ","))" }.joined(separator: "; ")
}

/// The hours a web page states about itself as schema.org data. Nil unless it states exactly one set.
func schemaHours(_ html: String) -> String? {
    var found: Set<String> = []
    func walk(_ e: Any) {
        if let list = e as? [Any] { list.forEach(walk) }
        guard let o = e as? [String: Any] else { return }
        if let spec = o["openingHoursSpecification"] {
            found.insert(weekly(spec as? [Any] ?? [spec]))
        } else if let plain = o["openingHours"] {
            let lines = (plain as? [String] ?? (plain as? String).map { [$0] } ?? []).filter { !$0.allSatisfy(\.isWhitespace) }
            if !lines.isEmpty { found.insert(lines.joined(separator: "; ")) }
        }
        o.values.forEach(walk)
    }
    let block = #/<script[^>]*type\s*=\s*["']?application\/ld\+json["']?[^>]*>(.*?)<\/script>/#.ignoresCase().dotMatchesNewlines()
    for match in html.matches(of: block) {
        if let json = try? JSONSerialization.jsonObject(with: Data(match.output.1.utf8), options: .fragmentsAllowed) { walk(json) }
    }
    return found.count == 1 && found.first != UNSURE ? found.first : nil
}

/// Over https only, and no bare addresses: a map tag is written by anyone.
func pageOf(_ website: String) -> String? {
    var url = String(website.prefix { $0 != ";" }).trimmingCharacters(in: .whitespaces)
    if url.hasPrefix("http://") { url = "https://" + url.dropFirst(7) } else if !url.contains("://") { url = "https://" + url }
    guard url.hasPrefix("https://"), let host = URL(string: url)?.host, host.contains("."), host.contains(where: \.isLetter) else { return nil }
    return url
}

private func fromWebsite(_ website: String) async -> (spec: String, host: String)? {
    guard let url = pageOf(website), let data = (try? await get(url, max: 2 << 20)) ?? nil,
          let spec = schemaHours(String(decoding: data, as: UTF8.self)) else { return nil }
    return (spec, URL(string: url)?.host ?? "")
}

/// TomTom's next seven days as dated rules; days without a range are closed.
func tomtomSpec(_ hours: Any?) -> String? {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC")!
    /// Minutes since 1970 on the wall clock of the place.
    func time(_ value: Any?) -> Int? {
        guard let t = value as? [String: Any], let date = t["date"] as? String else { return nil }
        let parts = date.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, let day = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])) else { return nil }
        return Int(day.timeIntervalSince1970) / 60 + (t["hour"] as? Int ?? 0) * 60 + (t["minute"] as? Int ?? 0)
    }
    let spans: [(from: Int, to: Int)] = ((hours as? [String: Any])?["timeRanges"] as? [[String: Any]] ?? []).compactMap { r in
        guard let from = time(r["startTime"]), let to = time(r["endTime"]) else { return nil }
        return (from, to)
    }
    // An empty week is more likely missing data than a place shut for seven days.
    guard let earliest = spans.map(\.from).min() else { return nil }
    let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
    let day = 24 * 60
    return (0..<7).map { n in
        let start = (earliest / day + n) * day
        let open: [String] = spans.compactMap { from, to in
            // A range that started the day before and ends within the night belongs to that day.
            let a = max(0, from - start)
            let b = min(from / day == start / day ? 2 * day : day, to - start)
            let spilled = from < start && to - from / day * day <= 2 * day
            return b > a && a < day && !spilled ? String(format: "%02d:%02d-%02d:%02d", a / 60, a % 60, b / 60, b % 60) : nil
        }
        let date = calendar.dateComponents([.month, .day], from: Date(timeIntervalSince1970: Double(start * 60)))
        return "\(months[date.month! - 1]) \(String(format: "%02d", date.day!)) \(open.isEmpty ? "off" : open.joined(separator: ","))"
    }.joined(separator: "; ")
}

/// The hours in an answer of TomTom's search: of the very same name close by.
func tomtomHours(_ to: Hit, _ answer: Data) -> String? {
    for o in parsed(answer)?["results"] as? [[String: Any]] ?? [] {
        let poi = o["poi"] as? [String: Any]
        guard let name = poi?["name"] as? String, sameName(name, to.name), let position = o["position"] as? [String: Any],
              let lat = position["lat"] as? Double, let lon = position["lon"] as? Double, meters(to.at, [lat, lon]) < SAME_M else { continue }
        if let spec = tomtomSpec(poi?["openingHours"] ?? o["openingHours"]) { return spec }
    }
    return nil
}

/// The user's own key; TomTom wants it in the address, which is therefore never logged. The position is rounded.
private func fromTomtom(_ to: Hit, _ key: String) async -> String? {
    var safe = CharacterSet.alphanumerics
    safe.insert(charactersIn: "-._~")
    func escaped(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: safe) ?? "" }
    let lat = (to.at[0] * 1000).rounded() / 1000, lon = (to.at[1] * 1000).rounded() / 1000
    let url = "https://api.tomtom.com/search/2/search/\(escaped(to.name)).json?lat=\(lat)&lon=\(lon)&radius=500&idxSet=POI&limit=5&openingHours=nextSevenDays&key=\(escaped(key))"
    guard let data = (try? await get(url)) ?? nil else { return nil }
    return tomtomHours(to, data)
}

/// `opening_hours` of a destination, the country whose holidays count, and who says so.
struct Hours: Equatable, Sendable {
    var spec: String
    var country: String
    var source = OSM
}

let OSM = "OpenStreetMap"

/// Guidance asks every minute; the sources are asked twice an hour, to spare them and the user's free allowance.
private actor Known {
    static let shared = Known()
    private var found: [String: (at: Date, hours: Hours?)] = [:]

    func get(_ key: String) -> (Hours?)? {
        guard let entry = found[key], Date().timeIntervalSince(entry.at) < 30 * 60 else { return nil }
        return .some(entry.hours)
    }

    func put(_ key: String, _ hours: Hours?) {
        if found.count >= 50 { found = [:] }
        found[key] = (Date(), hours)
    }
}

/// From the downloaded region the place lies in; outside all of them from OpenStreetMap. Where that has no hours,
/// from the place's own `website` and, with the user's `tomtom` key, from TomTom. Nothing but the region if not `online`.
func hoursOf(_ core: Core, _ to: Hit, _ regions: [Meta], online: Bool, tomtom: String = "", website: String = "",
             fetch: HoursFetch = overpass) async -> Hours? {
    let key = "\(to.name)|\(to.at)|\(online)|\(!tomtom.isEmpty)|\(website)"
    if let known = await Known.shared.get(key) { return known }
    let found = await lookUp(core, to, regions, online: online, tomtom: tomtom, website: website, fetch: fetch)
    await Known.shared.put(key, found)
    return found
}

private func lookUp(_ core: Core, _ to: Hit, _ regions: [Meta], online: Bool, tomtom: String, website: String,
                    fetch: HoursFetch) async -> Hours? {
    let here = regions.filter { $0.covers(to.at) }
    var country = (to.countryCode ?? "").uppercased()
    var page = website
    if !here.isEmpty {
        // Saved places and wishes come without an id: it is looked up again by name.
        var id = to.id
        if id == nil { id = (try? await core.search(SearchReq(q: to.name, near: to.at, limit: 5)))?.first { $0.id != nil && meters($0.at, to.at) < 150 }?.id }
        if let id, let place = try? await core.place(PlaceReq(id: id)) {
            let region = id.split(separator: ":").first.map(String.init)
            country = here.first { $0.id == region }?.country ?? ""
            if !place.openingHours.isEmpty { return Hours(spec: place.openingHours, country: country) }
            if !place.website.isEmpty { page = place.website }
        }
    }
    if !online { return nil }
    if here.isEmpty, let answer = await fetch(placesQuery(to.at)), let mapped = matching(to, answer) {
        if let spec = mapped.spec { return Hours(spec: spec, country: country) }
        if let site = mapped.website, !site.isEmpty { page = site }
    }
    // Without a name nobody can be asked about it.
    if to.kind == "address" || to.kind == "street" { return nil }
    if let found = await fromWebsite(page) { return Hours(spec: found.spec, country: country, source: found.host) }
    if tomtom.isEmpty { return nil }
    return await fromTomtom(to, tomtom).map { Hours(spec: $0, country: country, source: "TomTom") }
}

private let SOON_S = 30 * 60

/// A destination that is `shut` on arrival, or shuts within half an hour of it. `next`: local time of that change, may be empty.
struct Closing: Equatable, Sendable {
    var shut: Bool
    var next: String
}

/// `arrival` is the wall clock at the destination, as `localTime` gives `next`.
func closing(_ open: Open, _ next: String?, wallArrival: Int) -> Closing? {
    if open == .closed { return Closing(shut: true, next: next ?? "") }
    guard open == .open, let next, let at = localTime(next), at - wallArrival <= SOON_S else { return nil }
    return Closing(shut: false, next: next)
}

func closingAt(_ core: Core, _ hours: Hours, _ at: LatLon, arrival: Int, zone: TimeZone) async -> Closing? {
    guard let s = try? await core.hours(HoursReq(spec: hours.spec, time: arrival, tzS: zone.offset(at: arrival), country: hours.country, at: at)) else { return nil }
    return closing(s.open, s.next, wallArrival: wall(arrival, zone))
}
