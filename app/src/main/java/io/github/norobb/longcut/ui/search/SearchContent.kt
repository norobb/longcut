package io.github.norobb.longcut.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.data.AiSearch
import io.github.norobb.longcut.data.CalendarEvent
import io.github.norobb.longcut.data.OnlineHit
import io.github.norobb.longcut.data.Source
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.data.covers
import io.github.norobb.longcut.data.hasLink
import io.github.norobb.longcut.data.mapLink
import io.github.norobb.longcut.data.houseNumber
import io.github.norobb.longcut.data.needsOnline
import io.github.norobb.longcut.data.ofOneKind
import io.github.norobb.longcut.data.vague
import io.github.norobb.longcut.data.webFirst
import io.github.norobb.longcut.ui.sign.speech
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.place.Categories
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.Nearby
import io.github.norobb.longcut.ui.place.nearbyList
import io.github.norobb.longcut.ui.placeIcon
import io.github.norobb.longcut.ui.sign.Bar
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.Waiting
import io.github.norobb.longcut.ui.text
import io.github.norobb.longcut.ui.walk.walkDate
import io.github.norobb.longcut.ui.welcome.text
import kotlin.math.cos
import kotlin.math.hypot

/** The result for the query [q]; on an error the hits are empty. */
data class Found(val q: String, val hits: List<Hit> = emptyList(), val err: Err? = null)

/** What the online search says about the query [q]. */
data class Web(val q: String, val hits: List<OnlineHit> = emptyList(), val busy: Boolean = false, val failed: Boolean = false)

/** How the hits are arranged: [top] is the very address or town the own map lacks, found online; [rest] is the web's other hits. */
data class Ordered(val top: List<OnlineHit>, val local: List<Hit>, val rest: List<OnlineHit>)

/** About 10 km in degrees: further from the street the map found, the same number is somebody else's. */
private const val SAME_PLACE = 0.1

/** The web's hits that are the asked address itself: the number [first] lacks, with its suffix, every word typed, and near it. */
fun exactOnline(q: String, first: Hit?, web: List<OnlineHit>): List<OnlineHit> {
    val wanted = first?.missing?.let(::houseNumber) ?: return emptyList()
    val east = cos(Math.toRadians(first.at[0]))
    return web.filter {
        val street = if (it.hit.kind == "address") it.hit.name else it.hit.area.substringBefore(',')
        houseNumber(street) == wanted && covers(q, it.hit) && hypot(it.hit.at[0] - first.at[0], (it.hit.at[1] - first.at[1]) * east) < SAME_PLACE
    }
}

/** What enter opens. The very address first; a hit that only matches part of the words is never opened blindly. */
internal fun enterTarget(q: String, local: List<Hit>, remote: List<OnlineHit>): Hit? {
    val first = local.firstOrNull()
    exactOnline(q, first, remote).firstOrNull()?.let { return it.hit }
    if (first?.kind == "coordinate") return first
    if (!needsOnline(q, local)) return remote.firstOrNull { it.town && !ofOneKind(local) }?.hit ?: first
    val fits = remote.filter { !it.elsewhere && covers(q, it.hit) }.map { it.hit }
    val number = houseNumber(q)
    if (number != null && remote.isNotEmpty()) {
        // The own map has the very street: the same number in another town is not meant.
        if (first?.missing != null && !first.partial) return null
        // Not every number is one of a house: "Terminal 2".
        return fits.firstOrNull { it.kind == "address" && houseNumber(it.name) == number }
            ?: fits.firstOrNull { it.kind != "address" && houseNumber(it.name)?.first == number.first }
    }
    return fits.firstOrNull()
        ?: remote.firstOrNull()?.hit?.takeIf { vague(q) }
        ?: first?.takeIf { remote.isEmpty() && !it.partial && it.missing == null && !webFirst(q, local) }
}

fun order(q: String, local: List<Hit>, web: Web?): Ordered {
    // While the web is still being asked for a number, the neighbours would pass for the answer.
    if (web?.busy == true && local.firstOrNull()?.missing != null) return Ordered(emptyList(), emptyList(), emptyList())
    val found = web?.hits.orEmpty()
    // "Strand" means the beaches around, though a town far away is called so too.
    val town = found.firstOrNull { it.town && !ofOneKind(local) }
    val top = exactOnline(q, local.firstOrNull(), found) + listOfNotNull(town)
    // If the own results match poorly, only the first ones, otherwise the web would sit far down.
    return Ordered(top, if (found.isEmpty() || !needsOnline(q, local)) local else local.take(3), found - top.toSet())
}

