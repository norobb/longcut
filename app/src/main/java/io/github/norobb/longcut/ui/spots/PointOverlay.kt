package io.github.norobb.longcut.ui.spots

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.Parked
import io.github.norobb.longcut.data.placeText
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.clock
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.search.FavouriteDialog
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.hardShadow
import kotlin.math.roundToInt

class PointActions(
    val go: () -> Unit = {},
    val save: () -> Unit = {},
    val park: () -> Unit = {},
    val forget: () -> Unit = {},
    val share: () -> Unit = {},
    val around: () -> Unit = {},
    val close: () -> Unit = {},
)

/** A point on the map and what one can do with it: go there, keep it, leave the car there, pass it on. */
@Composable
fun PointOverlay(m: AppModel, map: MapState, point: Hit) {
    val ctx = LocalContext.current
    val parked = m.store.parked()?.takeIf { it.at == point.at }
    val saved = m.store.favourites().firstOrNull { it.at == point.at }
    var naming by rememberSaveable { mutableStateOf(false) }
    val close = { m.point = null }
    BackHandler(m.pages.size == 1, close)
    LaunchedEffect(point.at) { if (map.covered(point.at)) map.go(point.at) }
    DisposableEffect(map) { onDispose { map.inset = intArrayOf(0, 0, 0, 0) } }
    if (naming) FavouriteDialog(
        saved?.name ?: point.name, saved != null,
        save = { m.store.setFavourite(point.at, point.copy(name = it)); m.point = point.copy(name = it); naming = false },
        delete = { m.store.setFavourite(point.at, null); naming = false; close() },
        close = { naming = false },
    )
    PointContent(
        saved?.let { point.copy(name = it.name) } ?: point, m.here?.let { meters(it.at, point.at) }, saved != null, parked,
        PointActions(
            go = { if (parked != null) m.walkTo(point) else m.goTo(point) },
            save = { naming = true },
            park = { m.store.park(Parked(point.at, System.currentTimeMillis(), point.area.ifBlank { point.name })); m.point = m.parkedHit() },
            forget = { m.store.park(null); close() },
            share = { sharePlace(ctx, point) },
            around = { m.point = null; m.lookAround(point.at) },
            close = close,
        ),
        // The board covers the lower edge: attribution and camera keep clear of it.
        onTop = { top, height -> map.inset = intArrayOf(0, 0, 0, (height - top).coerceAtLeast(0)) },
    )
}

fun sharePlace(ctx: Context, h: Hit) =
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, placeText(h)), null))

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PointContent(point: Hit, farM: Double?, saved: Boolean, parked: Parked?, on: PointActions, onTop: (Int, Int) -> Unit = { _, _ -> }) {
    val res = LocalResources.current
    val ctx = LocalContext.current
    val board = RoundedCornerShape(14.dp)
    Box(Modifier.fillMaxSize().onGloballyPositioned { }.windowInsetsPadding(WindowInsets.safeDrawing), Alignment.BottomCenter) {
        Column(
            Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp).widthIn(max = 600.dp).fillMaxWidth().heightIn(max = 520.dp)
                .onGloballyPositioned { c -> var root = c; while (true) root = root.parentLayoutCoordinates ?: break; onTop(c.boundsInRoot().top.roundToInt(), root.size.height) }
                .hardShadow(board).clip(board).background(Sign.sheet).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; heading() }) {
                    Text(if (parked != null) stringResource(R.string.park_title) else point.name, style = MaterialTheme.typography.titleLarge, color = Sign.ink)
                    val since = parked?.let { stringResource(R.string.park_since, clock(ctx, it.time)) }
                    val lines = listOfNotNull(since, if (parked != null) parked.name.ifBlank { null } else point.area.ifBlank { null }, farM?.let { stringResource(R.string.places_away, res.distance(it)) })
                    if (lines.isNotEmpty()) Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
                }
                IconTap(R.drawable.ic_close, stringResource(R.string.close), on.close)
            }
            Plate(Modifier.fillMaxWidth().padding(end = 8.dp), onClick = on.go) {
                if (parked != null) Icon(painterResource(R.drawable.ic_foot), null, Modifier.size(26.dp))
                Text(stringResource(if (parked != null) R.string.park_back else R.string.places_route), Modifier.weight(1f))
            }
            FlowRow(Modifier.fillMaxWidth().padding(end = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                @Composable
                fun act(icon: Int, text: Int, danger: Boolean = false, go: () -> Unit) = PlainButton(go, danger = danger) {
                    Icon(painterResource(icon), null, Modifier.size(22.dp))
                    Text(stringResource(text))
                }
                if (parked != null) act(R.drawable.ic_delete, R.string.park_forget, danger = true, go = on.forget)
                else {
                    act(R.drawable.ic_place, if (saved) R.string.point_edit else R.string.fav_save, go = on.save)
                    act(R.drawable.ic_parking, R.string.park_here, go = on.park)
                }
                act(R.drawable.ic_share, R.string.point_share, go = on.share)
                act(R.drawable.ic_restaurant, R.string.point_around, go = on.around)
            }
        }
    }
}

/** Walking, whatever is chosen for the next trip: the way to a parked car is on foot. */
fun AppModel.walkTo(h: Hit) {
    update { it.copy(profile = Profile.FOOT) }
    goTo(h)
}
