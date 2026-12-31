package io.github.norobb.longcut.ui.welcome

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.ui.sign.SwitchRow
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.regions.RegionActions
import io.github.norobb.longcut.ui.regions.RegionList
import io.github.norobb.longcut.ui.regions.RegionsState
import io.github.norobb.longcut.ui.regions.rememberRegions
import io.github.norobb.longcut.ui.settings.featNames
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.SwitchRow
import kotlin.math.roundToInt

private const val STEPS = 8

/** `ASK` = noch nicht gefragt. */
enum class Grant { ASK, GRANTED, DENIED }

data class WelcomeState(
    val step: Int = 0,
    val profile: Profile = Profile.FOOT,
    val likes: Set<Like> = emptySet(),
    val regions: RegionsState = RegionsState(),
    val location: Grant = Grant.ASK,
    /** Null = vor Android 13, dort fragt niemand. */
    val notifications: Grant? = Grant.ASK,
    /** Was [Settings.taste] aus den Vorlieben macht. */
    val taste: List<Float> = Settings(likes = likes).taste,
    val hasKey: Boolean = false,
    /** Null = es gibt noch keine Region für echte Beispielwege. */
    val examples: List<Example>? = null,
    val live: Boolean = false,
)

class WelcomeActions(
    val step: (Int) -> Unit = {},
    val profile: (Profile) -> Unit = {},
    val like: (Like) -> Unit = {},
    val location: () -> Unit = {},
    val notifications: () -> Unit = {},
    val done: () -> Unit = {},
    val keys: () -> Unit = {},
    val regions: RegionActions = RegionActions(),
    val live: (Boolean) -> Unit = {},
)

