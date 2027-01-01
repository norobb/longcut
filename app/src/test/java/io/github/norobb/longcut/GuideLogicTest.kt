package io.github.norobb.longcut

import io.github.norobb.longcut.ui.walk.highlights
import io.github.norobb.longcut.nav.passed
import io.github.norobb.longcut.core.RoutePoi
import io.github.norobb.longcut.data.Walk
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.map.nearest
import io.github.norobb.longcut.core.NavEvent
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Seg
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.core.Warn
import io.github.norobb.longcut.data.Parked
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.nav.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideLogicTest {
    private val seg = Seg(0, 50, 100.0, 70.0, f = emptyList())
    private val route = Route(Kind.SCENIC, 140.0, 200.0, 0.0, 0.0, 0.5, emptyList(), listOf(seg, seg.copy(i = 1, push = true)))

    @Test fun rerouteIsThrottledAndNeverForRoundTrips() {
        assertTrue(tooLong(39 * 60.0, 20 * 60.0))
        assertFalse(tooLong(22 * 60.0, 20 * 60.0))
        assertFalse(tooLong(39 * 60.0, null))
        // The first try never waits; after that a new route gets three seconds, and failures ever more.
        assertTrue(mayReroute(Kind.SCENIC, true, false, 1, 0))
        assertTrue(mayReroute(Kind.SCENIC, true, false, 5_000, 5_000))
        assertFalse(mayReroute(Kind.SCENIC, true, false, 4_999, 5_000))
        assertEquals(listOf(3_000L, 5_000L, 10_000L, 20_000L, 30_000L, 30_000L), (0..5).map(::rerouteWait))
        assertFalse(mayReroute(Kind.SCENIC, true, true, 60_000, 0))
        assertFalse(mayReroute(Kind.SCENIC, false, false, 60_000, 0))
        assertFalse(mayReroute(Kind.ROUND, true, false, 60_000, 0))
    }

    @Test fun announcementsAreOrderedAndArrivalWins() {
        val soon = NavEvent.TurnAhead(1, 1, 100.0)
        val now = NavEvent.TurnAhead(1, 2, 10.0)
        val poi = NavEvent.PoiAhead(0, 50.0)
        assertEquals(listOf(NavEvent.OffRoute, now, soon, poi), ordered(listOf(poi, soon, now, NavEvent.OffRoute)))
        assertEquals(listOf<NavEvent>(NavEvent.Arrived), ordered(listOf(now, NavEvent.Arrived)))
    }

    @Test fun vibrationTellsSidesApart() {
        assertEquals(Buzz.LEFT, buzz(Turn.SHARP_LEFT))
        assertEquals(Buzz.RIGHT, buzz(Turn.SLIGHT_RIGHT))
        assertEquals(Buzz.ALERT, buzz(Turn.STEPS_DOWN))
        assertEquals(Buzz.entries.size, Buzz.entries.map { it.ms.toList() }.toSet().size)
    }

    @Test fun distancesAreRoundedAsSpoken() {
        assertEquals(10, spokenMeters(2.0))
        assertEquals(120, spokenMeters(118.0))
        assertEquals(350, spokenMeters(337.0))
    }

    @Test fun wayBackIsRelativeToHeading() {
        val line = listOf(listOf(0.001, 0.0))
        assertEquals(0.0, wayBack(line, listOf(0.0, 0.0), 0.0), 0.1)
        assertEquals(270.0, wayBack(line, listOf(0.0, 0.0), 90.0), 0.1)
    }

    @Test fun sessionExpiresSixHoursAfterTheLastFix() {
        val h = 3_600_000L
        val s = Session(route, Profile.FOOT, null, NavState(lastT = 10 * h), started = h)
        assertFalse(expired(s, 15 * h))
        assertTrue(expired(s, 17 * h))
        assertTrue(expired(s.copy(state = null), 8 * h))
    }

    @Test fun newRouteKeepsWhatWasWalked() {
        val c = carried(NavState(m = 500.0, markM = 490.0, peakM = 510.0, walkedM = 800.0, saidStep = 4, offSince = 1, started = 7))!!
        assertEquals(NavState(walkedM = 800.0, started = 7), c)
        assertNull(carried(null))
    }

    @Test fun currentSegmentFollowsTheMeters() {
        assertFalse(segAt(route, 50.0)!!.push)
        assertTrue(segAt(route, 150.0)!!.push)
        assertTrue(segAt(route, 999.0)!!.push)
    }

    @Test fun gpsJumpsAreNotWalked() {
        fun state(walked: Double, t: Long) = NavState(walkedM = walked, markT = t)
        // 2 km in one minute without reception is not possible on foot.
        assertEquals(2000.0, jumped(Profile.FOOT, state(500.0, 0), state(2500.0, 60_000), null), 0.0)
        assertEquals(0.0, jumped(Profile.FOOT, state(500.0, 0), state(580.0, 60_000), null), 0.0)
        // By car through a tunnel it is, and on a ferry the GPS itself says how fast it goes.
        assertEquals(0.0, jumped(Profile.CAR, state(500.0, 0), state(2500.0, 60_000), null), 0.0)
        assertEquals(0.0, jumped(Profile.FOOT, state(0.0, 0), state(400.0, 30_000), 12.0), 0.0)
        assertEquals(0.0, jumped(Profile.FOOT, null, state(0.0, 5_000), null), 0.0)
    }

    @Test fun rerouteKeepsTheWayAlreadyWalked() {
        fun line(from: Int, to: Int) = (from..to).map { listOf(38.0 + it * 0.001, 0.0) }
        val step = 111.195
        fun part(from: Int, to: Int) = Route(
            Kind.SCENIC, (to - from) * 80.0, (to - from) * step, 0.0, 0.0, 40.0, line(from, to),
            listOf(Seg(0, 40, (to - from) * step, (to - from) * 80.0, f = emptyList())),
        )
        val walked = head(part(0, 4), 2.5 * step)
        assertEquals(2.5 * step, walked.lenM, 0.5)
        assertEquals(200.0, walked.durS, 0.5)
        assertEquals(38.0025, walked.line.last()[0], 1e-6)
        val all = joined(walked, part(10, 12))
        assertEquals(4.5 * step, all.lenM, 0.5)
        assertEquals(360.0, all.durS, 0.5)
        assertEquals(walked.line.size, all.segs.last().i)
        assertEquals(all.lenM, all.segs.sumOf { it.lenM }, 0.5)
        assertEquals(part(0, 1), joined(null, part(0, 1)))
        // Known to be dark outweighs the estimate, whichever comes first.
        val (dark, guess) = listOf(Warn.DARK, Warn.DARK_ESTIMATED).map { part(0, 1).copy(warn = listOf(it)) }
        assertEquals(listOf(Warn.DARK), joined(dark, guess).warn)
        assertEquals(listOf(Warn.DARK), joined(guess, dark).warn)
        assertEquals(listOf(Warn.DARK_ESTIMATED), joined(guess, guess).warn)
    }

    @Test fun onlyWhatLiesBehindCountsAsPassed() {
        val done = route.copy(lenM = 100.0)
        val s = Session(route, Profile.FOOT, null, NavState(m = 40.0, peakM = 50.0, walkedM = 900.0), 0, done = done)
        // Detours add to what was walked, not to what was passed.
        assertEquals(150.0, passed(s), 0.0)
        assertEquals(0.0, passed(s.copy(state = null, done = null)), 0.0)
        fun poi(m: Double) = RoutePoi(listOf(0.0, 0.0), m, 0.0, "castle", "p$m", 1)
        val walk = Walk(0, 0, Profile.FOOT, "x", route.copy(pois = listOf(poi(120.0), poi(400.0))), 900.0, false, passedM = passed(s))
        assertEquals(listOf("p120.0"), walk.highlights(3).map { it.name })
        assertEquals(2, walk.copy(arrived = true).highlights(3).size)
    }

    /** 2 km east with points only at the ends, as sparse as a shared line can be. */
    private val straight = listOf(listOf(0.0, 0.0), listOf(0.0, 2000 / 111_195.0))
    private fun east(m: Double, north: Double = 0.0) = listOf(north / 111_195, m / 111_195)

    @Test fun aSharedRouteIsOnlyLedBackToAlsoOnARoundTrip() {
        assertTrue(mayReroute(Kind.ROUND, true, false, 60_000, 0, shared = true))
        assertFalse(mayReroute(Kind.ROUND, false, false, 60_000, 0, shared = true))
    }

    @Test fun backToTheStartThenToJustAheadOfTheProgress() {
        // Not reached yet: the start, however close some later part is.
        assertEquals(0.0, rejoin(straight, east(900.0, 100.0), 0.0, 0.0), 0.1)
        // Still on the way there: the start of the shared part.
        assertEquals(300.0, rejoin(straight, east(900.0, 100.0), 120.0, 300.0), 0.1)
        assertEquals(900.0, rejoin(straight, east(900.0, 100.0), 500.0, 0.0), 1.0)
        // Never back over what is done, never more than a kilometre ahead.
        assertEquals(500.0, rejoin(straight, east(100.0, 50.0), 500.0, 0.0), 0.1)
        assertEquals(1200.0, rejoin(straight, east(1900.0, 50.0), 200.0, 0.0), 1.0)
    }

    @Test fun aLongWayIsJoinedAgainFurtherOnAfterAWrongTurn() {
        val long = listOf(east(0.0, 0.0), east(100_000.0, 0.0))
        assertEquals(61_000.0, wayBackOn(long, east(11_000.0, 1000.0), 0.0, emptyList())!!, 100.0)
        // Hardly anything left behind the joining point.
        assertNull(wayBackOn(long, east(45_000.0, 1000.0), 10_000.0, emptyList()))
        // A stop still ahead is not skipped.
        assertEquals(15_000.0, wayBackOn(long, east(11_000.0, 1000.0), 0.0, listOf(east(15_000.0, 0.0)))!!, 100.0)
        // Far off, or little left: plan afresh.
        assertNull(wayBackOn(long, east(11_000.0, 30_000.0), 0.0, emptyList()))
        assertNull(wayBackOn(long, east(70_000.0, 1000.0), 60_000.0, emptyList()))
    }

    @Test fun theNearestPointLiesBetweenThePointsToo() {
        val near = nearest(straight, east(1000.0, 30.0))!!
        assertEquals(1000.0, near.m, 1.0)
        assertEquals(30.0, near.off, 0.5)
        // Looking north, 30 m north of the middle: the line is behind.
        assertEquals(180.0, wayBack(straight, east(1000.0, 30.0), 0.0), 1.0)
    }

    @Test fun theWayThereEndsInATurnInsteadOfAnArrivalAndASecondStart() {
        fun step(i: Int, m: Double, turn: Turn) = Step(i, m, turn)
        // North into the shared route, which then runs east.
        val there = Route(Kind.DIRECT, 80.0, 100.0, 0.0, 0.0, 0.5, listOf(east(0.0, -100.0), east(0.0)), listOf(seg.copy(i = 0, lenM = 100.0)),
            steps = listOf(step(0, 0.0, Turn.DEPART), step(1, 100.0, Turn.ARRIVE)))
        val rest = Route(Kind.ROUND, 1600.0, 2000.0, 0.0, 0.0, 0.5, straight, listOf(seg.copy(i = 0, lenM = 2000.0)),
            steps = listOf(step(0, 0.0, Turn.DEPART), step(1, 2000.0, Turn.ARRIVE)))
        val r = spliced(there, rest)
        assertEquals(listOf(Turn.DEPART to 0, Turn.RIGHT to 2, Turn.ARRIVE to 3), r.steps.map { it.turn to it.i })
        assertEquals(listOf(0.0, 100.0, 2100.0), r.steps.map { it.m })
        assertEquals(listOf(0, 2), r.segs.map { it.i })
        assertEquals(Kind.ROUND, r.kind)
        assertEquals(2100.0, r.lenM, 0.1)
        // A cut through an earlier junction leaves its step at the start: there is still only one turn.
        val cut = rest.copy(steps = listOf(step(0, 0.0, Turn.DEPART), step(0, 0.01, Turn.STRAIGHT).copy(name = "Carrer Major"), step(1, 2000.0, Turn.ARRIVE)))
        assertEquals(listOf(Turn.DEPART to "", Turn.RIGHT to "Carrer Major", Turn.ARRIVE to ""), spliced(there, cut).steps.map { it.turn to it.name })
    }

    @Test fun aSharedRouteIsApproachedUntilTheCoreHasBeenOnIt() {
        val view = NavView(east(0.0), 90.0, step = 0, stepDistM = 0.0, leftM = 2000.0, leftS = 1600.0)
        val session = Session(route.copy(line = straight), Profile.FOOT, null, null, 1, shared = true)
        val s = GuideState(session, view, fix = Fix(east(0.0, 500.0), 5.0, 1))
        assertTrue(s.approaching && s.aside)
        assertEquals(500.0, s.toStart, 1.0)
        assertFalse(GuideState(session.copy(shared = false), view).approaching)
        assertFalse(s.copy(view = view.copy(state = NavState(saidStage = 4))).approaching)
        // On the way there that was computed, it is guided like any route.
        assertFalse(s.copy(session = session.copy(done = route.copy(line = emptyList()))).approaching)
    }

    @Test fun `without GPS the clock goes on from the last fix, the place counts as none`() {
        val f = placeless(Fix(listOf(38.8, 0.1), 5.0, 1_000_000, speed = 20.0, elapsedMs = 50_000), 57_000)
        assertEquals(1_007_000L, f.t)
        assertTrue(f.at[0] > 90)
        assertNull(f.speed)
    }

    @Test fun `letting go of the car near the destination is arriving`() {
        // 2 km east; `m` along the way, `north` beside it.
        fun gone(m: Double, north: Double = 0.0, left: Double = 2000 - m, speed: Double? = 0.0, age: Long = 1_000, walked: Double = 1500.0, profile: Profile = Profile.CAR): Boolean {
            val state = NavState(walkedM = walked)
            val view = NavView(east(m), 90.0, step = 0, stepDistM = 0.0, leftM = left, leftS = 100.0, state = state)
            return parkedAt(GuideState(Session(route.copy(line = straight), profile, null, state, 1), view, sure = Fix(east(m, north), 5.0, 1, speed = speed, elapsedMs = 50_000)), 50_000 + age)
        }
        assertTrue(gone(1800.0))
        assertTrue(gone(1900.0, 200.0))
        assertTrue(gone(1800.0, speed = null))
        assertFalse(gone(1600.0))
        assertFalse(gone(1800.0, 280.0))
        // Driving on: only the connection is gone. In the garage the last position is from the street.
        assertFalse(gone(1800.0, speed = 8.0))
        assertTrue(gone(1800.0, speed = 8.0, age = 11_000))
        // Just set off on a round trip, or passing by the destination of a longer way.
        assertFalse(gone(1990.0, walked = 20.0))
        assertFalse(gone(1900.0, left = 5000.0))
        assertFalse(gone(1800.0, profile = Profile.FOOT))
    }

    @Test fun `only an exact position says where the car stands`() {
        val last = Fix(east(1700.0), 5.0, 1, speed = 8.0, elapsedMs = 50_000)
        // Network and garage: vague, without a speed.
        assertEquals(last, sure(Fix(east(1900.0), 250.0, 2, elapsedMs = 55_000), last))
        assertNull(sure(Fix(east(1900.0), 250.0, 2, elapsedMs = 55_000), null))
        // No speed measured is not standing.
        assertEquals(20.0, sure(Fix(east(1800.0), 20.0, 2, elapsedMs = 55_000), last)!!.speed!!, 0.1)
        assertEquals(0.0, sure(Fix(east(1700.0), 20.0, 2, elapsedMs = 55_000), last)!!.speed!!, 0.1)
        assertEquals(last, sure(last.copy(speed = null), last))
    }

    @Test fun `a stop on the way is not where the car was left`() {
        assertFalse(droveOn(false, connected = true, measured = 14.0, smoothed = 14.0))
        assertTrue(droveOn(false, connected = false, measured = 14.0, smoothed = 14.0))
        // It stays so when one stops, until the car has the phone again.
        assertTrue(droveOn(true, connected = false, measured = 0.0, smoothed = 0.0))
        assertFalse(droveOn(true, connected = true, measured = 0.0, smoothed = 0.0))
        // Walking, one wild value, and the speed from before the garage.
        assertFalse(droveOn(false, connected = false, measured = 1.5, smoothed = 1.4))
        assertFalse(droveOn(false, connected = false, measured = 9.0, smoothed = 1.4))
        assertFalse(droveOn(false, connected = false, measured = null, smoothed = 9.0))
    }

    @Test fun `walking on from the car does not move the car`() {
        val s = Session(route, Profile.CAR, null, null, started = 1_000)
        val car = Parked(east(1500.0), 2_000)
        assertTrue(leftBehind(car, s, east(2000.0), driven = false))
        // Arriving in the car, a spot from an earlier way, driven on since, none at all.
        assertFalse(leftBehind(car, s, east(2000.0), driven = true))
        assertFalse(leftBehind(car.copy(time = 500), s, east(2000.0), driven = false))
        assertFalse(leftBehind(car.copy(at = east(0.0)), s, east(2000.0), driven = false))
        assertFalse(leftBehind(null, s, east(2000.0), driven = false))
    }
}
