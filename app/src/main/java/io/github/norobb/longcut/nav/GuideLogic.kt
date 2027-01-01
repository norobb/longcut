package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.NavEvent
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Seg
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.core.Warn
import io.github.norobb.longcut.core.Why
import io.github.norobb.longcut.data.Parked
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.map.cut
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.nearest
import io.github.norobb.longcut.map.pointAt
import io.github.norobb.longcut.map.running
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt

private const val RESUME_MS = 6 * 3_600_000L
/** After a new route it has this long to be recognised before the next one is asked for. */
private const val REROUTE_MS = 3_000L
/** A place without a way out must not keep the phone busy: each failure in a row doubles the wait. */
private const val RETRY_MS = 5_000L
/** Longer than this nobody waits for the wished kind of route while driving the wrong way; the direct one is computed beside it. */
const val PATIENCE_MS = 1_500L
const val NO_GPS_MS = 15_000L
/** From here on a car's position is estimated: fixes come every second. */
const val COAST_AFTER_MS = 3_000L

/** A fix without a place, [now] in `elapsedRealtime`: the core then goes on from the last one by itself, as in a tunnel. */
fun placeless(last: Fix, now: Long) = Fix(listOf(999.0, 999.0), 0.0, last.t + (now - last.elapsedMs))

/** Last moved, not just started: a long tour stays resumable. */
fun lastActive(s: Session) = maxOf(s.started, s.state?.lastT ?: 0)

fun expired(s: Session, now: Long) = now - lastActive(s) > RESUME_MS

/** As near as this, straight and along the way, letting go of the car means having parked. */
private const val PARKED_M = 300.0
private const val PARKED_LEFT_M = 1000.0
/** Faster than this, in m/s, nobody has parked: only the connection is gone. */
private const val PARKED_SPEED = 3.0
/** Older than this, a position says nothing about standing: the garage has no GPS. */
private const val PARKED_FIX_MS = 10_000L
/** A position vaguer than this, in metres, says nothing about where the car stands: in the garage only the network has one. */
private const val PARKED_ACC_M = 50.0

/** [fix] if it is exact enough, else the [last] one that was. Without a measured speed the way since then gives it. */
fun sure(fix: Fix, last: Fix?): Fix? {
    if (!(fix.acc < PARKED_ACC_M)) return last
    if (fix.speed != null || last == null) return fix
    val s = (fix.elapsedMs - last.elapsedMs) / 1000.0
    return if (s <= 0) last else fix.copy(speed = meters(last.at, fix.at) / s)
}

/** The car lets go here, [now] in `elapsedRealtime`: is that the end of the drive? */
fun parkedAt(s: GuideState, now: Long): Boolean {
    val fix = s.sure ?: return false
    val view = s.view ?: return false
    val end = s.session.route.line.lastOrNull() ?: return false
    return s.session.profile == Profile.CAR && s.session.walkedM > 100 && view.leftM <= PARKED_LEFT_M && meters(fix.at, end) <= PARKED_M &&
        ((fix.speed ?: 0.0) < PARKED_SPEED || now - fix.elapsedMs > PARKED_FIX_MS)
}

/** Whoever walks on from the car takes the guidance along, but not the car: from this far on it must have been driven again. */
private const val ON_FOOT_M = 1000.0

/** Faster than this, in m/s, nobody walks. */
private const val DRIVEN_SPEED = 4.0

/** Was the car driven on after it had let go: a stop on the way, or only the connection was lost? A single wild value does not count. */
fun droveOn(before: Boolean, connected: Boolean, measured: Double?, smoothed: Double?) =
    !connected && (before || minOf(measured ?: 0.0, smoothed ?: 0.0) > DRIVEN_SPEED)

/** The spot saved when the car let go on this way still holds where one arrives [at], unless one has [driven] there. */
fun leftBehind(p: Parked?, s: Session, at: LatLon, driven: Boolean) = !driven && p != null && p.time >= s.started && meters(p.at, at) < ON_FOOT_M

/**
 * Round trips are never recalculated: the destination would be the start and the loop gone. A shared one only gets led
 * back to.
 */
fun mayReroute(kind: Kind, offRoute: Boolean, running: Boolean, now: Long, notBefore: Long, shared: Boolean = false) =
    (kind != Kind.ROUND || shared) && offRoute && !running && now >= notBefore

/** Milliseconds until the next try, after [failures] in a row without a new route. The first try never waits. */
fun rerouteWait(failures: Int) = if (failures == 0) REROUTE_MS else minOf(RETRY_MS shl (failures - 1).coerceAtMost(3), 30_000L)

/** How far ahead of the progress one may be led back to a shared route. */
private const val REJOIN_M = 1000.0
/** This close to a shared route one is on it: nothing to lead to. */
const val ON_ROUTE_M = 40.0

