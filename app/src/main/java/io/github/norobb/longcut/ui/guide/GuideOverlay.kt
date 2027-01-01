package io.github.norobb.longcut.ui.guide

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import io.github.norobb.longcut.nav.metresTo
import io.github.norobb.longcut.ui.sign.IconTap
import kotlin.math.abs
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import io.github.norobb.longcut.live.AlertStage
import io.github.norobb.longcut.live.CameraAlert
import io.github.norobb.longcut.nav.Offer
import io.github.norobb.longcut.nav.limitAt
import io.github.norobb.longcut.nav.limitKmh
import io.github.norobb.longcut.nav.limitSign
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.nav.speedUnit
import io.github.norobb.longcut.nav.offerSentence
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.sign.LimitDisc
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.Point
import kotlin.math.roundToInt
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.ShareReq
import io.github.norobb.longcut.nav.heading
import io.github.norobb.longcut.ui.walk.ShareSheet
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.map.FollowLogic
import io.github.norobb.longcut.map.calm
import io.github.norobb.longcut.map.Shot
import io.github.norobb.longcut.nav.Lens
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Travel
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.instruction
import io.github.norobb.longcut.nav.segAt
import io.github.norobb.longcut.nav.turnText
import io.github.norobb.longcut.nav.wayBack
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.clock
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.placeIcon
import kotlinx.coroutines.delay

/** From this distance on the shape transforms and the wave fills up. */
private const val APPROACH_M = 150.0
private const val NOW_M = 20.0

/** Transparent over the map while guidance is running. */
@Composable
fun GuideOverlay(m: AppModel, map: MapState) {
    val state by Guide.state.collectAsState()
    val following by Guide.following.collectAsState()
    val s = state ?: return
    val ctx = LocalContext.current
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // Without permission guidance still runs, just without a visible notification.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    var inset by remember { mutableStateOf<List<Int>?>(null) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    if (sharing) {
        // The way there is this phone's own: what gets passed on is the shared route after it.
        val whole = s.session.route
        val lead = s.session.lead
        val route by produceState(whole.takeIf { lead <= 0 }, whole) {
            if (lead > 0) value = try {
                // A metre more, so the turn into the shared route stays behind.
                m.core.openShare(m.core.share(ShareReq(whole, s.session.profile, fromM = lead + 1))).route
            } catch (_: CoreError) { null }
        }
        route?.let { ShareSheet(it, s.session.to?.name ?: stringResource(R.string.kind_round), { sharing = false }, profile = s.session.profile) }
    }
    FollowCamera(map, s, following, inset, m.settings)
    // Looking at a later turn: the map shows it, and guidance goes on underneath.
    val look = m.lookStep?.takeIf { it > (s.view?.step ?: 0) && it in s.session.route.steps.indices && !s.aside && !s.rerouting }
    LaunchedEffect(look) {
        if (look == null) { if (m.lookStep != null) m.lookStep = null; return@LaunchedEffect }
        Guide.following.value = false
        s.session.route.line.getOrNull(s.session.route.steps[look].i)?.let { map.go(it, zoom = 17.0, tilt = 0.0) }
    }
    LaunchedEffect(following) { if (following) { m.lookStep = null; m.stopSearch = null } }
    DisposableEffect(Unit) { onDispose { m.lookStep = null } }
    var more by rememberSaveable { mutableStateOf(false) }
    if (more) MoreSheet(s, onClose = { more = false }, onShare = { sharing = true }, onStep = { m.lookStep = it }, onFind = { m.lookStep = null; m.findStops(it) })
    val search = m.stopSearch
    BackHandler(search != null && m.pages.size == 1, m::closeStops)
    // Past the last hit there may be more: the search reached only so far.
    val passed = search?.found?.isNotEmpty() == true && search.ahead(s.view?.state?.m ?: 0.0)?.isEmpty() == true
    LaunchedEffect(search?.kind, search?.q, s.session.route, passed) { m.findStops(s) }
    LaunchedEffect(search?.found) {
        val hits = search?.found.orEmpty()
        if (hits.isEmpty()) return@LaunchedEffect
        // The list takes its height first; the map shows them all beside it.
        delay(200)
        inset?.let { map.inset = it.toIntArray() }
        map.fit(hits.map { it.place.at } + listOf(s.place))
    }
    GuideContent(
        s, following, look = look,
        onLook = { i -> if (i == null || i <= (s.view?.step ?: 0)) Guide.following.value = true else m.lookStep = i },
        onMore = { more = true },
        lower = m.settings.headingUp && search == null,
        onVoice = { on -> Guide.voice(on); m.update { it.copy(voice = on) } },
        onStop = { Guide.stop(ctx) },
        onCenter = { Guide.following.value = true },
        onInset = { inset = it },
        onAnswer = { Guide.answer(ctx, it) },
        panel = search?.let { q -> { StopsPanel(s, q, onStop = m::stopAt, onClose = m::closeStops) } },
    )
}

