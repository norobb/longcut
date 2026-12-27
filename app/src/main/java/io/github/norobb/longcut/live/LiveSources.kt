package io.github.norobb.longcut.live

import io.github.norobb.longcut.core.LatLon
import java.io.InputStream
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray

internal fun point(lat: Double?, lon: Double?): LatLon? =
    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) listOf(lat, lon) else null

internal fun instant(value: String?): Instant? =
    try { value?.let(OffsetDateTime::parse)?.toInstant() } catch (_: DateTimeParseException) { null }

private fun json(input: InputStream): JsonElement = Json.parseToJsonElement(input.readBytes().decodeToString())
private fun JsonElement?.obj() = this as? JsonObject
private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.number() = text()?.toDoubleOrNull()
private fun JsonElement?.first() = (this as? JsonArray)?.firstOrNull()

/** GeoJSON: erst Länge, dann Breite; ein einzelner Punkt oder eine Linie. */
private fun geoJson(geometry: JsonObject?): List<LatLon> {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
    val points = if (geometry["type"].text() == "Point") listOf(coordinates) else coordinates
    return points.mapNotNull { (it as? JsonArray)?.let { p -> point(p.getOrNull(1).number(), p.getOrNull(0).number()) } }
}

class AutobahnSource(
    private val roads: () -> List<String>,
    http: LiveHttp = defaultHttp,
    clock: () -> Instant = Instant::now,
) : HttpLiveSource("autobahn", BBox(47.2, 5.8, 55.1, 15.1), 4L shl 20, http, clock) {
    override fun urls(bbox: BBox) = roads().map { it.replace(" ", "") }
        .filter { it.matches(Regex("A[0-9]{1,3}")) }.distinct().take(6)
        .map { road ->
            listOf("warning", "roadworks", "closure").map { "https://verkehr.autobahn.de/o/autobahn/$road/services/$it" }
        }

    override fun parse(url: String, input: InputStream): List<LiveEvent> {
        val service = url.substringAfterLast('/')
        return (json(input).obj()?.get(service) as JsonArray).mapNotNull { item ->
            val o = item.obj() ?: return@mapNotNull null
            // Angekündigtes hat keinen maschinenlesbaren Beginn und darf noch nichts sperren.
            if (o["future"].text() == "true") return@mapNotNull null
            val line = geoJson(o["geometry"].obj()).ifEmpty {
                val c = o["coordinate"].obj()
                listOfNotNull(point(c?.get("lat").number(), c?.get("long").number()))
            }
            val closed = o["isBlocked"].text() == "true"
            val delay = o["delayTimeValue"].number()?.let { (it * 60).roundToInt() }
            val traffic = o["abnormalTrafficType"].text()
            val accident = (o["description"] as? JsonArray).orEmpty().any { it.text() == "- Unfall" }
            val kind = when {
                closed || service == "closure" -> LiveKind.Closure
                service == "roadworks" -> LiveKind.Works
                accident -> LiveKind.Accident
                traffic in listOf("STATIONARY_TRAFFIC", "QUEUING_TRAFFIC", "SLOW_TRAFFIC") || (delay ?: 0) > 0 -> LiveKind.Jam
                else -> LiveKind.Hazard
            }
            LiveEvent(
                id = o["identifier"].text() ?: return@mapNotNull null,
                kind = kind,
                line = line.ifEmpty { return@mapNotNull null },
                from = instant(o["startTimestamp"].text()),
                delayS = delay,
                closed = kind == LiveKind.Closure,
                road = o["title"].text()?.substringBefore('|')?.trim(),
                text = o["subtitle"].text()?.trim(),
                source = id,
            )
        }
    }
}

class NycSpeedSource(http: LiveHttp = defaultHttp, clock: () -> Instant = Instant::now) :
    HttpLiveSource("nyc", BBox(40.4, -74.3, 40.95, -73.65), 4L shl 20, http, clock) {
    override fun urls(bbox: BBox) =
        listOf(listOf("https://data.cityofnewyork.us/resource/i4gi-tjb9.json?\$where=status%3D%270%27&\$limit=5000"))

    override fun current(event: LiveEvent, now: Instant) =
        event.updated != null && Duration.between(event.updated, now).abs() < Duration.ofMinutes(30)

    override fun parse(url: String, input: InputStream): List<LiveEvent> = json(input).jsonArray.mapNotNull { item ->
        val o = item.obj() ?: return@mapNotNull null
        if (o["status"].text() != "0") return@mapNotNull null
        // shortcut: der Feed kennt kein freies Tempo; gilt als Stau unter 10 mph, Verlust gegen 25 mph gerechnet.
        val speed = o["speed"].number() ?: return@mapNotNull null
        if (speed >= 10) return@mapNotNull null
        val updated = try {
            LocalDateTime.parse(o["data_as_of"].text() ?: return@mapNotNull null)
                .atZone(ZoneId.of("America/New_York")).toInstant()
        } catch (_: DateTimeParseException) {
            return@mapNotNull null
        }
        LiveEvent(
            id = o["id"].text() ?: return@mapNotNull null,
            kind = LiveKind.Jam,
            line = linkPoints(o["link_points"].text().orEmpty()).ifEmpty { return@mapNotNull null },
            delayS = o["travel_time"].number()?.let { (it * (1 - speed / 25)).roundToInt() },
            road = o["link_name"].text(),
            source = id,
            updated = updated,
        )
    }

    /** Lange Linien sind im Feed mitten in der Zahl abgeschnitten; ab dem ersten Sprung ist Schluss. */
    private fun linkPoints(value: String): List<LatLon> {
        val line = mutableListOf<LatLon>()
        for (token in value.trim().split(Regex("\\s+"))) {
            val parts = token.split(",")
            val next = point(parts[0].toDoubleOrNull(), parts.getOrNull(1)?.toDoubleOrNull()) ?: break
            val last = line.lastOrNull()
            if (last != null && (abs(last[0] - next[0]) > 0.05 || abs(last[1] - next[1]) > 0.05)) break
            line += next
        }
        return line
    }
}

