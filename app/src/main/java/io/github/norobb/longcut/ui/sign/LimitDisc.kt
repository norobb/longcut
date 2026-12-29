package io.github.norobb.longcut.ui.sign

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.ui.Day
import kotlin.math.sqrt

/** The words for the sign: "limit 50". */
fun Resources.limitWords(kmh: Int) = if (kmh == 255) getString(R.string.drive_no_limit) else "${getString(R.string.drive_limit)} ${shown(kmh)}"

/**
 * The real road sign, [size] pixels across: red ring and black number, or at 255 the black stripes that lift every limit.
 * It keeps its colours at night, like the sign beside the road. [font] is National Park.
 */
fun drawLimit(canvas: Canvas, size: Float, kmh: Int, font: Typeface) {
    val c = size / 2
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun disc(r: Float, color: Color) {
        p.color = color.toArgb()
        canvas.drawCircle(c, c, r, p)
    }
    if (kmh == 255) {
        disc(c, Day.ink)
        disc(c * 0.95f, Day.sheet)
        p.color = Day.ink.toArgb()
        p.strokeWidth = size * 0.035f
        canvas.save()
        canvas.rotate(-45f, c, c)
        for (i in -2..2) {
            val y = i * size * 0.075f
            val half = sqrt(c * c * 0.92f - y * y)
            canvas.drawLine(c - half, c + y, c + half, c + y, p)
        }
        canvas.restore()
        return
    }
    // The white rim lifts the ring off a dark map.
    disc(c, Day.sheet)
    disc(c * 0.95f, Day.rowan)
    disc(c * 0.73f, Day.sheet)
    val text = "${shown(kmh)}"
    p.color = Day.ink.toArgb()
    p.typeface = font
    p.fontVariationSettings = "'wght' 800"
    p.textSize = size * if (text.length > 2) 0.36f else 0.5f
    val b = Rect()
    p.getTextBounds(text, 0, text.length, b)
    canvas.drawText(text, c - b.exactCenterX(), c - b.exactCenterY(), p)
}

@Composable
fun LimitDisc(kmh: Int, modifier: Modifier = Modifier) {
    val res = LocalContext.current.resources
    val font = remember(res) { res.getFont(R.font.national_park) }
    val words = res.limitWords(kmh)
    Canvas(modifier.size(56.dp).semantics { contentDescription = words }) {
        drawIntoCanvas { drawLimit(it.nativeCanvas, size.width, kmh, font) }
    }
}
