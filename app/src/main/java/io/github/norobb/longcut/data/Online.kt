package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.map.meters
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class Source(val title: String) { PHOTON("Photon"), CARTO("CartoCiudad") }

/** [town]: a town of the very name typed that goes before what the own maps found. [elsewhere]: the postcode typed belongs to another place, so it is never opened by itself. */
data class OnlineHit(val hit: Hit, val source: Source, val town: Boolean = false, val elsewhere: Boolean = false)

/** Street types are written differently in the map per language and say nothing about whether the hit fits. */
internal val STREETS = setOf("calle", "carrer", "avenida", "avinguda", "plaza", "placa", "camino", "cami", "street", "road", "avenue", "strasse", "straße", "platz", "weg")

internal fun folded(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")

private val NO_WORD = Regex("[^\\p{L}\\d]+")
private val INITIALS = Regex("(?<![\\p{L}\\d])(\\p{L})[^\\p{L}\\d]+(?=\\p{L}(?![\\p{L}\\d]))")
private val GENITIVE = Regex("['’´`]s(?!\\p{L})")
private val MC = Regex("(?<!\\p{L})mc (?=\\p{L})")
private val UMLAUT = Regex("(?<=[aou])e")
private val STREET_END = Regex("strasse(?!\\p{L})")
private val ROAD = Regex("\\p{L}str(?!\\p{L})")
private val STATION = Regex("(?<!\\p{L})(?:hbf|bhf|hauptbahnhof)(?!\\p{L})")

/** As the core compares words: ß=ss, ü=ue=u, …straße=…str. Also "C&A"=ca, "Mc Donald's"=mcdonalds, Hbf=Bahnhof. */
private fun plain(s: String) = folded(s).replace("ß", "ss").replace('ł', 'l').replace('ø', 'o').replace('ı', 'i')
    .replace(GENITIVE, "s").replace(INITIALS, "$1").replace(MC, "mc")
    .replace(UMLAUT, "").replace(STREET_END, "str").replace(STATION, "bahnhof")

/** Words that tell no two places apart: little ones, kinds of street, legal forms. */
private val FILLERS = (
    STREETS + (
        "de del della dei di da do dos das du des la le les el els los las lo il gli e et und and y i of the to at der die den dem am an im in zu zum zur auf " +
            "bei vom von van het een ten ter au aux sur em na no ul al nr num san sant santa sta sto st str av avd avda ave pl pza plz ctra cra cl rd sq rue via " +
            "paseo passeig carretera partida pasaje passatge usa uk co cie gmbh mbh kg kgaa ag ohg"
        ).split(' ')
    ).map(::plain).toSet()

private fun words(q: String) = plain(q).split(NO_WORD).filter { w -> w.length >= 2 && w.all(Char::isLetter) && w !in FILLERS }

/**
 * Short words the core knows itself, as a kind of place or in another spelling (KINDS, TRADES and SAME in core/src/search.rs).
 * They stand in no name and are no brand either: "Bar Soho" is the bar Soho.
 */
private val KNOWN = "ada atm avm bar bay bus cap cim dom eis far gar gol gym ijs ile kap klo koy lac pic pub see uni vet wc zob zoo av avd cno dr gen nou pda pg pje pso rio riu trv urb".split(' ').toSet()

/** Text to look words up in: long ones anywhere, "Rathaus Markt" is the Rathausmarkt; short ones only whole, "Obi" is no Obinger Weg. */
private class Words(text: String) {
    private val all = plain(text)
    val own = all.split(NO_WORD).toSet()
    operator fun contains(w: String) = if (w.length < 4) w in own else w in all
}

private fun top(local: List<Hit>) = Words(local.take(3).joinToString("\n") { "${it.name} ${it.area}" })

/** A type like „Strand“: all of the same kind, even if none is called that. */
internal fun ofOneKind(local: List<Hit>) = local.take(3).let { t -> t.size > 1 && t[0].kind !in setOf("address", "street", "place") && t.all { it.kind == t[0].kind } }

/** A short name that only begins a word on the map: "dm" and the Dmitri-Schule. */
private fun lookalike(words: List<String>, local: List<Hit>) = top(local).own.let { own -> words.any { w -> w.length < 4 && w !in KNOWN && w !in own && own.any { it.startsWith(w) } } }

/** What the own maps have fits worse than the web. The last word may still be growing. */
internal fun webFirst(q: String, local: List<Hit>) =
    local.firstOrNull()?.partial == true || houseNumber(q) == null && lookalike(words(q).dropLast(1), local)

/**
 * Only when the own maps have nothing suitable: nothing, the house number is missing, or a word
 * of the input is in none of the first hits. The fuzzy search otherwise always finds something.
 */
fun needsOnline(q: String, local: List<Hit>): Boolean {
    val first = local.firstOrNull() ?: return true
    if (first.missing != null || first.partial) return true
    if (first.kind == "coordinate") return false
    val numbers = HOUSE.findAll(q).map { it.groupValues[1] }.toList()
    val named = local.take(3).flatMap { h -> DIGITS.findAll(h.name).map { it.value } }
    if (numbers.isNotEmpty() && numbers.none { it in named }) return true
    val words = words(q).filter { numbers.isEmpty() || it.length >= 4 }
    if (lookalike(words, local)) return true
    if (ofOneKind(local)) return false
    val names = top(local)
    return words.any { it !in KNOWN && it !in names }
}

/** Could be a town the own maps lack: then only towns of exactly that name are asked for, whatever else the maps found. */
fun asksTown(q: String, local: List<Hit>) = q.none(Char::isDigit) && q.trim().split(Regex("\\s+")).size <= 4 &&
    local.none { it.kind == "place" && bare(it.name) == bare(q) }

/** Whether the text goes online at all. */
fun wantsOnline(q: String, local: List<Hit>) = q.trim().length >= 3 && (needsOnline(q, local) || asksTown(q, local))

private fun bare(name: String) = plain(name.substringBefore('(')).split(NO_WORD).filter { it.isNotEmpty() }

/** What follows the short name of a town in its full one: Frankfurt am Main, Palma de Mallorca. */
private val AFTER = setOf("am", "an", "im", "in", "ob", "bei", "vor", "auf", "de", "del", "sur", "sous")

private fun sameTown(q: String, name: String): Boolean {
    val typed = bare(q)
    val full = bare(name)
    return typed.isNotEmpty() && full.take(typed.size) == typed && (full.size == typed.size || full[typed.size] in AFTER)
}

private val LANGS = listOf("en", "de", "es", "ca", "fr", "it", "pt", "nl", "pl", "tr")

/** Where the own maps have an answer, a smaller town further away than this many metres is hardly what was meant. */
private const val TOWN_M = 400_000.0

/** The words of a country's name in every language of the app: Photon answers in one, people type another. */
private fun countryWords(code: String?): Set<String> {
    if (code == null || !code.matches(Regex("[A-Za-z]{2}"))) return emptySet()
    val land = Locale.Builder().setRegion(code).build()
    return LANGS.flatMap { plain(land.getDisplayCountry(Locale.forLanguageTag(it))).split(NO_WORD) }.toSet()
}

/** Every telling word of [q] stands in the name or area of [h], and not all in the area: safe to open on enter. */
fun covers(q: String, h: Hit): Boolean {
    val text = Words("${h.name} ${h.area}")
    val typed = words(q)
    val address = houseNumber(q) != null
    if (!address && typed.isNotEmpty() && Words(h.name).let { name -> typed.none { it in name } }) return false
    // "Terminal 2" is no Terminalstraße 2.
    if (h.kind == "address" && ROAD.containsMatchIn(plain(h.name)) && "str" !in plain(q)) return false
    // Stations are often called like their town alone.
    val station = h.kind == "station" && words(h.name).all { it in typed }
    val open = typed.filter { w -> w !in text && !(address && w.length < 4) && !(station && w == "bahnhof") }
    return open.isEmpty() || countryWords(h.countryCode).containsAll(open)
}

/** Nothing in [q] can tell a right hit from a wrong one: a single word may be a typo or a name in another language. */
fun vague(q: String) = words(q).let { it.isEmpty() || it.size == 1 && it[0].length >= 4 }

/** Rough area for the request: rounded to 0.1°. */
fun coarse(at: LatLon): LatLon = at.map { (it * 10).roundToInt() / 10.0 }

/** Spain with the Balearics, and the Canaries. */
fun inSpain(at: LatLon) = at[0] in 35.9..43.9 && at[1] in -9.4..4.4 || at[0] in 27.5..29.5 && at[1] in -18.3..-13.3

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

/** [tag] narrows to an OSM tag as Photon writes it, `shop:butcher` or `:restaurant`; [layer] to a kind of place, `city`. */
fun photonUrl(q: String, near: LatLon?, lang: String, limit: Int = 6, tag: String? = null, layer: String? = null) = buildString {
    append("https://photon.komoot.io/api?q=").append(enc(q)).append("&limit=").append(limit)
    tag?.let { append("&osm_tag=").append(enc(it)) }
    layer?.let { append("&layer=").append(it) }
    near?.let { coarse(it) }?.let { append("&lat=").append(it[0]).append("&lon=").append(it[1]) }
    // The service rejects other languages; without one the names come as they are locally.
    if (lang in setOf("de", "en", "fr")) append("&lang=").append(lang)
}

/** Around a point, in kilometres, and the most Photon gives. */
const val NEAR_KM = 15
const val NEAR_MOST = 50

/** The places with an OSM [tag] within [NEAR_KM], nearest first; the point is rounded as everywhere. */
fun photonNear(at: LatLon, tag: String, lang: String) = buildString {
    append("https://photon.komoot.io/reverse?radius=$NEAR_KM&limit=$NEAR_MOST&osm_tag=").append(enc(tag))
    coarse(at).let { append("&lat=").append(it[0]).append("&lon=").append(it[1]) }
    if (lang in setOf("de", "en", "fr")) append("&lang=").append(lang)
}

/** Commas confuse the service: without „Calle“ it would then find no house number. */
fun cartoUrl(q: String) = "https://www.cartociudad.es/geocoder/api/geocoder/candidates?limit=10&q=" + enc(q.replace(Regex("[,\\s]+"), " ").trim())

private val DIGITS = Regex("""\d+""")
private val HOUSE = Regex("""(?<![\p{L}\d])(\d{1,4})(?:\s?[-/]?\s?([A-Za-z]))?(?![\p{L}\d])""")

/** The last house number of the input with its suffix, such as „10D“. */
fun houseNumber(q: String): Pair<Int, String>? =
    HOUSE.findAll(q).lastOrNull()?.let { it.groupValues[1].toInt() to it.groupValues[2].uppercase(Locale.ROOT) }

/** A postcode as in Spain, Germany, France or Italy; the group is the number alone. */
private val POSTCODE = Regex("""(?<![\p{L}\d])(?:[A-Z]{1,2}-)?(\d{5})(?![\p{L}\d])""")

private val JsonElement?.obj get() = this as? JsonObject
private val JsonElement?.str get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private val JsonElement?.num get() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()

private fun point(lat: Double?, lon: Double?): LatLon? =
    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) listOf(lat, lon) else null