/** The same in one list, with the web's source: for the car, which shows only a few rows. */
fun ranked(q: String, local: List<Hit>, web: Web?): List<Pair<Hit, Source?>> {
    val shown = order(q, local, web)
    val own = shown.local.map { it to null }
    val rest = shown.rest.map { it.hit to it.source }
    return shown.top.map { it.hit to it.source } + if (webFirst(q, local)) rest + own else own + rest
}

class SearchActions(
    val back: () -> Unit = {},
    /** Null = „Mein Standort“, only for the starting point. */
    val pick: (Hit?) -> Unit = {},
    val enter: () -> Unit = {},
    val retry: () -> Unit = {},
    val clearRecents: () -> Unit = {},
    val regions: () -> Unit = {},
    val category: (Category) -> Unit = {},
    val openNow: (Boolean) -> Unit = {},
    val place: (Place) -> Unit = {},
    val onMap: (List<Place>) -> Unit = {},
    /** Tapping a saved place: go there, or set it while it is empty. */
    val spot: (Spot) -> Unit = {},
    val editSpot: (Spot) -> Unit = {},
    val favourite: (Hit) -> Unit = {},
    val editFavourite: (Hit) -> Unit = {},
    val ai: () -> Unit = {},
    /** An address from the phone's contacts. */
    val contact: () -> Unit = {},
    val event: (CalendarEvent) -> Unit = {},
    /** Ask the web about it after all. */
    val askWeb: () -> Unit = {},
    /** The map link that names no place, in the browser. */
    val browser: () -> Unit = {},
    val saved: () -> Unit = {},
    val aiKeys: () -> Unit = {},
    val aiHintClose: () -> Unit = {},
)

/** Destinations in the landscape: they have no details and go through the text search. */
private val SIGHTS = listOf(
    R.string.search_cat_beach to "beach",
    R.string.search_cat_viewpoint to "viewpoint",
    R.string.search_cat_park to "park",
    R.string.search_cat_station to "station",
)

