package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.PlaceReq
import io.github.norobb.longcut.core.SearchReq
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.ui.place.offsetAt
import io.github.norobb.longcut.core.AppJson
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Opening hours where no downloaded region has them, from OpenStreetMap through Overpass. It is only ever
 * asked for a box, never for the point or a name.
 */

private const val OVERPASS = "https://overpass-api.de/api/interpreter"
private val answers = ConcurrentHashMap<String, ByteArray>()

/** Blocking. Null if it cannot be had: then nothing is known, and nothing is claimed. */
private fun overpass(query: String): ByteArray? = answers[query] ?: runCatching {
    get(OVERPASS, 4 shl 20) { c ->
        c.requestMethod = "POST"
        c.doOutput = true
        c.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).encodeToByteArray()) }
    }
}.getOrNull()?.also {
    if (answers.size >= 20) answers.clear()
    answers[query] = it
}

/** Gates people walk through, and parks and cemeteries, as the packer takes them. */
private val CLOSABLE = listOf(
    """node["barrier"~"^(gate|sliding_gate|wicket_gate|kissing_gate|turnstile|full-height_turnstile|entrance)$"]""",
    """node[!"barrier"]["entrance"]""", """node[!"barrier"]["door"]""",
    """wr["leisure"~"^(park|garden|nature_reserve)$"]""", """wr["landuse"="cemetery"]""", """wr["amenity"="grave_yard"]""",
)

/** One box per half degree of sections. Far too many: only around [near]. Null if even that is too much. */
internal fun closableQuery(ids: List<RoadCell>, near: List<RoadCell>): String? {
    fun tiles(list: List<RoadCell>) = list.groupBy { it.x / 16 to it.y / 16 }.values
    var found = tiles(ids)
    if (found.size > 40) found = tiles(ids.filter { c -> near.any { abs(it.x - c.x) <= 5 && abs(it.y - c.y) <= 5 } })
    if (found.isEmpty() || found.size > 40) return null
    return found.joinToString("", "[out:json][timeout:10];(", ");out geom;") { tile ->
        val box = "(${tile.minOf { it.y } / 32.0 - 90},${tile.minOf { it.x } / 32.0 - 180},${(tile.maxOf { it.y } + 1) / 32.0 - 90},${(tile.maxOf { it.x } + 1) / 32.0 - 180})"
        CLOSABLE.joinToString("") { "$it[\"opening_hours\"]$box;" }
    }
}

/** The section of a cell packet that tells the core which gates and parks along [ids] close (cells/src/cells.rs). */
internal suspend fun hoursSection(ids: List<RoadCell>, near: List<RoadCell>): ByteArray = withContext(Dispatchers.IO) {
    val data = closableQuery(ids, near)?.let(::overpass) ?: return@withContext ByteArray(0)
    ByteBuffer.allocate(12 + data.size).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(-1).putInt(data.size).put(data).array()
}

/** A square of about 2 km around the place, its middle rounded to a few hundred metres. */
internal fun placesQuery(at: LatLon): String {
    val (lat, lon) = at.map { (it * 200).roundToInt() / 200.0 }
    return "[out:json][timeout:10];nwr[\"name\"][~\"^(opening_hours|website|contact:website)$\"~\".\"](${lat - 0.01},${lon - 0.015},${lat + 0.01},${lon + 0.015});out center tags;"
}

/** The very same name close by: a café or another branch must not speak for the place. */
private fun sameName(a: String, b: String): Boolean {
    fun words(s: String) = folded(s).split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() }.toSet()
    return words(a).let { it.isNotEmpty() && it == words(b) }
}

private const val SAME_M = 300

private fun parsed(bytes: ByteArray) = runCatching { AppJson.parseToJsonElement(bytes.decodeToString()) }.getOrNull()
private val JsonElement?.obj get() = this as? JsonObject
private val JsonElement?.list get() = (this as? JsonArray).orEmpty()
private val JsonElement?.text get() = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
private val JsonElement?.number get() = text?.toDoubleOrNull()

