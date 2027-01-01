package io.github.norobb.longcut.ui.route

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.map.pushLines
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.data.aiCall
import io.github.norobb.longcut.data.describe
import androidx.compose.ui.platform.LocalConfiguration
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.running
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.Plan
import io.github.norobb.longcut.ui.PlanStatus
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.ui.search.FavouriteDialog
import io.github.norobb.longcut.data.Closing
import io.github.norobb.longcut.data.closingAt
import io.github.norobb.longcut.data.hoursOf
import io.github.norobb.longcut.ui.place.closingText
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.walk.ShareSheet
import io.github.norobb.longcut.ui.text
import java.util.Locale
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Bar
import io.github.norobb.longcut.ui.sign.Waiting
import kotlinx.coroutines.flow.first

class PlanActions(
    val close: () -> Unit = {},
    val search: (start: Boolean) -> Unit = {},
    val retry: () -> Unit = {},
    val pick: (Int) -> Unit = {},
    val arriveBy: (Long?) -> Unit = {},
    val start: () -> Unit = {},
    val round: (Int) -> Unit = {},
    val otherRounds: () -> Unit = {},
    /** Highlight the stretches to push on the map, or the whole way again. */
    val showPush: () -> Unit = {},
    val like: (Like) -> Unit = {},
    val share: () -> Unit = {},
    val regions: () -> Unit = {},
    /** Report a problem with the chosen way. */
    val report: () -> Unit = {},
    /** Null = no AI account, then there is no button. */
    val describe: (suspend (Route) -> String)? = null,
    val avoid: (Avoid) -> Unit = {},
    /** Save the destination under an own name. */
    val save: () -> Unit = {},
    val live: () -> Unit = {},
)

@Composable
fun PlanOverlay(m: AppModel, map: MapState) {
    val plan = m.plan ?: return
    BackHandler(enabled = m.pages.size == 1, onBack = m::closePlan)
    val first = plan.route?.line?.firstOrNull()
    val sunset by produceState<Long?>(null, first) {
        value = first?.takeIf { plan.roundMin != null }?.let {
            try { m.core.sun(it, System.currentTimeMillis() / 1000).sunset } catch (_: CoreError) { null }
        }
    }
    val profile = plan.received ?: m.settings.profile
    val noMap = !m.settings.onlineMap && remember(plan.received, plan.route, m.regions) {
        plan.received != null && m.regions?.let { r -> plan.route?.line?.any { p -> r.none { it.contains(p) } } } == true
    }
    var sharing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    val favourite = plan.to?.let { to -> m.store.favourites().firstOrNull { it.at == to.at } }
    plan.to?.takeIf { naming }?.let { to ->
        FavouriteDialog(
            favourite?.name ?: to.name, favourite != null,
            save = { m.store.setFavourite(to.at, to.copy(name = it)); naming = false },
            delete = { m.store.setFavourite(to.at, null); naming = false },
            close = { naming = false },
        )
    }
    val account = m.ai?.takeIf { it.model.isNotBlank() }
    val language = LocalConfiguration.current.locales[0].language
    val actions = remember(m, account, profile, language) {
        PlanActions(
            live = { m.update { it.copy(onlineMap = true) }; m.retry() },
            close = m::closePlan, search = { m.open(Page.Search(it)) }, retry = m::retry, pick = m::pick,
            arriveBy = { m.arriveBy(it) }, start = m::start, round = m::roundFor, otherRounds = m::otherRounds, like = m::likeForTrip,
            showPush = { m.pushShown = m.plan?.route.takeIf { it !== m.pushShown } },
            share = { sharing = true }, regions = { m.open(Page.Regions) },
            report = { m.plan?.route?.let { r -> m.open(Page.Report("$profile, ${r.kind}".lowercase(Locale.ROOT))) } },
            describe = account?.let { a -> { r: Route -> aiCall { describe(a, r, profile, language, it) } } },
            avoid = m::toggleAvoid, save = { naming = true },
        )
    }
    // Does the destination close before or shortly after arrival? Only say so if the core knows for sure.
    val closed by produceState<Closing?>(null, plan.to, plan.route) {
        value = null
        val to = plan.to ?: return@produceState
        val route = plan.route ?: return@produceState
        val hours = hoursOf(m.core, to, m.regions.orEmpty(), m.settings.onlineMap, m.tomtom.orEmpty()) ?: return@produceState
        value = closingAt(m.core, hours, to.at, System.currentTimeMillis() / 1000 + route.durS.toLong(), m.zone(to.at))
    }
    PlanContent(plan, map, actions, profile, sunset, closed = closed?.let { closingText(it) }, pushShown = plan.route != null && m.pushShown === plan.route, likes = m.settings.likes, noMap = noMap, avoid = m.settings.avoid, favourite = favourite?.name,
        wish = if (plan.received == null && (plan.to != null || plan.roundMin != null || plan.via.isNotEmpty())) {
            { WayWishRow(m, plan) }
        } else null)
    plan.route?.takeIf { sharing }?.let { ShareSheet(it, plan.to?.name ?: stringResource(R.string.kind_round), { sharing = false }, profile = profile) }
}

