package io.github.norobb.longcut.nav

import androidx.annotation.StringRes
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Units
import io.github.norobb.longcut.ui.units
import io.github.norobb.longcut.core.Profile
import kotlinx.coroutines.withTimeoutOrNull
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraType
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
import io.github.norobb.longcut.map.SpeedCamera
import io.github.norobb.longcut.map.Traffic
import io.github.norobb.longcut.map.TrafficKind
import io.github.norobb.longcut.map.pointAt
import io.github.norobb.longcut.map.running
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Auto-Führung ohne Android: Verkehr auf der Route, Tempolimit, Blitzer. */

const val TRAFFIC_MS = 180_000L

/** Ab so viel zusätzlichem Stau, in Sekunden, lohnt sich die Frage; bei langen Fahrten ein Zehntel der Restzeit. */
private const val JAM_S = 300
private const val GAIN_S = 120
/** Weiter weg liegt eine Meldung nicht mehr auf der Straße der Route. */
private const val NEAR_M = 40.0

/** Was zwischen hier und dem Ziel auf der Route liegt. */
data class Ahead(val delayS: Int = 0, val closedIds: Set<String> = emptySet(), val accidentIds: Set<String> = emptySet()) {
    val closed get() = closedIds.isNotEmpty()
    /** What nobody has to be asked about twice. */
    val known get() = closedIds + accidentIds
}

/** Meter ab Start, an denen `p` auf der Route liegt, oder null. */
private fun project(line: List<LatLon>, at: DoubleArray, p: LatLon, fromM: Double): Double? {
    var best = NEAR_M
    var found: Double? = null
    val east = cos(Math.toRadians(p[0]))
    for (i in 1 until line.size) {
        if (at[i] < fromM) continue
        val ax = (line[i - 1][1] - p[1]) * east * 111_195
        val ay = (line[i - 1][0] - p[0]) * 111_195
        val dx = (line[i][1] - line[i - 1][1]) * east * 111_195
        val dy = (line[i][0] - line[i - 1][0]) * 111_195
        val len = dx * dx + dy * dy
        val t = if (len > 0) (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0) else 0.0
        val off = hypot(ax + t * dx, ay + t * dy)
        val m = at[i - 1] + t * (at[i] - at[i - 1])
        if (off <= best && m >= fromM) {
            best = off
            found = m
        }
    }
    return found
}

/** Eine Linie zählt nur, wenn sie in Fahrtrichtung mitläuft: Gegenfahrbahn und Querstraße sind nicht gemeint. */
internal fun onRoute(line: List<LatLon>, route: List<LatLon>, at: DoubleArray, fromM: Double): Boolean {
    val hits = line.mapNotNull { project(route, at, it, fromM) }
    return if (line.size == 1) hits.size == 1 else hits.size >= 2 && hits.last() > hits.first()
}

fun ahead(events: List<LiveEvent>, route: List<LatLon>, fromM: Double): Ahead {
    val at = running(route)
    val mine = events.filter { onRoute(it.line, route, at, fromM) }
    return Ahead(mine.sumOf { it.delayS ?: 0 }, mine.filter { it.closed }.map { it.id }.toSet(), mine.filter { it.kind == LiveKind.Accident && !it.closed }.map { it.id }.toSet())
}

/** Neue Sperrung, neuer Unfall oder deutlich mehr Stau als beim letzten Mal. */
fun worthAsking(now: Ahead, baselineS: Int, known: Set<String>, leftS: Double) =
    (now.known - known).isNotEmpty() || now.delayS - baselineS >= max(JAM_S.toDouble(), leftS / 10)

