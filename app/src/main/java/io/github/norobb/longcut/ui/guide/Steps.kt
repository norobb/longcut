package io.github.norobb.longcut.ui.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.alternatives
import io.github.norobb.longcut.nav.cameraPoints
import io.github.norobb.longcut.nav.instruction
import io.github.norobb.longcut.nav.label
import io.github.norobb.longcut.nav.metresTo
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.nav.reportsAhead
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.StopSearch
import io.github.norobb.longcut.ui.ahead
import io.github.norobb.longcut.ui.differs
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.title
import io.github.norobb.longcut.ui.placeIcon
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.Waiting

/** What one may want during guidance besides the next turn. */
private enum class Part { TURNS, WAYS, STOPS }

/** All turns, other ways to the same destination and places on the way, in one sheet. */
@Composable
fun MoreSheet(s: GuideState, onClose: () -> Unit, onShare: () -> Unit, onStep: (Int) -> Unit, onFind: (StopSearch) -> Unit) {
    var part by rememberSaveable { mutableStateOf<Part?>(null) }
    val swaps = s.session.swappable
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (part) {
                null -> {
                    item { Entry(R.drawable.ic_list, stringResource(R.string.steps_all)) { part = Part.TURNS } }
                    if (swaps) item { Entry(R.drawable.ic_route, stringResource(R.string.car_ways)) { part = Part.WAYS } }
                    if (swaps) item { Entry(R.drawable.ic_place, stringResource(R.string.car_ahead)) { part = Part.STOPS } }
                    item { Entry(R.drawable.ic_share, stringResource(R.string.share_link)) { onClose(); onShare() } }
                }
                Part.TURNS -> {
                    item { Title(stringResource(R.string.steps_all)) }
                    val from = s.view?.step ?: 0
                    val steps = s.session.route.steps
                    items((from..steps.lastIndex).toList()) { i ->
                        val res = LocalResources.current
                        Entry(steps[i].icon, res.instruction(steps[i]), metresTo(s, steps[i])?.let { res.distance(it) }) { onClose(); onStep(i) }
                    }
                }
                Part.WAYS -> {
                    item { Title(stringResource(R.string.car_ways)) }
                    item { Ways(s, onClose) }
                }
                Part.STOPS -> {
                    item { Title(stringResource(R.string.car_ahead)) }
                    item { Stops(s) { onClose(); onFind(it) } }
                }
            }
            item { Box(Modifier.padding(bottom = 24.dp)) }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = Sign.ink)

@Composable
private fun Entry(icon: Int, text: String, detail: String? = null, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)).heightIn(min = 56.dp).padding(vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(28.dp), tint = Sign.ink)
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.titleMedium, color = Sign.ink)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Sign.post) }
        }
    }
}

@Composable
private fun Ways(s: GuideState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val res = LocalResources.current
    var ways by remember { mutableStateOf<List<Route>?>(null) }
    LaunchedEffect(Unit) { ways = (ctx.applicationContext as App).alternatives(s) }
    val list = ways
    Column {
        if (list == null) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { Waiting() }
        else if (list.isEmpty()) Text(stringResource(R.string.err_no_route), color = Sign.ink, style = MaterialTheme.typography.titleMedium)
        list.orEmpty().forEach { r ->
            val now = r.kind == s.session.route.kind
            val more = if (now) res.getString(R.string.car_way_now) else res.differs(r.durS - (s.view?.leftS ?: r.durS))
            Entry(R.drawable.ic_route, stringResource(r.kind.label), "${res.minutes(r.durS)}, ${res.distance(r.lenM)}, $more") { onClose(); Guide.choose(ctx, r.kind) }
        }
    }
}

/** Reports and cameras first; then what to look for on the way, in words or by kind. */
@Composable
private fun Stops(s: GuideState, onFind: (StopSearch) -> Unit) {
    val res = LocalResources.current
    val kinds = if (s.session.profile == Profile.CAR) listOf(Category.FUEL, Category.CHARGING, Category.PARKING, Category.RESTAURANT, Category.TOILETS)
    else listOf(Category.CAFE, Category.RESTAURANT, Category.BAKERY, Category.FOOD, Category.WATER, Category.TOILETS)
    var text by rememberSaveable { mutableStateOf("") }
    val m = s.view?.state?.m ?: 0.0
    // Looked up again every few hundred metres; in between only the distances change.
    val reports by produceState(emptyList<Pair<LiveEvent, Double>>(), s.traffic, s.session.route, (m / 500).toInt()) { value = reportsAhead(s) }
    Column {
        reports.filter { it.second > m }.take(6).forEach { (e, at) ->
            Entry(R.drawable.ic_warning, stringResource(e.label), listOfNotNull(res.distance(at - m), e.delayS?.takeIf { it >= 60 }?.let { "+" + res.minutes(it.toDouble()) }, e.road).joinToString(", "), null)
        }
        cameraPoints(s.cameras).filter { it.routeM > m }.take(4).forEach { c ->
            Entry(R.drawable.ic_camera, stringResource(R.string.drive_camera), listOfNotNull(res.distance(c.routeM - m), c.limitKmh.takeIf { it > 0 }?.let { "${stringResource(R.string.drive_limit)} ${shown(it)}" }).joinToString(", "), null)
        }
        OutlinedTextField(
            text, { text = it.take(80) }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true, label = { Text(stringResource(R.string.stop_search)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) }, shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (text.isNotBlank()) onFind(StopSearch(q = text.trim())) }),
        )
        kinds.forEach { c -> Entry(placeIcon(c.cats[0]).takeIf { it != R.drawable.ic_place } ?: STOP_ICONS[c] ?: R.drawable.ic_place, stringResource(c.label)) { onFind(StopSearch(c)) } }
    }
}

/** What lies on the way, below the map that shows it too. A row becomes a stop, as its mark does. */
@Composable
fun StopsPanel(s: GuideState, search: StopSearch, onStop: (Place) -> Unit, onClose: () -> Unit) {
    val res = LocalResources.current
    val m = s.view?.state?.m ?: 0.0
    Column(
        Modifier.fillMaxWidth().background(Sign.sheet, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Title(search.kind?.let { stringResource(it.label) } ?: search.q) }
            IconTap(R.drawable.ic_close, stringResource(R.string.close), onClose)
        }
        val found = search.ahead(m).orEmpty()
        if (!search.done) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { Waiting() }
        else if (found.isEmpty()) Text(
            stringResource(if (search.found == null) R.string.stop_unsearched else R.string.car_none_ahead),
            Modifier.padding(top = 8.dp, bottom = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Sign.ink, style = MaterialTheme.typography.titleMedium,
        )
        else LazyColumn {
            item { Text(stringResource(R.string.stop_hint), color = Sign.post, style = MaterialTheme.typography.bodyMedium) }
            items(found) { stop ->
                val p = stop.place
                Entry(placeIcon(p.kind), p.title(res), listOfNotNull(res.ahead(stop, m), p.addr.ifBlank { p.area }.ifBlank { null }).joinToString("\n")) { onStop(p) }
            }
        }
    }
}

private val STOP_ICONS = mapOf(Category.FUEL to R.drawable.ic_fuel, Category.CHARGING to R.drawable.ic_charging, Category.PARKING to R.drawable.ic_parking)
