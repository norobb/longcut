package io.github.norobb.longcut.ui.place

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.data.Closing
import io.github.norobb.longcut.App
import io.github.norobb.longcut.MainActivity
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.commonsUrl
import io.github.norobb.longcut.data.get
import io.github.norobb.longcut.data.placeRequest
import io.github.norobb.longcut.ui.regions.asking
import io.github.norobb.longcut.data.mangroveUrl
import io.github.norobb.longcut.data.parseCommons
import io.github.norobb.longcut.data.parseReviews
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.PlaceReq
import io.github.norobb.longcut.ui.AppModel
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.norobb.longcut.ui.search.FavouriteDialog
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.settings.ListPage
import io.github.norobb.longcut.ui.settings.header
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import java.time.LocalDate
import androidx.compose.foundation.lazy.items
import java.net.URLEncoder
import io.github.norobb.longcut.data.hoursOf
import io.github.norobb.longcut.data.OSM
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async

/** Alles zu einem Ort; `place` null = lädt noch oder gibt es nicht mehr. */
data class PlaceUi(
    val loading: Boolean = true, val place: Place? = null, val week: List<Day> = emptyList(), val now: LocalDateTime = LocalDateTime.now(),
    /** Who the hours are from, where not OpenStreetMap. */
    val source: String? = null,
)