@Composable
fun SearchContent(
    field: TextFieldState,
    found: Found?,
    recents: List<Hit>,
    start: Boolean,
    noRegion: Boolean,
    on: SearchActions,
    nearby: Nearby? = null,
    spots: Map<Spot, Hit> = emptyMap(),
    /** Saved places that match the input. */
    matched: List<Spot> = emptyList(),
    web: Web? = null,
    /** While this very place is being set, there are neither the saved ones nor the kinds. */
    setting: Spot? = null,
    online: Boolean = true,
    favourites: List<Hit> = emptyList(),
    matchedFavourites: List<Hit> = emptyList(),
    /** The AI search for the typed text; null = not offered. */
    ai: AiSearch? = null,
    /** Say that whole sentences need a key. */
    aiHint: Boolean = false,
    /** Somebody's address: it is only looked up on the device until the web is asked for. */
    quiet: Boolean = false,
    /** What the Google calendar says is next; only offered as a destination. */
    events: List<CalendarEvent> = emptyList(),
) {
    val q = field.text.toString()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)).imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Field(field, if (setting != null) R.string.search_hint_spot else if (start) R.string.search_hint_start else R.string.search_hint, on)
            Box(Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 12.dp).padding(horizontal = 24.dp), Alignment.Center) {
                // Old hits stay while the new query is running.
                if (q.isNotBlank() && found != null && found.q != q) Bar()
            }
            LazyColumn(
                Modifier.widthIn(max = 600.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                when {
                    q.isBlank() && nearby != null && !noRegion -> nearbyList(nearby, on.openNow, on.place, on.onMap, on.retry)
                    q.isBlank() && nearby != null -> message(R.string.search_no_region, R.string.search_load_region, on.regions)
                    q.isBlank() -> {
                        idle(field, recents, start, setting, spots, favourites, if (start) emptyList() else events, on, !noRegion && !start)
                        // Without a region and without online search the page finds nothing.
                        if (noRegion && !online) message(R.string.search_no_region, R.string.search_load_region, on.regions)
                    }
                    else -> {
                        ai?.let { aiResults(it, found?.hits.orEmpty().isNotEmpty(), on) }
                        if (aiHint) keyHint(on)
                        if (setting == null) spotRows(matched, spots, matchedFavourites, on)
                        results(q, found, web, noRegion, online, on)
                        if (quiet && online && !hasLink(q) && found?.q == q && needsOnline(q, found.hits)) message(R.string.contact_not_here, R.string.contact_ask_web, on.askWeb)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.results(q: String, found: Found?, web: Web?, noRegion: Boolean, online: Boolean, on: SearchActions) {
    if (found == null) {
        item { Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { Waiting() } }
        return
    }
    if (found.err != null && !noRegion) return message(found.err.text, R.string.retry, on.retry)
    val first = found.hits.firstOrNull()
    val w = web?.takeIf { it.q == q }
    val shown = order(q, found.hits, w)
    fun asking() = item {
        Row(Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Waiting()
            Text(stringResource(R.string.search_online_asking), style = MaterialTheme.typography.labelLarge)
        }
    }
    if (w?.busy == true && first?.missing != null) asking()
    hits(shown.top.map { it.hit }, on.pick) { "${stringResource(R.string.search_online)} · ${shown.top[it].source.title}" }
    first?.missing?.takeIf { shown.top.isEmpty() && w?.busy != true }?.let { m ->
        // For an address the hit is the next best house: say which number it is.
        note {
            if (first.kind == "address") stringResource(R.string.search_missing_near, m.uppercase(), first.name.substringAfterLast(' '))
            else stringResource(R.string.search_missing, m.uppercase())
        }
    }
    fun online() {
        when {
            w == null -> {}
            w.busy -> if (first?.missing == null) asking()
            w.failed -> message(R.string.search_online_failed, R.string.retry, on.retry)
            shown.rest.isNotEmpty() -> {
                note { stringResource(R.string.search_online) }
                hits(shown.rest.map { it.hit }, on.pick) { shown.rest[it].source.title }
            }
        }
    }
    val local = shown.local
    if (webFirst(q, found.hits) && local.isNotEmpty()) {
        // What matches only in part comes after the web, and says so.
        online()
        note { stringResource(R.string.search_partial) }
        hits(local, on.pick)
    } else {
        hits(local, on.pick)
        online()
    }
    if (found.hits.isEmpty() && found.q == q && (w == null || !w.busy && w.hits.isEmpty())) {
        if (w?.failed == true) return
        if (mapLink(q) != null) message(R.string.shared_unknown, R.string.links_browser, on.browser)
        else if (hasLink(q)) message(R.string.shared_unknown)
        else if (noRegion && !online) message(R.string.search_no_region, R.string.search_load_region, on.regions)
        else message(R.string.search_none)
    }
}

/** On top of the map's hits: the row that asks, the wait, what went wrong, or what the AI understood and the places. */
private fun LazyListScope.aiResults(ai: AiSearch, more: Boolean, on: SearchActions) {
    val found = ai.hits
    when {
        ai.busy -> item {
            Row(Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Waiting()
                Text(stringResource(R.string.ai_waiting), style = MaterialTheme.typography.labelLarge)
            }
        }
        found == null -> item {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ai.error?.let {
                    Text(stringResource(it.text), Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Sign.rowan, style = MaterialTheme.typography.titleMedium)
                }
                PlainButton(on.ai, Modifier.fillMaxWidth()) { Text(stringResource(R.string.search_ai)) }
            }
        }
        else -> {
            note { ai.say }
            if (found.isEmpty()) note { stringResource(R.string.search_ai_none) }
            hits(found.map { it.hit }, on.pick) { i ->
                when (found[i].open) {
                    Open.OPEN -> stringResource(R.string.places_open)
                    Open.CLOSED -> stringResource(R.string.places_closed)
                    else -> null
                }
            }
            if (more) note { stringResource(R.string.search_ai_other) }
        }
    }
}

private fun LazyListScope.keyHint(on: SearchActions) = item {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(on.aiKeys, ButtonDefaults.shapes(), Modifier.weight(1f)) { Text(stringResource(R.string.search_ai_key), Modifier.fillMaxWidth()) }
        IconButton(on.aiHintClose) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
    }
}

private fun LazyListScope.note(text: @Composable () -> String) = item {
    Text(
        text(),
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp, bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleMediumEmphasized,
    )
}

/** Home, work and school, then the places saved under own names, as one group. */
private fun LazyListScope.spotRows(list: List<Spot>, spots: Map<Spot, Hit>, favourites: List<Hit>, on: SearchActions) {
    val count = list.size + favourites.size
    itemsIndexed(list) { i, s ->
        val set = spots[s]
        val name = stringResource(s.label)
        SegmentedListItem(
            onClick = { on.spot(s) },
            shapes = ListItemDefaults.segmentedShapes(i, count),
            leadingContent = { Icon(painterResource(s.icon), null, tint = MaterialTheme.colorScheme.primary) },
            supportingContent = { Text(set?.name ?: stringResource(R.string.spot_unset)) },
            trailingContent = if (set == null) null else {
                { IconButton({ on.editSpot(s) }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.spot_edit, name)) } }
            },
            verticalAlignment = Alignment.CenterVertically,
            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        ) { Text(name, style = MaterialTheme.typography.titleMedium) }
    }
    itemsIndexed(favourites) { i, h ->
        SegmentedListItem(
            onClick = { on.favourite(h) },
            shapes = ListItemDefaults.segmentedShapes(list.size + i, count),
            leadingContent = { Icon(painterResource(R.drawable.ic_place), null, tint = MaterialTheme.colorScheme.primary) },
            supportingContent = if (h.area.isEmpty()) null else { { Text(h.area) } },
            trailingContent = { IconButton({ on.editFavourite(h) }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.spot_edit, h.name)) } },
            verticalAlignment = Alignment.CenterVertically,
            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        ) { Text(h.name, style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun Field(field: TextFieldState, hint: Int, on: SearchActions) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        state = field,
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp).widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 64.dp).focusRequester(focus),
        textStyle = MaterialTheme.typography.titleLarge,
        placeholder = { Text(stringResource(hint), style = MaterialTheme.typography.titleLarge) },
        leadingIcon = { IconButton(on.back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
        trailingIcon = if (field.text.isEmpty()) speech { field.setTextAndPlaceCursorAtEnd(it) } else {
            { IconButton({ field.clearText() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear)) } }
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { on.enter() },
        shape = MaterialTheme.shapes.small,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

private fun LazyListScope.idle(field: TextFieldState, recents: List<Hit>, start: Boolean, setting: Spot?, spots: Map<Spot, Hit>, favourites: List<Hit>, events: List<CalendarEvent>, on: SearchActions, categories: Boolean) {
    if (start) item {
        Plate(Modifier.fillMaxWidth().padding(bottom = 8.dp), onClick = { on.pick(null) }) {
            Icon(painterResource(R.drawable.ic_locate), null)
            Text(stringResource(R.string.search_my_location), Modifier.weight(1f))
        }
    }
    if (setting == null) {
        spotRows(Spot.entries, spots, favourites, on)
        item {
            FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                PlainButton(on.contact) {
                    Icon(painterResource(R.drawable.ic_contact), null, Modifier.size(22.dp))
                    Text(stringResource(R.string.contact_pick))
                }
                PlainButton(on.saved) {
                    Icon(painterResource(R.drawable.ic_place), null, Modifier.size(22.dp))
                    Text(stringResource(R.string.car_saved))
                }
            }
        }
        if (events.isNotEmpty()) eventRows(events, on.event)
        if (categories) item { Categories(on.category, SIGHTS.map { (label, _) -> stringResource(label) }) { field.setTextAndPlaceCursorAtEnd(it) } }
    }
    if (recents.isEmpty()) return
    item {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.search_recents),
                Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
            TextButton(on.clearRecents, ButtonDefaults.shapes()) { Text(stringResource(R.string.search_recents_clear)) }
        }
    }
    hits(recents, on.pick)
}

