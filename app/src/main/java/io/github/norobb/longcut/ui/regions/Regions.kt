package io.github.norobb.longcut.ui.regions

import android.content.res.Resources
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.ui.Sign
import kotlin.math.cos
import kotlin.math.hypot
import io.github.norobb.longcut.data.Catalog
import io.github.norobb.longcut.data.Load
import io.github.norobb.longcut.data.LoadError
import io.github.norobb.longcut.data.MapRequest
import io.github.norobb.longcut.data.has
import io.github.norobb.longcut.data.openRequests
import io.github.norobb.longcut.data.placeRequest
import io.github.norobb.longcut.data.townRequest
import io.github.norobb.longcut.data.RegionInfo
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.home.contains
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import androidx.compose.material3.HorizontalDivider
import io.github.norobb.longcut.ui.settings.ListPage
import io.github.norobb.longcut.ui.settings.header
import io.github.norobb.longcut.ui.sign.Bar
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Waiting

data class RegionRow(
    val id: String,
    val name: String,
    val date: String,
    val size: Long,
    val installed: Boolean,
    /** The release holds a newer version. */
    val newer: Boolean = false,
    /** Loading would only work with a newer app. */
    val needsApp: Boolean = false,
    val load: Load? = null,
    /** The position lies in this region. */
    val here: Boolean = false,
    /** Middle of the region, where "to the map" goes; null for packages without a box. */
    val middle: LatLon? = null,
)

data class RegionsState(
    val rows: List<RegionRow> = emptyList(),
    val catalog: Catalog = Catalog.IDLE,
    val importing: Boolean = false,
    val importError: LoadError? = null,
    val asking: Asking = Asking(),
    /** The position, when neither a loaded region nor the catalogue covers it. */
    val missingHere: LatLon? = null,
)

/** What has been asked for, what is on its way, what did not arrive. */
data class Asking(
    val asked: List<MapRequest> = emptyList(),
    val busy: MapRequest? = null,
    val failed: MapRequest? = null,
    val send: (MapRequest) -> Unit = {},
)

fun asking(m: AppModel, offers: List<RegionInfo>) =
    Asking(openRequests(m.store.asked(), System.currentTimeMillis(), offers), m.asking, m.askFailed, m::askForMap)

class RegionActions(
    val load: (String) -> Unit = {},
    val pause: (String) -> Unit = {},
    val discard: (String) -> Unit = {},
    val delete: (String) -> Unit = {},
    val retry: () -> Unit = {},
    val import: () -> Unit = {},
    val toMap: (RegionRow) -> Unit = {},
)

/** The region under [at] first, then the installed ones, then by distance to [at], or without one those in [country]. */
fun regionRows(
    installed: List<Meta>, sizeOf: (String) -> Long, offers: List<RegionInfo>, loads: Map<String, Load>,
    at: LatLon? = null, country: String = "", changed: (RegionInfo) -> Boolean = { false },
): List<RegionRow> {
    val rows = (installed.map { it.id } + offers.map { it.id } + loads.keys).distinct().map { id ->
        val have = installed.firstOrNull { it.id == id }
        val offer = offers.firstOrNull { it.id == id }
        val load = loads[id]
        val box = offer?.bbox?.takeIf { it.size == 4 } ?: have?.bbox?.takeIf { it.size == 4 }
        RegionRow(
            id = id,
            name = offer?.label() ?: have?.name ?: load?.name ?: id,
            date = have?.osmDate ?: offer?.osmDate.orEmpty(),
            size = if (have != null) sizeOf(id) else offer?.size ?: load?.total ?: 0,
            installed = have != null,
            newer = have != null && offer?.newerThan(have.osmDate, changed) == true,
            needsApp = offer?.tooNew == true && (have == null || offer.osmDate > have.osmDate),
            load = load,
            here = at != null && box != null && at[0] in box[0]..box[2] && at[1] in box[1]..box[3],
            middle = box?.let { listOf((it[0] + it[2]) / 2, (it[1] + it[3]) / 2) },
        )
    }
    fun far(r: RegionRow): Double {
        val m = r.middle
        return if (at != null) {
            if (m == null) Double.MAX_VALUE else hypot(m[0] - at[0], ((m[1] - at[1] + 540) % 360 - 180) * cos(Math.toRadians(at[0])))
        } else if (country.isNotEmpty() && offers.any { it.id == r.id && it.country == country }) 0.0 else 1.0
    }
    return rows.sortedWith(compareBy<RegionRow>({ !it.here }, { !it.installed }).thenBy(::far).thenBy { it.name })
}