@Composable
fun WelcomePage(m: AppModel) {
    val ctx = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    var location by rememberSaveable { mutableStateOf(if (canLocate(ctx)) Grant.GRANTED else Grant.ASK) }
    var notifications by rememberSaveable {
        mutableStateOf(
            when {
                Build.VERSION.SDK_INT < 33 -> null
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED -> Grant.GRANTED
                else -> Grant.ASK
            },
        )
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        location = if (canLocate(ctx)) Grant.GRANTED else Grant.DENIED
        if (location == Grant.GRANTED) m.locate(true)
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = if (it) Grant.GRANTED else Grant.DENIED
    }
    val (regions, regionActions) = rememberRegions(m)
    var keys by rememberSaveable { mutableStateOf(false) }
    if (keys) {
        KeysPage(m) { keys = false }
        return
    }
    val examples by produceState<List<Example>?>(null, m.regions, m.settings.profile) { value = examples(m) }
    BackHandler(step > 0) { step-- }
    WelcomeContent(
        WelcomeState(step, m.settings.profile, m.settings.likes, regions, location, notifications, m.settings.taste, m.ai != null || m.tomtom != null, examples, m.settings.onlineMap),
        WelcomeActions(
            step = { step = it },
            profile = { p -> m.update { it.copy(profile = p) } },
            like = { l -> m.update { it.copy(likes = if (l in it.likes) it.likes - l else it.likes + l) } },
            location = { askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
            notifications = { if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
            done = { m.update { it.copy(welcomed = true) } },
            keys = { keys = true },
            regions = regionActions,
            live = { v -> m.update { it.copy(onlineMap = v) } },
        ),
        pairs = { TastePairs { w -> m.update { it.copy(pictures = w) } } },
    )
}

/** `pairs` ist der Platz für die Bildpaare; ohne sie bleibt nichts davon zu sehen. */
@Composable
fun WelcomeContent(s: WelcomeState, a: WelcomeActions, pairs: (@Composable () -> Unit)? = null) {
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            val wide = maxWidth >= 600.dp && maxWidth > maxHeight
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
                if (wide) WayArt((s.step + 1f) / STEPS, Modifier.weight(1f).fillMaxHeight().padding(16.dp))
                Column(if (wide) Modifier.weight(1f).fillMaxHeight() else Modifier.widthIn(max = 600.dp).fillMaxSize()) {
                    Header(s.step, a)
                    val move = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntOffset>()
                    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                    AnimatedContent(
                        s.step,
                        Modifier.weight(1f),
                        transitionSpec = {
                            val dir = if (targetState > initialState) 1 else -1
                            (slideInHorizontally(move) { dir * it / 4 } + fadeIn(fade)) togetherWith (slideOutHorizontally(move) { -dir * it / 4 } + fadeOut(fade))
                        },
                        label = "step",
                    ) { step ->
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            when (step) {
                                0 -> ProfileStep(s, a, art = !wide)
                                1 -> LikesStep(s, a, pairs)
                                2 -> PracticeStep(s)
                                3 -> WishStep(s)
                                4 -> MoreStep()
                                5 -> RegionStep(s, a)
                                6 -> KeyStep(s, a)
                                else -> PermissionStep(s, a, art = !wide)
                            }
                        }
                    }
                    val next = when {
                        s.step == STEPS - 1 -> R.string.welcome_done
                        s.step == 1 && s.taste.all { it == 0f } -> R.string.welcome_skip_likes
                        s.step == 5 && !s.live && s.regions.rows.none { it.installed } -> R.string.welcome_skip_region
                        s.step == 6 && !s.hasKey -> R.string.welcome_skip_keys
                        else -> R.string.welcome_next
                    }
                    Plate(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                        onClick = { if (s.step == STEPS - 1) a.done() else a.step(s.step + 1) },
                    ) { Text(stringResource(next), Modifier.weight(1f), textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun Header(step: Int, a: WelcomeActions) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 12.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (step > 0) IconTap(R.drawable.ic_back, stringResource(R.string.back), { a.step(step - 1) })
        else Spacer(Modifier.size(12.dp))
        // Wegmarken: die gegangenen sind gefüllt, die offenen nur umrandet.
        val label = stringResource(R.string.welcome_step, step + 1, STEPS)
        Row(
            Modifier.weight(1f).padding(horizontal = 8.dp).clearAndSetSemantics { contentDescription = label },
            Arrangement.spacedBy(4.dp),
        ) {
            val shape = RoundedCornerShape(2.dp)
            repeat(STEPS) { i ->
                Box(Modifier.weight(1f).height(8.dp).background(if (i <= step) Sign.blaze else Color.Transparent, shape).border(1.dp, Sign.post, shape))
            }
        }
        if (step < STEPS - 1) TextButton(a.done, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.welcome_skip_all)) }
    }
}

@Composable
internal fun Head(title: Int, body: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Quer ist die Höhe knapp.
        val low = LocalConfiguration.current.screenHeightDp < 500
        val style = if (low) MaterialTheme.typography.headlineSmallEmphasized else MaterialTheme.typography.headlineLargeEmphasized
        Text(stringResource(title), Modifier.semantics { heading() }, style = style)
        Text(stringResource(body), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProfileStep(s: WelcomeState, a: WelcomeActions, art: Boolean) {
    // Bei großer Schrift räumt das Bild Platz für die Auswahl.
    if (art) WayArt(1f, Modifier.fillMaxWidth().aspectRatio(if (LocalDensity.current.fontScale > 1.3f) 2.2f else 1.25f))
    Head(R.string.welcome_profile_title, R.string.welcome_profile_body)
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        Profile.entries.forEachIndexed { i, p ->
            val on = p == s.profile
            SegmentedListItem(
                selected = on,
                onClick = { a.profile(p) },
                shapes = ListItemDefaults.segmentedShapes(i, Profile.entries.size),
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                leadingContent = { Icon(painterResource(p.icon), null) },
                trailingContent = { if (on) Icon(painterResource(R.drawable.ic_check), null) else Spacer(Modifier.size(24.dp)) },
            ) { Text(stringResource(p.label), style = MaterialTheme.typography.titleLarge) }
        }
    }
}

@Composable
private fun LikesStep(s: WelcomeState, a: WelcomeActions, pairs: (@Composable () -> Unit)?) {
    Head(R.string.welcome_likes_title, R.string.welcome_likes_body)
    pairs?.invoke()
    Column {
        Like.entries.forEach { like -> SwitchRow(stringResource(like.label), like in s.likes, { a.like(like) }, Modifier.fillMaxWidth()) }
    }
    Taste(s.taste)
}

/** Die Gewichte, mit denen der Kern rechnet, so wie sie gerade stehen. */
@Composable
private fun Taste(taste: List<Float>) {
    val set = taste.indices.filter { taste[it] > 0f }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(if (set.isEmpty()) R.string.welcome_taste_none else R.string.welcome_taste_title), style = MaterialTheme.typography.titleMedium)
        set.forEach { f ->
            val name = stringResource(featNames.getValue(f))
            val percent = (taste[f] * 100).roundToInt()
            val spoken = stringResource(R.string.welcome_taste_spoken, name, percent)
            Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.bodyMedium)
                Box(Modifier.fillMaxWidth().height(8.dp).background(Sign.sheetHigh)) { Box(Modifier.fillMaxWidth(taste[f]).fillMaxHeight().background(Sign.blaze)) }
            }
        }
    }
}

