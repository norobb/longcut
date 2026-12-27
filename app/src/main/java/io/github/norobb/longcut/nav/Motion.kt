package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.map.Shot
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.pointAt
import io.github.norobb.longcut.map.running
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

// How the own position moves between two fixes, without Android: the phone and the car draw the same.

/** Smallest turn from [a] to [b] in degrees, −180..180. */
fun turned(a: Double, b: Double) = ((b - a) % 360 + 540) % 360 - 180

/** From this speed (m/s) on, the GPS course is worth more than what was known; below, it wanders. */
private fun trusted(p: Profile) = when (p) { Profile.CAR -> 2.5; Profile.BIKE, Profile.SCOOTER -> 1.5; Profile.FOOT -> 0.7 }

/** A course this close to the route is the route: its direction is steadier and knows the bend. */
private const val SAME_WAY = 45.0
/** Facing further away from the route than this is no jitter: whoever stops then still looks that way. */
private const val OTHER_WAY = 100.0

/**
 * Which way one goes. [route] is the direction of the route here, null beside it; [old] what was shown last, null at the start.
 * In stop-and-go traffic the measured course points anywhere, so it only counts at speed.
 */
fun going(profile: Profile, fix: Fix, route: Double?, old: Double?): Double {
    val course = fix.bearing?.takeIf { (fix.speed ?: 0.0) >= trusted(profile) }
    return when {
        course != null -> if (route != null && abs(turned(course, route)) <= SAME_WAY) route else course
        route != null && (old == null || abs(turned(old, route)) <= OTHER_WAY) -> route
        else -> old ?: route ?: 0.0
    }
}

/** A course derived from the way holds this long while the receiver repeats itself. */
private const val COURSE_MS = 3_000L

/**
 * Some receivers measure no course. Then the way since [before] tells it, once it is long enough; until then the last
 * one still holds. A fix without any would make the core forget that one is leaving the route.
 */
fun withCourse(fix: Fix, before: Fix?): Fix {
    if (fix.bearing != null || before == null || (fix.speed ?: 0.0) < 1.0) return fix
    val age = fix.elapsedMs - before.elapsedMs
    return when {
        age > 5_000 -> fix
        meters(before.at, fix.at) >= maxOf(5.0, fix.acc / 2) -> fix.copy(bearing = heading(before.at, fix.at))
        age <= COURSE_MS -> fix.copy(bearing = before.bearing)
        else -> fix
    }
}

/** Whether the next course is to be told from [fix] on rather than from [before]. */
fun startsCourse(fix: Fix, before: Fix?) = before == null || meters(before.at, fix.at) >= maxOf(5.0, fix.acc / 2) || fix.elapsedMs - before.elapsedMs > 5_000

/** Faster than this nobody walks: then the course says where one goes, whatever way the phone is held. */
private const val WALKS = 2.0

/**
 * Which way the marker points without a route: the compass while standing and walking, the course at speed.
 * In a car ([inCar]) the compass only tells how the phone lies there.
 */
fun facing(course: Double?, speed: Double?, compass: Double?, inCar: Boolean): Double? = when {
    course != null && (speed ?: 0.0) >= WALKS -> course
    !inCar && compass != null -> compass
    else -> course?.takeIf { (speed ?: 0.0) >= if (inCar) trusted(Profile.CAR) else trusted(Profile.FOOT) }
}

/**
 * Compass direction from a rotation matrix (3×3, device to east/north/up). [turn] is the display rotation in quarter turns.
 * The upper edge of the screen counts while the phone lies flat, its back while it is held upright, and in between their sum.
 * Null when it points straight up or down.
 */
fun azimuth(r: FloatArray, turn: Int): Double? {
    val (x, y) = when (turn) { 1 -> 1f to 0f; 2 -> 0f to -1f; 3 -> -1f to 0f; else -> 0f to 1f }
    val east = r[0] * x + r[1] * y - r[2]
    val north = r[3] * x + r[4] * y - r[5]
    if (hypot(east, north) < 0.2) return null
    return (Math.toDegrees(kotlin.math.atan2(east.toDouble(), north.toDouble())) + 360) % 360
}

/** The line of a route with its running metres, computed once. */
class Track(val line: List<LatLon>) {
    private val at = running(line)
    val length = at.lastOrNull() ?: 0.0
    fun point(m: Double): LatLon = if (line.size < 2) line.first() else pointAt(line, at, m.coerceIn(0.0, length))
    /** Over a few metres, so that a bend turns the marker instead of tipping it over. */
    fun bearing(m: Double): Double {
        val a = (m - 3).coerceIn(0.0, (length - 8).coerceAtLeast(0.0))
        return heading(point(a), point(a + 11))
    }
}

/** What is known after a fix. With [track] the position is [m] metres along it, else [at]. [t] is when it was measured. */
data class Aim(val at: LatLon, val heading: Double?, val speed: Double, val t: Long, val track: Track? = null, val m: Double = 0.0)

data class Pose(val at: LatLon, val heading: Double?)

/** Nobody knows what happens later than this after a fix, in milliseconds. */
private const val AHEAD_MS = 1_800L
/** How fast an error melts away. */
private const val SETTLE_MS = 350.0
/** Along the route slower: having guessed too far, the marker is to slow down there, not to stop. */
private const val SETTLE_ALONG_MS = 900.0
private const val TURN_MS = 220.0
/** Farther off than this the marker jumps: gliding there would show a way nobody went. */
private const val JUMP_M = 80.0
private const val DEG = 111_195.0

