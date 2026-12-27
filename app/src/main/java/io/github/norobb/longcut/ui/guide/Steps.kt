package io.github.norobb.longcut.ui.guide

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.along
import io.github.norobb.longcut.nav.alternatives
import io.github.norobb.longcut.nav.cameraPoints
import io.github.norobb.longcut.nav.instruction
import io.github.norobb.longcut.nav.label
import io.github.norobb.longcut.nav.metresTo
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.nav.troubles
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.title
import io.github.norobb.longcut.ui.placeIcon
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Waiting
import kotlin.math.roundToInt

/** What one may want during guidance besides the next turn. */
private enum class Part { TURNS, WAYS, STOPS }

/** All turns, other ways to the same destination and places on the way, in one sheet. */
@Composable
fun MoreSheet(s: GuideState, onClose: () -> Unit, onShare: () -> Unit, onStep: (Int) -> Unit) {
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
                        Entry(steps[i].turn.icon, res.instruction(steps[i]), metresTo(s, steps[i])?.let { res.distance(it) }) { onClose(); onStep(i) }
                    }
                }
                Part.WAYS -> {
                    item { Title(stringResource(R.string.car_ways)) }
                    item { Ways(s, onClose) }
                }
                Part.STOPS -> {
                    item { Title(stringResource(R.string.car_ahead)) }
                    item { Stops(s, onClose) }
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
            val more = if (now) res.getString(R.string.car_way_now) else ((r.durS - (s.view?.leftS ?: r.durS)) / 60).roundToInt().let { min ->
                if (min == 0) res.getString(R.string.route_same)
                else if (min > 0) res.getString(R.string.route_extra, res.minutes(min * 60.0)) else res.getString(R.string.way_quicker, res.minutes(-min * 60.0))
            }
            Entry(R.drawable.ic_route, stringResource(r.kind.label), "${res.minutes(r.durS)}, ${res.distance(r.lenM)}, $more") { onClose(); Guide.choose(ctx, r.kind) }
        }
    }
}

/** Reports and cameras first; then places of a kind, each of which can become a stop. */
@Composable
private fun Stops(s: GuideState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val res = LocalResources.current
    val kinds = if (s.session.profile == Profile.CAR) listOf(Category.FUEL, Category.CHARGING, Category.PARKING, Category.RESTAURANT, Category.TOILETS)
    else listOf(Category.CAFE, Category.RESTAURANT, Category.BAKERY, Category.FOOD, Category.WATER, Category.TOILETS)
    var kind by rememberSaveable { mutableStateOf<Category?>(null) }
    var found by remember { mutableStateOf<List<Stop>?>(null) }
    LaunchedEffect(kind) {
        found = null
        kind?.let { found = (ctx.applicationContext as App).along(s, it.cats.toList()) }
    }
    val m = s.view?.state?.m ?: 0.0
    Column {
        val k = kind
        if (k == null) {
            troubles(s.traffic, s.session.route.line, m).take(6).forEach { (e, far) ->
                Entry(R.drawable.ic_warning, stringResource(e.label), listOfNotNull(res.distance(far), e.delayS?.takeIf { it >= 60 }?.let { "+" + res.minutes(it.toDouble()) }, e.road).joinToString(", "), null)
            }
            cameraPoints(s.cameras).filter { it.routeM > m }.take(4).forEach { c ->
                Entry(R.drawable.ic_camera, stringResource(R.string.drive_camera), listOfNotNull(res.distance(c.routeM - m), c.limitKmh.takeIf { it > 0 }?.let { "${stringResource(R.string.drive_limit)} ${shown(it)}" }).joinToString(", "), null)
            }
            kinds.forEach { c -> Entry(placeIcon(c.cats[0]).takeIf { it != R.drawable.ic_place } ?: STOP_ICONS[c] ?: R.drawable.ic_place, stringResource(c.label)) { kind = c } }
            return@Column
        }
        val list = found
        if (list == null) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { Waiting() }
        else if (list.isEmpty()) Text(stringResource(R.string.car_none_ahead), Modifier.padding(vertical = 8.dp), color = Sign.ink, style = MaterialTheme.typography.titleMedium)
        else Text(stringResource(R.string.stop_hint), Modifier.padding(bottom = 4.dp), color = Sign.post, style = MaterialTheme.typography.bodyMedium)
        list.orEmpty().forEach { stop ->
            Entry(placeIcon(stop.place.kind), stop.place.title(res), listOfNotNull(res.distance(stop.m - m), stop.place.addr.ifBlank { null }).joinToString(", ")) { onClose(); Guide.stopAt(ctx, stop.place.at) }
        }
        PlainButton({ kind = null }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(stringResource(R.string.back)) }
    }
}

private val STOP_ICONS = mapOf(Category.FUEL to R.drawable.ic_fuel, Category.CHARGING to R.drawable.ic_charging, Category.PARKING to R.drawable.ic_parking)
