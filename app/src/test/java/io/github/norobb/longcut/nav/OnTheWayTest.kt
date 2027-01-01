package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Routes
import io.github.norobb.longcut.core.Speed
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.live.LiveKind
import io.github.norobb.longcut.map.TrafficKind
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.ui.StopSearch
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

    @Test fun theSmallestDetoursInPassingOrder() {
        fun stop(id: String, m: Double, off: Double, extra: Double?) = Stop(place(id, 53.5), m, off, extra)
        val all = listOf(stop("dear", 100.0, 5.0, 460.0), stop("free", 9_000.0, 400.0, 0.0), stop("unknown", 200.0, 1.0, null), stop("near", 3_000.0, 90.0, 120.0), stop("farther", 50.0, 2.0, null))
        assertEquals(listOf("near", "free"), best(all, 2).map { it.place.id })
        // Without a figure a place comes after all that have one, the one nearest to the route first.
        assertEquals(listOf("dear", "unknown", "near", "free"), best(all, 4).map { it.place.id })
    }

    @Test fun theRouteIsCutWhereStopsLieAhead() {
        val hits = stops(listOf(place("a", 53.53), place("b", 53.545), place("c", 53.558)), line, 1_000.0, 700.0)
        val cuts = pieces(line, listOf(listOf(53.55, 10.0)), hits, 1_000.0)
        assertEquals(listOf(listOf("a", "b"), listOf("c")), cuts.map { p -> p.second.map { it.place.id } })
        // From where one is, over the untouched points, to the stop; then on until behind the last hit.
        assertEquals(1_000.0, meters(line[0], cuts[0].first.first()), 1.0)
        assertEquals(line.subList(1, 5), cuts[0].first.drop(1).dropLast(1))
        assertEquals(cuts[0].first.last(), cuts[1].first.first())
        assertEquals(line.last(), cuts[1].first.last())
        assertTrue(pieces(line, emptyList(), emptyList(), 0.0).isEmpty())
        // A place right at the destination belongs to the last piece.
        assertEquals(1, pieces(line, emptyList(), stops(listOf(place("end", 53.6)), line, 0.0, 700.0), 0.0).single().second.size)
    }

    @Test fun whatWasFoundByWordsIsAPlaceToo() {
        val at = listOf(53.54, 10.001)
        val hits = listOf(Hit("Lidl", "Town", "supermarket", at), Hit("Lidl", "Town", "supermarket", listOf(53.56, 10.0)))
        assertEquals(2, stops(hits.map { it.place() }, line, 0.0, 700.0).size)
        assertEquals("fuel", hits[0].place("fuel").kind)
    }

    @Test fun aNameFindsNoSoundalikesAndAKindFindsAll() {
        fun hit(name: String, kind: String) = Hit(name, "Town", kind, listOf(53.54, 10.0))
        val shell = hit("Shell", "fuel")
        assertEquals(listOf(shell), meant("Shell", listOf(shell, hit("La Sella Tennis", "sports"), hit("Sheyla", "shop"))))
        val stations = listOf(hit("Gasolinera Lowcost", "fuel"), hit("Repsol", "fuel"), hit("Q8", "fuel"))
        assertEquals(stations, meant("gasolinera", stations))
        assertEquals(stations, meant("Tankstelle", stations))
    }

    @Test fun aCutOffAnswerIsNotAllThereIs() {
        val asked = listOf(53.6, 10.0)
        fun hits(n: Int, lat: Double) = List(n) { Hit("Café $it", "Town", "cafe", listOf(lat, 10.0)) }
        // Fifty in the next streets: the route a few kilometres on may have its own.
        assertFalse(complete(hits(50, 53.61), asked, 50))
        assertTrue(complete(hits(49, 53.61), asked, 50))
        // By words there is no radius: a chain found in another country has no branch here.
        assertTrue(complete(hits(20, 53.61) + hits(10, 48.1), asked, 30))
    }

    @Test fun whatOnePassedIsNoLongerOffered() {
        val search = StopSearch(q = "x", done = true, found = listOf(Stop(place("a", 53.51), 1_100.0, 5.0), Stop(place("b", 53.55), 5_500.0, 5.0)))
        assertEquals(listOf("b"), search.ahead(1_100.0)!!.map { it.place.id })
        assertNull(StopSearch(q = "x", done = true).ahead(0.0))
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

    @Test fun aLeftOutStopIsNoAnswerToAskingForIt() {
        val way = driving(emptyList(), 50.0).session.route
        val answer = Routes(listOf(way), skippedVia = listOf(0))
        assertTrue(answer.ways(asked = true).isEmpty())
        // A wrong turn still gets its new way.
        assertEquals(listOf(way), answer.ways(asked = false))
        assertEquals(listOf(way), Routes(listOf(way)).ways(asked = true))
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
        assertTrue(liveFor(listOf(crash)).single().run { weightS > 0 && delayS == 0.0 })
        // A jam without a figure is steered around as well; one with a figure costs its time.
        assertTrue(liveFor(listOf(event("j", LiveKind.Jam, 53.54))).single().weightS > 0)
        assertEquals(90.0, liveFor(listOf(event("j", LiveKind.Jam, 53.54, delay = 90))).single().delayS, 0.0)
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

    @Test fun theTimeLeftTakesTheTrafficKnownNow() {
        // 100 of the 600 s were traffic when planning; now it is 400 s.
        val view = NavView(listOf(53.5, 10.0), 0.0, step = 0, stepDistM = 0.0, leftM = 5_000.0, leftS = 600.0, jamS = 100.0)
        val now = view.withJam(400)
        assertEquals(900.0, now.leftS, 0.0)
        assertEquals(500.0, now.withJam(0).leftS, 0.0)
        assertEquals(view.leftS, now.withJam(null).leftS, 0.0)
        // Crawling in a jam nobody had planned with: the slow pace and the report are the same delay.
        val crawling = view.copy(slowS = 250.0)
        assertEquals(650.0, crawling.withJam(400, hereS = 300).leftS, 0.0)
        assertEquals(900.0, crawling.withJam(400).leftS, 0.0)
        assertEquals(500.0, crawling.withJam(0, hereS = 300).leftS, 0.0)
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