private fun LazyListScope.eventRows(events: List<CalendarEvent>, open: (CalendarEvent) -> Unit) {
    item {
        Text(
            stringResource(R.string.search_calendar),
            Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMediumEmphasized,
        )
    }
    itemsIndexed(events) { i, e ->
        SegmentedListItem(
            onClick = { open(e) },
            shapes = ListItemDefaults.segmentedShapes(i, events.size),
            leadingContent = { Icon(painterResource(R.drawable.ic_clock), null, tint = MaterialTheme.colorScheme.primary) },
            supportingContent = { Text(walkDate(LocalContext.current, e.start, time = !e.allDay) + "\n" + e.place) },
            verticalAlignment = Alignment.CenterVertically,
            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        ) { Text(e.title.ifEmpty { e.query }, style = MaterialTheme.typography.titleMedium) }
    }
}

private fun LazyListScope.hits(hits: List<Hit>, pick: (Hit) -> Unit, source: @Composable (Int) -> String? = { null }) {
    itemsIndexed(hits) { i, h ->
        val distance = h.distM?.let { LocalResources.current.distance(it) }
        // With a large font the distance on the right would take the name's room.
        val below = LocalDensity.current.fontScale > 1.3f
        val sub = listOfNotNull(h.area.ifEmpty { null }, source(i), distance.takeIf { below }).joinToString("\n")
        SegmentedListItem(
            onClick = { pick(h) },
            shapes = ListItemDefaults.segmentedShapes(i, hits.size),
            leadingContent = { Icon(painterResource(placeIcon(h.kind)), null, tint = MaterialTheme.colorScheme.primary) },
            supportingContent = if (sub.isEmpty()) null else { { Text(sub) } },
            trailingContent = if (distance == null || below) null else { { Text(distance, style = MaterialTheme.typography.labelLarge) } },
            verticalAlignment = Alignment.CenterVertically,
            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        ) { Text(h.name, style = MaterialTheme.typography.titleMedium) }
    }
}

private fun LazyListScope.message(text: Int?, action: Int? = null, onAction: () -> Unit = {}) {
    item {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            text?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
            action?.let { PlainButton(onAction, filled = true) { Text(stringResource(it)) } }
        }
    }
}
