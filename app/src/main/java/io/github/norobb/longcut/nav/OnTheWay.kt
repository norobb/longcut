package io.github.norobb.longcut.nav

import io.github.norobb.longcut.App
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.PlacesReq
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.map.nearest
import io.github.norobb.longcut.map.remainingVias
import io.github.norobb.longcut.map.running
import io.github.norobb.longcut.live.LiveEvent
import kotlin.math.cos

// What lies between here and the destination: other ways, places to stop at, trouble.

/** A place beside the route: [m] metres from its start, [offM] away from it. */
data class Stop(val place: Place, val m: Double, val offM: Double)

/** Farther ahead nobody plans a stop, and the list would never end. */
private const val AHEAD_M = 40_000.0
private const val BOX_M = 4_000.0

/** Around the route, in metres, by how fast one can get there and back. */
fun beside(p: Profile) = when (p) { Profile.CAR -> 700.0; Profile.BIKE, Profile.SCOOTER -> 350.0; Profile.FOOT -> 200.0 }

/** Boxes (south, west, north, east) that together cover the route from [fromM] on, [margin] metres wide on each side. */
fun boxesAhead(line: List<LatLon>, fromM: Double, margin: Double, aheadM: Double = AHEAD_M): List<List<Double>> {
    val at = running(line)
    val out = mutableListOf<List<Double>>()
    var start = 0
    fun close(last: Int) {
        val part = line.subList(start, last + 1)
        val n = margin / 111_195.0
        val e = n / cos(Math.toRadians(part[0][0]))
        out += listOf(part.minOf { it[0] } - n, part.minOf { it[1] } - e, part.maxOf { it[0] } + n, part.maxOf { it[1] } + e)
        start = last
    }
    // The point before counts too: one may stand in the middle of a long straight piece.
    start = at.indexOfLast { it <= fromM }.coerceAtLeast(0)
    for (i in start + 1 until line.size) {
        if (at[i] - at[start] >= BOX_M || i == line.lastIndex || at[i] >= fromM + aheadM) close(i)
        if (at[i] >= fromM + aheadM) break
    }
    return out
}

/** Those of [places] close to the route and still ahead, in the order one passes them. */
fun stops(places: List<Place>, line: List<LatLon>, fromM: Double, within: Double, aheadM: Double = AHEAD_M): List<Stop> = places.distinctBy { it.id }
    .mapNotNull { p -> nearest(line, p.at, fromM, fromM + aheadM)?.takeIf { it.off <= within && it.m > fromM + 50 }?.let { Stop(p, it.m, it.off) } }
    .sortedBy { it.m }

/** Every box is one question to the core; the answer is the same as for one large box, but near the route. */
suspend fun App.along(s: GuideState, cats: List<String>, limit: Int = 30): List<Stop> {
    val line = s.session.route.line
    val from = s.view?.state?.m ?: 0.0
    val margin = beside(s.session.profile)
    val found = boxesAhead(line, from, margin).flatMap { b ->
        val middle = listOf((b[0] + b[2]) / 2, (b[1] + b[3]) / 2)
        cats.flatMap { c -> try { core.places(PlacesReq(middle, c, bbox = b, limit = 60)) } catch (_: CoreError) { emptyList() } }
    }
    return stops(found, line, from, margin).take(limit)
}

/** From where one is to the destination by the same rules as the running guidance; [kind] null: all kinds. */
fun App.request(s: GuideState, from: LatLon, kind: Kind?, via: List<LatLon> = openVias(s.session)): RouteReq = RouteReq(
    from, s.session.route.line.last(), s.session.profile, taste(s.session), System.currentTimeMillis() / 1000,
    only = kind, heading = s.fix?.bearing, live = liveFor(s.traffic), via = via, avoid = store.settings().avoiding(s.session.profile),
)

/** Asks the core for ways from [from]; outside the regions with road data from the network where that is allowed. */
suspend fun App.ask(s: GuideState, from: LatLon, kind: Kind?, via: List<LatLon> = openVias(s.session)): List<Route> =
    core.route(request(s, from, kind, via), online = store.settings().onlineMap, country = s.session.to?.countryCode.orEmpty()).routes

fun App.taste(s: Session) = store.settings().let { it.copy(likes = it.likes + s.likes) }.taste

/** Die Zwischenziele, die noch vor einem liegen. */
fun openVias(s: Session) = remainingVias(s.route.line, s.via, s.state?.m ?: 0.0)

/** The ways one could still take from here. Empty for round trips and shared routes, which are not to be swapped. */
suspend fun App.alternatives(s: GuideState): List<Route> {
    val at = s.fix?.at ?: return emptyList()
    if (!s.session.swappable) return emptyList()
    return try { ask(s, at, null).sortedBy { it.kind } } catch (_: CoreError) { emptyList() }
}

/** [stop] among the stops still ahead, in the order the route passes them. The core takes ten; the new one is always among them. */
fun withStop(line: List<LatLon>, vias: List<LatLon>, stop: LatLon, fromM: Double): List<LatLon> =
    (vias.filter { it != stop }.take(9) + listOf(stop)).sortedBy { nearest(line, it, fromM)?.m ?: 0.0 }

/** What a new route shall be like beyond the running one. Whoever asks again while it is computed adds to it. */
class Change(val kind: Kind? = null, val via: List<LatLon>? = null) {
    fun way(kind: Kind) = Change(kind, via)
    fun stop(s: Session, at: LatLon) = Change(kind, withStop(s.route.line, via ?: openVias(s), at, s.state?.m ?: 0.0))
}

/** What to say about a turn that is only looked at: its metres from here. Null once it lies behind. */
fun metresTo(s: GuideState, step: Step): Double? = s.view?.let { v -> (step.m - v.state.m).takeIf { it >= 0 } }

/** Reports ahead on the route with their distance, nearest first; without one of those that only lie near it. */
fun troubles(events: List<LiveEvent>, route: List<LatLon>, fromM: Double): List<Pair<LiveEvent, Double>> {
    val at = running(route)
    return events.mapNotNull { e -> if (!onRoute(e.line, route, at, fromM)) null else nearest(route, e.line.first(), fromM)?.let { e to it.m - fromM } }.sortedBy { it.second }
}
