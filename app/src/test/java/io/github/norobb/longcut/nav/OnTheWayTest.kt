package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Speed
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.live.LiveKind
import io.github.norobb.longcut.map.TrafficKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnTheWayTest {
    /** 11 km north in steps of about 1.1 km. */
    private val line = (0..10).map { listOf(53.5 + it * 0.01, 10.0) }
    private fun place(id: String, lat: Double, lon: Double = 10.0) = Place(id, id, "fuel", at = listOf(lat, lon))

    @Test fun boxesCoverTheRestOfTheRoute() {
        val boxes = boxesAhead(line, 3_000.0, 500.0)
        assertTrue(boxes.size in 2..4)
        assertTrue(boxes.first()[0] < 53.527 && boxes.first()[0] > 53.51)
        for (p in line.drop(3)) assertTrue("$p", boxes.any { p[0] in it[0]..it[2] && p[1] in it[1]..it[3] })
        assertTrue(boxes.none { it[2] < 53.52 })
        // The far end of a very long way is left out.
        assertTrue(boxesAhead(line, 0.0, 500.0, aheadM = 3_000.0).maxOf { it[2] } < 53.56)
    }

    @Test fun onlyPlacesAheadAndNearInPassingOrder() {
        val found = stops(listOf(place("late", 53.58), place("behind", 53.505), place("soon", 53.54, 10.003), place("far", 53.55, 10.05), place("late", 53.58)), line, 2_000.0, 700.0)
        assertEquals(listOf("soon", "late"), found.map { it.place.id })
        assertEquals(200.0, found[0].offM, 20.0)
        assertEquals(4_448.0, found[0].m, 20.0)
    }

    @Test fun aStopIsVisitedWhereTheRoutePassesIt() {
        val a = listOf(53.53, 10.0)
        val b = listOf(53.57, 10.0)
        val new = listOf(53.55, 10.001)
        assertEquals(listOf(a, new, b), withStop(line, listOf(a, b), new, 0.0))
        assertEquals(listOf(a, b), withStop(line, listOf(a, b), a, 0.0))
        // Ten are the most the core takes.
        val many = (0..9).map { listOf(53.51 + it * 0.001, 10.0) }
        assertEquals(many.take(9) + listOf(b), withStop(line, many, b, 0.0))
    }

    @Test fun whoAsksAgainKeepsWhatWasAskedFor() {
        val s = driving(emptyList(), 50.0).session.copy(state = NavState(m = 3_000.0))
        val behind = listOf(53.505, 10.0)
        val ahead = listOf(53.57, 10.0)
        val both = Change().stop(s, ahead).way(Kind.SCENIC).stop(s, behind)
        assertEquals(Kind.SCENIC, both.kind)
        assertEquals(listOf(behind, ahead), both.via)
    }

    private fun event(id: String, kind: LiveKind, lat: Double, delay: Int? = null, closed: Boolean = false) = LiveEvent(id, kind, listOf(listOf(lat, 10.0)), delayS = delay, closed = closed, source = "t")

    @Test fun troublesAreSortedByDistance() {
        val list = troubles(listOf(event("b", LiveKind.Works, 53.58), event("a", LiveKind.Accident, 53.54), event("gone", LiveKind.Jam, 53.501)), line, 1_000.0)
        assertEquals(listOf("a", "b"), list.map { it.first.id })
        assertEquals(3_448.0, list[0].second, 20.0)
    }

    @Test fun accidentsWeighInTheRouteButNeverInWhatIsClaimed() {
        val crash = event("x", LiveKind.Accident, 53.54)
        assertTrue(liveFor(listOf(crash)).single().delayS > 0)
        assertTrue(liveFor(listOf(event("h", LiveKind.Hazard, 53.54))).isEmpty())
        val here = ahead(listOf(crash), line, 0.0)
        assertEquals(0, here.delayS)
        assertEquals(setOf("x"), here.accidentIds)
        assertTrue(worthAsking(here, 0, emptySet(), 600.0))
        assertFalse(worthAsking(here, 0, setOf("x"), 600.0))
        // Three minutes longer around an accident is offered, without one it is not.
        assertEquals(-180, gain(here, 600.0, Ahead(), 780.0))
        assertNull(gain(Ahead(), 600.0, Ahead(), 780.0))
        assertNull(gain(here, 600.0, Ahead(), 900.0))
        // The other way leads past the same accident.
        assertNull(gain(here, 600.0, here, 780.0))
        assertEquals(TrafficKind.ACCIDENT, crash.mark)
        assertEquals(TrafficKind.CLOSED, event("c", LiveKind.Accident, 53.5, closed = true).mark)
    }

    @Test fun aRefusedOfferComesBackOnlyForMore() {
        assertTrue(mayOffer(130, null))
        assertFalse(mayOffer(200, 130))
        assertTrue(mayOffer(260, 130))
        assertTrue(worthLooking(Ahead(120)))
        assertFalse(worthLooking(Ahead(119)))
    }

    private fun driving(speeds: List<Speed>, kmh: Double, profile: Profile = Profile.CAR, offM: Double = 0.0): GuideState {
        val route = Route(Kind.DIRECT, 600.0, 11_000.0, 0.0, 0.0, 50.0, line, emptyList(), steps = listOf(Step(0, 0.0, Turn.DEPART, speeds = speeds)))
        return GuideState(
            Session(route, profile, null, null, 1), fix = Fix(line[0], 5.0, 1, kmh / 3.6, 0.0),
            view = NavView(line[0], 0.0, offM = offM, step = 0, stepDistM = 100.0, leftM = 10_000.0, leftS = 500.0, state = NavState(m = 1_000.0)),
        )
    }

    @Test fun onlySignpostedLimitsAreShown() {
        assertEquals(LimitSign(50, false), limitSign(driving(listOf(Speed(0.0, 50)), 50.0)))
        assertEquals(LimitSign(50, true), limitSign(driving(listOf(Speed(0.0, 50)), 55.0)))
        assertEquals(LimitSign(255, false), limitSign(driving(listOf(Speed(0.0, 255)), 180.0)))
        assertNull(limitSign(driving(listOf(Speed(0.0, 50, assumed = true)), 55.0)))
        assertNull(limitSign(driving(listOf(Speed(0.0, 0)), 55.0)))
        assertNull(limitSign(driving(listOf(Speed(2_000.0, 50)), 55.0)))
        assertNull(limitSign(driving(listOf(Speed(0.0, 50)), 55.0, Profile.BIKE)))
        // Beside the route its limits say nothing about this road.
        assertNull(limitSign(driving(listOf(Speed(0.0, 50)), 55.0, offM = 60.0)))
    }

    @Test fun turnsPopUpOnlyWhereNothingElseShowsThem() {
        assertTrue(popsUp(newTurn = true, connected = true, inCar = false))
        assertFalse(popsUp(newTurn = true, connected = true, inCar = true))
        assertFalse(popsUp(newTurn = false, connected = true, inCar = false))
        assertFalse(popsUp(newTurn = true, connected = false, inCar = false))
    }
}
