package io.github.norobb.longcut

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.data.addressOnly
import io.github.norobb.longcut.data.contactQuery
import io.github.norobb.longcut.data.linkPoint
import io.github.norobb.longcut.data.longLink
import io.github.norobb.longcut.data.mapLink
import io.github.norobb.longcut.data.mapTarget
import io.github.norobb.longcut.data.MAX_FILE
import io.github.norobb.longcut.data.parsePlaces
import io.github.norobb.longcut.data.placeText
import io.github.norobb.longcut.data.placesGpx
import io.github.norobb.longcut.data.sharedPlace
import io.github.norobb.longcut.data.shortLink
import io.github.norobb.longcut.data.suggestions
import io.github.norobb.longcut.geo.GeoTarget
import io.github.norobb.longcut.ui.place.around
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesFileTest {
    private val castle = listOf(38.8436, 0.1108)
    private val kml = """<?xml version="1.0"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>List</name>
        <Placemark><name>Castell &amp; more</name><address>Dénia</address><Point><coordinates> 0.1108,38.8436,0 </coordinates></Point></Placemark>
        <Placemark><name>A walk</name><LineString><coordinates>0,1 2,3</coordinates></LineString></Placemark></Document></kml>"""

    @Test fun kmlAndKmz() {
        val a = parsePlaces(kml.encodeToByteArray())!!.places.single()
        assertEquals(Hit("Castell & more", "Dénia", "point", castle), a)
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { it.putNextEntry(ZipEntry("images/x.png")); it.write(1); it.closeEntry(); it.putNextEntry(ZipEntry("doc.kml")); it.write(kml.encodeToByteArray()); it.closeEntry() } }
        assertEquals(a, parsePlaces(zip.toByteArray())!!.places.single())
    }

    @Test fun hugeFilesAreRefused() {
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { it.putNextEntry(ZipEntry("x.png")); it.write(ByteArray(MAX_FILE + 1)); it.putNextEntry(ZipEntry("doc.kml")); it.write(kml.encodeToByteArray()) } }
        assertNull(parsePlaces(zip.toByteArray()))
        assertNull(parsePlaces(("name,lat,lon\nA,1.5,2.5\n" + "\n".repeat(6_000_000)).encodeToByteArray()))
        assertNull(parsePlaces(("{\"features\":" + "[".repeat(4_000_000)).encodeToByteArray()))
    }

    @Test fun ownExportComesBackUnchanged() {
        val list = listOf(Hit("Torre <1> & \"2\"", "Dénia", "point", castle), Hit("B", "", "point", listOf(-33.5, -70.25)))
        assertEquals(list, parsePlaces(placesGpx(list).encodeToByteArray())!!.places)
    }

    @Test fun takeoutSavedPlaces() {
        val json = """{"type":"FeatureCollection","features":[
            {"geometry":{"coordinates":[0.1108,38.8436],"type":"Point"},"properties":{"date":"2026-01-01","location":{"address":"Dénia, Spain","name":"Castell de Dénia"}},"type":"Feature"},
            {"geometry":{"coordinates":[0,0],"type":"Point"},"properties":{"Title":"No position"},"type":"Feature"}]}"""
        val r = parsePlaces(json.encodeToByteArray())!!
        assertEquals(listOf(Hit("Castell de Dénia", "Dénia, Spain", "point", castle)), r.places)
        assertEquals(1, r.without)
    }

    @Test fun takeoutListsSayHowManyLackAPosition() {
        val csv = "\uFEFFTitle,Note,URL,Comment\n\"Castell, Dénia\",\"with \"\"view\"\"\",\"https://www.google.com/maps/place/X/@38.8,0.1,17z/data=!3m1!4b1!4m5!3d38.8436!4d0.1108\",\n" +
            "Bakery,,https://www.google.com/maps/place/Bakery/data=!4m2!3m1!1s0x1:0x2,\n"
        val r = parsePlaces(csv.encodeToByteArray())!!
        assertEquals(listOf(Hit("Castell, Dénia", "with \"view\"", "point", castle)), r.places)
        assertEquals(1, r.without)
        assertEquals("A", parsePlaces("name,lat,lon\nA,1.5,2.5\n".encodeToByteArray())!!.places.single().name)
    }

    @Test fun strangeFilesAreRefusedNotSwallowed() {
        assertNull(parsePlaces(byteArrayOf(1, 2, 3, 4)))
        assertNull(parsePlaces(ByteArray(0)))
        assertNull(parsePlaces("<html><body/></html>".encodeToByteArray()))
        assertNull(parsePlaces("""<!DOCTYPE k [<!ENTITY a "b">]><kml><Placemark><name>&a;</name></Placemark></kml>""".encodeToByteArray()))
        assertNull(parsePlaces("a,b\n1,2".encodeToByteArray()))
        assertTrue(parsePlaces("<kml><Placemark><Point><coordinates>999,999</coordinates></Point></Placemark></kml>".encodeToByteArray())!!.places.isEmpty())
    }

    @Test fun linksNameTheirPoint() {
        assertEquals(castle, linkPoint("https://www.google.com/maps/@38.8436,0.1108,15z"))
        assertEquals(castle, linkPoint("https://maps.google.com/?q=38.8436%2C0.1108"))
        assertEquals(castle, linkPoint("https://www.google.com/maps/search/38.8436,+0.1108"))
        // The pin, not the middle of the view.
        assertEquals(castle, linkPoint("https://www.google.com/maps/place/A/@1.0,2.0,17z/data=!3d38.8436!4d0.1108"))
        assertNull(linkPoint("https://maps.app.goo.gl/abc123"))
        val h = sharedPlace("Castell de Dénia\nhttps://www.google.com/maps/place/A/@38.8436,0.1108,17z")!!
        assertEquals("Castell de Dénia", h.name)
        assertEquals("Mercat Central", sharedPlace("https://www.google.com/maps/place/Mercat+Central/@38.8436,0.1108,17z")!!.name)
        assertNull(sharedPlace("Castell https://maps.app.goo.gl/abc123"))
        // The middle of a search or a way is not the place.
        assertNull(linkPoint("https://www.google.com/maps/dir/A/B/@38.8436,0.1108,9z"))
        assertEquals("Castell de Dénia", mapTarget("https://www.google.com/maps/dir/A/Castell+de+D%C3%A9nia/@38.8436,0.1108,9z/data=!4m2")?.text)
        assertEquals("Castell de Dénia", mapTarget("https://www.google.com/maps/search/?api=1&query=Castell+de+D%C3%A9nia")?.text)
        assertEquals("Castell de Dénia", mapTarget("https://maps.google.com?q=Castell+de+D%C3%A9nia&ftid=0x1:0x2")?.text)
        assertEquals("Castell de Dénia", mapTarget("https://www.google.es/maps/place/Castell+de+D%C3%A9nia/data=!4m2")?.text)
        assertEquals(castle, mapTarget("https://maps.apple.com/?ll=38.8436,0.1108&q=Castell")?.at)
        assertEquals(castle, mapTarget("geo:38.8436,0.1108")?.at)
        // What stands before a short link; where that leads is another question.
        assertEquals("Castell de Dénia, Carrer Major 1, 03700 Dénia", mapTarget("Castell de Dénia\nCarrer Major 1, 03700 Dénia\nhttps://maps.app.goo.gl/abc123")?.text)
        for (s in listOf("https://maps.app.goo.gl/abc123", "https://example.org/?q=1", "Castell de Dénia",
            // Somebody's message is no search text.
            "Termin am Dienstag https://example.org/abc", "Termin https://docs.google.com/document/d/1", "Termin https://www.google.com/search?q=arzt")) assertNull(s, mapTarget(s))
        assertTrue(placeText(h).endsWith("?mlat=38.843600&mlon=0.110800#map=18/38.843600/0.110800"))
    }

    /** Resolves [text] against [answers] and tells what was asked. */
    private fun follow(text: String, vararg answers: Pair<String, String?>): Pair<String, List<String>> {
        val asked = mutableListOf<String>()
        return longLink(text) { asked += it; answers.toMap()[it] } to asked
    }

    @Test fun shortLinksLeadToTheirPlace() {
        val short = "https://maps.app.goo.gl/aB-3_x"
        val pin = "https://www.google.com/maps/place/Castell/@38.8,0.1,17z/data=!3m1!4b1!4m6!3m5!1s0x1:0x2!8m2!3d38.8436!4d0.1108!16s?entry=ttu"
        val (long, asked) = follow("$short?g_st=ic", short to pin)
        assertEquals(pin, long)
        // How it was shared stays here.
        assertEquals(listOf(short), asked)
        assertEquals(castle, mapTarget(long)?.at)
        // The words before it are kept, brackets and a full stop are not part of it, and http is never asked.
        assertEquals("Meet: ($pin).", follow("Meet: (http://maps.app.goo.gl/aB-3_x?g_st=ic).", short to pin).first)
        assertEquals("Castell de Dénia", mapTarget(follow("Castell de Dénia\n$short", short to pin).first)?.text)
        // What the phone app shares has no point, only a name and address.
        val named = "https://www.google.com/maps/place/Friseur+Nichtda,+Rathausmarkt+1,+20095+Hamburg/data=!4m2!3m1!1s0x1:0x2?utm_source=mstt_1"
        assertEquals("Friseur Nichtda, Rathausmarkt 1, 20095 Hamburg", mapTarget(follow(short, short to named).first)?.text)
        val old = "https://goo.gl/maps/abc123"
        assertEquals("Friseur Nichtda,Rathausmarkt 1", mapTarget(follow(old, old to "https://maps.google.com?q=Friseur+Nichtda,Rathausmarkt+1&ftid=0x1:0x2").first)?.text)
        // Google's question about cookies in between is read, not asked.
        val (behind, once) = follow(short, short to "https://consent.google.de/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2F@38.8436,0.1108,17z&gl=DE")
        assertEquals(castle, mapTarget(behind)?.at)
        assertEquals(1, once.size)
        assertEquals(castle, mapTarget("https://www.google.com/url?sa=t&q=https%3A%2F%2Fmaps.google.com%2F%3Fq%3D38.8436%2C0.1108&ust=1")?.at)
    }

    @Test fun onlyGooglesShortLinksAreAsked() {
        val short = "https://maps.app.goo.gl/abc"
        for (to in listOf(null, "https://evil.example/maps", "https://maps.google.com@evil.example/", "https://www.google.com.evil.example/maps", "/maps", "intent://x#Intent;end", "https://www.google.com/search?q=1",
            "https://maps.app.goo.gl.evil.example/abc", "https://consent.google.com/m?continue=https%3A%2F%2Fevil.example%2Fmaps")) {
            assertEquals(short to listOf(short), follow(short, short to to))
        }
        for (s in listOf("https://maps.app.goo.gl/", "https://maps.app.goo.gl@evil.example/abc", "https://goo.gl/abc", "https://evil.example/?u=$short", "https://www.google.com/maps/place/A", "https://share.google/abc", "Castell"))
            assertEquals(s to emptyList<String>(), follow(s))
        // From one short link to the next, but not for ever.
        val other = "https://goo.gl/maps/def"
        assertEquals(short to listOf(short, other, short), follow(short, short to "$other?x=1", other to "http://maps.app.goo.gl/abc"))
        // A link of a shared list is asked for by nobody.
        assertEquals(1, parsePlaces("Title,URL\nBakery,$short\n".encodeToByteArray())!!.without)
        assertEquals(short, shortLink("$short/../x"))
        assertThrows(java.io.IOException::class.java) { longLink(short) { throw java.io.IOException() } }
    }

    @Test fun waysAndViewsNameTheirPoint() {
        fun way(path: String) = mapTarget("https://www.google.com/maps/dir/$path")
        val pins = "data=!4m14!4m13!1m5!1m1!1s0x1:0x2!2m2!1d-0.37!2d39.46!1m5!1m1!1s0x3:0x4!2m2!1d0.1108!2d38.8436!3e0"
        assertEquals(GeoTarget(castle, "Castell de Dénia"), way("Val%C3%A8ncia/Castell+de+D%C3%A9nia/@39,0.1,9z/$pins"))
        // One pair more than stops: which one is the destination is not said.
        assertEquals(GeoTarget(text = "Castell"), way("Castell/@39,0.1,9z/$pins"))
        assertEquals(castle, way("39.46,-0.37/38.8436,+0.1108/")?.at)
        assertEquals(castle, way("?api=1&origin=39.46,-0.37&destination=38.8436,0.1108")?.at)
        assertEquals(castle, linkPoint("https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=38.8436%2C0.1108"))
        assertEquals(castle, linkPoint("https://www.google.com/maps/@?api=1&map_action=map&center=38.8436,0.1108&zoom=12"))
        // The middle of the view in which something is searched.
        assertEquals(GeoTarget(text = "coffee"), mapTarget("https://maps.apple.com/search?query=coffee&center=38.8436,0.1108"))
        // The map link counts, not the first link.
        assertEquals(castle, mapTarget("https://example.org/a and https://maps.google.co.uk/maps?q=38.8436,0.1108")?.at)
        for (s in listOf("https://maps.google.com/?cid=123", "https://www.google.com/maps/@/data=!4m3!11m2!2sabc")) assertNull(s, mapTarget(s))
        assertEquals("https://maps.google.com/?cid=123", mapLink("see https://maps.google.com/?cid=123."))
    }

    /** Any app can send any text, and it is read on the main thread. */
    @Test(timeout = 5_000) fun aMadeUpTextDoesNotStopTheApp() {
        for (s in listOf("https://www.google.com/url?", "https://consent.google.com/")) assertNull(mapLink(s.repeat(200_000 / s.length)))
    }

    @Test fun theAddressAloneIsFoundMoreOften() {
        assertEquals("70 Chemin de Chabrier, Mirmande", addressOnly("La Bastide des Terres, 70 Chemin de Chabrier, 26270 Mirmande, France"))
        assertEquals("Rathausmarkt 1, Hamburg", addressOnly("Friseur Nichtda, Rathausmarkt 1, 20095 Hamburg"))
        assertEquals("Carrer Major 12, Dénia", addressOnly("Bar Pep, Carrer Major, 12, 03700 Dénia, Alicante"))
        assertEquals("Carrer Sant Francesc s/n, Dénia", addressOnly("Castell, Carrer Sant Francesc, s/n, 03700 Dénia"))
        // The name in the middle, an address without one, and no address at all.
        for (s in listOf("56 Circular Rd, Molly Malone's, Singapore", "Rathausmarkt 1, 20095 Hamburg", "Castell de Dénia", "")) assertNull(s, addressOnly(s))
    }

    @Test fun contactAddressesBecomeStreetAndTown() {
        assertEquals("Carrer Major 12, Dénia", contactQuery("Carrer Major 12\n03700 Dénia\nSpain"))
        assertEquals("Rathausmarkt 1, Hamburg", contactQuery("Rathausmarkt 1\n20095 Hamburg"))
        assertEquals("Rathausmarkt 1, 20095 Hamburg", contactQuery("Rathausmarkt 1, 20095 Hamburg"))
        assertEquals("Dam 1, Amsterdam", contactQuery("Dam 1\n1012 JS Amsterdam\nNetherlands"))
        assertEquals("", contactQuery("\n "))
    }

    @Test fun likelyDestinationsFollowTheClock() {
        fun h(name: String, lat: Double) = Hit(name, at = listOf(lat, 0.0))
        val spots = mapOf(Spot.HOME to h("home", 1.0), Spot.WORK to h("work", 2.0))
        val fav = listOf(h("tennis", 3.0))
        val recent = listOf(h("shop", 4.0), h("home again", 1.0001), h("old", 5.0))
        fun names(hour: Int, weekend: Boolean = false, here: List<Double>? = null, n: Int = 9) = suggestions(spots, fav, recent, here, hour, weekend, n).map { it.spot?.name ?: it.hit.name }
        assertEquals(listOf("WORK", "shop", "HOME", "tennis", "old"), names(8))
        assertEquals("HOME", names(18).first())
        assertEquals("shop", names(8, weekend = true).first())
        // Nobody wants to go where one is.
        assertTrue("HOME" !in names(18, here = listOf(1.0, 0.0)))
        assertEquals(2, names(8, n = 2).size)
    }

    @Test fun aBoxAroundHoldsTheCircle() {
        val (s, w, n, e) = around(listOf(60.0, 10.0), 1_000.0)
        assertEquals(2_000.0, (n - s) * 111_195, 1.0)
        assertEquals(2_000.0, (e - w) * 111_195 * 0.5, 1.0)
    }
}
