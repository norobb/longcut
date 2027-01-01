package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.NavEvent
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn

/** What a turn announcement names. When it comes is decided by the core. */
data class Wording(
    /** On the motorway only: the exit number replaces the whole instruction. */
    val exit: String? = null,
    /** Append the street name or, for unnamed ways, the way type. */
    val onto: Boolean = false,
    /** Follows so closely that it belongs in the same announcement. */
    val then: Step? = null,
)

/** `format::Class::Motorway`. */
private const val MOTORWAY = 17
/** Classes where a car needs street names: pedestrian zone to primary road, without country roads. */
private val TOWN = setOf(2, 6, 7, 8, 10, 11, 12)
/** Any faster and one is no longer between houses (60 km/h). */
private const val TOWN_SPEED = 16.7
private const val CLOSE_M = 35.0
private const val CLOSE_S = 8.0

/** Places where “left” or “right” alone is not enough. */
private val UNCLEAR = setOf(Turn.DEPART, Turn.STRAIGHT, Turn.SLIGHT_LEFT, Turn.SLIGHT_RIGHT)

/** Still said when only warnings and the arrival are wanted; cameras and closures are spoken apart from the events. */
val NavEvent.warns get() = this == NavEvent.OffRoute || this == NavEvent.WeakGps || this == NavEvent.Arrived

/** `speed` in m/s, null = unknown. */
fun wording(profile: Profile, steps: List<Step>, k: Int, now: Boolean, speed: Double?): Wording {
    val step = steps[k]
    val next = steps.getOrNull(k + 1)
    val then = next?.takeIf { it.turn != Turn.ARRIVE && it.m - step.m <= maxOf(CLOSE_M, (speed ?: 0.0) * CLOSE_S) }
    // `class` is the way afterwards: whoever exits was on the motorway before.
    if (step.`class` == MOTORWAY || steps.getOrNull(k - 1)?.`class` == MOTORWAY) {
        return Wording(exit = step.exitRef?.trim()?.ifEmpty { null }, then = then)
    }
    val helps = when (profile) {
        Profile.CAR -> !now && step.`class` in TOWN && (speed ?: 0.0) <= TOWN_SPEED
        Profile.FOOT -> step.turn in UNCLEAR
        Profile.BIKE, Profile.SCOOTER -> false
    }
    return Wording(onto = step.name.isBlank() || helps, then = then)
}
