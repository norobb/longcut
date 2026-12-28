package io.github.norobb.longcut.ui.spots

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.MAX_FILE
import io.github.norobb.longcut.data.parsePlaces
import io.github.norobb.longcut.data.placesGpx
import io.github.norobb.longcut.data.readAtMost
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.search.FavouriteDialog
import io.github.norobb.longcut.ui.settings.ListPage
import io.github.norobb.longcut.ui.settings.header
import io.github.norobb.longcut.ui.sign.PlainButton
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The places one keeps, and how they come in from other apps and out again: as files, without an account. */
@Composable
fun SavedPage(m: AppModel) {
    val ctx = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Hit?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val read = withContext(Dispatchers.IO) { bytes(ctx, uri)?.let(::parsePlaces) }
            said = if (read == null) res.getString(R.string.saved_unreadable) else {
                val new = m.store.addFavourites(read.places)
                listOfNotNull(
                    res.getQuantityString(R.plurals.saved_added, new, new),
                    if (read.without > 0) res.getQuantityString(R.plurals.saved_without, read.without, read.without) else null,
                ).joinToString(" ")
            }
        }
    }
    renaming?.let { h ->
        FavouriteDialog(
            h.name, true,
            save = { m.store.setFavourite(h.at, h.copy(name = it)); renaming = null },
            delete = { m.store.setFavourite(h.at, null); renaming = null },
            close = { renaming = null },
        )
    }
    SavedContent(
        m.store.favourites(), said, back = m::back,
        import = { open.launch(arrayOf("*/*")) }, export = { export(ctx, m.store.favourites()) },
        show = { m.showPoint(it) }, edit = { renaming = it },
    )
}

@Composable
fun SavedContent(places: List<Hit>, said: String?, back: () -> Unit, import: () -> Unit, export: () -> Unit, show: (Hit) -> Unit, edit: (Hit) -> Unit) {
    ListPage(stringResource(R.string.car_saved), back) {
        if (places.isEmpty()) item { Text(stringResource(R.string.saved_empty), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge) }
        itemsIndexed(places) { i, h ->
            SegmentedListItem(
                onClick = { show(h) },
                shapes = ListItemDefaults.segmentedShapes(i, places.size),
                leadingContent = { Icon(painterResource(R.drawable.ic_place), null, tint = MaterialTheme.colorScheme.primary) },
                supportingContent = if (h.area.isEmpty()) null else { { Text(h.area) } },
                trailingContent = { IconButton({ edit(h) }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.spot_edit, h.name)) } },
                verticalAlignment = Alignment.CenterVertically,
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
            ) { Text(h.name, style = MaterialTheme.typography.titleMedium) }
        }
        header { stringResource(R.string.saved_other_apps) }
        item { Text(stringResource(R.string.saved_how), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
        said?.let { item { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium) } }
        item {
            PlainButton(import, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Icon(painterResource(R.drawable.ic_import_file), null)
                Text(stringResource(R.string.saved_import))
            }
        }
        if (places.isNotEmpty()) item {
            PlainButton(export, Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Icon(painterResource(R.drawable.ic_share), null)
                Text(stringResource(R.string.saved_export))
            }
        }
    }
}

/** Null if it cannot be read or is far too large for a list of places. */
private fun bytes(ctx: Context, uri: Uri): ByteArray? = try {
    ctx.contentResolver.openInputStream(uri)?.use { it.readAtMost(MAX_FILE) }
} catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: io.github.norobb.longcut.data.RegionException) { null } catch (_: OutOfMemoryError) { null }

private fun export(ctx: Context, places: List<Hit>) {
    val file = File(File(ctx.cacheDir, "share").apply { mkdirs() }, "longcut-places.gpx")
    file.writeText(placesGpx(places))
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.share", file)
    val i = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri(null, uri)
    ctx.startActivity(Intent.createChooser(i, null))
}
