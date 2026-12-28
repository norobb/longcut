package io.github.norobb.longcut

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.data.contactQuery
import io.github.norobb.longcut.data.linkPoint
import io.github.norobb.longcut.data.MAX_FILE
import io.github.norobb.longcut.data.parsePlaces
import io.github.norobb.longcut.data.placeText
import io.github.norobb.longcut.data.placesGpx
import io.github.norobb.longcut.data.sharedPlace
import io.github.norobb.longcut.data.suggestions
import io.github.norobb.longcut.ui.place.around
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertTrue(placeText(h).endsWith("?mlat=38.843600&mlon=0.110800#map=18/38.843600/0.110800"))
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