private val SIGHTS = setOf(
    "beach", "bay", "viewpoint", "peak", "park", "nature_reserve", "water", "castle", "lighthouse", "museum", "church", "monument", "ruins", "attraction",
    "cafe", "restaurant", "fast_food", "bar", "bakery", "supermarket", "pharmacy", "toilets", "station", "waterfall",
)

/** An answer with what [Hit] does not hold: [type] is Photon's, [value] OSM's. */
private class Feature(val hit: Hit, val type: String? = null, val value: String? = null, val city: String? = null, val postcode: String? = null)

/** Of [parts] those that [q] names and [known] lacks: they show why it is a hit, and [covers] sees them. */
private fun mentioned(q: String, known: String, vararg parts: String?): List<String> {
    val text = Words(known)
    val open = words(q).filter { it !in text }
    return parts.filterNotNull().filter { p -> Words(p).let { w -> open.any { it in w } } }
}

fun parsePhoton(bytes: ByteArray, number: Pair<Int, String>? = null): List<Hit> = features(bytes, number, "").map { it.hit }

private fun features(bytes: ByteArray, number: Pair<Int, String>?, q: String): List<Feature> {
    val root = runCatching { Json.parseToJsonElement(bytes.decodeToString()) }.getOrNull().obj
    return (root?.get("features") as? JsonArray).orEmpty().mapNotNull { f ->
        val c = f.obj?.get("geometry").obj?.get("coordinates") as? JsonArray ?: return@mapNotNull null
        val at = point(c.getOrNull(1).num, c.getOrNull(0).num) ?: return@mapNotNull null
        val p = f.obj?.get("properties").obj ?: return@mapNotNull null
        fun text(k: String) = clean(p[k].str).ifEmpty { null }
        val address = listOfNotNull(text("street"), text("housenumber")).joinToString(" ").ifEmpty { null }
        val numbered = number != null && text("housenumber")?.let(::houseNumber) == number && text("street") != null
        val name = (if (numbered) address else text("name") ?: address) ?: return@mapNotNull null
        val value = text("osm_value")
        val kind = when {
            numbered -> "address"
            text("type") == "street" -> "street"
            value in SIGHTS -> value!!
            text("name") == null || text("type") == "house" && text("name") == address -> "address"
            else -> "place"
        }
        val street = address?.takeIf { it != name }
        val town = text("city") ?: text("district") ?: text("county") ?: text("state")
        val more = mentioned(q, "$name $street $town", text("name").takeIf { numbered }, text("locality"), text("district"), text("county"), text("state"))
        val area = (listOfNotNull(street) + more + listOfNotNull(town, text("country"))).distinct().joinToString(", ")
        Feature(Hit(name, clean(area), kind, at, countryCode = text("countrycode")), text("type"), value, text("city"), text("postcode"))
    }
}