/** Mit Einzelheiten aus der Region (`id`) oder nur aus einem Treffer (`hit`), etwa aus dem Netz. */
@Composable
fun PlacePage(m: AppModel, id: String, hit: Hit? = null) {
    var ui by remember { mutableStateOf(if (id.isEmpty() && hit != null) PlaceUi(false, hit.asPlace()) else PlaceUi()) }
    val res = LocalResources.current
    val ctx = LocalContext.current
    if (id.isNotEmpty()) LaunchedEffect(id) {
        ui = try {
            val bare = m.core.place(PlaceReq(id))
            if (bare == null) PlaceUi(false) else {
                val zone: ZoneId = m.zone(bare.at)
                val now = System.currentTimeMillis() / 1000
                val local = LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(now), zone)
                val here = m.here?.at
                val p = m.core.place(PlaceReq(id, now, zone.offsetAt(now)))
                val week = if (bare.openingHours.isEmpty()) emptyList() else week(local.toLocalDate(), zone) { t, tz -> m.core.place(PlaceReq(id, t, tz)) }
                PlaceUi(false, p?.copy(distM = here?.let { meters(it, p.at) }), week, local)
            }
        } catch (_: CoreError) {
            PlaceUi(false)
        }
    }
    // Hours the map lacks, from the place's website or TomTom; outside every region from OpenStreetMap too.
    val lacking = ui.place?.takeIf { !it.hoursIrrelevant || it.website.isNotEmpty() || id.isEmpty() }?.takeIf { it.openingHours.isEmpty() && it.name.isNotEmpty() }
    LaunchedEffect(lacking?.id, lacking?.at, m.settings.onlineMap) {
        val bare = lacking ?: return@LaunchedEffect
        val to = Hit(bare.name, kind = bare.kind, at = bare.at, id = bare.id.ifEmpty { null }, countryCode = hit?.countryCode)
        val found = hoursOf(m.core, to, m.regions.orEmpty(), m.settings.onlineMap, m.tomtom.orEmpty(), bare.website) ?: return@LaunchedEffect
        val zone: ZoneId = m.zone(bare.at)
        val now = System.currentTimeMillis() / 1000
        val local = LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(now), zone)
        suspend fun at(t: Long, tz: Int) = try {
            m.core.hours(found.spec, t, tz, found.country, bare.at).let { bare.copy(openingHours = found.spec, open = it.open, next = it.next, distM = ui.place?.distM) }
        } catch (_: CoreError) {
            null
        }
        val here = at(now, zone.offsetAt(now)) ?: return@LaunchedEffect
        ui = PlaceUi(false, here, week(local.toLocalDate(), zone) { t, tz -> at(t, tz) }, local, found.source.takeIf { it != OSM })
    }
    val p = ui.place
    val away = !m.settings.onlineMap && p != null && m.regions?.none { it.contains(p.at) } == true
    val loader = (ctx.applicationContext as App).regionLoader
    var media by remember { mutableStateOf<Media?>(null) }
    val wanted = m.settings.onlinePlaces
    LaunchedEffect(p?.at, wanted) {
        if (p == null || !wanted) return@LaunchedEffect
        val name = p.title(res)
        media = Media()
        fun <T> ask(url: String, read: (ByteArray) -> List<T>): List<T>? =
            try { get(url, 2 * 1024 * 1024)?.let(read).orEmpty() } catch (_: IOException) { null }
        // The kind standing in for a missing name says nothing about a photo.
        val own = name.takeIf { it != res.getString(kindLabel(p.kind)) }.orEmpty()
        val photos = async(Dispatchers.IO) { ask(commonsUrl(p.at)) { parseCommons(it, own) } }
        val reviews = async(Dispatchers.IO) { ask(mangroveUrl(p.at)) { parseReviews(it, name) } }
        photos.await().let { media = media?.copy(photos = it, failed = it == null) }
        reviews.await().let { media = media?.copy(reviews = it, failed = media?.failed == true || it == null) }
    }

    val favourite = p?.let { place -> m.store.favourites().firstOrNull { it.at == place.at } }
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming && p != null) FavouriteDialog(
        favourite?.name ?: p.title(res), favourite != null,
        save = { m.store.setFavourite(p.at, p.hit(res).copy(name = it)); naming = false },
        delete = { m.store.setFavourite(p.at, null); naming = false },
        close = { naming = false },
    )

    PlaceContent(
        ui, back = m::back,
        favourite = favourite?.name, onFavourite = { naming = true },
        go = { ui.place?.let { m.goTo(hit ?: it.hit(res)) } },
        call = { open(ctx, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null))) },
        web = { open(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(it))) },
        outside = if (away) Outside(
            loader.catalog, loader.offers.firstOrNull { !it.tooNew && it.covers(p!!.at) },
            placeRequest(p!!.at).takeIf { r -> loader.offers.none { it.covers(r.at!!) } }, asking(m, loader.offers),
        ) else null,
        media = media,
        extra = ExtraActions(
            live = { m.update { it.copy(onlineMap = true) } },
            look = loader::refresh,
            download = { loader.onChange = { m.reloadRegions() }; loader.start(it); m.open(Page.Regions) },
            otherApp = {
                val at = "${p!!.at[0]},${p.at[1]}"
                val view = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$at?q=$at(${Uri.encode(p.title(res))})"))
                // Nicht wieder bei sich selbst landen.
                open(ctx, Intent.createChooser(view, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(ctx, MainActivity::class.java))))
            },
            google = {
                val q = if (p!!.name.isEmpty()) "${p.at[0]},${p.at[1]}" else listOf(p.title(res), p.addr, p.area).filter { it.isNotEmpty() }.joinToString(", ")
                open(ctx, inBrowser("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(q)))
            },
            web = { open(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(it))) },
        ),
    )
}

private fun Hit.asPlace() = Place(id = "", name = name, kind = kind, area = area, at = at, distM = distM)

private fun meters(a: List<Double>, b: List<Double>) = FloatArray(1).also { android.location.Location.distanceBetween(a[0], a[1], b[0], b[1], it) }[0].toDouble()

/** For a map link: without the selector it could come straight back to this app. */
internal fun inBrowser(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
    selector = Intent(Intent.ACTION_VIEW, Uri.parse("https://")).addCategory(Intent.CATEGORY_BROWSABLE)
}

private fun open(ctx: Context, i: Intent) {
    try { ctx.startActivity(i) } catch (_: ActivityNotFoundException) { Toast.makeText(ctx, R.string.places_no_app, Toast.LENGTH_LONG).show() }
}

internal fun time(t: LocalTime, locale: Locale): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(t)

