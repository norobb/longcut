package io.github.norobb.longcut.live

import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraType
import io.github.norobb.longcut.nav.cameraPoints
import io.github.norobb.longcut.nav.troubles
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CameraListTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun fixture(name: String) = javaClass.getResourceAsStream("/io/github/norobb/longcut/live/$name")!!.readBytes()
    private fun serving(body: ByteArray, status: Int = 200) = LiveHttp { _, _ -> HttpReply(status, emptyMap(), ByteArrayInputStream(body)) }

    @Test fun readsTheOfficialList() {
        val list = parseRadares(fixture("dgt-radares.xml").inputStream())
        assertEquals(listOf(CameraType.SECTION, CameraType.SECTION, CameraType.FIXED, CameraType.FIXED), list.map { it.kind })
        assertEquals(listOf(41.6088, -0.915697), list[0].at)
        assertEquals(listOf(41.6192, -0.9496), list[0].end)
        assertEquals(listOf(41.30326, -1.94488), list[2].at)
    }

    private val line = (0..20).map { listOf(41.0 + it * 0.005, -1.0) }

    @Test fun onlyWhatStandsOnTheRoadAndIsNewCounts() {
        val known = Camera(listOf(41.02, -1.0), 90, m = 2_224.0)
        val list = listOf(
            Camera(listOf(41.0205, -1.0)), Camera(listOf(41.05, -1.00005)), Camera(listOf(41.05, -1.0004)), Camera(listOf(42.0, -1.0)),
            Camera(listOf(41.06, -1.0), kind = CameraType.SECTION, end = listOf(41.08, -1.0)),
            Camera(listOf(41.09, -1.0), kind = CameraType.SECTION, end = listOf(41.07, -1.0)),
        )
        val all = withListed(listOf(known), list, line)
        assertEquals(listOf(90, 0, 0), all.map { it.kmh })
        assertEquals(listOf(2_224.0, 5_560.0, 6_672.0), all.map { it.m!!.let { m -> Math.round(m / 8) * 8.0 } }.map { it }, 12.0)
        // With both ends the average is measured in between.
        val section = cameraPoints(all).last()
        assertEquals(CameraKind.Average, section.kind)
        assertEquals(2_224.0, section.endM!! - section.routeM, 5.0)
    }

    @Test fun onARoadDrivenOutAndBackTheWayOutCounts() {
        val back = line + line.asReversed().drop(1)
        val list = listOf(
            Camera(listOf(41.0205, -1.0)), Camera(listOf(41.05, -1.0)),
            Camera(listOf(41.06, -1.0), kind = CameraType.SECTION, end = listOf(41.08, -1.0)),
        )
        val all = withListed(emptyList(), list, back)
        assertEquals(listOf(2_279.0, 5_560.0, 6_672.0), all.map { it.m!! }, 5.0)
        assertEquals(8_896.0, all.last().endM!!, 5.0)
        val report = LiveEvent("a", LiveKind.Accident, listOf(listOf(41.0205, -1.0)), source = "t")
        assertEquals(2_279.0, troubles(listOf(report), back, 0.0).single().second, 5.0)
    }

    // Each camera of the list was compared with every piece of the route: half a minute on a phone, with guidance waiting.
    @Test(timeout = 5_000) fun aWholeListAlongAVeryLongRouteIsQuick() {
        val road = (0..50_000).map { listOf(41.0, -5.0 + it * 0.0003) }
        val list = List(3_000) { Camera(listOf(if (it % 3 == 0) 41.0 else 41.003, -5.0 + it * 0.0045)) }
        assertEquals(1_000, withListed(emptyList(), list, road).size)
    }

    @Test fun withoutARouteTheListAddsWhatIsNew() {
        val known = Camera(listOf(41.02, -1.0), 90)
        val new = Camera(listOf(41.05, -1.0))
        // About 220 m from the known one, then 3 km.
        assertEquals(listOf(known, new), withListed(listOf(known), listOf(Camera(listOf(41.022, -1.0)), new)))
        assertEquals(listOf(known), withListed(listOf(known), emptyList()))
    }

    private fun assertEquals(want: List<Double>, got: List<Double>, slack: Double) {
        assertEquals(want.size, got.size)
        want.zip(got).forEach { (a, b) -> assertEquals(a, b, slack) }
    }

    @Test fun staysOnTheDeviceAndIsAskedForOnceAWeek() {
        var now = 1_800_000_000_000
        var asked = 0
        val good = LiveHttp { _, h -> asked++; assertTrue(h.isEmpty()); HttpReply(200, emptyMap(), fixture("dgt-radares.xml").inputStream()) }
        val list = CameraList(tmp.root, good) { now }
        assertTrue(list.all().isEmpty())
        assertTrue(list.refresh())
        assertEquals(4, list.all().size)
        assertFalse(list.refresh())
        // Another start of the app, without a network.
        val offline = CameraList(tmp.root, { _, _ -> asked++; throw IOException() }) { now }
        assertEquals(4, offline.all().size)
        now += 8 * 24 * 3_600_000L
        assertFalse(offline.refresh())
        assertEquals(4, offline.all().size)
        assertFalse(offline.refresh())
        assertEquals(2, asked)
        now += 2 * 3_600_000L
        assertFalse(CameraList(tmp.root, serving(ByteArray(0), 503)) { now }.refresh())
        assertEquals(4, CameraList(tmp.root, good) { now }.all().size)
        list.clear()
        assertTrue(CameraList(tmp.root, good) { now }.all().isEmpty())
    }

    private val clock = { Instant.parse("2026-12-27T18:40:00Z") }
    private suspend fun LiveSource.all() = (fetch(BBox(-60.0, -100.0, 70.0, 100.0)) as FetchResult.Data).events

    @Test fun cataloniaReports() = runBlocking {
        val (jam, works, shut) = SctSource(serving(fixture("sct.xml")), clock).all()
        assertEquals(LiveKind.Jam to "B-10", jam.kind to jam.road)
        assertEquals(listOf(listOf(41.42636107, 2.21643637)), jam.line)
        assertEquals(LiveKind.Works, works.kind)
        // Only one side is shut, and a point does not say which: it warns but closes nothing.
        assertEquals("Creixent".isNotEmpty(), !shut.closed)
        assertEquals(FetchResult.Failure(SourceFailure.Invalid), SctSource(serving("<html/>".encodeToByteArray()), clock).fetch(BBox(41.0, 1.0, 42.0, 2.0)))
    }

    @Test fun franceReportsAccidents() = runBlocking {
        val events = BisonFuteSource(serving(fixture("bison-fute.xml")), { Instant.parse("2026-12-03T07:50:00Z") }).all()
        assertTrue(events.any { it.kind == LiveKind.Accident })
        assertTrue(events.none { it.closed && it.line.size == 1 })
        assertTrue(events.all { it.source == "bison-fute" })
    }
}