/** State and actions for the regions page and the first start. */
@Composable
fun rememberRegions(m: AppModel): Pair<RegionsState, RegionActions> {
    val ctx = LocalContext.current.applicationContext
    val loader = (ctx as App).regionLoader
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loader.import { ctx.contentResolver.openInputStream(uri) }
    }
    LaunchedEffect(loader) {
        loader.onChange = { m.reloadRegions() }
        m.reloadRegions()
    }
    // The language of the phone, not of the app, says where it is used.
    val country = Resources.getSystem().configuration.locales[0].country
    val state = RegionsState(
        regionRows(m.regions.orEmpty(), loader::sizeOf, loader.offers, loader.loads, m.here?.at, country, loader::outdated),
        loader.catalog, loader.importing, loader.importError, asking(m, loader.offers),
        m.here?.at?.takeIf { at ->
            loader.catalog == Catalog.OK && m.regions?.none { it.contains(at) } == true &&
                placeRequest(at).at!!.let { near -> loader.offers.none { it.covers(near) } }
        },
    )
    // „*/*“ because .longcut is not associated with any known type.
    return state to RegionActions(
        loader::start, loader::pause, loader::discard, loader::delete, loader::refresh,
        import = { pick.launch(arrayOf("*/*")) },
        toMap = { row -> row.middle?.let { m.toMap(it.takeUnless { row.here } ?: m.here?.at ?: it) } },
    )
}

@Composable
fun RegionsPage(m: AppModel) {
    val (state, actions) = rememberRegions(m)
    // Who has looked before sees what has been added since: the list is asked again on every visit.
    LaunchedEffect(Unit) { if (state.catalog == Catalog.OK) actions.retry() }
    RegionsContent(state, actions, m::back)
}

@Composable
fun RegionsContent(state: RegionsState, actions: RegionActions, onBack: () -> Unit, askDelete: String? = null) {
    ListPage(stringResource(R.string.region_title), onBack) {
        item { RegionList(state, actions, askDelete = askDelete) }
        header { stringResource(R.string.region_missing) }
        item { Missing(state.asking, state.missingHere) }
    }
}

@Composable
private fun Missing(asking: Asking, here: LatLon?) {
    var town by rememberSaveable { mutableStateOf(asking.asked.firstNotNullOfOrNull { it.q }.orEmpty()) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            town, { town = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.region_missing_town)) },
            shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        )
        Text(stringResource(R.string.region_request_why), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AskButton(townRequest(town), asking, R.string.region_request)
        if (here != null) AskButton(placeRequest(here), asking, R.string.region_request_here)
    }
}

/** The button, or after it arrived the answer; [request] null while nothing usable is typed. */
@Composable
internal fun AskButton(request: MapRequest?, asking: Asking, label: Int) {
    val said = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }
    if (request != null && asking.asked.has(request)) Text(stringResource(R.string.region_requested), said, style = MaterialTheme.typography.titleMedium)
    else {
        PlainButton({ request?.let(asking.send) }, Modifier.fillMaxWidth(), enabled = request != null && asking.busy == null, filled = true) {
            Text(stringResource(if (request != null && asking.busy == request) R.string.report_sending else label))
        }
        if (request != null && asking.failed == request) Text(stringResource(R.string.region_request_failed), said, color = Sign.rowan, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun RegionList(state: RegionsState, actions: RegionActions, modifier: Modifier = Modifier, askDelete: String? = null) {
    var asking by rememberSaveable { mutableStateOf(askDelete) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (state.rows.isNotEmpty()) Column {
            state.rows.forEach { row ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Region(row, actions) { asking = row.id }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        val note = MaterialTheme.typography.bodyLarge
        val quiet = MaterialTheme.colorScheme.onSurfaceVariant
        when (state.catalog) {
            Catalog.IDLE -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlainButton(actions.retry, filled = true) { Label(R.drawable.ic_download, R.string.region_ask) }
                Text(stringResource(R.string.region_ask_why), style = MaterialTheme.typography.bodyMedium, color = quiet)
            }
            Catalog.LOADING -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Waiting()
                Text(stringResource(R.string.region_asking), Modifier.weight(1f), style = note, color = quiet)
            }
            Catalog.OFFLINE, Catalog.BROKEN, Catalog.NEWER -> Column {
                val text = when (state.catalog) {
                    Catalog.OFFLINE -> R.string.region_unreachable
                    Catalog.BROKEN -> R.string.region_list_broken
                    else -> R.string.region_list_newer
                }
                Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = note)
                PlainButton(actions.retry, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.retry)) }
            }
            Catalog.OK -> if (state.rows.isEmpty()) Text(stringResource(R.string.region_none_offered), style = note, color = quiet)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlainButton(actions.import, enabled = !state.importing) { Label(R.drawable.ic_import_file, R.string.region_import) }
            if (state.importing) {
                Text(stringResource(R.string.region_importing), style = note)
                Bar()
            }
            state.importError?.let {
                Text(
                    stringResource(
                        when (it) {
                            LoadError.SPACE -> R.string.region_err_space
                            LoadError.NEWER -> R.string.region_needs_app
                            else -> R.string.region_err_import
                        },
                    ),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, style = note,
                )
            }
        }
    }
    state.rows.firstOrNull { it.id == asking && it.installed }?.let { row ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(R.string.region_delete_title, row.name)) },
            text = { Text(stringResource(R.string.region_delete_text, size(row.size)), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { asking = null; actions.delete(row.id) }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

private fun day(iso: String, locale: Locale) =
    runCatching { LocalDate.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)) }.getOrNull()

