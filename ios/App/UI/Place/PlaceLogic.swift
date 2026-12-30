// The pure part of ui/place/: PlaceLogic.kt, the categories of Nearby.kt and the sentences of PlacePage.kt.
import Foundation

/// The region only names its country. shortcut: one zone per country (Spain with the Canaries), else that of
/// the device; more only once the map package brings the zone.
func zoneFor(_ country: String, _ lon: Double, _ device: TimeZone) -> TimeZone {
    let id: String?
    switch country {
    case "DE", "AT", "CH", "FR", "IT", "NL", "BE", "DK", "PL", "CZ": id = "Europe/Berlin"
    case "ES": id = lon < -13 ? "Atlantic/Canary" : "Europe/Madrid"
    case "GB", "IE": id = "Europe/London"
    case "PT": id = "Europe/Lisbon"
    case "TR": id = "Europe/Istanbul"
    // shortcut: holds for the offered cities on the coasts; the zone belongs in the package once one lies between.
    case "US": id = lon < -100 ? "America/Los_Angeles" : "America/New_York"
    default: id = nil
    }
    return id.flatMap { TimeZone(identifier: $0) } ?? device
}

extension TimeZone {
    func offset(at unix: Int) -> Int { secondsFromGMT(for: Date(timeIntervalSince1970: Double(unix))) }
}

// Local time is counted like UTC: seconds since 1970 on the wall clock of the place.

private func wallFormatter(_ format: String) -> DateFormatter {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateFormat = format
    return f
}

/// `YYYY-MM-DDThh:mm` as wall-clock seconds.
func localTime(_ next: String?) -> Int? {
    guard let next, let date = wallFormatter("yyyy-MM-dd'T'HH:mm").date(from: String(next.prefix(16))) else { return nil }
    return Int(date.timeIntervalSince1970)
}

/// The wall clock of `zone` at `unix`.
func wall(_ unix: Int, _ zone: TimeZone) -> Int { unix + zone.offset(at: unix) }

/// Minutes from midnight; an end above 1440 runs into the night.
struct HourSpan: Equatable {
    var from: Int
    var to: Int
    init(_ from: Int, _ to: Int) {
        self.from = from
        self.to = to
    }
}

/// A day of the week's overview. `date` = days since 1970; `spans` nil = unknown, empty = closed.
struct Day: Equatable {
    var date: Int
    var spans: [HourSpan]?
}

private let MIDNIGHT = 1440

/// The week's hours from the answers of the core alone: from midnight from change to change.
/// So only one place understands `opening_hours`, and holidays count.
func week(_ today: Int, _ zone: TimeZone, _ ask: (_ time: Int, _ tzS: Int) async throws -> Place?) async rethrows -> [Day] {
    var days: [Day] = []
    for date in today..<today + 7 {
        days.append(Day(date: date, spans: try await daySpans(date, zone, ask)))
    }
    return days
}

private func daySpans(_ date: Int, _ zone: TimeZone, _ ask: (Int, Int) async throws -> Place?) async rethrows -> [HourSpan]? {
    let midnight = date * 86400
    let noon = midnight + 43200
    let offset = zone.offset(at: noon - zone.offset(at: noon))
    let start = midnight - offset
    var spans: [HourSpan] = []
    var from = 0
    // No day has more changes than this; guards against an answer that gets nowhere.
    for _ in 0..<12 {
        guard let p = try await ask(start + from * 60, offset), let open = p.open, open != .unknown else { return nil }
        let next = localTime(p.next).map { ($0 - midnight) / 60 }
        if open == .open {
            // Without an end: round the clock if open at midnight already; else the end is unknown.
            guard let next else { return from == 0 ? [HourSpan(0, MIDNIGHT)] : nil }
            // The rest of a night belongs to the day before and stands there already.
            if !(from == 0 && next <= 6 * 60) { spans.append(HourSpan(from, next >= 2 * MIDNIGHT ? MIDNIGHT : next)) }
        }
        guard let next, next < MIDNIGHT, next > from else { return spans }
        from = next
    }
    return nil
}

