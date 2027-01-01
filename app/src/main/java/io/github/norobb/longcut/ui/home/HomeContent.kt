package io.github.norobb.longcut.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.ui.search.icon
import io.github.norobb.longcut.ui.search.label
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.label
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.draw.clip
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.MapButton
import io.github.norobb.longcut.ui.sign.Option
import io.github.norobb.longcut.ui.sign.Picker
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.PostColumn
import io.github.norobb.longcut.ui.sign.Waiting
import io.github.norobb.longcut.ui.sign.hardShadow
import io.github.norobb.longcut.ui.sign.swingIn

private val ROUND_MINUTES = listOf(30, 60, 90)

data class HomeUi(
    val profile: Profile,
    val notice: Notice? = null,
    val hasRegion: Boolean = true,
    /** Accuracy in metres, only for [Notice.INACCURATE]. */
    val accuracy: Double = 0.0,
    val found: Boolean = true,
    /** The wish in words exists only with an AI account set up. */
    val wish: Boolean = false,
    /** The saved places that exist. */
    val spots: Map<Spot, Hit> = emptyMap(),
    val satellite: Boolean = false,
    /** The app crashed last time and that has not been answered yet. */
    val crashed: Boolean = false,
    /** Places saved under own names. */
    val favourites: List<Hit> = emptyList(),
    val parked: Boolean = false,
    /** Places come from a region on the phone; the live map alone has none. */
    val places: Boolean = true,
    val start: Hit? = null,
)

class HomeActions(
    val start: () -> Unit = {},
    val search: () -> Unit = {},
    val profile: (Profile) -> Unit = {},
    val locate: () -> Unit = {},
    val round: (Int) -> Unit = {},
    val open: (Page) -> Unit = {},
    val act: (Notice) -> Unit = {},
    val dismiss: (Notice) -> Unit = {},
    /** Covered edge in pixels: left, top, right, bottom. */
    val inset: (IntArray) -> Unit = {},
    val spot: (Hit) -> Unit = {},
    val satellite: () -> Unit = {},
    val report: () -> Unit = {},
    val dismissCrash: () -> Unit = {},
    /** The parked car, or a place to leave it. */
    val parking: () -> Unit = {},
    /** Restaurants, shops and the like right on the map. */
    val places: () -> Unit = {},
)

/**
 * Controls above the map. In portrait, search at the top and tools at the bottom; from 600 dp width everything on
 * the left.
 */
@Composable
fun HomeContent(ui: HomeUi, on: HomeActions, menuOpen: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(menuOpen) }
    BackHandler(open) { open = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val density = LocalDensity.current
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        var topEnd by remember { mutableIntStateOf(0) }
        var bottomStart by remember { mutableIntStateOf(height) }
        var sideEnd by remember { mutableIntStateOf(0) }
        fun report() = on.inset(if (wide) intArrayOf(sideEnd, 0, 0, 0) else intArrayOf(0, topEnd, 0, (height - bottomStart).coerceAtLeast(0)))

        if (open) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { open = false } })

        val top: @Composable () -> Unit = {
            val origin = ui.start?.name ?: stringResource(if (ui.found) R.string.route_my_location else R.string.search_hint_start)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SearchPlate(origin, R.drawable.ic_locate, false, on.start)
                SearchPlate(stringResource(R.string.search_hint), R.drawable.ic_search, !open, on.search)
            }
            if (ui.spots.isNotEmpty() || ui.favourites.isNotEmpty()) SpotRow(ui.spots, ui.favourites, on.spot)
            if (ui.wish) PlainButton({ on.open(Page.Wish) }, Modifier.widthIn(max = 600.dp).fillMaxWidth().background(Sign.sheet, RoundedCornerShape(12.dp))) {
                Text(stringResource(R.string.ai_wish_title))
            }
            NoticeBar(ui, on)
            if (ui.crashed) Note(stringResource(R.string.crash_hint), stringResource(R.string.crash_report), on.report, on.dismissCrash)
        }
        val toolbar: @Composable () -> Unit = {
            Toolbar(ui.profile, on, Modifier.padding(start = if (wide) 0.dp else 12.dp, end = if (wide) 0.dp else 12.dp, bottom = 12.dp))
        }
        val actions: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.Bottom) {
                // With the menu open the buttons give way, otherwise the map attribution wraps.
                // Two by two: in a single row they would push the round trips off a narrow screen.
                if (!open) {
                    Column {
                        if (ui.places) MapButton(R.drawable.ic_restaurant, stringResource(R.string.point_around), on.places, Modifier.padding(end = 12.dp, bottom = 12.dp))
                        MapButton(
                            R.drawable.ic_satellite, stringResource(if (ui.satellite) R.string.map_plain else R.string.map_satellite), on.satellite,
                            Modifier.padding(end = 12.dp, bottom = 12.dp), tint = if (ui.satellite) Sign.water else Sign.ink,
                        )
                    }
                    Column {
                        if (ui.found || ui.parked) MapButton(
                            R.drawable.ic_parking, stringResource(if (ui.parked) R.string.park_title else R.string.park_here), on.parking,
                            Modifier.padding(end = 12.dp, bottom = 12.dp), tint = if (ui.parked) Sign.water else Sign.ink,
                        )
                        MapButton(
                            R.drawable.ic_locate, stringResource(R.string.home_locate), on.locate, Modifier.padding(end = 12.dp, bottom = 12.dp),
                            tint = if (ui.found) Sign.ink else Sign.post,
                        )
                    }
                }
                if (ui.hasRegion) RoundMenu(open, { open = it }, on.round)
            }
        }

        if (wide) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Column(
                    Modifier.width(420.dp).fillMaxHeight().onGloballyPositioned { sideEnd = it.boundsInRoot().right.roundToInt(); report() },
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) { top() }
                    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        toolbar()
                    }
                }
                // Above the map attribution, which runs along the bottom beside the column.
                Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 20.dp)) { actions() }
            }
        } else {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                // With a large font the upper part scrolls instead of ending up under the tools.
                val free = with(density) { bottomStart.toDp() } - 48.dp
                Column(
                    Modifier.align(Alignment.TopCenter).heightIn(max = free.coerceAtLeast(120.dp))
                        .onGloballyPositioned { topEnd = it.boundsInRoot().bottom.roundToInt(); report() }
                        .verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { top() }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        // The open menu is only there briefly and should not shift the visible map area.
                        .onGloballyPositioned { if (!open) { bottomStart = it.boundsInRoot().top.roundToInt(); report() } },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.align(Alignment.End)) { actions() }
                    toolbar()
                }
            }
        }
    }
}

