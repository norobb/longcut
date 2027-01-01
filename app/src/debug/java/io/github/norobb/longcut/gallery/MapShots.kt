package io.github.norobb.longcut.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.data.mapFiles
import io.github.norobb.longcut.map.*

/** Map alone. With `online` it fetches tiles from the network outside the regions. */
@Composable
private fun Plain(lat: Double, lon: Double, zoom: Double, online: Boolean = false, layers: Boolean = false) {
    val ctx = LocalContext.current
    val files = remember { mapFiles(ctx, Fake.METAS) }
    val state = remember { MapState(listOf(lat, lon), zoom) }
    var tapped by remember { mutableStateOf("") }
    /** Horizontal piece, `north` degrees off the image centre. */
    fun piece(north: Double) = listOf(listOf(lat + north, lon - 0.003), listOf(lat + north, lon + 0.003))
    LongcutMap(
        state, files, Modifier.fillMaxSize(),
        onlineMap = online,
        traffic = if (!layers) emptyList() else listOf(
            Traffic(piece(-0.002), TrafficKind.JAM),
            Traffic(piece(-0.0035), TrafficKind.ROADWORKS),
            Traffic(piece(-0.005), TrafficKind.CLOSED),
        ),
        cameras = if (!layers) emptyList() else listOf(SpeedCamera(listOf(lat - 0.0065, lon))),
        shops = if (!layers) emptyList() else ShopCategory.entries.mapIndexed { i, c ->
            Shop("$i", listOf(lat + 0.0022 - 0.0009 * (i / 3), lon - 0.002 + 0.002 * (i % 3)), c, if (c.name == tapped) "Angetippt" else c.name.lowercase())
        },
        onShop = { tapped = ShopCategory.entries[it.toInt()].name },
    )
}

val mapShots: Shots = mapOf(
    // Berlin: outside every region.
    "map-online" to { Plain(52.5163, 13.3777, 15.5, online = true) },
    "map-online-far" to { Plain(52.51, 13.39, 11.5, online = true) },
    "map-off" to { Plain(52.5163, 13.3777, 15.5) },
    // Edge of the Hamburg region: package inside, network outside.
    "map-edge" to { Plain(53.80, 10.0, 11.5, online = true) },
    "map-offline-note" to { Box(Modifier.fillMaxSize()) { Plain(52.5163, 13.3777, 15.5); OfflineNote(Modifier.align(Alignment.Center)) } },
    "map-layers" to { Plain(38.8420, 0.1070, 15.2, layers = true) },
)
