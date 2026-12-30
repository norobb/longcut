package io.github.norobb.longcut

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.data.Closing
import io.github.norobb.longcut.data.RoadCell
import io.github.norobb.longcut.data.closableQuery
import io.github.norobb.longcut.data.closing
import io.github.norobb.longcut.data.matching
import io.github.norobb.longcut.data.placesQuery
import io.github.norobb.longcut.data.pageOf
import io.github.norobb.longcut.data.schemaHours
import io.github.norobb.longcut.data.tomtomHours
import io.github.norobb.longcut.ui.place.searches
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoursTest {
    private val park = Hit("Planten un Blomen", kind = "park", at = listOf(53.5612, 9.9823))
    private val answer = """{"elements":[
        {"type":"node","lat":53.5613,"lon":9.9824,"tags":{"name":"Park Café Planten un Blomen","opening_hours":"10:00-18:00"}},
        {"type":"way","center":{"lat":53.5625,"lon":9.9835},"tags":{"name":"Planten un Blomen","opening_hours":"07:00-20:00"}}]}""".encodeToByteArray()

    @Test fun onlyTheSameNameGivesHours() {
        assertEquals("07:00-20:00", matching(park, answer)?.spec)
        assertNull(matching(park.copy(name = "Blomen"), answer))
        assertNull(matching(park.copy(kind = "street"), answer))
        assertNull(matching(park, "not json".encodeToByteArray()))
    }

    @Test fun aWebsiteWithOneSetOfHours() {
        fun page(json: String) = """<html><script type="application/ld+json">$json</script></html>"""
        assertEquals("Mo-Fr 09:00-18:00; Sa 10:00-14:00", schemaHours(page("""{"@graph":[{"@type":"Store","openingHours":["Mo-Fr 09:00-18:00","Sa 10:00-14:00"]}]}""")))
        assertEquals(
            "Mo 09:00-12:00,14:00-24:00; Su off",
            schemaHours(page("""{"openingHoursSpecification":[{"dayOfWeek":"https://schema.org/Monday","opens":"09:00","closes":"12:00"},
                {"dayOfWeek":["Monday"],"opens":"14:00:00","closes":"00:00"},{"dayOfWeek":"Sunday","opens":"00:00","closes":"00:00"}]}""")),
        )
        // Two shops, a season, or nothing: not known.
        assertNull(schemaHours(page("""[{"openingHours":"Mo 09:00-18:00"},{"openingHours":"Mo 10:00-19:00"}]""")))
        assertNull(schemaHours(page("""{"openingHoursSpecification":{"dayOfWeek":"Monday","opens":"09:00","closes":"18:00","validFrom":"2027-01-01"}}""")))
        assertNull(schemaHours("<html>Mo-Fr 9-18</html>"))
        assertEquals("https://example.org/a", pageOf("http://example.org/a;https://b.org"))
        assertNull(pageOf("https://192.168.1.1/"))
    }

    @Test fun tomtomsSevenDays() {
        fun range(a: String, h: Int, b: String, k: Int) = """{"startTime":{"date":"$a","hour":$h,"minute":0},"endTime":{"date":"$b","hour":$k,"minute":0}}"""
        val shop = Hit("Laden", at = listOf(53.55, 9.99))
        val answer = """{"results":[{"poi":{"name":"Laden","openingHours":{"mode":"nextSevenDays","timeRanges":[
            ${range("2027-01-04", 9, "2027-01-04", 18)},${range("2027-01-05", 20, "2027-01-06", 2)}]}},"position":{"lat":53.5501,"lon":9.9901}}]}""".encodeToByteArray()
        assertEquals(
            "Jan 04 09:00-18:00; Jan 05 20:00-26:00; Jan 06 off; Jan 07 off; Jan 08 off; Jan 09 off; Jan 10 off",
            tomtomHours(shop, answer),
        )
        assertNull(tomtomHours(shop.copy(name = "Anderer Laden"), answer))
        // Open around the clock: one range over the whole week.
        val always = """{"results":[{"poi":{"name":"Laden","openingHours":{"timeRanges":[${range("2027-01-04", 0, "2027-01-11", 0)}]}},"position":{"lat":53.55,"lon":9.99}}]}""".encodeToByteArray()
        assertTrue(tomtomHours(shop, always)!!.startsWith("Jan 04 00:00-48:00; Jan 05 00:00-24:00"))
    }

    @Test fun reviewSitesGetTheNameAndArea() {
        val (site, url) = searches("Café Süd", "Hamburg", listOf(53.55, 9.99), "de").first()
        assertEquals("Tripadvisor", site)
        assertEquals("https://www.tripadvisor.com/Search?q=Caf%C3%A9+S%C3%BCd+Hamburg", url)
    }

    @Test fun shutOrClosingSoon() {
        val at = java.time.LocalDateTime.parse("2027-01-04T17:45").toEpochSecond(ZoneOffset.UTC)
        fun on(open: Open, next: String?) = closing(open, next, at, ZoneOffset.UTC)
        assertEquals(Closing(false, "2027-01-04T18:00"), on(Open.OPEN, "2027-01-04T18:00"))
        assertNull(on(Open.OPEN, "2027-01-04T19:00"))
        assertNull(on(Open.OPEN, null))
        assertNull(on(Open.UNKNOWN, null))
        assertEquals(Closing(true, "2027-01-05T07:00"), on(Open.CLOSED, "2027-01-05T07:00"))
    }

    @Test fun onlyBoxesAreAskedFor() {
        // Neither the point nor the name.
        assertTrue("53.5612" !in placesQuery(park.at) && "Blomen" !in placesQuery(park.at))
        assertTrue(placesQuery(park.at).contains("opening_hours|website"))
        val here = RoadCell.containing(park.at)
        assertTrue(closableQuery(listOf(here), listOf(here))!!.startsWith("[out:json]"))
        // A long way: only what lies around its ends.
        val far = (0 until 100).map { RoadCell(here.x + it * 16, here.y) }
        assertEquals(closableQuery(listOf(here), listOf(here)), closableQuery(far, listOf(here)))
        assertNull(closableQuery(emptyList(), emptyList()))
    }
}