/** Where, in metres along `line`, to lead back to: the start of the shared part, or the nearest point just ahead of the progress. */
fun rejoin(line: List<LatLon>, at: LatLon, passed: Double, lead: Double): Double =
    if (passed <= lead) lead else nearest(line, at, passed, passed + REJOIN_M)?.m ?: passed

/** With this much left of a way loaded from the net, a wrong turn leads back to it: planning it anew takes long. */
internal const val LONG_M = 50_000.0
/** How far ahead the way is joined again: far enough for the router to leave the old one for a faster street. */
private const val AHEAD_M = 50_000.0
/** With less than this left after the joining point the way is planned afresh. */
private const val REST_M = 10_000.0
/** Farther off than this the old way is given up. */
private const val LOST_M = 20_000.0

/** Metres along `line` to lead back to after a wrong turn on a long way, null: plan afresh. A stop ahead is not skipped. */
fun wayBackOn(line: List<LatLon>, at: LatLon, passed: Double, vias: List<LatLon>): Double? {
    val total = running(line).lastOrNull() ?: return null
    val near = nearest(line, at, passed, passed + 2 * LOST_M)?.takeIf { it.off <= LOST_M } ?: return null
    val stop = vias.firstOrNull()?.let { nearest(line, it, passed)?.m }
    return minOf(near.m + AHEAD_M, stop ?: total).takeIf { total - passed >= LONG_M && total - it >= REST_M }
}

/** The turn where the way leading there runs into the shared route. */
private fun junction(there: List<LatLon>, rest: List<LatLon>): Turn {
    if (there.size < 2 || rest.size < 2) return Turn.STRAIGHT
    val a = running(there)
    val b = running(rest)
    val angle = (heading(rest[0], pointAt(rest, b, 15.0)) - heading(pointAt(there, a, a.last() - 15), there.last()) + 540) % 360 - 180
    val left = angle < 0
    return when (abs(angle)) {
        in 0.0..25.0 -> Turn.STRAIGHT
        in 25.0..60.0 -> if (left) Turn.SLIGHT_LEFT else Turn.SLIGHT_RIGHT
        in 60.0..135.0 -> if (left) Turn.LEFT else Turn.RIGHT
        in 135.0..170.0 -> if (left) Turn.SHARP_LEFT else Turn.SHARP_RIGHT
        else -> Turn.U_TURN
    }
}

/** Steps this close to the start of the rest belong to the junction. */
private const val JUNCTION_M = 5.0

/** `there` followed by `rest` as one route to guide: one arrival, and one turn where the second departure was. */
fun spliced(there: Route, rest: Route): Route {
    val shift = there.line.size
    fun moved(s: Step) = s.copy(i = s.i + shift, m = s.m + there.lenM, speeds = s.speeds.map { it.copy(m = it.m + there.lenM) })
    // Also the junction of an earlier way back, which a cut can leave a hair behind the start.
    val start = rest.steps.takeWhile { it.m < JUNCTION_M && it.turn != Turn.ARRIVE }
    val turn = listOfNotNull(start.lastOrNull()?.let { moved(it).copy(i = shift, m = there.lenM, turn = junction(there.line, rest.line)) })
    return joined(there, rest).copy(steps = there.steps.filter { it.turn != Turn.ARRIVE } + turn + rest.steps.drop(start.size).map(::moved))
}

fun tooLong(newS: Double, leftS: Double?) = leftS != null && newS > leftS * 1.3 + 180

/** State for the new route: what was travelled and the speed stay, position and announcements start anew. */
fun carried(old: NavState?) =
    // Without `markM = 0` the core would count the old distance as travelled a second time.
    old?.copy(m = 0.0, markM = 0.0, peakM = 0.0, offSince = null, saidStep = 0, saidStage = 0, saidPoi = 0, arrived = false)

private const val JUMP_SLACK_M = 100.0

/** One is not faster than this, in m/s, with this mode, unless the GPS itself measures more speed (ferry). */
private fun fastest(p: Profile) = when (p) { Profile.FOOT -> 6.0; Profile.BIKE -> 17.0; Profile.SCOOTER -> 10.0; Profile.CAR -> 70.0 }

/** Increase in travelled distance that could not be covered in the time since the last mark; otherwise 0. */
fun jumped(profile: Profile, old: NavState?, new: NavState, speed: Double?): Double {
    val gained = new.walkedM - (old?.walkedM ?: 0.0)
    val seconds = ((new.markT - (old?.markT ?: new.markT)) / 1000.0).coerceAtLeast(0.0)
    val limit = maxOf(fastest(profile), (speed?.takeIf { it in 0.0..90.0 } ?: 0.0) * 1.5)
    return if (gained > limit * seconds + JUMP_SLACK_M) gained else 0.0
}

/** Metres of the joined way that lie behind: what was walked before a new route, plus the progress on this one. */
fun passed(s: Session) = (s.done?.lenM ?: 0.0) + (s.state?.peakM ?: 0.0)

