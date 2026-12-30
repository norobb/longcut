package io.github.norobb.longcut.ui.route

import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Seg
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.roundToInt

/** Nächster Zeitpunkt mit dieser Uhrzeit in Unix-Sekunden; Vergangenes meint morgen. */
fun nextAt(nowS: Long, hour: Int, minute: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
    val now = Instant.ofEpochSecond(nowS).atZone(zone)
    val today = now.toLocalDate().atTime(LocalTime.of(hour, minute)).atZone(zone)
    return (if (today.isAfter(now)) today else today.plusDays(1)).toEpochSecond()
}

/** Mehrzeit gegenüber „Direkt“ in ganzen Minuten, passend zu den angezeigten Dauern; null ohne Vergleich. */
fun extraMinutes(route: Route, all: List<Route>): Int? {
    if (route.kind == Kind.DIRECT) return null
    val direct = all.firstOrNull { it.kind == Kind.DIRECT } ?: return null
    return (route.durS / 60).roundToInt() - (direct.durS / 60).roundToInt()
}

/** Meter schön, angenehm, schlicht. Die Grenzen liegen zwischen den Farbstufen der Karte (25, 50, 80). */
fun beautyShares(segs: List<Seg>): Triple<Double, Double, Double> {
    fun sum(r: IntRange) = segs.filter { it.beauty in r }.sumOf { it.lenM }
    return Triple(sum(65..100), sum(38..64), sum(0..37))
}

/** Linie maßstabsgetreu in ein Feld `w`×`h` eingepasst, Norden oben. */
fun fitLine(line: List<LatLon>, w: Float, h: Float): List<Pair<Float, Float>> {
    if (line.isEmpty()) return emptyList()
    val k = cos(Math.toRadians(line[0][0]))
    val xs = line.map { it[1] * k }
    val ys = line.map { -it[0] }
    val x0 = xs.min()
    val y0 = ys.min()
    val dx = xs.max() - x0
    val dy = ys.max() - y0
    val s = minOf(if (dx > 0) w / dx else Double.MAX_VALUE, if (dy > 0) h / dy else Double.MAX_VALUE).takeIf { it < Double.MAX_VALUE } ?: 0.0
    return xs.indices.map {
        ((w - dx * s) / 2 + (xs[it] - x0) * s).toFloat() to ((h - dy * s) / 2 + (ys[it] - y0) * s).toFloat()
    }
}
