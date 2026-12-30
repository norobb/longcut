package io.github.norobb.longcut

import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Seg
import io.github.norobb.longcut.map.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GeoTest {
    // Gerade nach Norden, je Schritt gut 111 m.
    private val line = (0..4).map { listOf(38.84 + it * 0.001, 0.1) }
    private val at = running(line)
    private fun seg(i: Int, b: Int) = Seg(i, b, 0.0, 0.0, f = List(12) { 0 })
    private val route = Route(Kind.SCENIC, 300.0, at.last(), 0.0, 0.0, 50.0, line, listOf(seg(0, 20), seg(2, 90)))

    @Test fun theChosenVehicleStandsOnlyForADriverWithAHeading() {
        val here = listOf(38.84, 0.1)
        fun icon(bearing: Double?, vehicle: Boolean) = Regex(""""icon":"([^"]+)"""").find(meJson(Me(here, 5.0, bearing, vehicle)))!!.groupValues[1]
        assertEquals(VEHICLE, icon(90.0, true))
        assertEquals("me-dir", icon(90.0, false))
        assertEquals("me", icon(null, true))
    }

    @Test fun laenge() = assertEquals(444.8, at.last(), 0.5)

    @Test fun ausschnitt() {
        val c = cut(line, at, 50.0, 250.0)
        assertEquals(200.0, running(c).last(), 0.01)
        assertEquals(4, c.size)
        assertTrue(cut(line, at, 100.0, 100.0).isEmpty())
        assertEquals(line, cut(line, at, 0.0, at.last()))
    }

    // As it was before it looked things up: every segment ran over the whole line.
    private fun slowPoint(line: List<List<Double>>, at: DoubleArray, m: Double): List<Double> {
        val i = at.indexOfLast { it <= m }.coerceIn(0, line.size - 2)
        val len = at[i + 1] - at[i]
        val t = if (len > 0) ((m - at[i]) / len).coerceIn(0.0, 1.0) else 0.0
        return listOf(line[i][0] + (line[i + 1][0] - line[i][0]) * t, line[i][1] + (line[i + 1][1] - line[i][1]) * t)
    }
    private fun slowCut(line: List<List<Double>>, at: DoubleArray, from: Double, to: Double) =
        if (line.size < 2 || to <= from) emptyList()
        else listOf(slowPoint(line, at, from)) + line.indices.filter { at[it] > from && at[it] < to }.map(line::get) + listOf(slowPoint(line, at, to))
    private fun slowNearest(line: List<List<Double>>, p: List<Double>, lo: Double, hi: Double): Near? {
        val at = running(line)
        val k = kotlin.math.cos(Math.toRadians(p[0]))
        return (1 until line.size).filter { at[it] >= lo && at[it - 1] <= hi }.map { i ->
            val (a, b) = line[i - 1] to line[i]
            val dx = (b[1] - a[1]) * k
            val dy = b[0] - a[0]
            val sq = dx * dx + dy * dy
            val f = if (sq > 0) (-((a[1] - p[1]) * k * dx + (a[0] - p[0]) * dy) / sq).coerceIn(0.0, 1.0) else 0.0
            val m = (at[i - 1] + f * (at[i] - at[i - 1])).coerceIn(lo, hi)
            val t = if (at[i] > at[i - 1]) (m - at[i - 1]) / (at[i] - at[i - 1]) else 0.0
            val q = listOf(a[0] + dy * t, a[1] + (b[1] - a[1]) * t)
            Near(m, meters(p, q), q)
        }.minByOrNull { it.off }
    }

    private fun wander(points: Int, r: kotlin.random.Random): List<List<Double>> {
        var p = listOf(38.8, 0.1)
        // Now and then a point twice, as where two pieces were joined.
        return List(points) { if (r.nextInt(8) > 0) p = listOf(p[0] + r.nextDouble(-0.0003, 0.0005), p[1] + r.nextDouble(-0.0003, 0.0005)); p }
    }

    @Test fun lookingUpGivesTheSameAsGoingThroughAll() {
        val r = kotlin.random.Random(7)
        repeat(20) {
            val l = wander(60, r)
            val a = running(l)
            val marks = a.toList() + List(20) { r.nextDouble(-50.0, a.last() + 50) }
            for (from in marks) {
                assertEquals(slowPoint(l, a, from), pointAt(l, a, from))
                for (to in marks) assertEquals(slowCut(l, a, from, to), cut(l, a, from, to))
            }
            repeat(50) {
                val p = l[r.nextInt(l.size)].map { it + r.nextDouble(-0.002, 0.002) }
                val from = r.nextDouble(0.0, a.last())
                val to = r.nextDouble(from, a.last())
                assertEquals(slowNearest(l, p, 0.0, a.last()), nearest(l, p))
                assertEquals(slowNearest(l, p, from, to), nearest(l, p, from, to))
            }
        }
    }

    // Written anew all the way: a trip across a continent took seconds and gigabytes each time.
    @Test(timeout = 10_000) fun aVeryLongRouteIsDrawnQuickly() {
        val l = wander(50_000, kotlin.random.Random(1))
        val long = Route(Kind.DIRECT, 1.0, running(l).last(), 0.0, 0.0, 0.0, l, List(3_000) { seg(it * 16, it % 100) })
        repeat(30) { routesJson(listOf(MapRoute(long, true, from = 1_000.0 * it))) }
        // The small picture in the list of ways: a few pieces that still reach from end to end.
        val small = io.github.norobb.longcut.ui.walk.shape(long)
        assertTrue(small.size <= 200 && small.sumOf { it.second.size } <= 600)
        assertEquals(l.first() to l.last(), small.first().second.first() to small.last().second.last())
        assertTrue(small.zipWithNext().all { (a, b) -> a.second.last() == b.second.first() })
        assertEquals(listOf(20 to l.subList(0, 3), 90 to l.subList(2, 5)), io.github.norobb.longcut.ui.walk.shape(route.copy(line = l.take(5))))
    }

    @Test fun theDoneStretchGrowsInStepsThatFitTheLength() {
        assertEquals(40.0, drawnFrom(59.0, 5_000.0), 0.0)
        assertEquals(1_350.0, drawnFrom(1_399.0, 2_000_000.0), 0.0)
        assertEquals(0.0, drawnFrom(0.0, 0.0), 0.0)
    }

    private fun features(r: MapRoute) = Json.parseToJsonElement(routesJson(listOf(r))).jsonObject["features"]!!.jsonArray
        .map { it.jsonObject["properties"]!!.jsonObject.let { p -> p["role"]!!.jsonPrimitive.content to p["b"]?.jsonPrimitive?.int } }

    @Test fun pushStretchesOnlyWhenAsked() {
        val walk = route.copy(segs = listOf(seg(0, 20), seg(1, 20).copy(push = true), seg(2, 90)))
        assertEquals(listOf(line.subList(1, 3)), pushLines(walk))
        assertTrue(features(MapRoute(walk, true)).none { it.first == "push" })
        assertEquals(1, features(MapRoute(walk, true, push = true)).count { it.first == "push" })
    }

    @Test fun abschnitteUndFortschritt() {
        assertEquals(listOf("main" to 20, "main" to 90), features(MapRoute(route, true)))
        // Erscheinen: erst 100 m gezeichnet. Führung: 300 m gegangen.
        assertEquals(listOf("main" to 20), features(MapRoute(route, true, to = 100.0)))
        assertEquals(listOf("main" to 90, "done" to null), features(MapRoute(route, true, from = 300.0)))
        assertEquals(listOf("other" to null), features(MapRoute(route, false)))
    }

    @Test fun namenMitSonderzeichen() {
        val j = Json.parseToJsonElement(marksJson(listOf(Mark(line[0], "poi-park", "Café \"L'Hort\"\\"))))
        assertEquals("Café \"L'Hort\"\\", j.jsonObject["features"]!!.jsonArray[0].jsonObject["properties"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }
}
