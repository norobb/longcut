package io.github.norobb.longcut.ui.walk

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.data.canTrim
import io.github.norobb.longcut.data.gpx
import io.github.norobb.longcut.data.isLoop
import io.github.norobb.longcut.data.linkRequest
import io.github.norobb.longcut.data.tripLink
import io.github.norobb.longcut.data.trim
import io.github.norobb.longcut.data.visiblePois
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Share as a link or GPX. [hide] = hide start and destination initially (own ways). */
@Composable
fun ShareSheet(
    route: Route,
    title: String,
    onClose: () -> Unit,
    hide: Boolean = false,
    profile: Profile = Profile.FOOT,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var hideStart by rememberSaveable { mutableStateOf(hide) }
    var hideEnd by rememberSaveable { mutableStateOf(hide) }
    val generic = stringResource(R.string.share_generic_name)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ShareContent(
            route.line, hideStart, hideEnd,
            onHide = { s, e -> hideStart = s; hideEnd = e },
            failed = failed,
            onLink = {
                scope.launch {
                    val req = linkRequest(route, profile, title, hideStart, hideEnd)
                    try {
                        val url = tripLink((ctx.applicationContext as App).core.share(req))
                        send(ctx, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "${req.title.ifBlank { generic }}\n$url"))
                        failed = false
                    } catch (_: CoreError) {
                        failed = true
                    }
                }
            },
            onGpx = {
                scope.launch {
                    val file = withContext(Dispatchers.IO) {
                        // The destination name would give away the hidden destination.
                        val name = if (hideEnd && canTrim(route.line)) generic else title
                        val text = gpx(name, trim(route.line, hideStart, hideEnd), visiblePois(route, hideStart, hideEnd))
                        File(File(ctx.cacheDir, "share").apply { mkdirs() }, "longcut.gpx").apply { writeText(text) }
                    }
                    sendGpx(ctx, file)
                }
            },
        )
    }
}

private fun send(ctx: Context, i: Intent) = ctx.startActivity(Intent.createChooser(i, null))

private fun sendGpx(ctx: Context, file: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.share", file)
    val i = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Without ClipData the preview in the share dialog gets no read permission.
    i.clipData = ClipData.newRawUri(null, uri)
    send(ctx, i)
}

@Composable
fun ShareContent(
    line: List<LatLon>,
    hideStart: Boolean,
    hideEnd: Boolean,
    onHide: (start: Boolean, end: Boolean) -> Unit,
    onGpx: () -> Unit,
    onLink: () -> Unit = {},
    failed: Boolean = false,
) {
    val possible = remember(line) { canTrim(line) }
    val loop = remember(line) { isLoop(line) }
    val shared = remember(line, hideStart, hideEnd) { trim(line, hideStart, hideEnd) }
    Column(
        Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.share_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
            val desc = stringResource(if (shared === line) R.string.share_preview_full else R.string.share_preview_cut)
            TrimPreview(line, shared, Modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = desc })
            if (loop) {
                Toggle(stringResource(R.string.share_hide_both), possible && (hideStart || hideEnd), possible) { onHide(it, it) }
            } else {
                Toggle(stringResource(R.string.share_hide_start), possible && hideStart, possible) { onHide(it, hideEnd) }
                Toggle(stringResource(R.string.share_hide_end), possible && hideEnd, possible) { onHide(hideStart, it) }
            }
            Text(stringResource(if (possible) R.string.share_hide_note else R.string.share_too_short), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (failed) Text(stringResource(R.string.share_link_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            Plate(Modifier.fillMaxWidth(), onClick = onLink) {
                Icon(painterResource(R.drawable.ic_share), null)
                Text(stringResource(R.string.share_link), Modifier.weight(1f), textAlign = TextAlign.Center)
            }
            PlainButton(onGpx, Modifier.fillMaxWidth()) { Text(stringResource(R.string.share_gpx)) }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, enabled, Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(on, null, enabled = enabled)
    }
}
