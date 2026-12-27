package io.github.norobb.longcut.ui.settings

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import io.github.norobb.longcut.ui.sign.SwitchMark
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.data.LoadError
import io.github.norobb.longcut.data.RegionException
import io.github.norobb.longcut.data.Pace
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.VoiceMode
import io.github.norobb.longcut.data.Volume
import io.github.norobb.longcut.voice.createVoice
import io.github.norobb.longcut.voice.systemVoices
import androidx.compose.runtime.produceState
import io.github.norobb.longcut.ui.Sign
import androidx.compose.material3.Icon
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import io.github.norobb.longcut.live.CameraLaw
import io.github.norobb.longcut.live.CameraUse
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.sign.Option
import io.github.norobb.longcut.ui.sign.Picker
import io.github.norobb.longcut.voice.Gender
import io.github.norobb.longcut.voice.VoiceModel
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import io.github.norobb.longcut.ui.sign.Bar
import io.github.norobb.longcut.ui.sign.PlainButton

/** Zustand des Sprachmodells. `progress` 0..1 während des Ladens. */
data class ModelState(val installed: Boolean, val progress: Float? = null, val error: LoadError? = null)

/** Lebt mit dem Prozess: das Laden läuft weiter, wenn man die Seite verlässt. */
private object VoiceDownload {
    val state = MutableStateFlow<ModelState?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun current(root: File) = state.value ?: ModelState(VoiceModel.installed(root))

    fun start(root: File) {
        if (state.value?.progress != null) return
        state.value = ModelState(false, 0f)
        scope.launch {
            state.value = try {
                VoiceModel.download(root) { done, total -> state.value = ModelState(false, done.toFloat() / total) }
                ModelState(true)
            } catch (e: RegionException) {
                ModelState(false, error = e.error)
            }
        }
    }

    fun delete(root: File) {
        VoiceModel.delete(root)
        state.value = ModelState(false)
    }
}

private fun notice(ctx: Context) = listOf("Supertonic-NOTICE", "OpenRAIL-M-Supertonic")
    .joinToString("\n\n") { ctx.assets.open("licenses/$it.txt").bufferedReader().use { r -> r.readText() } }

@Composable
fun DrivePage(m: AppModel) {
    val ctx = LocalContext.current
    val root = ctx.filesDir
    val stored by VoiceDownload.state.collectAsState()
    // Binds the speech engine, so only once somebody wants to hear it.
    val voice = remember { lazy { createVoice(ctx) { m.settings } } }
    DisposableEffect(voice) { onDispose { if (voice.isInitialized()) voice.value.close() } }
    val sample = stringResource(R.string.drive_voice_sample)
    val locale = LocalConfiguration.current.locales[0]
    val voices by produceState(emptyList<String>(), locale) { value = systemVoices(ctx, locale) }
    DriveContent(
        m.settings, m.regions, stored ?: remember { VoiceDownload.current(root) },
        onChange = { m.update(it) },
        onDownload = { VoiceDownload.start(root) },
        onDelete = { VoiceDownload.delete(root) },
        onBack = m::back,
        onTry = { voice.value.tryOut(sample, locale) },
        voices = voices,
    )
}

