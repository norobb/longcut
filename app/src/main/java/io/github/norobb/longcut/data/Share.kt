package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.ShareReq
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RoutePoi
import io.github.norobb.longcut.map.cut
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.running
import java.util.Locale

/** What lies this close to a hidden end is cut off (straight-line distance). */
const val TRIM_M = 200.0
/** Below this hardly any way would remain after trimming. */
private const val MIN_LEFT_M = 100.0

/** Metre at which the line is [TRIM_M] away from its start for the first time; null if it never is. */
private fun leaves(line: List<LatLon>, at: DoubleArray): Double? {
    val end = line.first()
    val i = line.indexOfFirst { meters(end, it) >= TRIM_M }
    if (i < 1) return null
    var inside = 0.0
    var outside = 1.0
    repeat(30) {
        val f = (inside + outside) / 2
        val p = listOf(line[i - 1][0] + (line[i][0] - line[i - 1][0]) * f, line[i - 1][1] + (line[i][1] - line[i - 1][1]) * f)
        if (meters(end, p) < TRIM_M) inside = f else outside = f
    }
    return at[i - 1] + outside * (at[i] - at[i - 1])
}

/** What is left when both ends are hidden; null if the way is too short for that. */
private fun inner(line: List<LatLon>): Pair<Double, Double>? {
    if (line.size < 2) return null
    val at = running(line)
    val from = leaves(line, at) ?: return null
    val back = line.asReversed()
    val to = at.last() - (leaves(back, running(back)) ?: return null)
    return if (to - from >= MIN_LEFT_M) from to to else null
}

fun canTrim(line: List<LatLon>) = inner(line) != null

/** On a round trip one end gives away the other. */
fun isLoop(line: List<LatLon>) = line.size > 1 && meters(line.first(), line.last()) < TRIM_M

/** Visible section in metres after trimming. */
fun window(line: List<LatLon>, hideStart: Boolean, hideEnd: Boolean): Pair<Double, Double> {
    val len = running(line).lastOrNull() ?: 0.0
    val (from, to) = inner(line) ?: return 0.0 to len
    val both = isLoop(line) && (hideStart || hideEnd)
    return (if (hideStart || both) from else 0.0) to (if (hideEnd || both) to else len)
}

fun trim(line: List<LatLon>, hideStart: Boolean, hideEnd: Boolean): List<LatLon> {
    val at = running(line)
    val (a, b) = window(line, hideStart, hideEnd)
    return if (a == 0.0 && b == at.lastOrNull()) line else cut(line, at, a, b)
}

/** Highlights that lie neither in the cut-off part nor close to a hidden end. */
fun visiblePois(route: Route, hideStart: Boolean, hideEnd: Boolean): List<RoutePoi> {
    val (a, b) = window(route.line, hideStart, hideEnd)
    val len = running(route.line).lastOrNull() ?: 0.0
    val hidden = listOfNotNull(route.line.firstOrNull().takeIf { a > 0 }, route.line.lastOrNull().takeIf { b < len })
    return route.pois.filter { p -> p.name.isNotBlank() && p.m in a..b && hidden.none { meters(it, p.at) < TRIM_M } }
}

private const val LINKS = "https://norobb.github.io/longcut/go/"
/** The code is stored to about a metre: cut a little more, so no point ends up inside the hidden circle. */
private const val ROUNDING_M = 2.0

fun tripLink(code: String) = "$LINKS#$code"

private val LINK = Regex("""(?:longcut://go/?|https://norobb\.github\.io/longcut/go/?(?:index\.html)?)(?:\?[^#\s]*)?(?:#([A-Za-z0-9_-]*)|(?![\w.-]))""", RegexOption.IGNORE_CASE)

/** The code of a trip link anywhere in `text`; empty for a trip link that lost it, null without such a link. */
fun linkCode(text: String): String? = LINK.find(text)?.let { it.groupValues[1] }

/** What goes into a link: the part the preview shows. A hidden end takes its highlights and, if it is the destination, the title with it. */
fun linkRequest(route: Route, profile: Profile, title: String, hideStart: Boolean, hideEnd: Boolean): ShareReq {
    val len = running(route.line).lastOrNull() ?: 0.0
    val (a, b) = window(route.line, hideStart, hideEnd)
    val cut = a > 0 || b < len
    return ShareReq(
        if (cut) route.copy(pois = visiblePois(route, hideStart, hideEnd)) else route, profile,
        if (b < len) "" else title,
        fromM = if (a > 0) a + ROUNDING_M else null,
        toM = if (b < len) b - ROUNDING_M else null,
    )
}

private fun xml(s: String) = buildString {
    for (c in s) when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&apos;")
        // Control characters are forbidden in XML 1.0.
        else -> if (c >= ' ' || c == '\t' || c == '\n') append(c)
    }
}

private fun at(p: LatLon) = String.format(Locale.ROOT, "lat=\"%.6f\" lon=\"%.6f\"", p[0], p[1])

/** GPX 1.1 without times: waypoints, then one track. */
fun gpx(name: String, line: List<LatLon>, pois: List<RoutePoi>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    append("<gpx version=\"1.1\" creator=\"Longcut\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
    pois.forEach { append("  <wpt ${at(it.at)}><name>${xml(it.name)}</name></wpt>\n") }
    append("  <trk><name>${xml(name)}</name><trkseg>\n")
    line.forEach { append("    <trkpt ${at(it)}/>\n") }
    append("  </trkseg></trk>\n</gpx>\n")
}
