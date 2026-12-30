// Units, numbers, names and icons, the twin of ui/Format.kt. Labels are keys for `text`.
import Foundation
import Observation

let MILE = 1609.344

/// Observable, so that open views follow a change.
@Observable final class UnitChoice: @unchecked Sendable {
    static let shared = UnitChoice()
    var value = Units.auto
    /// The signs where one drives are in mph, see Drive.swift.
    var signsMph = false
}

/// The chosen units; only `Store` sets them.
var units: Units {
    get { UnitChoice.shared.value }
    set { UnitChoice.shared.value = newValue }
}

/// The language of the texts with the region of the device, as Android formats numbers.
var appLocale: Locale { Locale(identifier: "\(appLanguage)_\(Locale.current.region?.identifier ?? "")") }

/// The small unit beside the mile (metres per unit, true = feet, false = yards), nil = metric.
func smallImperial(_ l: Locale, _ u: Units = units) -> (unit: Double, feet: Bool)? {
    switch u {
    case .metric: return nil
    case .milesFeet: return (0.3048, true)
    case .milesYards: return (0.9144, false)
    case .auto:
        guard l.language.languageCode?.identifier == "en" else { return nil }
        switch l.region?.identifier {
        case "US": return (0.3048, true)
        case "GB": return (0.9144, false)
        default: return nil
        }
    }
}

/// A number with at most `digits` decimals.
func number(_ v: Double, digits: Int = 0) -> String {
    let f = NumberFormatter()
    f.locale = appLocale
    f.numberStyle = .decimal
    f.maximumFractionDigits = digits
    return f.string(from: NSNumber(value: v)) ?? String(v)
}

/// Climb: in every mile measure in feet.
func height(_ m: Double) -> String {
    if smallImperial(appLocale) != nil { return text("unit_ft", number((m / 0.3048).rounded())) }
    return text("unit_m", number(m.rounded()))
}

/// Below 0.1 mile the small unit, rounded to 10, from 300 to 50.
func small(_ m: Double, _ unit: Double) -> Int {
    let v = m / unit
    return v < 300 ? Int((v / 10).rounded()) * 10 : Int((v / 50).rounded()) * 50
}

/// Below 1 km rounded to 10 m, above with one decimal; miles where the device is set so.
func distance(_ m: Double) -> String {
    if let s = smallImperial(appLocale) {
        if m < MILE / 10 { return text(s.feet ? "unit_ft" : "unit_yd", number(Double(small(m, s.unit)))) }
        return text("unit_mi", number(m / MILE, digits: m < 99.5 * MILE ? 1 : 0))
    }
    if m < 995 { return text("unit_m", number(((m / 10).rounded()) * 10)) }
    return text("unit_km", number(m / 1000, digits: m < 99_500 ? 1 : 0))
}

func minutes(_ s: Double) -> String {
    let min = max(1, Int((s / 60).rounded()))
    if min < 60 { return text("unit_min", min) }
    return min % 60 == 0 ? text("unit_h", min / 60) : text("unit_h_min", min / 60, min % 60)
}

/// The time of day, 12 or 24 hours as the device is set.
func clock(_ unixMs: Int) -> String {
    let f = DateFormatter()
    f.locale = appLocale
    let twelve = DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: .current)?.contains("a") == true
    f.setLocalizedDateFormatFromTemplate(twelve ? "hmm" : "Hmm")
    return f.string(from: Date(timeIntervalSince1970: Double(unixMs) / 1000))
}

extension Profile {
    var label: String { "profile_\(rawValue)" }
    var icon: String { "ic_\(rawValue)" }
}

extension Like {
    var label: String { "like_\(rawValue)" }
    var icon: String {
        switch self {
        case .sea: "ic_waves"
        case .green: "ic_forest"
        case .historic: "ic_historic"
        case .view: "ic_view"
        case .quiet: "ic_quiet"
        case .shade: "ic_shade"
        }
    }
}

extension Kind {
    var label: String { "kind_\(rawValue)" }
}

extension Turn {
    var icon: String {
        switch self {
        case .depart, .straight, .ride: "ic_t_straight"
        case .slightLeft: "ic_t_slight_left"
        case .left: "ic_t_left"
        case .sharpLeft: "ic_t_sharp_left"
        case .slightRight: "ic_t_slight_right"
        case .right: "ic_t_right"
        case .sharpRight: "ic_t_sharp_right"
        case .uTurn: "ic_t_u_turn"
        case .roundabout: "ic_t_roundabout"
        case .stepsUp: "ic_t_steps"
        case .stepsDown: "ic_t_steps_down"
        case .push: "ic_foot"
        case .ferry: "ic_t_ferry"
        case .arrive: "ic_t_arrive"
        }
    }
}

extension Step {
    /// A roundabout as one drives round it, where that is known.
    var icon: String {
        guard turn == .roundabout, (1...360).contains(angle) else { return turn.icon }
        return "ic_t_roundabout_\(min(max((angle + 22) / 45, 1), 8) * 45)"
    }
}

/// "4 min quicker", "+3 min" or "same time".
func differs(_ seconds: Double) -> String {
    let min = (seconds / 60).rounded()
    if min == 0 { return text("route_same") }
    return min > 0 ? text("route_extra", minutes(min * 60)) : text("way_quicker", minutes(-min * 60))
}

/// What a stop costs: "+4 min", or, where no roads tell, how far beside the route it lies.
func detour(_ s: Stop) -> String { s.extraS.map(differs) ?? text("stop_beside", distance(s.offM)) }

/// "in 12 km, +4 min", `m` metres after the start of the route.
func onTheWay(_ s: Stop, _ m: Double) -> String { text("stop_in", distance(max(0, s.m - m))) + ", " + detour(s) }

/// What a row says below the name of a stop.
func stopLines(_ s: Stop, _ m: Double) -> [String] {
    [onTheWay(s, m), s.place.addr.isEmpty ? s.place.area : s.place.addr].filter { !$0.isEmpty }
}

/// Icon of search hits and places along the way.
func placeIcon(_ kind: String) -> String {
    switch kind {
    case "beach": "ic_beach"
    case "park", "garden": "ic_green"
    case "historic", "castle", "square": "ic_historic"
    case "viewpoint", "peak": "ic_view"
    case "attraction": "ic_attraction"
    case "water", "drinking_water": "ic_drinking_water"
    case "church": "ic_church"
    case "art", "museum": "ic_museum"
    case "cafe": "ic_cafe"
    case "restaurant": "ic_restaurant"
    case "toilets": "ic_toilets"
    case "station": "ic_station"
    case "lighthouse": "ic_lit"
    case "bench": "ic_bench"
    case "street", "address": "ic_route"
    default: "ic_place"
    }
}

extension Err {
    var textKey: String {
        switch self {
        case .outsideRegion: "err_outside"
        case .badRequest: "err_internal"
        default: "err_\(rawValue)"
        }
    }
}
