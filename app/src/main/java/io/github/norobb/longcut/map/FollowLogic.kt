package io.github.norobb.longcut.map

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2

/**
 * `slow` and `fast` are the zoom levels when standing and at `top` m/s. `near` is the shortest distance
 * from which the camera looks at a turn; `turn` the change of direction below which the map does not rotate.
 */
enum class Travel(val slow: Double, val fast: Double, val top: Double, val tilt: Double, val near: Double, val turn: Double) {
    FOOT(17.4, 17.4, 2.0, 30.0, 25.0, 15.0),
    WHEELS(17.4, 16.4, 8.0, 45.0, 45.0, 7.0),
    CAR(17.0, 15.0, 30.0, 55.0, 90.0, 4.0),
}

/** `zooms` false: leave the zoom as it is, it is the driver's. */
data class Shot(val zoom: Double, val tilt: Double, val bearing: Double, val overview: Boolean, val zooms: Boolean = true)

/** This many seconds before the turn the camera switches to the top-down view. */
private const val LEAD_S = 9.0
private const val STANDING = 0.7
/** Metres per dp at zoom 0 at the equator, MapLibre with 512 tiles. */
private const val METERS_PER_DP = 78_271.5

/** Camera while following. Keeps speed, view and state so that GPS noise makes nothing jitter. */
class FollowLogic {
    private var speed = 0.0
    private var last: Shot? = null
    private var step = -1
    /** Distance at which the top-down view began; 0 = normal driving. */
    private var since = 0.0

    /**
     * `turnM` is the way to the turn `step`, null without one that needs looking at.
     * `aheadDp` is the free height above the own position.
     */
    fun next(
        travel: Travel, rawSpeed: Double?, heading: Double, turnM: Double?, step: Int, aheadDp: Double, lat: Double,
        tilted: Boolean = true, headingUp: Boolean = true, autoZoom: Boolean = true,
    ): Shot {
        // Looking at a turn from above is a zoom of its own.
        @Suppress("NAME_SHADOWING") val turnM = turnM.takeIf { autoZoom }
        speed += ((rawSpeed ?: 0.0) - speed) * if (last == null) 1.0 else 0.3
        val window = maxOf(speed * LEAD_S, travel.near)
        if (step != this.step || turnM == null) since = 0.0
        this.step = step
        // Once on top, it stays there: braking shrinks the window, and at the edge the distance jumps.
        if (turnM != null) since = if (since > 0) since.takeIf { turnM <= it * 1.5 } ?: 0.0 else turnM.coerceAtLeast(travel.near).takeIf { turnM <= window } ?: 0.0
        val top = since > 0

        val normal = travel.slow + (travel.fast - travel.slow) * (speed / travel.top).coerceIn(0.0, 1.0)
        var zoom = normal
        if (top && aheadDp > 0) {
            val meters = turnM!!.coerceAtLeast(travel.near) * 1.25
            zoom = log2(METERS_PER_DP * cos(Math.toRadians(lat)) * aheadDp / meters).coerceIn(normal - 1, 18.0)
        }
        val old = last
        if (old != null && old.overview == top) {
            // On the way to the turn only move closer, otherwise the picture pumps.
            if (top) zoom = maxOf(zoom, old.zoom)
            if (abs(zoom - old.zoom) < 0.2) zoom = old.zoom
        }
        val turned = old == null || (speed >= STANDING && abs((heading - old.bearing + 540) % 360 - 180) >= travel.turn)
        val bearing = if (!headingUp) 0.0 else if (turned) heading else old!!.bearing
        return Shot(zoom, if (top || !tilted) 0.0 else travel.tilt, bearing, top, autoZoom || old == null).also { last = it }
    }
}