@Composable
private fun Region(row: RegionRow, actions: RegionActions, onDelete: () -> Unit) {
    val load = row.load
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(row.name, style = MaterialTheme.typography.titleLargeEmphasized, color = MaterialTheme.colorScheme.onSurface)
            if (row.here) Text(stringResource(R.string.region_here), style = MaterialTheme.typography.titleMedium, color = Sign.water)
            day(row.date, LocalConfiguration.current.locales[0])?.let { Text(stringResource(R.string.region_date, it), style = MaterialTheme.typography.bodyMedium) }
            val size = if (row.size > 0) size(row.size) else null
            val line = if (row.installed) size?.let { stringResource(R.string.region_installed_size, it) } ?: stringResource(R.string.region_installed) else size
            line?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        if (load != null) {
            val f = if (load.total > 0) (load.done.toFloat() / load.total).coerceIn(0f, 1f) else 0f
            val label = stringResource(R.string.region_progress_desc, row.name)
            Bar(Modifier.padding(vertical = 4.dp).semantics { contentDescription = label }, f)
            Text(
                when {
                    load.running && load.total > 0 && load.done >= load.total -> stringResource(R.string.region_checking)
                    load.running -> stringResource(R.string.region_progress, size(load.done), size(load.total))
                    else -> stringResource(R.string.region_paused, size(load.done), size(load.total))
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            load.error?.let {
                val text = when (it) {
                    LoadError.NET -> R.string.region_err_net
                    LoadError.SPACE -> R.string.region_err_space
                    LoadError.CORRUPT -> R.string.region_err_corrupt
                    LoadError.NEWER -> R.string.region_needs_app
                    LoadError.GONE -> R.string.region_err_gone
                }
                Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (row.needsApp) Text(stringResource(R.string.region_needs_app), style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                load?.running == true -> PlainButton({ actions.pause(row.id) }) { Label(R.drawable.ic_pause, R.string.region_pause, row.name) }
                load != null -> {
                    PlainButton({ actions.load(row.id) }, filled = true) { Label(R.drawable.ic_play, R.string.region_resume, row.name) }
                    PlainButton({ actions.discard(row.id) }, danger = true) { Text(stringResource(R.string.region_discard)) }
                }
                !row.installed && !row.needsApp -> PlainButton({ actions.load(row.id) }, filled = true) {
                    if (!row.here) Label(R.drawable.ic_download, R.string.region_load, row.name) else {
                        Icon(painterResource(R.drawable.ic_download), null, Modifier.size(20.dp))
                        Text(stringResource(R.string.region_load_for, row.name))
                    }
                }
                row.newer -> PlainButton({ actions.load(row.id) }, filled = true) { Label(R.drawable.ic_refresh, R.string.region_update, row.name) }
            }
            if (row.installed && load == null && row.middle != null) PlainButton({ actions.toMap(row) }, filled = !row.newer) { Label(R.drawable.ic_map, R.string.walk_to_map, row.name) }
            if (row.installed) PlainButton(onDelete, danger = true) { Label(R.drawable.ic_delete, R.string.delete, row.name) }
        }
    }
}

@Composable
private fun Label(icon: Int, text: Int, of: String = "") {
    val word = stringResource(text)
    Icon(painterResource(icon), null, Modifier.size(20.dp))
    // Read aloud, every button in the list would otherwise sound the same.
    Text(word, if (of.isEmpty()) Modifier else Modifier.semantics { contentDescription = "$word, $of" })
}
