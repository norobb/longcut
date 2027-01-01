package io.github.norobb.longcut.ui.space

import android.app.Activity
import android.icu.text.CompactDecimalFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.ui.sign.MapButton
import io.github.norobb.longcut.ui.smallImperial
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private const val AU = 149.6e6
private const val EARTH_R = 6371.0
private const val MOON_D = 384_400.0

/** Base-ten logarithm of the view width in kilometres: start and end. */
private val FROM = log10(30_000.0).toFloat()
private const val TO = 24.4f

/** Position in space in kilometres, the Earth at the origin, the Sun one AU to its right. */
private class Body(val name: Int?, val proper: String, val x: Double, val y: Double, val radius: Double, val color: Color, val dot: Float)

private fun around(name: Int?, proper: String, cx: Double, d: Double, deg: Double, radius: Double, color: Color, dot: Float = 3f) =
    Body(name, proper, cx + d * cos(deg * PI / 180), -d * sin(deg * PI / 180), radius, color, dot)

private val PLANETS = listOf(
    Triple(R.string.space_mercury, 0.39 to 2440.0, Color(0xFFB7A894)), Triple(R.string.space_venus, 0.72 to 6052.0, Color(0xFFE6C78A)),
    Triple(R.string.space_mars, 1.52 to 3390.0, Color(0xFFD9774F)), Triple(R.string.space_jupiter, 5.2 to 69911.0, Color(0xFFD8B48C)),
    Triple(R.string.space_saturn, 9.54 to 58232.0, Color(0xFFE3CE97)), Triple(R.string.space_uranus, 19.2 to 25362.0, Color(0xFF9AD7D9)),
    Triple(R.string.space_neptune, 30.07 to 24622.0, Color(0xFF6E8FE0)),
)
private val PLANET_ANGLES = listOf(310.0, 100.0, 40.0, 205.0, 330.0, 130.0, 70.0)

private val GALAXY_X = AU + 26_000 * LIGHT_YEAR_KM * cos(0.8)
private val GALAXY_Y = -26_000 * LIGHT_YEAR_KM * sin(0.8)

private val BODIES: List<Body> = buildList {
    add(around(R.string.space_moon, "", 0.0, MOON_D, 115.0, 1737.0, Color(0xFFCFCFCF)))
    add(Body(R.string.space_sun, "", AU, 0.0, 696_000.0, Color(0xFFFFD34D), 6f))
    PLANETS.forEachIndexed { i, (name, size, color) -> add(around(name, "", AU, size.first * AU, PLANET_ANGLES[i], size.second, color)) }
    listOf(
        Triple("Proxima Centauri", 4.24, 200.0), Triple("Sirius", 8.6, 320.0), Triple("Wolf 359", 7.9, 95.0), Triple("Vega", 25.0, 40.0), Triple("Arcturus", 37.0, 150.0),
    ).forEach { (name, ly, deg) -> add(around(null, name, AU, ly * LIGHT_YEAR_KM, deg, 7e5, Color.White, 2.5f)) }
    add(Body(R.string.space_milkyway, "", GALAXY_X, GALAXY_Y, 1.0, Color.White, 0f))
    add(around(R.string.space_lmc, "", AU, 163_000 * LIGHT_YEAR_KM, 250.0, 7_000 * LIGHT_YEAR_KM, Color(0xFFB9C8FF), 3f))
    add(around(R.string.space_andromeda, "", AU, 2.5e6 * LIGHT_YEAR_KM, 25.0, 110_000 * LIGHT_YEAR_KM, Color(0xFFCBB8FF), 4f))
    add(around(R.string.space_virgo, "", AU, 54e6 * LIGHT_YEAR_KM, 140.0, 4e6 * LIGHT_YEAR_KM, Color(0xFFFFC8B0), 5f))
}

