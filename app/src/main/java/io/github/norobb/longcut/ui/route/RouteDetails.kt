package io.github.norobb.longcut.ui.route

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.clickable
import io.github.norobb.longcut.ui.height
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.ui.welcome.DescribeWay
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Warn
import io.github.norobb.longcut.ui.Plan
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.beautyColor
import io.github.norobb.longcut.ui.clock
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.placeIcon
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.selection.selectableGroup
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.KindPlate
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.PostColumn

@Composable
internal fun RouteBody(plan: Plan, actions: PlanActions, startTimeOpen: Boolean, closed: String? = null, pushShown: Boolean = false) {
    val route = plan.route ?: return
    val found = pluralStringResource(R.plurals.route_found, plan.routes.size, plan.routes.size)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = found })
        Choice(plan, actions.pick)
        ArriveBy(plan.arriveBy, actions.arriveBy, startTimeOpen)
    }
    closed?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium) }
    Warnings(route.warn, route.pushM, pushShown, actions.showPush.takeIf { route.pushM > 0 })
    Details(route, round = false)
    actions.describe?.let { DescribeWay(route, it) }
}

/** A received trip: the one route, and whether this phone has a map for it. */
@Composable
internal fun SharedBody(plan: Plan, actions: PlanActions, noMap: Boolean, pushShown: Boolean) {
    val route = plan.route ?: return
    Choice(plan, actions.pick)
    if (noMap) Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.trip_no_map), style = MaterialTheme.typography.titleMedium)
        PlainButton(actions.regions) {
            Icon(painterResource(R.drawable.ic_download), null, Modifier.size(20.dp))
            Text(stringResource(R.string.trip_get_map))
        }
    }
    Warnings(route.warn, route.pushM, pushShown, actions.showPush.takeIf { route.pushM > 0 })
    Details(route, round = route.kind == Kind.ROUND)
}

/** Schönste, Ausgewogen, Direkt als Schilder am Pfosten; das gewählte zeigt los. */
@Composable
private fun Choice(plan: Plan, pick: (Int) -> Unit) {
    PostColumn(Modifier.selectableGroup(), gap = 0.dp) {
        val short = LocalConfiguration.current.screenHeightDp < 480 && LocalDensity.current.fontScale <= 1.3f
        val gap = if (short) 4.dp else 8.dp
        Column(Modifier.padding(vertical = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            plan.routes.forEachIndexed { i, route ->
                KindPlate(route.kind, i == plan.picked, { pick(i) }, compact = true) { Option(route, plan.routes, short) }
            }
        }
    }
}

@Composable
private fun RowScope.Option(route: Route, all: List<Route>, short: Boolean) {
    val res = LocalResources.current
    val ctx = LocalContext.current
    val arrival = remember(route) { clock(ctx, System.currentTimeMillis() + (route.durS * 1000).toLong()) }
    val extra = extraMinutes(route, all)
    val spoken = stringResource(R.string.route_arrive_at, arrival)
    val name: @Composable () -> Unit = { Text(stringResource(route.kind.label), style = MaterialTheme.typography.titleMedium) }
    val way: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(res.distance(route.lenM), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.route_at, arrival), Modifier.semantics { contentDescription = spoken }, style = MaterialTheme.typography.bodyMedium)
        }
        if (route.pushM >= 50) Text(stringResource(R.string.route_push_dist, res.distance(route.pushM)), style = MaterialTheme.typography.bodyMedium)
    }
    val time: @Composable () -> Unit = {
        BigTime(res.minutes(route.durS))
        extra?.let {
            Text(if (it <= 0) stringResource(R.string.route_same) else stringResource(R.string.route_extra, res.minutes(it * 60.0)), style = MaterialTheme.typography.titleSmall)
        }
    }
    if (short && route.pushM < 50) {
        Text(stringResource(route.kind.label), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Text(res.distance(route.lenM), style = MaterialTheme.typography.bodyMedium)
        Text(res.minutes(route.durS), Modifier.semantics { stateDescription = spoken }, style = MaterialTheme.typography.titleMedium)
    } else if (LocalDensity.current.fontScale > 1.3f) {
        Column(Modifier.weight(1f)) {
            name()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) { time() }
            way()
        }
    } else {
        Column(Modifier.weight(1f)) { name(); way() }
        Column(horizontalAlignment = Alignment.End) { time() }
    }
}

