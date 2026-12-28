package io.github.norobb.longcut

import io.github.norobb.longcut.data.CalendarEvent
import io.github.norobb.longcut.data.GoogleAccount
import io.github.norobb.longcut.data.eventsUrl
import io.github.norobb.longcut.data.parseEvents
import io.github.norobb.longcut.data.parseProfile
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun item(place: String, start: String = """{"dateTime":"2026-12-29T10:00:00+01:00","timeZone":"Europe/Madrid"}""") =
        """{"summary":"Dentist","location":"$place","start":$start}"""
    private fun parse(vararg items: String) = parseEvents("""{"items":[${items.joinToString()}]}""".encodeToByteArray(), zone)

    @Test fun eventsKeepTimeAndPlace() {
        val at = Instant.parse("2026-12-29T09:00:00Z").toEpochMilli()
        assertEquals(listOf(CalendarEvent("Dentist", "Carrer Major, 12, 03700 Dénia, Alicante, Spain", at, false)), parse(item("Carrer Major, 12, 03700 Dénia, Alicante, Spain")))
        // A whole day begins at midnight here, not in Greenwich.
        assertEquals(Instant.parse("2026-12-30T23:00:00Z").toEpochMilli(), parse(item("Dénia", """{"date":"2026-12-31"}""")).single().start)
    }

    @Test fun onlyEventsThatLeadSomewhere() {
        val none = listOf(
            "", "  ", "https://example.org/a", "www.example.org", "Room 4; https://us02web.zoom.us/j/1", "zoom.us/j/1", "meet.google.com/abc",
            "Microsoft Teams Meeting", "Google Meet", "meet.jit.si/room", "discord.gg/abc",
        )
        assertEquals(emptyList<CalendarEvent>(), parse(*none.map { item(it) }.toTypedArray(), """{"summary":"No place","start":{"date":"2026-12-31"}}""", """{"location":"No start"}"""))
        for (place in listOf("Zoomstraat 3, Utrecht", "Av.Diagonal/Balmes, Barcelona")) assertEquals(place, parse(item(place)).single().place)
        assertEquals(5, parse(*Array(8) { item("Street $it") }).size)
        assertEquals(emptyList<CalendarEvent>(), parseEvents("{}".encodeToByteArray(), zone))
    }

    @Test fun theSearchGetsStreetAndTown() {
        fun query(place: String) = CalendarEvent("Secret", place, 0, false).query
        assertEquals("Café Paris, Rathausstraße 4, Hamburg", query("Café Paris, Rathausstraße 4, 20095 Hamburg, Deutschland"))
        assertEquals("Carrer Major 12, Dénia, Alicante", query("Carrer Major, 12, 03700 Dénia, Alicante, Spain"))
        assertEquals("Restaurante El Faro, Carrer Major 12, Dénia", query("Restaurante El Faro, Carrer Major, 12, 03700 Dénia, Alicante, Spain"))
        assertEquals("Hotel, Via Roma 5, Milano MI", query("Hotel, Via Roma, 5, 20121 Milano MI, Italy"))
        assertEquals("Casa, Carrer de Balmes 10, Eixample, Barcelona", query("Casa, Carrer de Balmes, 10, Eixample, 08007 Barcelona, Spain"))
        assertEquals("Googleplex, 1600 Amphitheatre Pkwy, Mountain View", query("Googleplex, 1600 Amphitheatre Pkwy, Mountain View, CA 94043, USA"))
        assertEquals("Carrer Major 1234, Dénia", query("Carrer Major, 1234, Dénia, Spain"))
        assertEquals("38.84012, 0.10567", query("38.84012, 0.10567"))
        assertEquals("Rathausmarkt 1", query("Rathausmarkt 1"))
    }

    @Test fun twoWeeksFromNow() {
        val url = eventsUrl(Instant.parse("2026-12-28T10:00:00.123Z"))
        assertTrue(url, "timeMin=2026-12-28T10:00:00Z&timeMax=2027-01-11T10:00:00Z&" in url)
    }

    @Test fun profile() {
        fun parse(json: String) = parseProfile(json.encodeToByteArray())
        assertEquals(
            GoogleAccount("Ada", "ada@example.org", "https://lh3.googleusercontent.com/a/x=s96-c"),
            parse("""{"sub":"1","name":"Ada","email":"ada@example.org","picture":"https://lh3.googleusercontent.com/a/x=s96-c"}"""),
        )
        assertEquals(GoogleAccount("ada@example.org", "ada@example.org"), parse("""{"email":"ada@example.org","picture":"https://googleusercontent.com.evil.test/x"}"""))
        assertThrows(IllegalArgumentException::class.java) { parse("""{"name":"Ada"}""") }
    }
}
