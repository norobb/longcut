// What a way in the look back says about itself: the pure part of ui/walk/Common.kt.
import Foundation

extension Walk {
    var durS: Double { Double(max(end - id, 0)) / 1000 }

    /// Empty destination = a round trip.
    var name: String { to.isEmpty ? text("kind_round") : to }

    /// Highlights one really passed: at most `max`, the most important ones, in walking order.
    func highlights(_ max: Int) -> [RoutePoi] {
        let seen = route.pois.filter { !$0.name.trimmingCharacters(in: .whitespaces).isEmpty && (arrived || $0.m <= passedM) }
        // Stable, as in Kotlin: equal ones keep their order.
        let best = seen.enumerated()
            .sorted { $0.element.rank != $1.element.rank ? $0.element.rank > $1.element.rank : $0.offset < $1.offset }
            .prefix(max)
        return best.map(\.element).sorted { $0.m < $1.m }
    }
}

/// Weekday, date and, unless `time` is off, time, the year only where it is not this one.
func walkDate(_ ms: Int, time: Bool = true, now: Date = Date()) -> String {
    let date = Date(timeIntervalSince1970: Double(ms) / 1000)
    let f = DateFormatter()
    f.locale = appLocale
    let thisYear = Calendar.current.component(.year, from: date) == Calendar.current.component(.year, from: now)
    f.setLocalizedDateFormatFromTemplate((thisYear ? "EEEMMMd" : "EEEMMMdy") + (time ? "jmm" : ""))
    return f.string(from: date)
}

/// The walks by month, keeping their order (newest first).
func months(_ walks: [Walk]) -> [(month: String, walks: [Walk])] {
    let f = DateFormatter()
    f.locale = appLocale
    f.setLocalizedDateFormatFromTemplate("yyyyLLLL")
    var out: [(month: String, walks: [Walk])] = []
    for w in walks {
        let s = f.string(from: Date(timeIntervalSince1970: Double(w.id) / 1000))
        let month = s.prefix(1).capitalized(with: appLocale) + s.dropFirst()
        if out.last?.month == month {
            out[out.count - 1].walks.append(w)
        } else {
            out.append((month: month, walks: [w]))
        }
    }
    return out
}

/// The reasons a way is beautiful that have a sentence of their own.
let WALK_WHY: Set<String> = ["sea", "promenade", "water", "historic", "view", "forest", "green", "quiet", "shade", "lit", "lit_estimated"]
