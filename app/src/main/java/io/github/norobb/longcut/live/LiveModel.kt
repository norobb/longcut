package io.github.norobb.longcut.live

import io.github.norobb.longcut.core.LatLon
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class LiveKind { Jam, Works, Closure, Accident, Hazard }

data class LiveEvent(
    val id: String,
    val kind: LiveKind,
    val line: List<LatLon>,
    val from: Instant? = null,
    val until: Instant? = null,
    val delayS: Int? = null,
    val closed: Boolean = false,
    val road: String? = null,
    val text: String? = null,
    val source: String,
    val updated: Instant? = null,
)

data class BBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    init {
        require(south in -90.0..90.0 && north in -90.0..90.0 && west in -180.0..180.0 && east in -180.0..180.0)
        require(south <= north && west <= east)
    }

    /** Nach außen auf 0,1 Grad; genauer verlässt der Ausschnitt das Gerät nicht. */
    fun rounded() = BBox(floor(south * 10) / 10, floor(west * 10) / 10, ceil(north * 10) / 10, ceil(east * 10) / 10)

    fun intersects(other: BBox) = south <= other.north && north >= other.south && west <= other.east && east >= other.west

    /** Über das umschließende Rechteck, damit auch Linien zählen, die nur hindurchlaufen. */
    fun touches(line: List<LatLon>) = line.isNotEmpty() && intersects(
        BBox(line.minOf { it[0] }, line.minOf { it[1] }, line.maxOf { it[0] }, line.maxOf { it[1] }),
    )
}

sealed interface FetchResult {
    data class Data(val events: List<LiveEvent>, val at: Instant) : FetchResult
    data class Failure(val reason: SourceFailure) : FetchResult
}

enum class SourceFailure { Network, Http, TooLarge, Invalid, Timeout, MissingKey }

interface LiveSource {
    val id: String
    fun covers(bbox: BBox): Boolean
    suspend fun fetch(bbox: BBox): FetchResult
}

data class SourceState(val updated: Instant? = null, val failure: SourceFailure? = null)
data class LiveState(val events: List<LiveEvent> = emptyList(), val sources: Map<String, SourceState> = emptyMap())

/** Die Reihenfolge der Quellen ist ihr Rang: bei Doppelten bleibt die Meldung der früheren. */
class LiveRepository(private val sources: List<LiveSource>) {
    private val mutable = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = mutable.asStateFlow()
    private val lock = Mutex()

    suspend fun refresh(bbox: BBox): Unit = withContext(Dispatchers.Default) { lock.withLock { load(bbox) } }

    private suspend fun load(bbox: BBox) {
        val before = mutable.value
        val results = coroutineScope {
            sources.filter { it.covers(bbox) }.map { async { it to it.fetch(bbox) } }.awaitAll()
        }
        val events = mutableListOf<LiveEvent>()
        val states = mutableMapOf<String, SourceState>()
        for ((source, result) in results) {
            val found = when (result) {
                is FetchResult.Data -> result.events.also { states[source.id] = SourceState(result.at) }
                // Lieber der alte Stand mit Fehlerhinweis als eine plötzlich freie Straße.
                is FetchResult.Failure -> {
                    states[source.id] = SourceState(before.sources[source.id]?.updated, result.reason)
                    before.events.filter { it.source == source.id && bbox.rounded().touches(it.line) }
                }
            }
            // Thousands of reports each: only those at about the same latitude can be the same place.
            val ids = events.mapTo(HashSet()) { it.source to it.id }
            val bands = events.groupBy(::band)
            events += found.filter { e -> e.source to e.id !in ids && (-1..1).none { d -> bands[band(e) + d].orEmpty().any { same(it, e) } } }
        }
        mutable.value = LiveState(events, states)
    }

    /** A bit wider than what counts as [near]. */
    private fun band(e: LiveEvent) = floor(e.line.first()[0] * 1000).toInt()

    private fun same(a: LiveEvent, b: LiveEvent): Boolean {
        if (a.source == b.source) return a.id == b.id
        return a.kind == b.kind && near(a.line.first(), b.line.first()) && near(a.line.last(), b.line.last())
    }

    private fun near(a: LatLon, b: LatLon): Boolean {
        val north = (a[0] - b[0]) * 111_000
        val east = (a[1] - b[1]) * 111_000 * cos(Math.toRadians(a[0]))
        return hypot(north, east) < 100
    }
}
