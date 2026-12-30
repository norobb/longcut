// What the car shows of a running guidance, the twin of car/CarGuidance.kt. CarPlay's objects are made in CarScreens.swift.
import Foundation

/// A distance as the car is to show it: the same units and rounding as on the phone.
func carDistance(_ m: Double, _ imperial: (unit: Double, feet: Bool)? = smallImperial(appLocale)) -> Measurement<UnitLength> {
    if let imperial, m < MILE / 10 {
        return Measurement(value: Double(small(max(m, 0), imperial.unit)), unit: imperial.feet ? .feet : .yards)
    }
    if imperial != nil { return Measurement(value: m / MILE, unit: .miles) }
    if m < 995 { return Measurement(value: (max(m, 0) / 10).rounded() * 10, unit: .meters) }
    return Measurement(value: m / 1000, unit: .kilometers)
}

/// One turn: what to do and our arrow for it.
struct CarStep: Equatable {
    var text: String
    var icon: String

    init(_ step: Step) {
        text = instruction(step)
        icon = step.icon
    }
}

/// What the guidance card holds.
enum CarGuide: Equatable {
    /// No position yet, or a new route is computed: the old turn would be wrong.
    case loading
    /// Instead of a turn; `locating`: the position is what is missing.
    case message(String, detail: String?, locating: Bool)
    case turns(step: Int, current: CarStep, distM: Double, next: CarStep?)
}

func carGuide(_ s: GuideState) -> CarGuide {
    if s.approaching { return .message(text("guide_to_start"), detail: distance(s.toStart), locating: false) }
    if s.view?.offRoute == true && !s.rerouting { return .message(text("guide_off_route"), detail: nil, locating: false) }
    if s.weakGps && !s.coasting { return .message(text("guide_weak_gps"), detail: nil, locating: true) }
    guard let view = s.view, let step = s.step, !s.rerouting else { return .loading }
    // Two turns close together: the car shows both, by the same rule as the voice.
    let then = wording(s.session.profile, s.session.route.steps, view.step, now: false, speed: s.fix?.speed).then
    return .turns(step: view.step, current: CarStep(step), distM: view.stepDistM, next: then.map { CarStep($0) })
}

/// The name of the destination; a round trip has none.
func carDestination(_ to: Hit?) -> String {
    let name = to?.name ?? ""
    return name.trimmingCharacters(in: .whitespaces).isEmpty ? text("kind_round") : name
}

enum CarAlertKind { case offer, camera, failed }

enum CarAlertChange: Equatable {
    case show(CarAlertKind, title: String, subtitle: String?)
    case dismiss(CarAlertKind)
}

/// Detour and camera as a notice over the map, each once.
struct CarAlerts {
    private var offer: Offer?
    private var camera: String?
    private var failed = false

    mutating func follow(_ s: GuideState?) -> [CarAlertChange] {
        var out: [CarAlertChange] = []
        if s?.offer != offer {
            offer = s?.offer
            if let offer {
                out.append(.show(.offer, title: offerSentence(offer), subtitle: nil))
            } else {
                out.append(.dismiss(.offer))
            }
        }
        var alert = s?.alert
        if alert?.stage == .passed { alert = nil }
        if alert?.camera.id != camera {
            camera = alert?.camera.id
            if let alert {
                let limit = alert.camera.limitKmh
                out.append(.show(.camera, title: text("drive_camera"), subtitle: limit > 0 ? "\(shown(limit)) \(text(speedUnit))" : nil))
            } else {
                out.append(.dismiss(.camera))
            }
        }
        if (s?.failed ?? false) != failed {
            failed.toggle()
            out.append(failed ? .show(.failed, title: text("err_internal"), subtitle: nil) : .dismiss(.failed))
        }
        return out
    }
}