/** Zahlen groß, Einheiten klein: „36“ liest sich auf einen Blick, „min“ braucht keinen Platz. */
@Composable
internal fun BigTime(text: String, modifier: Modifier = Modifier) {
    val number = MaterialTheme.typography.headlineLargeEmphasized.toSpanStyle()
    Text(
        buildAnnotatedString {
            append(text)
            Regex("\\d+").findAll(text).forEach { addStyle(number, it.range.first, it.range.last + 1) }
        },
        modifier, style = MaterialTheme.typography.titleSmallEmphasized, textAlign = TextAlign.Center,
    )
}

@Composable
private fun ArriveBy(by: Long?, set: (Long?) -> Unit, startOpen: Boolean) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    val ctx = LocalContext.current
    if (by == null) {
        PlainButton({ open = true }) {
            Icon(painterResource(R.drawable.ic_clock), null, Modifier.size(20.dp))
            Text(stringResource(R.string.route_arrive_set))
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlainButton({ open = true }, Modifier.weight(1f, fill = false)) {
                Icon(painterResource(R.drawable.ic_clock), null, Modifier.size(20.dp))
                Text(stringResource(R.string.route_arrive_by, clock(ctx, by * 1000)))
            }
            IconTap(R.drawable.ic_close, stringResource(R.string.route_arrive_clear), { set(null) })
        }
    }
    if (!open) return
    val initial = remember { Instant.ofEpochSecond(by ?: (System.currentTimeMillis() / 1000 + 3600)).atZone(ZoneId.systemDefault()) }
    val state = rememberTimePickerState(initial.hour, initial.minute)
    TimePickerDialog(
        onDismissRequest = { open = false },
        confirmButton = {
            TextButton({ open = false; set(nextAt(System.currentTimeMillis() / 1000, state.hour, state.minute)) }) { Text(stringResource(R.string.route_ok)) }
        },
        dismissButton = { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.route_arrive_title), Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.titleMedium) },
    ) { Box(Modifier.widthIn(min = 280.dp), Alignment.Center) { TimeInput(state) } } // Zahlenfelder: kein Zifferblatt, keine Kreise.
}