/** „CALLE MARQUES DE CAMPO 10“ → „Calle Marques de Campo 10“; the last word can be a house suffix. */
private fun titled(s: String) = s.lowercase(Locale.ROOT).split(' ').let { words ->
    words.mapIndexed { i, w ->
        if (i in 1 until words.lastIndex && w in setOf("de", "del", "la", "las", "el", "els", "les", "dels", "y", "i")) w
        else w.replaceFirstChar { it.uppercase(Locale.ROOT) }
    }.joinToString(" ")
}

/**
 * Only house numbers with the requested number: otherwise the service answers with arbitrary neighbours.
 * If the suffix does not exist, all with the same number remain to choose from (10, 10 A).
 */
fun parseCarto(bytes: ByteArray, wanted: Pair<Int, String>, near: LatLon?): List<Hit> = portals(bytes, wanted, near, "").map { it.hit }

private fun portals(bytes: ByteArray, wanted: Pair<Int, String>, near: LatLon?, q: String): List<Feature> {
    val list = runCatching { Json.parseToJsonElement(bytes.decodeToString()) }.getOrNull() as? JsonArray ?: return emptyList()
    val found = list.mapNotNull { e ->
        val o = e.obj ?: return@mapNotNull null
        if (o["type"].str != "portal" || o["portalNumber"].num?.toInt() != wanted.first) return@mapNotNull null
        val at = point(o["lat"].num, o["lng"].num) ?: return@mapNotNull null
        val muni = clean(o["muni"].str)
        val ext = clean(o["extension"].str, 4).uppercase(Locale.ROOT)
        // "CALLE MAYOR 3, Barrio (Villa)", or without a district "CALLE MAYOR 3 (Villa)".
        val name = titled(clean(o["address"].str).substringBeforeLast(',').replace(Regex("""\s*\([^()]*\)$"""), ""))
        val area = (mentioned(q, "$name $muni", clean(o["poblacion"].str), clean(o["province"].str)) + muni).joinToString(", ")
        ext to Feature(Hit(name, area, "address", at, countryCode = "ES"), city = muni, postcode = o["postalCode"].str)
    }
    val exact = found.filter { it.first == wanted.second }
    return (exact.ifEmpty { found.sortedBy { it.first } }).map { it.second }
        .sortedBy { f -> near?.let { hypot(f.hit.at[0] - it[0], (f.hit.at[1] - it[1]) * cos(Math.toRadians(it[0]))) } ?: 0.0 }.take(5)
}

