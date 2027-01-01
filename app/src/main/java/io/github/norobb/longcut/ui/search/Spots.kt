package io.github.norobb.longcut.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.ui.sign.PlainButton

val Spot.label: Int
    get() = when (this) { Spot.HOME -> R.string.spot_home; Spot.WORK -> R.string.spot_work; Spot.SCHOOL -> R.string.spot_school }

/** Words, separated by spaces, under which the search finds the place besides its name. */
val Spot.words: Int
    get() = when (this) { Spot.HOME -> R.string.spot_home_words; Spot.WORK -> R.string.spot_work_words; Spot.SCHOOL -> R.string.spot_school_words }

val Spot.icon: Int
    get() = when (this) { Spot.HOME -> R.drawable.ic_home; Spot.WORK -> R.drawable.ic_work; Spot.SCHOOL -> R.drawable.ic_school }

/** Which saved places the input means: from three letters on, the start of a word in [names]. */
fun matchSpots(q: String, names: Map<Spot, String>): List<Spot> {
    val typed = q.trim().lowercase()
    if (typed.length < 3) return emptyList()
    return names.filterValues { n -> n.lowercase().split(' ').any { it.startsWith(typed) } || n.lowercase().startsWith(typed) }.keys.toList()
}

/** Set, change or delete. */
@Composable
fun SpotDialog(spot: Spot, set: Boolean, bySearch: () -> Unit, byMap: () -> Unit, delete: () -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(spot.label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlainButton(bySearch, Modifier.fillMaxWidth(), filled = true) { Text(stringResource(R.string.spot_by_search)) }
                PlainButton(byMap, Modifier.fillMaxWidth(), filled = true) { Text(stringResource(R.string.spot_by_map)) }
                if (set) PlainButton(delete, Modifier.fillMaxWidth(), danger = true) { Text(stringResource(R.string.delete)) }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The favourites the input means: from two letters on, any part of the own name. */
fun matchFavourites(q: String, all: List<Hit>): List<Hit> {
    val typed = q.trim()
    return if (typed.length < 2) emptyList() else all.filter { it.name.contains(typed, ignoreCase = true) }
}

/** Saves a place under an own name; for a [saved] one renames or deletes it. */
@Composable
fun FavouriteDialog(name: String, saved: Boolean, save: (String) -> Unit, delete: () -> Unit, close: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.fav_save)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(typed, { typed = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.fav_name)) })
                if (saved) PlainButton(delete, Modifier.fillMaxWidth(), danger = true) { Text(stringResource(R.string.delete)) }
            }
        },
        confirmButton = { TextButton({ save(typed.trim()) }, enabled = typed.isNotBlank()) { Text(stringResource(R.string.fav_ok)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}