/// Only a number one can dial; anything else in the field is foreign text.
func dialable(_ phone: String) -> String? {
    let n = String(phone.prefix { $0 != ";" }).trimmingCharacters(in: .whitespaces)
    guard n.allSatisfy({ $0.isWholeNumber || "+ ()./-".contains($0) }), n.filter(\.isWholeNumber).count >= 3 else { return nil }
    return n.filter { $0.isWholeNumber || $0 == "+" }
}

func openable(_ url: String) -> String? {
    let u = url.trimmingCharacters(in: .whitespacesAndNewlines)
    return u.lowercased().hasPrefix("https://") || u.lowercased().hasPrefix("http://") ? u : nil
}

private let WITH_HOURS: Set<String> = [
    "supermarket", "bakery", "cafe", "restaurant", "fast_food", "ice_cream", "bar", "pharmacy", "bank", "bike_shop", "bike_rental", "fuel",
    "shop", "mall", "market", "museum", "gallery", "library", "zoo", "theme_park", "swimming", "tourist_info", "post", "doctor", "cinema", "castle",
]

extension Place {
    /// Beach, fountain or square have no hours; "unknown" would only be noise there.
    var hoursIrrelevant: Bool { openingHours.isEmpty && !WITH_HOURS.contains(kind) }
}

// MARK: - Sentences

/// "18:00" in the form of the app's language.
func shortTime(_ wallClock: Int) -> String {
    let f = DateFormatter()
    f.locale = appLocale
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateStyle = .none
    f.timeStyle = .short
    return f.string(from: Date(timeIntervalSince1970: Double(wallClock)))
}

private func dayName(_ date: Int, _ format: String) -> String {
    let f = DateFormatter()
    f.locale = appLocale
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateFormat = format
    return f.string(from: Date(timeIntervalSince1970: Double(date * 86400)))
}

/// "18:00", "tomorrow at 09:00" or "Monday at 09:00".
func whenText(_ t: Int, today: Int) -> String {
    let day = t / 86400
    let time = shortTime(t)
    if day == today { return time }
    if day == today + 1 { return text("places_tomorrow", time) }
    return text("places_on_day", dayName(day, day < today + 7 ? "EEEE" : "d MMMM"), time)
}

/// The open state as a sentence; nil where nobody expects hours. Unknown is not closed.
func openSentence(_ p: Place, today: Int) -> String? {
    if p.hoursIrrelevant { return nil }
    let next = localTime(p.next)
    switch p.open {
    case .open:
        if let next { return text("places_open_until", whenText(next, today: today)) }
        return text(p.openingHours == "24/7" ? "places_open_always" : "places_open_sentence")
    case .closed:
        if let next { return text("places_opens", whenText(next, today: today)) }
        return text("places_closed_sentence")
    default:
        return text(p.openingHours.isEmpty ? "places_hours_missing" : "places_hours_unread")
    }
}

/// The note on the route page; `next` is the local time of the next opening or empty.
func closedText(_ next: String) -> String {
    guard let t = localTime(next) else { return text("places_closed_arrival") }
    return text("places_closed_arrival_opens", whenText(t, today: wall(Int(Date().timeIntervalSince1970), .current) / 86400))
}

func closingText(_ c: Closing) -> String {
    if c.shut { return closedText(c.next) }
    let today = wall(Int(Date().timeIntervalSince1970), .current) / 86400
    return text("places_closes_soon", localTime(c.next).map { whenText($0, today: today) } ?? "")
}

func dayTitle(_ day: Day, today: Int) -> String { day.date == today ? text("places_today") : dayName(day.date, "EEEE") }

func dayHours(_ day: Day) -> String {
    func clockOf(_ min: Int) -> String { min == MIDNIGHT ? "24:00" : shortTime((min % MIDNIGHT) * 60) }
    guard let spans = day.spans else { return text("places_day_unknown") }
    if spans.isEmpty { return text("places_closed") }
    if spans == [HourSpan(0, MIDNIGHT)] { return text("places_all_day") }
    return spans.map { "\(clockOf($0.from))–\(clockOf($0.to))" }.joined(separator: "\n")
}

// MARK: - Categories

enum Category: String, CaseIterable, Sendable {
    case food, bakery, cafe, restaurant, pharmacy, atm, toilets, water, bike, fuel, charging, parking, shops

    var label: String { self == .charging || self == .parking ? "places_kind_\(rawValue)" : "places_\(rawValue)" }

