package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.map.meters

/** A likely destination; [spot] when it is home, work or school. */
data class Suggestion(val hit: Hit, val spot: Spot? = null)

/** Closer than this one is already there. */
private const val THERE_M = 200.0
/** The same place under two names. */
private const val SAME_M = 40.0

/**
 * Where one probably wants to go, from what is kept on the device alone: work or school on weekday mornings, home from the
 * afternoon on, then the last two destinations, the other saved places and older destinations.
 */
fun suggestions(spots: Map<Spot, Hit>, favourites: List<Hit>, recents: List<Hit>, here: LatLon?, hour: Int, weekend: Boolean, limit: Int): List<Suggestion> {
    val first = when {
        !weekend && hour in 5..10 -> listOf(Spot.WORK, Spot.SCHOOL)
        hour >= 14 || hour < 5 -> listOf(Spot.HOME)
        else -> emptyList()
    }
    fun of(list: List<Spot>) = list.mapNotNull { s -> spots[s]?.let { Suggestion(it, s) } }
    val all = of(first) + recents.take(2).map { Suggestion(it) } + of(Spot.entries - first.toSet()) + favourites.map { Suggestion(it) } + recents.drop(2).map { Suggestion(it) }
    val out = mutableListOf<Suggestion>()
    for (s in all) {
        if (here != null && meters(here, s.hit.at) < THERE_M) continue
        val twin = out.indexOfFirst { meters(it.hit.at, s.hit.at) < SAME_M }
        // A recent destination that is home says "Home".
        if (twin >= 0) { if (s.spot != null && out[twin].spot == null) out[twin] = s } else out += s
    }
    return out.take(limit)
}
