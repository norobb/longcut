package io.github.norobb.longcut.ui.settings

import android.app.LocaleManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.norobb.longcut.BuildConfig
import io.github.norobb.longcut.CarInstall
import io.github.norobb.longcut.CarStep
import io.github.norobb.longcut.UpdateState
import io.github.norobb.longcut.data.Channel
import io.github.norobb.longcut.data.SHOWN_VERSION
import io.github.norobb.longcut.data.channel
import io.github.norobb.longcut.data.Units
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.title
import androidx.compose.foundation.layout.Arrangement
import io.github.norobb.longcut.ui.UpdateDialog
import io.github.norobb.longcut.ui.UpdateProgress
import io.github.norobb.longcut.ui.text
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Feat
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.GoogleAccount
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.data.Appearance
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.label
import kotlin.math.abs
import androidx.compose.foundation.lazy.items
import io.github.norobb.longcut.ui.sign.Option
import io.github.norobb.longcut.ui.sign.Picker
import io.github.norobb.longcut.ui.place.loaded
import io.github.norobb.longcut.ui.sign.SwitchRow
import io.github.norobb.longcut.ui.sign.Waiting
import kotlinx.coroutines.delay

/** Merkmale, die die App deutlich mehr bzw. weniger mag, stärkste zuerst. Kleines Rauschen zählt nicht. */
fun learnedFeats(learned: List<Float>): Pair<List<Int>, List<Int>> {
    val clear = learned.indices.filter { abs(learned[it]) >= 0.1f }.sortedByDescending { abs(learned[it]) }
    return clear.partition { learned[it] > 0 }
}

internal val featNames = mapOf(
    Feat.SEA to R.string.settings_feat_sea, Feat.WATER to R.string.settings_feat_water, Feat.GREEN to R.string.settings_feat_green,
    Feat.FOREST to R.string.settings_feat_forest, Feat.HISTORIC to R.string.settings_feat_historic, Feat.VIEW to R.string.settings_feat_view,
    Feat.QUIET to R.string.settings_feat_quiet, Feat.TREE_SHADE to R.string.settings_feat_tree_shade,
    Feat.CANYON to R.string.settings_feat_canyon, Feat.LIVELY to R.string.settings_feat_lively,
    Feat.REMOTE to R.string.settings_feat_remote, Feat.UGLY to R.string.settings_feat_ugly,
)

@Composable
fun SettingsPage(m: AppModel, googleWindow: (PendingIntent) -> Unit) {
    val ctx = LocalContext.current
    // Die Sprachwahl je App gibt es im System erst ab Android 13.
    val language = if (Build.VERSION.SDK_INT >= 33) {
        val locale = ctx.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) LocalConfiguration.current.locales[0] else it[0] }
        locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
    } else null
    // Asked again every second: Shizuku is installed, started and allowed outside of this page.
    var car by remember { mutableStateOf(if (BuildConfig.PLAY) null else CarInstall.step(ctx)) }
    val google = m.google
    LaunchedEffect(Unit) { google.load() }
    var carOpen by rememberSaveable { mutableStateOf(false) }
    var links by remember { mutableStateOf(opensLinks(ctx)) }
    var linksOpen by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { links = opensLinks(ctx); onPauseOrDispose {} }
    if (!BuildConfig.PLAY) LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            car = CarInstall.step(ctx)
        }
    }
    SettingsContent(
        m.settings, m.regions, language,
        onChange = { m.update(it) },
        onRegions = { m.open(Page.Regions) },
        onLanguage = {
            if (Build.VERSION.SDK_INT >= 33) ctx.startActivity(Intent(ACTION_APP_LOCALE_SETTINGS, "package:${ctx.packageName}".toUri()))
        },
        onSources = { m.open(Page.Sources) },
        onBack = m::back,
        onDrive = { m.open(Page.Drive) },
        onKeys = { m.open(Page.Keys) },
        onSaved = { m.open(Page.Saved) },
        onIntro = { m.update { it.copy(welcomed = false) } },
        update = m.updater.state,
        onUpdate = { m.updater.check(manual = true, m.settings) },
        onChannel = { c -> m.update { it.copy(ci = c.ci, debugApk = c.debug) }; m.updater.check(manual = true, m.settings) },
        onReport = { m.open(Page.Report()) },
        onEgg = { m.open(Page.Egg) },
        car = car?.let { it == CarStep.ON },
        onCar = { carOpen = true },
        links = links,
        onLinks = { linksOpen = true },
        google = GoogleUi(m.store.google(), google.noCalendar, google.busy, google.error),
        onGoogle = { google.signIn(googleWindow) },
        onGoogleOut = google::signOut,
    )
    car?.takeIf { carOpen }?.let { CarDialog(it, m.updater) { carOpen = false } }
    if (linksOpen) LinksDialog { linksOpen = false }
    UpdateDialog(m.updater)
}