/**
 * Camera with viewing direction; `inset` keeps the position in the lower third, [FollowLogic] determines the
 * posture.
 */
@Composable
fun FollowCamera(map: MapState, s: GuideState, following: Boolean, inset: List<Int>?, set: io.github.norobb.longcut.data.Settings = io.github.norobb.longcut.data.Settings()) {
    val v = s.view
    val logic = remember { FollowLogic() }
    val lens = remember { Lens() }
    var shot by remember { mutableStateOf<Shot?>(null) }
    val state by rememberUpdatedState(s)
    val up by rememberUpdatedState(set.headingUp)
    val ctx = LocalContext.current
    DisposableEffect(map) {
        map.guiding = true
        onDispose {
            map.guiding = false
            map.onPose = null
            map.inset = intArrayOf(0, 0, 0, 0)
            map.north()
        }
    }
    LaunchedEffect(s.seenAt, s.heading, v?.stepDistM, inset, set) {
        if (v == null || inset == null) return@LaunchedEffect
        map.inset = inset.toIntArray()
        val turn = s.session.route.steps.getOrNull(v.step)?.turn
        shot = logic.next(
            travel(s.session.profile), s.fix?.speed, s.heading,
            v.stepDistM.takeUnless { s.apart || turn == null || turn == Turn.STRAIGHT || turn == Turn.DEPART },
            v.step, map.aheadDp, s.place[0], set.mapTilt, set.headingUp, set.autoZoom,
        )
    }
    LaunchedEffect(map, following, inset != null, shot != null) {
        map.onPose = null
        if (!following || inset == null || shot == null) return@LaunchedEffect
        // MapState.go before the map is loaded runs into endless recursion (LongcutMap.kt); so wait.
        while (map.center == null) delay(100)
        // One flight to where one is, then along with the marker.
        val first = shot ?: return@LaunchedEffect
        val still = calm(ctx)
        map.go(state.place, zoom = first.zoom.takeIf { first.zooms }, bearing = first.bearing, tilt = first.tilt, ms = if (still) 0 else 700)
        delay(if (still) 0 else 720)
        lens.reset()
        map.onPose = { pose, t -> shot?.let { map.follow(pose.at, lens.next(it, pose.heading, up, state.session.profile == Profile.FOOT, t)) } }
        map.wake.trySend(Unit)
    }
}

/** By name, so that a new means of travel in the core breaks nothing here. */
private fun travel(p: Profile) = when (p.name) {
    "FOOT" -> Travel.FOOT
    "CAR" -> Travel.CAR
    else -> Travel.WHEELS
}

