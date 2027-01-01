package io.github.norobb.longcut.nav

import android.content.res.Resources
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.NavEvent
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.ui.MILE
import io.github.norobb.longcut.ui.small
import io.github.norobb.longcut.ui.smallImperial
import io.github.norobb.longcut.voice.inSentence
import io.github.norobb.longcut.voice.spokenName
import kotlin.math.roundToInt

/** Way type like `format::Class` in core/src/format.rs, as a direction phrase („auf den Fußweg“). */
private val ONTO = intArrayOf(
    R.string.guide_onto_path, R.string.guide_onto_footway, R.string.guide_onto_pedestrian, R.string.guide_onto_steps,
    R.string.guide_onto_track, R.string.guide_onto_cycleway, R.string.guide_onto_living, R.string.guide_onto_service,
    R.string.guide_onto_residential, R.string.guide_onto_road, R.string.guide_onto_road, R.string.guide_onto_main,
    R.string.guide_onto_main, R.string.guide_onto_main, R.string.guide_onto_ferry, R.string.guide_onto_bridleway,
    R.string.guide_onto_corridor,
)

fun Resources.turnText(step: Step): String = when (step.turn) {
    Turn.DEPART -> getString(R.string.guide_depart)
    Turn.STRAIGHT -> getString(R.string.guide_straight)
    Turn.SLIGHT_LEFT -> getString(R.string.guide_slight_left)
    Turn.LEFT -> getString(R.string.guide_left)
    Turn.SHARP_LEFT -> getString(R.string.guide_sharp_left)
    Turn.SLIGHT_RIGHT -> getString(R.string.guide_slight_right)
    Turn.RIGHT -> getString(R.string.guide_right)
    Turn.SHARP_RIGHT -> getString(R.string.guide_sharp_right)
    Turn.U_TURN -> getString(R.string.guide_u_turn)
    Turn.ROUNDABOUT -> if (step.exit > 0) getString(R.string.guide_roundabout_exit, step.exit) else getString(R.string.guide_roundabout)
    Turn.STEPS_UP -> getString(R.string.guide_steps_up)
    Turn.STEPS_DOWN -> getString(R.string.guide_steps_down)
    Turn.PUSH -> getString(R.string.guide_push)
    Turn.RIDE -> getString(R.string.guide_ride)
    Turn.FERRY -> getString(R.string.guide_ferry)
    Turn.ARRIVE -> getString(R.string.guide_arrive)
}

/** „auf Carrer de la Mar“ or „auf den Fußweg“; empty where the instruction stands on its own. */
fun Resources.onto(step: Step): String = when (step.turn) {
    Turn.STEPS_UP, Turn.STEPS_DOWN, Turn.PUSH, Turn.RIDE, Turn.FERRY, Turn.ARRIVE -> ""
    else -> if (step.name.isNotBlank()) getString(R.string.guide_onto_named, step.name)
    else ONTO.getOrNull(step.`class`)?.let(::getString).orEmpty()
}

fun Resources.instruction(step: Step) = "${turnText(step)} ${onto(step)}".trim()

/** „a quarter mile“ sounds more natural than „0.3 miles“. */
private fun Resources.spokenMiles(m: Double): String = when (val q = (m / MILE * 4).roundToInt()) {
    1 -> getString(R.string.guide_mile_quarter)
    2 -> getString(R.string.guide_mile_half)
    3 -> getString(R.string.guide_mile_three_quarters)
    4 -> getString(R.string.guide_mile_one)
    else -> getString(
        R.string.guide_miles,
        java.text.NumberFormat.getInstance(configuration.locales[0]).apply { maximumFractionDigits = if (q < 12) 1 else 0 }.format(m / MILE),
    )
}

private fun Resources.inDistance(m: Double, what: String): String {
    val rest = inSentence(what)
    val v = spokenMeters(m)
    smallImperial(configuration.locales[0])?.let { (unit, feet) ->
        return if (m < MILE / 4) getString(if (feet) R.string.guide_say_in_ft else R.string.guide_say_in_yd, small(m, unit), rest)
        else getString(R.string.guide_say_in_mi, spokenMiles(m), rest)
    }
    return if (v < 1000) getString(R.string.guide_say_in_m, v, rest)
    else getString(R.string.guide_say_in_km, java.text.NumberFormat.getInstance(configuration.locales[0]).apply { maximumFractionDigits = 1 }.format(m / 1000), rest)
}

