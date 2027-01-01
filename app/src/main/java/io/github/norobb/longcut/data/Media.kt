package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.LatLon
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Photos from Wikimedia Commons and open reviews from Mangrove for a place. */
data class Photo(val thumb: String, val page: String, val author: String, val license: String, val match: Boolean = false)

/** `rating` 0 to 100 as in Mangrove. */
data class Review(val rating: Int?, val text: String)

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

fun commonsUrl(at: LatLon) = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=geosearch" +
    "&ggscoord=${at[0]}%7C${at[1]}&ggsradius=400&ggslimit=50&ggsnamespace=6&prop=imageinfo&iiprop=url%7Cextmetadata%7Cmime" +
    "&iiextmetadatafilter=Artist%7CLicenseShortName%7CCategories%7CImageDescription&iiurlwidth=640"

private fun json(bytes: ByteArray) = runCatching { Json.parseToJsonElement(bytes.decodeToString()) }.getOrNull() as? JsonObject
private val JsonElement?.obj get() = this as? JsonObject
private val JsonElement?.list get() = (this as? JsonArray).orEmpty()
private val JsonElement?.str get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Only https on Wikimedia servers: the addresses come from the response. */
private fun wikimedia(url: String?) = url?.takeIf { u ->
    u.startsWith("https://") && runCatching { java.net.URI(u).host }.getOrNull()?.endsWith(".wikimedia.org") == true
}

private fun plain(html: String?) = clean(html.orEmpty().replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#039;", "'"), 80)

/** Museum objects, artworks, maps and scans lie near a place but do not show it. */
private val NOT_A_VIEW = listOf(
    "pd-art", "pd-old", "artworks", "paintings", "drawings", "engravings", "pottery", "ceramics", "statues in the mu", "exhibit",
    "collections of", "maps", "documents", "manuscripts", "postcards", "scans", "scanned", "coins", "coats of arms",
)
private val FILLER = setOf("the", "del", "les", "los", "las", "der", "die", "das", "von", "and")

private fun words(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
    .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/** The whole name stands in [text], or for names of several telling words, all of them. */
private fun names(name: String, text: String): Boolean {
    val all = words(name)
    if (all.isEmpty()) return false
    val there = words(text)
    val telling = all.filter { it.length >= 3 && it !in FILLER }
    return " ${all.joinToString(" ")} " in " ${there.joinToString(" ")} " || telling.size > 1 && there.toSet().containsAll(telling)
}

/** Only JPEG: maps, arms and plans are not photos. Photos that name [name] come first, then by distance. */
fun parseCommons(bytes: ByteArray, name: String = ""): List<Photo> = json(bytes)
    // A busy service answers 200 with an error inside: that is a failure, not a place without photos.
    .also { if (it?.containsKey("error") == true) throw IOException("Commons") }?.get("query").obj?.get("pages").list
    .sortedBy { (it.obj?.get("index") as? JsonPrimitive)?.content?.toIntOrNull() ?: 0 }
    .mapNotNull { p ->
        val info = p.obj?.get("imageinfo").list.firstOrNull().obj ?: return@mapNotNull null
        if (info["mime"].str != "image/jpeg") return@mapNotNull null
        val meta = info["extmetadata"].obj
        fun value(k: String) = meta?.get(k).obj?.get("value").str.orEmpty()
        val categories = value("Categories").lowercase(Locale.ROOT)
        if (NOT_A_VIEW.any { it in categories }) return@mapNotNull null
        val about = listOf(p.obj?.get("title").str.orEmpty(), categories, value("ImageDescription").replace(Regex("<[^>]*>"), " ")).joinToString(" | ")
        Photo(
            wikimedia(info["thumburl"].str) ?: return@mapNotNull null,
            wikimedia(info["descriptionurl"].str) ?: return@mapNotNull null,
            plain(value("Artist")).ifEmpty { "Wikimedia Commons" },
            plain(value("LicenseShortName")),
            names(name, about),
        )
    }
    .sortedByDescending { it.match }.take(12)

/** Without names: otherwise the service searches for them literally. [parseReviews] does the matching. */
fun mangroveUrl(at: LatLon) = "https://api.mangrove.reviews/reviews?limit=50&sub=" + enc("geo:${at[0]},${at[1]}?u=100")

private fun bare(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

/** Mangrove searches by proximity only: what carries a different name belongs to the neighbour. */
fun parseReviews(bytes: ByteArray, name: String): List<Review> = json(bytes)?.get("reviews").list.mapNotNull { r ->
    val p = r.obj?.get("payload").obj ?: return@mapNotNull null
    val query = p["sub"].str?.substringAfter('?', "")?.split('&')?.firstOrNull { it.startsWith("q=") }?.drop(2) ?: return@mapNotNull null
    val theirs = bare(runCatching { java.net.URLDecoder.decode(query, "UTF-8") }.getOrDefault(query))
    val ours = bare(name)
    if (theirs.isEmpty() || ours.isEmpty() || !(theirs.contains(ours) || ours.contains(theirs))) return@mapNotNull null
    val rating = (p["rating"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()?.takeIf { it in 0..100 }
    val text = clean(p["opinion"].str, 600)
    if (rating == null && text.isEmpty()) null else Review(rating, text)
}

/** Mean in stars from 0 to 5; null without any rating. */
fun stars(reviews: List<Review>): Double? = reviews.mapNotNull { it.rating }.takeIf { it.isNotEmpty() }?.average()?.div(20)