private val SPAIN by lazy { countryWords("ES") }

/**
 * What to ask CartoCiudad one after the other, until a house has the number. A postcode, province or country behind the
 * address makes it lose the number; as a filter the postcode helps. [town] is the one the own map knows the street in.
 */
private fun cartoUrls(q: String, town: String): List<String> {
    val postcode = POSTCODE.find(q)?.groupValues?.get(1)
    val text = q.replace(POSTCODE, " ")
    val number = HOUSE.findAll(text).last()
    val before = text.take(number.range.first).trim(' ', ',')
    val after = text.drop(number.range.last + 1).split(',').map { p -> p.split(' ').filter { it.isNotEmpty() && plain(it) !in SPAIN }.joinToString(" ") }.filter { it.isNotEmpty() }
    // "3 Calle Mayor, Villa": the number can stand first.
    val street = "${before.ifEmpty { after.firstOrNull().orEmpty() }} ${number.value}"
    val typed = after.drop(if (before.isEmpty()) 1 else 0).firstOrNull() ?: town.takeUnless { q.contains(it, ignoreCase = true) }
    return listOfNotNull(postcode?.let { "${cartoUrl(street)}&cod_postal_filter=$it" }, typed?.let { cartoUrl("$street $it") }, cartoUrl(street)).distinct()
}

