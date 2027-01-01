package io.github.norobb.longcut.core

import io.github.norobb.longcut.data.RoadCell
import io.github.norobb.longcut.data.RoadStore
import io.github.norobb.longcut.data.around
import io.github.norobb.longcut.data.widen
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.ui.place.offsetAt
import io.github.norobb.longcut.ui.place.zoneAt
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CoreError(val err: Err) : Exception(err.name)

val AppJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

/** What the core answers, read straight into its type: as a tree of elements first, three long routes would be there twice. */
@Serializable
private class Reply<T>(val ok: T? = null, val err: JsonElement? = null)

/** Alle Aufrufe an den Kern. Rechnet nie im Main-Thread und wirft [CoreError]. */
class Core(root: File) {
    private val raw: (ByteArray) -> ByteArray? = connect(root)

    suspend fun regions() = call("regions", NONE, ListSerializer(Meta.serializer()))
    suspend fun reload() = call("reload", NONE, ListSerializer(Meta.serializer()))
    suspend fun search(r: SearchReq) = call("search", { enc(SearchReq.serializer(), r) }, ListSerializer(Hit.serializer()))
    suspend fun places(r: PlacesReq) = call("places", { enc(PlacesReq.serializer(), r) }, ListSerializer(Place.serializer()))
    suspend fun place(r: PlaceReq) = call("place", { enc(PlaceReq.serializer(), r) }, Place.serializer().nullable)
    suspend fun hours(spec: String, time: Long, tzS: Int, country: String, at: LatLon) = call(
        "hours",
        { JsonObject(place(at) + mapOf("spec" to JsonPrimitive(spec), "time" to JsonPrimitive(time), "tz_s" to JsonPrimitive(tzS), "country" to JsonPrimitive(country))) },
        Status.serializer(),
    )
    suspend fun reverse(at: LatLon) = call("reverse", { place(at) }, Hit.serializer().nullable)
    suspend fun sun(at: LatLon, time: Long) = call("sun", { JsonObject(place(at) + ("time" to JsonPrimitive(time))) }, Sun.serializer())
    suspend fun navStart(route: Route, profile: Profile, state: NavState?) = call(
        "nav_start",
        {
            buildJsonObject {
                put("route", enc(Route.serializer(), route))
                put("profile", enc(Profile.serializer(), profile))
                state?.let { put("state", enc(NavState.serializer(), it)) }
            }
        },
        NavView.serializer().nullable,
    )
    suspend fun navFix(fix: Fix) = call("nav_fix", { enc(Fix.serializer(), fix) }, NavView.serializer())
    suspend fun navStop() { call("nav_stop", NONE, JsonElement.serializer().nullable) }

    /** [progress] is told how far the loading of roads is, 0 to 1, and [COMPUTING] while the core works on them. */
    /** [along]: a known way toward [RouteReq.to]; from the net its roads are loaded too, not only those near the straight line. */
    suspend fun route(r: RouteReq, online: Boolean = false, country: String = "", along: List<LatLon> = emptyList(), progress: (Float) -> Unit = {}) =
        plan("route", { enc(RouteReq.serializer(), r.copy(tzS = regions().zoneAt(r.from).offsetAt(r.time))) }, online, listOf(r.from) + r.via + listOf(r.to), r.profile, country, along = along, progress = progress)

