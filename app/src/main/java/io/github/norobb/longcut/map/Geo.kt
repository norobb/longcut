package io.github.norobb.longcut.map

import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Route
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Meter; für die kurzen Abstände auf einer Route reicht die ebene Näherung. */
fun meters(a: LatLon, b: LatLon) = hypot(a[0] - b[0], (a[1] - b[1]) * cos(Math.toRadians((a[0] + b[0]) / 2))) * 111_195

/** Laufende Meter je Punkt der Linie. */
fun running(line: List<LatLon>) = DoubleArray(line.size).also { for (i in 1 until line.size) it[i] = it[i - 1] + meters(line[i - 1], line[i]) }

/** The first index whose metres are [beyond], or the size. The marks only ever rise, so a few looks do: a long route has tens of thousands. */
private inline fun DoubleArray.first(beyond: (Double) -> Boolean): Int {
    var lo = 0
    var hi = size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (beyond(this[mid])) hi = mid else lo = mid + 1
    }
    return lo
}

fun pointAt(line: List<LatLon>, at: DoubleArray, m: Double): LatLon {
    val i = (at.first { it > m } - 1).coerceIn(0, line.size - 2)
    val len = at[i + 1] - at[i]
    val t = if (len > 0) ((m - at[i]) / len).coerceIn(0.0, 1.0) else 0.0
    return listOf(line[i][0] + (line[i + 1][0] - line[i][0]) * t, line[i][1] + (line[i + 1][1] - line[i][1]) * t)
}

/** A point on a line: [m] metres from its start, [off] metres away from what was asked. */
data class Near(val m: Double, val off: Double, val at: LatLon)

/**
 * The point of `line` nearest to `p` between `from` and `to` metres; between the points too, shared lines are sparse.
 * [at] is worth handing over where several points are looked for on one line.
 */
fun nearest(line: List<LatLon>, p: LatLon, from: Double = 0.0, to: Double = Double.MAX_VALUE, at: DoubleArray = running(line)): Near? {
    if (line.size < 2) return line.firstOrNull()?.let { Near(0.0, meters(p, it), it) }
    val lo = from.coerceIn(0.0, at.last())
    val hi = to.coerceIn(lo, at.last())
    val k = cos(Math.toRadians(p[0]))
    var best: Near? = null
    for (i in 1 until line.size) {
        if (at[i] < lo || at[i - 1] > hi) continue
        // Both ends too far north or both too far south: spares the rest for nearly all of a long line.
        val a = line[i - 1][0] - p[0]
        val b = line[i][0] - p[0]
        if (best != null && a > 0 == b > 0 && min(abs(a), abs(b)) * 111_195 >= best.off) continue
        val ax = (line[i - 1][1] - p[1]) * k
        val dx = (line[i][1] - line[i - 1][1]) * k
        val dy = line[i][0] - line[i - 1][0]
        val sq = dx * dx + dy * dy
        val f = if (sq > 0) (-(ax * dx + a * dy) / sq).coerceIn(0.0, 1.0) else 0.0
        val len = at[i] - at[i - 1]
        val m = (at[i - 1] + f * len).coerceIn(lo, hi)
        val t = if (len > 0) (m - at[i - 1]) / len else 0.0
        val q = listOf(line[i - 1][0] + dy * t, line[i - 1][1] + (line[i][1] - line[i - 1][1]) * t)
        val off = meters(p, q)
        if (best == null || off < best.off) best = Near(m, off, q)
    }
    return best
}

/** Teilstück zwischen zwei Metermarken. */
fun cut(line: List<LatLon>, at: DoubleArray, from: Double, to: Double): List<LatLon> {
    if (line.size < 2 || to <= from) return emptyList()
    return listOf(pointAt(line, at, from)) + line.subList(at.first { it > from }, at.first { it >= to }) + listOf(pointAt(line, at, to))
}

/** Route auf der Karte. `from`/`to` in Metern: davor ist sie schon gegangen, danach noch nicht gezeichnet. */
data class MapRoute(val route: Route, val selected: Boolean, val from: Double = 0.0, val to: Double = Double.MAX_VALUE, val push: Boolean = false)

/**
 * How far along to draw a route of [lenM] metres as done, [m] metres from its start. Each step writes the whole route anew:
 * twenty metres under the vehicle are not worth that. A long one takes longest, so it gets wider steps, but never more than
 * fifty: in guidance it is seen from just as close.
 */
fun drawnFrom(m: Double, lenM: Double): Double = (lenM / 10_000).coerceIn(20.0, 50.0).let { floor(m / it) * it }

/** The stretches that have to be pushed, each as its own line. */
fun pushLines(route: Route): List<List<LatLon>> = route.segs.mapIndexedNotNull { n, s ->
    if (!s.push) null else route.line.subList(s.i, (route.segs.getOrNull(n + 1)?.i ?: route.line.lastIndex) + 1)
}

private fun coords(l: List<LatLon>) = l.joinToString(",", "[", "]") { "[${it[1]},${it[0]}]" }
private fun feature(geo: String, props: String) = """{"type":"Feature","properties":{$props},"geometry":$geo}"""
private fun collection(f: List<String>) = f.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}")
private fun lineFeature(l: List<LatLon>, props: String) = if (l.size < 2) null else feature("""{"type":"LineString","coordinates":${coords(l)}}""", props)

