package io.github.norobb.longcut.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import io.github.norobb.longcut.data.Vehicle
import io.github.norobb.longcut.data.VehicleColour
import io.github.norobb.longcut.ui.Day
import io.github.norobb.longcut.ui.SignColors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.maps.Style

fun vehicleColor(v: VehicleColour, c: SignColors): Color = when (v) {
    VehicleColour.BLUE -> c.water
    VehicleColour.YELLOW -> c.blaze
    VehicleColour.GREEN -> c.moss
    VehicleColour.RED -> c.rowan
    VehicleColour.DARK -> Day.ink
    VehicleColour.GREY -> c.post
}

private fun paint(c: Color, shadow: Boolean = false) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.toArgb(); if (shadow) setShadowLayer(3f, 0f, 1.5f, 0x7015181A) }

/**
 * MapLibre sizes an image by the density noted in it, and Android notes the phone's. On a car screen of 160 dpi the
 * marker of a 420 dpi phone would shrink to well under half, so the density it is drawn for has to stand in it.
 */
internal fun blank(w: Int, h: Int, density: Float): Bitmap =
    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { this.density = (density * 160).roundToInt() }

private fun canvas(density: Float, size: Float, draw: Canvas.() -> Unit): Bitmap =
    blank((size * density).toInt(), (size * density).toInt(), density).also { Canvas(it).apply { scale(density, density) }.draw() }

/** The own position as a dot; [dir] adds the chevron that points the way. */
internal fun meDot(density: Float, dir: Boolean, body: Color, c: SignColors) = canvas(density, 56f) {
    if (dir) {
        val tip = Path().apply { moveTo(28f, 2f); lineTo(40f, 19f); lineTo(28f, 13f); lineTo(16f, 19f); close() }
        drawPath(tip, paint(body))
        drawPath(tip, paint(body).apply { style = Paint.Style.STROKE; strokeWidth = 2f; strokeJoin = Paint.Join.ROUND })
    }
    drawCircle(28f, 28f, 13f, paint(c.sheet, true))
    drawCircle(28f, 28f, 9.5f, paint(body))
}

/** A block of a vehicle: its outline in a square of 60 seen from above, nose up, at [base], and that of its [lid] at [top]. */
private class Part(val outline: List<Pair<Float, Float>>, val lid: List<Pair<Float, Float>>, val base: Float, val top: Float, val color: Color)

/** The first part is the light rim under the vehicle: it stays readable on light and on dark maps. */
private fun vehicleParts(vehicle: Vehicle, body: Color, c: SignColors): List<Part> = buildList {
    val rim = Day.sheet
    val dark = Day.ink
    val glass = lerp(Day.water, Day.sheet, 0.7f)
    val shade = lerp(body, dark, 0.3f)
    fun prism(base: Float, top: Float, color: Color, vararg p: Float) =
        p.toList().chunked(2).map { it[0] to it[1] }.let { add(Part(it, it, base, top, color)) }
    /** A rectangle with its corners cut off by [cut]. */
    fun ring(l: Float, t: Float, r: Float, b: Float, cut: Float) =
        listOf(l + cut to t, r - cut to t, r to t + cut, r to b - cut, r - cut to b, l + cut to b, l to b - cut, l to t + cut)
    /** A block whose top is narrower by [side] and starts [front] further back and ends [back] sooner: sloped glass. */
    fun box(l: Float, t: Float, r: Float, b: Float, cut: Float, base: Float, top: Float, color: Color, side: Float = 0f, front: Float = 0f, back: Float = 0f) =
        add(Part(ring(l, t, r, b, cut), ring(l + side, t + front, r - side, b - back, cut), base, top, color))
    fun wheels(front: Float, back: Float, x: Float = 15f) {
        for (y in listOf(front, back)) for (l in listOf(x, 60f - x - 4f)) box(l, y, l + 4f, y + 9f, 1f, 0f, 7f, dark)
    }
    when (vehicle) {
        Vehicle.ARROW -> {
            prism(0f, 1f, rim, 30f, 2f, 53f, 54f, 30f, 45f, 7f, 54f)
            prism(1f, 7f, body, 30f, 9f, 47f, 48f, 30f, 40f, 13f, 48f)
        }
        Vehicle.CITY -> {
            box(15f, 6f, 45f, 55f, 9f, 0f, 1f, rim)
            wheels(13f, 39f)
            box(18f, 9f, 42f, 52f, 5f, 3f, 10f, body, side = 0.5f, front = 1f)
            box(19.5f, 22f, 40.5f, 50f, 3f, 10f, 16f, glass, side = 2.5f, front = 7f, back = 2f)
            box(22f, 29f, 38f, 48f, 3f, 16f, 17.5f, body)
        }
        Vehicle.ESTATE -> {
            box(15f, 1f, 45f, 59f, 8f, 0f, 1f, rim)
            wheels(9f, 42f)
            box(18f, 4f, 42f, 56f, 4f, 3f, 10f, body, side = 0.5f, front = 1f)
            box(19.5f, 18f, 40.5f, 55f, 2f, 10f, 16f, glass, side = 2.5f, front = 7f, back = 2f)
            box(22f, 25f, 38f, 53f, 2f, 16f, 17.5f, body)
            for (x in listOf(23f, 35f)) box(x, 28f, x + 2f, 50f, 0f, 17.5f, 19f, rim)
        }
        Vehicle.SPORT -> {
            box(13f, 2f, 47f, 57f, 8f, 0f, 1f, rim)
            wheels(12f, 38f, 14f)
            prism(2f, 8f, body, 25f, 4f, 35f, 4f, 40f, 11f, 41f, 25f, 39f, 32f, 44f, 40f, 43f, 54f, 17f, 54f, 16f, 40f, 21f, 32f, 19f, 25f, 20f, 11f)
            box(22f, 23f, 38f, 44f, 3f, 8f, 13f, glass, side = 3f, front = 8f, back = 6f)
            box(25f, 31f, 35f, 38f, 2f, 13f, 14f, shade)
            for (x in listOf(20f, 38f)) box(x, 50f, x + 2f, 52f, 0f, 8f, 11f, dark)
            box(17f, 49f, 43f, 54f, 1f, 11f, 12.5f, dark)
        }
        Vehicle.VAN -> {
            box(14f, 2f, 46f, 58f, 7f, 0f, 1f, rim)
            wheels(9f, 41f, 14f)
            box(17f, 5f, 43f, 55f, 4f, 3f, 12f, body)
            box(18f, 9f, 42f, 54f, 3f, 12f, 18f, glass, side = 1.5f, front = 7f)
            box(19.5f, 16f, 40.5f, 54f, 3f, 18f, 21f, body)
            // The pop-up roof and its hatch are what make it a camper.
            box(21f, 24f, 39f, 46f, 3f, 21f, 24f, rim)
            box(24f, 27f, 36f, 35f, 1f, 24f, 25f, dark)
        }
        Vehicle.SNAIL -> {
            /** Twelve corners pass for round at this size. */
            fun disc(r: Float, base: Float, top: Float, color: Color) =
                List(12) { val a = it * Math.PI / 6; 30f + r * cos(a).toFloat() to 36f + r * sin(a).toFloat() }.let { add(Part(it, it, base, top, color)) }
            box(21f, 8f, 39f, 58f, 8f, 0f, 1f, rim)
            box(23f, 10f, 37f, 56f, 6f, 1f, 6f, lerp(Day.blaze, Day.sheet, 0.55f))
            disc(14f, 6f, 14f, body)
            disc(10.5f, 14f, 17f, rim)
            disc(8f, 17f, 19.5f, body)
            disc(3.5f, 19.5f, 21f, rim)
            for (x in listOf(24f, 33f)) {
                box(x + 1f, 12f, x + 2.5f, 13.5f, 0f, 6f, 13f, dark)
                box(x, 11f, x + 3.5f, 14.5f, 1f, 13f, 16f, dark)
            }
        }
    }
}