/** On the display "Roundabout, exit 2"; said, it is a sentence. */
private fun Resources.spokenTurn(step: Step): String {
    val nth = if (step.turn == Turn.ROUNDABOUT) getStringArray(R.array.guide_ordinals).getOrNull(step.exit - 1) else null
    return nth?.let { getString(R.string.guide_say_roundabout, it) } ?: turnText(step)
}

/** The turn announcement, shortened according to [wording]. */
private fun Resources.turnSentence(steps: List<Step>, k: Int, profile: Profile, now: Boolean, speed: Double?): String {
    val w = wording(profile, steps, k, now, speed)
    val step = steps[k].let { it.copy(name = spokenName(it.name)) }
    val first = w.exit?.let { getString(R.string.guide_say_exit, it) } ?: listOf(spokenTurn(step), if (w.onto) onto(step) else "").joinToString(" ").trim()
    return w.then?.let { getString(R.string.guide_say_then, first, inSentence(spokenTurn(it))) } ?: first
}

/** Spoken sentence for an event; null if the route has nothing to offer for it. */
fun Resources.spoken(e: NavEvent, route: Route, profile: Profile, speed: Double?): String? = when (e) {
    is NavEvent.TurnAhead -> route.steps.getOrNull(e.step)?.let { s ->
        // `Arrived` reports the destination; here only the advance notice.
        if (s.turn == Turn.ARRIVE) if (e.stage >= 2) null else inDistance(e.distM, getString(R.string.guide_arrive))
        else if (e.stage >= 2) getString(R.string.guide_say_now, inSentence(turnSentence(route.steps, e.step, profile, true, speed)))
        else inDistance(e.distM, turnSentence(route.steps, e.step, profile, false, speed))
    }
    is NavEvent.PoiAhead -> route.pois.getOrNull(e.idx)?.takeIf { it.name.isNotBlank() }?.let { inDistance(e.distM, it.name) }
    NavEvent.OffRoute -> getString(R.string.guide_say_off)
    NavEvent.BackOnRoute -> getString(R.string.guide_say_back)
    NavEvent.WeakGps -> getString(R.string.guide_weak_gps)
    NavEvent.Arrived -> getString(R.string.guide_say_arrived)
}

/** Spoken speed camera warning; `near` is the second, short one. */
fun Resources.cameraSentence(near: Boolean, m: Double, limitKmh: Int, speeding: Boolean): String {
    val base = when {
        near -> getString(R.string.drive_say_camera_now)
        smallImperial(configuration.locales[0]) != null -> inDistance(m, getString(R.string.drive_camera) + if (limitKmh > 0) ", ${getString(R.string.drive_limit)} ${shown(limitKmh)}" else "")
        limitKmh > 0 -> getString(R.string.drive_say_camera_limit, spokenMeters(m), shown(limitKmh))
        else -> getString(R.string.drive_say_camera, spokenMeters(m))
    }
    return if (speeding) "$base ${getString(R.string.drive_say_slow)}" else base
}

/** Own words only: report texts come from third-party sources and are never read aloud. */
fun Resources.offerSentence(o: Offer): String {
    val min = o.savedS / 60
    return when {
        o.closed -> getString(R.string.drive_offer_closed)
        o.accident -> getString(R.string.drive_offer_accident)
        else -> getQuantityString(R.plurals.drive_offer_jam, min, min)
    }
}

/** What a report is, in a word. */
@get:androidx.annotation.StringRes
val io.github.norobb.longcut.live.LiveEvent.label get() = when (mark) {
    io.github.norobb.longcut.map.TrafficKind.CLOSED -> R.string.live_closed
    io.github.norobb.longcut.map.TrafficKind.ROADWORKS -> R.string.live_works
    io.github.norobb.longcut.map.TrafficKind.ACCIDENT -> R.string.live_accident
    io.github.norobb.longcut.map.TrafficKind.HAZARD -> R.string.live_hazard
    io.github.norobb.longcut.map.TrafficKind.JAM -> R.string.live_jam
}
