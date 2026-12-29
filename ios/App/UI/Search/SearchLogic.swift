// What the search page decides: ui/search/Spots.kt and the pure part of SearchContent.kt and SearchPage.kt.
import Foundation

/// The answer to the request `q`; after an error there are no hits.
struct Found: Equatable {
    var q: String
    var hits: [Hit] = []
    var err: Err? = nil
}

/// What the online search says to the request `q`.
struct Web: Equatable {
    var q: String
    var hits: [OnlineHit] = []
    var busy = false
    var failed = false
}

/// How the hits are arranged: `top` is the very address or town the own map lacks, found online; `rest` is the web's other hits.
struct Ordered: Equatable {
    var top: [OnlineHit]
    var local: [Hit]
    var rest: [OnlineHit]
}

/// About 10 km in degrees: further from the street the map found, the same number is somebody else's.
private let SAME_PLACE = 0.1

/// The web's hits that are the asked address itself: the number `first` lacks, with its suffix, every word typed, and near it.
func exactOnline(_ q: String, _ first: Hit?, _ web: [OnlineHit]) -> [OnlineHit] {
    guard let first, let wanted = first.missing.flatMap(houseNumber) else { return [] }
    let east = cos(first.at[0] * .pi / 180)
    return web.filter {
        let street = $0.hit.kind == "address" ? $0.hit.name : String($0.hit.area.prefix { $0 != "," })
        return houseNumber(street) == wanted && covers(q, $0.hit)
            && hypot($0.hit.at[0] - first.at[0], ($0.hit.at[1] - first.at[1]) * east) < SAME_PLACE
    }
}

func order(_ q: String, _ local: [Hit], _ web: Web?) -> Ordered {
    // While the web is still being asked for a number, the neighbours would pass for the answer.
    if web?.busy == true && local.first?.missing != nil { return Ordered(top: [], local: [], rest: []) }
    let found = web?.hits ?? []
    // "Strand" means the beaches around, though a town far away is called so too.
    let town = ofOneKind(local) ? nil : found.first(where: \.town)
    let top = exactOnline(q, local.first, found) + [town].compactMap { $0 }
    // Where the own hits fit badly, only the first, else the web would lie far below.
    return Ordered(top: top, local: found.isEmpty || !needsOnline(q, local) ? local : Array(local.prefix(3)), rest: found.filter { !top.contains($0) })
}

/// The same in one list, with the web's source: for the car, which shows only a few rows.
func ranked(_ q: String, _ local: [Hit], _ web: Web?) -> [(Hit, Source?)] {
    let shown = order(q, local, web)
    let top: [(Hit, Source?)] = shown.top.map { ($0.hit, $0.source) }
    let own: [(Hit, Source?)] = shown.local.map { ($0, nil) }
    let rest: [(Hit, Source?)] = shown.rest.map { ($0.hit, $0.source) }
    return top + (webFirst(q, local) ? rest + own : own + rest)
}

/// What enter opens. The very address first; a hit that only matches part of the words is never opened blindly.
func enterTarget(_ q: String, _ local: [Hit], _ remote: [OnlineHit]) -> Hit? {
    let first = local.first
    if let exact = exactOnline(q, first, remote).first { return exact.hit }
    if first?.kind == "coordinate" { return first }
    if !needsOnline(q, local) { return ofOneKind(local) ? first : remote.first(where: \.town)?.hit ?? first }
    let fits = remote.filter { !$0.elsewhere && covers(q, $0.hit) }.map(\.hit)
    if let number = houseNumber(q), !remote.isEmpty {
        // The own map has the very street: the same number in another town is not meant.
        if let first, first.missing != nil, !first.partial { return nil }
        // Not every number is one of a house: "Terminal 2".
        return fits.first { $0.kind == "address" && houseNumber($0.name) == number }
            ?? fits.first { $0.kind != "address" && houseNumber($0.name)?.number == number.number }
    }
    if let hit = fits.first { return hit }
    if vague(q), let hit = remote.first?.hit { return hit }
    guard let first, remote.isEmpty, !first.partial, first.missing == nil, !webFirst(q, local) else { return nil }
    return first
}

