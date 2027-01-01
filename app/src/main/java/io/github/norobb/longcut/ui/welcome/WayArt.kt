package io.github.norobb.longcut.ui.welcome

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.ui.Sign

/**
 * The picture of the product: coast, lanes, a straight pale way and the winding beautiful one.
 * `walked` is the share of the beautiful way that is already drawn.
 */
@Composable
fun WayArt(walked: Float, modifier: Modifier = Modifier) {
    var target by remember { mutableStateOf(0f) }
    LaunchedEffect(walked) { target = walked }
    val t by animateFloatAsState(target, MaterialTheme.motionScheme.slowSpatialSpec(), label = "way")
    val c = MaterialTheme.colorScheme
    val dark = Sign.dark
    val route = Sign
    // Fixed as on the map: water stays blue and parks green, whatever dynamic colour is in effect.
    val sea = if (dark) Color(0xFF12394B) else Color(0xFFB5DDEC)
    val ripple = if (dark) Color(0xFF4E8BA3) else Color(0xFF5E9FB8)
    val sand = if (dark) Color(0xFF6B5E43) else Color(0xFFF0DCAC)
    val green = if (dark) Color(0xFF213B29) else Color(0xFFC9E5B9)
    val tree = if (dark) Color(0xFF3F6B48) else Color(0xFF86B878)
    Canvas(modifier.clip(MaterialTheme.shapes.extraLargeIncreased)) {
        val w = size.width
        val h = size.height
        // Coordinates as fractions, so that the picture fits any format.
        fun path(x: Float, y: Float, vararg p: Float) = Path().apply {
            moveTo(x * w, y * h)
            for (i in p.indices step 6) cubicTo(p[i] * w, p[i + 1] * h, p[i + 2] * w, p[i + 3] * h, p[i + 4] * w, p[i + 5] * h)
        }
        fun line(p: Path, color: Color, width: Float) = drawPath(p, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))

        drawRect(c.surfaceContainerHigh)

        // Parks with trees
        fun area(p: Path) = drawPath(p.apply { close() }, green)
        area(path(0.06f, 0.20f, 0.05f, 0.05f, 0.24f, 0.07f, 0.27f, 0.17f, 0.31f, 0.30f, 0.25f, 0.38f, 0.15f, 0.35f, 0.07f, 0.33f, 0.07f, 0.28f, 0.06f, 0.20f))
        area(path(0.40f, 0.49f, 0.42f, 0.40f, 0.58f, 0.40f, 0.60f, 0.48f, 0.62f, 0.60f, 0.52f, 0.63f, 0.46f, 0.59f, 0.40f, 0.57f, 0.39f, 0.54f, 0.40f, 0.49f))
        for ((x, y) in listOf(0.12f to 0.17f, 0.19f to 0.14f, 0.17f to 0.25f, 0.23f to 0.28f, 0.12f to 0.29f, 0.46f to 0.48f, 0.52f to 0.53f, 0.54f to 0.46f))
            drawCircle(tree, 0.022f * minOf(w, h), Offset(x * w, y * h))

        // Lanes
        val street = c.surfaceContainerLowest
        val s = 5.dp.toPx()
        line(path(-0.05f, 0.56f, 0.25f, 0.50f, 0.35f, 0.62f, 0.62f, 0.66f), street, s)
        line(path(0.34f, -0.05f, 0.30f, 0.30f, 0.44f, 0.55f, 0.36f, 1.05f), street, s)
        line(path(-0.05f, 0.82f, 0.20f, 0.78f, 0.45f, 0.92f, 0.60f, 0.80f), street, s)
        line(path(0.62f, -0.05f, 0.58f, 0.20f, 0.70f, 0.30f, 1.05f, 0.24f), street, s)

        // Sea with coastline and two waves
        val coast = path(1.05f, 0.36f, 0.86f, 0.38f, 0.92f, 0.55f, 0.79f, 0.63f, 0.66f, 0.71f, 0.80f, 0.86f, 0.58f, 1.05f)
        drawPath(Path().apply { addPath(coast); lineTo(1.05f * w, 1.05f * h); close() }, sea)
        line(coast, sand, 6.dp.toPx())
        fun wave(x: Float, y: Float) = line(path(x, y, x + 0.02f, y - 0.025f, x + 0.04f, y - 0.025f, x + 0.06f, y, x + 0.08f, y + 0.025f, x + 0.10f, y + 0.025f, x + 0.12f, y), ripple, 3.dp.toPx())
        wave(0.83f, 0.74f); wave(0.76f, 0.90f)

        // The short way
        val from = Offset(0.14f * w, 0.84f * h)
        val to = Offset(0.82f * w, 0.17f * h)
        line(path(0.14f, 0.84f, 0.36f, 0.62f, 0.60f, 0.39f, 0.82f, 0.17f), route.post.copy(alpha = 0.6f), 4.dp.toPx())

        // The beautiful way: first past the park, then along the coast
        val scenic = path(
            0.14f, 0.84f,
            0.04f, 0.62f, 0.12f, 0.46f, 0.28f, 0.42f,
            0.46f, 0.37f, 0.34f, 0.70f, 0.55f, 0.77f,
            0.74f, 0.83f, 0.66f, 0.58f, 0.80f, 0.52f,
            0.97f, 0.43f, 0.66f, 0.34f, 0.82f, 0.17f,
        )
        val measure = PathMeasure().apply { setPath(scenic, false) }
        val part = Path()
        measure.getSegment(0f, measure.length * t.coerceIn(0f, 1f), part, true)
        line(part, route.onBlaze, 14.dp.toPx())
        line(part, route.blaze, 8.dp.toPx())

        drawCircle(route.onBlaze, 11.dp.toPx(), from)
        drawCircle(c.primary, 7.dp.toPx(), from)
        drawCircle(route.onBlaze, 14.dp.toPx(), to)
        drawCircle(route.blaze, 10.dp.toPx(), to)
        drawCircle(route.onBlaze, 4.dp.toPx(), to)
    }
}