private val HBF = Regex("""(?i)(?<!\p{L})(?:hbf|hauptbahnhof)(?!\p{L})\.?""")
private val LEGAL = Regex("""(?i)(?:&\s*)?(?<!\p{L})(?:co|cie|gmbh|mbh|kgaa|kg|ag|ohg|e\.\s?k)(?!\p{L})\.?""")

/** What Photon understands better, with an OSM tag; null = nothing to change. */
private fun rewritten(q: String): Pair<String, String?>? {
    if (HBF in q) return q.replace(HBF, " ").trim() + " Bahnhof" to "railway:station"
    val text = q.replace(LEGAL, " ").replace(Regex("(?i)media markt"), "MediaMarkt").replace(Regex("(?i)(?<!\\p{L})mc (?=\\p{L})"), "Mc").replace(Regex("\\s+"), " ").trim()
    return if (text == q.trim() || text.isEmpty()) null else text to null
}

/**
 * Asks Photon and, for Spain, CartoCiudad too. Blocks; throws if no source has answered.
 * [local] supplies the town that CartoCiudad needs in the query. If the own maps lack nothing, it is only about a town
 * of this name, and without network the answer stays empty.
 */
fun online(q: String, near: LatLon?, lang: String, local: List<Hit> = emptyList(), fetch: (String) -> ByteArray? = { get(it) }): List<OnlineHit> {
    var answered = false
    val down = mutableSetOf<String>()
    fun ask(url: String): ByteArray? {
        // Asking on a service that did not answer only costs another timeout.
        val service = url.substringBefore('?')
        if (service in down) return null
        return try { fetch(url).also { answered = true } } catch (e: IOException) { down += service; null }
    }
    val number = houseNumber(q)
    val postcode = POSTCODE.find(q)?.groupValues?.get(1)
    val short = needsOnline(q, local)
    // Keep local street spellings when matching a house number.
    fun photon(text: String, tag: String? = null, layer: String? = null) =
        ask(if (number == null) photonUrl(text, near, lang, tag = tag, layer = layer) else photonUrl(text, near, "", limit = 12))?.let { features(it, number, q) }.orEmpty()
    fun fits(f: Feature) = covers(q, f.hit)
    var photon = if (short) photon(q) else emptyList()

    var towns = emptyList<Feature>()
    if (asksTown(q, local)) {
        // Where the maps have an answer, a hamlet of the same name far away is not meant.
        fun List<Feature>.named() = filter { it.type == "city" && sameTown(q, it.hit.name) && (short || it.value in setOf("city", "town")) }
        towns = photon.named()
        // Near a street or shop of that name Photon keeps quiet about a town far away.
        if (towns.none { it.value == "city" }) towns = towns + photon(q, layer = "city").named()
        towns = towns.sortedBy { when (it.value) { "city" -> 0; "town" -> 1; else -> 2 } }.distinctBy { it.hit.at }.take(3)
    }
    if (short && number == null && photon.none(::fits)) rewritten(q)?.let { (text, tag) -> photon = photon(text, tag).filter(::fits) + photon }

    // Official house numbers first.
    // A street appears once per section; shops of the same name in two places both stay.
    val exact = photon.filter { number != null && it.hit.kind == "address" && houseNumber(it.hit.name) == number && fits(it) }
    var carto = emptyList<Feature>()
    if (short && number != null && (near?.let(::inSpain) == true || photon.firstOrNull()?.let { inSpain(it.hit.at) } == true ||
            local.firstOrNull()?.let { inSpain(it.at) } == true || words(q).any { it in SPAIN } || exact.isEmpty() && photon.any { it.hit.countryCode == "ES" })
    ) {
        // Only the municipality: with the district before it („la Xara, Dénia“) the service searches at the wrong end.
        val urls = cartoUrls(q, local.firstOrNull()?.takeIf { it.missing != null }?.area?.substringAfterLast(',')?.trim().orEmpty())
        for (url in urls) {
            carto = ask(url)?.let { portals(it, number, near ?: local.firstOrNull()?.at, q) }.orEmpty()
            // Without the town the street may be anywhere in Spain.
            if (url == urls.last() && urls.size > 1) carto = carto.filter(::fits)
            if (carto.isNotEmpty()) break
        }
        // "Calle Miguel Mayor 3" has every word of "Calle Mayor 3" too.
        carto = carto.sortedWith(compareBy({ !fits(it) }, { words(it.hit.name).size }))
    }
    if (short && !answered) throw IOException("offline")
    // Neighbouring postcodes get mixed up, but only within the town typed.
    fun elsewhere(f: Feature) = postcode != null && f.postcode?.length == 5 && f.postcode != postcode &&
        (f.postcode.take(3) != postcode.take(3) || f.city == null || words(f.city).none { it in words(q) })
    val distinct = (towns + exact + photon).distinctBy { f -> f.hit.let { if (it.kind == "street" || it.kind == "address") it.name to it.area else it.at } }.take(6)
    // "Salon" is the one here, not the one in India; a city is meant from anywhere.
    val here = near ?: local.firstOrNull()?.at
    fun first(f: Feature) = f in towns && (short || f.value == "city" || here != null && meters(here, f.hit.at) < TOWN_M)
    return (carto.map { OnlineHit(it.hit, Source.CARTO, elsewhere = elsewhere(it)) } +
        distinct.map { OnlineHit(it.hit, Source.PHOTON, first(it), elsewhere(it)) }).sortedBy { it.elsewhere }
}
