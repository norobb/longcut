package io.github.norobb.longcut.ui

import android.content.res.Resources
import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.norobb.longcut.data.Units
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.nav.Stop
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

const val MILE = 1609.344

/** Gewählte Einheiten; setzt nur der [io.github.norobb.longcut.data.Store]. Als State, damit offene Ansichten folgen. */
var units by mutableStateOf(Units.AUTO)

/** Kleine Einheit neben der Meile (Meter je Einheit, true = Fuß, false = Yard), null = metrisch. */
fun smallImperial(l: Locale, u: Units = units): Pair<Double, Boolean>? = when (u) {
    Units.METRIC -> null
    Units.MILES_FEET -> 0.3048 to true
    Units.MILES_YARDS -> 0.9144 to false
    Units.AUTO -> when {
        l.language != "en" -> null
        l.country == "US" -> 0.3048 to true
        l.country == "GB" -> 0.9144 to false
        else -> null
    }
}

/** Höhenmeter: in jedem Meilenmaß in Fuß. */
fun Resources.height(m: Double): String {
    val n = NumberFormat.getIntegerInstance(configuration.locales[0])
    return if (smallImperial(configuration.locales[0]) != null) getString(R.string.unit_ft, n.format((m / 0.3048).roundToInt()))
    else getString(R.string.unit_m, n.format(m.roundToInt()))
}

/** Unter 0,1 Meile die kleine Einheit, auf 10 gerundet, ab 300 auf 50. */
fun small(m: Double, unit: Double): Int = (m / unit).let { if (it < 300) (it / 10).roundToInt() * 10 else (it / 50).roundToInt() * 50 }

/** Unter 1 km auf 10 m gerundet, darüber mit einer Nachkommastelle; Meilen, wo das Gerät so eingestellt ist. */
fun Resources.distance(m: Double): String {
    val n = NumberFormat.getInstance(configuration.locales[0])
    smallImperial(configuration.locales[0])?.let { (unit, feet) ->
        if (m < MILE / 10) return getString(if (feet) R.string.unit_ft else R.string.unit_yd, n.format(small(m, unit)))
        n.maximumFractionDigits = if (m < 99.5 * MILE) 1 else 0
        return getString(R.string.unit_mi, n.format(m / MILE))
    }
    if (m < 995) return getString(R.string.unit_m, n.format((m / 10).roundToInt() * 10))
    n.maximumFractionDigits = if (m < 99_500) 1 else 0
    return getString(R.string.unit_km, n.format(m / 1000))
}

fun Resources.minutes(s: Double): String {
    val min = (s / 60).roundToInt().coerceAtLeast(1)
    return when {
        min < 60 -> getString(R.string.unit_min, min)
        min % 60 == 0 -> getString(R.string.unit_h, min / 60)
        else -> getString(R.string.unit_h_min, min / 60, min % 60)
    }
}

/** "4 min quicker", "3 min longer" or "about as long". */
fun Resources.differs(seconds: Double): String {
    val min = (seconds / 60).roundToInt()
    return when {
        min == 0 -> getString(R.string.route_same)
        min > 0 -> getString(R.string.route_extra, minutes(min * 60.0))
        else -> getString(R.string.way_quicker, minutes(-min * 60.0))
    }
}

/** What a stop costs: "+4 min", or, where no roads tell, how far beside the route it lies. */
fun Resources.detour(s: Stop): String = s.extraS?.let(::differs) ?: getString(R.string.stop_beside, distance(s.offM))

/** "in 12 km, +4 min", [m] metres after the start of the route. */
fun Resources.ahead(s: Stop, m: Double) = getString(R.string.stop_in, distance((s.m - m).coerceAtLeast(0.0))) + ", " + detour(s)

// From the context's language: the process default is not the app's once no screen is left (guide notification).
fun clock(ctx: android.content.Context, unixMs: Long): String = DateFormat.getTimeFormat(ctx).format(Date(unixMs))

@get:StringRes
val Profile.label get() = when (this) { Profile.FOOT -> R.string.profile_foot; Profile.BIKE -> R.string.profile_bike; Profile.SCOOTER -> R.string.profile_scooter; Profile.CAR -> R.string.profile_car }
@get:DrawableRes
val Profile.icon get() = when (this) { Profile.FOOT -> R.drawable.ic_foot; Profile.BIKE -> R.drawable.ic_bike; Profile.SCOOTER -> R.drawable.ic_scooter; Profile.CAR -> R.drawable.ic_car }