/** The search leads somewhere, so a sign. While the round trips are open, it steps back. */
@Composable
private fun SearchPlate(label: String, icon: Int, lead: Boolean, onClick: () -> Unit) {
    Plate(
        Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        color = if (lead) Sign.blaze else Sign.sheet, contentColor = if (lead) Sign.onBlaze else Sign.ink,
        onClick = onClick, padding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp))
        Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The saved places as quick destinations. */
@Composable
private fun SpotRow(spots: Map<Spot, Hit>, favourites: List<Hit>, go: (Hit) -> Unit) {
    FlowRow(Modifier.widthIn(max = 600.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        Spot.entries.forEach { s ->
            val hit = spots[s] ?: return@forEach
            PlainButton({ go(hit) }, Modifier.background(Sign.sheet, RoundedCornerShape(12.dp))) {
                Icon(painterResource(s.icon), null, Modifier.size(22.dp))
                Text(stringResource(s.label))
            }
        }
        favourites.forEach { hit ->
            PlainButton({ go(hit) }, Modifier.background(Sign.sheet, RoundedCornerShape(12.dp))) {
                Icon(painterResource(R.drawable.ic_place), null, Modifier.size(22.dp))
                Text(hit.name)
            }
        }
    }
}

private fun Notice.text() = when (this) {
    Notice.NO_REGION -> R.string.live_hint
    Notice.ASK -> R.string.home_ask
    Notice.BLOCKED -> R.string.home_blocked
    Notice.APPROXIMATE -> R.string.home_approximate
    Notice.OFF -> R.string.home_off
    Notice.SEARCHING -> R.string.home_searching
    Notice.OUTSIDE -> R.string.live_hint
    Notice.INACCURATE -> R.string.home_inaccurate
    Notice.LONG_PRESS -> R.string.home_long_press
}

private fun Notice.action() = when (this) {
    Notice.NO_REGION -> R.string.live_map
    Notice.ASK -> R.string.home_allow
    Notice.BLOCKED -> R.string.home_app_settings
    Notice.APPROXIMATE -> R.string.home_allow_precise
    Notice.OFF -> R.string.home_turn_on
    Notice.OUTSIDE -> R.string.live_map
    Notice.SEARCHING, Notice.INACCURATE, Notice.LONG_PRESS -> null
}

@Composable
private fun NoticeBar(ui: HomeUi, on: HomeActions) {
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val res = LocalResources.current
    AnimatedContent(ui.notice, transitionSpec = { fadeIn(spec) togetherWith fadeOut(spec) }, label = "notice") { n ->
        if (n == null) return@AnimatedContent
        val small = n == Notice.SEARCHING
        val board = RoundedCornerShape(14.dp)
        val base = Modifier.widthIn(max = 600.dp).then(if (small) Modifier else Modifier.fillMaxWidth())
            .hardShadow(board).clip(board).background(Sign.sheet).semantics { liveRegion = LiveRegionMode.Polite }
        if (small) {
            Row(base.padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Waiting()
                Text(stringResource(n.text()), style = MaterialTheme.typography.labelLarge)
            }
        } else {
            NoteRow(
                base,
                if (n == Notice.INACCURATE) stringResource(n.text(), res.distance(ui.accuracy)) else stringResource(n.text()),
                n.action()?.let { stringResource(it) }, { on.act(n) },
                { on.dismiss(n) },
            )
        }
    }
}

/** A hint on a board of its own: one sentence, what can be done about it, and away with it. */
@Composable
private fun Note(text: String, action: String, onAct: () -> Unit, onClose: () -> Unit) {
    val board = RoundedCornerShape(14.dp)
    NoteRow(Modifier.widthIn(max = 600.dp).fillMaxWidth().hardShadow(board).clip(board).background(Sign.sheet), text, action, onAct, onClose, filled = false)
}

@Composable
private fun NoteRow(modifier: Modifier, text: String, action: String?, onAct: () -> Unit, onClose: (() -> Unit)?, filled: Boolean = true) {
    Row(modifier.padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 12.dp)) {
        Column(Modifier.weight(1f).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = Sign.ink)
            action?.let { PlainButton(onAct, filled = filled) { Text(it) } }
        }
        if (onClose != null) IconTap(R.drawable.ic_close, stringResource(R.string.close), onClose)
        else Spacer(Modifier.width(12.dp))
    }
}