/** The first `upTo` metres of a route. */
fun head(route: Route, upTo: Double): Route {
    val at = running(route.line)
    val len = upTo.coerceIn(0.0, at.lastOrNull() ?: 0.0)
    val line = cut(route.line, at, 0.0, len)
    var start = 0.0
    val segs = route.segs.mapNotNull { s ->
        val left = len - start
        start += s.lenM
        if (left <= 0 || line.isEmpty()) null
        else if (left >= s.lenM) s.copy(i = minOf(s.i, line.lastIndex))
        else s.copy(i = minOf(s.i, line.lastIndex), lenM = left, durS = s.durS * left / s.lenM)
    }
    // shortcut: ascent and reasons prorated; exact values would only be possible in the core.
    val part = if (route.lenM > 0) (len / route.lenM).coerceAtMost(1.0) else 0.0
    return route.copy(
        line = line, segs = segs, lenM = len, durS = segs.sumOf { it.durS }, upM = route.upM * part, downM = route.downM * part,
        why = route.why.map { it.copy(m = it.m * part) }, pois = route.pois.filter { it.m <= len }, steps = emptyList(),
    )
}

/** Appends the new route to what has already been travelled. */
fun joined(done: Route?, next: Route): Route {
    if (done == null || done.line.isEmpty()) return next
    val time = done.durS + next.durS
    return next.copy(
        line = done.line + next.line,
        segs = done.segs + next.segs.map { it.copy(i = it.i + done.line.size) },
        lenM = done.lenM + next.lenM,
        durS = time,
        upM = done.upM + next.upM,
        downM = done.downM + next.downM,
        beauty = if (time > 0) (done.beauty * done.durS + next.beauty * next.durS) / time else next.beauty,
        why = (done.why + next.why).groupBy { it.k }.map { (k, w) -> Why(k, w.sumOf { it.m }) }.sortedByDescending { it.m },
        pois = done.pois + next.pois.map { it.copy(m = it.m + done.lenM) },
        // One part certainly dark: the estimate about the other adds nothing.
        warn = (done.warn + next.warn).distinct().let { if (Warn.DARK in it) it - Warn.DARK_ESTIMATED else it },
        steps = next.steps,
    )
}

/** Order of the announcements; after arrival nothing else matters. */
fun ordered(events: List<NavEvent>): List<NavEvent> =
    if (NavEvent.Arrived in events) listOf(NavEvent.Arrived)
    else events.sortedBy {
        when (it) {
            NavEvent.Arrived -> 0
            NavEvent.OffRoute -> 1
            is NavEvent.TurnAhead -> if (it.stage >= 2) 2 else 4
            NavEvent.BackOnRoute -> 3
            is NavEvent.PoiAhead -> 5
            NavEvent.WeakGps -> 6
        }
    }

/** Vibration patterns (pause, on, pause, …), distinguishable in a trouser pocket. */
enum class Buzz(vararg val ms: Long) {
    LEFT(0, 90, 120, 90),
    RIGHT(0, 450),
    ALERT(0, 180, 90, 180, 90, 180),
    ARRIVE(0, 70, 80, 70, 80, 600),
    TICK(0, 40),
}

fun buzz(turn: Turn) = when (turn) {
    Turn.SLIGHT_LEFT, Turn.LEFT, Turn.SHARP_LEFT -> Buzz.LEFT
    Turn.SLIGHT_RIGHT, Turn.RIGHT, Turn.SHARP_RIGHT -> Buzz.RIGHT
    Turn.U_TURN, Turn.STEPS_UP, Turn.STEPS_DOWN, Turn.PUSH, Turn.FERRY -> Buzz.ALERT
    Turn.DEPART, Turn.STRAIGHT, Turn.RIDE, Turn.ROUNDABOUT, Turn.ARRIVE -> Buzz.TICK
}

/** Rounded the way one would say it: up to 200 m to tens, above that to fifties. */
fun spokenMeters(m: Double): Int =
    if (m < 200) (m / 10).roundToInt().coerceAtLeast(1) * 10 else (m / 50).roundToInt() * 50

/** Direction from a to b in degrees, 0 = north. */
fun heading(a: LatLon, b: LatLon) =
    (Math.toDegrees(atan2((b[1] - a[1]) * cos(Math.toRadians(a[0])), b[0] - a[0])) + 360) % 360

/**
 * Angle to the next point of the line, relative to the heading: 0 = ahead, 90 = right.
 * Only looked for around [passed], the progress: this is asked with every fix, and a line may be thousands of
 * kilometres long.
 */
fun wayBack(line: List<LatLon>, at: LatLon, looking: Double, passed: Double = 0.0): Double {
    val near = nearest(line, at, passed - LOST_M, passed + LOST_M) ?: return 0.0
    return (heading(at, near.at) - looking + 360) % 360
}

/** Route segment one is on `m` metres after the start. */
fun segAt(route: Route, m: Double): Seg? {
    var end = 0.0
    return route.segs.firstOrNull { end += it.lenM; end > m } ?: route.segs.lastOrNull()
}
