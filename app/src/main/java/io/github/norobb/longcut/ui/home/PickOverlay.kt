package io.github.norobb.longcut.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import io.github.norobb.longcut.ui.place.named
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.search.label
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.hardShadow
import kotlinx.coroutines.launch

/** A saved place is chosen on the map: tap a building, then save. */
@Composable
fun PickOverlay(m: AppModel, map: MapState, spot: Spot, at: LatLon?) {
    val name = stringResource(spot.label)
    val point = stringResource(R.string.map_point)
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler { m.picking = null }
    LaunchedEffect(Unit) {
        // Coming from the search, the keyboard would otherwise stay in front of the map.
        keyboard?.hide()
        map.inset = intArrayOf(0, 0, 0, 0)
        // Close enough for buildings to be drawn.
        (m.store.spots()[spot]?.at ?: m.here?.at ?: map.center)?.let { map.go(it, 17.0, tilt = 0.0) }
    }
    val res = LocalResources.current
    suspend fun address(at: LatLon) = try { m.core.reverse(at)?.named(res) } catch (_: CoreError) { null }
    // What will be saved is shown first.
    val chosen by produceState<Hit?>(null, at) { value = at?.let { address(it) } }
    fun save(at: LatLon) {
        scope.launch {
            val near = address(at)
            m.store.setSpot(spot, Hit(near?.name ?: point, near?.area.orEmpty(), "point", at))
            m.picking = null
        }
    }
    val board = RoundedCornerShape(14.dp)
    val frame = Modifier.widthIn(max = 600.dp).fillMaxWidth().hardShadow(board).clip(board).background(Sign.sheet)
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Text(
            stringResource(R.string.pick_hint, name),
            // The compass and the attribution keep clear of the card.
            Modifier.align(Alignment.TopCenter).onGloballyPositioned { map.inset = intArrayOf(0, it.boundsInRoot().bottom.roundToInt(), 0, 0) }
                .padding(12.dp).then(frame).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium,
        )
        // Above the map attribution.
        Column(Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 48.dp)) {
            Column(frame.padding(8.dp), Arrangement.spacedBy(8.dp)) {
                chosen?.takeIf { at != null }?.let { h ->
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                        Text(h.name, style = MaterialTheme.typography.titleMedium)
                        if (h.area.isNotEmpty()) Text(h.area, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
                    PlainButton({ m.picking = null }) { Text(stringResource(R.string.cancel)) }
                    PlainButton({ at?.let(::save) }, enabled = at != null, filled = true) { Text(stringResource(R.string.pick_save)) }
                }
            }
        }
    }
}
