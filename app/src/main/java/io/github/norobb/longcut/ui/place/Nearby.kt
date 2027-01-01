package io.github.norobb.longcut.ui.place

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.selected
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.sign.Plate
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.map.ShopCategory
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.ui.detour
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.home.LocationStep
import io.github.norobb.longcut.ui.home.action
import io.github.norobb.longcut.ui.placeIcon
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.SwitchRow
import io.github.norobb.longcut.ui.text
import kotlin.math.hypot
import kotlinx.coroutines.delay
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import io.github.norobb.longcut.ui.sign.Waiting

enum class Category(val label: Int, vararg val cats: String) {
    FOOD(R.string.places_food, "supermarket", "shop=convenience", "shop=greengrocer"),
    BAKERY(R.string.places_bakery, "bakery"),
    CAFE(R.string.places_cafe, "cafe"),
    RESTAURANT(R.string.places_restaurant, "restaurant", "fast_food"),
    PHARMACY(R.string.places_pharmacy, "pharmacy"),
    ATM(R.string.places_atm, "bank"),
    TOILETS(R.string.places_toilets, "toilets"),
    WATER(R.string.places_water, "drinking_water"),
    BIKE(R.string.places_bike, "bike_shop"),
    FUEL(R.string.places_fuel, "fuel"),
    CHARGING(R.string.places_kind_charging, "charging"),
    PARKING(R.string.places_kind_parking, "parking"),
    SHOPS(R.string.places_shops, "shop", "supermarket", "bakery", "bike_shop", "mall"),
}

data class NearbyResult(val places: List<Place> = emptyList(), val err: Err? = null)

/** Selected kind with its result; `result` null = still loading. */
data class Nearby(val category: Category, val openNow: Boolean, val located: Boolean, val result: NearbyResult?, val step: LocationStep? = null)

private val KIND_LABELS = mapOf(
    "supermarket" to R.string.places_kind_supermarket, "bakery" to R.string.places_bakery, "cafe" to R.string.places_cafe,
    "restaurant" to R.string.places_restaurant, "fast_food" to R.string.places_restaurant, "pharmacy" to R.string.places_pharmacy, "bank" to R.string.places_atm,
    "toilets" to R.string.places_toilets, "drinking_water" to R.string.places_water, "bike_shop" to R.string.places_bike,
    "fuel" to R.string.places_fuel, "shop" to R.string.places_kind_shop, "mall" to R.string.places_kind_mall,
    "beach" to R.string.search_cat_beach, "viewpoint" to R.string.search_cat_viewpoint, "ferry" to R.string.places_kind_ferry,
    "lighthouse" to R.string.places_kind_lighthouse, "post" to R.string.places_kind_post, "charging" to R.string.places_kind_charging,
    "parking" to R.string.places_kind_parking, "bike_rental" to R.string.places_kind_bike_rental,
    "tourist_info" to R.string.places_kind_tourist_info, "picnic" to R.string.places_kind_picnic, "playground" to R.string.places_kind_playground,
)

fun kindLabel(kind: String) = KIND_LABELS[kind] ?: R.string.places_kind_other

/** Beaches, toilets and the like often have no name; the kind stands in, so no row or title is empty. */
fun Hit.named(res: Resources) = if (name.isNotBlank()) this else copy(name = res.getString(kindLabel(kind)))
fun Place.title(res: Resources): String = name.ifBlank { brand.ifBlank { res.getString(kindLabel(kind)) } }
fun Place.hit(res: Resources) = Hit(title(res), area, kind, at, distM, id)

private val MARK_KINDS = setOf("cafe", "restaurant", "drinking_water", "toilets")

fun placeMark(p: Place) = Mark(p.at, if (p.kind == "fast_food") "poi-restaurant" else if (p.kind in MARK_KINDS) "poi-${p.kind}" else "shop-${shopIcon(p.kind)}", p.name)

/** With the detour beside the name; crowded labels give way, the picture stays. */
fun Resources.stopMark(s: Stop) = placeMark(s.place).copy(name = "${s.place.title(this)}, ${detour(s)}")

