package io.github.norobb.longcut

import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.ui.place.dialable
import io.github.norobb.longcut.ui.place.openable
import io.github.norobb.longcut.ui.place.week
import io.github.norobb.longcut.ui.place.zoneAt
import io.github.norobb.longcut.ui.place.zoneFor
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceTest {
    private val utc = ZoneId.of("UTC")
    private val monday = LocalDate.of(2026, 12, 14)

    /** Plays the core: open within the spans, nothing after that; `unknown` are unreadable days. */
    private fun days(vararg open: Pair<String, String>, unknown: LocalDate? = null) = runBlocking {
        val spans = open.map { LocalDateTime.parse(it.first) to LocalDateTime.parse(it.second) }
        week(monday, utc) { t, _ ->
            val now = LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC)
            val here = spans.firstOrNull { now >= it.first && now < it.second }
            val next = here?.second ?: spans.map { it.first }.firstOrNull { it > now }
            if (now.toLocalDate() == unknown) Place("x", at = listOf(0.0, 0.0), open = Open.UNKNOWN)
            else Place("x", at = listOf(0.0, 0.0), open = if (here != null) Open.OPEN else Open.CLOSED, next = next?.toString())
        }.map { it.spans }
    }

    @Test fun lunchBreakNightAndClosedDay() {
        val w = days(
            "2026-12-14T09:00" to "2026-12-14T13:00", "2026-12-14T16:00" to "2026-12-14T20:00",
            "2026-12-15T18:00" to "2026-12-16T02:00",
        )
        assertEquals(listOf(540 to 780, 960 to 1200), w[0])
        assertEquals(listOf(1080 to 1560), w[1])
        // The night belongs to the previous day, Wednesday itself is closed.
        assertEquals(emptyList<Pair<Int, Int>>(), w[2])
    }

    @Test fun unknownStaysUnknown() {
        val w = days("2026-12-14T09:00" to "2026-12-14T13:00", unknown = monday.plusDays(1))
        assertEquals(listOf(540 to 780), w[0])
        assertNull(w[1])
    }

    @Test fun aroundTheClock() = runBlocking {
        val w = week(monday, utc) { _, _ -> Place("x", at = listOf(0.0, 0.0), open = Open.OPEN) }
        assertEquals(List(7) { listOf(0 to 1440) }, w.map { it.spans })
    }

    @Test fun regionTime() {
        assertEquals("Europe/Madrid", zoneFor("ES", 0.1, utc).id)
        assertEquals("Atlantic/Canary", zoneFor("ES", -15.4, utc).id)
        assertEquals("America/New_York", zoneFor("US", -74.0, utc).id)
        assertEquals("America/Los_Angeles", zoneFor("US", -122.4, utc).id)
        assertEquals(utc, zoneFor("JP", 139.7, utc))
        val regions = listOf(Meta("denia", "Dénia", "ES", listOf(38.5, -0.3, 39.02, 0.26)), Meta("lisbon", "Lisboa", "PT", listOf(38.6, -9.4, 38.9, -9.0)))
        assertEquals("Europe/Lisbon", regions.zoneAt(listOf(38.7, -9.1)).id)
        assertEquals(ZoneId.systemDefault(), regions.zoneAt(listOf(0.0, 0.0)))
    }

    @Test fun onlyNumbersAndWebAddressesLeaveTheApp() {
        assertEquals("+34965780000", dialable("+34 965 78 00 00; +34 600"))
        assertNull(dialable("*#06#"))
        assertNull(dialable("ring the bell"))
        assertNull(openable("javascript:alert(1)"))
        assertNull(openable("intent://x"))
        assertEquals("https://example.org", openable(" https://example.org"))
    }
}
