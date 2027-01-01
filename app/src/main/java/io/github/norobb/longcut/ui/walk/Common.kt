package io.github.norobb.longcut.ui.walk

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RoutePoi
import io.github.norobb.longcut.data.Walk
import io.github.norobb.longcut.data.forget
import io.github.norobb.longcut.data.learn
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.beautyColor
import kotlin.math.cos
import kotlin.math.min

/** Saves the answer and learns from it; a changed answer replaces the old one. */
fun AppModel.rate(walk: Walk, liked: Boolean): Walk {
    if (walk.liked == liked) return walk
    val next = walk.copy(liked = liked)
    store.save(next)
    update { it.copy(learned = learn(forget(it.learned, walk), next)) }
    return next
}

val Walk.durS get() = (end - id).coerceAtLeast(0) / 1000.0

/** Highlights you really passed: at most [max], the most important ones, in walking direction. */
fun Walk.highlights(max: Int): List<RoutePoi> =
    route.pois.filter { it.name.isNotBlank() && (arrived || it.m <= passedM) }.sortedByDescending { it.rank }.take(max).sortedBy { it.m }

fun walkDate(ctx: Context, ms: Long, time: Boolean = true): String = DateUtils.formatDateTime(
    ctx, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or (if (time) DateUtils.FORMAT_SHOW_TIME else 0) or DateUtils.FORMAT_ABBREV_ALL,
)

@Composable
fun walkName(walk: Walk) = walk.to.ifEmpty { stringResource(R.string.kind_round) }


/** Maps points onto the drawing area, centred and with little distortion. */
private fun DrawScope.projector(line: List<LatLon>, pad: Float): (LatLon) -> Offset {
    val k = cos(Math.toRadians(line.first()[0]))
    val x0 = line.minOf { it[1] * k }
    val x1 = line.maxOf { it[1] * k }
    val y0 = line.minOf { it[0] }
    val y1 = line.maxOf { it[0] }
    val s = min((size.width - 2 * pad) / (x1 - x0).coerceAtLeast(1e-6), (size.height - 2 * pad) / (y1 - y0).coerceAtLeast(1e-6))
    val dx = (size.width - (x1 - x0) * s) / 2
    val dy = (size.height - (y1 - y0) * s) / 2
    return { p -> Offset((dx + (p[1] * k - x0) * s).toFloat(), (dy + (y1 - p[0]) * s).toFloat()) }
}

private fun DrawScope.line(points: List<LatLon>, at: (LatLon) -> Offset, color: Color, width: Float, dash: PathEffect? = null) {
    if (points.size < 2) return
    val path = Path()
    points.forEachIndexed { i, p -> at(p).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash))
}

/** As much of a way as a small picture can show: at most about [most] points, in pieces with their beauty. */
fun shape(route: Route, most: Int = 200): List<Pair<Int, List<LatLon>>> {
    val step = route.line.size / most + 1
    var start = route.segs.firstOrNull()?.i ?: 0
    return route.segs.mapIndexedNotNull { n, s ->
        val end = route.segs.getOrNull(n + 1)?.i ?: route.line.lastIndex
        // Too short to be seen: it becomes part of the next one.
        if (end - start < step && n < route.segs.lastIndex) return@mapIndexedNotNull null
        val part = route.line.subList(start, end + 1)
        start = end
        s.beauty to part.filterIndexed { i, _ -> i % step == 0 || i == part.lastIndex }
    }
}

/** The shape of a way, coloured by beauty. Purely decorative, the text next to it carries the information. */
@Composable
fun RouteShape(route: Route, modifier: Modifier = Modifier) {
    val colors = Sign
    val parts = remember(route) { shape(route) }
    Canvas(modifier) {
        val all = parts.flatMap { it.second }
        if (all.size < 2) return@Canvas
        val at = projector(all, 4.dp.toPx())
        parts.forEach { (b, p) -> line(p, at, beautyColor(b, colors), 4.dp.toPx()) }
    }
}

/** Preview when sharing: what is cut off is dashed, what is shared is bold with start and end. */
@Composable
fun TrimPreview(full: List<LatLon>, shared: List<LatLon>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Canvas(modifier) {
        if (full.size < 2 || shared.size < 2) return@Canvas
        val at = projector(full, 12.dp.toPx())
        line(full, at, scheme.outline, 2.dp.toPx(), PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx())))
        line(shared, at, scheme.primary, 5.dp.toPx())
        drawCircle(scheme.primary, 8.dp.toPx(), at(shared.first()))
        drawCircle(scheme.surface, 4.dp.toPx(), at(shared.first()))
        drawCircle(scheme.primary, 8.dp.toPx(), at(shared.last()))
    }
}

/** The one question: two large answers, switchable at any time. */
@Composable
fun Rating(liked: Boolean?, onRate: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val yes = stringResource(R.string.walk_yes)
    val no = stringResource(R.string.walk_no)
    val press = remember { List(2) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    ButtonGroup(overflowIndicator = {}, modifier = modifier) {
        listOf(true to yes, false to no).forEachIndexed { i, (value, label) ->
            customItem(
                {
                    ToggleButton(
                        checked = liked == value,
                        onCheckedChange = { onRate(value) },
                        modifier = Modifier.weight(1f).animateWidth(press[i]).semantics { role = Role.RadioButton },
                        interactionSource = press[i],
                    ) {
                        Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(painterResource(if (value) R.drawable.ic_like else R.drawable.ic_dislike), null)
                            Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMediumEmphasized)
                        }
                    }
                },
                {},
            )
        }
    }
}