private fun shopIcon(kind: String) = ShopCategory.entries.find { it.name.equals(kind, true) } ?: ShopCategory.OTHER

/** Kinds as a plain list, in two columns at normal font size. `words` only fill the search field. */
@Composable
fun Categories(pick: (Category) -> Unit, words: List<String>, search: (String) -> Unit) {
    val entries: List<Pair<String, () -> Unit>> =
        Category.entries.map { stringResource(it.label) to { pick(it) } } + words.map { it to { search(it) } }
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    Column(Modifier.fillMaxWidth()) {
        entries.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { (label, go) ->
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button, onClick = go).padding(horizontal = 4.dp, vertical = 10.dp), Alignment.CenterStart) {
                        Text(label, style = MaterialTheme.typography.titleMedium)
                    }
                }
                if (row.size < columns) Box(Modifier.weight(1f))
            }
        }
    }
}

private val Open?.label get() = when (this) {
    Open.OPEN -> R.string.places_open
    Open.CLOSED -> R.string.places_closed
    else -> R.string.places_unknown
}

fun LazyListScope.nearbyList(n: Nearby, openNow: (Boolean) -> Unit, pick: (Place) -> Unit, onMap: (List<Place>) -> Unit, retry: () -> Unit) {
    item {
        Column {
            Text(stringResource(n.category.label), Modifier.padding(horizontal = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            SwitchRow(
                stringResource(R.string.places_open_now), n.openNow, openNow, Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                detail = if (n.openNow) stringResource(R.string.places_open_now_detail) else null,
            )
        }
    }
    // Without a position the list is about the middle of the map: say so, and offer the way to one.
    if (!n.located) item {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.places_around_map), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
            n.step?.let { s -> s.access.action?.let { PlainButton(s.go, Modifier.fillMaxWidth(), filled = true) { Text(stringResource(it)) } } }
        }
    }
    val result = n.result
    fun say(text: Int) = item {
        Text(stringResource(text), Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
    }
    when {
        result == null -> item { Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { Waiting() } }
        result.err != null -> {
            say(result.err.text)
            item { PlainButton(retry, Modifier.fillMaxWidth()) { Text(stringResource(R.string.retry)) } }
        }
        result.places.isEmpty() -> say(if (n.openNow) R.string.places_none_open else R.string.places_none)
        else -> {
            item {
                PlainButton({ onMap(result.places) }, Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Icon(painterResource(R.drawable.ic_map), null, Modifier.size(20.dp))
                    Text(stringResource(R.string.places_on_map))
                }
            }
            itemsIndexed(result.places, key = { _, p -> p.id }) { i, p ->
                val res = LocalResources.current
                val below = listOfNotNull(p.distM?.let { res.distance(it) }, if (p.hoursIrrelevant) null else stringResource(p.open.label)).joinToString("\n")
                SegmentedListItem(
                    onClick = { pick(p) },
                    shapes = ListItemDefaults.segmentedShapes(i, result.places.size),
                    leadingContent = { Icon(painterResource(placeIcon(p.kind)), null) },
                    supportingContent = { Text(below) },
                    verticalAlignment = Alignment.CenterVertically,
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                ) { Text(p.title(res), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

/** Index of the place whose marker is at most `reach` pixels from the tap. */
private fun MapLibreMap.nearest(tap: LatLng, at: List<LatLon>, reach: Float): Int? {
    val t = projection.toScreenLocation(tap)
    return at.indices.map { i -> i to projection.toScreenLocation(LatLng(at[i][0], at[i][1])).let { hypot(it.x - t.x, it.y - t.y) } }
        .filter { it.second <= reach }.minByOrNull { it.second }?.first
}

/**
 * Map with the hits: a tap on a marker opens the place view. Above it the kinds, and the search in what the map
 * shows.
 */
@Composable
fun PlacesOverlay(m: AppModel, map: MapState) {
    val places = m.mapPlaces
    BackHandler(m.pages.size == 1, m::closePlaces)
    // After a rotation the map is only there a little later.
    var ready by remember { mutableStateOf(map.map) }
    val density = LocalDensity.current.density
    /** Moved since the last search: what is shown and what is on the screen no longer belong together. */
    var elsewhere by remember { mutableStateOf(false) }
    fun find(c: Category) {
        val box = map.box() ?: return
        elsewhere = false
        // From one's own position where the map shows it, else from its middle.
        val here = m.here?.at?.takeIf { it[0] in box[0]..box[2] && it[1] in box[1]..box[3] }
        m.findIn(c, here ?: map.center ?: return, box)
    }
    LaunchedEffect(places, m.fitPlaces) {
        while (map.map == null) delay(50)
        ready = map.map
        map.inset = intArrayOf((48 * density).toInt(), (120 * density).toInt(), (48 * density).toInt(), (160 * density).toInt())
        // Hits of the map's own part leave it where it is; only a list brings the map to its places.
        if (m.browsing && !m.fitPlaces || places.isEmpty()) return@LaunchedEffect
        map.fit(places.map { it.at } + if (m.browsing) emptyList() else listOfNotNull(m.here?.at))
        m.fitPlaces = false
        delay(1_000)
        elsewhere = false
    }
    // MapLibre reports taps only through the map itself; LongcutMap offers nothing for that.
    DisposableEffect(ready, places) {
        val listener = MapLibreMap.OnMapClickListener { tap ->
            val i = ready?.nearest(tap, places.map { it.at }, 32 * density)
            if (i != null && m.pages.size == 1) m.open(Page.Place(places[i].id))
            i != null
        }
        val moved = MapLibreMap.OnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) elsewhere = true }
        val on = ready
        on?.addOnMapClickListener(listener)
        on?.addOnCameraMoveStartedListener(moved)
        onDispose {
            on?.removeOnMapClickListener(listener)
            on?.removeOnCameraMoveStartedListener(moved)
        }
    }
    DisposableEffect(map) { onDispose { map.inset = intArrayOf(0, 0, 0, 0) } }
    PlacesBar(
        places.size, m.category, m.finding, elsewhere,
        pick = ::find, again = { m.category?.let(::find) }, list = { m.open(Page.Search()) }, close = m::closePlaces,
    )
}

/** Kinds worth looking for on the map, most asked for first. */
private val ON_MAP = listOf(
    Category.RESTAURANT, Category.CAFE, Category.FOOD, Category.BAKERY, Category.FUEL, Category.CHARGING, Category.PARKING, Category.TOILETS,
    Category.WATER, Category.PHARMACY, Category.ATM, Category.SHOPS, Category.BIKE,
)

@Composable
fun PlacesBar(
    count: Int, category: Category? = null, finding: Boolean = false, elsewhere: Boolean = false,
    pick: (Category) -> Unit = {}, again: () -> Unit = {}, list: () -> Unit, close: () -> Unit,
) {
    val board = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                ON_MAP.forEach { c ->
                    val on = c == category
                    PlainButton({ pick(c) }, (if (on) Modifier else Modifier.background(Sign.sheet, board)).semantics { selected = on }, filled = on) { Text(stringResource(c.label)) }
                }
            }
            if (finding) Box(Modifier.background(Sign.sheet, board).padding(horizontal = 16.dp, vertical = 12.dp)) { Waiting() }
            else if (category != null && elsewhere) Plate(onClick = again) { Text(stringResource(R.string.area_search)) }
            else if (category != null && count == 0) Text(
                stringResource(R.string.area_none), Modifier.background(Sign.sheet, board).padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = Sign.ink, style = MaterialTheme.typography.titleMedium,
            )
        }
        Row(Modifier.align(Alignment.BottomCenter).widthIn(max = 600.dp).fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val res = LocalContext.current.resources
            if (count > 0) PlainButton(list, Modifier.weight(1f), filled = true) { Text(res.getQuantityString(R.plurals.places_list, count, count)) }
            PlainButton(close, Modifier.weight(1f), filled = true) { Text(stringResource(R.string.close)) }
        }
    }
}
