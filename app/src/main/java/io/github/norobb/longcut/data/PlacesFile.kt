package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.geo.GeoTarget
import io.github.norobb.longcut.geo.parseGeo
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/*
 * Places from files of other apps, read on the device: KML and KMZ (Google My Maps, Google Earth), GPX, GeoJSON and CSV
 * (Google Takeout, "Saved"). Google has no interface that hands an app somebody's saved places, so the way out of there is
 * Google's own export, and no account is needed here.
 */

/** Read places, and how many rows named a place without saying where it is (Takeout lists often only hold a link). */
data class Imported(val places: List<Hit>, val without: Int = 0)

const val MAX_FILE = 20 * 1024 * 1024
/** JSON and CSV are held in memory as a whole, many times their size. Takeout needs about 500 bytes a place. */
private const val MAX_TREE = 5 * 1024 * 1024
private const val MAX_PLACES = 2_000

/** Null for a file that is none of these. What it is shows in its content, not in its name. */
fun parsePlaces(bytes: ByteArray): Imported? = try {
    val head = bytes.take(400).toByteArray().decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    when {
        bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() -> kmz(bytes)?.let(::parsePlaces)
        head.startsWith("<") -> xml(ByteArrayInputStream(bytes))
        bytes.size > MAX_TREE -> null
        head.startsWith("{") -> geoJson(Json.parseToJsonElement(bytes.decodeToString().trimStart('\uFEFF')))
        ',' in head.lineSequence().first() -> csv(bytes.decodeToString().trimStart('\uFEFF'))
        else -> null
    }?.let { r -> r.copy(places = r.places.distinctBy { it.at }.take(MAX_PLACES)) }
} catch (_: Exception) {
    null
} catch (_: VirtualMachineError) {
    // Too large or nested too deeply for this phone.
    null
}

private fun kmz(bytes: ByteArray): ByteArray? = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
    // A tiny archive may unpack to gigabytes, also in the entries before the one that counts: skipping unpacks them too.
    var left = MAX_FILE
    while (!(zip.nextEntry ?: return null).name.endsWith(".kml", true)) left -= zip.readAtMostOrNull(left)?.size ?: return null
    // `<` keeps an archive in the archive from going round in circles.
    zip.readAtMostOrNull(left)?.takeIf { b -> b.any { it == '<'.code.toByte() } && b[0] != 'P'.code.toByte() }
}

private fun InputStream.readAtMostOrNull(max: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val b = ByteArray(1 shl 16)
    while (true) {
        val n = read(b)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > max) return null
        out.write(b, 0, n)
    }
}

private fun at(lat: Double?, lon: Double?): LatLon? =
    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) listOf(lat, lon) else null

private fun place(name: String?, area: String?, at: LatLon) =
    Hit(clean(name, 80).ifEmpty { String.format(Locale.ROOT, "%.5f, %.5f", at[0], at[1]) }, clean(area, 80), "point", at)

/** Placemarks with one point, and waypoints. Lines and areas are no places. */
private fun xml(input: InputStream): Imported? {
    var known = false
    val out = mutableListOf<Hit>()
    val handler = object : DefaultHandler2() {
        val text = StringBuilder()
        var inside = false
        var point = false
        var name: String? = null
        var area: String? = null
        var here: LatLon? = null
        // Without a DTD there are no entities, neither foreign nor growing ones.
        override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit = throw SAXException("DTD")
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource("".reader())
        override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
            text.setLength(0)
            when (localName) {
                "kml", "gpx" -> known = true
                "Placemark", "wpt" -> {
                    inside = true; name = null; area = null; here = null
                    if (localName == "wpt") here = at(a.getValue("lat")?.toDoubleOrNull(), a.getValue("lon")?.toDoubleOrNull())
                }
                "Point" -> point = true
            }
        }
        override fun characters(ch: CharArray, start: Int, length: Int) { if (text.length < 10_000) text.appendRange(ch, start, start + length) }
        override fun endElement(uri: String, localName: String, qName: String) {
            if (!inside) return
            val t = text.toString().trim()
            text.setLength(0)
            when (localName) {
                "name" -> if (name == null) name = t
                "address", "desc" -> area = t
                "coordinates" -> if (point) here = t.split(',').map { it.trim().toDoubleOrNull() }.let { at(it.getOrNull(1), it.getOrNull(0)) }
                "Point" -> point = false
                "Placemark", "wpt" -> { inside = false; here?.let { out += place(name, area, it) } }
            }
        }
    }
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
    parser.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
    parser.parse(input, handler)
    return if (known) Imported(out) else null
}