    var cats: [String] {
        switch self {
        case .food: ["supermarket", "shop=convenience", "shop=greengrocer"]
        case .bakery: ["bakery"]
        case .cafe: ["cafe"]
        case .restaurant: ["restaurant"]
        case .pharmacy: ["pharmacy"]
        case .atm: ["bank"]
        case .toilets: ["toilets"]
        case .water: ["drinking_water"]
        case .bike: ["bike_shop"]
        case .fuel: ["fuel"]
        case .charging: ["charging"]
        case .parking: ["parking"]
        case .shops: ["shop", "supermarket", "bakery", "bike_shop", "mall"]
        }
    }
}

extension Category {
    var icon: String {
        switch self {
        case .fuel, .charging, .parking: "ic_\(rawValue)"
        default: placeIcon(cats[0])
        }
    }
}

/// What one stops for on the way.
func stopKinds(_ p: Profile) -> [Category] {
    p == .car ? [.fuel, .charging, .parking, .restaurant, .toilets] : [.cafe, .restaurant, .bakery, .food, .water, .toilets]
}

private let KIND_LABELS: [String: String] = [
    "supermarket": "places_kind_supermarket", "bakery": "places_bakery", "cafe": "places_cafe",
    "restaurant": "places_restaurant", "pharmacy": "places_pharmacy", "bank": "places_atm",
    "toilets": "places_toilets", "drinking_water": "places_water", "bike_shop": "places_bike",
    "fuel": "places_fuel", "shop": "places_kind_shop", "mall": "places_kind_mall",
    "beach": "search_cat_beach", "viewpoint": "search_cat_viewpoint", "ferry": "places_kind_ferry",
    "lighthouse": "places_kind_lighthouse", "post": "places_kind_post", "charging": "places_kind_charging",
    "parking": "places_kind_parking", "bike_rental": "places_kind_bike_rental",
    "tourist_info": "places_kind_tourist_info", "picnic": "places_kind_picnic", "playground": "places_kind_playground",
]

func kindLabel(_ kind: String) -> String { KIND_LABELS[kind] ?? "places_kind_other" }

extension Hit {
    /// Beaches, toilets and the like often have no name; the kind stands in, so no row or title is empty.
    func named() -> Hit {
        if !name.trimmingCharacters(in: .whitespaces).isEmpty { return self }
        var h = self
        h.name = text(kindLabel(kind))
        return h
    }

    var asPlace: Place { Place(id: "", name: name, kind: kind, area: area, at: at, distM: distM) }
}

extension Place {
    var title: String {
        if !name.trimmingCharacters(in: .whitespaces).isEmpty { return name }
        return brand.trimmingCharacters(in: .whitespaces).isEmpty ? text(kindLabel(kind)) : brand
    }

    var hit: Hit { Hit(name: title, area: area, kind: kind, at: at, distM: distM, id: id) }
}

private let MARK_KINDS: Set<String> = ["cafe", "drinking_water", "toilets"]
/// The kinds with their own shop picture, `ShopCategory` of map/Overlays.kt.
let SHOP_ICONS = ["supermarket", "bakery", "pharmacy", "fuel", "charging", "other"]

func placeMark(_ p: Place) -> Mark {
    let icon = MARK_KINDS.contains(p.kind) ? "poi-\(p.kind)" : "shop-\(SHOP_ICONS.contains(p.kind) ? p.kind : "other")"
    return Mark(at: p.at, icon: icon, name: p.name)
}

/// With the detour beside the name; crowded labels give way, the picture stays.
func stopMark(_ s: Stop) -> Mark {
    var mark = placeMark(s.place)
    mark.name = "\(s.place.title), \(detour(s))"
    return mark
}

/// The nearest places of a category. Several requests to the core where it consists of several.
func nearby(_ core: Core, _ cat: Category, _ at: LatLon, openOnly: Bool, now: Int, zone: TimeZone) async throws -> [Place] {
    var all: [Place] = []
    var seen: Set<String> = []
    for c in cat.cats {
        let found = try await core.places(PlacesReq(at: at, cat: c, openAt: openOnly ? now : nil, time: now, tzS: zone.offset(at: now)))
        all += found.filter { seen.insert($0.id).inserted }
    }
    return Array(all.sorted { ($0.distM ?? 0) < ($1.distM ?? 0) }.prefix(50))
}
