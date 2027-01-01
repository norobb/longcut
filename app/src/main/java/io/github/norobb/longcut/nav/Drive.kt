package io.github.norobb.longcut.nav

import androidx.annotation.StringRes
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Units
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.ui.units
import io.github.norobb.longcut.core.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraType
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Live
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Speed
import io.github.norobb.longcut.live.BBox
import io.github.norobb.longcut.live.CameraDirection
import io.github.norobb.longcut.live.CameraKind
import io.github.norobb.longcut.live.CameraPoint
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.live.LiveKind
import io.github.norobb.longcut.live.LiveRepository
import io.github.norobb.longcut.map.SpeedCamera
import io.github.norobb.longcut.map.Traffic
import io.github.norobb.longcut.map.TrafficKind
import io.github.norobb.longcut.map.pointAt
import io.github.norobb.longcut.map.running
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Car guidance without Android: traffic on the route, speed limit, speed cameras. */

const val TRAFFIC_MS = 180_000L
/** How often what is left of the known traffic is counted again. */
const val COUNT_MS = 20_000L
internal const val COSTLY_REST_MS = 900_000L

/** From this much additional jam, in seconds, asking is worthwhile; on long trips a tenth of the remaining time. */
private const val JAM_S = 300
/** Where planning costs much, an ordinary jam is looked at once it has grown by this much. */
private const val BIG_JAM_S = 900
private const val GAIN_S = 120
/** Further away than this, a report no longer lies on the road of the route. */
private const val NEAR_M = 40.0

/** What lies on the route between here and the destination. */
data class Ahead(
    val delayS: Int = 0, val closedIds: Set<String> = emptySet(), val accidentIds: Set<String> = emptySet(),
    /** Part of [delayS] from jams one is in or just before. */
    val hereS: Int = 0,
) {
    val closed get() = closedIds.isNotEmpty()
    /** What nobody has to be asked about twice. */
    val known get() = closedIds + accidentIds
}

/** Side of a cell of [RouteIndex] in degrees, about 2 km. */
private const val CELL = 0.02
/** [NEAR_M] in degrees, enough for east and west up to 80° of latitude. */
private const val MARGIN = 0.0021

/**
 * The route sorted into cells. The reports for a trip across a continent have tens of thousands of points, and comparing
 * each with every piece of the route froze the app.
 */
internal class RouteIndex(val route: List<LatLon>) {
    private val at = running(route)

    /** Per cell the pieces, by the number of their end point and in order, that pass through it or close by. */
    private val cells = HashMap<Long, MutableList<Int>>()

    init {
        for (i in 1 until route.size) {
            val a = route[i - 1]
            val b = route[i]
            for (y in cell(min(a[0], b[0]) - MARGIN)..cell(max(a[0], b[0]) + MARGIN)) {
                for (x in cell(min(a[1], b[1]) - MARGIN)..cell(max(a[1], b[1]) + MARGIN)) cells.getOrPut(key(y, x)) { ArrayList() }.add(i)
            }
        }
    }

    private fun cell(deg: Double) = floor(deg / CELL).toInt()

    private fun key(y: Int, x: Int) = y * 100_000L + x

    /**
     * Metres from the start at which [p] lies on the route, not before [fromM] and no farther off than [within] (at most [NEAR_M]), or null.
     * Of equally near places, as on a road driven out and back, [first] takes the earliest, else the latest.
     */
    fun project(p: LatLon, fromM: Double, within: Double = NEAR_M, first: Boolean = false): Double? {
        var best = within
        var found: Double? = null
        val east = cos(Math.toRadians(p[0]))
        for (i in cells[key(cell(p[0]), cell(p[1]))] ?: return null) {
            if (at[i] < fromM) continue
            val ax = (route[i - 1][1] - p[1]) * east * 111_195
            val ay = (route[i - 1][0] - p[0]) * 111_195
            val dx = (route[i][1] - route[i - 1][1]) * east * 111_195
            val dy = (route[i][0] - route[i - 1][0]) * 111_195
            // The cells are coarse: most pieces in one are farther off.
            if (min(ax, ax + dx) > best || max(ax, ax + dx) < -best || min(ay, ay + dy) > best || max(ay, ay + dy) < -best) continue
            val len = dx * dx + dy * dy
            val t = if (len > 0) (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0) else 0.0
            val off = hypot(ax + t * dx, ay + t * dy)
            val m = at[i - 1] + t * (at[i] - at[i - 1])
            // The margin: rounding alone would decide between two passes of the same road.
            if (m >= fromM && if (first && found != null) off < best - 0.01 else off <= best) {
                best = off
                found = m
            }
        }
        return found
    }