private fun JsonElement?.obj() = this as? JsonObject
private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull

/** Takeout's "Saved Places.json" and any other collection of points. */
private fun geoJson(root: JsonElement): Imported? {
    val features = root.obj()?.get("features") as? JsonArray ?: return null
    var without = 0
    val found = features.mapNotNull { f ->
        val g = f.obj()?.get("geometry").obj()
        if (g?.get("type").text() != "Point") return@mapNotNull null
        val c = g?.get("coordinates") as? JsonArray
        val p = f.obj()?.get("properties").obj()
        val inner = (p?.get("location") ?: p?.get("Location")).obj()
        val name = p?.get("name").text() ?: p?.get("Title").text() ?: p?.get("title").text() ?: inner?.get("name").text() ?: inner?.get("Business Name").text()
        val where = at(c?.getOrNull(1).text()?.toDoubleOrNull(), c?.getOrNull(0).text()?.toDoubleOrNull())
        if (where == null) { without++; null } else place(name, inner?.get("address").text() ?: inner?.get("Address").text(), where)
    }
    return Imported(found, without)
}

/** One record per line, with quotes as in RFC 4180. */
internal fun records(text: String): List<List<String>> {
    val out = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    fun end() { row += cell.toString(); cell.setLength(0) }
    while (i < text.length) {
        val c = text[i]
        when {
            quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
            c == '"' -> quoted = !quoted
            quoted -> cell.append(c)
            c == ',' -> end()
            c == '\n' -> { end(); if (row.any { it.isNotBlank() }) out += row; row = mutableListOf() }
            c != '\r' -> cell.append(c)
        }
        i++
    }
    end()
    if (row.any { it.isNotBlank() }) out += row
    return out
}

/** A list with a header: columns for latitude and longitude, or links that hold them (Takeout's lists: Title, Note, URL). */
private fun csv(text: String): Imported? {
    val rows = records(text)
    val header = rows.firstOrNull()?.map { it.trim().lowercase(Locale.ROOT) } ?: return null
    fun column(vararg names: String) = header.indexOfFirst { it in names }
    val lat = column("latitude", "lat")
    val lon = column("longitude", "lon", "lng")
    val url = column("url", "link")
    if (url < 0 && (lat < 0 || lon < 0)) return null
    val name = column("title", "name", "titel", "título", "titre", "titolo")
    val area = column("address", "note", "comment")
    var without = 0
    val found = rows.drop(1).mapNotNull { r ->
        val where = at(r.getOrNull(lat)?.trim()?.toDoubleOrNull(), r.getOrNull(lon)?.trim()?.toDoubleOrNull()) ?: r.getOrNull(url)?.let(::linkPoint)
        if (where == null) { without++; null } else place(r.getOrNull(name), r.getOrNull(area), where)
    }
    return Imported(found, without)
}

private const val NUM = """(-?\d{1,3}\.\d+)"""
/** In the order of how exactly they name the place: its own pin, a query, the middle of the view unless the link searches for something in it. */
private val LINKS = listOf(Regex("""!3d$NUM!4d$NUM"""), Regex("""[?&/](?:q|query|ll|destination|daddr|search|viewpoint)[=/](?:loc:)?$NUM,\+?\s?$NUM"""), Regex("""(?:/@|^(?!.*[?&]q(?:uery)?=).*[?&]center=)$NUM,$NUM"""))

private val STOP = Regex("""$NUM,\s*$NUM""")
/** A stop of a way, longitude first. */
private val PIN = Regex("""!1d$NUM!2d$NUM""")

