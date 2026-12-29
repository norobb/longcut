package io.github.norobb.longcut.core

import io.github.norobb.longcut.data.RoadCell
import io.github.norobb.longcut.data.RoadStore
import io.github.norobb.longcut.ui.place.offsetAt
import io.github.norobb.longcut.ui.place.zoneAt
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CoreError(val err: Err) : Exception(err.name)

val AppJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

/** Alle Aufrufe an den Kern. Rechnet nie im Main-Thread und wirft [CoreError]. */
class Core(root: File) {
    private val raw: (ByteArray) -> ByteArray? = connect(root)

    suspend fun regions() = call("regions", NONE, ListSerializer(Meta.serializer()))
    suspend fun reload() = call("reload", NONE, ListSerializer(Meta.serializer()))
    suspend fun search(r: SearchReq) = call("search", enc(SearchReq.serializer(), r), ListSerializer(Hit.serializer()))
    suspend fun places(r: PlacesReq) = call("places", enc(PlacesReq.serializer(), r), ListSerializer(Place.serializer()))
    suspend fun place(r: PlaceReq) = call("place", enc(PlaceReq.serializer(), r), Place.serializer().nullable)
    suspend fun reverse(at: LatLon) = call("reverse", place(at), Hit.serializer().nullable)
    suspend fun sun(at: LatLon, time: Long) = call("sun", JsonObject(place(at) + ("time" to JsonPrimitive(time))), Sun.serializer())
    suspend fun navStart(route: Route, profile: Profile, state: NavState?) = call(
        "nav_start",
        buildJsonObject {
            put("route", enc(Route.serializer(), route))
            put("profile", enc(Profile.serializer(), profile))
            state?.let { put("state", enc(NavState.serializer(), it)) }
        },
        NavView.serializer().nullable,
    )
    suspend fun navFix(fix: Fix) = call("nav_fix", enc(Fix.serializer(), fix), NavView.serializer())
    suspend fun navStop() { call("nav_stop", NONE, JsonElement.serializer().nullable) }

    suspend fun route(r: RouteReq, online: Boolean = false, country: String = "") =
        plan("route", enc(RouteReq.serializer(), r.copy(tzS = regions().zoneAt(r.from).offsetAt(r.time))), online, listOf(r.from) + r.via + listOf(r.to), r.profile, country)
    /** Kennt die Bibliothek das noch nicht, ist es ein [CoreError]. */
    suspend fun cameras(r: CameraReq) = call("cameras", enc(CameraReq.serializer(), r), ListSerializer(Camera.serializer()))
    suspend fun round(r: RoundReq, online: Boolean = false, country: String = ""): Routes {
        val speed = when (r.profile) { Profile.FOOT -> 0.48; Profile.BIKE, Profile.SCOOTER -> 1.15; Profile.CAR -> 2.2 }
        return plan("round", enc(RoundReq.serializer(), r.copy(tzS = regions().zoneAt(r.from).offsetAt(r.time))), online, listOf(r.from), r.profile, country, r.durS * speed)
    }

    private val roads = RoadStore()
    private val lock = Mutex()
    private var previous: ByteArray? = null
    private var transient = 0L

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
        method: String, params: JsonElement, online: Boolean, points: List<LatLon>, profile: Profile, country: String, radius: Double? = null,
    ): Routes = withContext(Dispatchers.Default) {
        try {
            return@withContext call(method, params, Routes.serializer())
        } catch (e: CoreError) {
            if (!online || e.err != Err.OUTSIDE_REGION) throw e
        }
        val req = request(method, params)
        for (wide in listOf(false, true)) {
            currentCoroutineContext().ensureActive()
            val ids = RoadCell.corridor(points, radius, wide)
            try {
                val packet = roads.packet(ids, profile, country)
                // Never swap the graph under another caller. Navigation keeps its own installed engine.
                val bytes = lock.withLock {
                    currentCoroutineContext().ensureActive()
                    if (!packet.contentEquals(previous)) {
                        if (transient != 0L) Native.close(transient)
                        previous = null
                        transient = Native.openCells(packet)
                        if (transient == 0L) throw CoreError(Err.ROADS)
                        previous = packet
                    }
                    currentCoroutineContext().ensureActive()
                    Native.call(transient, req) ?: throw CoreError(Err.INTERNAL)
                }
                val result = decode(bytes, Routes.serializer())
                if (result.routes.isEmpty()) throw CoreError(Err.NO_ROUTE)
                return@withContext result
            } catch (e: CoreError) {
                if (wide || e.err !in listOf(Err.NO_ROUTE, Err.NO_WAY_START, Err.NO_WAY_END)) throw e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw CoreError(Err.ROADS)
            }
        }
        throw CoreError(Err.NO_ROUTE)
    }

    /** The code for a link. */
    suspend fun share(r: ShareReq) = withContext(Dispatchers.Default) { call("share", enc(ShareReq.serializer(), r), Code.serializer()).code }
    /** Throws for anything damaged, cut off or from a newer version. */
    suspend fun openShare(code: String) = call("open_share", enc(Code.serializer(), Code(code)), SharedTrip.serializer())

    private suspend fun <T> call(method: String, p: JsonElement, out: KSerializer<T>): T = withContext(Dispatchers.Default) {
        val req = request(method, p)
        decode(raw(req) ?: throw CoreError(Err.INTERNAL), out)
    }

    companion object {
        private fun request(method: String, p: JsonElement) = buildJsonObject { put("m", method); put("p", p) }.toString().encodeToByteArray()
        private val NONE = JsonObject(emptyMap())
        private fun place(at: LatLon) = buildJsonObject { put("at", enc(ListSerializer(kotlinx.serialization.serializer<Double>()), at)) }
        private fun <T> enc(s: KSerializer<T>, v: T) = AppJson.encodeToJsonElement(s, v)

        /** Was sich nicht lesen lässt, etwa ein neuer Wert aus einem neueren Kern, ist ein [CoreError] und kein Absturz. */
        fun <T> decode(bytes: ByteArray, out: KSerializer<T>): T = try {
            val o = AppJson.parseToJsonElement(bytes.decodeToString()) as JsonObject
            o["err"]?.let { e ->
                throw CoreError(runCatching { AppJson.decodeFromJsonElement(Err.serializer(), e) }.getOrDefault(Err.INTERNAL))
            }
            AppJson.decodeFromJsonElement(out, o.getValue("ok"))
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