@Composable
fun GuideContent(
    s: GuideState,
    following: Boolean,
    onVoice: (Boolean) -> Unit,
    onStop: () -> Unit,
    onCenter: () -> Unit,
    onInset: (List<Int>) -> Unit = {},
    now: Long = System.currentTimeMillis(),
    armed: Boolean = false,
    onAnswer: (Boolean) -> Unit = {},
    onMore: () -> Unit = {},
    /** A later turn one looks at; null = the next one. */
    look: Int? = null,
    onLook: (Int?) -> Unit = {},
    /** The own position in the lower third, to see far ahead; north up it stays in the middle. */
    lower: Boolean = true,
    /** In place of the controls below, at most so high that the map stays in view. */
    panel: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val land = maxWidth > maxHeight
        // Phone in landscape: little height, so the display side by side and everything one size smaller.
        val low = maxHeight < 500.dp
        val screen = maxHeight
        val density = LocalDensity.current
        val w = with(density) { maxWidth.roundToPx() }
        val h = with(density) { maxHeight.roundToPx() }
        var top by remember { mutableStateOf(IntSize.Zero) }
        var bottom by remember { mutableStateOf(IntSize.Zero) }
        LaunchedEffect(w, h, top, bottom, lower) {
            if (top == IntSize.Zero || bottom == IntSize.Zero) return@LaunchedEffect
            val left = if (land) maxOf(top.width, bottom.width) else 0
            val up = if (land) 0 else top.height
            val down = if (land) 0 else bottom.height
            // Additionally 40 % of the free height at the top: this moves the centre of the picture down.
            onInset(listOf(left, up + ((h - up - down).coerceAtLeast(0) * if (lower) 0.4f else 0f).toInt(), 0, down))
        }
        val column = if (land) Modifier.width(minOf(maxWidth * 0.48f, 400.dp)).fillMaxHeight() else Modifier.fillMaxSize()
        Column(column, verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f, fill = false).widthIn(max = 600.dp).onSizeChanged { top = it }) { Signpost(s, land, low, onAnswer, look, onLook) }
            Column(Modifier.widthIn(max = 600.dp).onSizeChanged { bottom = it }, horizontalAlignment = Alignment.CenterHorizontally) {
                if (panel != null) Box(Modifier.heightIn(max = screen * if (land) 0.6f else 0.4f)) { panel() }
                else {
                    if (!land) Extras(s, following, onCenter)
                    Controls(s, land, low, now, armed, onVoice, onStop, onMore)
                }
            }
        }
        // In landscape there is no room left on the left: warning and suggestion sit top right, the rest bottom right.
        if (land) Column(
            Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).widthIn(max = 320.dp).heightIn(max = maxHeight - 140.dp)
                .verticalScroll(rememberScrollState()).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { Capped(1.3f) { Warnings(s, onAnswer) } }
        // Above the map attribution, which runs along the bottom beside the column.
        if (land) Box(Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 24.dp).widthIn(max = 320.dp)) {
            Extras(s, following, onCenter)
        }
    }
}

/** The tip shows where to go. */
private fun point(turn: Turn) = when (turn) {
    Turn.SLIGHT_LEFT, Turn.LEFT, Turn.SHARP_LEFT -> Point.LEFT
    Turn.SLIGHT_RIGHT, Turn.RIGHT, Turn.SHARP_RIGHT -> Point.RIGHT
    else -> Point.AHEAD
}

/** `angle` clockwise from the viewing direction. */
private fun point(angle: Float) = when (angle) {
    in 30f..160f -> Point.RIGHT
    in 200f..330f -> Point.LEFT
    in 160f..200f -> Point.NONE
    else -> Point.AHEAD
}

