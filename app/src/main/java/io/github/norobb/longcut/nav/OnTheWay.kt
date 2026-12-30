package io.github.norobb.longcut.nav

import io.github.norobb.longcut.App
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.DetoursReq
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.PlacesReq
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.core.Routes
import io.github.norobb.longcut.core.SearchReq
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.data.NEAR_KM
import io.github.norobb.longcut.data.NEAR_MOST
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.data.coarse
import io.github.norobb.longcut.data.covers
import io.github.norobb.longcut.data.get
import io.github.norobb.longcut.data.parsePhoton
import io.github.norobb.longcut.data.photonNear
import io.github.norobb.longcut.data.photonTag
import io.github.norobb.longcut.data.photonUrl
import io.github.norobb.longcut.map.cut
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.nearest
import io.github.norobb.longcut.map.remainingVias
import io.github.norobb.longcut.map.running
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.ui.home.contains
import java.io.IOException
import kotlin.math.cos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

// What lies between here and the destination: other ways, places to stop at, trouble.

/**
 * A place beside the route: [m] metres from its start, [offM] away from it as the crow flies. [extraS] more seconds
 * for going there and back to the route; null while no roads are at hand to tell.
 */
data class Stop(val place: Place, val m: Double, val offM: Double, val extraS: Double? = null)

/** Farther ahead nobody plans a stop, and the list would never end. */
private const val AHEAD_M = 40_000.0
private const val BOX_M = 4_000.0
/** So far behind a place the way back to the route may end. */
private const val BACK_M = 5_000.0
/** Of more places than these, in a big town, only those nearest to the route are measured. */
private const val MEASURED = 100

/** Around the route, in metres, by how fast one can get there and back. What the detour costs says [timed]. */
fun beside(p: Profile) = when (p) { Profile.CAR -> 2_000.0; Profile.BIKE, Profile.SCOOTER -> 350.0; Profile.FOOT -> 200.0 }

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
fun stops(places: List<Place>, line: List<LatLon>, fromM: Double, within: Double, aheadM: Double = AHEAD_M): List<Stop> {
    val at = running(line)
    return places.distinctBy { it.id }
        .mapNotNull { p -> nearest(line, p.at, fromM, fromM + aheadM, at)?.takeIf { it.off <= within && it.m > fromM + 50 }?.let { Stop(p, it.m, it.off) } }
        .sortedBy { it.m }
}

/** The [n] that cost the least time, in the order one passes them. Those without a figure come after all with one, the nearest to the route first. */
fun best(stops: List<Stop>, n: Int): List<Stop> = stops.sortedWith(compareBy({ it.extraS ?: Double.MAX_VALUE }, { it.offM })).take(n).sortedBy { it.m }

/**
 * The route around [stops] with those on each piece, cut where a stop of the trip ([vias]) lies ahead: coming back to the
 * route behind that one would look like time saved.
 */
fun pieces(line: List<LatLon>, vias: List<LatLon>, stops: List<Stop>, fromM: Double): List<Pair<List<LatLon>, List<Stop>>> {
    if (stops.isEmpty()) return emptyList()
    val at = running(line)
    val start = maxOf(fromM, stops.minOf { it.m } - AHEAD_M)
    val end = minOf(at.last(), stops.maxOf { it.m } + BACK_M)
    var m = fromM
    val cuts = vias.mapNotNull { v -> nearest(line, v, m)?.m?.also { m = it } }.filter { it > start && it < end }
    return (listOf(start) + cuts + end).zipWithNext { a, b -> cut(line, at, a, b) to stops.filter { it.m >= a && (it.m < b || b == end) } }
        .filter { (road, here) -> road.isNotEmpty() && here.isNotEmpty() }
}

/** [stops] with the time each costs. Where the roads are known, one without a way there and back is left out. */
private suspend fun App.timed(s: GuideState, stops: List<Stop>): List<Stop> {
    val set = store.settings()
    val profile = s.session.profile
    var silent = false
    return pieces(s.session.route.line, openVias(s.session), stops, s.view?.state?.m ?: 0.0).flatMap { (road, here) ->
        val extra = if (silent) null else try {
            val r = DetoursReq(profile, System.currentTimeMillis() / 1000, road, here.map { it.place.at }, liveFor(s.traffic), set.avoiding(profile))
            core.detours(r, online = set.onlineMap, country = s.session.to?.countryCode.orEmpty())
        } catch (e: CoreError) {
            // No roads from the net in time: the next piece would only wait once more.
            silent = e.err == Err.ROADS
            null
        }
        if (extra == null) here else here.zip(extra).mapNotNull { (stop, x) -> x?.let { stop.copy(extraS = it) } }
    }
}

