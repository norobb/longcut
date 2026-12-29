package io.github.norobb.longcut.ui.place

import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.PlaceReq
import io.github.norobb.longcut.core.PlacesReq
import io.github.norobb.longcut.ui.home.contains
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Die Region nennt nur ihr Land. shortcut: eine Zone je Land (Spanien mit Kanaren), sonst die des
 * Geräts; mehr erst, wenn das Kartenpaket die Zone mitbringt.
 */
fun zoneFor(country: String, lon: Double, device: ZoneId): ZoneId = when (country) {
    "DE", "AT", "CH", "FR", "IT", "NL", "BE", "DK", "PL", "CZ" -> ZoneId.of("Europe/Berlin")
    "ES" -> ZoneId.of(if (lon < -13) "Atlantic/Canary" else "Europe/Madrid")
    "GB", "IE" -> ZoneId.of("Europe/London")
    "PT" -> ZoneId.of("Europe/Lisbon")
    "TR" -> ZoneId.of("Europe/Istanbul")
    // shortcut: gilt für die angebotenen Städte an den Küsten; die Zeitzone gehört ins Paket, sobald eine dazwischen kommt.
    "US" -> ZoneId.of(if (lon < -100) "America/Los_Angeles" else "America/New_York")
    else -> device
}

/** Time zone at a point; without a region there, that of the device. */
fun List<Meta>.zoneAt(at: LatLon): ZoneId = zoneFor(firstOrNull { it.contains(at) }?.country.orEmpty(), at[1], ZoneId.systemDefault())

fun ZoneId.offsetAt(unix: Long): Int = rules.getOffset(java.time.Instant.ofEpochSecond(unix)).totalSeconds

/** Die nächsten Orte einer Art. Mehrere Kern-Abfragen, wenn die Art aus mehreren Kategorien besteht. */
suspend fun nearby(core: Core, cat: Category, at: LatLon, openOnly: Boolean, now: Long, zone: ZoneId): List<Place> =
    cat.cats.flatMap { core.places(PlacesReq(at, it, now.takeIf { openOnly }, now, zone.offsetAt(now))) }
        .distinctBy { it.id }.sortedBy { it.distM }.take(50)

/** Of a kind in a box (south, west, north, east), nearest to [at] first; with [withinM] only up to that far. */
suspend fun inBox(core: Core, cat: Category, at: LatLon, box: List<Double>, openOnly: Boolean, now: Long, zone: ZoneId, withinM: Double = Double.MAX_VALUE): List<Place> =
    cat.cats.flatMap { core.places(PlacesReq(at, it, now.takeIf { openOnly }, now, zone.offsetAt(now), limit = 100, bbox = box)) }
        .distinctBy { it.id }.filter { (it.distM ?: 0.0) <= withinM }.sortedBy { it.distM }.take(100)

/** The square around a point that holds a circle of [r] metres. */
fun around(at: LatLon, r: Double): List<Double> {
    val n = r / 111_195.0
    val e = n / kotlin.math.cos(Math.toRadians(at[0])).coerceAtLeast(0.01)
    return listOf(at[0] - n, at[1] - e, at[0] + n, at[1] + e)
}

/** Ortszeit, zu der das Ziel wieder öffnet (leer: unbekannt), wenn es bei der Ankunft sicher zu ist; sonst null. */
suspend fun closedOnArrival(core: Core, id: String, durS: Double, zone: ZoneId, now: Long = System.currentTimeMillis() / 1000): String? {
    val t = now + durS.toLong()
    val p = try { core.place(PlaceReq(id, t, zone.offsetAt(t))) } catch (_: CoreError) { null }
    return if (p?.open == Open.CLOSED) p.next.orEmpty() else null
}

fun localTime(next: String?): LocalDateTime? = next?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }

/** Ein Tag der Wochenübersicht in Minuten ab Mitternacht; `spans` null = unbekannt, leer = zu. */
data class Day(val date: LocalDate, val spans: List<Pair<Int, Int>>?)

private const val MIDNIGHT = 1440

/**
 * Wochenzeiten allein aus den Antworten des Kerns: ab Mitternacht von Wechsel zu Wechsel.
 * So gibt es nur eine Stelle, die `opening_hours` versteht, und Feiertage zählen mit.
 */
suspend fun week(today: LocalDate, zone: ZoneId, ask: suspend (time: Long, tzS: Int) -> Place?): List<Day> =
    (0L until 7).map { today.plusDays(it) }.map { date -> Day(date, daySpans(date, zone, ask)) }

private suspend fun daySpans(date: LocalDate, zone: ZoneId, ask: suspend (Long, Int) -> Place?): List<Pair<Int, Int>>? {
    val offset = ZoneOffset.ofTotalSeconds(zone.offsetAt(date.atTime(12, 0).atZone(zone).toEpochSecond()))
    val midnight = date.atStartOfDay()
    val start = midnight.toEpochSecond(offset)
    val spans = mutableListOf<Pair<Int, Int>>()
    var from = 0
    // Mehr Wechsel als das hat kein Tag; schützt vor einer Antwort, die nicht vorankommt.
    repeat(12) {
        val p = ask(start + from * 60L, offset.totalSeconds)
        if (p?.open == null || p.open == Open.UNKNOWN) return null
        val next = localTime(p.next)?.let { java.time.Duration.between(midnight, it).toMinutes().toInt() }
        if (p.open == Open.OPEN) {
            // Ohne Ende: rund um die Uhr, sofern schon um Mitternacht offen; sonst ist das Ende unbekannt.
            if (next == null) return if (from == 0) listOf(0 to MIDNIGHT) else null
            // Der Rest einer Nacht gehört zum Vortag und steht dort schon.
            if (!(from == 0 && next <= 6 * 60)) spans += from to if (next >= 2 * MIDNIGHT) MIDNIGHT else next
        }
        if (next == null || next >= MIDNIGHT || next <= from) return spans
        from = next
    }
    return null
}

/** Nur eine Nummer, die man wählen kann; alles andere in dem Feld ist fremder Text. */
fun dialable(phone: String): String? = phone.substringBefore(';').trim()
    .takeIf { n -> n.all { it.isDigit() || it in "+ ()./-" } && n.count(Char::isDigit) >= 3 }
    ?.filter { it.isDigit() || it == '+' }

fun openable(url: String): String? = url.trim().takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }

private val WITH_HOURS = setOf(
    "supermarket", "bakery", "cafe", "restaurant", "fast_food", "ice_cream", "bar", "pharmacy", "bank", "bike_shop", "bike_rental", "fuel",
    "shop", "mall", "market", "museum", "gallery", "library", "zoo", "theme_park", "swimming", "tourist_info", "post", "doctor", "cinema", "castle",
)

/** Strand, Brunnen oder Platz haben keine Zeiten; „unbekannt“ wäre dort nur Lärm. */
val Place.hoursIrrelevant get() = openingHours.isEmpty() && kind !in WITH_HOURS
