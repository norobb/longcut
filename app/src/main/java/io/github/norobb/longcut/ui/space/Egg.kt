package io.github.norobb.longcut.ui.space

import android.icu.text.CompactDecimalFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.Point
import io.github.norobb.longcut.ui.sign.swingIn
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlinx.coroutines.launch

internal const val LIGHT_YEAR_KM = 9.4607e12

/** Mean distances; at the end of 2026 Voyager 1 is about one light day away. */
private val TARGETS = listOf(
    R.string.space_moon to 384_400.0,
    R.string.space_sun to 149.6e6,
    R.string.space_mars to 225e6,
    null to 25.9e9,
    null to 4.24 * LIGHT_YEAR_KM,
    R.string.space_andromeda to 2.5e6 * LIGHT_YEAR_KM,
)
private val PROPER = mapOf(3 to "Voyager 1", 4 to "Proxima Centauri")

/** Years on foot at 5 km/h, without a break. */
fun walkingYears(km: Double) = km / 5.0 / 8766.0

/** A signpost to distant destinations; the signs can be given a push around the post. */
@Composable
fun EggPage(back: () -> Unit) {
    val spin = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    val compact = CompactDecimalFormat.getInstance(LocalConfiguration.current.locales[0], CompactDecimalFormat.CompactStyle.LONG)
        .apply { maximumSignificantDigits = 2 }
    Surface(Modifier.fillMaxSize(), color = Sign.ground) {
        Column(Modifier.safeDrawingPadding()) {
            IconTap(R.drawable.ic_back, stringResource(R.string.back), back)
            Text(stringResource(R.string.egg_title), Modifier.padding(horizontal = 20.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.egg_hint), Modifier.padding(horizontal = 20.dp, vertical = 4.dp), color = Sign.post)
            BoxWithConstraints(
                Modifier.fillMaxSize().draggable(
                    rememberDraggableState { d -> scope.launch { spin.snapTo(spin.value + d / 3f) } }, Orientation.Horizontal,
                    // Swings out like a nudged sign; without system animations it stops at once.
                    onDragStopped = { v ->
                        spin.animateDecay(v / 3f, exponentialDecay(frictionMultiplier = 0.6f))
                        // At rest every sign points fully left or right, otherwise it would be unreadable.
                        spin.animateTo(round(spin.value / 180) * 180, spring(dampingRatio = 0.35f, stiffness = 120f))
                    },
                ),
            ) {
                val half = maxWidth / 2
                Box(Modifier.align(Alignment.Center).width(12.dp).fillMaxHeight().background(Sign.post, RoundedCornerShape(3.dp)))
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                    TARGETS.forEachIndexed { i, (name, km) ->
                        val angle = (spin.value + if (i % 2 == 0) 0f else 180f) * PI / 180
                        val face = cos(angle).toFloat()
                        val right = face >= 0
                        Plate(
                            Modifier.padding(vertical = 7.dp).offset(x = if (right) half - 4.dp else 4.dp).width(half - 4.dp).swingIn(i, Unit)
                                // Seen from the side the sign gets narrow, never mirrored.
                                .graphicsLayer {
                                    scaleX = abs(face).coerceAtLeast(0.12f)
                                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (right) 0f else 1f, 0.5f)
                                },
                            point = if (right) Point.RIGHT else Point.LEFT,
                        ) {
                            Column {
                                Text(name?.let { stringResource(it) } ?: PROPER.getValue(i), style = MaterialTheme.typography.titleMedium)
                                // Above ten billion kilometres the number only means something in light years.
                                Text(if (km < 1e11) res.distance(km * 1000) else stringResource(R.string.space_ly, compact.format(km / LIGHT_YEAR_KM)), style = MaterialTheme.typography.bodyMedium)
                                Text(stringResource(R.string.egg_years, compact.format(walkingYears(km))), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