@get:StringRes
val Like.label get() = when (this) {
    Like.SEA -> R.string.like_sea; Like.GREEN -> R.string.like_green; Like.HISTORIC -> R.string.like_historic
    Like.VIEW -> R.string.like_view; Like.QUIET -> R.string.like_quiet; Like.SHADE -> R.string.like_shade
}
@get:DrawableRes
val Like.icon get() = when (this) {
    Like.SEA -> R.drawable.ic_waves; Like.GREEN -> R.drawable.ic_forest; Like.HISTORIC -> R.drawable.ic_historic
    Like.VIEW -> R.drawable.ic_view; Like.QUIET -> R.drawable.ic_quiet; Like.SHADE -> R.drawable.ic_shade
}

@get:StringRes
val Kind.label get() = when (this) {
    Kind.SCENIC -> R.string.kind_scenic; Kind.BALANCED -> R.string.kind_balanced; Kind.DIRECT -> R.string.kind_direct; Kind.ROUND -> R.string.kind_round
}

@get:DrawableRes
val Turn.icon get() = when (this) {
    Turn.DEPART, Turn.STRAIGHT, Turn.RIDE -> R.drawable.ic_t_straight
    Turn.SLIGHT_LEFT -> R.drawable.ic_t_slight_left; Turn.LEFT -> R.drawable.ic_t_left; Turn.SHARP_LEFT -> R.drawable.ic_t_sharp_left
    Turn.SLIGHT_RIGHT -> R.drawable.ic_t_slight_right; Turn.RIGHT -> R.drawable.ic_t_right; Turn.SHARP_RIGHT -> R.drawable.ic_t_sharp_right
    Turn.U_TURN -> R.drawable.ic_t_u_turn; Turn.ROUNDABOUT -> R.drawable.ic_t_roundabout
    Turn.STEPS_UP -> R.drawable.ic_t_steps; Turn.STEPS_DOWN -> R.drawable.ic_t_steps_down; Turn.PUSH -> R.drawable.ic_foot
    Turn.FERRY -> R.drawable.ic_t_ferry; Turn.ARRIVE -> R.drawable.ic_t_arrive
}

private val ROUNDABOUTS = listOf(
    R.drawable.ic_t_roundabout_45, R.drawable.ic_t_roundabout_90, R.drawable.ic_t_roundabout_135, R.drawable.ic_t_roundabout_180,
    R.drawable.ic_t_roundabout_225, R.drawable.ic_t_roundabout_270, R.drawable.ic_t_roundabout_315, R.drawable.ic_t_roundabout_360,
)

/** A roundabout shows where one leaves it, to the nearest 45 degrees. */
@get:DrawableRes
val Step.icon get() = if (turn == Turn.ROUNDABOUT && angle in 1..360) ROUNDABOUTS[((angle + 22) / 45).coerceIn(1, 8) - 1] else turn.icon

/** Symbol für Suchtreffer und Punkte am Weg. */
@DrawableRes
fun placeIcon(kind: String) = when (kind) {
    "beach" -> R.drawable.ic_beach
    "park", "garden" -> R.drawable.ic_green
    "historic", "castle", "square" -> R.drawable.ic_historic
    "viewpoint", "peak" -> R.drawable.ic_view
    "attraction" -> R.drawable.ic_attraction
    "water", "drinking_water" -> R.drawable.ic_drinking_water
    "church" -> R.drawable.ic_church
    "art", "museum" -> R.drawable.ic_museum
    "cafe" -> R.drawable.ic_cafe
    "restaurant" -> R.drawable.ic_restaurant
    "toilets" -> R.drawable.ic_toilets
    "station" -> R.drawable.ic_station
    "lighthouse" -> R.drawable.ic_lit
    "bench" -> R.drawable.ic_bench
    "street", "address" -> R.drawable.ic_route
    else -> R.drawable.ic_place
}

@get:StringRes
val Err.text get() = when (this) {
    Err.ROADS -> R.string.err_roads
    Err.OUTSIDE_REGION -> R.string.err_outside; Err.NO_WAY_START -> R.string.err_no_way_start; Err.NO_WAY_END -> R.string.err_no_way_end
    Err.NO_ROUTE -> R.string.err_no_route; Err.TOO_CLOSE -> R.string.err_too_close; Err.TOO_FAR -> R.string.err_too_far
    Err.BAD_REQUEST, Err.INTERNAL -> R.string.err_internal
}
