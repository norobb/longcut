// The twin of geo/GeoLink.kt: destinations from `geo:` and `google.navigation:` links, and from map links as in data/PlacesFile.kt.
import Foundation

/// A destination from a link: a point, then `text` is its name, else `text` is what to search for.
struct GeoTarget: Equatable {
    var at: LatLon? = nil
    var text: String? = nil
}

private let COORDS = #"^\s*([+-]?[0-9]+(?:\.[0-9]+)?)\s*,\s*([+-]?[0-9]+(?:\.[0-9]+)?)\s*$"#
private let NAMED = #"^([^()]*)(?:\((.*)\))?$"#
private let MAX_TEXT = 200

/// The groups of each match in `s`; "" for a group that did not take part.
private func matches(_ pattern: String, _ s: String) -> [[String]] {
    guard let re = try? NSRegularExpression(pattern: pattern, options: .dotMatchesLineSeparators) else { return [] }
    return re.matches(in: s, range: NSRange(s.startIndex..., in: s)).map { m in
        (0..<m.numberOfRanges).map { i in Range(m.range(at: i), in: s).map { String(s[$0]) } ?? "" }
    }
}

/// The groups of the first match.
private func groups(_ pattern: String, _ s: String) -> [String]? { matches(pattern, s).first }

private func point(_ s: String) -> LatLon? {
    guard let g = groups(COORDS, s), let lat = Double(g[1]), let lon = Double(g[2]),
          (-90...90).contains(lat), (-180...180).contains(lon) else { return nil }
    return [lat, lon]
}

/// As Java's URLDecoder: "+" is a space, a broken escape makes it useless.
private func decoded(_ s: String) -> String? { s.replacingOccurrences(of: "+", with: " ").removingPercentEncoding }

/// Nil for everything that is no usable destination.
func parseGeo(_ uri: String) -> GeoTarget? {
    guard let colon = uri.firstIndex(of: ":") else { return nil }
    let scheme = uri[..<colon].lowercased()
    var rest = String(uri[uri.index(after: colon)...])
    var head = "", params = ""
    switch scheme {
    case "geo":
        if let mark = rest.firstIndex(of: "?") {
            head = String(rest[..<mark])
            params = String(rest[rest.index(after: mark)...])
        } else {
            head = rest
        }
    case "google.navigation":
        if rest.hasPrefix("?") { rest.removeFirst() }
        params = rest
    default:
        return nil
    }
    var q: String? = nil
    if let part = params.split(separator: "&", omittingEmptySubsequences: false).first(where: { $0.hasPrefix("q=") }) {
        guard let said = decoded(String(part.dropFirst(2))) else { return nil }
        q = said.trimmingCharacters(in: .whitespacesAndNewlines)
    }
    if let q, !q.isEmpty {
        if let named = groups(NAMED, q), groups(COORDS, named[1]) != nil {
            guard let at = point(named[1]) else { return nil }
            let name = String(named[2].trimmingCharacters(in: .whitespacesAndNewlines).prefix(MAX_TEXT))
            return GeoTarget(at: at, text: name.isEmpty ? nil : name)
        }
        return GeoTarget(text: String(q.prefix(MAX_TEXT)))
    }
    // Behind the coordinate there may be a height (`,z`) and `;crs=…;u=…`.
    let first = head.split(separator: ";", omittingEmptySubsequences: false).first.map(String.init) ?? ""
    let at = first.split(separator: ",", omittingEmptySubsequences: false).prefix(2).joined(separator: ",")
    // 0,0 is only the placeholder before a search.
    guard let p = point(at), p[0] != 0 || p[1] != 0 else { return nil }
    return GeoTarget(at: p)
}