/** The square of 60 in the picture of 66: a body seen from the side stays inside it at every angle. */
private const val FIT = 0.85f

/**
 * The marker of a driver in three dimensions, its nose [yaw] degrees clockwise from the top of the screen, looked at
 * [tilt] degrees from straight above. Drawn here and not as a body of the map: that one would vanish behind houses.
 * The same pictures stand in the picker. All shapes are this project's own, no maker's design.
 */
fun vehicleBitmap(density: Float, vehicle: Vehicle, body: Color, c: SignColors, yaw: Float = 0f, tilt: Float = 45f): Bitmap {
    val sy = sin(Math.toRadians(yaw.toDouble())).toFloat()
    val cy = cos(Math.toRadians(yaw.toDouble())).toFloat()
    val st = sin(Math.toRadians(tilt.toDouble())).toFloat()
    val ct = cos(Math.toRadians(tilt.toDouble())).toFloat()
    return canvas(density, 66f) {
        /** On the ground: to the right of the screen and away from the viewer. */
        fun ground(p: Pair<Float, Float>): Pair<Float, Float> {
            val x = (p.first - 30f) * FIT
            val f = (30f - p.second) * FIT
            return x * cy + f * sy to f * cy - x * sy
        }
        fun face(color: Color, shadow: Boolean, corners: List<Pair<Pair<Float, Float>, Float>>) {
            val path = Path()
            corners.forEachIndexed { i, (p, z) ->
                val x = 33f + p.first
                val y = 33f - p.second * ct - z * FIT * st
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, paint(color, shadow))
        }
        val parts = vehicleParts(vehicle, body, c).map { Triple(it, it.outline.map(::ground), it.lid.map(::ground)) }
        // The rim first, then from the ground up, and of what stands side by side the farther one first.
        val order = parts.take(1) + parts.drop(1).sortedWith(compareBy({ it.first.base }, { (_, ring) -> -ring.sumOf { it.second.toDouble() } / ring.size }))
        order.forEachIndexed { n, (part, ring, lid) ->
            // The farther walls first: the nearer ones and the lid paint over what is not seen.
            ring.indices.map { it to (it + 1) % ring.size }.sortedByDescending { (i, j) -> ring[i].second + ring[j].second }.forEach { (i, j) ->
                // Flanks in more shade than front and back.
                val side = abs(ring[j].second - ring[i].second) / hypot(ring[j].first - ring[i].first, ring[j].second - ring[i].second).coerceAtLeast(0.01f)
                val wall = listOf(ring[i] to part.base, ring[j] to part.base, lid[j] to part.top, lid[i] to part.top)
                face(lerp(part.color, Day.ink, 0.1f + 0.25f * side), false, wall)
            }
            face(part.color, n == 0, lid.map { it to part.top })
        }
    }
}

/** Keeps the picture of the vehicle on the map true to the angle it is looked at from. */
class VehicleLook(private val draw: (yaw: Float, tilt: Float) -> Bitmap) {
    private var style: Style? = null
    private var seen = -1

    /** [heading] of the vehicle, degrees from north. */
    fun look(style: Style, heading: Double, camera: CameraPosition) {
        // In steps of three degrees: finer is not seen, and each step is a new picture.
        val yaw = ((heading - camera.bearing).mod(360.0) / 3).roundToInt() % 120
        val tilt = (camera.tilt / 3).roundToInt()
        val view = tilt * 120 + yaw
        if (style === this.style && view == seen) return
        this.style = style
        seen = view
        style.addImage(VEHICLE, draw(yaw * 3f, tilt * 3f))
    }
}
