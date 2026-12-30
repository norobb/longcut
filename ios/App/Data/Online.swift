// The online search, the twin of data/Online.kt: Photon, and for numbers in Spain CartoCiudad.
import Foundation

enum Source: Sendable {
    case photon, carto
    var title: String { self == .photon ? "Photon" : "CartoCiudad" }
}

struct OnlineHit: Sendable, Hashable {
    var hit: Hit
    var source: Source
    /// A town of the very name typed that goes before what the own maps found.
    var town = false
    /// The postcode typed belongs to another place, so it is never opened by itself.
    var elsewhere = false
}

/// Kinds of street are written differently per language and say nothing about whether a hit fits.
let STREETS: Set<String> = ["calle", "carrer", "avenida", "avinguda", "plaza", "placa", "camino", "cami", "street", "road", "avenue", "strasse", "straße", "platz", "weg"]

/// Lower case without accents.
func folded(_ s: String) -> String {
    let marks = s.lowercased().decomposedStringWithCanonicalMapping.unicodeScalars.filter {
        ![.nonspacingMark, .spacingMark, .enclosingMark].contains($0.properties.generalCategory)
    }
    return String(String.UnicodeScalarView(marks))
}

/// Pattern and replacement: ß=ss, "Donald's"=donalds, "C&A"=ca, "Mc Donalds"=mcdonalds, ü=ue=u, ...straße=...str, Hbf=Bahnhof.
private let PLAIN: [(String, String)] = [
    ("ß", "ss"), ("ł", "l"), ("ø", "o"), ("ı", "i"),
    (#"['’´`]s(?!\p{L})"#, "s"),
    (#"(?<![\p{L}\d])(\p{L})[^\p{L}\d]+(?=\p{L}(?![\p{L}\d]))"#, "$1"),
    (#"(?<!\p{L})mc (?=\p{L})"#, "mc"),
    ("(?<=[aou])e", ""),
    (#"strasse(?!\p{L})"#, "str"),
    (#"(?<!\p{L})(?:hbf|bhf|hauptbahnhof)(?!\p{L})"#, "bahnhof"),
]

/// As the core compares words.
private func plain(_ s: String) -> String {
    PLAIN.reduce(folded(s)) { $0.replacingOccurrences(of: $1.0, with: $1.1, options: .regularExpression) }
}

private func tokens(_ plain: String) -> [String] { plain.split { !($0.isLetter || $0.isNumber) }.map(String.init) }

/// Words that tell no two places apart: little ones, kinds of street, legal forms.
private let FILLERS: Set<String> = {
    let small = "de del della dei di da do dos das du des la le les el els los las lo il gli e et und and y i of the to at der die den dem am an im in zu zum zur auf "
        + "bei vom von van het een ten ter au aux sur em na no ul al nr num san sant santa sta sto st str av avd avda ave pl pza plz ctra cra cl rd sq rue via "
        + "paseo passeig carretera partida pasaje passatge usa uk co cie gmbh mbh kg kgaa ag ohg"
    return Set((Array(STREETS) + small.split(separator: " ").map(String.init)).map(plain))
}()

private func words(_ q: String) -> [String] {
    tokens(plain(q)).filter { $0.count >= 2 && $0.allSatisfy(\.isLetter) && !FILLERS.contains($0) }
}

/// Short words the core knows itself, as a kind of place or in another spelling (KINDS, TRADES and SAME in core/src/search.rs).
/// They stand in no name and are no brand either: "Bar Soho" is the bar Soho.
private let KNOWN = Set("ada atm avm bar bay bus cap cim dom eis far gar gol gym ijs ile kap klo koy lac pic pub see uni vet wc zob zoo av avd cno dr gen nou pda pg pje pso rio riu trv urb".split(separator: " ").map(String.init))

/// Text to look words up in: long ones anywhere, "Rathaus Markt" is the Rathausmarkt; short ones only whole, "Obi" is no Obinger Weg.
private struct Words {
    let own: Set<String>
    private let all: String

    init(_ text: String) {
        all = plain(text)
        own = Set(tokens(all))
    }

    func contains(_ w: String) -> Bool { w.count < 4 ? own.contains(w) : all.contains(w) }
}

private func top(_ local: [Hit]) -> Words { Words(local.prefix(3).map { "\($0.name) \($0.area)" }.joined(separator: "\n")) }

/// A kind such as "beach": all the same, even if none is called so.
func ofOneKind(_ local: [Hit]) -> Bool {
    let top = local.prefix(3)
    guard top.count > 1, let kind = top.first?.kind, !["address", "street", "place"].contains(kind) else { return false }
    return top.allSatisfy { $0.kind == kind }
}

/// A short name that only begins a word on the map: "dm" and the Dmitri-Schule.
private func lookalike(_ words: [String], _ local: [Hit]) -> Bool {
    let own = top(local).own
    return words.contains { w in w.count < 4 && !KNOWN.contains(w) && !own.contains(w) && own.contains { $0.hasPrefix(w) } }
}

/// What the own maps have fits worse than the web. The last word may still be growing.
func webFirst(_ q: String, _ local: [Hit]) -> Bool {
    local.first?.partial == true || houseNumber(q) == nil && lookalike(Array(words(q).dropLast()), local)
}

/// Only when the own maps have nothing fitting: nothing, the house number is missing, or a word of the input
/// stands in none of the first hits. The fuzzy search otherwise always finds something.
func needsOnline(_ q: String, _ local: [Hit]) -> Bool {
    guard let first = local.first else { return true }
    if first.missing != nil || first.partial { return true }
    if first.kind == "coordinate" { return false }
    let numbers = houses(q).map(\.number)
    let named = local.prefix(3).flatMap { $0.name.split { !("0"..."9").contains($0) }.map(String.init) }
    if !numbers.isEmpty && !numbers.contains(where: named.contains) { return true }
    let asked = words(q).filter { numbers.isEmpty || $0.count >= 4 }
    if lookalike(asked, local) { return true }
    if ofOneKind(local) { return false }
    let names = top(local)
    return asked.contains { !KNOWN.contains($0) && !names.contains($0) }
}

/// Could be a town the own maps lack: then only towns of exactly that name are asked for, whatever else the maps found.
func asksTown(_ q: String, _ local: [Hit]) -> Bool {
    !q.contains(where: \.isNumber) && q.split(whereSeparator: \.isWhitespace).count <= 4
        && !local.contains { $0.kind == "place" && bare($0.name) == bare(q) }
}

/// Whether the text goes online at all.
func wantsOnline(_ q: String, _ local: [Hit]) -> Bool {
    q.trimmingCharacters(in: .whitespacesAndNewlines).count >= 3 && (needsOnline(q, local) || asksTown(q, local))
}

private func bare(_ name: String) -> [String] { tokens(plain(String(name.prefix { $0 != "(" }))) }

/// What follows the short name of a town in its full one: Frankfurt am Main, Palma de Mallorca.
private let AFTER: Set<String> = ["am", "an", "im", "in", "ob", "bei", "vor", "auf", "de", "del", "sur", "sous"]

private func sameTown(_ q: String, _ name: String) -> Bool {
    let typed = bare(q), full = bare(name)
    return !typed.isEmpty && full.starts(with: typed) && (full.count == typed.count || AFTER.contains(full[typed.count]))
}

private let LANGS = ["en", "de", "es", "ca", "fr", "it", "pt", "nl", "pl", "tr"]

/// Where the own maps have an answer, a smaller town further away than this many metres is hardly what was meant.
private let TOWN_M = 400_000.0

/// The words of a country's name in every language of the app: Photon answers in one, people type another.
private func countryWords(_ code: String?) -> Set<String> {
    guard let code, code.count == 2 else { return [] }
    return Set(LANGS.flatMap { tokens(plain(Locale(identifier: $0).localizedString(forRegionCode: code.uppercased()) ?? "")) })
}

/// Every telling word of `q` stands in the name or area of `h`, and not all in the area: safe to open on enter.
func covers(_ q: String, _ h: Hit) -> Bool {
    let text = Words("\(h.name) \(h.area)")
    let typed = words(q)
    let address = houseNumber(q) != nil
    if !address && !typed.isEmpty {
        let name = Words(h.name)
        if !typed.contains(where: name.contains) { return false }
    }
    // "Terminal 2" is no Terminalstraße 2.
    if h.kind == "address" && plain(h.name).range(of: #"\p{L}str(?!\p{L})"#, options: .regularExpression) != nil && !plain(q).contains("str") { return false }
    // Stations are often called like their town alone.
    let station = h.kind == "station" && words(h.name).allSatisfy(typed.contains)
    let open = typed.filter { w in !text.contains(w) && !(address && w.count < 4) && !(station && w == "bahnhof") }
    return open.isEmpty || countryWords(h.countryCode).isSuperset(of: open)
}

/// Nothing in `q` can tell a right hit from a wrong one: a single word may be a typo or a name in another language.
func vague(_ q: String) -> Bool {
    let typed = words(q)
    return typed.isEmpty || typed.count == 1 && typed[0].count >= 4
}

/// The rough area for the request: rounded to 0.1°.
func coarse(_ at: LatLon) -> LatLon { at.map { ($0 * 10).rounded() / 10 } }

/// Spain with the Balearics, and the Canaries.
func inSpain(_ at: LatLon) -> Bool {
    (35.9...43.9).contains(at[0]) && (-9.4...4.4).contains(at[1]) || (27.5...29.5).contains(at[0]) && (-18.3 ... -13.3).contains(at[1])
}

/// `tag` narrows to an OSM tag as Photon writes it, `shop:butcher` or `:restaurant`; `layer` to a kind of place, `city`.
func photonUrl(_ q: String, _ near: LatLon?, _ lang: String, limit: Int = 6, tag: String? = nil, layer: String? = nil) -> String {
    var url = "https://photon.komoot.io/api?q=\(enc(q))&limit=\(limit)"
    if let tag { url += "&osm_tag=\(enc(tag))" }
    if let layer { url += "&layer=\(layer)" }
    if let near = near.map(coarse) { url += "&lat=\(near[0])&lon=\(near[1])" }
    // The service refuses other languages; without one the names are those of the place.
    if ["de", "en", "fr"].contains(lang) { url += "&lang=\(lang)" }
    return url
}

/// Around a point, in kilometres, and the most Photon gives.
let NEAR_KM = 15
let NEAR_MOST = 50

/// The places with an OSM `tag` within `NEAR_KM`, nearest first; the point is rounded as everywhere.
func photonNear(_ at: LatLon, tag: String, _ lang: String) -> String {
    let near = coarse(at)
    let url = "https://photon.komoot.io/reverse?radius=\(NEAR_KM)&limit=\(NEAR_MOST)&osm_tag=\(enc(tag))&lat=\(near[0])&lon=\(near[1])"
    return ["de", "en", "fr"].contains(lang) ? url + "&lang=\(lang)" : url
}

/// Commas confuse the service: without "Calle" it would then find no house number.
func cartoUrl(_ q: String) -> String {
    let spaced = q.replacingOccurrences(of: #"[,\s]+"#, with: " ", options: .regularExpression).trimmingCharacters(in: .whitespaces)
    return "https://www.cartociudad.es/geocoder/api/geocoder/candidates?limit=10&q=" + enc(spaced)
}

struct HouseNumber: Equatable {
    var number: Int
    var suffix: String
}

private struct House {
    var range: Range<String.Index>
    var number: String
    var suffix: String
}

private func houses(_ q: String) -> [House] {
    let pattern = #"(?<![\p{L}\d])(\d{1,4})(?:\s?[-/]?\s?([A-Za-z]))?(?![\p{L}\d])"#
    guard let house = try? NSRegularExpression(pattern: pattern) else { return [] }
    return house.matches(in: q, range: NSRange(q.startIndex..., in: q)).compactMap { m in
        guard let range = Range(m.range, in: q), let digits = Range(m.range(at: 1), in: q) else { return nil }
        return House(range: range, number: String(q[digits]), suffix: Range(m.range(at: 2), in: q).map { q[$0].uppercased() } ?? "")
    }
}

/// The last house number of the input with its suffix, such as "10D".
func houseNumber(_ q: String) -> HouseNumber? {
    guard let last = houses(q).last, let number = Int(last.number) else { return nil }
    return HouseNumber(number: number, suffix: last.suffix)
}

/// A postcode as in Spain, Germany, France or Italy: five digits at the end of the match.
private let POSTCODE = #"(?<![\p{L}\d])(?:[A-Z]{1,2}-)?\d{5}(?![\p{L}\d])"#

private func postcode(_ q: String) -> String? { q.range(of: POSTCODE, options: .regularExpression).map { String(q[$0].suffix(5)) } }

/// A JSON number; a string or a boolean is none.
func jsonNumber(_ v: Any?) -> Double? {
    guard let n = v as? NSNumber else { return nil }
    let type = String(cString: n.objCType)
    return type == "c" || type == "B" ? nil : n.doubleValue
}

private func point(_ lat: Double?, _ lon: Double?) -> LatLon? {
    guard let lat, let lon, (-90...90).contains(lat), (-180...180).contains(lon), lat != 0 || lon != 0 else { return nil }
    return [lat, lon]
}

private let SIGHT_VALUES: Set<String> = [
    "beach", "bay", "viewpoint", "peak", "park", "nature_reserve", "water", "castle", "lighthouse", "museum", "church", "monument", "ruins", "attraction",
    "cafe", "restaurant", "fast_food", "bar", "bakery", "supermarket", "pharmacy", "toilets", "station", "waterfall",
]

/// An answer with what `Hit` does not hold: `type` is Photon's, `value` OSM's.
private struct Feature {
    var hit: Hit
    var type: String? = nil
    var value: String? = nil
    var city: String? = nil
    var postcode: String? = nil
}

/// Of `parts` those that `q` names and `known` lacks: they show why it is a hit, and `covers` sees them.
private func mentioned(_ q: String, _ known: String, _ parts: [String?]) -> [String] {
    let text = Words(known)
    let open = words(q).filter { !text.contains($0) }
    return parts.compactMap { $0 }.filter { part in
        let found = Words(part)
        return open.contains { found.contains($0) }
    }
}

func parsePhoton(_ bytes: Data, number: HouseNumber? = nil) -> [Hit] { features(bytes, number, "").map(\.hit) }

private func features(_ bytes: Data, _ number: HouseNumber?, _ q: String) -> [Feature] {
    let root = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any]
    return (root?["features"] as? [Any] ?? []).compactMap { f -> Feature? in
        let feature = f as? [String: Any]
        guard let c = (feature?["geometry"] as? [String: Any])?["coordinates"] as? [Any], c.count >= 2,
              let at = point(jsonNumber(c[1]), jsonNumber(c[0])),
              let p = feature?["properties"] as? [String: Any] else { return nil }
        func word(_ k: String) -> String? {
            let s = clean(p[k] as? String)
            return s.isEmpty ? nil : s
        }
        let joined = [word("street"), word("housenumber")].compactMap { $0 }.joined(separator: " ")
        let address: String? = joined.isEmpty ? nil : joined
        // Photon can rank a business with a similar name above the requested building.
        let numbered = number != nil && word("housenumber").flatMap(houseNumber) == number && word("street") != nil
        guard let name = numbered ? address : (word("name") ?? address) else { return nil }
        let value = word("osm_value")
        let kind: String
        if numbered {
            kind = "address"
        } else if word("type") == "street" {
            kind = "street"
        } else if let value, SIGHT_VALUES.contains(value) {
            kind = value
        } else if word("name") == nil || word("type") == "house" && word("name") == address {
            kind = "address"
        } else {
            kind = "place"
        }
        let street = address == name ? nil : address
        let town = word("city") ?? word("district") ?? word("county") ?? word("state")
        let more = mentioned(q, "\(name) \(street ?? "") \(town ?? "")",
                             [numbered ? word("name") : nil, word("locality"), word("district"), word("county"), word("state")])
        var area: [String] = []
        for part in [street].compactMap({ $0 }) + more + [town, word("country")].compactMap({ $0 }) where !area.contains(part) {
            area.append(part)
        }
        let hit = Hit(name: name, area: clean(area.joined(separator: ", ")), kind: kind, at: at, countryCode: word("countrycode"))
        return Feature(hit: hit, type: word("type"), value: value, city: word("city"), postcode: word("postcode"))
    }
}

/// "CALLE MARQUES DE CAMPO 10" -> "Calle Marques de Campo 10"; the last word can be a suffix of the house.
private func titled(_ s: String) -> String {
    let parts = s.lowercased().split(separator: " ", omittingEmptySubsequences: false).map(String.init)
    let small: Set<String> = ["de", "del", "la", "las", "el", "els", "les", "dels", "y", "i"]
    return parts.enumerated().map { i, w in
        i >= 1 && i < parts.count - 1 && small.contains(w) ? w : w.prefix(1).uppercased() + w.dropFirst()
    }.joined(separator: " ")
}

/// In the order of `key`, and as before where it is the same.
private func sorted<T>(_ list: [T], _ key: (T) -> Double) -> [T] {
    list.enumerated().map { (key($0.element), $0.offset, $0.element) }.sorted { ($0.0, $0.1) < ($1.0, $1.1) }.map(\.2)
}

/// Only house numbers with the asked number: the service otherwise answers with any neighbour.
/// If the suffix does not exist, all with the same number remain to choose from (10, 10 A).
func parseCarto(_ bytes: Data, _ wanted: HouseNumber, _ near: LatLon?) -> [Hit] { portals(bytes, wanted, near, "").map(\.hit) }

private func portals(_ bytes: Data, _ wanted: HouseNumber, _ near: LatLon?, _ q: String) -> [Feature] {
    guard let list = (try? JSONSerialization.jsonObject(with: bytes)) as? [Any] else { return [] }
    let found = list.compactMap { e -> (ext: String, found: Feature)? in
        guard let o = e as? [String: Any], o["type"] as? String == "portal",
              jsonNumber(o["portalNumber"]).flatMap({ Int(exactly: $0.rounded(.towardZero)) }) == wanted.number,
              let at = point(jsonNumber(o["lat"]), jsonNumber(o["lng"])) else { return nil }
        let muni = clean(o["muni"] as? String)
        let ext = clean(o["extension"] as? String, max: 4).uppercased()
        var address = clean(o["address"] as? String)
        // "CALLE MAYOR 3, Barrio (Villa)", or without a district "CALLE MAYOR 3 (Villa)".
        if let comma = address.lastIndex(of: ",") { address = String(address[..<comma]) }
        let name = titled(address.replacingOccurrences(of: #"\s*\([^()]*\)$"#, with: "", options: .regularExpression))
        let area = mentioned(q, "\(name) \(muni)", [clean(o["poblacion"] as? String), clean(o["province"] as? String)]) + [muni]
        let hit = Hit(name: name, area: area.joined(separator: ", "), kind: "address", at: at, countryCode: "ES")
        return (ext, Feature(hit: hit, city: muni, postcode: o["postalCode"] as? String))
    }
    let exact = found.filter { $0.ext == wanted.suffix }
    let chosen = (exact.isEmpty ? found.enumerated().sorted { ($0.element.ext, $0.offset) < ($1.element.ext, $1.offset) }.map(\.element) : exact).map(\.found)
    func far(_ h: Hit) -> Double { near.map { hypot(h.at[0] - $0[0], (h.at[1] - $0[1]) * cos($0[0] * .pi / 180)) } ?? 0 }
    return Array(sorted(chosen) { far($0.hit) }.prefix(5))
}

private let SPAIN = countryWords("ES")

/// What to ask CartoCiudad one after the other, until a house has the number. A postcode, province or country behind the
/// address makes it lose the number; as a filter the postcode helps. `town` is the one the own map knows the street in.
private func cartoUrls(_ q: String, _ town: String) -> [String] {
    let text = q.replacingOccurrences(of: POSTCODE, with: " ", options: .regularExpression)
    guard let house = houses(text).last else { return [] }
    let before = String(text[..<house.range.lowerBound]).trimmingCharacters(in: CharacterSet(charactersIn: " ,"))
    let after = text[house.range.upperBound...].split(separator: ",").map { part in
        part.split(separator: " ").map(String.init).filter { !SPAIN.contains(plain($0)) }.joined(separator: " ")
    }.filter { !$0.isEmpty }
    // "3 Calle Mayor, Villa": the number can stand first.
    let street = "\(before.isEmpty ? after.first ?? "" : before) \(text[house.range])"
    let known: String? = town.isEmpty || q.localizedCaseInsensitiveContains(town) ? nil : town
    var urls: [String] = []
    if let code = postcode(q) { urls.append(cartoUrl(street) + "&cod_postal_filter=\(code)") }
    if let typed = after.dropFirst(before.isEmpty ? 1 : 0).first ?? known { urls.append(cartoUrl("\(street) \(typed)")) }
    return urls + [cartoUrl(street)]
}

private let HBF = #"(?i)(?<!\p{L})(?:hbf|hauptbahnhof)(?!\p{L})\.?"#
private let LEGAL = #"(?i)(?:&\s*)?(?<!\p{L})(?:co|cie|gmbh|mbh|kgaa|kg|ag|ohg|e\.\s?k)(?!\p{L})\.?"#

/// What Photon understands better, with an OSM tag; nil = nothing to change.
private func rewritten(_ q: String) -> (text: String, tag: String?)? {
    func swap(_ s: String, _ pattern: String, _ with: String) -> String { s.replacingOccurrences(of: pattern, with: with, options: .regularExpression) }
    if q.range(of: HBF, options: .regularExpression) != nil {
        return (swap(q, HBF, " ").trimmingCharacters(in: .whitespaces) + " Bahnhof", "railway:station")
    }
    let brands = swap(swap(swap(q, LEGAL, " "), "(?i)media markt", "MediaMarkt"), #"(?i)(?<!\p{L})mc (?=\p{L})"#, "Mc")
    let text = swap(brands, #"\s+"#, " ").trimmingCharacters(in: .whitespaces)
    return text == q.trimmingCharacters(in: .whitespaces) || text.isEmpty ? nil : (text, nil)
}

/// Asks Photon and for Spain also CartoCiudad. Throws if no source answered.
/// `local` supplies the town that CartoCiudad needs in the request. If the own maps lack nothing it is only about a town of
/// that name, and without a connection the answer stays empty.
func online(_ q: String, _ near: LatLon?, _ lang: String, _ local: [Hit] = [], fetch: Fetch = { try await get($0) }) async throws -> [OnlineHit] {
    var answered = false
    var down: Set<String> = []
    func ask(_ url: String) async throws -> Data? {
        // Asking on a service that did not answer only costs another timeout.
        let service = String(url.prefix { $0 != "?" })
        if down.contains(service) { return nil }
        do {
            let data = try await fetch(url)
            answered = true
            return data
        } catch {
            // Given up, not offline.
            try Task.checkCancellation()
            down.insert(service)
            return nil
        }
    }
    let number = houseNumber(q)
    let code = postcode(q)
    let short = needsOnline(q, local)
    func photon(_ text: String, tag: String? = nil, layer: String? = nil) async throws -> [Feature] {
        // Keep the street's local spelling for numbered addresses. A translated
        // street (e.g. Rathausmarkt) would no longer match the typed words.
        let url = number == nil ? photonUrl(text, near, lang, tag: tag, layer: layer) : photonUrl(text, near, "", limit: 12)
        return try await ask(url).map { features($0, number, q) } ?? []
    }
    func fits(_ f: Feature) -> Bool { covers(q, f.hit) }
    var found = short ? try await photon(q) : []

    var towns: [Feature] = []
    if asksTown(q, local) {
        // Where the maps have an answer, a hamlet of the same name far away is not meant.
        func named(_ list: [Feature]) -> [Feature] {
            list.filter { $0.type == "city" && sameTown(q, $0.hit.name) && (short || ["city", "town"].contains($0.value)) }
        }
        towns = named(found)
        // Near a street or shop of that name Photon keeps quiet about a town far away.
        if !towns.contains(where: { $0.value == "city" }) { towns += named(try await photon(q, layer: "city")) }
        var seen = Set<LatLon>()
        towns = Array(sorted(towns) { $0.value == "city" ? 0 : $0.value == "town" ? 1 : 2 }.filter { seen.insert($0.hit.at).inserted }.prefix(3))
    }
    if short, number == nil, !found.contains(where: fits), let again = rewritten(q) {
        found = try await photon(again.text, tag: again.tag).filter(fits) + found
    }

    // Official house numbers first.
    // A street comes once per section, shops of the same name at two places both stay.
    let exact = found.filter { number != nil && $0.hit.kind == "address" && houseNumber($0.hit.name) == number && fits($0) }
    let spain = near.map(inSpain) == true || found.first.map { inSpain($0.hit.at) } == true || local.first.map { inSpain($0.at) } == true
        || words(q).contains(where: SPAIN.contains) || exact.isEmpty && found.contains { $0.hit.countryCode == "ES" }
    var carto: [Feature] = []
    if short, let number, spain {
        // Only the municipality: with the district before it ("la Xara, Dénia") the service searches at the wrong end.
        let area = local.first.flatMap { $0.missing != nil ? $0.area : nil } ?? ""
        let town = (area.split(separator: ",", omittingEmptySubsequences: false).last.map(String.init) ?? "").trimmingCharacters(in: .whitespaces)
        let urls = cartoUrls(q, town)
        for url in urls {
            carto = try await ask(url).map { portals($0, number, near ?? local.first?.at, q) } ?? []
            // Without the town the street may be anywhere in Spain.
            if url == urls.last && urls.count > 1 { carto = carto.filter(fits) }
            if !carto.isEmpty { break }
        }
        // "Calle Miguel Mayor 3" has every word of "Calle Mayor 3" too.
        carto = sorted(carto) { (fits($0) ? 0 : 100) + Double(words($0.hit.name).count) }
    }
    if short && !answered { throw HttpError() }
    // Neighbouring postcodes get mixed up, but only within the town typed.
    func elsewhere(_ f: Feature) -> Bool {
        guard let code, let theirs = f.postcode, theirs.count == 5, theirs != code else { return false }
        return theirs.prefix(3) != code.prefix(3) || !words(f.city ?? "").contains(where: words(q).contains)
    }
    // "Salon" is the one here, not the one in India; a city is meant from anywhere.
    let here = near ?? local.first?.at
    let named = Set(towns.filter { f in short || f.value == "city" || here.map { meters($0, f.hit.at) < TOWN_M } == true }.map(\.hit))
    var seen: Set<[String]> = []
    let distinct = (towns + exact + found).filter { f in
        let h = f.hit
        return seen.insert(["street", "address"].contains(h.kind) ? [h.name, h.area] : h.at.map { String($0) }).inserted
    }
    let all = carto.map { OnlineHit(hit: $0.hit, source: .carto, elsewhere: elsewhere($0)) }
        + distinct.prefix(6).map { OnlineHit(hit: $0.hit, source: .photon, town: named.contains($0.hit), elsewhere: elsewhere($0)) }
    return sorted(all) { $0.elsewhere ? 1 : 0 }
}