    /** A line only counts if it runs along in driving direction: the other carriageway and a crossing road are not meant. */
    fun covers(line: List<LatLon>, fromM: Double): Boolean {
        val hits = line.mapNotNull { project(it, fromM) }
        return if (line.size == 1) hits.size == 1 else hits.size >= 2 && hits.last() > hits.first()
    }

    /**
     * How much of [line] is still ahead of [fromM], by length, and how many metres off it begins; null if none of it
     * is. Also a jam one is in counts when only one of its few points is left ahead.
     */
    fun stretch(line: List<LatLon>, fromM: Double): Pair<Double, Double>? {
        val whole = line.mapNotNull { project(it, 0.0) }
        // The report may begin behind the start of the route: a new route often starts in the middle of the jam.
        val inside = line.size >= 2 && project(line.first(), 0.0) == null && project(line.last(), 0.0).let { it != null && it > NEAR_M } &&
            RouteIndex(line).project(route.first(), 0.0) != null
        val first = if (inside) 0.0 else whole.firstOrNull()
        val last = whole.lastOrNull()
        if (first != null && last != null && last > first && last > fromM) {
            // Against the report's own length too: the route may hold only a piece of it.
            return ((last - max(first, fromM)) / max(last - first, running(line).last())).coerceAtMost(1.0) to first - fromM
        }
        // A report of a single point, or the later pass of a road driven twice.
        if (!covers(line, fromM)) return null
        return 1.0 to line.firstNotNullOf { project(it, fromM) } - fromM
    }
}

/** The last one built: the route being driven is asked about again and again. */
@Volatile private var latest: RouteIndex? = null

internal fun indexOf(route: List<LatLon>): RouteIndex = latest?.takeIf { it.route === route } ?: RouteIndex(route).also { latest = it }

/** Not on the screen's thread: thousands of reports along a long route take a while. */
fun ahead(events: List<LiveEvent>, route: List<LatLon>, fromM: Double): Ahead {
    if (events.isEmpty()) return Ahead()
    val index = indexOf(route)
    var delay = 0.0
    var here = 0.0
    val mine = events.filter { e ->
        val (share, startsIn) = index.stretch(e.line, fromM) ?: return@filter false
        // Of a jam one is already in, only what lies ahead still counts.
        val s = (e.delayS ?: 0) * share
        delay += s
        if (startsIn <= HERE_M) here += s
        true
    }
    return Ahead(delay.roundToInt(), mine.filter { it.closed }.map { it.id }.toSet(), mine.filter { it.kind == LiveKind.Accident && !it.closed }.map { it.id }.toSet(), here.roundToInt())
}

/** A jam beginning this close is the one that already slows the car. */
private const val HERE_M = 500.0

/** New closure, new accident or noticeably more jam than last time. */
fun worthAsking(now: Ahead, baselineS: Int, known: Set<String>, leftS: Double) =
    (now.known - known).isNotEmpty() || now.delayS - baselineS >= max(JAM_S.toDouble(), leftS / 10)

/**
 * Whether another way is to be computed now, [sudden] being [worthAsking]. [costly]: a long way with no region here, so only
 * for something new or a much longer jam, and only when [rested] since the last plan.
 */
fun worthPlanning(sudden: Boolean, now: Ahead, baselineS: Int, costly: Boolean, rested: Boolean) =
    if (costly) rested && (sudden || now.delayS - baselineS >= BIG_JAM_S) else sudden || worthLooking(now)