private fun decoded(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrNull()

/** The stops a link to a way names, as they stand there. */
private fun stops(link: String) = link.substringAfter("/maps/dir/", "").substringBefore('?').split('/')
    .takeWhile { s -> listOf("@", "am=", "data=").none(s::startsWith) }.filter { it.isNotEmpty() }

/** The point a map link names itself. Short links (maps.app.goo.gl) hold none: [longLink] asks where they lead. */
fun linkPoint(link: String): LatLon? {
    val s = decoded(link) ?: link
    val way = stops(link)
    way.lastOrNull()?.let(::decoded)?.let(STOP::matchEntire)?.let { return at(it.groupValues[1].toDoubleOrNull(), it.groupValues[2].toDoubleOrNull()) }
    // Only with one pair per stop is the last pair the destination: a way may have further points, and stops without a pair.
    if (way.isNotEmpty()) PIN.findAll(s).toList().takeIf { it.size == way.size }?.last()?.let { return at(it.groupValues[2].toDoubleOrNull(), it.groupValues[1].toDoubleOrNull()) }
    // The view of a search or of a way shows where one looked, not the place.
    val named = if ("/maps/search/" in s || "/maps/dir/" in s) LINKS.dropLast(1) else LINKS
    return named.firstNotNullOfOrNull { r -> r.find(s)?.let { at(it.groupValues[1].toDoubleOrNull(), it.groupValues[2].toDoubleOrNull()) } }
}

private val URL = Regex("""https?://\S+""")

fun hasLink(text: String) = URL.containsMatchIn(text)

/** What closes a bracket or a sentence behind a link is not part of it. */
private fun links(text: String) = URL.findAll(text).map { it.value.trimEnd(')', ']', '>', '.', ',', ';') }

private const val TLD = """(?:com|cat|(?:com?\.)?[a-z]{2})"""
private val MAPS = Regex("""^https?://(?:(?:www\.)?google\.$TLD/maps|maps\.google\.$TLD|maps\.app\.goo\.gl|goo\.gl/maps|maps\.apple(?:\.com)?)(?=[/?]|$)""", RegexOption.IGNORE_CASE)
/** The only two addresses that are ever asked. */
private val SHORT = Regex("""^https?://((?:maps\.app\.goo\.gl|goo\.gl/maps)/[A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
/** Google's pages that only stand in front of another one. The bounds keep a made-up text from stopping the app. */
private val WRAPPED = Regex("""https?://(?:consent\.google\.$TLD/[^\s?]{0,200}|(?:www\.)?google\.$TLD/url)\?(?:\S{0,2000}?&)?(?:continue|q|url)=([^&#\s]+)\S*""", RegexOption.IGNORE_CASE)

private fun unwrapped(text: String) = WRAPPED.replace(text) { decoded(it.groupValues[1]) ?: it.value }

/** The first link to Google or Apple Maps in a text. */
fun mapLink(text: String): String? = links(unwrapped(text)).firstOrNull(MAPS::containsMatchIn)

/** The short Google link in a text, without what Google hung on to it about how it was shared. */
fun shortLink(text: String): String? = mapLink(text)?.let(SHORT::find)?.let { "https://" + it.groupValues[1] }

/**
 * [text] with the short Google link in it replaced by where that leads. Asks Google, so only for a link somebody opened, shared
 * or pasted. Unchanged if it leads nowhere or to no map: such an address is neither asked nor opened. Blocking.
 */
fun longLink(text: String, next: (String) -> String? = ::location): String {
    var at = shortLink(text) ?: return text
    repeat(3) {
        val to = next(at)?.let(::unwrapped)?.takeIf(MAPS::containsMatchIn) ?: return text
        at = SHORT.find(to)?.let { "https://" + it.groupValues[1] } ?: return unwrapped(text).replaceFirst(mapLink(text)!!, to)
    }
    return text
}

/** What another app shared as text: a place with the name in front of its link. Null if the text does not say where. */
fun sharedPlace(text: String): Hit? {
    val said = unwrapped(text)
    val link = mapLink(said) ?: links(said).firstOrNull() ?: return null
    val where = linkPoint(link) ?: return null
    val named = (Regex("""/place/([^/@]+)""").find(link)?.groupValues?.get(1) ?: stops(link).lastOrNull())?.let(::decoded)?.takeUnless(STOP::matches)
    return place(said.substringBefore(link).trim().lines().firstOrNull()?.ifBlank { null } ?: named, null, where)
}

private val LINK_TEXT = Regex("""[?&](?:q|query|destination|daddr)=(?!place_id:)([^&#]+)|/maps/(?:place|search)/([^/@?#]+)""")

/** What a link of Google or Apple Maps without a point searches for. */
private fun linkText(link: String): String? {
    val text = stops(link).lastOrNull() ?: LINK_TEXT.find(link)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return null
    return decoded(text)
}

/**
 * Where a pasted or shared text leads: the point of its map or `geo:` link, else what to search for. A short link says nothing
 * itself, but map apps put name and address in front of it. Null without a link, or if it names nothing. What stands in front
 * of any other link is no place but somebody's message, and must not go to a search service.
 */
fun mapTarget(text: String): GeoTarget? {
    parseGeo(text.trim())?.let { return it }
    sharedPlace(text)?.let { return GeoTarget(it.at, it.name) }
    val link = mapLink(text) ?: return null
    val said = unwrapped(text).substringBefore(link).lines().map { it.trim().trimEnd(',') }.filter { it.isNotEmpty() }.joinToString(", ")
    return clean(linkText(link)?.ifBlank { null } ?: said, 200).ifEmpty { null }?.let { GeoTarget(text = it) }
}

/**
 * A link's "name, address" without the name: with it, a search service that lacks the place does not find the street either.
 * Null if there is no such name. shortcut: a name behind the street or with a digit in it stays, change when that turns up often.
 */
fun addressOnly(text: String): String? {
    val parts = addressLines(text).lines()
    val number = parts.indexOfFirst { it.any(Char::isDigit) }
    // A street without a number still stands before the postcode.
    val from = if (number > 1 && POSTCODE.matchesAt(parts[number], 0)) number - 1 else number
    return if (from < 1) null else contactQuery(parts.drop(from).joinToString("\n"))
}

private fun xmlText(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** The saved places as waypoints, for any other map app. */
fun placesGpx(places: List<Hit>): String = buildString {
    append("""<?xml version="1.0" encoding="UTF-8"?>""").append("\n")
    append("""<gpx version="1.1" creator="Longcut" xmlns="http://www.topografix.com/GPX/1/1">""").append("\n")
    places.forEach {
        append("""  <wpt lat="${it.at[0]}" lon="${it.at[1]}"><name>${xmlText(clean(it.name))}</name>""")
        if (it.area.isNotBlank()) append("<desc>${xmlText(clean(it.area))}</desc>")
        append("</wpt>\n")
    }
    append("</gpx>\n")
}

/** A place as text any app can use: name, and a link that opens it in whatever map app there is. */
fun placeText(h: Hit): String {
    val at = String.format(Locale.ROOT, "%.6f,%.6f", h.at[0], h.at[1])
    return listOf(h.name, h.area.ifBlank { null }, "https://www.openstreetmap.org/?mlat=${at.substringBefore(',')}&mlon=${at.substringAfter(',')}#map=18/${at.replace(',', '/')}").filterNotNull().joinToString("\n")
}

private val POSTCODE = Regex("""(?<![\p{L}\d.])(?:[A-Z]{1,2}-)?\d{4,5}(?:\s?[A-Z]{2})?(?![\p{L}\d])""")

/**
 * A contact's address as a search text: street and town. The own maps know no postcodes, and the country, if one stands
 * in a line of its own, would only have to be matched.
 */
fun contactQuery(address: String): String {
    val lines = address.lines().map { it.trim().trimEnd(',') }.filter { it.isNotEmpty() }
    if (lines.size < 2) return lines.firstOrNull().orEmpty()
    // The last number of that size is the postcode, one before it a house number: "1600 Amphitheatre Pkwy".
    val code = lines.indexOfLast(POSTCODE::containsMatchIn)
    val rest = lines.mapIndexed { i, l -> if (i == code) l.replace(POSTCODE, " ").replace(Regex("""\s+"""), " ").trim(' ', ',') else l }.drop(1).filter { it.isNotEmpty() }
    val town = if (rest.size > 1 && lines.last().none(Char::isDigit)) rest.dropLast(1) else rest
    // What begins with the postcode is the town: it stays, however much stands before it.
    val count = if (code > 2 && POSTCODE.matchesAt(lines[code], 0)) code else 2
    return (listOf(lines[0]) + town.take(count)).joinToString(", ")
}
