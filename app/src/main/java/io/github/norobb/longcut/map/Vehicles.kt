package io.github.norobb.longcut.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import io.github.norobb.longcut.data.Vehicle
import io.github.norobb.longcut.data.VehicleColour
import io.github.norobb.longcut.ui.Day
import io.github.norobb.longcut.ui.SignColors
import kotlin.math.roundToInt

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

/**
 * The marker of a driver, seen from above and pointing up: the map turns it with the direction and lays it flat.
 * The same pictures stand in the picker. All shapes are this project's own, no maker's design.
 */
fun vehicleBitmap(density: Float, vehicle: Vehicle, body: Color, c: SignColors): Bitmap {
    if (vehicle == Vehicle.ARROW) return meDot(density, true, body, c)
    val rim = Day.sheet
    val dark = Day.ink
    val glass = lerp(Day.water, Day.sheet, 0.7f)
    val shade = lerp(body, dark, 0.3f)
    return canvas(density, 66f) {
        // Drawn in a 60 dp square; the margin keeps rim and shadow whole.
        translate(3f, 3f)
        fun box(l: Float, t: Float, r: Float, b: Float, round: Float, p: Paint) = drawRoundRect(RectF(l, t, r, b), round, round, p)
        fun poly(vararg p: Float) = Path().apply { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]); close() }
        /** Light rim and shadow first, then the body: it stays readable on light and on dark maps. */
        fun hull(path: Path, fill: Color) {
            drawPath(path, paint(rim, true).apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = 5f; strokeJoin = Paint.Join.ROUND })
            drawPath(path, paint(fill))
        }
        fun outline(l: Float, t: Float, r: Float, b: Float, round: Float) = Path().apply { addRoundRect(RectF(l, t, r, b), round, round, Path.Direction.CW) }
        fun wheels(front: Float, back: Float, x: Float = 15f) {
            for (y in listOf(front, back)) for (l in listOf(x, 60f - x - 4f)) box(l, y, l + 4f, y + 9f, 1.5f, paint(dark))
        }
        when (vehicle) {
            Vehicle.CITY -> {
                wheels(16f, 36f)
                hull(outline(18f, 11f, 42f, 50f, 11f), body)
                drawPath(poly(22f, 24f, 38f, 24f, 36f, 18f, 24f, 18f), paint(glass))
                box(21.5f, 25.5f, 38.5f, 40f, 4f, paint(shade))
                box(23f, 41.5f, 37f, 45.5f, 2f, paint(glass))
            }
            Vehicle.ESTATE -> {
                wheels(12f, 39f)
                hull(outline(18f, 5f, 42f, 55f, 8f), body)
                drawPath(poly(21.5f, 23f, 38.5f, 23f, 36f, 17f, 24f, 17f), paint(glass))
                box(21.5f, 24.5f, 38.5f, 46f, 3f, paint(shade))
                for (x in listOf(24f, 34f)) box(x, 27f, x + 2f, 44f, 1f, paint(rim))
                box(23f, 47.5f, 37f, 50.5f, 1.5f, paint(glass))
            }
            Vehicle.SPORT -> {
                wheels(13f, 37f, 14f)
                hull(poly(25f, 5f, 35f, 5f, 40f, 12f, 41f, 25f, 39f, 32f, 44f, 40f, 43f, 53f, 17f, 53f, 16f, 40f, 21f, 32f, 19f, 25f, 20f, 12f), body)
                drawPath(poly(23f, 32f, 37f, 32f, 34f, 24f, 26f, 24f), paint(glass))
                box(24f, 33f, 36f, 40f, 3f, paint(shade))
                drawPath(poly(25f, 41f, 35f, 41f, 37f, 45f, 23f, 45f), paint(glass))
                box(17.5f, 48f, 42.5f, 52f, 1.5f, paint(dark))
            }
            Vehicle.VAN -> {
                wheels(11f, 40f, 14f)
                hull(outline(17f, 6f, 43f, 54f, 6f), body)
                box(21f, 10f, 39f, 16f, 2f, paint(glass))
                // The pop-up roof and its hatch are what make it a camper.
                box(21f, 20f, 39f, 42f, 3f, paint(rim))
                box(24f, 23f, 36f, 31f, 1.5f, paint(dark))
                box(29.5f, 23f, 30.5f, 31f, 0f, paint(glass))
                box(26f, 45f, 34f, 50f, 1.5f, paint(shade))
            }
            Vehicle.SNAIL -> {
                val foot = lerp(Day.blaze, Day.sheet, 0.55f)
                val line = paint(dark).apply { style = Paint.Style.STROKE; strokeWidth = 2f; strokeCap = Paint.Cap.ROUND }
                for (x in listOf(-1f, 1f)) {
                    drawLine(30f + 3f * x, 14f, 30f + 9f * x, 5f, paint(rim).apply { strokeWidth = 5f; strokeCap = Paint.Cap.ROUND })
                    drawLine(30f + 3f * x, 14f, 30f + 9f * x, 5f, line)
                    drawCircle(30f + 9f * x, 5f, 2.6f, paint(dark))
                }
                hull(outline(23f, 10f, 37f, 56f, 7f), foot)
                drawCircle(30f, 36f, 16f, paint(rim, true))
                drawCircle(30f, 36f, 14f, paint(body))
                // The shell's spiral, from the inside out.
                val turn = paint(rim).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f; strokeCap = Paint.Cap.ROUND }
                drawArc(RectF(21f, 27f, 39f, 45f), 90f, 270f, false, turn)
                drawArc(RectF(25f, 27f, 39f, 41f), 0f, 180f, false, turn)
                drawArc(RectF(25f, 30f, 35f, 40f), 180f, 200f, false, turn)
            }
            Vehicle.ARROW -> {}
        }
    }
}
