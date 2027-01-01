package io.github.norobb.longcut

import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.ShareReq
import io.github.norobb.longcut.data.TRIM_M
import io.github.norobb.longcut.data.linkCode
import io.github.norobb.longcut.data.linkRequest
import io.github.norobb.longcut.data.tripLink
import io.github.norobb.longcut.map.cut
import kotlin.math.roundToLong
import org.junit.Assert.assertNull
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RoutePoi
import io.github.norobb.longcut.data.canTrim
import io.github.norobb.longcut.data.gpx
import io.github.norobb.longcut.data.trim
import io.github.norobb.longcut.data.visiblePois
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.running
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTest {
    /** About 1.1 km north. */
    private val line = (0..10).map { listOf(38.84 + it * 0.001, 0.1) }
    private val len = running(line).last()

    @Test fun trimCutsTwoHundredMetres() {
        val t = trim(line, hideStart = true, hideEnd = false)
        assertEquals(200.0, meters(line.first(), t.first()), 1.0)
        assertEquals(line.last()[0], t.last()[0], 1e-9)
        assertEquals(len - 400, running(trim(line, true, true)).last(), 1.0)
        assertEquals(line, trim(line, false, false))
    }

    @Test fun loopHidesBothEnds() {
        val loop = line + line.reversed()
        val t = trim(loop, hideStart = true, hideEnd = false)
        assertTrue(meters(loop.first(), t.first()) > 199)
        assertTrue(meters(loop.last(), t.last()) > 199)
    }

    /** Zigzag outside the front door: 600 m of way, but not even 200 m away. */
    @Test fun trimGoesByDistanceNotByPathLength() {
        val home = line.first()
        val near = listOf(home, listOf(38.841, 0.1), home, listOf(38.841, 0.1), home, listOf(38.841, 0.1))
        val t = trim(near + line, hideStart = true, hideEnd = false)
        assertEquals(200.0, meters(home, t.first()), 1.0)
        assertTrue(t.all { meters(home, it) > 199 })
    }

    @Test fun shortRoutesAreNotTrimmed() {
        val short = line.take(3)
        assertFalse(canTrim(short))
        assertEquals(short, trim(short, true, true))
    }

    private fun route(vararg pois: RoutePoi) = Route(Kind.SCENIC, 1.0, len, 0.0, 0.0, 1.0, line, emptyList(), pois = pois.toList())

    @Test fun hiddenPartsKeepNoWaypoints() {
        val r = route(RoutePoi(line[0], 50.0, 0.0, "beach", "Home", 1), RoutePoi(line[5], 550.0, 0.0, "beach", "Middle", 1))
        assertEquals(listOf("Middle"), visiblePois(r, true, false).map { it.name })
        assertEquals(2, visiblePois(r, false, false).size)
    }

    /** The line the core puts into a link (`share::crop`), with its coordinates rounded to 1e-5 degrees. */
    private fun linked(r: Route, req: ShareReq) = running(r.line).let { at -> cut(r.line, at, req.fromM ?: 0.0, req.toM ?: at.last()) }
        .map { p -> p.map { (it * 1e5).roundToLong() / 1e5 } }

    @Test fun aHiddenLinkHasNoPointNearTheHiddenEnd() {
        // Slanted, so that rounding moves the points.
        val slant = (0..30).map { listOf(38.84 + it * 0.000371, 0.1 + it * 0.000293) }
        val r = route(RoutePoi(slant[0], 0.0, 0.0, "beach", "Home", 1), RoutePoi(slant[15], running(slant)[15], 0.0, "beach", "Middle", 1))
            .copy(line = slant)
        for ((start, end) in listOf(true to true, true to false, false to true)) {
            val req = linkRequest(r, Profile.FOOT, "Grandma's house", start, end)
            val line = linked(r, req)
            if (start) assertTrue(line.all { meters(slant.first(), it) >= TRIM_M })
            if (end) assertTrue(line.all { meters(slant.last(), it) >= TRIM_M })
            assertEquals(if (end) "" else "Grandma's house", req.title)
            assertEquals(if (start) listOf("Middle") else listOf("Home", "Middle"), req.route.pois.map { it.name })
        }
        val open = linkRequest(r, Profile.BIKE, "Platja", false, false)
        assertEquals(ShareReq(r, Profile.BIKE, "Platja"), open)
    }

    @Test fun aHiddenLoopLosesBothEndsAndItsTitle() {
        val loop = line + line.reversed()
        val r = route().copy(line = loop)
        val req = linkRequest(r, Profile.FOOT, "Home", true, false)
        assertTrue(linked(r, req).all { meters(loop.first(), it) >= TRIM_M })
        assertEquals("", req.title)
    }

    @Test fun linksAreRecognised() {
        val code = "AXic-_09"
        for (s in listOf(
            "longcut://go/#$code", "longcut://go#$code", tripLink(code), "https://norobb.github.io/longcut/go#$code",
            "Route to the beach\n${tripLink(code)}\n", "HTTPS://Norobb.github.io/longcut/go/?utm=x#$code.",
        )) assertEquals(s, code, linkCode(s))
        // A trip link that lost its code is damaged, not something else.
        assertEquals("", linkCode("https://norobb.github.io/longcut/go/"))
        assertEquals("", linkCode("longcut://go"))
        for (s in listOf("geo:38.8,0.1", "https://norobb.github.io/longcut/", "https://norobb.github.io/longcut/gopher#x", "https://example.org/longcut/go/#x", "Platja"))
            assertNull(s, linkCode(s))
    }

    @Test fun gpxIsEscapedXmlWithRootNumbers() {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            val name = "A & <B> \"C\"\u0001"
            val x = gpx(name, line, listOf(RoutePoi(line[1], 1.0, 0.0, "cafe", name, 1)))
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(x.byteInputStream())
            assertEquals(line.size, doc.getElementsByTagName("trkpt").length)
            assertEquals("A & <B> \"C\"", doc.getElementsByTagName("name").item(0).textContent)
            assertTrue(x.contains("lat=\"38.840000\" lon=\"0.100000\""))
            assertFalse(x.contains("<time"))
        } finally {
            Locale.setDefault(before)
        }
    }
}