    /**
     * How many seconds longer the way gets with a stop at each point, null where none leads there and back. Where no region
     * knows the way, the roads of the trip answer or, with [online], those loaded around this piece alone.
     */
    suspend fun detours(r: DetoursReq, online: Boolean, country: String): List<Double?> = withContext(Dispatchers.Default) {
        val params = enc(DetoursReq.serializer(), r.copy(tzS = regions().zoneAt(r.line.first()).offsetAt(r.time)))
        try {
            return@withContext call("detours", { params }, EXTRA)
        } catch (e: CoreError) {
            if (e.err != Err.OUTSIDE_REGION) throw e
        }
        val req = request("detours", params)
        fun ask(handle: Long) = decode(Native.call(handle, req) ?: throw CoreError(Err.INTERNAL), EXTRA)
        // A trip being planned may hold the lock for long.
        withTimeoutOrNull(ROADS_MS) {
            lock.withLock {
                if (transient == 0L) return@withLock null
                try { ask(transient) } catch (e: CoreError) { if (e.err != Err.OUTSIDE_REGION) throw e else null }
            }
        }?.let { return@withContext it }
        if (!online) throw CoreError(Err.OUTSIDE_REGION)
        // shortcut: without the hours of gates and parks, the figure would wait for another service; load them once walkers miss it.
        val packet = try {
            withTimeoutOrNull(ROADS_MS) { roads.packet(RoadCell.beside(r.line, DETOUR_M), r.profile, country) }
        } catch (_: IOException) {
            null
        } ?: throw CoreError(Err.ROADS)
        // On its own and closed again: the trip's roads stay for the next question about it.
        val handle = open(packet)
        try { ask(handle) } finally { Native.close(handle) }
    }

    /** Kennt die Bibliothek das noch nicht, ist es ein [CoreError]. */
    suspend fun cameras(r: CameraReq) = call("cameras", { enc(CameraReq.serializer(), r) }, ListSerializer(Camera.serializer()))
    suspend fun round(r: RoundReq, online: Boolean = false, country: String = "", progress: (Float) -> Unit = {}): Routes {
        val speed = when (r.profile) { Profile.FOOT -> 0.48; Profile.BIKE, Profile.SCOOTER -> 1.15; Profile.CAR -> 2.2 }
        return plan("round", { enc(RoundReq.serializer(), r.copy(tzS = regions().zoneAt(r.from).offsetAt(r.time))) }, online, listOf(r.from), r.profile, country, r.durS * speed, progress = progress)
    }

    private val roads = RoadStore()
    private val lock = Mutex()
    private val guiding = Mutex()
    /** Checksum of the roads in [transient]; they themselves are up to a hundred megabytes. */
    private var previous: ByteArray? = null
    private var transient = 0L
    /** The trip whose way over land [transient] holds: asked again (traffic, a wish) it answers without loading anew. */
    private var guidedFor: Triple<List<LatLon>, Profile, String>? = null

    /** Frees the graph of a long way once nobody will ask about it again: it takes hundreds of megabytes. */
    suspend fun release() = withContext(NonCancellable + Dispatchers.Default) { lock.withLock { if (guidedFor != null) drop() } }

