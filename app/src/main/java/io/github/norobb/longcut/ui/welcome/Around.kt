package io.github.norobb.longcut.ui.welcome

import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.PlacesReq
import io.github.norobb.longcut.data.Along
import io.github.norobb.longcut.data.along
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.running
import kotlin.math.cos

private val SCENIC = listOf(
    "viewpoint", "beach", "park", "castle", "water", "bay", "peak", "monument", "ruins", "attraction", "lighthouse", "waterfall", "nature_reserve", "square",
)
private const val MAX_PLACES = 60
private const val MAX_AWAY_M = 10_000.0

/** Je Liste der Reihe nach, damit nicht eine Art alle Plätze füllt. */
fun <T> roundRobin(lists: List<List<T>>, max: Int): List<T> =
    (0 until (lists.maxOfOrNull { it.size } ?: 0)).asSequence().flatMap { i -> lists.asSequence().mapNotNull { it.getOrNull(i) } }.take(max).toList()

/** Sehenswertes mit Namen rund um `at`, für die Auswahl durch den KI-Anbieter. */
suspend fun around(core: Core, at: LatLon, now: Long, tzS: Int): List<Place> = roundRobin(
    SCENIC.map { cat ->
        try {
            core.places(PlacesReq(at, cat, time = now, tzS = tzS, limit = 20))
        } catch (_: CoreError) {
            emptyList()
        }.filter { it.name.isNotBlank() && (it.distM ?: 0.0) <= MAX_AWAY_M }.distinctBy { it.name }
    },
    MAX_PLACES,
)

/** A place counts as along the way within a quarter of the direct distance, at least a kilometre. */
private const val MIN_CORRIDOR_M = 1_000.0
/** Right at the start or the destination a stop adds nothing. */
private const val END_M = 150.0

/** Scenic places with a name along [line], in the order one passes them, for the AI service to choose stops from. */
suspend fun alongWay(line: List<LatLon>, now: Long, tzS: Int, places: suspend (PlacesReq) -> List<Place>): List<Place> {
    val from = line.first()
    val to = line.last()
    val corridor = maxOf(MIN_CORRIDOR_M, meters(from, to) / 4)
    val dLat = corridor / 111_195
    val dLon = dLat / cos(Math.toRadians(from[0]))
    val box = listOf(line.minOf { it[0] } - dLat, line.minOf { it[1] } - dLon, line.maxOf { it[0] } + dLat, line.maxOf { it[1] } + dLon)
    val mid = listOf((box[0] + box[2]) / 2, (box[1] + box[3]) / 2)
    val direct = meters(from, to)
    val at = HashMap<Place, Along>()
    val run = running(line)
    val found = SCENIC.map { cat ->
        try {
            places(PlacesReq(mid, cat, time = now, tzS = tzS, limit = 200, bbox = box))
        } catch (_: CoreError) {
            emptyList()
        }.filter { p ->
            // Neither behind the start nor beyond the destination: farther from one end than the ends are apart.
            p.name.isNotBlank() && meters(p.at, from) in END_M..direct && meters(p.at, to) in END_M..direct &&
                along(line, p.at, run).also { at[p] = it }.offM <= corridor
        }.sortedBy { at.getValue(it).offM }.distinctBy { it.name }
            // A town at one end must not take all the places of its kind.
            .groupBy { (at.getValue(it).share * 10).toInt() }.values.flatMap { it.take(2) }
    }
    return roundRobin(found, MAX_PLACES).sortedBy { at.getValue(it).share }
}