/** Rough outlines (latitude, longitude) for the globe; at this size you cannot make out more. */
private val LAND = listOf(
    listOf(35.0, -6.0, 37.0, 10.0, 31.0, 32.0, 12.0, 43.0, 11.0, 51.0, -5.0, 39.0, -34.0, 20.0, -17.0, 12.0, 4.0, 9.0, 5.0, -8.0, 15.0, -17.0, 28.0, -13.0),
    listOf(36.0, -9.0, 44.0, -9.0, 49.0, -4.0, 54.0, 8.0, 58.0, 6.0, 71.0, 25.0, 68.0, 60.0, 76.0, 105.0, 66.0, 180.0, 52.0, 140.0, 38.0, 122.0, 21.0, 108.0, 8.0, 105.0, 22.0, 90.0, 8.0, 77.0, 25.0, 62.0, 13.0, 45.0, 30.0, 33.0, 37.0, 27.0, 40.0, 0.0),
    listOf(70.0, -165.0, 72.0, -95.0, 60.0, -65.0, 47.0, -53.0, 30.0, -81.0, 18.0, -88.0, 9.0, -80.0, 16.0, -97.0, 33.0, -118.0, 48.0, -125.0, 60.0, -145.0),
    listOf(11.0, -72.0, 5.0, -52.0, -8.0, -35.0, -23.0, -42.0, -54.0, -68.0, -18.0, -71.0, -5.0, -81.0, 8.0, -78.0),
    listOf(-12.0, 131.0, -11.0, 142.0, -28.0, 153.0, -38.0, 146.0, -32.0, 116.0, -20.0, 119.0),
    listOf(83.0, -35.0, 76.0, -18.0, 60.0, -44.0, 70.0, -52.0, 78.0, -70.0),
)

private val FIELD = Random(7).let { r -> List(160) { Offset(r.nextFloat(), r.nextFloat()) } }

private class Dust(val points: List<Offset>, val color: Color, val dp: Float)

/** Barred spiral in the unit circle, computed once: core, bar, two major and two minor arms, field in between. */
private val GALAXY: List<Dust> = Random(11).let { r ->
    fun spread(width: Float) = (r.nextFloat() + r.nextFloat() + r.nextFloat() - 1.5f) * width
    fun polar(radius: Float, a: Double) = Offset((radius * cos(a)).toFloat(), (radius * sin(a)).toFloat())
    // The bar stands about 27 degrees off the line from the centre to the Sun (which lies at π − 0.8).
    val bar = PI - 0.8 - 0.47
    val along = polar(1f, bar)
    val across = polar(1f, bar + PI / 2)
    fun arm(turn: Double, n: Int, width: Float) = List(n) {
        // Logarithmic spiral with about 12 degrees of pitch, thinner outside.
        val t = r.nextFloat().pow(1.3f)
        val radius = 0.27f * 3.6f.pow(t)
        polar(radius, bar + turn + ln(radius / 0.27) / 0.22) + Offset(spread(width), spread(width))
    }
    listOf(
        Dust(List(500) { polar(r.nextFloat().pow(0.5f), r.nextDouble() * 2 * PI) }, Color(0x44D9D4FF), 1.6f),
        Dust(arm(0.0, 700, 0.09f) + arm(PI, 700, 0.09f), Color(0xAAC9D4FF), 2f),
        Dust(arm(PI / 2, 300, 0.07f) + arm(3 * PI / 2, 300, 0.07f), Color(0x77D9D4FF), 1.7f),
        Dust(List(500) { along * spread(0.2f) + across * spread(0.055f) }, Color(0xCCFFE3A8), 2.2f),
        Dust(List(250) { Offset(spread(0.09f), spread(0.09f)) }, Color(0xDDFFF6DC), 2.4f),
    )
}

/** Straight down onto the globe: points on the far side move to the rim. */
private fun globe(at: LatLon, lat: Double, lon: Double, c: Offset, r: Float): Offset {
    val p = lat * PI / 180
    val l = (lon - at[1]) * PI / 180
    val p0 = at[0] * PI / 180
    var x = cos(p) * sin(l)
    var y = cos(p0) * sin(p) - sin(p0) * cos(p) * cos(l)
    if (sin(p0) * sin(p) + cos(p0) * cos(p) * cos(l) < 0) hypot(x, y).coerceAtLeast(1e-6).let { x /= it; y /= it }
    return c + Offset((x * r).toFloat(), (-y * r).toFloat())
}