/** At the top a post with the turn sign; below it, plainly, what there is to say about it. */
@Composable
private fun Signpost(s: GuideState, land: Boolean, low: Boolean, onAnswer: (Boolean) -> Unit, look: Int? = null, onLook: (Int?) -> Unit = {}) {
    val res = LocalContext.current.resources
    val v = s.view
    val route = s.session.route
    val step = v?.let { route.steps.getOrNull(look ?: it.step) }
    val off = v?.offRoute == true && !s.approaching
    val far = if (look == null || step == null) v?.stepDistM ?: 0.0 else metresTo(s, step) ?: 0.0
    val now = v != null && !s.aside && look == null && v.stepDistM < NOW_M
    Column(
        Modifier.verticalScroll(rememberScrollState())
            // Below the status bar: clock and battery stay readable on the map.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + if (land) WindowInsetsSides.Start else WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            v == null -> TurnPlate(Point.NONE, null, 0f, stringResource(R.string.guide_waiting), "", low)
            s.rerouting -> TurnPlate(Point.NONE, null, 0f, stringResource(R.string.guide_rerouting), "", low)
            s.approaching -> {
                val from = s.fix?.at ?: v.at
                val angle = ((heading(from, route.line.first()) - s.heading + 360) % 360).toFloat()
                TurnPlate(point(angle), R.drawable.ic_t_straight, angle, res.distance(s.toStart), stringResource(R.string.guide_to_start), low)
            }
            off -> {
                val angle = wayBack(route.line, s.fix?.at ?: v.at, s.heading, v.state.m).toFloat()
                TurnPlate(point(angle), R.drawable.ic_t_straight, angle, res.distance(v.offM), stringResource(R.string.guide_off_route), low, Sign.rowan, Sign.ground)
            }
            step != null -> Box(Modifier.leafing(look ?: v.step, v.step, route.steps.lastIndex, onLook)) {
                TurnPlate(
                    point(step.turn), step.icon, 0f, if (now) stringResource(R.string.guide_now) else res.distance(far), res.turnText(step), low,
                    // “Now” flips the colours so that one sees it even out of the corner of the eye. A later turn
                    // is no order yet: a quiet board.
                    if (now) Sign.ink else if (look != null) Sign.sheet else Sign.blaze, if (now) Sign.ground else if (look != null) Sign.ink else Sign.onBlaze,
                )
            }
        }
        if (look != null) Note {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.steps_ahead, look - (v?.step ?: 0)), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconTap(R.drawable.ic_back, stringResource(R.string.steps_before), { onLook(look - 1) })
                IconTap(R.drawable.ic_close, stringResource(R.string.steps_now), { onLook(null) })
            }
        }
        if (off) Note { Text(stringResource(R.string.guide_way_back), style = MaterialTheme.typography.titleMedium) }
        if (v != null && !s.aside && !s.rerouting && step != null) {
            val street = if (step.turn == Turn.ARRIVE) "" else step.name
            val exit = step.exitRef?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.drive_exit, it) }
            val next = route.steps.getOrNull((look ?: v.step) + 1)?.takeIf { it.m - step.m < 60 }
            val here = here(s).takeIf { look == null }?.let { stringResource(it) }
            if (street.isNotEmpty() || exit != null || step.destination.isNotEmpty() || next != null || here != null) Note {
                Capped(1.5f) {
                    listOfNotNull(exit, street.ifEmpty { null }).joinToString(", ").takeIf { it.isNotEmpty() }
                        ?.let { Text(it, style = if (low) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall) }
                    if (step.destination.isNotEmpty()) Text(step.destination.replace(";", ", "), style = MaterialTheme.typography.titleMedium)
                    next?.let { Then(it) }
                    here?.let { Strip(R.drawable.ic_warning, it) }
                }
            }
        }
        if (s.weakGps) Note { Strip(R.drawable.ic_gps, stringResource(R.string.guide_weak_gps)) }
        if (!land) Warnings(s, onAnswer)
    }
}

/** Swiping the plate leafs through the turns ahead, and never further back than the next one. */
@Composable
private fun Modifier.leafing(at: Int, first: Int, last: Int, onLook: (Int?) -> Unit): Modifier {
    val go by rememberUpdatedState(onLook)
    val now by rememberUpdatedState(Triple(at, first, last))
    val forth = stringResource(R.string.steps_next)
    val back = stringResource(R.string.steps_before)
    fun leaf(by: Int): Boolean {
        val (i, lo, hi) = now
        val to = (i + by).coerceIn(lo, hi)
        if (to != i) go(to)
        return to != i
    }
    return pointerInput(Unit) {
        var moved = 0f
        detectHorizontalDragGestures(
            onDragStart = { moved = 0f },
            onDragEnd = { if (abs(moved) > 48.dp.toPx()) leaf(if (moved < 0) 1 else -1) },
        ) { change, by -> change.consume(); moved += by }
    }.semantics {
        customActions = listOf(CustomAccessibilityAction(forth) { leaf(1) }, CustomAccessibilityAction(back) { leaf(-1) })
    }
}

/** What must not wait: speed cameras ahead and a suggested other way. */
@Composable
private fun Warnings(s: GuideState, onAnswer: (Boolean) -> Unit) {
    s.alert?.takeIf { it.stage != AlertStage.Passed }?.let { CameraSign(it) }
    s.offer?.let { OfferSign(it, onAnswer) }
}

@Composable
private fun TurnPlate(point: Point, icon: Int?, angle: Float, big: String, action: String, low: Boolean, color: Color = Sign.blaze, content: Color = Sign.onBlaze) {
    Plate(
        // Only direction and street announce themselves; the distance changes every second.
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; heading() },
        point, color, content,
        padding = PaddingValues(start = 20.dp, end = 20.dp, top = if (point == Point.AHEAD) 18.dp else 8.dp, bottom = 10.dp),
    ) {
        icon?.let { Icon(painterResource(it), null, Modifier.size(if (low) 48.dp else 72.dp).rotate(angle)) }
        Column(Modifier.weight(1f)) {
            Capped(if (low) 1.1f else 1.3f) {
                val t = MaterialTheme.typography
                val style = if (icon == null) t.titleLarge else if (low) t.displaySmall else t.displayLarge
                // A long way to the start ("1,804 km") in large type must shrink, not break.
                Text(big, style = style, maxLines = if (icon == null) Int.MAX_VALUE else 1, autoSize = if (icon == null) null else TextAutoSize.StepBased(20.sp, style.fontSize))
                if (action.isNotEmpty()) Text(action, style = if (low) t.titleMedium else t.titleLarge)
            }
        }
    }
}