/**
 * The marker between two fixes. It goes on with the last speed, along the route where there is one, and takes a new fix
 * by letting the difference melt instead of jumping. All times are milliseconds of one steady clock.
 */
class Glide {
    private var aim: Aim? = null
    private var since = 0L
    /** Difference between what is shown and what is true at [since]: metres along the track, or east and north. */
    private var alongM = 0.0
    private var east = 0.0
    private var north = 0.0
    private var shown: Pose? = null
    private var shownM = 0.0
    private var last = 0L

    private fun ahead(a: Aim, now: Long) = if (a.speed < 0.5) 0.0 else a.speed * (now - a.t).coerceIn(0, AHEAD_MS) / 1000.0

    private fun truth(a: Aim, now: Long): LatLon {
        val d = ahead(a, now)
        if (a.track != null) return a.track.point(a.m + d)
        val h = Math.toRadians(a.heading ?: return a.at)
        return listOf(a.at[0] + d * cos(h) / DEG, a.at[1] + d * sin(h) / (DEG * cos(Math.toRadians(a.at[0]))))
    }

    fun aim(next: Aim, now: Long) {
        val before = pose(now)
        val same = aim?.track != null && aim?.track === next.track
        val beforeM = shownM
        aim = next
        since = now
        alongM = 0.0
        east = 0.0
        north = 0.0
        val at = truth(next, now)
        if (before == null || meters(before.at, at) > maxOf(JUMP_M, next.speed * 3)) { shown = null; return }
        if (same) alongM = beforeM - (next.m + ahead(next, now))
        else {
            north = (before.at[0] - at[0]) * DEG
            east = (before.at[1] - at[1]) * DEG * cos(Math.toRadians(at[0]))
        }
    }

    /** Null before the first [aim]. */
    fun pose(now: Long): Pose? {
        val a = aim ?: return null
        val old = shown
        val rest = exp(-(now - since).coerceAtLeast(0) / SETTLE_MS)
        val at: LatLon
        var want = a.heading
        if (a.track != null) {
            var m = a.m + ahead(a, now) + alongM * exp(-(now - since).coerceAtLeast(0) / SETTLE_ALONG_MS)
            // Braking must not send the marker backwards; a real step back is larger.
            if (old != null && alongM in 0.0..25.0 && last >= since) m = maxOf(m, shownM.coerceAtMost(a.track.length))
            shownM = m.coerceIn(0.0, a.track.length)
            val p = a.track.point(shownM)
            at = shift(p, rest)
            want = a.track.bearing(shownM)
        } else at = shift(truth(a, now), rest)
        val dt = (now - last).coerceIn(0, 1_000)
        val h = when {
            want == null -> old?.heading
            old?.heading == null -> want
            else -> (old.heading + turned(old.heading, want) * (1 - exp(-dt / TURN_MS)) + 360) % 360
        }
        last = now
        return Pose(at, h).also { shown = it }
    }

    private fun shift(p: LatLon, rest: Double): LatLon =
        if (north == 0.0 && east == 0.0) p else listOf(p[0] + north * rest / DEG, p[1] + east * rest / (DEG * cos(Math.toRadians(p[0]))))

    /** Nothing moves any more until the next [aim]: no need to draw. */
    fun still(now: Long): Boolean {
        val a = aim ?: return true
        val want = if (a.track != null) a.track.bearing(shownM) else a.heading
        val h = shown?.heading
        return now - since > 3 * SETTLE_ALONG_MS && (a.speed < 0.5 || now - a.t > AHEAD_MS) && (want == null || h != null && abs(turned(h, want)) < 0.5)
    }

    fun clear() { aim = null; shown = null }
}

/** Where the marker is to go during guidance; [track] belongs to the route in [s]. */
fun aimOf(s: GuideState, track: Track): Aim? {
    val v = s.view ?: return null
    val speed = (if (s.coasting) v.state.speed else s.fix?.speed) ?: 0.0
    // Against the route the line would pull the marker the wrong way.
    if (!s.apart && abs(turned(s.heading, v.bearing)) <= SAME_WAY) return Aim(v.at, s.heading, speed, s.seenAt, track, track.length - v.leftM)
    return Aim(s.place, s.heading, speed, s.seenAt)
}

/** What the camera shows at one moment. [zoom] null: leave it, it is the driver's. */
data class Look(val zoom: Double?, val tilt: Double, val bearing: Double)

/** Eases from one [Shot] to the next, frame by frame. */
class Lens {
    private var now: Look? = null
    private var last = 0L

    /** [heading] is the marker's; [steady] keeps to the shot's own, which ignores small turns (on foot). */
    fun next(shot: Shot, heading: Double?, headingUp: Boolean, steady: Boolean, t: Long): Look {
        val want = if (!headingUp) 0.0 else if (steady || heading == null) shot.bearing else heading
        val old = now
        val dt = (t - last).coerceIn(0, 1_000)
        last = t
        val k = 1 - exp(-dt / 450.0)
        return (
            if (old == null) Look(shot.zoom, shot.tilt, want)
            else Look(
                shot.zoom.takeIf { shot.zooms }?.let { z -> (old.zoom ?: z).let { it + (z - it) * k } },
                old.tilt + (shot.tilt - old.tilt) * k, (old.bearing + turned(old.bearing, want) * (1 - exp(-dt / 300.0)) + 360) % 360,
            )
        ).also { now = it }
    }

    /** Start again from what is asked next. */
    fun reset() { now = null }
}