/** Where the route passes each of [places], in their order, and what going there costs. */
suspend fun App.detours(s: GuideState, places: List<Place>): List<Stop> = withContext(Dispatchers.Default) {
    val stops = places.mapNotNull { p -> nearest(s.session.route.line, p.at, s.view?.state?.m ?: 0.0)?.let { Stop(p, it.m, it.off) } }
    val timed = timed(s, stops).associateBy { it.place }
    stops.map { timed[it.place] ?: it }
}

private fun middle(b: List<Double>): LatLon = listOf((b[0] + b[2]) / 2, (b[1] + b[3]) / 2)

fun Hit.place(kind: String = this.kind) = Place(id ?: "$name $at", name, kind, area = area, at = at)

/**
 * [hits] without those that only sound like [q], as "La Sella" does for "Shell". Are they the most and all of one kind,
 * the word meant that kind: "gasolinera" is any filling station, not just the few called so.
 */
fun meant(q: String, hits: List<Hit>): List<Hit> {
    val (named, rest) = hits.partition { covers(q, it) }
    return if (named.isEmpty() || rest.size > named.size && rest.all { it.kind == rest[0].kind }) hits else named
}

/**
 * The [n] places on the way that cost the least time: of the kinds [cats], or found by the words [q]. Every box is one
 * question to the core; the answer is the same as for one large box, but near the route. Where no region lies, the web is
 * asked. Null: nothing was found, and not all of the way could be searched.
 */
suspend fun App.along(s: GuideState, cats: List<String>, q: String, n: Int): List<Stop>? = withContext(Dispatchers.Default) {
    val line = s.session.route.line
    val from = s.view?.state?.m ?: 0.0
    // Only what lies ahead: a long trip has a hundred thousand points.
    val road = running(line).let { cut(line, it, from, minOf(it.last(), from + AHEAD_M)) }
    val margin = beside(s.session.profile)
    val regions = try { core.regions() } catch (_: CoreError) { emptyList() }
    val (own, open) = boxesAhead(road, 0.0, margin).partition { b -> regions.any { it.contains(middle(b)) } }
    val found = if (q.isEmpty()) own.flatMap { b ->
        cats.flatMap { c -> try { core.places(PlacesReq(middle(b), c, bbox = b, limit = 60)) } catch (_: CoreError) { emptyList() } }
    } else meant(q, own.flatMap { b ->
        val hits = try { core.search(SearchReq(q, middle(b), 50)) } catch (_: CoreError) { emptyList() }
        hits.filter { !it.partial && it.at[0] in b[0]..b[2] && it.at[1] in b[1]..b[3] }
    }.distinct()).map { it.place() }
    val (web, whole) = if (open.isEmpty()) emptyList<Place>() to true else alongOnline(open, cats, q)
    val near = stops(found + web, road, 0.0, margin).sortedBy { it.offM }.take(MEASURED).map { it.copy(m = it.m + from) }
    best(timed(s, near), n).takeUnless { it.isEmpty() && !whole }
}

/** The most hits asked for by words. */
private const val NAMED_MOST = 30

/**
 * Whether the answer [hits] to a question around [at] holds all there is within [NEAR_KM]. One cut off at [most] does not:
 * in a big town fifty restaurants lie within a kilometre of the rounded point, and the route passes farther away.
 */
fun complete(hits: List<Hit>, at: LatLon, most: Int) = hits.size < most || hits.any { meters(at, it.at) > NEAR_KM * 1_000 }

/**
 * The same for [boxes] outside the regions, around three points of them, and whether that is all there is: not where online
 * search is off, an answer is missing or not [complete].
 */
private suspend fun App.alongOnline(boxes: List<List<Double>>, cats: List<String>, q: String): Pair<List<Place>, Boolean> = coroutineScope {
    if (!store.settings().onlineSearch) return@coroutineScope emptyList<Place>() to false
    val lang = resources.configuration.locales[0].language
    val most = if (q.isEmpty()) NEAR_MOST else NAMED_MOST
    val replies = listOf(1, 3, 5).map { coarse(middle(boxes[boxes.size * it / 6])) }.distinct().flatMap { at ->
        val urls = if (q.isNotEmpty()) listOf(photonUrl(q, at, lang, limit = most) to null)
        else cats.mapNotNull { c -> photonTag(c)?.let { photonNear(at, it, lang) to c.substringBefore('=') } }
        urls.map { (url, kind) ->
            async(Dispatchers.IO) {
                val all = try { get(url)?.let(::parsePhoton) } catch (_: IOException) { null } ?: return@async null
                val hits = if (kind == null) meant(q, all) else all
                hits.map { it.place(kind ?: it.kind) } to complete(hits, at, most)
            }
        }
    }.awaitAll()
    replies.flatMap { it?.first.orEmpty() } to (replies.isNotEmpty() && replies.all { it?.second == true })
}