/** Schlüssel des Nutzers; er steht nur im Kopf der Anfrage. TomTom lehnt Ausschnitte über 10 000 km² ab. */
class TomTomSource(private val apiKey: () -> String, http: LiveHttp = defaultHttp, clock: () -> Instant = Instant::now) :
    HttpLiveSource("tomtom", null, 4L shl 20, http, clock) {
    override fun urls(bbox: BBox) = listOf(
        listOf(
            "https://api.tomtom.com/maps/orbis/traffic/incidents/details?apiVersion=2" +
                "&bbox=${bbox.west},${bbox.south},${bbox.east},${bbox.north}&timeValidity=present",
        ),
    )

    override fun requestHeaders() = mapOf(
        "TomTom-Api-Key" to apiKey(),
        "TomTom-Api-Version" to "2",
        "Attributes" to "incidents(type,geometry(type,coordinates),properties(id,iconCategory,startTime,endTime," +
            "delayInSeconds,roadNumbers,events(description)))",
    )

    override suspend fun fetch(bbox: BBox): FetchResult =
        if (apiKey().isBlank()) FetchResult.Failure(SourceFailure.MissingKey) else super.fetch(bbox)

    override fun parse(url: String, input: InputStream): List<LiveEvent> =
        (json(input).obj()?.get("incidents") as JsonArray).mapNotNull { item ->
            val o = item.obj() ?: return@mapNotNull null
            val p = o["properties"].obj() ?: return@mapNotNull null
            val category = p["iconCategory"].text()
            LiveEvent(
                id = p["id"].text() ?: return@mapNotNull null,
                kind = when (category) {
                    "jam" -> LiveKind.Jam
                    "roadWorks" -> LiveKind.Works
                    "roadClosed" -> LiveKind.Closure
                    "accident" -> LiveKind.Accident
                    else -> LiveKind.Hazard
                },
                line = geoJson(o["geometry"].obj()).ifEmpty { return@mapNotNull null },
                from = instant(p["startTime"].text()),
                until = instant(p["endTime"].text()),
                delayS = p["delayInSeconds"].number()?.roundToInt(),
                closed = category == "roadClosed",
                road = p["roadNumbers"].first().text(),
                text = p["events"].first().obj()?.get("description").text(),
                source = id,
            )
        }
}

class DgtSource(http: LiveHttp = defaultHttp, clock: () -> Instant = Instant::now) :
    HttpLiveSource("dgt", BBox(27.6, -18.2, 43.9, 4.4), 16L shl 20, http, clock) {
    override fun urls(bbox: BBox) =
        listOf(listOf("https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v37.xml"))

    override fun parse(url: String, input: InputStream) = parseDatex(input, id)
}

class NdwSource(http: LiveHttp = defaultHttp, clock: () -> Instant = Instant::now) :
    HttpLiveSource("ndw", BBox(50.7, 3.3, 53.7, 7.3), 16L shl 20, http, clock) {
    override fun urls(bbox: BBox) = listOf(listOf("https://opendata.ndw.nu/actueel_beeld.xml.gz"))

    override fun parse(url: String, input: InputStream) = parseDatex(input, id)
}

/**
 * Catalonia's roads belong to the Servei Català de Trànsit; the Spanish feed leaves them out. Every report is a single
 * point. Reuse with credit under the Generalitat's open data terms.
 */
class SctSource(http: LiveHttp = defaultHttp, clock: () -> Instant = Instant::now) :
    HttpLiveSource("sct", BBox(40.5, 0.1, 42.9, 3.4), 4L shl 20, http, clock) {
    override fun urls(bbox: BBox) = listOf(listOf("https://www.gencat.cat/transit/opendata/incidenciesGML.xml"))

    override fun parse(url: String, input: InputStream): List<LiveEvent> = parseSct(input, id)
}

/** Events on France's national roads without a toll concession. Licence Ouverte 2.0. */
class BisonFuteSource(http: LiveHttp = defaultHttp, clock: () -> Instant = Instant::now) :
    HttpLiveSource("bison-fute", BBox(41.3, -5.2, 51.1, 9.6), 16L shl 20, http, clock) {
    override fun urls(bbox: BBox) =
        listOf(listOf("https://tipi.bison-fute.gouv.fr/bison-fute-ouvert/publicationsDIR/Evenementiel-DIR/grt/RRN/content.xml"))

    // Which side of the road a single point means is not said; it must not close the other one.
    override fun parse(url: String, input: InputStream) =
        parseDatex(input, id).map { if (it.closed && it.line.size == 1) it.copy(closed = false, kind = LiveKind.Hazard) else it }
}