/** A line of more points takes too long to write anew for every frame. */
private const val REVEAL_MOST = 5_000

/** Up to which metre the selected route is drawn; `Double.MAX_VALUE` = all of it. */
@Composable
fun rememberReveal(plan: Plan?): Double {
    val route = plan?.takeIf { it.status == PlanStatus.READY }?.route?.takeIf { it.line.size <= REVEAL_MOST }
    val length = remember(route) { route?.let { running(it.line).lastOrNull() } ?: 0.0 }
    val drawn = remember(route) { Animatable(0f) }
    LaunchedEffect(drawn) {
        if (route == null) return@LaunchedEffect
        drawn.animateTo(1f, tween(220))
    }
    return if (route == null || drawn.value >= 1f) Double.MAX_VALUE else drawn.value * length
}

@Composable
fun PlanContent(
    plan: Plan,
    map: MapState?,
    actions: PlanActions,
    profile: Profile,
    sunset: Long? = null,
    startExpanded: Boolean = false,
    startTimeOpen: Boolean = false,
    closed: String? = null,
    pushShown: Boolean = false,
    likes: Set<Like> = emptySet(),
    noMap: Boolean = false,
    avoid: Set<Avoid> = emptySet(),
    /** The name the destination is saved under. */
    favourite: String? = null,
    startAvoidOpen: Boolean = false,
    /** The row for a wish about this way, right below the destination. */
    wish: (@Composable () -> Unit)? = null,
) {
    // Part of every way asked for, so it stands above them; a received trip cannot be changed.
    val options: @Composable () -> Unit = { if (plan.received == null) AvoidRow(avoid, profile, actions.avoid, startAvoidOpen) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp || maxWidth > maxHeight
        val density = LocalDensity.current
        val fullW = constraints.maxWidth
        val statusTop = WindowInsets.statusBars.getTop(density)
        // In landscape the navigation bar stands at the side and covers that edge of the map.
        val sideRight = WindowInsets.safeDrawing.getRight(density, LocalLayoutDirection.current)
        // Another received trip starts at its top, or its "no map" line stays scrolled out of sight.
        val trip = plan.route.takeIf { plan.received != null }
        var expanded by rememberSaveable(trip) { mutableStateOf(startExpanded) }
        val scroll = key(trip) { rememberScrollState() }
        var headerH by remember { mutableIntStateOf(0) }
        var panelH by remember { mutableIntStateOf(0) }
        var panelW by remember { mutableIntStateOf(0) }
        // To see the highlighted part, the sheet has to get out of the way.
        LaunchedEffect(pushShown) { if (pushShown) expanded = false }
        // The limit itself moves, so every frame is laid out whole and the pinned button never leaves the sheet.
        val target = if (expanded) maxHeight - with(density) { headerH.toDp() } - 8.dp else maxHeight * 0.55f
        val max = animateDpAsState(target, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "sheet")

        if (map != null) {
            // Round trips lie elsewhere, ways to a destination share the visible map area.
            val shown = if (plan.roundMin != null) listOfNotNull(plan.route) else plan.routes
            // What the map was last fitted to: back from the expanded sheet, fitting again would only make it sway.
            var fitted by remember { mutableStateOf<Any?>(null) }
            LaunchedEffect(shown, wide, headerH, if (expanded) 0 else panelH, panelW, pushShown, sideRight) {
                if (shown.isEmpty() || (expanded && !wide)) return@LaunchedEffect
                // Never while the sheet still moves: the map would be fitted into what is left halfway, then again.
                if (!wide) snapshotFlow { max.value }.first { it == target }
                if (wide && panelW == 0 || !wide && (headerH == 0 || panelH == 0)) return@LaunchedEffect
                val edge = with(density) { 28.dp.roundToPx() }
                // The destination flag stands on its point: it needs its own height above the way.
                val flag = with(density) { 56.dp.roundToPx() }
                map.inset = if (wide) intArrayOf(panelW + edge, statusTop + flag, sideRight + edge, edge * 2)
                else intArrayOf(edge, headerH + flag, edge, panelH + edge)
                val push = plan.route?.takeIf { pushShown }?.let { pushLines(it).flatten() }.orEmpty()
                // A short stretch alone would zoom to the paving stones: keep about 100 m around it.
                val points = if (push.isEmpty()) shown.flatMap { it.line } + listOfNotNull(plan.from?.at, plan.to?.at) else push.flatMap { listOf(listOf(it[0] - 0.001, it[1] - 0.001), listOf(it[0] + 0.001, it[1] + 0.001)) }
                val view = points to map.inset.toList()
                if (view != fitted) map.fit(points, ms = 200)
                fitted = view
            }
            DisposableEffect(map) { onDispose { map.inset = intArrayOf(0, 0, 0, 0) } }
        }

        if (wide) {
            Surface(
                Modifier.fillMaxHeight().width(minOf(maxOf(maxWidth * 0.44f, 340.dp), 420.dp)).onSizeChanged { panelW = minOf(it.width, fullW) },
                color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 6.dp,
                shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
            ) {
                Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))) {
                    // In landscape with a large font a fixed button would eat half the room: then it scrolls along,
                    // right below start and destination.
                    val pinned = density.fontScale <= 1.3f
                    Column(Modifier.weight(1f).verticalScroll(scroll)) {
                        Header(plan, actions, wish)
                        if (!pinned) StartButton(plan, profile, actions)
                        Body(plan, actions, sunset, startTimeOpen, closed, pushShown, likes, noMap, favourite, options)
                    }
                    if (pinned) StartButton(plan, profile, actions)
                }
            }
        } else {
            Surface(
                // Above the sheet: with the keyboard up, the wish field must stay in view.
                Modifier.align(Alignment.TopCenter).zIndex(1f).fillMaxWidth().onSizeChanged { headerH = it.height },
                color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 4.dp,
                shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp),
            ) {
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).verticalScroll(rememberScrollState())) {
                    Header(plan, actions, wish)
                }
            }
            val pull = remember(trip) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (expanded || available.y >= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
                        expanded = true
                        return available
                    }

                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        if (expanded && available.y > 12 && source == NestedScrollSource.UserInput) expanded = false
                        return Offset.Zero
                    }
                }
            }
            Surface(
                Modifier.align(Alignment.BottomCenter).widthIn(max = 600.dp).fillMaxWidth().onSizeChanged { panelH = it.height },
                color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 8.dp,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            ) {
                Column(
                    // Read while measuring: the animation does not recompose.
                    Modifier.layout { measurable, constraints ->
                        val limit = max.value.roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
                        val placed = measurable.measure(constraints.copy(maxHeight = limit))
                        layout(placed.width, placed.height) { placed.place(0, 0) }
                    }.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                ) {
                    Handle(expanded) { expanded = it }
                    Column(Modifier.weight(1f, fill = false).nestedScroll(pull).verticalScroll(scroll)) {
                        Body(plan, actions, sunset, startTimeOpen, closed, pushShown, likes, noMap, favourite, options)
                    }
                    StartButton(plan, profile, actions)
                }
            }
        }
    }
}