/** Ersparnis des neuen Wegs in Sekunden, oder null, wenn er nicht angeboten werden soll. */
fun gain(current: Ahead, leftS: Double, other: Ahead, otherS: Double): Int? {
    if (other.closed) return null
    val saved = (leftS + current.delayS - otherS - other.delayS).toInt()
    // Um eine Sperrung führt man auch herum, wenn es länger dauert.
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
 * An accident without a figure still counts when a route is chosen, as much as this. It is a weight, not a measurement:
 * it is never shown and never part of a saving.
 */
private const val ACCIDENT_S = 180.0

fun liveFor(events: List<LiveEvent>) = events.mapNotNull { e ->
    val delay = e.delayS?.takeIf { it > 0 }?.toDouble() ?: if (e.kind == LiveKind.Accident) ACCIDENT_S else 0.0
    if (e.closed || delay > 0) Live(e.line, e.closed, delay) else null
}

/** Autobahnnummern aus Namen und Wegweisern, als `A7`. */
fun roads(route: Route, fromStep: Int): List<String> = route.steps.drop(fromStep)
    .flatMap { Regex("\\bA ?([0-9]{1,3})\\b").findAll("${it.name} ${it.destination}").map { m -> "A" + m.groupValues[1] }.toList() }
    .distinct()

/** Rechteck um den Rest der Route. */
fun boxAhead(line: List<LatLon>, fromM: Double): BBox? {
    val at = running(line)
    val rest = line.filterIndexed { i, _ -> at[i] >= fromM }
    if (rest.isEmpty()) return null
    return BBox(rest.minOf { it[0] }, rest.minOf { it[1] }, rest.maxOf { it[0] }, rest.maxOf { it[1] })
}

fun limitAt(route: Route, m: Double): Speed? = route.steps.asSequence().flatMap { it.speeds }.lastOrNull { it.m <= m }

/** Schilder in Meilen je Stunde: gilt am Ort, nicht für das Gerät. Setzt der Führungsdienst mit jedem Standort. */
@Volatile var signsMph = false

/** Was angezeigt wird: die gewählte Einheit, sonst die der Schilder am Ort. */
val mphShown get() = when (units) { Units.AUTO -> signsMph; Units.METRIC -> false; else -> true }

fun shown(kmh: Int, mph: Boolean = mphShown) = if (mph) (kmh / 1.609344).roundToInt() else kmh

@get:StringRes val speedUnit get() = if (mphShown) R.string.drive_speed_mph else R.string.drive_speed

/** `kmh` 255 (frei) und 0 (keine Angabe) taugen nicht zum Vergleichen. */
val Speed?.limitKmh get() = this?.kmh?.takeIf { it in 1..254 } ?: 0

/** Der Kern hat schon nach Fahrtrichtung gefiltert; Abschnitte liefert er ohne Ende, also wie feste Anlagen. Listed ones know theirs. */
fun cameraPoints(cameras: List<Camera>) = cameras.mapNotNull { c ->
    CameraPoint(
        "${c.at}", c.m ?: return@mapNotNull null, c.kmh,
        if (c.kind == CameraType.SECTION) CameraKind.Average else CameraKind.Fixed, CameraDirection.Both, c.endM,
    )
}

val MPH = setOf("US", "GB")

fun countryAt(regions: List<Meta>, at: LatLon) = regions.firstOrNull { r ->
    r.bbox.size == 4 && at[0] in r.bbox[0]..r.bbox[2] && at[1] in r.bbox[1]..r.bbox[3]
}?.country.orEmpty()

/** Test drive for the car review (NF-7): where a car on [route] is after [m] metres. */
fun simulatedFix(route: Route, m: Double, t: Long, elapsedMs: Long): Fix {
    val at = running(route.line)
    val here = m.coerceIn(0.0, at.last())
    val a = pointAt(route.line, at, here)
    val b = pointAt(route.line, at, minOf(here + 5, at.last()))
    val bearing = if (a == b) null else (Math.toDegrees(atan2((b[1] - a[1]) * cos(Math.toRadians(a[0])), b[0] - a[0])) + 360) % 360
    return Fix(a, 5.0, t, (route.lenM / route.durS).takeIf { it.isFinite() && it > 0 } ?: 13.9, bearing, elapsedMs)
}

/** Für die Karte. */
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

fun GuideState.mapCameras() = cameras.map { SpeedCamera(it.at) }

/**
 * Verkehr entlang der gefundenen Wege holen und damit noch einmal planen. Null, wenn nichts stört, der Nutzer
 * Live-Verkehr nicht will oder die Quellen zu lange brauchen: Dann bleibt der erste Vorschlag.
 */
suspend fun App.withTraffic(profile: Profile, first: List<Route>, again: suspend (List<Live>) -> List<Route>): List<Route>? {
    if (profile != Profile.CAR || first.isEmpty() || !store.settings().liveTraffic) return null
    motorways = first.flatMap { roads(it, 0) }.distinct()
    val box = boxAhead(first.flatMap { it.line }, 0.0) ?: return null
    withTimeoutOrNull(15_000) { live.refresh(box) } ?: return null
    val events = live.state.value.events
    if (first.none { r -> ahead(events, r.line, 0.0).let { it.closed || it.delayS > 0 || it.accidentIds.isNotEmpty() } }) return null
    return again(liveFor(events)).ifEmpty { null }
}
