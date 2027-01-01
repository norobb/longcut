package io.github.norobb.longcut.geo

import io.github.norobb.longcut.core.LatLon
import java.net.URLDecoder

/** Destination from a link: a point, then [text] is its name, otherwise [text] is the search term. */
data class GeoTarget(val at: LatLon? = null, val text: String? = null)

private val COORDS = Regex("""\s*([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)\s*""")
private val NAMED = Regex("""([^()]*)(?:\((.*)\))?""", RegexOption.DOT_MATCHES_ALL)

/** Reads `geo:` and `google.navigation:`. Null for anything that is not a usable destination. */
fun parseGeo(uri: String): GeoTarget? {
    val scheme = uri.substringBefore(':', "").lowercase()
    val rest = uri.substringAfter(':')
    val (head, params) = when (scheme) {
        "geo" -> rest.substringBefore('?') to rest.substringAfter('?', "")
        "google.navigation" -> "" to rest.removePrefix("?")
        else -> return null
    }
    val q = params.split('&').firstOrNull { it.startsWith("q=") }?.let {
        try { URLDecoder.decode(it.drop(2), "UTF-8").trim() } catch (_: IllegalArgumentException) { return null }
    }
    if (!q.isNullOrEmpty()) {
        val m = NAMED.matchEntire(q)
        val coords = m?.let { COORDS.matchEntire(it.groupValues[1]) }
        if (coords != null) return point(coords)?.let { GeoTarget(it, m.groupValues[2].trim().take(MAX_TEXT).ifEmpty { null }) }
        return GeoTarget(text = q.take(MAX_TEXT))
    }
    // The coordinate may be followed by altitude (`,z`) and `;crs=…;u=…`.
    val at = head.substringBefore(';').split(',').take(2).joinToString(",")
    val p = COORDS.matchEntire(at)?.let(::point) ?: return null
    // According to Android, 0,0 is only the placeholder before a search.
    return if (p[0] == 0.0 && p[1] == 0.0) null else GeoTarget(p)
}

private const val MAX_TEXT = 200

private fun point(m: MatchResult) = onEarth(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())

/** Null for what is no point on earth, NaN too. */
fun onEarth(lat: Double, lon: Double): LatLon? = if (lat in -90.0..90.0 && lon in -180.0..180.0) listOf(lat, lon) else null