@Composable
private fun Handle(expanded: Boolean, set: (Boolean) -> Unit) {
    val label = stringResource(if (expanded) R.string.route_less else R.string.route_more)
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .draggable(rememberDraggableState {}, Orientation.Vertical, onDragStopped = { v -> if (v < 0) set(true) else if (v > 0) set(false) })
            .clickable(onClickLabel = label, role = Role.Button) { set(!expanded) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { BottomSheetDefaults.DragHandle(Modifier.clearAndSetSemantics {}) }
}

/** Close, start and destination. */
@Composable
private fun Header(plan: Plan, actions: PlanActions, wish: (@Composable () -> Unit)?) {
    Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)) {
        IconButton(actions.close, Modifier.padding(top = 4.dp)) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close))
        }
        // A received trip has a fixed start and destination: nothing here can be changed.
        if (plan.received != null) Column(Modifier.weight(1f).padding(start = 8.dp, top = 10.dp)) {
            Text(
                plan.to?.name ?: stringResource(R.string.kind_round),
                Modifier.semantics { heading() },
                style = if (LocalDensity.current.fontScale > 1.3f) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.headlineSmallEmphasized,
            )
            Text(stringResource(R.string.trip_shared, stringResource(plan.received.label)), style = MaterialTheme.typography.bodyLarge)
        } else Column(Modifier.weight(1f)) {
            val from = plan.from?.name ?: stringResource(R.string.route_my_location)
            if (plan.roundMin != null || plan.to == null) {
                Text(
                    stringResource(R.string.route_round_title),
                    Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp).semantics { heading() },
                    style = if (LocalDensity.current.fontScale > 1.3f) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.headlineSmallEmphasized,
                )
                Place(R.drawable.ic_locate, from, stringResource(R.string.route_start, from), stringResource(R.string.route_change_start)) { actions.search(true) }
            } else {
                val to = plan.to?.name.orEmpty()
                Place(R.drawable.ic_locate, from, stringResource(R.string.route_start, from), stringResource(R.string.route_change_start)) { actions.search(true) }
                Place(R.drawable.ic_place, to, stringResource(R.string.route_dest, to), stringResource(R.string.route_change_dest), strong = true) { actions.search(false) }
            }
            val note = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            val (left, stops) = plan.via.indices.partition { it in plan.skipped }
            // Two lines at most, or large type leaves no map; each stop is also a chip in the sheet.
            if (stops.isNotEmpty()) Text(stringResource(R.string.route_stops, stops.joinToString { plan.via[it].name }), note, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (left.isNotEmpty()) Text(stringResource(R.string.route_skipped, left.joinToString { plan.via[it].name }), note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            wish?.let { Box(Modifier.padding(start = 8.dp, top = 4.dp)) { it() } }
        }
    }
}

