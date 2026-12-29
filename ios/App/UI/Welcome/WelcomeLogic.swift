// What the welcome decides, the pure part of ui/welcome/Welcome.kt and Practice.kt.
import Foundation

/// Profile, likes, practice, wish, more, region, keys, location. Android also asks for notifications; the Live Activity needs no permission.
let WELCOME_STEPS = 8

/// What the button at the bottom says.
func welcomeNext(_ step: Int, noTaste: Bool, noRegion: Bool, hasKey: Bool) -> String {
    if step == WELCOME_STEPS - 1 { return "welcome_done" }
    if step == 1 && noTaste { return "welcome_skip_likes" }
    if step == 5 && noRegion { return "welcome_skip_region" }
    if step == 6 && !hasKey { return "welcome_skip_keys" }
    return "welcome_next"
}

struct Example: Equatable {
    let kind: Kind
    let durS: Double
    let lenM: Double
}

/// Made up and labelled so; only for practice while there is no region.
let INVENTED = [
    Example(kind: .scenic, durS: 41 * 60, lenM: 2900),
    Example(kind: .balanced, durS: 33 * 60, lenM: 2400),
    Example(kind: .direct, durS: 26 * 60, lenM: 1900),
]