/** 0 before `a`, 1 after `b`, smooth in between. */
private fun ramp(v: Float, a: Float, b: Float) = ((v - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/**
 * Behind the map: Earth, Moon, solar system, stars, Milky Way, galaxies. Distances to scale,
 * the scale logarithmic; zoom further in and you are back on the map.
 */
@Composable
fun SpacePage(at: LatLon, back: () -> Unit) {
    val scale = remember { Animatable(FROM) }
    // Space is always dark, so the status bar above it is light.
    val view = LocalView.current
    DisposableEffect(view) {
        val bars = (view.context as? Activity)?.let { WindowCompat.getInsetsController(it.window, view) }
        val was = bars?.isAppearanceLightStatusBars == true
        bars?.isAppearanceLightStatusBars = false
        onDispose { bars?.isAppearanceLightStatusBars = was }
    }
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val names = BODIES.map { b -> b.name?.let { stringResource(it) } ?: b.proper }
    val earth = stringResource(R.string.space_earth)
    val universe = stringResource(R.string.space_universe)
    val label = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFE8E6DF))
    val e = scale.value
    val span = 10.0.pow(e.toDouble())
    val locale = LocalConfiguration.current.locales[0]
    // Two digits are enough: „480 Tausend km“ instead of „475 468 km“.
    val compact = CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.LONG).apply { maximumSignificantDigits = 2 }
    val miles = smallImperial(locale) != null
    val across = if (span >= 1e11) stringResource(R.string.space_ly, compact.format(span / LIGHT_YEAR_KM))
    else stringResource(if (miles) R.string.unit_mi else R.string.unit_km, compact.format(if (miles) span / 1.609344 else span))
    val caption = stringResource(R.string.space_scale, across)
    Box(
        Modifier.fillMaxSize().background(Color(0xFF0B0E12)).pointerInput(Unit) {
            detectTransformGestures { _, _, zoom, _ ->
                // Two fingers move logarithmically, otherwise the way to the Milky Way would be endless.
                val next = scale.value - (ln(zoom) * 2.2f)
                if (next < FROM - 0.25f) back() else scope.launch { scale.snapTo(next.coerceAtMost(TO)) }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = caption }) {
            space(e, span, at, measurer, label, names, earth, universe)
        }
        Column(Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(16.dp)) {
            Text(caption, color = Color(0xFFE8E6DF), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.space_note), color = Color(0xFF9A9C9A), style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp)) {
            MapButton(R.drawable.ic_back, stringResource(R.string.space_close), back)
        }
        Row(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(start = 12.dp, end = 12.dp, bottom = 72.dp), Arrangement.spacedBy(12.dp)) {
            MapButton(R.drawable.ic_zoom_out, stringResource(R.string.space_out), { scope.launch { scale.animateTo((scale.value + 1.2f).coerceAtMost(TO)) } })
            MapButton(R.drawable.ic_zoom_in, stringResource(R.string.space_in), {
                if (scale.value <= FROM + 0.05f) back() else scope.launch { scale.animateTo((scale.value - 1.2f).coerceAtLeast(FROM)) }
            })
        }
    }
}