@Composable
fun DriveContent(
    settings: Settings,
    regions: List<Meta>?,
    model: ModelState,
    onChange: ((Settings) -> Settings) -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    askNotice: Boolean = false,
    scrollTo: Int = 0,
    onTry: () -> Unit = {},
    /** The system's voices for this language that need no network. */
    voices: List<String> = emptyList(),
) {
    val ctx = LocalContext.current
    var ask by rememberSaveable { mutableStateOf(askNotice) }
    val countries = regions.orEmpty().map { it.country }.filter { it.isNotEmpty() }.distinct()
    val size = Formatter.formatShortFileSize(ctx, VoiceModel.DOWNLOAD_BYTES)
    ListPage(stringResource(R.string.drive_title), onBack, rememberLazyListState(scrollTo)) {
        header { stringResource(R.string.drive_voice) }
        item {
            // Three words side by side do not fit with large letters.
            val large = LocalDensity.current.fontScale > 1.3f
            val modes = listOf(R.string.drive_voice_all, R.string.drive_voice_warnings, R.string.drive_voice_off)
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Picker(
                    VoiceMode.entries.map { Option(it, stringResource(modes[it.ordinal])) }, settings.voiceMode,
                    { v -> onChange { it.withVoice(v) } }, Modifier.fillMaxWidth(), column = large,
                )
                if (settings.voiceMode == VoiceMode.WARNINGS) Text(
                    stringResource(R.string.drive_voice_warnings_hint), Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodyMedium, color = Sign.post,
                )
            }
        }
        item {
            Picker(
                listOf(Option(Gender.FEMALE, stringResource(R.string.drive_female)), Option(Gender.MALE, stringResource(R.string.drive_male))),
                settings.gender, { g -> onChange { it.copy(gender = g) } }, Modifier.fillMaxWidth().padding(bottom = 6.dp),
            )
        }
        item {
            val large = LocalDensity.current.fontScale > 1.3f
            val volumes = listOf(R.string.drive_volume_soft, R.string.drive_volume_normal, R.string.drive_volume_loud)
            Picker(
                Volume.entries.map { Option(it, stringResource(volumes[it.ordinal])) }, settings.volume,
                { v -> onChange { it.copy(volume = v) } }, Modifier.fillMaxWidth().padding(bottom = 6.dp), column = large,
            )
        }
        item {
            val paces = listOf(R.string.voice_slow, R.string.drive_volume_normal, R.string.voice_fast)
            Picker(
                Pace.entries.map { Option(it, stringResource(paces[it.ordinal])) }, settings.pace,
                { v -> onChange { it.copy(pace = v) } }, Modifier.fillMaxWidth().padding(bottom = 6.dp), column = LocalDensity.current.fontScale > 1.3f,
            )
        }
        // The names are the engine's own and say little, so they are numbered; listening decides.
        if (voices.size > 1 && !model.installed) item {
            val at = voices.indexOf(settings.systemVoice)
            SegmentedListItem(
                onClick = { onChange { it.copy(systemVoice = voices.getOrNull(at + 1)) } },
                shapes = ListItemDefaults.segmentedShapes(0, 1), colors = rowColors(),
                supportingContent = { Text(stringResource(R.string.voice_next_hint)) },
            ) { Text(if (at < 0) stringResource(R.string.voice_auto) else stringResource(R.string.voice_nth, at + 1, voices.size)) }
        }
        item { Toggle(0, 1, R.string.drive_calls, stringResource(R.string.drive_calls_hint), settings.speakInCalls) { v -> onChange { it.copy(speakInCalls = v) } } }
        item {
            PlainButton(onTry, Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) {
                Icon(painterResource(R.drawable.ic_voice), null)
                Text(stringResource(R.string.drive_voice_try))
            }
        }
        item {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, 1),
                colors = rowColors(),
                supportingContent = if (model.installed) null else ({ Text(stringResource(R.string.drive_model_about)) }),
            ) {
                Column {
                    Text(stringResource(if (model.installed) R.string.drive_model_on else R.string.drive_model_off))
                    model.progress?.let { p -> Bar(Modifier.padding(vertical = 8.dp), p) }
                    model.error?.let { Text(stringResource(it.text), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        item {
            PlainButton(
                { if (model.installed) onDelete() else ask = true }, Modifier.fillMaxWidth().padding(top = 4.dp),
                enabled = model.progress == null, danger = model.installed,
            ) { Text(if (model.installed) stringResource(R.string.drive_model_delete) else stringResource(R.string.drive_model_load, size)) }
        }

        header { stringResource(R.string.drive_vehicle) }
        item {
            Text(stringResource(R.string.drive_vehicle_hint), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
        }
        item {
            VehiclePicker(
                settings.vehicle, settings.vehicleColour,
                { v -> onChange { it.copy(vehicle = v) } }, { c -> onChange { it.copy(vehicleColour = c) } }, Modifier.fillMaxWidth(),
            )
        }

        header { stringResource(R.string.drive_guide_map) }
        item { Toggle(0, 3, R.string.drive_tilt, stringResource(R.string.drive_tilt_hint), settings.mapTilt) { v -> onChange { it.copy(mapTilt = v) } } }
        item { Toggle(1, 3, R.string.drive_heading, stringResource(R.string.drive_heading_hint), settings.headingUp) { v -> onChange { it.copy(headingUp = v) } } }
        item { Toggle(2, 3, R.string.drive_zoom, stringResource(R.string.drive_zoom_hint), settings.autoZoom) { v -> onChange { it.copy(autoZoom = v) } } }

        header { stringResource(R.string.places_kind_parking) }
        item { Toggle(0, 1, R.string.park_auto, stringResource(R.string.park_auto_hint), settings.autoPark) { v -> onChange { it.copy(autoPark = v) } } }

        header { stringResource(R.string.drive_online) }
        item { Toggle(0, 1, R.string.drive_traffic, stringResource(R.string.drive_traffic_who), settings.liveTraffic) { v -> onChange { it.copy(liveTraffic = v) } } }

        header { stringResource(R.string.drive_cameras) }
        item { Text(stringResource(R.string.drive_cameras_about), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
        if ("ES" in countries) item { Toggle(0, 1, R.string.drive_camera_list, stringResource(R.string.drive_camera_list_who), settings.cameraList) { v -> onChange { it.copy(cameraList = v) } } }
        if (countries.isEmpty()) item { Text(stringResource(R.string.drive_cameras_none), Modifier.padding(horizontal = 16.dp)) }
        countries.forEachIndexed { i, c ->
            item {
                val law = CameraLaw.forCountry(c)
                val source = law.source?.substringBefore(", http")
                val what = when (law.use) {
                    CameraUse.FixedOnly -> stringResource(R.string.drive_law_fixed, source!!)
                    CameraUse.Prohibited -> stringResource(R.string.drive_law_forbidden, source!!)
                    CameraUse.Unsubstantiated -> stringResource(R.string.drive_law_unknown)
                }
                val name = Locale.Builder().setRegion(c).build().getDisplayCountry(LocalConfiguration.current.locales[0])
                Toggle(i, countries.size, name, what, settings.warnsAt(c)) { v -> onChange { it.copy(cameraWarn = it.cameraWarn + (c to v)) } }
            }
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(stringResource(R.string.drive_notice_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.drive_notice_who, size))
                // Die Lizenz bleibt im Original.
                Text(remember { notice(ctx) }, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ ask = false; onDownload() }) { Text(stringResource(R.string.drive_model_load, size)) } },
        dismissButton = { TextButton({ ask = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

private val LoadError.text
    get() = when (this) {
        LoadError.SPACE -> R.string.drive_error_space
        LoadError.CORRUPT -> R.string.drive_error_corrupt
        else -> R.string.drive_error_net
    }

@Composable
private fun Toggle(i: Int, count: Int, title: Int, detail: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Toggle(i, count, stringResource(title), detail, on, onChange)

@Composable
private fun Toggle(i: Int, count: Int, title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    SegmentedListItem(
        checked = on,
        onCheckedChange = onChange,
        shapes = ListItemDefaults.segmentedShapes(i, count),
        modifier = Modifier.semantics { role = Role.Switch },
        colors = ListItemDefaults.segmentedColors(
            containerColor = scheme.surfaceBright,
            selectedContainerColor = scheme.surfaceBright,
            selectedContentColor = scheme.onSurface,
            selectedSupportingContentColor = scheme.onSurfaceVariant,
        ),
        trailingContent = { SwitchMark(on) },
        supportingContent = { Text(detail) },
    ) { Text(title) }
}
