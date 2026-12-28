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

/// How the hits are arranged: `top` is the very address the own map lacks, found online; `rest` is the web's other hits.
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
    let top = exactOnline(q, local.first, found)
    // With hits from the web the own ones fit badly: only the first, else the web would lie far below.
    return Ordered(top: top, local: found.isEmpty ? local : Array(local.prefix(3)), rest: found.filter { !top.contains($0) })
}

/// What enter opens. The very address first; a hit that only matches part of the words is never opened blindly.
func enterTarget(_ q: String, _ local: [Hit], _ remote: [OnlineHit]) -> Hit? {
    if let exact = exactOnline(q, local.first, remote).first { return exact.hit }
    if local.first?.kind == "coordinate" { return local.first }
    if let number = houseNumber(q), !remote.isEmpty {
        // Leave ambiguous suggestions visible instead of starting at an unrelated house.
        return remote.first { $0.hit.kind == "address" && houseNumber($0.hit.name) == number && covers(q, $0.hit) }?.hit
    }
    if local.first?.partial == true { return remote.first { covers(q, $0.hit) }?.hit }
    return remote.first?.hit ?? local.first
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
