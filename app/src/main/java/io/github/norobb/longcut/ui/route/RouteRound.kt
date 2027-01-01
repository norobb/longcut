package io.github.norobb.longcut.ui.route

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.ui.welcome.DescribeWay
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.Plan
import io.github.norobb.longcut.ui.clock
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.beautyColor
import kotlinx.coroutines.launch
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.Option
import io.github.norobb.longcut.ui.sign.Picker
import io.github.norobb.longcut.ui.sign.PlainButton

private val DURATIONS = listOf(30, 60, 90)

@Composable
internal fun RoundChoice(min: Int, round: (Int) -> Unit) {
    val group = stringResource(R.string.route_duration)
    Picker(
        DURATIONS.map { Option(it, stringResource(R.string.route_minutes_option, it)) }, min, { if (it != min) round(it) },
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics { contentDescription = group },
        column = LocalDensity.current.fontScale > 1.5f,
    )
}

/** The likes from the settings, offered where the question comes up: for this one trip. */
@Composable
internal fun TripLikes(standing: Set<Like>, trip: Set<Like>, toggle: (Like) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.route_likes_trip), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleSmall)
        // One row, so the round found for these choices stays in view.
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Like.entries.forEach { like ->
                // Those from the settings count anyway, so they cannot be switched off here.
                val on = like in standing || like in trip
                PlainButton({ toggle(like) }, Modifier.semantics { selected = on }, enabled = like !in standing, filled = on) {
                    Icon(painterResource(like.icon), null, Modifier.size(20.dp))
                    Text(stringResource(like.label))
                }
            }
        }
    }
}

@Composable
internal fun RoundBody(plan: Plan, actions: PlanActions, sunset: Long?, pushShown: Boolean = false) {
    val route = plan.route ?: return
    val count = plan.routes.size
    key(plan.routes) {
        val pager = rememberPagerState(plan.picked) { count }
        val scope = rememberCoroutineScope()
        LaunchedEffect(pager.settledPage) { actions.pick(pager.settledPage) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalPager(pager, contentPadding = PaddingValues(end = if (count > 1) 32.dp else 0.dp), pageSpacing = 8.dp) { Preview(plan.routes[it]) }
            if (count > 1) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconTap(
                        R.drawable.ic_back, stringResource(R.string.route_prev), { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                        enabled = pager.currentPage > 0,
                    )
                    Text(
                        stringResource(R.string.route_suggestion, pager.currentPage + 1, count),
                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    IconTap(
                        R.drawable.ic_back, stringResource(R.string.route_next), { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                        Modifier.graphicsLayer { scaleX = -1f }, enabled = pager.currentPage < count - 1,
                    )
                }
            }
        }
    }
    PlainButton(actions.otherRounds, Modifier.fillMaxWidth()) {
        Icon(painterResource(R.drawable.ic_refresh), null, Modifier.size(20.dp))
        Text(stringResource(R.string.route_other_rounds))
    }
    val now = System.currentTimeMillis() / 1000
    if (sunset != null && sunset >= now && sunset <= now + route.durS) {
        Row(Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(painterResource(R.drawable.ic_sun), null, tint = MaterialTheme.colorScheme.tertiary)
            Text(stringResource(R.string.route_sunset, clock(LocalContext.current, sunset * 1000)), style = MaterialTheme.typography.bodyLarge)
        }
    }
    Warnings(route.warn, route.pushM, pushShown, actions.showPush.takeIf { route.pushM > 0 })
    Details(route, round = true)
    actions.describe?.let { DescribeWay(route, it) }
}

/** A suggestion: the shape of the round trip next to duration and distance. */
@Composable
private fun Preview(route: Route) {
    val res = LocalResources.current
    val colors = Sign
    val shape = stringResource(R.string.route_shape)
    Row(Modifier.fillMaxWidth().padding(4.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Canvas(Modifier.weight(1f).height(104.dp).semantics { contentDescription = shape }) {
                val inset = 6.dp.toPx()
                val p = fitLine(route.line, size.width - 2 * inset, size.height - 2 * inset).map { (x, y) -> Offset(x + inset, y + inset) }
                if (p.size < 2) return@Canvas
                route.segs.forEachIndexed { n, s ->
                    val end = route.segs.getOrNull(n + 1)?.i ?: p.lastIndex
                    for (i in s.i until end) drawLine(beautyColor(s.beauty, colors), p[i], p[i + 1], 5.dp.toPx(), StrokeCap.Round)
                }
                drawCircle(androidx.compose.ui.graphics.Color.White, 7.dp.toPx(), p[0])
                drawCircle(androidx.compose.ui.graphics.Color.Black, 4.dp.toPx(), p[0])
            }
            Column(Modifier.weight(1f)) {
                BigTime(res.minutes(route.durS))
                Text(res.distance(route.lenM), style = MaterialTheme.typography.titleMedium)
            }
        }
}
