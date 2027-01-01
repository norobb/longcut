package io.github.norobb.longcut

import io.github.norobb.longcut.map.FollowLogic
import io.github.norobb.longcut.map.Travel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowLogicTest {
    private fun FollowLogic.car(turnM: Double?, speed: Double = 15.0, heading: Double = 0.0, step: Int = 1) =
        next(Travel.CAR, speed, heading, turnM, step, aheadDp = 300.0, lat = 53.55)

    @Test fun flatNorthUpAndOwnZoom() {
        val l = FollowLogic()
        fun next(turnM: Double?) = l.next(Travel.CAR, 15.0, 90.0, turnM, 1, 300.0, 53.55, tilted = false, headingUp = false, autoZoom = false)
        val first = next(null)
        assertTrue(first.zooms)
        assertEquals(0.0, first.tilt, 0.0)
        assertEquals(0.0, first.bearing, 0.0)
        // Near a turn the camera neither looks from above nor moves the zoom.
        val near = next(50.0)
        assertFalse(near.overview)
        assertFalse(near.zooms)
    }

    @Test fun overviewStartsNineSecondsAheadAndCloses() {
        val l = FollowLogic()
        val far = l.car(200.0)
        assertFalse(far.overview)
        assertEquals(Travel.CAR.tilt, far.tilt, 0.0)
        val near = l.car(130.0)
        assertTrue(near.overview)
        assertEquals(0.0, near.tilt, 0.0)
        assertTrue(near.zoom > far.zoom)
        assertTrue(l.car(40.0).zoom > near.zoom)
        // Turn passed: back.
        assertFalse(l.car(600.0, step = 2).overview)
    }

    @Test fun brakingAndJitterKeepTheOverview() {
        val l = FollowLogic()
        l.car(130.0)
        // The window shrinks to 90 m, the distance is noisy.
        var zoom = 0.0
        for (d in listOf(125.0, 132.0, 110.0, 118.0, 100.0)) {
            val s = l.car(d, speed = 3.0)
            assertTrue(s.overview)
            assertTrue(s.zoom >= zoom)
            zoom = s.zoom
        }
        assertFalse(l.car(400.0).overview)
    }

    @Test fun noiseDoesNotTurnOrZoomTheMap() {
        val l = FollowLogic()
        val first = l.car(null, heading = 90.0)
        val next = l.car(null, speed = 15.5, heading = 92.0)
        assertEquals(first.bearing, next.bearing, 0.0)
        assertEquals(first.zoom, next.zoom, 0.0)
        assertEquals(120.0, l.car(null, heading = 120.0).bearing, 0.0)
        // Across north it is 2°, not 358°.
        val north = FollowLogic()
        north.car(null, heading = 359.0)
        assertEquals(359.0, north.car(null, heading = 1.0).bearing, 0.0)
        // Nothing turns while standing still.
        val stand = FollowLogic()
        stand.car(null, speed = 0.0, heading = 10.0)
        assertEquals(10.0, stand.car(null, speed = 0.0, heading = 200.0).bearing, 0.0)
    }

    @Test fun speedAndTravelShapeTheCamera() {
        fun shot(t: Travel, v: Double) = FollowLogic().next(t, v, 0.0, null, 0, 300.0, 53.55)
        assertTrue(shot(Travel.CAR, 30.0).zoom < shot(Travel.CAR, 5.0).zoom)
        assertTrue(shot(Travel.FOOT, 1.4).tilt < shot(Travel.CAR, 1.4).tilt)
        assertTrue(shot(Travel.FOOT, 1.4).zoom > shot(Travel.CAR, 20.0).zoom)
    }
}
