// The notification of nav/GuideService.kt as the words of the Live Activity.
import Foundation

func guideNote(_ s: GuideState, now: Int) -> GuideNote {
    var note = GuideNote(title: text("guide_waiting"), icon: "ic_gps", voice: s.voice,
                         voiceLabel: text(s.voice ? "guide_voice_off" : "guide_voice_on"), endLabel: text("guide_end"),
                         takeLabel: s.offer == nil ? nil : text("drive_take"))
    guard let v = s.view else { return note }
    let step = s.session.route.steps.indices.contains(v.step) ? s.session.route.steps[v.step] : nil
    let near = v.stepDistM < 20 ? text("guide_now") : distance(v.stepDistM)
    if s.rerouting {
        note.title = text("guide_rerouting")
    } else if s.approaching {
        note.title = text("guide_note_step", distance(s.toStart), text("guide_to_start"))
    } else if v.offRoute {
        note.title = text("guide_off_route")
    } else if let step {
        note.title = text("guide_note_step", near, instruction(step))
    } else {
        note.title = text("guide_straight")
    }
    if let offer = s.offer {
        note.text = offerSentence(offer)
    } else if s.weakGps {
        note.text = text("guide_weak_gps")
    } else {
        note.text = text("guide_note_rest", minutes(v.leftS), distance(v.leftM), clock(now + Int(v.leftS * 1000)))
    }
    if v.offRoute && !s.approaching {
        note.icon = "ic_warning"
    } else {
        note.icon = (s.approaching ? nil : step?.icon) ?? "ic_t_straight"
    }
    note.short = s.aside ? "" : near
    let total = max(s.session.route.lenM, 1)
    note.percent = Int(min(max((total - v.leftM) / total, 0), 1) * 100)
    return note
}