/** „18:00“, „morgen um 09:00“ oder „Montag um 09:00“. */
@Composable
private fun whenText(t: LocalDateTime, today: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val clock = time(t.toLocalTime(), locale)
    return when (t.toLocalDate()) {
        today -> clock
        today.plusDays(1) -> stringResource(R.string.places_tomorrow, clock)
        else -> stringResource(R.string.places_on_day, DateTimeFormatter.ofPattern(if (t.toLocalDate() < today.plusDays(7)) "EEEE" else "d MMMM", locale).format(t), clock)
    }
}

/** Offen-Stand als Satz; null, wo Zeiten niemand erwartet. Unbekannt ist nicht geschlossen. */
@Composable
private fun sentence(p: Place, today: LocalDate): String? {
    if (p.hoursIrrelevant) return null
    val next = localTime(p.next)
    return when (p.open) {
        Open.OPEN -> when {
            next != null -> stringResource(R.string.places_open_until, whenText(next, today))
            p.openingHours == "24/7" -> stringResource(R.string.places_open_always)
            else -> stringResource(R.string.places_open_sentence)
        }
        Open.CLOSED -> if (next != null) stringResource(R.string.places_opens, whenText(next, today)) else stringResource(R.string.places_closed_sentence)
        else -> stringResource(if (p.openingHours.isEmpty()) R.string.places_hours_missing else R.string.places_hours_unread)
    }
}

/** Hinweis auf der Routenansicht; `next` ist die Ortszeit der nächsten Öffnung oder leer. */
@Composable
fun closedText(next: String): String {
    val t = localTime(next) ?: return stringResource(R.string.places_closed_arrival)
    return stringResource(R.string.places_closed_arrival_opens, whenText(t, LocalDate.now()))
}

@Composable
fun closingText(c: Closing): String =
    if (c.shut) closedText(c.next)
    else stringResource(R.string.places_closes_soon, localTime(c.next)?.let { whenText(it, LocalDate.now()) }.orEmpty())

private val WHEELCHAIR = mapOf("yes" to R.string.places_wheelchair_yes, "limited" to R.string.places_wheelchair_limited, "no" to R.string.places_wheelchair_no)

@Composable
fun PlaceContent(
    ui: PlaceUi, back: () -> Unit = {}, go: () -> Unit = {}, call: (String) -> Unit = {}, web: (String) -> Unit = {},
    outside: Outside? = null, media: Media? = null, extra: ExtraActions = ExtraActions(),
    /** The name this place is saved under. */
    favourite: String? = null, onFavourite: () -> Unit = {},
) {
    val res = LocalResources.current
    val p = ui.place
    ListPage(p?.title(res).orEmpty(), back) {
        if (p == null) {
            if (!ui.loading) item { Text(stringResource(R.string.places_gone), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium) }
            return@ListPage
        }
        item {
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val kind = stringResource(kindLabel(p.kind))
                // Bei sonstigen Läden sagt erst der OSM-Wert, was es dort gibt.
                val detail = p.sub.takeIf { p.kind == "shop" && it.startsWith("shop=") }?.removePrefix("shop=")?.replace('_', ' ')
                // Ohne Namen steht die Art schon als Titel da.
                val line = if (detail == null) kind else stringResource(R.string.places_shop_of, detail)
                if (line != p.title(res) && line != stringResource(R.string.places_kind_other)) Text(line, style = MaterialTheme.typography.bodyLarge, color = Sign.post)
                listOf(p.addr, p.area).filter { it.isNotEmpty() }.distinct().forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                sentence(p, ui.now.toLocalDate())?.let {
                    val known = p.open == Open.OPEN || p.open == Open.CLOSED
                    Text(
                        it, Modifier.padding(top = 8.dp), style = if (known) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge,
                        color = when (p.open) { Open.OPEN -> Sign.moss; Open.CLOSED -> Sign.rowan; else -> Sign.post },
                    )
                }
            }
        }
        // Ohne Region gibt es keinen Weg dorthin.
        if (outside != null) outside(outside, extra) else item {
            Plate(Modifier.fillMaxWidth().padding(vertical = 12.dp), onClick = go) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.places_route))
                    p.distM?.let { Text(stringResource(R.string.places_away, res.distance(it)), style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        item {
            PlainButton(onFavourite, Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text(if (favourite == null) stringResource(R.string.fav_save) else stringResource(R.string.fav_saved, favourite))
            }
        }
        val phone = dialable(p.phone)
        val site = openable(p.website)
        if (phone != null) item {
            PlainButton({ call(phone) }, Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(stringResource(R.string.places_call, p.phone.substringBefore(';').trim())) }
        }
        if (site != null) item {
            PlainButton({ web(site) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.places_website, Uri.parse(site).host.orEmpty())) }
        }
        WHEELCHAIR[p.wheelchair]?.let { item { Text(stringResource(it), Modifier.padding(horizontal = 4.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge) } }
        if (p.openingHours.isNotEmpty()) hours(ui, p)
        media?.let { photos(it, extra) }
        reviews(media, extra)
        if (p.name.isNotEmpty()) lookUp(p, web)
    }
}