fun routesJson(routes: List<MapRoute>): String = collection(
    routes.sortedBy { it.selected }.flatMap { r ->
        val line = r.route.line
        val at = running(line)
        val end = minOf(at.last(), r.to)
        if (!r.selected) return@flatMap listOfNotNull(lineFeature(cut(line, at, 0.0, end), """"role":"other""""))
        val main = r.route.segs.mapIndexedNotNull { n, s ->
            val a = maxOf(at[s.i], r.from)
            val b = minOf(at[r.route.segs.getOrNull(n + 1)?.i ?: line.lastIndex], end)
            lineFeature(cut(line, at, a, b), """"role":"main","b":${s.beauty}""")
        }
        main + listOfNotNull(if (r.from > 0) lineFeature(cut(line, at, 0.0, r.from), """"role":"done"""") else null) +
            if (r.push) pushLines(r.route).mapNotNull { lineFeature(it, """"role":"push"""") } else emptyList()
    },
)

/** Markierung: `pin` steht mit der Spitze auf dem Punkt, `poi` liegt mittig und trägt einen Namen. */
data class Mark(val at: LatLon, val icon: String, val name: String = "", val pin: Boolean = false)

fun marksJson(marks: List<Mark>) = collection(
    marks.map {
        val name = kotlinx.serialization.json.JsonPrimitive(it.name).toString()
        feature("""{"type":"Point","coordinates":[${it.at[1]},${it.at[0]}]}""", """"role":"${if (it.pin) "pin" else "poi"}","icon":"${it.icon}","name":$name""")
    },
)

/** Map image of the chosen vehicle. */
const val VEHICLE = "vehicle"

/** [vehicle]: being driven, so the chosen vehicle stands for the position once there is a heading. */
data class Me(val at: LatLon, val acc: Double, val bearing: Double?, val vehicle: Boolean = false)

fun meJson(me: Me?): String {
    if (me == null) return collection(emptyList())
    val (lat, lon) = me.at
    val ring = (0..40).map { val a = it * Math.PI / 20; listOf(lat + me.acc * cos(a) / 111_195, lon + me.acc * sin(a) / (111_195 * cos(Math.toRadians(lat)))) }
    return collection(
        listOfNotNull(
            if (me.acc > 12) feature("""{"type":"Polygon","coordinates":[${coords(ring)}]}""", "") else null,
            feature("""{"type":"Point","coordinates":[$lon,$lat]}""", """"icon":"${if (me.bearing == null) "me" else if (me.vehicle) VEHICLE else "me-dir"}","bearing":${me.bearing ?: 0.0}"""),
        ),
    )
}

/** Liegt `p` im Ring? Strahl nach Osten, ungerade viele Schnitte = drin. */
fun inside(ring: List<LatLon>, p: LatLon): Boolean {
    var odd = false
    for (i in ring.indices) {
        val a = ring[i]
        val b = ring[(i + 1) % ring.size]
        if ((a[0] > p[0]) != (b[0] > p[0]) && p[1] < a[1] + (b[1] - a[1]) * (p[0] - a[0]) / (b[0] - a[0])) odd = !odd
    }
    return odd
}

/** Flächenschwerpunkt eines Gebäudes; bei einer Fläche ohne Ausdehnung der Mittelwert. */
fun centroid(ring: List<LatLon>): LatLon {
    require(ring.isNotEmpty())
    // Um den ersten Punkt gerechnet, sonst frisst die Rundung die kleine Fläche.
    val o = ring[0]
    var area = 0.0
    var lat = 0.0
    var lon = 0.0
    for (i in ring.indices) {
        val a = ring[i]
        val b = ring[(i + 1) % ring.size]
        val cross = (a[1] - o[1]) * (b[0] - o[0]) - (b[1] - o[1]) * (a[0] - o[0])
        area += cross
        lat += (a[0] - o[0] + b[0] - o[0]) * cross
        lon += (a[1] - o[1] + b[1] - o[1]) * cross
    }
    return if (kotlin.math.abs(area) < 1e-14) listOf(ring.sumOf { it[0] } / ring.size, ring.sumOf { it[1] } / ring.size)
    else listOf(o[0] + lat / (3 * area), o[1] + lon / (3 * area))
}

fun polygonJson(ring: List<LatLon>) = collection(
    if (ring.size < 3) emptyList() else listOf(feature("""{"type":"Polygon","coordinates":[${coords(ring + listOf(ring[0]))}]}""", "")),
)

/** Die Zwischenziele, die bei Meter `atM` der Linie noch vor einem liegen; sie werden der Reihe nach besucht. */
fun remainingVias(line: List<LatLon>, vias: List<LatLon>, atM: Double): List<LatLon> {
    if (vias.isEmpty()) return vias
    val run = running(line)
    var from = 0
    return vias.filter { v ->
        val i = (from until line.size).minByOrNull { meters(line[it], v) } ?: return@filter true
        from = i
        run[i] > atM
    }
}