/** Plain ground below the sign. */
@Composable
private fun Note(border: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().background(Sign.sheet, shape).then(if (border != null) Modifier.border(3.dp, border, shape) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { CompositionLocalProvider(LocalContentColor provides Sign.ink) { content() } }
}

@Composable
private fun CameraSign(a: CameraAlert) {
    val res = LocalContext.current.resources
    Note(Sign.rowan) {
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
            Text(stringResource(R.string.drive_camera), style = MaterialTheme.typography.headlineSmall)
        }
        val limit = a.camera.limitKmh.takeIf { it > 0 }?.let { "${stringResource(R.string.drive_limit)} ${shown(it)}" }
        Text(listOfNotNull(res.distance(a.distanceM), limit).joinToString(", "), style = MaterialTheme.typography.titleLarge)
        if (a.speeding) Text(stringResource(R.string.drive_too_fast), color = Sign.rowan, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun OfferSign(o: Offer, onAnswer: (Boolean) -> Unit) {
    val res = LocalContext.current.resources
    Note {
        Text(res.offerSentence(o), Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, style = MaterialTheme.typography.titleMedium)
        Plate(Modifier.fillMaxWidth(), Point.RIGHT, onClick = { onAnswer(true) }) { Text(stringResource(R.string.drive_take)) }
        PlainButton({ onAnswer(false) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.drive_keep)) }
    }
}

/** Pushing or stairs on the section one is currently on. */
private fun here(s: GuideState): Int? {
    val seg = segAt(s.session.route, s.view?.state?.m ?: return null) ?: return null
    return when {
        seg.steps -> if (s.session.profile == Profile.FOOT) R.string.guide_here_steps else R.string.guide_here_steps_carry
        seg.push -> R.string.guide_here_push
        else -> null
    }
}

/** Numbers that are already huge grow only to a limit with the font, otherwise they break mid-word. */
@Composable
private fun Capped(max: Float, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, max)), content = content)
}