/** More reviews than any free source hands to apps (Google has its button above): the sites themselves, opened on a tap. */
private fun LazyListScope.lookUp(p: Place, web: (String) -> Unit) {
    header { stringResource(R.string.places_elsewhere) }
    items(searches(p.name, p.area, p.at, Locale.getDefault().language)) { (site, url) ->
        PlainButton({ web(url) }, Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(site) }
    }
}

internal fun searches(name: String, area: String, at: List<Double>, language: String): List<Pair<String, String>> {
    fun q(s: String) = URLEncoder.encode(s.trim(), "UTF-8")
    val wide = language.takeIf { it.length == 2 } ?: "en"
    return listOf(
        "Tripadvisor" to "https://www.tripadvisor.com/Search?q=${q("$name $area")}",
        "Yelp" to "https://www.yelp.com/search?find_desc=${q(name)}&find_loc=${q(area.ifEmpty { "${at[0]},${at[1]}" })}",
        "Wikipedia" to "https://$wide.wikipedia.org/w/index.php?search=${q(name)}",
    )
}

private fun LazyListScope.hours(ui: PlaceUi, p: Place) {
    header { stringResource(R.string.places_hours) }
    val read = ui.week.any { it.spans != null }
    if (read) ui.week.forEach { day -> item { DayRow(day, ui.now.toLocalDate()) } }
    // Was der Kern nicht sicher liest, steht so da, wie es eingetragen ist.
    if (!read || ui.week.any { it.spans == null } || p.open == Open.UNKNOWN) item {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.places_hours_raw), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
            Text(p.openingHours, style = MaterialTheme.typography.bodyLarge)
        }
    }
    ui.source?.let { from -> item { Text(stringResource(R.string.places_hours_source, from), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Sign.post) } }
}

@Composable
private fun DayRow(day: Day, today: LocalDate) {
    val locale = LocalConfiguration.current.locales[0]
    val name = if (day.date == today) stringResource(R.string.places_today) else DateTimeFormatter.ofPattern("EEEE", locale).format(day.date)
    fun clock(min: Int) = if (min == 1440) "24:00" else time(LocalTime.of(min / 60 % 24, min % 60), locale)
    val hours = when {
        day.spans == null -> stringResource(R.string.places_day_unknown)
        day.spans.isEmpty() -> stringResource(R.string.places_closed)
        day.spans == listOf(0 to 1440) -> stringResource(R.string.places_all_day)
        else -> day.spans.joinToString("\n") { "${clock(it.first)}–${clock(it.second)}" }
    }
    val m = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 6.dp)
    val style = if (day.date == today) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge
    // Bei großer Schrift untereinander, sonst bricht die Uhrzeit mitten durch.
    if (LocalDensity.current.fontScale > 1.3f) Column(m) { Text(name, style = style); Text(hours, style = style) }
    else Row(m) { Text(name, Modifier.weight(1f), style = style); Text(hours, style = style) }
}