@Composable
internal fun Warnings(warn: List<Warn>, pushM: Double = 0.0, pushShown: Boolean = false, showPush: (() -> Unit)? = null) {
    if (warn.isEmpty()) return
    val severe = warn.any { it == Warn.DANGER || it == Warn.DARK || it == Warn.DARK_ESTIMATED || it == Warn.LATE || it == Warn.MOUNTAIN || it == Warn.CLOSED }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        warn.forEach {
            val tap = showPush?.takeIf { _ -> it == Warn.PUSH }
            val link = stringResource(if (pushShown) R.string.route_push_all else R.string.route_push_show)
            val row = if (tap == null) Modifier else Modifier.fillMaxWidth().clickable(onClickLabel = link, role = Role.Button, onClick = tap)
            Row(row.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(painterResource(R.drawable.ic_warning), null, Modifier.padding(top = 2.dp).size(20.dp), tint = if (severe) Sign.rowan else Sign.ink)
                Column {
                    Text(if (it == Warn.PUSH && pushM >= 50) stringResource(R.string.route_warn_push_dist, LocalResources.current.distance(pushM)) else stringResource(it.text), style = if (severe) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
                    if (tap != null) Text(link, Modifier.padding(top = 4.dp, bottom = 4.dp), color = Sign.water, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** Meter, auf denen geschoben werden muss. */
val Route.pushM get() = segs.filter { it.push }.sumOf { it.lenM }

private val Warn.text get() = when (this) {
    Warn.DANGER -> R.string.route_warn_danger; Warn.DARK -> R.string.route_warn_dark; Warn.STAIRS -> R.string.route_warn_stairs
    Warn.PUSH -> R.string.route_warn_push; Warn.FERRY -> R.string.route_warn_ferry; Warn.MOUNTAIN -> R.string.route_warn_mountain
    Warn.FAR_SNAP -> R.string.route_warn_far_snap; Warn.LATE -> R.string.route_warn_late; Warn.CLOSED -> R.string.route_warn_closed
    Warn.DARK_ESTIMATED -> R.string.route_warn_dark_estimated
}

private fun whyText(k: String): Pair<Int, Int>? = when (k) {
    "sea" -> R.string.route_why_sea to R.drawable.ic_sea
    "promenade" -> R.string.route_why_promenade to R.drawable.ic_beach
    "water" -> R.string.route_why_water to R.drawable.ic_waves
    "forest" -> R.string.route_why_forest to R.drawable.ic_forest
    "green" -> R.string.route_why_green to R.drawable.ic_green
    "historic" -> R.string.route_why_historic to R.drawable.ic_historic
    "view" -> R.string.route_why_view to R.drawable.ic_view
    "quiet" -> R.string.route_why_quiet to R.drawable.ic_quiet
    "shade" -> R.string.route_why_shade to R.drawable.ic_shade
    "lit" -> R.string.route_why_lit to R.drawable.ic_lit
    "lit_estimated" -> R.string.route_why_lit_estimated to R.drawable.ic_lit
    else -> null
}

/** Begründung, Verlauf, Höhepunkte und Höhenmeter der gewählten Route. */
@Composable
internal fun Details(route: Route, round: Boolean) {
    val res = LocalResources.current
    val why = route.why.mapNotNull { w -> whyText(w.k)?.let { (text, icon) -> icon to res.getString(text, res.distance(w.m)) } }
    if (why.isNotEmpty()) Section(R.string.route_why) { Group(why.map { (icon, text) -> Line(icon, text) }) }
    Section(R.string.route_course) { Course(route, round) }
    val pois = route.pois.filter { it.name.isNotBlank() }
    if (pois.isNotEmpty()) {
        Section(R.string.route_highlights) { Group(pois.map { Line(placeIcon(it.kind), it.name, res.getString(R.string.route_after, res.distance(it.m))) }) }
    }
    Row(Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(R.drawable.ic_elevation), null)
        Text(stringResource(R.string.route_climb, res.height(route.upM), res.height(route.downM)), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Section(title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), Modifier.padding(horizontal = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
        content()
    }
}

private data class Line(val icon: Int, val text: String, val sub: String? = null)

/** Schlichte Zeilen auf dem Grund, keine Kärtchen. */
@Composable
private fun Group(rows: List<Line>) {
    Column {
        rows.forEach { row ->
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(painterResource(row.icon), null)
                Column {
                    Text(row.text, style = MaterialTheme.typography.bodyLarge)
                    row.sub?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Sign.post) }
                }
            }
        }
    }
}


private fun barHeight(b: Int) = 0.2f + 0.8f * ((b - 25) / 60f).coerceIn(0f, 1f)

@Composable
private fun Course(route: Route, round: Boolean) {
    val colors = Sign
    val res = LocalResources.current
    val (great, nice, plain) = beautyShares(route.segs)
    val desc = stringResource(R.string.route_course_desc, res.distance(great), res.distance(nice), res.distance(plain))
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = desc }.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(56.dp)) {
            val total = route.segs.sumOf { it.lenM }.takeIf { it > 0 } ?: return@Canvas
            var done = 0.0
            route.segs.forEach {
                val w = (it.lenM / total * size.width).toFloat()
                val x = (done / total * size.width).toFloat()
                val h = barHeight(it.beauty) * size.height
                drawRect(beautyColor(it.beauty, colors), Offset(if (rtl) size.width - x - w else x, size.height - h), Size(w + 0.5f, h))
                done += it.lenM
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.route_from_start), style = MaterialTheme.typography.labelMedium)
            Text(stringResource(if (round) R.string.route_back else R.string.route_end), style = MaterialTheme.typography.labelMedium)
        }
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            listOf(30 to R.string.route_plain, 52 to R.string.route_nice, 85 to R.string.route_great).forEach { (b, label) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Canvas(Modifier.width(20.dp).height(18.dp)) {
                        val h = barHeight(b) * size.height
                        drawRoundRect(beautyColor(b, colors), Offset(0f, size.height - h), Size(size.width, h), CornerRadius(2.dp.toPx()))
                    }
                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