@Composable
private fun Place(icon: Int, name: String, spoken: String, action: String, strong: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        // Set smaller with a large font, otherwise nothing is left of the map.
        val large = LocalDensity.current.fontScale > 1.3f
        val type = MaterialTheme.typography
        // Only the row's description is spoken, otherwise one hears the name twice.
        Text(name, Modifier.clearAndSetSemantics {}, style = when { !strong -> if (large) type.bodyMedium else type.bodyLarge; large -> type.titleMediumEmphasized; else -> type.titleLargeEmphasized })
    }
}

@Composable
private fun ColumnScope.Body(
    plan: Plan, actions: PlanActions, sunset: Long?, startTimeOpen: Boolean, closed: String?, pushShown: Boolean, likes: Set<Like>, noMap: Boolean,
    favourite: String?, options: @Composable () -> Unit,
) {
    plan.roundMin?.let {
        RoundChoice(it, actions.round)
        TripLikes(likes, plan.likes, actions.like)
    }
    if (plan.roundMin != null) Box(Modifier.padding(horizontal = 16.dp)) { Column { options() } }
    val spatial = MaterialTheme.motionScheme.slowSpatialSpec<androidx.compose.ui.unit.IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedContent(
        plan.status,
        transitionSpec = { (fadeIn(effects) + slideInVertically(spatial) { it / 3 }) togetherWith fadeOut(effects) using SizeTransform(clip = false) },
        label = "plan",
    ) { status ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when {
                status != plan.status -> Unit // state that is fading out: its data is already replaced
                status == PlanStatus.READY && plan.received != null -> SharedBody(plan, actions, noMap, pushShown)
                status == PlanStatus.READY -> if (plan.roundMin != null) RoundBody(plan, actions, sunset, pushShown) else RouteBody(plan, actions, startTimeOpen, closed, pushShown)
                status == PlanStatus.FAILED -> Failed(plan, actions)
                else -> Loading(plan)
            }
            if (status == PlanStatus.FAILED && plan.roundMin == null) options()
            if (status == PlanStatus.READY && status == plan.status) {
                if (plan.roundMin == null) options()
                if (plan.roundMin == null && plan.received == null && plan.to != null) TextButton(actions.save) {
                    Text(if (favourite == null) stringResource(R.string.fav_save) else stringResource(R.string.fav_saved, favourite))
                }
                TextButton(actions.report) { Text(stringResource(R.string.report_way)) }
            }
        }
    }
}

