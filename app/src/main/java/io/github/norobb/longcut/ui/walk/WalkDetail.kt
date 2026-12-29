package io.github.norobb.longcut.ui.walk

import io.github.norobb.longcut.ui.height
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Walk
import io.github.norobb.longcut.map.MapFiles
import io.github.norobb.longcut.map.MapRoute
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.map.LongcutMap
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.placeIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun WalkPage(m: AppModel, id: Long) {
    var walk by remember(id) { mutableStateOf<Walk?>(null) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(id) {
        walk = withContext(Dispatchers.IO) { m.store.walks().firstOrNull { it.id == id } }
        if (walk == null) m.back()
    }
    WalkContent(
        walk, m.maps, onlineMap = m.settings.onlineMap,
        onBack = m::back,
        onRate = { liked -> walk?.let { walk = m.rate(it, liked) } },
        onShare = { sharing = true },
        onDelete = { walk?.let(m.store::delete); m.back() },
    )
    walk?.takeIf { sharing }?.let {
        ShareSheet(it.route, walkName(it), onClose = { sharing = false }, hide = true, profile = it.profile)
    }
}

@Composable
fun WalkContent(walk: Walk?, maps: List<MapFiles>, onBack: () -> Unit, onRate: (Boolean) -> Unit, onShare: () -> Unit, onDelete: () -> Unit, onlineMap: Boolean = false) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints {
            val wide = maxWidth >= 600.dp
            val mapHeight = maxHeight * 0.42f
            val map: @Composable (Modifier) -> Unit = { modifier ->
                Box(modifier) {
                    if (walk != null) WalkMap(walk, maps, wide, onlineMap)
                    Text(
                        stringResource(R.string.map_credit),
                        Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing.only(if (wide) WindowInsetsSides.Start + WindowInsetsSides.Bottom else WindowInsetsSides.Start))
                            .padding(4.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    FilledTonalIconButton(onBack, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start)).padding(12.dp)) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                }
            }
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (walk == null) LoadingIndicator(Modifier.padding(32.dp))
                    else Details(walk, onRate, onShare) { confirm = true }
                }
            }
            if (wide) Row(Modifier.fillMaxSize()) {
                map(Modifier.weight(1f).fillMaxHeight())
                body(Modifier.width((this@BoxWithConstraints.maxWidth * 0.45f).coerceAtMost(440.dp)).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End)))
            } else Column(Modifier.fillMaxSize()) {
                map(Modifier.fillMaxWidth().height(mapHeight))
                body(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.walk_delete_title)) },
        text = { Text(stringResource(R.string.walk_delete_text)) },
        confirmButton = { TextButton({ confirm = false; onDelete() }) { Text(stringResource(R.string.walk_delete)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun WalkMap(walk: Walk, maps: List<MapFiles>, wide: Boolean, onlineMap: Boolean) {
    val line = walk.route.line
    val state = remember(walk.id) { MapState(line.first(), 14.0) }
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = if (wide) WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp
    LaunchedEffect(walk.id) {
        with(density) {
            val edge = 32.dp.roundToPx()
            state.inset = intArrayOf(edge, edge + top.roundToPx(), edge, edge + bottom.roundToPx())
        }
        // Erst wenn die Karte da ist: MapState.fit läuft davor in eine Endlosschleife.
        while (state.center == null) delay(50)
        state.fit(line, 1)
    }
    LongcutMap(
        state, maps, Modifier.fillMaxSize(), onlineMap = onlineMap,
        routes = remember(walk.route) { listOf(MapRoute(walk.route, true)) },
        marks = remember(walk.route) {
            walk.route.pois.map { Mark(it.at, "poi-${it.kind}", it.name) } + Mark(line.last(), "pin", pin = true) + Mark(line.first(), "start")
        },
    )
}

@Composable
private fun Details(walk: Walk, onRate: (Boolean) -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val res = LocalResources.current
    val ctx = LocalContext.current
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 24.dp + nav),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column {
            Text(walkName(walk), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMediumEmphasized)
            Text(walkDate(ctx, walk.id), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!walk.arrived) Text(stringResource(R.string.walk_ended_early), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Number(res.distance(walk.walkedM), stringResource(R.string.walk_distance))
            Number(res.minutes(walk.durS), stringResource(R.string.walk_time))
            // Der Anstieg gehört zur ganzen Route, also nur bei angekommenen Wegen.
            if (walk.arrived) Number(LocalResources.current.height(walk.route.upM), stringResource(R.string.walk_climb))
        }
        val why = walk.route.why.mapNotNull { w -> WHY[w.k]?.let { it to w.m } }
        if (why.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section(stringResource(if (walk.arrived) R.string.walk_why else R.string.walk_why_planned))
            why.forEach { (label, meters) ->
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.walk_of, res.distance(meters), res.distance(walk.route.lenM)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LinearWavyProgressIndicator(
                        progress = { (meters / walk.route.lenM).toFloat().coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().padding(top = 4.dp).clearAndSetSemantics {},
                    )
                }
            }
        }
        val pois = walk.highlights(8)
        if (pois.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section(stringResource(R.string.walk_passed))
            pois.forEach {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(placeIcon(it.kind)), null, tint = MaterialTheme.colorScheme.primary)
                    Text(it.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section(stringResource(R.string.walk_question))
            Rating(walk.liked, onRate, Modifier.fillMaxWidth())
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onShare, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(painterResource(R.drawable.ic_share), null)
                Text(stringResource(R.string.share_open), Modifier.padding(start = 8.dp))
            }
            OutlinedButton(onDelete, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(painterResource(R.drawable.ic_delete), null)
                Text(stringResource(R.string.walk_delete), Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun Section(text: String) =
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)

@Composable
private fun Number(value: String, label: String) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(value, style = MaterialTheme.typography.headlineMediumEmphasized)
    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val WHY = mapOf(
    "sea" to R.string.walk_why_sea, "promenade" to R.string.walk_why_promenade, "water" to R.string.walk_why_water,
    "historic" to R.string.walk_why_historic, "view" to R.string.walk_why_view, "forest" to R.string.walk_why_forest,
    "green" to R.string.walk_why_green, "quiet" to R.string.walk_why_quiet, "shade" to R.string.walk_why_shade, "lit" to R.string.walk_why_lit,
    "lit_estimated" to R.string.walk_why_lit_estimated,
)