/** Time saved by the new way in seconds, or null if it should not be offered. */
fun gain(current: Ahead, leftS: Double, other: Ahead, otherS: Double): Int? {
    if (other.closed) return null
    // Both durations hold the traffic already: the one left as [NavView.withJam] counts it, the other one as planned.
    val saved = (leftS - otherS).toInt()
    // A closure is also driven around when that takes longer.
    // The jam behind an accident often is not reported yet: a short detour is worth offering.
    val spares = (current.accidentIds - other.accidentIds).isNotEmpty()
    return saved.takeIf { current.closed || it >= GAIN_S || spares && it >= -DETOUR_S }
}

/** Around an accident one may lose this much, in seconds. */
private const val DETOUR_S = 240

/** Time is lost ahead, so another way may be quicker even without a sudden change. */
fun worthLooking(now: Ahead) = now.delayS >= GAIN_S

/** Who said no is asked again only for clearly more. [refused] is what was saved then, null if nobody refused. */
fun mayOffer(savedS: Int, refused: Int?) = refused == null || savedS >= refused + GAIN_S

/**
 * An accident or jam without a figure still counts when a route is chosen, as much as this. It is a weight, not a
 * measurement: it is never shown and never part of a saving. Most sources give no figure.
 */
private const val UNKNOWN_S = 180.0

fun liveFor(events: List<LiveEvent>) = events.mapNotNull { e ->
    val delay = e.delayS?.takeIf { it > 0 }?.toDouble() ?: 0.0
    val weight = if (delay == 0.0 && (e.kind == LiveKind.Accident || e.kind == LiveKind.Jam)) UNKNOWN_S else 0.0
    if (e.closed || delay > 0 || weight > 0) Live(e.line, e.closed, delay, weight) else null
}

private val MOTORWAY = Regex("\\bA ?([0-9]{1,3})\\b")

/** Motorway numbers from names and signposts, as `A7`. */
fun roads(route: Route, fromStep: Int): List<String> = route.steps.drop(fromStep)
    .flatMap { MOTORWAY.findAll("${it.name} ${it.destination}").map { m -> "A" + m.groupValues[1] }.toList() }
    .distinct()

/** Rectangle around the rest of the route. */
fun boxAhead(line: List<LatLon>, fromM: Double): BBox? {
    val at = running(line)
    val rest = line.filterIndexed { i, _ -> at[i] >= fromM }
    if (rest.isEmpty()) return null
    return BBox(rest.minOf { it[0] }, rest.minOf { it[1] }, rest.maxOf { it[0] }, rest.maxOf { it[1] })
}

fun limitAt(route: Route, m: Double): Speed? = route.steps.asSequence().flatMap { it.speeds }.lastOrNull { it.m <= m }

/**
 * Signs in miles per hour: applies at the place, not to the device. The guidance service sets it with every location.
 */
@Volatile var signsMph = false

/** What is displayed: the chosen unit, otherwise the one of the signs at the place. */
val mphShown get() = when (units) { Units.AUTO -> signsMph; Units.METRIC -> false; else -> true }

fun shown(kmh: Int, mph: Boolean = mphShown) = if (mph) (kmh / 1.609344).roundToInt() else kmh

@get:StringRes val speedUnit get() = if (mphShown) R.string.drive_speed_mph else R.string.drive_speed

/** `kmh` 255 (unlimited) and 0 (not specified) are no use for comparing. */
val Speed?.limitKmh get() = this?.kmh?.takeIf { it in 1..254 } ?: 0

/**
 * The core has already filtered by driving direction; it delivers sections without an end, so like fixed installations.
 * Listed ones know theirs.
 */
fun cameraPoints(cameras: List<Camera>) = cameras.mapNotNull { c ->
    CameraPoint(
        "${c.at}", c.m ?: return@mapNotNull null, c.kmh,
        if (c.kind == CameraType.SECTION) CameraKind.Average else CameraKind.Fixed, CameraDirection.Both, c.endM,
    )
}

val MPH = setOf("US", "GB")

