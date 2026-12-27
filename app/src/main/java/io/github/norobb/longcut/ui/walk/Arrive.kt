package io.github.norobb.longcut.ui.walk

import android.graphics.Matrix
import android.graphics.Path
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Feat
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.Parked
import io.github.norobb.longcut.data.Walk
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.data.learn
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.placeIcon

/** Deckt die Karte ganz ab; [map] bleibt deshalb unberührt. */
@Composable
fun ArriveOverlay(m: AppModel, @Suppress("UNUSED_PARAMETER") map: MapState) {
    val walk = Guide.finished.collectAsState().value ?: return
    val close = { Guide.finished.value = null }
    BackHandler(onBack = close)
    val here = m.here?.at ?: walk.route.line.lastOrNull()
    ArriveContent(
        walk, onRate = { Guide.finished.value = m.rate(walk, it) }, onClose = close,
        parked = m.store.parked() != null,
        onPark = if (walk.profile == Profile.CAR && walk.arrived && here != null) ({ m.store.park(Parked(here, System.currentTimeMillis(), walk.to)) }) else null,
    )
}

@Composable
fun ArriveContent(walk: Walk, onRate: (Boolean) -> Unit, onClose: () -> Unit, parked: Boolean = false, onPark: (() -> Unit)? = null) {
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    Pane(Modifier.weight(1f)) { Moment(walk) }
                    Pane(Modifier.weight(1f)) { Park(parked, onPark); Question(walk, onRate, onClose) }
                }
            } else {
                Pane(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    Moment(walk)
                    Park(parked, onPark)
                    Question(walk, onRate, onClose)
                }
            }
        }
    }
}

@Composable
private fun Pane(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

@Composable
private fun Moment(walk: Walk) {
    val res = androidx.compose.ui.platform.LocalResources.current
    Text(
        stringResource(if (walk.arrived) R.string.walk_arrived else R.string.walk_ended_early),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMediumEmphasized,
        textAlign = TextAlign.Center,
    )
    val shape = when {
        walk.liked == true -> MaterialShapes.Sunny
        walk.liked == false -> MaterialShapes.Cookie4Sided
        walk.arrived -> MaterialShapes.Cookie9Sided
        else -> MaterialShapes.Square
    }
    val color = if (walk.arrived) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest
    MorphBadge(shape, color, Modifier.widthIn(max = 260.dp).fillMaxWidth(0.72f)) {
        Text(
            res.distance(walk.walkedM),
            Modifier.fillMaxWidth(0.72f),
            style = MaterialTheme.typography.displayLargeEmphasized.copy(textAlign = TextAlign.Center),
            autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 57.sp),
            maxLines = 1,
        )
    }
    val time = res.minutes(walk.durS)
    Text(
        if (walk.to.isEmpty()) stringResource(R.string.walk_summary_round, time)
        else stringResource(if (walk.arrived) R.string.walk_summary_to else R.string.walk_summary_towards, time, walk.to),
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center,
    )
    val pois = walk.highlights(3)
    if (pois.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.walk_passed), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        pois.forEach {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(placeIcon(it.kind)), null, tint = MaterialTheme.colorScheme.primary)
                Text(it.name, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Arrived by car: where it stands is worth keeping. */
@Composable
private fun Park(parked: Boolean, onPark: (() -> Unit)?) {
    if (onPark == null) return
    if (parked) Text(stringResource(R.string.park_kept), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
    else PlainButton(onPark, Modifier.fillMaxWidth()) {
        Icon(painterResource(R.drawable.ic_parking), null)
        Text(stringResource(R.string.park_here))
    }
}

@Composable
private fun Question(walk: Walk, onRate: (Boolean) -> Unit, onClose: () -> Unit) {
    Text(
        stringResource(if (walk.arrived) R.string.walk_question else R.string.walk_question_ended),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLargeEmphasized,
        textAlign = TextAlign.Center,
    )
    Rating(walk.liked, onRate, Modifier.fillMaxWidth())
    // Nur behaupten, was wirklich passiert: kurze oder unauffällige Wege ändern nichts.
    val learned = remember(walk) { learn(List(Feat.COUNT) { 0f }, walk).any { it != 0f } }
    Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        walk.liked?.let {
            val text = when {
                !learned -> R.string.walk_noted
                it -> R.string.walk_noted_more
                else -> R.string.walk_noted_less
            }
            Text(stringResource(text), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (walk.liked == null) TextButton(onClose, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.close)) }
    else Button(onClose, Modifier.heightIn(min = 56.dp).fillMaxWidth()) { Text(stringResource(R.string.walk_done), style = MaterialTheme.typography.titleMedium) }
}

/** Form, die federnd in die jeweils nächste übergeht. */
@Composable
private fun MorphBadge(target: RoundedPolygon, color: androidx.compose.ui.graphics.Color, modifier: Modifier, content: @Composable () -> Unit) {
    var from by remember { mutableStateOf(MaterialShapes.Circle) }
    var to by remember { mutableStateOf(MaterialShapes.Circle) }
    val progress = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(target) {
        if (target !== to) {
            progress.snapTo(0f)
            from = to
            to = target
            progress.animateTo(1f, spec)
        }
    }
    val morph = remember(from, to) { Morph(from, to) }
    val path = remember { Path() }
    Box(
        modifier.aspectRatio(1f).drawBehind {
            path.rewind()
            morph.toPath(progress.value, path)
            path.transform(Matrix().apply { setScale(size.width, size.height) })
            rotate(progress.value * 40f - 40f) { drawPath(path.asComposePath(), color) }
        },
        contentAlignment = Alignment.Center,
    ) { content() }
}