@Composable
private fun Then(next: Step) {
    val res = LocalContext.current.resources
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Text(stringResource(R.string.guide_then), style = MaterialTheme.typography.titleMedium)
        Icon(painterResource(next.icon), null, Modifier.size(32.dp))
        Text(res.turnText(next), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Strip(icon: Int, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(painterResource(icon), null, Modifier.size(28.dp))
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

/** Above the control bar: speed in the car, beautiful spot ahead and “recentre”. */
@Composable
private fun Extras(s: GuideState, following: Boolean, onCenter: () -> Unit) {
    val res = LocalContext.current.resources
    val m = s.view?.takeIf { !s.aside }?.state?.m
    val poi = m?.let { at -> s.session.route.pois.firstOrNull { it.name.isNotBlank() && it.m - at in 0.0..120.0 } }
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (s.session.profile == Profile.CAR && s.view != null) Speed(s, m)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Beside speed and limit the words may not fit; then the icon alone, before a word breaks apart.
            if (!following) BoxWithConstraints {
                val words = maxWidth >= 150.dp * LocalDensity.current.fontScale
                PlainButton(onCenter, filled = true) {
                    Icon(painterResource(R.drawable.ic_locate), if (words) null else stringResource(R.string.guide_center))
                    if (words) Text(stringResource(R.string.guide_center))
                }
            }
            if (poi != null) Row(
                Modifier.background(Sign.sheet, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 10.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(painterResource(placeIcon(poi.kind)), null, Modifier.size(32.dp), tint = Sign.ink)
                Column {
                    Text(poi.name, color = Sign.ink, style = MaterialTheme.typography.titleMedium)
                    if (poi.m - m!! >= 15) Text(stringResource(R.string.guide_poi_in, res.distance(poi.m - m)), color = Sign.ink, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/**
 * Measured speed and next to it, where known, the limit as a sign. Too fast is also written as a word, not just as
 * a colour.
 */
@Composable
private fun Speed(s: GuideState, m: Double?) {
    val kmh = ((s.fix?.speed ?: return) * 3.6).roundToInt()
    val limit = m?.takeUnless { s.apart }?.let { limitAt(s.session.route, it) }
    val over = limit.limitKmh > 0 && kmh > limit.limitKmh + 1
    val fg = if (over) Sign.ground else Sign.ink
    val sign = limitSign(s)
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Capped(1.3f) {
            Column(
                // Beside the sign the words wrap rather than push the rest off the screen.
                (if (sign == null) Modifier else Modifier.widthIn(max = 128.dp * LocalDensity.current.fontScale))
                    .background(if (over) Sign.rowan else Sign.sheet, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text("${shown(kmh)}", color = fg, style = MaterialTheme.typography.displaySmall)
                Text(stringResource(speedUnit), color = fg, style = MaterialTheme.typography.labelLarge)
                // A guess from the kind of road is no sign, so it stays in words.
                val guess = when {
                    limit?.assumed != true || limit.kmh == 0 -> null
                    limit.kmh == 255 -> stringResource(R.string.drive_no_limit)
                    else -> "${stringResource(R.string.drive_limit_assumed)} ${shown(limit.kmh)}"
                }
                guess?.let { Text(it, color = fg, style = MaterialTheme.typography.titleMedium) }
                if (over) Text(stringResource(R.string.drive_too_fast), color = fg, style = MaterialTheme.typography.titleMedium)
            }
        }
        sign?.let { LimitDisc(it.kmh) }
    }
}

/** At the bottom within thumb reach: how far still to go, sound, end. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(s: GuideState, land: Boolean, low: Boolean, now: Long, armedAtStart: Boolean, onVoice: (Boolean) -> Unit, onStop: () -> Unit, onMore: () -> Unit) {
    val ctx = LocalContext.current
    val res = ctx.resources
    var armed by remember { mutableStateOf(armedAtStart) }
    val a11y = LocalAccessibilityManager.current
    LaunchedEffect(armed) {
        if (!armed || armedAtStart) return@LaunchedEffect
        // Someone using a screen reader needs longer than four seconds.
        delay(a11y?.calculateRecommendedTimeoutMillis(4_000, containsIcons = true, containsText = true, containsControls = true) ?: 4_000)
        armed = false
    }
    val corner = 20.dp
    Column(
        Modifier.fillMaxWidth()
            .background(Sign.sheet, if (land) RoundedCornerShape(topEnd = corner) else RoundedCornerShape(topStart = corner, topEnd = corner))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + if (land) WindowInsetsSides.Start else WindowInsetsSides.Horizontal))
            .padding(horizontal = 20.dp, vertical = if (low) 8.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (low) 4.dp else 16.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides Sign.ink) {
            s.view?.let { v ->
                Capped(if (low) 1.1f else 1.4f) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Stat(res.minutes(v.leftS), stringResource(R.string.guide_left_time), low)
                        Stat(clock(ctx, now + (v.leftS * 1000).toLong()), stringResource(R.string.guide_arrival), low)
                        Stat(res.distance(v.leftM), stringResource(R.string.guide_left_dist), low)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val voice = stringResource(if (s.voice) R.string.guide_voice_off else R.string.guide_voice_on)
                PlainButton({ onVoice(!s.voice) }, Modifier.heightIn(min = 56.dp)) {
                    Icon(painterResource(if (s.voice) R.drawable.ic_voice else R.drawable.ic_mute), voice, Modifier.size(28.dp))
                }
                // While "end now" waits for its second tap it needs the room.
                if (!armed) PlainButton(onMore, Modifier.heightIn(min = 56.dp)) {
                    Icon(painterResource(R.drawable.ic_list), stringResource(R.string.guide_more), Modifier.size(28.dp))
                }
                Spacer(Modifier.weight(1f))
                // Two taps: the first only transforms the button, so that the trouser pocket ends nothing.
                PlainButton(
                    { if (armed) onStop() else armed = true },
                    Modifier.heightIn(min = 56.dp).then(if (armed) Modifier.weight(4f) else Modifier.widthIn(min = 140.dp)).semantics { liveRegion = LiveRegionMode.Polite },
                    danger = true, filled = armed,
                ) {
                    Icon(painterResource(R.drawable.ic_close), null, Modifier.size(24.dp))
                    Text(stringResource(if (armed) R.string.guide_end_confirm else R.string.guide_end))
                }
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, low: Boolean) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(value, style = if (low) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium, maxLines = 1)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Sign.post)
    }
}