fun countryAt(regions: List<Meta>, at: LatLon) = countriesAt(regions, at).firstOrNull().orEmpty()

/** The boxes of the regions overlap at a border: there no single one of them tells the country. */
fun countriesAt(regions: List<Meta>, at: LatLon) = regions.filter { it.contains(at) }.map { it.country }.distinct()

/**
 * The cameras that may be shown and announced to a driver at [at]: none where that is off or no region tells the country,
 * and never one that stands where it is off. In overlapping regions every country has to allow it, for the driver as for
 * the camera; a camera outside all of them is from Spain's list.
 */
fun allowedCameras(all: List<Camera>, regions: List<Meta>, at: LatLon, warns: (String) -> Boolean) =
    if (countriesAt(regions, at).let { it.isEmpty() || !it.all(warns) }) emptyList()
    else all.filter { c -> countriesAt(regions, c.at).ifEmpty { listOf("ES") }.all(warns) }

/** Test drive for the car review (NF-7): where a car on [route] is after [m] metres. */
fun simulatedFix(route: Route, m: Double, t: Long, elapsedMs: Long): Fix {
    val at = running(route.line)
    val here = m.coerceIn(0.0, at.last())
    val a = pointAt(route.line, at, here)
    val b = pointAt(route.line, at, minOf(here + 5, at.last()))
    val bearing = if (a == b) null else (Math.toDegrees(atan2((b[1] - a[1]) * cos(Math.toRadians(a[0])), b[0] - a[0])) + 360) % 360
    return Fix(a, 5.0, t, (route.lenM / route.durS).takeIf { it.isFinite() && it > 0 } ?: 13.9, bearing, elapsedMs)
}

/** For the map. */
fun GuideState.mapTraffic() = traffic.map {
    Traffic(it.line, it.mark)
}

val LiveEvent.mark get() = when {
    closed -> TrafficKind.CLOSED
    kind == LiveKind.Works -> TrafficKind.ROADWORKS
    kind == LiveKind.Accident -> TrafficKind.ACCIDENT
    kind == LiveKind.Hazard -> TrafficKind.HAZARD
    else -> TrafficKind.JAM
}

/** The limit to show: 255 where there is none. */
data class LimitSign(val kmh: Int, val over: Boolean)

/** Only what stands in the map as signposted; a guess from the kind of road is no sign. */
fun limitSign(s: GuideState): LimitSign? {
    val m = s.view?.takeIf { !s.apart && s.session.profile == Profile.CAR }?.state?.m ?: return null
    val limit = limitAt(s.session.route, m)?.takeIf { !it.assumed && it.kmh > 0 } ?: return null
    return LimitSign(limit.kmh, limit.kmh < 255 && ((s.fix?.speed ?: 0.0) * 3.6).roundToInt() > limit.kmh + 1)
}

fun List<Camera>.mapCameras() = map { SpeedCamera(it.at) }

/**
 * Fetch traffic along the ways found and plan again with it. Null if nothing disturbs, the user does not
 * want live traffic, the sources take too long or planning again fails: then the first suggestion stays.
 */
suspend fun App.withTraffic(profile: Profile, first: List<Route>, sources: LiveRepository = live, again: suspend (List<Live>) -> List<Route>): List<Route>? {
    if (profile != Profile.CAR || first.isEmpty() || !store.settings().liveTraffic) return null
    val box = withContext(Dispatchers.Default) {
        motorways = first.flatMap { roads(it, 0) }.distinct()
        boxAhead(first.flatMap { it.line }, 0.0)
    } ?: return null
    withTimeoutOrNull(15_000) { sources.refresh(box) } ?: return null
    val events = sources.state.value.events
    val free = withContext(Dispatchers.Default) {
        val counting = events.filter { liveFor(listOf(it)).isNotEmpty() }
        first.none { r -> indexOf(r.line).let { index -> counting.any { index.covers(it.line, 0.0) } } }
    }
    if (free) return null
    return try { again(liveFor(events)).ifEmpty { null } } catch (_: CoreError) { null }
}
