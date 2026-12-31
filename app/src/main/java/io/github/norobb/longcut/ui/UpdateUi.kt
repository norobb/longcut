package io.github.norobb.longcut.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.UpdateError
import io.github.norobb.longcut.UpdateState
import io.github.norobb.longcut.Updater
import io.github.norobb.longcut.data.Release
import io.github.norobb.longcut.data.SHOWN_VERSION
import io.github.norobb.longcut.data.buildName
import io.github.norobb.longcut.ui.sign.Bar
import java.text.NumberFormat

val UpdateError.text: Int
    get() = when (this) {
        UpdateError.NET -> R.string.update_err_net; UpdateError.BAD -> R.string.update_err_bad
        UpdateError.OLDER -> R.string.update_err_older; UpdateError.INSTALL -> R.string.update_err_install
    }

/** What is offered, named like the installed build: "Longcut 1.5.2 · CI 51". */
@Composable
fun Release.title(): String {
    val name = "Longcut " + buildName(version, run, debug)
    return if (run == 0 && !sameCode) stringResource(R.string.update_available, buildName(version, run, debug)) else name
}

/** The bar of an update on its way: how far the download is, or only that Android is at work. */
@Composable
fun UpdateProgress(state: UpdateState) {
    when (state) {
        is UpdateState.Downloading -> {
            val percent = NumberFormat.getPercentInstance().format(state.progress)
            val size = Formatter.formatShortFileSize(LocalContext.current, state.release.size)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Bar(progress = state.progress)
                Text("$percent · $size")
            }
        }
        is UpdateState.Installing -> Bar()
        else -> {}
    }
}

/** Meldet eine neue Fassung mit ihren Anmerkungen; installiert wird auf Tipp. */
@Composable
fun UpdateDialog(u: Updater) {
    if (u.dismissed) return
    val state = u.state
    val r: Release = when (state) {
        is UpdateState.Available -> state.release
        is UpdateState.Downloading -> state.release
        is UpdateState.Ready -> state.release
        is UpdateState.Installing -> state.release
        // A failed download or install must not close the dialog without a word.
        is UpdateState.Failed -> state.release ?: return
        else -> return
    }
    AlertDialog(
        onDismissRequest = { u.dismissed = true },
        title = { Text(r.title()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                UpdateProgress(state)
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (state is UpdateState.Failed) stringResource(state.error.text) else r.notes)
                    Text(stringResource(R.string.update_installed, SHOWN_VERSION), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateState.Ready -> TextButton({ u.install(r) }) { Text(stringResource(R.string.update_install)) }
                is UpdateState.Installing -> TextButton({}, enabled = false) { Text(stringResource(R.string.update_installing)) }
                is UpdateState.Downloading -> TextButton({}, enabled = false) { Text(stringResource(R.string.update_downloading)) }
                is UpdateState.Failed -> when (state.error) {
                    UpdateError.NET -> TextButton({ u.download(r) }) { Text(stringResource(R.string.update_download)) }
                    UpdateError.INSTALL -> TextButton({ u.install(r) }) { Text(stringResource(R.string.update_install)) }
                    UpdateError.BAD, UpdateError.OLDER -> {}
                }
                else -> TextButton({ u.download(r) }) { Text(stringResource(R.string.update_download)) }
            }
        },
        dismissButton = { TextButton({ u.dismissed = true }) { Text(stringResource(R.string.update_later)) } },
    )
}
