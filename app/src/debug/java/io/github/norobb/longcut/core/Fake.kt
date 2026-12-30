package io.github.norobb.longcut.core

import io.github.norobb.longcut.map.pointAt
import io.github.norobb.longcut.map.running
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.*

/** Attrappe mit festen Beispielrouten, solange keine Regionsdaten vorliegen; Führung und Sonne rechnet der echte Kern. */
class Fake(private val root: File, private val native: (ByteArray) -> ByteArray?) : (ByteArray) -> ByteArray? {

    override fun invoke(req: ByteArray): ByteArray? {
        val o = AppJson.parseToJsonElement(req.decodeToString()).jsonObject
        val p = o.getValue("p").jsonObject
        val ok: JsonElement = when (o.getValue("m").jsonPrimitive.content) {
            "regions", "reload" -> enc(ListSerializer(Meta.serializer()), METAS.filter { File(root, it.id).isDirectory })
            "route" -> {
                Thread.sleep(900)
                val r = AppJson.decodeFromJsonElement(RouteReq.serializer(), p)
                if (dist(r.from, r.to) < 30) return """{"err":"too_close"}""".encodeToByteArray()
                if (dist(r.from, r.to) > 40_000) return """{"err":"too_far"}""".encodeToByteArray()
                val all = listOf("scenic", "balanced", "direct").map(ROUTES::getValue)
                enc(Routes.serializer(), Routes(all.filter { r.only == null || it.kind == r.only }, 0.01, 900.0, "denia"))
            }
            "round" -> { Thread.sleep(900); enc(Routes.serializer(), Routes(listOf(ROUTES.getValue("round")), 0.02, 900.0, "denia")) }
            "search" -> {
                val r = AppJson.decodeFromJsonElement(SearchReq.serializer(), p)
                enc(ListSerializer(Hit.serializer()), HITS.filter { r.q.lowercase() in it.name.lowercase() || it.kind == r.q.lowercase() }.map { h -> h.copy(distM = r.near?.let { dist(it, h.at) }) })
            }
            "places" -> {
                val r = AppJson.decodeFromJsonElement(PlacesReq.serializer(), p)
                val near = PLACES.map { it.copy(distM = dist(r.at, it.at)) }.sortedBy { it.distM }
                enc(ListSerializer(Place.serializer()), near.filter { (r.cat.isEmpty() || r.cat == it.kind || r.cat == it.sub) && (r.openAt == null || it.open == Open.OPEN) }.take(r.limit))
            }
            "place" -> {
                val r = AppJson.decodeFromJsonElement(PlaceReq.serializer(), p)
                enc(Place.serializer().nullable, PLACES.firstOrNull { it.id == r.id })
            }
            "reverse" -> enc(Hit.serializer(), HITS.minBy { dist(it.at, p.getValue("at").jsonArray.map { x -> x.jsonPrimitive.double }) })
            // Zwei feste Anlagen auf der Route, damit Warnung und Karte etwas zu zeigen haben.
            "cameras" -> {
                val line = AppJson.decodeFromJsonElement(CameraReq.serializer(), p).route?.line ?: ROUTES.getValue("direct").line
                val at = running(line)
                enc(ListSerializer(Camera.serializer()), listOf(700.0, 1500.0).filter { it < (at.lastOrNull() ?: 0.0) }.map { Camera(pointAt(line, at, it), 30, m = it) })
            }
            else -> return native(req)
        }
        return buildJsonObject { put("ok", ok) }.toString().encodeToByteArray()
    }

    companion object {
        private fun <T> enc(s: kotlinx.serialization.KSerializer<T>, v: T) = AppJson.encodeToJsonElement(s, v)
        private fun dist(a: LatLon, b: LatLon) = hypot(a[0] - b[0], (a[1] - b[1]) * cos(Math.toRadians(a[0]))) * 111_195

        val METAS = listOf(
            Meta("denia", "Dénia", "ES", listOf(38.50, -0.30, 39.02, 0.26), "2026-12-24", listOf("© OpenStreetMap contributors")),
            Meta("hamburg", "Hamburg", "DE", listOf(53.36, 9.55, 53.80, 10.42), "2026-12-24", listOf("© OpenStreetMap contributors")),
        )
        val ROUTES: Map<String, Route> by lazy {
            val s = Fake::class.java.classLoader!!.getResource("fake/routes.json")!!.readText()
            AppJson.decodeFromString(MapSerializer(String.serializer(), Route.serializer()), s)
        }
        /** Offen-Stand fest, die Attrappe rechnet keine Zeiten. */
        val PLACES = listOf(
            Place("denia:1", "Mercat Municipal", "supermarket", "shop=supermarket", "Dénia", listOf(38.8401, 0.1052), addr = "Carrer Magallanes 8", openingHours = "Mo-Sa 08:00-14:00", phone = "+34 965 78 00 00", website = "https://example.org/mercat", wheelchair = "yes", open = Open.OPEN, next = "2026-12-28T14:00"),
            Place("denia:2", "Forn de la Mar", "bakery", "shop=bakery", "Dénia", listOf(38.8412, 0.1090), openingHours = "Mo-Su 07:00-20:00", open = Open.CLOSED, next = "2026-12-29T07:00"),
            Place("denia:3", "Farmacia Marqués de Campo", "pharmacy", "amenity=pharmacy", "Dénia", listOf(38.8418, 0.1070), openingHours = "Mo-Fr 09:00-14:00; week 1-52 \"guardia\"", open = Open.UNKNOWN),
            Place("denia:4", "", "drinking_water", "amenity=drinking_water", "Dénia", listOf(38.8428, 0.1081), open = Open.UNKNOWN),
        )
        val HITS = listOf(
            Hit("Platja de la Marineta Cassiana", "Dénia", "beach", listOf(38.8335, 0.1185)),
            Hit("Castell de Dénia", "Dénia", "historic", listOf(38.8436, 0.1108)),
            Hit("Estació de Dénia", "Dénia", "station", listOf(38.8420, 0.1036)),
            Hit("Carrer del Marqués de Campo", "Dénia", "street", listOf(38.8415, 0.1085)),
            Hit("Mercat Municipal", "Dénia", "shop", listOf(38.8401, 0.1052)),
            Hit("Cova Tallada", "Xàbia", "attraction", listOf(38.8180, 0.1660)),
            Hit("Planten un Blomen", "Hamburg", "park", listOf(53.5608, 9.9830)),
        )
    }
}
