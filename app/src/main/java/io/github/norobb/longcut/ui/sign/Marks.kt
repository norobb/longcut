package io.github.norobb.longcut.ui.sign

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.ui.Sign
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.progressSemantics
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height

/** Trail mark of a route type. The shape tells them apart, not the colour. */
@Composable
fun Blaze(kind: Kind, modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = Sign.onBlaze) {
    Canvas(modifier.size(size)) {
        val s = this.size.width
        fun bar(y: Float) = drawRoundRect(color, Offset(s * 0.1f, y), Size(s * 0.8f, s * 0.22f), CornerRadius(s * 0.07f))
        when (kind) {
            Kind.SCENIC -> diamond(color, 1f)
            Kind.BALANCED -> { bar(s * 0.2f); bar(s * 0.58f) }
            Kind.DIRECT -> bar(s * 0.39f)
            // Round trip: open diamond, the way runs around the outside.
            Kind.ROUND -> drawPath(diamondPath(s * 0.12f), color, style = Stroke(s * 0.15f))
        }
    }
}

private fun DrawScope.diamondPath(inset: Float): androidx.compose.ui.graphics.Path {
    val s = size.width
    return roundedPath(listOf(Offset(s / 2, inset), Offset(s - inset, s / 2), Offset(s / 2, s - inset), Offset(inset, s / 2)), s * 0.09f)
}
private fun DrawScope.diamond(color: Color, alpha: Float) = drawPath(diamondPath(0f), color, alpha)

/** Waymark of a highlight; filled once you have been there (signature 3). */
@Composable
fun HighlightMark(passed: Boolean, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val fill by animateFloatAsState(if (passed) 1f else 0f, plateSpring(), label = "Marke")
    val ink = Sign.ink
    val paint = Sign.blaze
    Canvas(modifier.size(size)) {
        diamond(paint, fill.coerceIn(0f, 1f))
        drawPath(diamondPath(size.toPx() * 0.07f), ink, style = Stroke(2.dp.toPx()))
    }
}

/** Post: vertical line at the left behind the content, on which the signs hang. */
@Composable
fun Modifier.post(x: Dp = 26.dp, width: Dp = 8.dp): Modifier {
    val c = Sign.post
    return drawBehind {
        val left = if (layoutDirection == LayoutDirection.Ltr) x.toPx() else size.width - x.toPx() - width.toPx()
        drawRoundRect(c, Offset(left, 0f), Size(width.toPx(), size.height), CornerRadius(2.dp.toPx()))
    }
}

/** Signs below each other on the post; it sticks out a little at the top and bottom. */
@Composable
fun PostColumn(modifier: Modifier = Modifier, gap: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.post(), Arrangement.spacedBy(gap), content = content)

/** Waiting: three waymarks light up one after another. Without animation they stand still. */
@Composable
fun Waiting(modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "Warten").animateFloat(0f, 3f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "Marke")
    val paint = Sign.blaze
    val ink = Sign.ink
    Canvas(modifier.size(68.dp, 20.dp).progressSemantics()) {
        val d = this.size.height
        repeat(3) { i ->
            translate(left = i * (d + 4.dp.toPx())) {
                val p = roundedPath(listOf(Offset(d / 2, 1.dp.toPx()), Offset(d - 1.dp.toPx(), d / 2), Offset(d / 2, d - 1.dp.toPx()), Offset(1.dp.toPx(), d / 2)), d * 0.09f)
                if (t.value.toInt() == i) drawPath(p, paint)
                drawPath(p, ink, style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/** Progress bar; without [progress] a segment moves back and forth. */
@Composable
fun Bar(modifier: Modifier = Modifier, progress: Float? = null) {
    val t = rememberInfiniteTransition(label = "Balken").animateFloat(0f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "Lage")
    val track = Sign.sheetHigh
    val ink = Sign.ink
    Canvas(modifier.fillMaxWidth().height(6.dp).then(if (progress == null) Modifier.progressSemantics() else Modifier.progressSemantics(progress))) {
        val w = size.width * (progress ?: 0.3f).coerceIn(0f, 1f)
        val x = if (progress == null) (size.width - w) * t.value else 0f
        val left = if (layoutDirection == LayoutDirection.Ltr) x else size.width - x - w
        val r = CornerRadius(2.dp.toPx())
        drawRoundRect(track, cornerRadius = r)
        drawRoundRect(ink, Offset(left, 0f), Size(w, size.height), r)
    }
}