/** From where one is to the destination by the same rules as the running guidance; [kind] null: all kinds. */
fun App.request(s: GuideState, from: LatLon, kind: Kind?, via: List<LatLon> = openVias(s.session)): RouteReq = RouteReq(
    from, s.session.route.line.last(), s.session.profile, taste(s.session), System.currentTimeMillis() / 1000,
    only = kind, heading = s.fix?.bearing, live = liveFor(s.traffic), via = via, avoid = store.settings().avoiding(s.session.profile),
)

/** The ways of an answer. Where a stop that was [asked] for is left out, it is not the answer to the question: none. */
fun Routes.ways(asked: Boolean): List<Route> = if (asked && skippedVia.isNotEmpty()) emptyList() else routes

/**
 * Asks the core for ways from [from]; outside the regions with road data from the network where that is allowed.
 * [via]: the stops asked for; without them those still ahead stay.
 */
suspend fun App.ask(s: GuideState, from: LatLon, kind: Kind?, via: List<LatLon>? = null): List<Route> =
    core.route(request(s, from, kind, via ?: openVias(s.session)), online = store.settings().onlineMap, country = s.session.to?.countryCode.orEmpty()).ways(via != null)

fun App.taste(s: Session) = store.settings().let { it.copy(likes = it.likes + s.likes) }.taste

/** Die Zwischenziele, die noch vor einem liegen. */
fun openVias(s: Session) = remainingVias(s.route.line, s.via, s.state?.m ?: 0.0)

/** The ways one could still take from here. Empty for round trips and shared routes, which are not to be swapped. */
suspend fun App.alternatives(s: GuideState): List<Route> {
    val at = s.fix?.at ?: return emptyList()
    if (!s.session.swappable) return emptyList()
    return try { ask(s, at, null, openVias(s.session)).sortedBy { it.kind } } catch (_: CoreError) { emptyList() } finally { core.release() }
}

/** [stop] among the stops still ahead, in the order the route passes them. The core takes ten; the new one is always among them. */
fun withStop(line: List<LatLon>, vias: List<LatLon>, stop: LatLon, fromM: Double): List<LatLon> {
    val at = running(line)
    return (vias.filter { it != stop }.take(9) + listOf(stop)).map { it to (nearest(line, it, fromM, at = at)?.m ?: 0.0) }.sortedBy { it.second }.map { it.first }
}

/** What a new route shall be like beyond the running one. Whoever asks again while it is computed adds to it. */
class Change(val kind: Kind? = null, val via: List<LatLon>? = null) {
    fun way(kind: Kind) = Change(kind, via)
    fun stop(s: Session, at: LatLon) = Change(kind, withStop(s.route.line, via ?: openVias(s), at, s.state?.m ?: 0.0))
}

/** What to say about a turn that is only looked at: its metres from here. Null once it lies behind. */
fun metresTo(s: GuideState, step: Step): Double? = s.view?.let { v -> (step.m - v.state.m).takeIf { it >= 0 } }

/** Reports ahead on the route with their distance, nearest first; without one of those that only lie near it. */
fun troubles(events: List<LiveEvent>, route: List<LatLon>, fromM: Double): List<Pair<LiveEvent, Double>> {
    if (events.isEmpty()) return emptyList()
    val index = indexOf(route)
    return events.mapNotNull { e ->
        if (!index.covers(e.line, fromM)) null else e.line.firstNotNullOfOrNull { index.project(it, fromM, first = true) }?.let { e to it - fromM }
    }.sortedBy { it.second }
}

/**
 * [troubles] with their metres from the start of the route instead, so that a list of them stays right while one drives on.
 * Away from the screen's thread.
 */
suspend fun reportsAhead(s: GuideState): List<Pair<LiveEvent, Double>> = withContext(Dispatchers.Default) {
    val m = s.view?.state?.m ?: 0.0
    troubles(s.traffic, s.session.route.line, m).map { (e, far) -> e to m + far }
}