/** What OpenStreetMap says about a destination: its hours, or else at least where to look them up. */
internal data class Mapped(val spec: String?, val website: String?)

internal fun matching(to: Hit, answer: ByteArray): Mapped? {
    if (to.kind == "address" || to.kind == "street") return null
    return parsed(answer).obj?.get("elements").list.mapNotNull { e ->
        val tags = e.obj?.get("tags").obj ?: return@mapNotNull null
        if (!sameName(tags["name"].text.orEmpty(), to.name)) return@mapNotNull null
        val where = e.obj?.get("center").obj ?: e.obj ?: return@mapNotNull null
        val away = meters(to.at, listOf(where["lat"].number ?: return@mapNotNull null, where["lon"].number ?: return@mapNotNull null))
        val found = Mapped(tags["opening_hours"].text, tags["website"].text ?: tags["contact:website"].text)
        if (away < SAME_M) away to found else null
    }.minWithOrNull(compareBy({ it.second.spec == null }, { it.first }))?.second
}

private val DAYS = mapOf("Monday" to "Mo", "Tuesday" to "Tu", "Wednesday" to "We", "Thursday" to "Th", "Friday" to "Fr", "Saturday" to "Sa", "Sunday" to "Su", "PublicHolidays" to "PH")
private val JSON_LD = Regex("<script[^>]*type\\s*=\\s*[\"']?application/ld\\+json[\"']?[^>]*>(.*?)</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val CLOCK = Regex("\\d\\d:\\d\\d")
/** For hours that are there but cannot be taken at their word. */
private const val UNSURE = "?"

/** `openingHoursSpecification` of schema.org as `opening_hours`. Seasons and special days are not guessed at. */
private fun weekly(entries: List<JsonElement>): String {
    val days = linkedMapOf<String, MutableList<String>>()
    for (e in entries) {
        val o = e.obj ?: return UNSURE
        if ("validFrom" in o || "validThrough" in o) return UNSURE
        val opens = o["opens"].text?.take(5)?.takeIf(CLOCK::matches) ?: return UNSURE
        val closes = o["closes"].text?.take(5)?.takeIf(CLOCK::matches) ?: return UNSURE
        val on = o["dayOfWeek"].let { d -> if (d is JsonArray) d.mapNotNull { it.text } else listOfNotNull(d.text) }
        if (on.isEmpty()) return UNSURE
        for (day in on) {
            val spans = days.getOrPut(DAYS[day.substringAfterLast('/')] ?: return UNSURE) { mutableListOf() }
            // 00:00 to 00:00 is how a closed day is written.
            if (opens != "00:00" || closes != "00:00") spans += "$opens-${if (closes == "00:00" || closes == "23:59") "24:00" else closes}"
        }
    }
    if (days.isEmpty()) return UNSURE
    return days.entries.joinToString("; ") { (day, spans) -> "$day ${if (spans.isEmpty()) "off" else spans.joinToString(",")}" }
}

/** The hours a web page states about itself as schema.org data. Null unless it states exactly one set. */
internal fun schemaHours(html: String): String? {
    val found = mutableSetOf<String>()
    fun walk(e: JsonElement) {
        when (e) {
            is JsonArray -> e.forEach(::walk)
            is JsonObject -> {
                val spec = e["openingHoursSpecification"]
                val plain = e["openingHours"]
                if (spec != null) found += weekly(if (spec is JsonArray) spec else listOf(spec))
                else if (plain != null) (if (plain is JsonArray) plain.mapNotNull { it.text } else listOfNotNull(plain.text))
                    .filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { found += it.joinToString("; ") }
                e.values.forEach(::walk)
            }
            else -> {}
        }
    }
    JSON_LD.findAll(html).forEach { block -> runCatching { AppJson.parseToJsonElement(block.groupValues[1].trim()) }.getOrNull()?.let(::walk) }
    return found.singleOrNull()?.takeIf { it != UNSURE }
}

/** Over https only, and no bare addresses: a map tag is written by anyone. */
internal fun pageOf(website: String): String? {
    val url = website.substringBefore(';').trim().let { if (it.startsWith("http://")) "https://" + it.drop(7) else if ("://" in it) it else "https://$it" }
    val host = runCatching { URI(url).host }.getOrNull() ?: return null
    return url.takeIf { it.startsWith("https://") && '.' in host && host.any(Char::isLetter) }
}

private fun fromWebsite(website: String): String? =
    pageOf(website)?.let { url -> runCatching { get(url, 2 shl 20) }.getOrNull() }?.let { schemaHours(it.decodeToString()) }

/** TomTom's next seven days as dated rules; days without a range are closed. */
internal fun tomtomSpec(hours: JsonElement?): String? {
    fun time(o: JsonElement?): LocalDateTime? = o.obj?.let { t ->
        val date = t["date"].text ?: return null
        runCatching { LocalDate.parse(date).atTime(t["hour"].number?.toInt() ?: 0, t["minute"].number?.toInt() ?: 0) }.getOrNull()
    }
    val spans = hours.obj?.get("timeRanges").list.mapNotNull { r -> (time(r.obj?.get("startTime")) ?: return@mapNotNull null) to (time(r.obj?.get("endTime")) ?: return@mapNotNull null) }
    // An empty week is more likely missing data than a place shut for seven days.
    if (spans.isEmpty()) return null
    val first = spans.minOf { it.first }.toLocalDate()
    val month = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    return (0L until 7).map(first::plusDays).joinToString("; ") { day ->
        val start = day.atStartOfDay()
        val open = spans.mapNotNull { (from, to) ->
            // A range that started the day before and ends within the night belongs to that day.
            val a = maxOf(0L, Duration.between(start, from).toMinutes())
            val b = minOf(if (from.toLocalDate() == day) 48 * 60L else 24 * 60L, Duration.between(start, to).toMinutes())
            val spilled = from.toLocalDate() < day && Duration.between(from.toLocalDate().atStartOfDay(), to).toMinutes() <= 48 * 60
            if (b > a && a < 24 * 60 && !spilled) "%02d:%02d-%02d:%02d".format(Locale.ROOT, a / 60, a % 60, b / 60, b % 60) else null
        }
        "%s %02d %s".format(Locale.ROOT, month[day.monthValue - 1], day.dayOfMonth, if (open.isEmpty()) "off" else open.joinToString(","))
    }
}

/** The hours in an answer of TomTom's search: of the very same name close by. */
internal fun tomtomHours(to: Hit, answer: ByteArray): String? = parsed(answer).obj?.get("results").list.firstNotNullOfOrNull { r ->
    val o = r.obj ?: return@firstNotNullOfOrNull null
    val name = o["poi"].obj?.get("name").text.orEmpty()
    val lat = o["position"].obj?.get("lat").number ?: return@firstNotNullOfOrNull null
    val lon = o["position"].obj?.get("lon").number ?: return@firstNotNullOfOrNull null
    if (!sameName(name, to.name) || meters(to.at, listOf(lat, lon)) >= SAME_M) null else tomtomSpec(o["poi"].obj?.get("openingHours") ?: o["openingHours"])
}

/** The user's own key; TomTom wants it in the address, which is therefore never logged. The position is rounded. */
private fun fromTomtom(to: Hit, key: String): String? {
    val (lat, lon) = to.at.map { (it * 1000).roundToInt() / 1000.0 }
    val url = "https://api.tomtom.com/search/2/search/${URLEncoder.encode(to.name, "UTF-8").replace("+", "%20")}.json" +
        "?lat=$lat&lon=$lon&radius=500&idxSet=POI&limit=5&openingHours=nextSevenDays&key=${URLEncoder.encode(key, "UTF-8")}"
    return runCatching { get(url) }.getOrNull()?.let { tomtomHours(to, it) }
}

/** `opening_hours` of a destination, the country whose holidays count, and who says so. */
data class Hours(val spec: String, val country: String, val source: String = OSM)

const val OSM = "OpenStreetMap"
/** Guidance asks every minute; the sources are asked twice an hour, to spare them and the user's free allowance. */
private val known = ConcurrentHashMap<String, Pair<Long, Hours?>>()

/**
 * From the downloaded region the place lies in; outside all of them from OpenStreetMap. Where that has no hours,
 * from the place's own [website] and, with the user's [tomtom] key, from TomTom. Nothing but the region if not [online].
 */
suspend fun hoursOf(core: Core, to: Hit, regions: List<Meta>, online: Boolean, tomtom: String = "", website: String = ""): Hours? {
    val key = "${to.name}|${to.at}|$online|${tomtom.isNotEmpty()}|$website"
    val now = System.currentTimeMillis()
    known[key]?.let { (at, hours) -> if (now - at < 30 * 60_000) return hours }
    val found = lookUp(core, to, regions, online, tomtom, website)
    if (known.size >= 50) known.clear()
    known[key] = now to found
    return found
}

private suspend fun lookUp(core: Core, to: Hit, regions: List<Meta>, online: Boolean, tomtom: String, website: String): Hours? {
    val here = regions.filter { it.contains(to.at) }
    var country = to.countryCode.orEmpty().uppercase()
    var page = website
    if (here.isNotEmpty()) try {
        // Saved places and wishes come without an id: it is looked up again by name.
        val id = to.id ?: core.search(SearchReq(to.name, to.at, 5)).firstOrNull { it.id != null && meters(it.at, to.at) < 150 }?.id
        val place = id?.let { core.place(PlaceReq(it)) }
        if (place != null) {
            country = here.firstOrNull { it.id == id.substringBeforeLast(':') }?.country.orEmpty()
            if (place.openingHours.isNotEmpty()) return Hours(place.openingHours, country)
            page = place.website.ifEmpty { page }
        }
    } catch (_: CoreError) {
    }
    if (!online) return null
    return withContext(Dispatchers.IO) {
        if (here.isEmpty()) overpass(placesQuery(to.at))?.let { matching(to, it) }?.let { m ->
            m.spec?.let { return@withContext Hours(it, country) }
            page = m.website.orEmpty().ifEmpty { page }
        }
        // Without a name nobody can be asked about it.
        if (to.kind == "address" || to.kind == "street") return@withContext null
        fromWebsite(page)?.let { return@withContext Hours(it, country, URI(pageOf(page)!!).host) }
        if (tomtom.isEmpty()) null else fromTomtom(to, tomtom)?.let { Hours(it, country, "TomTom") }
    }
}

private const val SOON_S = 30 * 60

/** A destination that is [shut] on arrival, or shuts within half an hour of it. [next]: local time of that change, may be empty. */
data class Closing(val shut: Boolean, val next: String)

internal fun closing(open: Open, next: String?, arrival: Long, zone: ZoneId): Closing? {
    if (open == Open.CLOSED) return Closing(true, next.orEmpty())
    val at = next?.let { runCatching { LocalDateTime.parse(it).atZone(zone).toEpochSecond() }.getOrNull() } ?: return null
    return if (open == Open.OPEN && at - arrival <= SOON_S) Closing(false, next) else null
}

suspend fun closingAt(core: Core, hours: Hours, at: LatLon, arrival: Long, zone: ZoneId): Closing? = try {
    val s = core.hours(hours.spec, arrival, zone.offsetAt(arrival), hours.country, at)
    closing(s.open, s.next, arrival, zone)
} catch (_: CoreError) {
    null
}