/// The answer from the web; without a connection an empty one with `failed`.
func askOnline(_ q: String, _ near: LatLon?, _ lang: String, _ local: [Hit], fetch: Fetch = { try await get($0) }) async -> Web {
    do {
        return Web(q: q, hits: try await online(q, near, lang, local, fetch: fetch))
    } catch {
        return Web(q: q, failed: true)
    }
}

private let POSTCODE = #"(?<![\p{L}\d.])(?:[A-Z]{1,2}-)?\d{4,5}(?:\s?[A-Z]{2})?(?![\p{L}\d])"#

/// Somebody's address as a search text: street and town, the twin of `contactQuery` in data/PlacesFile.kt. The own maps
/// know no postcodes, and the country, if one stands in a line of its own, would only have to be matched.
func contactQuery(_ address: String) -> String {
    let around = CharacterSet(charactersIn: " ,")
    let lines = address.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: around) }.filter { !$0.isEmpty }
    if lines.count < 2 { return lines.first ?? "" }
    // The last number of that size is the postcode, one before it a house number: "1600 Amphitheatre Pkwy".
    let code = lines.lastIndex { $0.range(of: POSTCODE, options: .regularExpression) != nil } ?? 0
    let rest = lines.enumerated().dropFirst().map { i, line in
        i != code ? line : line.replacingOccurrences(of: POSTCODE, with: " ", options: .regularExpression)
            .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
            .trimmingCharacters(in: around)
    }.filter { !$0.isEmpty }
    let town = rest.count > 1 && !lines[lines.count - 1].contains(where: \.isNumber) ? rest.dropLast() : rest[...]
    // What begins with the postcode is the town: it stays, however much stands before it.
    let count = code > 2 && lines[code].range(of: "^" + POSTCODE, options: .regularExpression) != nil ? code : 2
    return ([lines[0]] + town.prefix(count)).joined(separator: ", ")
}

/// A link's "name, address" without the name: with it, a search service that lacks the place does not find the street either.
/// Nil if there is no such name. shortcut: a name behind the street or with a digit in it stays, change when that turns up often.
func addressOnly(_ text: String) -> String? {
    let parts = addressLines(text).components(separatedBy: "\n")
    guard var from = parts.firstIndex(where: { $0.contains(where: \.isNumber) }) else { return nil }
    // A street without a number still stands before the postcode.
    if from > 1, parts[from].range(of: "^" + POSTCODE, options: .regularExpression) != nil { from -= 1 }
    return from < 1 ? nil : contactQuery(parts[from...].joined(separator: "\n"))
}

extension Spot {
    var label: String { "spot_\(rawValue)" }
    /// Words the search finds the place by, besides its name.
    var words: String { "spot_\(rawValue)_words" }
    var icon: String { "ic_\(rawValue)" }
}

/// Which saved places the input means: from three letters on the start of a word in `names`.
func matchSpots(_ q: String, _ names: [Spot: String]) -> [Spot] {
    let typed = q.trimmingCharacters(in: .whitespaces).lowercased()
    if typed.count < 3 { return [] }
    return Spot.allCases.filter { spot in
        guard let name = names[spot]?.lowercased() else { return false }
        return name.split(separator: " ").contains { $0.hasPrefix(typed) } || name.hasPrefix(typed)
    }
}

/// The favourites the input means: from two letters on, any part of the own name.
func matchFavourites(_ q: String, _ all: [Hit]) -> [Hit] {
    let typed = q.trimmingCharacters(in: .whitespaces)
    return typed.count < 2 ? [] : all.filter { $0.name.localizedCaseInsensitiveContains(typed) }
}