@Composable
private fun Loading(plan: Plan) {
    val title = when {
        plan.status == PlanStatus.LOCATING -> R.string.route_locating
        plan.roundMin != null -> R.string.route_loading_round
        else -> R.string.route_loading
    }
    val share = plan.progress?.takeIf { plan.status == PlanStatus.LOADING }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center,
        )
        // Roads from the net take long enough to show how far it is. Not in the live region: every step would be read out.
        if (share == null) Waiting() else Bar(progress = share.takeIf { it >= 0 })
    }
}

@Composable
private fun Failed(plan: Plan, actions: PlanActions) {
    val err = plan.err
    Column(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val text = when {
            err == null -> R.string.route_no_location
            err == Err.NO_ROUTE && plan.roundMin != null -> R.string.route_err_round
            err == Err.OUTSIDE_REGION -> R.string.live_hint
            else -> err.text
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_warning), null, Modifier.padding(top = 2.dp), tint = MaterialTheme.colorScheme.error)
            Text(stringResource(text), style = MaterialTheme.typography.titleMedium)
        }
        if (err == Err.OUTSIDE_REGION) Action(R.string.live_map, R.drawable.ic_map) { actions.live() }
        if (err == null || err == Err.INTERNAL || err == Err.ROADS) Action(R.string.retry, R.drawable.ic_refresh) { actions.retry() }
        if (err == null || err == Err.NO_WAY_START || err == Err.OUTSIDE_REGION && plan.roundMin == null) Action(R.string.route_choose_start, R.drawable.ic_search, tonal = true) { actions.search(true) }
        if (plan.roundMin == null && err in listOf(Err.NO_WAY_END, Err.OUTSIDE_REGION, Err.NO_ROUTE, Err.TOO_CLOSE, Err.TOO_FAR)) {
            Action(R.string.route_other_dest, R.drawable.ic_search, tonal = true) { actions.search(false) }
        }
    }
}

@Composable
private fun Action(label: Int, icon: Int, tonal: Boolean = false, onClick: () -> Unit) {
    PlainButton(onClick, Modifier.fillMaxWidth(), filled = !tonal) {
        Icon(painterResource(icon), null, Modifier.size(20.dp))
        Text(stringResource(label))
    }
}

@Composable
private fun StartButton(plan: Plan, profile: Profile, actions: PlanActions) {
    // Grows in when the way arrives, so the sheet does not jump by its height.
    AnimatedVisibility(
        plan.status == PlanStatus.READY && plan.route != null,
        enter = fadeIn() + expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
        exit = ExitTransition.None,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Plate(Modifier.weight(1f), onClick = actions.start) {
                Icon(painterResource(R.drawable.ic_play), null)
                Text(
                    stringResource(
                        when (profile) {
                            Profile.FOOT -> R.string.route_go_foot
                            Profile.BIKE, Profile.SCOOTER -> R.string.route_go_ride
                            Profile.CAR -> R.string.route_go_car
                        },
                    ),
                    Modifier.weight(1f), textAlign = TextAlign.Center,
                )
            }
            PlainButton(actions.share, Modifier.heightIn(min = 56.dp)) {
                Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share_link), Modifier.size(24.dp))
            }
        }
    }
}