    suspend fun warm(at: LatLon) {
        try {
            withContext(Dispatchers.Default) { roads.cell(RoadCell.containing(at)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Speculative. The actual trip can retry if the connection recovers.
        }
    }

    private suspend fun plan(
        method: String, params: suspend () -> JsonElement, online: Boolean, points: List<LatLon>, profile: Profile, country: String, radius: Double? = null,
        along: List<LatLon> = emptyList(), progress: (Float) -> Unit = {},
    ): Routes = withContext(Dispatchers.Default) {
        val req = request(method, params())
        try {
            return@withContext decode(raw(req) ?: throw CoreError(Err.INTERNAL), Routes.serializer())
        } catch (e: CoreError) {
            if (!online || e.err != Err.OUTSIDE_REGION) throw e
        }
        // A second attempt must not take the bar back.
        var top = 0f
        val report = { share: Float ->
            if (share >= 0) top = maxOf(top, share)
            progress(if (share < 0) COMPUTING else top)
        }
        try {
            lock.withLock {
                if (guidedFor == Triple(points, profile, country)) {
                    report(COMPUTING)
                    try {
                        return@withContext routes(transient, req)
                    } catch (e: CoreError) {
                        if (e.err != Err.NO_ROUTE) throw e // A closure on the way: load anew, wider where needed.
                    }
                }
            }
            // Past a few hundred kilometres a straight strip runs into sea or mountains: look for the way over land first.
            if (radius != null || points.zipWithNext(::meters).sum() < GUIDED_FROM_M) {
                for (wide in listOf(false, true)) {
                    currentCoroutineContext().ensureActive()
                    try {
                        var ids = RoadCell.corridor(points, radius, wide, profile)
                        if (along.size > 1) ids = (ids + RoadCell.beside(along, ALONG_M)).distinct().sortedWith(compareBy({ it.y }, { it.x }))
                        // A broad strip with every small road outgrows a phone: the way over land keeps only the big ones far off.
                        if (radius == null && ids.size > THIN_FROM) break
                        var packet = roads.packet(ids, profile, country, progress = { report(it * 0.95f) }, hoursNear = points.map(RoadCell::containing))
                        val sum = MessageDigest.getInstance("SHA-256").digest(packet)
                        report(COMPUTING)
                        // Never swap the graph under another caller. Navigation keeps its own installed engine.
                        return@withContext lock.withLock {
                            currentCoroutineContext().ensureActive()
                            if (!sum.contentEquals(previous)) {
                                drop()
                                transient = open(packet)
                                previous = sum
                            }
                            packet = byteArrayOf() // The core has its own copy, and working on it takes long.
                            currentCoroutineContext().ensureActive()
                            routes(transient, req)
                        }
                    } catch (e: CoreError) {
                        // No strip will do: a coast or a range lies between. Loops stay strips.
                        if (radius == null && (e.err == Err.TOO_FAR || wide && e.err == Err.NO_ROUTE)) break
                        if (wide || e.err !in listOf(Err.NO_ROUTE, Err.NO_WAY_START, Err.NO_WAY_END)) throw e
                    }
                }
            }
            guided(points, profile, country, req, report)
        } catch (e: CoreError) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw CoreError(Err.ROADS)
        } catch (_: OutOfMemoryError) {
            previous = null
            throw CoreError(Err.TOO_FAR)
        }
    }

    private fun drop() {
        if (transient != 0L) Native.close(transient)
        transient = 0L
        previous = null
        guidedFor = null
    }

    private fun open(packet: ByteArray) = Native.openCells(packet).also { if (it == 0L) throw CoreError(Err.ROADS) }

    private fun routes(handle: Long, req: ByteArray): Routes {
        val result = decode(Native.call(handle, req) ?: throw CoreError(Err.INTERNAL), Routes.serializer())
        if (result.routes.isEmpty()) throw CoreError(Err.NO_ROUTE)
        return result
    }

    /**
     * Along a rough way over land, see [RoadStore.guide]. Where the roads break, load more around that
     * place and try again. One at a time: each holds tens of megabytes of roads.
     */
    private suspend fun guided(
        points: List<LatLon>, profile: Profile, country: String, req: ByteArray, report: (Float) -> Unit,
    ): Routes = guiding.withLock guide@{
        lock.withLock { drop() }
        val legs = points.zipWithNext().mapIndexed { i, (a, b) -> roads.guide(a, b) { report(0.2f * (i + it) / (points.size - 1)) } }
        val wide = legs.map { way -> IntArray(way.size) { 2 } }
        // Around the stops, and later around each break, every way counts: a port is reached by small ones.
        val full = points.mapTo(mutableListOf()) { RoadCell.containing(it) }
        val have = HashMap<RoadCell, ByteArray>()
        // The best answer so far that had to leave out a stop.
        var partial: Routes? = null
        repeat(8) {
            currentCoroutineContext().ensureActive()
            val ids = around(legs, wide)
            // A short way fits whole.
            val thin = ids.size > THIN_FROM
            var packet = roads.packet(ids, profile, country, have, { report(0.2f + 0.75f * it) }, hoursNear = full) { id ->
                thin && full.none { maxOf(abs(it.x - id.x), abs(it.y - id.y)) <= 5 }
            }
            report(COMPUTING)
            val found = lock.withLock {
                currentCoroutineContext().ensureActive()
                val handle = open(packet)
                packet = byteArrayOf() // The core has its own copy, and working on it takes long.
                try {
                    val answer = try {
                        routes(handle, req)
                    } catch (e: CoreError) {
                        if (e.err != Err.NO_ROUTE) throw e
                        null
                    }
                    // A stop left out may lie behind a break too: load more there before giving up on it.
                    var more = false
                    if (answer == null || answer.skippedVia.isNotEmpty()) legs.forEachIndexed { i, way ->
                        val line = listOf(points[i]) + way.drop(1).dropLast(1).map { it.center } + listOf(points[i + 1])
                        val gap = request("gap", buildJsonObject {
                            put("profile", enc(Profile.serializer(), profile))
                            put("line", enc(ListSerializer(ListSerializer(Double.serializer())), line))
                        })
                        val (from, to) = decode(Native.call(handle, gap) ?: throw CoreError(Err.INTERNAL), ListSerializer(Int.serializer()))
                        // The line has two points even where the way has one section.
                        val (a, b) = minOf(from, way.lastIndex) to minOf(to, way.lastIndex)
                        if (widen(wide[i], a, b)) {
                            full += listOf(way[a], way[b])
                            more = true
                        }
                    }
                    when {
                        more -> {
                            partial = answer ?: partial
                            null
                        }
                        answer != null -> answer.also {
                            drop()
                            transient = handle
                            guidedFor = Triple(points, profile, country)
                        }
                        else -> partial ?: throw CoreError(Err.NO_ROUTE)
                    }
                } finally {
                    if (transient != handle) Native.close(handle)
                }
            }
            if (found != null) return@guide found
        }
        partial ?: throw CoreError(Err.NO_ROUTE)
    }

    /** The code for a link. */
    suspend fun share(r: ShareReq) = call("share", { enc(ShareReq.serializer(), r) }, Code.serializer()).code
    /** Throws for anything damaged, cut off or from a newer version. */
    suspend fun openShare(code: String) = call("open_share", { enc(Code.serializer(), Code(code)) }, SharedTrip.serializer())

    /** [p] is written down in here: a long route is megabytes, too much for the caller's thread. */
    private suspend fun <T> call(method: String, p: suspend () -> JsonElement, out: KSerializer<T>): T = withContext(Dispatchers.Default) {
        val req = request(method, p())
        decode(raw(req) ?: throw CoreError(Err.INTERNAL), out)
    }

    companion object {
        /** As progress: the roads are there, the core works and cannot say how far it is. */
        const val COMPUTING = -1f

        /** So long a list waits for roads before it does without the time of a detour. */
        private const val ROADS_MS = 4_000L
        /** Roads loaded to each side of a way to measure detours from it. */
        private const val DETOUR_M = 2_000.0
        /** And along a way that is led back to. */
        private const val ALONG_M = 1_400.0
        private val EXTRA = ListSerializer(Double.serializer().nullable)

        /** Straight-line metres from which a trip is planned over land right away. */
        private const val GUIDED_FROM_M = 400_000.0
        /** Sections from which only the bigger roads are kept far from the stops. */
        private const val THIN_FROM = 1200

        private fun request(method: String, p: JsonElement) = buildJsonObject { put("m", method); put("p", p) }.toString().encodeToByteArray()
        private val NONE: suspend () -> JsonElement = { JsonObject(emptyMap()) }
        private fun place(at: LatLon) = buildJsonObject { put("at", enc(ListSerializer(kotlinx.serialization.serializer<Double>()), at)) }
        private fun <T> enc(s: KSerializer<T>, v: T) = AppJson.encodeToJsonElement(s, v)

        /** Was sich nicht lesen lässt, etwa ein neuer Wert aus einem neueren Kern, ist ein [CoreError] und kein Absturz. */
        fun <T> decode(bytes: ByteArray, out: KSerializer<T>): T = try {
            val reply = AppJson.decodeFromString(Reply.serializer(out), bytes.decodeToString())
            reply.err?.let { e ->
                throw CoreError(runCatching { AppJson.decodeFromJsonElement(Err.serializer(), e) }.getOrDefault(Err.INTERNAL))
            }
            if (reply.ok == null && !out.descriptor.isNullable) throw CoreError(Err.INTERNAL)
            @Suppress("UNCHECKED_CAST")
            reply.ok as T
        } catch (e: CoreError) {
            throw e
        } catch (e: RuntimeException) {
            throw CoreError(Err.INTERNAL)
        }

        private fun connect(root: File): (ByteArray) -> ByteArray? {
            val h = Native.open(root.path)
            return { req -> Native.call(h, req) }
        }
    }
}