private let NUM = #"(-?\d{1,3}\.\d+)"#
/// In the order of how exactly they name the place: its own pin, a query, the middle of the view unless the link searches for something in it.
private let LINKS = ["!3d\(NUM)!4d\(NUM)", #"[?&/](?:q|query|ll|destination|daddr|search|viewpoint)[=/](?:loc:)?"# + NUM + #",\+?\s?"# + NUM, #"(?:/@|^(?!.*[?&]q(?:uery)?=).*[?&]center=)\#(NUM),\#(NUM)"#]

private let STOP = "^\(NUM),\\s*\(NUM)$"
/// A stop of a way, longitude first.
private let PIN = "!1d\(NUM)!2d\(NUM)"

/// The stops a link to a way names, as they stand there.
private func stops(_ link: String) -> [String] {
    guard let dir = link.range(of: "/maps/dir/") else { return [] }
    let parts = link[dir.upperBound...].prefix { $0 != "?" }.split(separator: "/").map(String.init)
    return Array(parts.prefix { s in !["@", "am=", "data="].contains { s.hasPrefix($0) } })
}

/// 0,0 stands for no place.
private func place(_ lat: String, _ lon: String) -> LatLon? {
    guard let at = point("\(lat),\(lon)"), at[0] != 0 || at[1] != 0 else { return nil }
    return at
}

/// The point a map link names itself. Short links (maps.app.goo.gl) hold none: `longLink` asks where they lead.
func linkPoint(_ link: String) -> LatLon? {
    let s = decoded(link) ?? link
    let way = stops(link)
    if let to = way.last.flatMap(decoded), let g = groups(STOP, to) { return place(g[1], g[2]) }
    // Only with one pair per stop is the last pair the destination: a way may have further points, and stops without a pair.
    let pins = matches(PIN, s)
    if pins.count == way.count, let g = pins.last { return place(g[2], g[1]) }
    // The view of a search or of a way shows where one looked, not the place.
    let named = s.contains("/maps/search/") || s.contains("/maps/dir/") ? Array(LINKS.dropLast()) : LINKS
    for pattern in named {
        if let g = groups(pattern, s), let at = place(g[1], g[2]) { return at }
    }
    return nil
}

private let URL_TEXT = #"https?://\S+"#

func hasLink(_ text: String) -> Bool { text.range(of: URL_TEXT, options: .regularExpression) != nil }

/// What closes a bracket or a sentence behind a link is not part of it.
private func links(_ text: String) -> [String] {
    matches(URL_TEXT, text).map { g in
        var link = g[0]
        while let end = link.last, ")]>.,;".contains(end) { link.removeLast() }
        return link
    }
}

private let TLD = #"(?:com|cat|(?:com?\.)?[a-z]{2})"#
private let MAPS = #"(?i)^https?://(?:(?:www\.)?google\.\#(TLD)/maps|maps\.google\.\#(TLD)|maps\.app\.goo\.gl|goo\.gl/maps|maps\.apple(?:\.com)?)(?=[/?]|$)"#
/// The only two addresses that are ever asked.
private let SHORT = #"(?i)^https?://((?:maps\.app\.goo\.gl|goo\.gl/maps)/[A-Za-z0-9_-]+)"#
/// Google's pages that only stand in front of another one. The bounds keep a made-up text from stopping the app.
private let WRAPPED = #"(?i)https?://(?:consent\.google\.\#(TLD)/[^\s?]{0,200}|(?:www\.)?google\.\#(TLD)/url)\?(?:\S{0,2000}?&)?(?:continue|q|url)=([^&#\s]+)\S*"#

private func unwrapped(_ text: String) -> String {
    matches(WRAPPED, text).reduce(text) { said, g in decoded(g[1]).map { said.replacingOccurrences(of: g[0], with: $0) } ?? said }
}

/// The first link to Google or Apple Maps in a text.
func mapLink(_ text: String) -> String? { links(unwrapped(text)).first { groups(MAPS, $0) != nil } }

private func short(_ link: String) -> String? { groups(SHORT, link).map { "https://" + $0[1] } }

/// The short Google link in a text, without what Google hung on to it about how it was shared.
func shortLink(_ text: String) -> String? { mapLink(text).flatMap(short) }

/// How a short link is asked where it leads, so that tests can answer.
typealias NextHop = @Sendable (String) async throws -> String?

/// `text` with the short Google link in it replaced by where that leads. Asks Google, so only for a link somebody pasted.
/// Unchanged if it leads nowhere or to no map: such an address is neither asked nor opened.
func longLink(_ text: String, next: NextHop = { try await location($0) }) async throws -> String {
    guard let link = mapLink(text), var at = short(link) else { return text }
    for _ in 0..<3 {
        guard let answer = try await next(at) else { return text }
        let to = unwrapped(answer)
        if groups(MAPS, to) == nil { return text }
        if let again = short(to) {
            at = again
            continue
        }
        let said = unwrapped(text)
        guard let range = said.range(of: link) else { return text }
        return said.replacingCharacters(in: range, with: to)
    }
    return text
}

private let LINK_TEXT = #"[?&](?:q|query|destination|daddr)=(?!place_id:)([^&#]+)|/maps/(?:place|search)/([^/@?#]+)"#

/// What a link of Google or Apple Maps without a point searches for.
private func linkText(_ link: String) -> String? {
    if let to = stops(link).last { return decoded(to) }
    return groups(LINK_TEXT, link)?.dropFirst().first { !$0.isEmpty }.flatMap(decoded)
}

/// Where a pasted text leads: the point of its map or `geo:` link, else what to search for. A short link says nothing itself,
/// but map apps put name and address in front of it. Nil without a link, or if it names nothing. What stands in front of any
/// other link is no place but somebody's message, and must not go to a search service.
func mapTarget(_ text: String) -> GeoTarget? {
    if let target = parseGeo(text.trimmingCharacters(in: .whitespacesAndNewlines)) { return target }
    let plain = unwrapped(text)
    guard let link = mapLink(plain) ?? links(plain).first, let range = plain.range(of: link) else { return nil }
    let lines = plain[..<range.lowerBound].components(separatedBy: .newlines)
        .map { $0.trimmingCharacters(in: CharacterSet(charactersIn: " ,\t")) }.filter { !$0.isEmpty }
    if let at = linkPoint(link) {
        let named = (groups("/place/([^/@]+)", link)?[1] ?? stops(link).last).flatMap(decoded).flatMap { groups(STOP, $0) == nil ? $0 : nil }
        let name = clean(lines.first ?? named, max: 80)
        return GeoTarget(at: at, text: name.isEmpty ? nil : name)
    }
    if groups(MAPS, link) == nil { return nil }
    let asked = clean(linkText(link), max: MAX_TEXT)
    let said = asked.isEmpty ? clean(lines.joined(separator: ", "), max: MAX_TEXT) : asked
    return said.isEmpty ? nil : GeoTarget(text: said)
}