/** [error] is a string resource. */
class GoogleUi(val account: GoogleAccount? = null, val noCalendar: Boolean = false, val busy: Boolean = false, val error: Int? = null)

@Composable
fun SettingsContent(
    settings: Settings,
    regions: List<Meta>?,
    /** Null = die Sprache lässt sich nicht je App wählen. */
    language: String?,
    onChange: ((Settings) -> Settings) -> Unit,
    onRegions: () -> Unit,
    onLanguage: () -> Unit,
    onSources: () -> Unit,
    onBack: () -> Unit,
    askReset: Boolean = false,
    scrollTo: Int = 0,
    onDrive: () -> Unit = {},
    onKeys: () -> Unit = {},
    onSaved: () -> Unit = {},
    onIntro: () -> Unit = {},
    update: UpdateState = UpdateState.Idle,
    onUpdate: () -> Unit = {},
    onEgg: () -> Unit = {},
    onChannel: (Channel) -> Unit = {},
    onReport: () -> Unit = {},
    /** Whether Android Auto shows the app; null = no row. */
    car: Boolean? = null,
    onCar: () -> Unit = {},
    /** Whether links to Google Maps open here; null = no row. */
    links: Boolean? = null,
    onLinks: () -> Unit = {},
    google: GoogleUi = GoogleUi(),
    onGoogle: () -> Unit = {},
    onGoogleOut: () -> Unit = {},
) {
    var confirm by rememberSaveable { mutableStateOf(askReset) }
    val (more, less) = learnedFeats(settings.learned.zip(settings.pictures) { a, b -> a + b / 2 })
    ListPage(stringResource(R.string.settings_title), onBack, rememberLazyListState(scrollTo)) {
        header { stringResource(R.string.settings_profile) }
        item {
            val large = LocalDensity.current.fontScale > 1.3f
            Picker(
                Profile.entries.map { Option(it, stringResource(it.label), it.icon) }, settings.profile,
                { p -> onChange { it.copy(profile = p) } }, Modifier.fillMaxWidth(), stacked = !large, column = large,
            )
        }

        header { stringResource(R.string.settings_likes) }
        // Dieselben Zeilen wie beim ersten Start.
        items(Like.entries) { like ->
            SwitchRow(
                stringResource(like.label), like in settings.likes,
                { onChange { it.copy(likes = if (like in it.likes) it.likes - like else it.likes + like) } },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }

        header { stringResource(R.string.settings_units) }
        item {
            val names = listOf(R.string.settings_units_auto, R.string.settings_units_km, R.string.settings_units_ft, R.string.settings_units_yd)
            Picker(
                Units.entries.map { Option(it, stringResource(names[it.ordinal])) }, settings.units,
                { u -> onChange { it.copy(units = u) } }, Modifier.fillMaxWidth(), column = true,
            )
        }

        header { stringResource(R.string.settings_appearance) }
        item {
            val names = listOf(R.string.appearance_system, R.string.appearance_light, R.string.appearance_dark)
            Picker(
                Appearance.entries.map { Option(it, stringResource(names[it.ordinal])) }, settings.appearance,
                { a -> onChange { it.copy(appearance = a) } }, Modifier.fillMaxWidth(), column = LocalDensity.current.fontScale > 1.3f,
            )
        }

        header { stringResource(R.string.settings_internet) }
        val line = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        item {
            SwitchRow(stringResource(R.string.live_map), settings.onlineMap, { v -> onChange { it.copy(onlineMap = v) } }, line, stringResource(R.string.live_hint))
        }
        item {
            SwitchRow(stringResource(R.string.settings_online), settings.onlineSearch, { v -> onChange { it.copy(onlineSearch = v) } }, line, stringResource(R.string.settings_online_hint))
        }
        item {
            SwitchRow(stringResource(R.string.settings_places), settings.onlinePlaces, { v -> onChange { it.copy(onlinePlaces = v) } }, line, stringResource(R.string.settings_places_hint))
        }
        if (!BuildConfig.PLAY) item {
            SwitchRow(stringResource(R.string.settings_auto_update), settings.autoUpdate, { v -> onChange { it.copy(autoUpdate = v) } }, line, stringResource(R.string.settings_auto_update_hint))
        }
        item {
            SwitchRow(stringResource(R.string.settings_auto_regions), settings.autoRegions, { v -> onChange { it.copy(autoRegions = v) } }, line, stringResource(R.string.settings_auto_regions_hint))
        }

        header { stringResource(R.string.settings_guidance) }
        item {
            SegmentedListItem(
                onClick = onDrive,
                shapes = ListItemDefaults.segmentedShapes(0, 1),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_car), null) },
                supportingContent = { Text(stringResource(R.string.drive_what)) },
            ) { Text(stringResource(R.string.drive_title)) }
        }

        header { stringResource(R.string.car_saved) }
        item {
            SegmentedListItem(
                onClick = onSaved,
                shapes = ListItemDefaults.segmentedShapes(0, if (links == null) 1 else 2),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_place), null) },
                supportingContent = { Text(stringResource(R.string.saved_what)) },
            ) { Text(stringResource(R.string.car_saved)) }
        }
        if (links != null) item {
            SegmentedListItem(
                onClick = onLinks,
                shapes = ListItemDefaults.segmentedShapes(1, 2),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_open), null) },
                supportingContent = { Text(stringResource(if (links) R.string.links_on else R.string.links_off)) },
            ) { Text(stringResource(R.string.links_title)) }
        }

        header { stringResource(R.string.google_title) }
        googleRows(google, onGoogle, onGoogleOut)

        header { stringResource(R.string.settings_learned) }
        val learned = more.isNotEmpty() || less.isNotEmpty()
        item {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, if (learned) 2 else 1),
                colors = rowColors(),
                supportingContent = { Text(stringResource(if (learned) R.string.settings_learned_how else R.string.settings_learned_nothing_hint)) },
            ) {
                Column {
                    if (!learned) Text(stringResource(R.string.settings_learned_nothing))
                    if (more.isNotEmpty()) Text(stringResource(R.string.settings_learned_more, names(more)))
                    if (less.isNotEmpty()) Text(stringResource(R.string.settings_learned_less, names(less)))
                }
            }
        }
        if (learned) item {
            SegmentedListItem(
                onClick = { confirm = true },
                shapes = ListItemDefaults.segmentedShapes(1, 2),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_refresh), null) },
            ) { Text(stringResource(R.string.settings_reset)) }
        }

        header { stringResource(R.string.settings_app) }
        val rows = if (language == null) 3 else 4
        item {
            SegmentedListItem(
                onClick = onRegions,
                shapes = ListItemDefaults.segmentedShapes(0, rows),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_map), null) },
                supportingContent = regions?.let { r ->
                    { Text(if (r.isEmpty()) stringResource(R.string.settings_regions_none) else r.joinToString { it.name }) }
                },
            ) { Text(stringResource(R.string.settings_regions)) }
        }
        if (language != null) item {
            SegmentedListItem(
                onClick = onLanguage,
                shapes = ListItemDefaults.segmentedShapes(1, rows),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_language), null) },
                supportingContent = { Text(language) },
            ) { Text(stringResource(R.string.settings_language)) }
        }
        item {
            SegmentedListItem(
                onClick = onKeys,
                shapes = ListItemDefaults.segmentedShapes(rows - 2, rows),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_lock), null) },
            ) { Text(stringResource(R.string.ai_title)) }
        }
        item {
            SegmentedListItem(
                onClick = onIntro,
                shapes = ListItemDefaults.segmentedShapes(rows - 1, rows),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_refresh), null) },
            ) { Text(stringResource(R.string.welcome_replay)) }
        }

        header { stringResource(R.string.settings_privacy) }
        item {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, 1),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_lock), null) },
            ) { Text(stringResource(if (BuildConfig.PLAY) R.string.settings_privacy_text_play else R.string.settings_privacy_text), style = MaterialTheme.typography.bodyLarge) }
        }

        if (!BuildConfig.PLAY) {
            header { stringResource(R.string.update_section) }
            val want = settings.channel()
            item {
                Choice(
                    R.string.update_channel, R.string.update_channel_hint,
                    listOf(Option(false, "Release"), Option(true, "CI")), want.ci,
                ) { onChannel(want.copy(ci = it)) }
            }
            item {
                val variants = listOf(Option(false, stringResource(R.string.update_variant_normal)), Option(true, "Debug"))
                Choice(R.string.update_variant, R.string.update_variant_hint, variants, want.debug) {
                    onChannel(want.copy(debug = it))
                }
            }
            item {
                SegmentedListItem(
                    onClick = onUpdate,
                    shapes = ListItemDefaults.segmentedShapes(0, if (car == null) 1 else 2),
                    colors = rowColors(),
                    leadingContent = { Icon(painterResource(R.drawable.ic_download), null) },
                    supportingContent = when (update) {
                        UpdateState.Idle -> null
                        UpdateState.Checking -> ({ Text(stringResource(R.string.update_checking)) })
                        UpdateState.Current -> ({ Text(stringResource(R.string.update_current)) })
                        UpdateState.NextRelease -> ({ Text(stringResource(R.string.update_next_release)) })
                        is UpdateState.Available -> ({ Text(update.release.title()) })
                        is UpdateState.Downloading -> ({ Column { Text(update.release.title()); UpdateProgress(update) } })
                        is UpdateState.Installing -> ({ Column { Text(stringResource(R.string.update_installing)); UpdateProgress(update) } })
                        is UpdateState.Ready -> ({ Text(update.release.title()) })
                        is UpdateState.Failed -> ({ Text(stringResource(update.error.text)) })
                    },
                ) { Text(stringResource(R.string.update_check)) }
            }
            if (car != null) item {
                SegmentedListItem(
                    onClick = onCar,
                    shapes = ListItemDefaults.segmentedShapes(1, 2),
                    colors = rowColors(),
                    leadingContent = { Icon(painterResource(R.drawable.ic_car), null) },
                    supportingContent = { Text(stringResource(if (car) R.string.car_on else R.string.car_off)) },
                ) { Text("Android Auto") }
            }
        }

        header { stringResource(R.string.settings_about) }
        item {
            SegmentedListItem(
                onClick = onSources,
                shapes = ListItemDefaults.segmentedShapes(0, 3),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_info), null) },
            ) { Text(stringResource(R.string.settings_sources)) }
        }
        item {
            SegmentedListItem(
                onClick = onReport,
                shapes = ListItemDefaults.segmentedShapes(1, 3),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_warning), null) },
            ) { Text(stringResource(R.string.report_title)) }
        }
        item {
            // Siebenmal antippen öffnet den Wegweiser zu den Sternen.
            var taps by remember { mutableIntStateOf(0) }
            SegmentedListItem(
                onClick = { if (++taps >= 7) { taps = 0; onEgg() } },
                shapes = ListItemDefaults.segmentedShapes(2, 3),
                colors = rowColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_route), null) },
                supportingContent = { Text(SHOWN_VERSION) },
            ) { Text(stringResource(R.string.settings_version)) }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.settings_reset_title)) },
        text = { Text(stringResource(R.string.settings_reset_text)) },
        confirmButton = {
            TextButton({ confirm = false; onChange { it.copy(learned = List(Feat.COUNT) { 0f }, pictures = List(Feat.COUNT) { 0f }) } }) { Text(stringResource(R.string.settings_reset_confirm)) }
        },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun LazyListScope.googleRows(g: GoogleUi, signIn: () -> Unit, signOut: () -> Unit) {
    val waiting: (@Composable () -> Unit)? = if (g.busy) ({ Waiting() }) else null
    val a = g.account
    if (a == null) return item {
        SegmentedListItem(
            onClick = signIn,
            shapes = ListItemDefaults.segmentedShapes(0, 1),
            colors = rowColors(),
            leadingContent = { Icon(painterResource(R.drawable.ic_contact), null) },
            supportingContent = { Text(stringResource(g.error ?: R.string.google_what), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
            trailingContent = waiting,
        ) { Text(stringResource(R.string.google_sign_in)) }
    }
    val rows = if (g.noCalendar) 3 else 2
    item {
        val picture = if (a.picture.isEmpty()) null else loaded(a.picture).value
        SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(0, rows),
            colors = rowColors(),
            leadingContent = { if (picture != null) Image(picture, null, Modifier.size(40.dp).clip(CircleShape)) else Icon(painterResource(R.drawable.ic_contact), null) },
            supportingContent = { Text(a.email) },
        ) { Text(a.name) }
    }
    if (g.noCalendar) item {
        SegmentedListItem(
            onClick = signIn,
            shapes = ListItemDefaults.segmentedShapes(1, rows),
            colors = rowColors(),
            leadingContent = { Icon(painterResource(R.drawable.ic_warning), null) },
            supportingContent = { Text(stringResource(g.error ?: R.string.google_calendar_ask), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
            trailingContent = waiting,
        ) { Text(stringResource(R.string.google_no_calendar)) }
    }
    item {
        SegmentedListItem(
            onClick = signOut,
            shapes = ListItemDefaults.segmentedShapes(rows - 1, rows),
            colors = rowColors(),
            leadingContent = { Icon(painterResource(R.drawable.ic_close), null) },
        ) { Text(stringResource(R.string.google_sign_out)) }
    }
}

/** One of two kinds of build, explained in a sentence. */
@Composable
private fun Choice(label: Int, hint: Int, options: List<Option<Boolean>>, selected: Boolean, set: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
        Picker(options, selected, set, Modifier.fillMaxWidth())
        Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
    }
}

@Composable
private fun names(feats: List<Int>): String = feats.map { stringResource(featNames.getValue(it)) }.joinToString()