private fun DrawScope.space(e: Float, span: Double, at: LatLon, measurer: TextMeasurer, style: TextStyle, names: List<String>, earth: String, universe: String) {
    val px = size.width / span
    // The centre moves with the scale: Earth, then Sun, then Milky Way, then us again.
    val sun = ramp(e, 7f, 8.8f)
    val galaxy = ramp(e, 16.4f, 17.6f) * (1 - ramp(e, 19.4f, 20.6f))
    val cx = AU * sun + (GALAXY_X - AU) * galaxy
    val cy = GALAXY_Y * galaxy
    fun screen(x: Double, y: Double) = Offset((size.width / 2 + (x - cx) * px).toFloat(), (size.height / 2 + (y - cy) * px).toFloat())
    val unit = density
    for ((i, s) in FIELD.withIndex()) drawCircle(Color.White.copy(alpha = 0.12f + i % 5 * 0.06f), unit * (0.5f + i % 3 * 0.3f), Offset(s.x * size.width, s.y * size.height))

    val far = size.width * 4
    fun ring(x: Double, y: Double, r: Double, color: Color) {
        val pr = (r * px).toFloat()
        if (pr in 6f..far) drawCircle(color, pr, screen(x, y), style = Stroke(unit))
    }
    val orbit = Color(0x33FFFFFF)
    ring(0.0, 0.0, MOON_D, orbit)
    ring(AU, 0.0, AU, orbit)
    PLANETS.forEach { ring(AU, 0.0, it.second.first * AU, orbit) }
    ring(AU, 0.0, 46.5e9 * LIGHT_YEAR_KM, Color(0x88B9C8FF))

    // Milky Way, 50,000 light years in radius.
    val disc = (50_000 * LIGHT_YEAR_KM * px).toFloat()
    if (disc > 3f && disc < far) {
        val mid = screen(GALAXY_X, GALAXY_Y)
        // A faint disc underneath, or the arms read as loose dots.
        drawCircle(Brush.radialGradient(listOf(Color(0x40A9B4F0), Color(0x1CA9B4F0), Color.Transparent), mid, disc), disc, mid)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF1C9), Color(0x66E8C98A), Color.Transparent), mid, disc * 0.3f), disc * 0.3f, mid)
        withTransform({ translate(mid.x, mid.y); scale(disc, disc, Offset.Zero) }) {
            GALAXY.forEach { drawPoints(it.points, PointMode.Points, it.color, it.dp * unit / disc, StrokeCap.Round) }
        }
    }

    val taken = mutableListOf<Rect>()
    fun name(text: String, p: Offset, gap: Float) {
        val laid = measurer.measure(text, style)
        val w = laid.size.width.toFloat()
        val h = laid.size.height.toFloat()
        // Right of the dot, otherwise left of it.
        val box = listOf(gap + 4 * unit, -gap - 4 * unit - w).map { Rect(p + Offset(it, -h / 2), androidx.compose.ui.geometry.Size(w, h)) }
            .firstOrNull { b -> b.left >= 0 && b.right <= size.width && b.top >= 0 && b.bottom <= size.height && taken.none { it.overlaps(b) } } ?: return
        taken += box
        drawText(laid, topLeft = box.topLeft)
    }

    // The Sun stays marked until the Milky Way shrinks again: "you are here".
    val sunShown = e in 6f..19.6f
    // Its dot is not written over (the Earth's name moves out of the way).
    if (sunShown) taken += Rect(screen(AU, 0.0), 6 * unit)

    // The Earth, as long as it can still be seen as a sphere.
    val here = screen(0.0, 0.0)
    val er = (EARTH_R * px).toFloat()
    if (er > 4 * unit) {
        drawCircle(Color(0xFF2E6C8E), er, here)
        val clip = Path().apply { addOval(Rect(here, er)) }
        clipPath(clip) {
            LAND.forEach { land ->
                val path = Path()
                // Long edges in pieces, so that they follow the curvature.
                for (i in land.indices step 2) for (k in 0..4) {
                    val j = (i + 2) % land.size
                    var dl = land[j + 1] - land[i + 1]
                    if (dl > 180) dl -= 360 else if (dl < -180) dl += 360
                    val p = globe(at, land[i] + (land[j] - land[i]) * k / 5, land[i + 1] + dl * k / 5, here, er)
                    if (i == 0 && k == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                drawPath(path, Color(0xFF5E8C4E))
            }
        }
        // Where the map was.
        drawCircle(Color(0xFFF2C230), 4 * unit, here)
    } else if (e < 10f) drawCircle(Color(0xFF5DA9E9), 3 * unit, here)
    // Beyond the stars the dot in the middle is called „Erde“ again: from here you have seen everything.
    if (e < 10f) name(earth, here, maxOf(er, 3 * unit).coerceAtMost(size.width / 3))

    BODIES.forEachIndexed { i, b ->
        val p = screen(b.x, b.y)
        // What still sticks to its parent body gets no dot of its own.
        val away = hypot(b.x - if (i == 0) 0.0 else AU, b.y) * px
        val visible = if (b.name == R.string.space_milkyway) e in 17.2f..19.6f else away > 14 * unit && away < far
        if (!visible && !(b.name == R.string.space_sun && sunShown)) return@forEachIndexed
        val r = maxOf((b.radius * px).toFloat().coerceAtMost(size.width), b.dot * unit)
        if (b.dot > 0) drawCircle(b.color, r, p)
        if (b.name != R.string.space_milkyway) name(names[i], p, r)
        else {
            // Above the disc: on the bright core the light text cannot be read.
            val top = Offset(p.x, (p.y - (50_000 * LIGHT_YEAR_KM * px).toFloat()).coerceAtLeast(64 * unit))
            name(names[i], top, -measurer.measure(names[i], style).size.width / 2f - 4 * unit)
        }
    }
    if (e > 22.5f) name(universe, screen(AU, -46.5e9 * LIGHT_YEAR_KM) + Offset(-60 * unit, 16 * unit), 0f)
}
