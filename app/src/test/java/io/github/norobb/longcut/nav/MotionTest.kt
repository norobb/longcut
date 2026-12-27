package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.map.Shot
import io.github.norobb.longcut.map.meters
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    private val lat = 53.5
    private fun p(eastM: Double, northM: Double) = listOf(lat + northM / 111_195, 10 + eastM / (111_195 * Math.cos(Math.toRadians(lat))))
    private fun fix(speed: Double?, course: Double?, at: List<Double> = p(0.0, 0.0), acc: Double = 5.0) = Fix(at, acc, 0, speed, course)
    /** 500 m north, then east. */
    private val track = Track(listOf(p(0.0, 0.0), p(0.0, 500.0), p(500.0, 500.0)))

    @Test fun crawlingCarKeepsItsDirection() {
        // In a queue the measured course points anywhere: the reason the car's arrow was wrong.
        assertEquals(90.0, going(Profile.CAR, fix(1.0, 250.0), 90.0, 88.0), 0.0)
        assertEquals(40.0, going(Profile.CAR, fix(1.0, 250.0), null, 40.0), 0.0)
        assertEquals(250.0, going(Profile.CAR, fix(10.0, 250.0), 90.0, 88.0), 0.0)
        // Close to the route's own direction that one is steadier.
        assertEquals(90.0, going(Profile.CAR, fix(10.0, 70.0), 90.0, 88.0), 0.0)
        assertEquals(70.0, going(Profile.CAR, fix(10.0, 70.0), null, 88.0), 0.0)
        // Having come to a stop against the route, one still faces that way.
        assertEquals(270.0, going(Profile.CAR, fix(0.0, null), 90.0, 270.0), 0.0)
        assertEquals(90.0, going(Profile.CAR, fix(0.0, null), 90.0, null), 0.0)
    }

    @Test fun aMissingCourseComesFromTheWay() {
        val a = fix(10.0, null, p(0.0, 0.0))
        val b = fix(10.0, null, p(10.0, 0.0))
        assertEquals(90.0, withCourse(b, a).bearing!!, 0.5)
        assertEquals(45.0, withCourse(b.copy(bearing = 45.0), a).bearing!!, 0.0)
        assertNull(withCourse(b, null).bearing)
        assertNull(withCourse(b.copy(speed = 0.0), a).bearing)
        assertNull(withCourse(b.copy(at = p(2.0, 0.0)), a).bearing)
        // The same place twice: the course just found still holds, but not for long.
        val first = withCourse(b.copy(elapsedMs = 1_000), a)
        assertTrue(startsCourse(first, a))
        val again = first.copy(bearing = null, elapsedMs = 2_000)
        assertFalse(startsCourse(again, first))
        assertEquals(90.0, withCourse(again, first).bearing!!, 0.5)
        assertNull(withCourse(again.copy(elapsedMs = 5_000), first).bearing)
        assertNull(withCourse(b.copy(elapsedMs = 9_000), a).bearing)
    }

    @Test fun compassCountsOnFootAndNeverInTheCar() {
        assertEquals(120.0, facing(null, 0.0, 120.0, inCar = false)!!, 0.0)
        assertEquals(120.0, facing(300.0, 1.3, 120.0, inCar = false)!!, 0.0)
        assertEquals(300.0, facing(300.0, 5.0, 120.0, inCar = false)!!, 0.0)
        assertNull(facing(null, 0.0, 120.0, inCar = true))
        assertNull(facing(300.0, 1.0, 120.0, inCar = true))
        assertEquals(300.0, facing(300.0, 1.0, null, inCar = false)!!, 0.0)
        assertNull(facing(300.0, 0.2, null, inCar = false))
    }

    @Test fun azimuthFlatUprightAndTurned() {
        val flatNorth = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        assertEquals(0.0, azimuth(flatNorth, 0)!!, 0.01)
        // Lying the same, screen in landscape: up on the screen is the phone's right edge, which lies east.
        assertEquals(90.0, azimuth(flatNorth, 1)!!, 0.01)
        assertEquals(270.0, azimuth(flatNorth, 3)!!, 0.01)
        // Upright, screen towards the south: x east, y up, z south.
        assertEquals(0.0, azimuth(floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f), 0)!!, 0.01)
        // Its screen facing down over one's head it points nowhere to speak of.
        assertNull(azimuth(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 1f), 0))
    }

    /** One fix a second at 14 m/s: every frame moves on, none jumps, none goes back. */
    @Test fun markerRunsSmoothlyBetweenFixes() {
        val g = Glide()
        val steps = mutableListOf<Double>()
        var last: Double? = null
        for (ms in 0L..8_000L step 33) {
            if (ms / 1000 != (ms - 33) / 1000 || ms == 0L) {
                val s = ms / 1000
                // Real progress scatters by some metres.
                g.aim(Aim(p(0.0, 0.0), 0.0, 14.0, s * 1000, track, 14.0 * s + if (s % 2 == 0L) 3 else -3), ms)
            }
            val at = g.pose(ms)!!.at
            val north = meters(p(0.0, 0.0), at)
            last?.let { steps += north - it }
            last = north
        }
        assertTrue("${steps.min()}", steps.min() >= -1e-6)
        // 0.46 m per frame on average; the old way stood still for a second and then jumped 14 m.
        assertTrue("${steps.max()}", steps.max() < 1.2)
        assertTrue(steps.drop(5).count { it < 0.05 } < 12)
    }

    @Test fun markerTurnsWithTheBend() {
        val g = Glide()
        g.aim(Aim(p(0.0, 0.0), 0.0, 10.0, 0, track, 495.0), 0)
        assertEquals(0.0, abs(turned(0.0, g.pose(0)!!.heading!!)), 25.0)
        var h = 0.0
        for (ms in 33L..1_700L step 33) {
            val pose = g.pose(ms)!!
            assertTrue(abs(turned(h, pose.heading!!)) < 25)
            h = pose.heading!!
        }
        assertEquals(90.0, h, 4.0)
        assertEquals(12.0, meters(p(0.0, 500.0), g.pose(1_700)!!.at), 1.5)
    }

    @Test fun leavingTheRouteTakesTheMarkerAlongAndFarJumpsAreNotDrawn() {
        val g = Glide()
        g.aim(Aim(p(0.0, 0.0), 0.0, 10.0, 0, track, 100.0), 0)
        g.pose(0)
        g.aim(Aim(p(30.0, 110.0), 90.0, 10.0, 1_000), 1_000)
        assertTrue(meters(p(30.0, 110.0), g.pose(1_000)!!.at) > 20)
        assertTrue(meters(p(45.0, 110.0), g.pose(2_500)!!.at) < 2)
        g.aim(Aim(p(3_000.0, 0.0), 90.0, 0.0, 3_000), 3_000)
        assertTrue(meters(p(3_000.0, 0.0), g.pose(3_000)!!.at) < 0.1)
    }

    @Test fun nothingIsPredictedForLongAndStandingEndsTheDrawing() {
        val g = Glide()
        assertNull(g.pose(0))
        assertTrue(g.still(0))
        g.aim(Aim(p(0.0, 0.0), 0.0, 20.0, 0), 0)
        assertFalse(g.still(500))
        val far = g.pose(60_000)!!.at
        assertEquals(36.0, meters(p(0.0, 0.0), far), 0.5)
        assertTrue(g.still(60_000))
    }

    private val session = Session(Route(Kind.DIRECT, 60.0, 1000.0, 0.0, 0.0, 50.0, track.line, emptyList()), Profile.CAR, null, NavState(), 1)
    private fun state(offM: Double, off: Boolean = false, heading: Double = 0.0) = GuideState(
        session, view = NavView(p(0.0, 100.0), 0.0, off, offM, 0, 400.0, 900.0, 60.0), fix = fix(10.0, 90.0, p(offM, 130.0)), heading = heading, seenAt = 5,
    )

    /** The map used to stand on the route until leaving it was certain; it must go along from the first metres. */
    @Test fun besideTheRouteTheMeasuredPlaceCountsBeforeItIsConfirmed() {
        assertFalse(state(5.0).apart)
        assertEquals(p(0.0, 100.0), state(5.0).place)
        val gone = state(40.0)
        assertTrue(gone.apart && !gone.aside)
        assertEquals(p(40.0, 130.0), gone.place)
        // Poor GPS alone is no leaving.
        assertFalse(state(40.0).copy(fix = fix(10.0, 90.0, acc = 40.0)).apart)
        assertNull(aimOf(gone, track)!!.track)
        assertEquals(100.0, aimOf(state(5.0), track)!!.m, 0.1)
        // Against the route the line must not pull.
        assertNull(aimOf(state(5.0, heading = 180.0), track)!!.track)
        assertNull(aimOf(GuideState(session), track))
    }

    @Test fun cameraEasesAndLeavesAnOwnZoomAlone() {
        val l = Lens()
        assertEquals(17.0, l.next(Shot(17.0, 55.0, 350.0, false), 350.0, true, false, 0).zoom!!, 0.0)
        val next = l.next(Shot(15.0, 0.0, 10.0, true), 10.0, true, false, 100)
        assertTrue(next.zoom!! in 16.0..16.99)
        assertTrue(next.tilt in 30.0..54.0)
        // The short way round: past north, not all the way back.
        assertTrue(next.bearing > 350 || next.bearing < 10)
        assertNull(l.next(Shot(15.0, 0.0, 10.0, true, zooms = false), 10.0, true, false, 200).zoom)
        assertNotNull(l)
        assertEquals(0.0, Lens().next(Shot(15.0, 0.0, 77.0, false), 77.0, headingUp = false, steady = false, t = 0).bearing, 0.0)
        assertEquals(77.0, Lens().next(Shot(15.0, 0.0, 77.0, false), 99.0, headingUp = true, steady = true, t = 0).bearing, 0.0)
    }
}
