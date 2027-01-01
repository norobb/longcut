package io.github.norobb.longcut.ui.route

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.SwitchRow

val Avoid.label: Int
    get() = when (this) {
        Avoid.TOLL -> R.string.avoid_toll
        Avoid.MOTORWAY -> R.string.avoid_motorway
        Avoid.FERRY -> R.string.avoid_ferry
        Avoid.UNPAVED -> R.string.avoid_unpaved
        Avoid.STAIRS -> R.string.avoid_stairs
    }

/** The roads to stay off. While something is avoided the button names it, so no odd way comes as a surprise. */
@Composable
fun AvoidRow(avoid: Set<Avoid>, profile: Profile, toggle: (Avoid) -> Unit, startOpen: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    val offered = Avoid.entries.filter { it.fits(profile) }
    val on = offered.filter { it in avoid }
    val names = on.map { stringResource(it.label) }.joinToString()
    if (on.isEmpty()) TextButton({ open = true }) { Text(stringResource(R.string.route_avoid)) }
    else PlainButton({ open = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.route_avoiding, names)) }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.route_avoid)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                offered.forEach { a -> SwitchRow(stringResource(a.label), a in avoid, { toggle(a) }, Modifier.fillMaxWidth()) }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.close)) } },
    )
}
