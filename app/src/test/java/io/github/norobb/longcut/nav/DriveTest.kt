package io.github.norobb.longcut.nav

import io.github.norobb.longcut.ui.smallImperial
import io.github.norobb.longcut.ui.small
import java.util.Locale
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraType
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Speed
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.live.CameraKind
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.live.LiveKind
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveTest {
    // Northwards, about 2.2 km.
    private val line = listOf(listOf(53.50, 10.0), listOf(53.51, 10.0), listOf(53.52, 10.0))

    private fun event(id: String, vararg at: Pair<Double, Double>, delay: Int? = null, closed: Boolean = false) = LiveEvent(
        id, if (closed) LiveKind.Closure else LiveKind.Jam, at.map { listOf(it.first, it.second) }, delayS = delay, closed = closed, source = "test",
    )

    @Test fun onlyEventsInDrivingDirectionAheadCount() {
        val found = ahead(
            listOf(
                event("here", 53.512 to 10.0001, 53.515 to 10.0001, delay = 400),
                event("oncoming", 53.515 to 9.9998, 53.512 to 9.9998, delay = 900),
                event("crossing", 53.513 to 9.99, 53.513 to 10.01, delay = 900),
                event("behind", 53.501 to 10.0, 53.503 to 10.0, delay = 900),
                event("shut", 53.518 to 10.0, closed = true),
            ),
            line, 900.0,
        )
        assertEquals(400, found.delayS)
        assertEquals(setOf("shut"), found.closedIds)
    }

    // A trip across a continent with all its reports: walking the whole route for each of their points froze the app.
    @Test(timeout = 20_000) fun aVeryLongRouteWithManyReportsStaysQuick() {
        // Eastwards for some 2,000 km, a point every 33 m, then 200 km in one piece like a ferry.
        val road = (0..60_000).map { listOf(48.0, it * 0.00045) } + listOf(listOf(48.0, 30.0))
        fun jam(id: String, lat: Double, from: Double, to: Double) = event(id, lat to from, lat to (from + to) / 2, lat to to, delay = 1)
        val reports = (0 until 5_000).map { jam("$it", 48.0, it * 0.005, it * 0.005 + 0.001) } +
            (0 until 5_000).map { jam("beside $it", 48.001, it * 0.005, it * 0.005 + 0.001) } +
            jam("ferry", 48.0002, 28.0, 29.0) + jam("back", 48.0, 10.001, 10.0) + jam("elsewhere", 41.0, 2.0, 2.001)
        assertEquals(5_001, ahead(reports, road, 0.0).delayS)
        // Behind one: only what is still to come.
        assertEquals(1, ahead(reports, road, road.size * 33.0).delayS)
    }

    @Test fun aJamOneIsInCountsByWhatIsLeftOfIt() {
        // Only two points, and the first one is passed.
        val inside = event("in", 53.502 to 10.0, 53.512 to 10.0, delay = 1_000)
        val far = event("far", 53.517 to 10.0, 53.519 to 10.0, delay = 500)
        val here = ahead(listOf(inside, far), line, 900.0)
        assertEquals(891.0, here.delayS.toDouble(), 5.0)
        // The far one begins too late to be what slows the car now.
        assertEquals(391.0, here.hereS.toDouble(), 5.0)
        assertEquals(500, ahead(listOf(inside, far), line, 1_400.0).delayS)
        // A new route that begins inside the jam: half of it is left, whether the report has two points or many.
        val rest = listOf(listOf(53.507, 10.0), listOf(53.52, 10.0))
        val many = event("dense", *Array(11) { 53.502 + it * 0.001 to 10.0 }, delay = 1_000)
        assertEquals(500.0, ahead(listOf(inside), rest, 0.0).delayS.toDouble(), 5.0)
        assertEquals(500.0, ahead(listOf(many), rest, 0.0).delayS.toDouble(), 5.0)
    }

    @Test fun askOnlyForNewClosuresOrClearlyMoreJam() {
        val none = emptySet<String>()
        assertFalse(worthAsking(Ahead(299), 0, none, 600.0))
        assertTrue(worthAsking(Ahead(300), 0, none, 600.0))
        // Long drive: it only counts from a tenth of the remaining time.
        assertFalse(worthAsking(Ahead(600), 0, none, 7200.0))
        assertFalse(worthAsking(Ahead(700), 500, none, 600.0))
        assertTrue(worthAsking(Ahead(0, setOf("a")), 0, none, 600.0))
        assertFalse(worthAsking(Ahead(0, setOf("a")), 0, setOf("a"), 600.0))
    }

    @Test fun aLongWayWithoutARegionIsPlannedRarely() {
        fun plan(delayS: Int, sudden: Boolean = false, costly: Boolean = true, rested: Boolean = true) =
            worthPlanning(sudden, Ahead(delayS), 100, costly, rested)
        // Where it is cheap, any jam worth a look and anything new.
        assertTrue(plan(120, costly = false, rested = false))
        assertFalse(plan(119, costly = false))
        assertTrue(plan(0, sudden = true, costly = false, rested = false))
        // Where it is costly, something new or a much longer jam, and not again for a while.
        assertFalse(plan(999))
        assertTrue(plan(1_000))
        assertTrue(plan(0, sudden = true))
        assertFalse(plan(5_000, sudden = true, rested = false))
    }

    @Test fun offerOnlyWhenItReallyHelps() {
        assertEquals(300, gain(Ahead(600), 1500.0, Ahead(), 1200.0))
        assertNull(gain(Ahead(600), 1500.0, Ahead(), 1400.0))
        assertEquals(-200, gain(Ahead(0, setOf("a")), 900.0, Ahead(), 1100.0))
        // An old core ignores the situation and returns the same closed way.
        assertNull(gain(Ahead(0, setOf("a")), 900.0, Ahead(0, setOf("a")), 900.0))
    }

    @Test fun limitsRoadsAndCameras() {
        val steps = listOf(
            Step(0, 0.0, Turn.DEPART, "Hauptstraße", speeds = listOf(Speed(0.0, 50), Speed(400.0, 255))),
            Step(1, 900.0, Turn.RIGHT, "A 7;E 45", destination = "Hannover (A1)", speeds = listOf(Speed(900.0, 120))),
        )
        val route = Route(Kind.DIRECT, 1.0, 2000.0, 0.0, 0.0, 0.0, line, emptyList(), steps = steps)
        assertEquals(50, limitAt(route, 100.0).limitKmh)
        assertEquals(0, limitAt(route, 500.0).limitKmh)
        assertEquals(120, limitAt(route, 1500.0).limitKmh)
        assertEquals(listOf("A7", "A1"), roads(route, 0))
        val points = cameraPoints(listOf(Camera(line[1], 60, CameraType.SECTION, m = 700.0), Camera(line[2])))
        assertEquals(1, points.size)
        assertEquals(CameraKind.Average, points[0].kind)
        assertEquals("DE", countryAt(listOf(Meta("h", "Hamburg", "DE", listOf(53.3, 9.5, 53.8, 10.4))), line[0]))
    }

    @Test fun camerasOnlyWhereTheyMayBeShown() {
        val es = Meta("es", "Girona", "ES", listOf(41.5, 2.0, 42.5, 3.4))
        val fr = Meta("fr", "Perpignan", "FR", listOf(42.4, 2.0, 43.0, 3.4))
        val (girona, both, perpignan, madrid) = listOf(listOf(42.0, 2.8), listOf(42.45, 2.9), listOf(42.7, 2.9), listOf(40.4, -3.7)).map { Camera(it) }
        val all = listOf(girona, both, perpignan, madrid)
        fun shown(at: List<Double>, regions: List<Meta> = listOf(es, fr), s: Settings = Settings()) = allowedCameras(all, regions, at, s::warnsAt)
        // Neither what stands in France nor where the boxes overlap; outside every region only Spain's own list knows any.
        assertEquals(listOf(girona, madrid), shown(girona.at))
        assertEquals(emptyList<Camera>(), shown(perpignan.at))
        assertEquals(emptyList<Camera>(), shown(madrid.at))
        assertEquals(emptyList<Camera>(), shown(girona.at, emptyList()))
        assertEquals(emptyList<Camera>(), shown(girona.at, s = Settings(cameraWarn = mapOf("ES" to false))))
        assertEquals(all, shown(perpignan.at, s = Settings(cameraWarn = mapOf("FR" to true))))
        assertEquals(listOf(perpignan), shown(perpignan.at, s = Settings(cameraWarn = mapOf("FR" to true, "ES" to false))))
        assertEquals(emptyList<Camera>(), shown(girona.at, listOf(es.copy(bbox = emptyList()))))
        // Where the boxes overlap one may be in either country, whichever region comes first.
        for (regions in listOf(listOf(es, fr), listOf(fr, es))) {
            assertEquals(emptyList<Camera>(), shown(both.at, regions))
            assertEquals(all, shown(both.at, regions, Settings(cameraWarn = mapOf("FR" to true))))
        }
    }

    @Test fun warningsStayOffWhereForbidden() {
        val s = Settings()
        for (c in listOf("DE", "FR", "CH", "IT", "XX", "")) assertFalse(c, s.warnsAt(c))
        assertTrue(s.warnsAt("ES"))
        assertTrue(s.copy(cameraWarn = mapOf("DE" to true)).warnsAt("DE"))
        assertFalse(s.liveTraffic)
        assertFalse(s.onlineMap)
    }

    @Test fun oldLibraryIsAnErrorNotACrash() {
        val e = assertThrows(CoreError::class.java) {
            Core.decode("""{"err":"bad_request"}""".encodeToByteArray(), ListSerializer(Camera.serializer()))
        }
        assertEquals(Err.BAD_REQUEST, e.err)
        fun err(answer: String) = assertThrows(CoreError::class.java) { Core.decode(answer.encodeToByteArray(), ListSerializer(Camera.serializer())) }.err
        assertEquals(List(5) { Err.INTERNAL }, listOf("""{"err":"from_the_future"}""", "{}", """{"ok":null}""", """{"ok":7}""", "no json").map(::err))
        assertEquals(emptyList<Camera>(), Core.decode("""{"ok":[]}""".encodeToByteArray(), ListSerializer(Camera.serializer())))
        assertNull(Core.decode("""{"ok":null}""".encodeToByteArray(), Camera.serializer().nullable))
    }

    @Test fun miles_only_for_english_in_us_and_gb() {
        assertNull(smallImperial(Locale.GERMANY))
        assertNull(smallImperial(Locale.CANADA))
        assertEquals(500, small(152.0, smallImperial(Locale.US)!!.first))
        assertEquals(90, small(82.0, smallImperial(Locale.UK)!!.first))
        // The signs: 25, 40, 55, 65, 70 mph are in the map rounded in km/h.
        assertEquals(listOf(25, 40, 55, 65, 70), listOf(40, 64, 89, 105, 113).map { shown(it, true) })
        assertEquals(50, shown(50, false))
    }

    @Test fun testDriveFollowsTheRoute() {
        // 2.2 km in 160 s, so just under 14 m/s northwards.
        val route = Route(Kind.DIRECT, 160.0, 2224.0, 0.0, 0.0, 50.0, line, emptyList())
        val start = simulatedFix(route, 0.0, 1, 2)
        assertEquals(line.first(), start.at)
        assertEquals(13.9, start.speed!!, 0.1)
        assertEquals(0.0, start.bearing!!, 0.1)
        assertEquals(53.51, simulatedFix(route, 1112.0, 1, 2).at[0], 0.0001)
        val end = simulatedFix(route, 9_999.0, 1, 2)
        assertEquals(53.52, end.at[0], 0.000001)
        assertNull(end.bearing)
    }
}
