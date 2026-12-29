// What the guidance screen shows, decided without SwiftUI: the pure part of ui/guide/GuideOverlay.kt.
import Foundation

extension Turn {
    /// The plate points where one has to go.
    var point: Point {
        switch self {
        case .left, .slightLeft, .sharpLeft: .left
        case .right, .slightRight, .sharpRight: .right
        default: .ahead
        }
    }
}

/// `angle` clockwise from where one looks.
func point(angle: Double) -> Point {
    switch angle {
    case 30...160: .right
    case 200...330: .left
    case 160...200: .none
    default: .ahead
    }
}

private let NOW_M = 20.0

/// The plate on the post. `big` is the distance, or a whole sentence where there is no icon.
struct TurnSign: Equatable {
    enum Look: Equatable { case blaze, now, off }
    var point = Point.none
    var icon: String? = nil
    /// Of the icon, clockwise in degrees.
    var angle = 0.0
    var big: String
    var action = ""
    var look = Look.blaze
}

func turnSign(_ s: GuideState) -> TurnSign {
    guard let v = s.view else { return TurnSign(big: text("guide_waiting")) }
    if s.rerouting { return TurnSign(big: text("guide_rerouting")) }
    let line = s.session.route.line
    let from = s.fix?.at ?? v.at
    if s.approaching, let start = line.first {
        let angle = (heading(from, start) - s.heading + 360).truncatingRemainder(dividingBy: 360)
        return TurnSign(point: point(angle: angle), icon: "ic_t_straight", angle: angle,
                        big: distance(s.toStart), action: text("guide_to_start"))
    }
    if v.offRoute {
        let angle = wayBack(line, from, s.heading)
        return TurnSign(point: point(angle: angle), icon: "ic_t_straight", angle: angle,
                        big: distance(v.offM), action: text("guide_off_route"), look: .off)
    }
    guard s.session.route.steps.indices.contains(v.step) else { return TurnSign(big: text("guide_waiting")) }
    let step = s.session.route.steps[v.step]
    let now = !s.aside && v.stepDistM < NOW_M
    // "Now" flips the colours, so that one also sees it from the corner of the eye.
    return TurnSign(point: step.turn.point, icon: step.turn.icon, big: now ? text("guide_now") : distance(v.stepDistM),
                    action: turnText(step), look: now ? .now : .blaze)
}

/// What stands below the plate about the turn ahead.
struct TurnNote: Equatable {
    /// Exit and street.
    var street: String? = nil
    var destination: String? = nil
    /// A second turn right behind this one.
    var then: Step? = nil
    /// Pushing or stairs on the piece one is on.
    var here: String? = nil

    var empty: Bool { street == nil && destination == nil && then == nil && here == nil }
}

func turnNote(_ s: GuideState) -> TurnNote? {
    guard let v = s.view, !s.aside, !s.rerouting, s.session.route.steps.indices.contains(v.step) else { return nil }
    let steps = s.session.route.steps
    let step = steps[v.step]
    let street = step.turn == .arrive ? "" : step.name
    let exit = step.exitRef.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : text("drive_exit", $0) }
    let line = [exit, street.isEmpty ? nil : street].compactMap { $0 }.joined(separator: ", ")
    var note = TurnNote()
    note.street = line.isEmpty ? nil : line
    note.destination = step.destination.isEmpty ? nil : step.destination.replacingOccurrences(of: ";", with: ", ")
    if steps.indices.contains(v.step + 1), steps[v.step + 1].m - step.m < 60 { note.then = steps[v.step + 1] }
    note.here = hereKey(s).map { text($0) }
    return note.empty ? nil : note
}

/// Pushing or stairs on the piece of way one is on.
func hereKey(_ s: GuideState) -> String? {
    guard let m = s.view?.state.m, let seg = segAt(s.session.route, m) else { return nil }
    if seg.steps { return s.session.profile == .foot ? "guide_here_steps" : "guide_here_steps_carry" }
    return seg.push ? "guide_here_push" : nil
}

/// The highlight coming up, with the metres to it.
func poiAhead(_ s: GuideState) -> (poi: RoutePoi, inM: Double)? {
    guard !s.aside, let m = s.view?.state.m else { return nil }
    return s.session.route.pois
        .first { !$0.name.trimmingCharacters(in: .whitespaces).isEmpty && (0.0...120.0).contains($0.m - m) }
        .map { ($0, $0.m - m) }
}

/// Measured speed and, where known, the limit; only cars have the plate, and only with a measured speed.
struct SpeedSign: Equatable {
    var speed: Int
    /// The signposted limit in km/h, 255 where there is none; drawn as the road sign.
    var disc: Int? = nil
    /// A guess from the kind of road is no sign, so it stays in words.
    var limit: String? = nil
    var over = false
}

func speedSign(_ s: GuideState) -> SpeedSign? {
    guard s.session.profile == .car, s.view != nil, s.fix?.speed != nil else { return nil }
    let limit = s.aside ? nil : s.limit
    let max = limit.limitKmh
    var sign = SpeedSign(speed: shown(s.kmh), over: max > 0 && s.kmh > max + 1)
    if let limit, limit.kmh > 0 {
        if !limit.assumed {
            sign.disc = limit.kmh
        } else {
            sign.limit = limit.kmh == 255 ? text("drive_no_limit") : text("drive_limit_assumed") + " \(shown(limit.kmh))"
        }
    }
    return sign
}

/// The words for the sign: "limit 50".
func limitWords(_ kmh: Int) -> String {
    kmh == 255 ? text("drive_no_limit") : text("drive_limit") + " \(shown(kmh))"
}