/** The wish about a way, shown where it sits later: right below the destination. */
@Composable
private fun WishStep(s: WelcomeState) {
    val ask = if (s.profile == Profile.FOOT) R.string.way_wish_ask else R.string.way_wish_ask_ride
    Head(ask, R.string.welcome_wish_body)
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Feature(R.drawable.ic_place, R.string.welcome_wish_dest)
        Box(Modifier.fillMaxWidth().border(2.dp, Sign.post, RoundedCornerShape(12.dp)).padding(12.dp)) { Feature(R.drawable.ic_route, ask) }
    }
    Text(stringResource(R.string.welcome_wish_examples), style = MaterialTheme.typography.bodyLarge)
    Text(stringResource(R.string.way_wish_simple), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun MoreStep() {
    Head(R.string.welcome_more_title, R.string.welcome_more_body)
    Feature(R.drawable.ic_loop, R.string.welcome_more_round)
    Feature(R.drawable.ic_place, R.string.welcome_more_point)
    Feature(R.drawable.ic_home, R.string.welcome_more_places)
    Feature(R.drawable.ic_voice, R.string.welcome_more_guide)
    Feature(R.drawable.ic_share, R.string.welcome_more_share)
    Feature(R.drawable.ic_warning, R.string.welcome_more_avoid)
}

@Composable
private fun Feature(icon: Int, words: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(icon), null, Modifier.padding(top = 2.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(words), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun RegionStep(s: WelcomeState, a: WelcomeActions) {
    Head(R.string.welcome_region_title, R.string.welcome_region_body)
    Feature(R.drawable.ic_download, R.string.welcome_region_offline)
    Feature(R.drawable.ic_route, R.string.welcome_region_routes)
    Feature(R.drawable.ic_voice, R.string.welcome_region_voice)
    Feature(R.drawable.ic_clock, R.string.welcome_region_wait)
    Feature(R.drawable.ic_search, R.string.welcome_region_find)
    Feature(R.drawable.ic_lock, R.string.welcome_region_private)
    RegionList(s.regions, a.regions)
    Text(stringResource(R.string.welcome_region_fallback), style = MaterialTheme.typography.bodyLarge)
    SwitchRow(stringResource(R.string.live_map), s.live, a.live, Modifier.fillMaxWidth(), stringResource(R.string.live_hint))
}

@Composable
private fun PermissionStep(s: WelcomeState, a: WelcomeActions, art: Boolean) {
    if (art) WayArt(1f, Modifier.fillMaxWidth().aspectRatio(1.8f))
    Head(R.string.welcome_permission_title, R.string.welcome_permission_body)
    Permission(R.drawable.ic_locate, R.string.welcome_location, R.string.welcome_location_why, R.string.welcome_location_allow, R.string.welcome_location_denied, s.location, a.location)
    s.notifications?.let {
        Permission(R.drawable.ic_bell, R.string.welcome_notify, R.string.welcome_notify_why, R.string.welcome_notify_allow, R.string.welcome_notify_denied, it, a.notifications)
    }
}

@Composable
private fun KeyStep(s: WelcomeState, a: WelcomeActions) {
    Head(R.string.welcome_keys_title, R.string.welcome_keys_body)
    Text(stringResource(R.string.welcome_keys_without), style = MaterialTheme.typography.bodyLarge)
    PlainButton(a.keys, Modifier.fillMaxWidth()) { Text(stringResource(if (s.hasKey) R.string.welcome_keys_change else R.string.welcome_keys_open)) }
}

@Composable
private fun Permission(icon: Int, title: Int, why: Int, allow: Int, denied: Int, grant: Grant, ask: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(icon), null, Modifier.padding(top = 2.dp), tint = MaterialTheme.colorScheme.primary)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMediumEmphasized)
            Text(stringResource(if (grant == Grant.DENIED) denied else why), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (grant == Grant.GRANTED) Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.welcome_granted), style = MaterialTheme.typography.labelLargeEmphasized)
            } else if (grant == Grant.ASK) {
                PlainButton(ask) { Text(stringResource(allow)) }
            }
        }
    }
}