/** “Just get out”: when expanded, the durations hang on the post as signs. */
@Composable
private fun RoundMenu(open: Boolean, setOpen: (Boolean) -> Unit, round: (Int) -> Unit) {
    val state = stringResource(if (open) R.string.home_menu_open else R.string.home_menu_closed)
    val board = RoundedCornerShape(12.dp)
    Column(Modifier.padding(end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(4.dp), Alignment.End) {
        if (open) PostColumn(Modifier.width(IntrinsicSize.Max), gap = 0.dp) {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ROUND_MINUTES.forEachIndexed { i, min ->
                    Plate(Modifier.fillMaxWidth().swingIn(i, Unit), onClick = { setOpen(false); round(min) }) {
                        Icon(painterResource(R.drawable.ic_clock), null)
                        Text(stringResource(R.string.home_minutes, min))
                    }
                }
            }
        }
        PlainButton(
            { setOpen(!open) },
            Modifier.hardShadow(board).background(Sign.ink, board).heightIn(min = 56.dp).semantics { stateDescription = state },
            filled = true,
        ) {
            Icon(painterResource(if (open) R.drawable.ic_close else R.drawable.ic_loop), null, Modifier.size(26.dp))
            Text(stringResource(R.string.home_round), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Toolbar as a board. Narrower than four modes and three buttons side by side: two rows. */
@Composable
private fun Toolbar(active: Profile, on: HomeActions, modifier: Modifier) {
    val board = RoundedCornerShape(14.dp)
    BoxWithConstraints(modifier.fillMaxWidth(), Alignment.Center) {
        val narrow = maxWidth < 374.dp
        val profiles: @Composable (Modifier) -> Unit = { place ->
            Picker(Profile.entries.map { Option(it, stringResource(it.label), it.icon) }, active, on.profile, place, iconsOnly = true)
        }
        val pages: @Composable () -> Unit = {
            listOf(
                Triple(Page.Walks, R.drawable.ic_history, R.string.home_walks),
                Triple(Page.Regions, R.drawable.ic_map, R.string.home_regions),
                Triple(Page.Settings, R.drawable.ic_settings, R.string.home_settings),
            ).forEach { (page, icon, text) -> IconTap(icon, stringResource(text), { on.open(page) }) }
        }
        val frame = Modifier.widthIn(max = 480.dp).fillMaxWidth().hardShadow(board).clip(board).background(Sign.sheet).padding(6.dp)
        if (narrow) Column(frame, horizontalAlignment = Alignment.CenterHorizontally) {
            profiles(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) { pages() }
        } else Row(frame, verticalAlignment = Alignment.CenterVertically) {
            profiles(Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            pages()
        }
    }
}
