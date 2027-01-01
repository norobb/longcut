package io.github.norobb.longcut.gallery

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.sign.*

/** All building blocks of the design language at a glance. */
@Composable
fun SignBoard() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(20.dp), Arrangement.spacedBy(20.dp)) {
        PostColumn {
            Spacer(Modifier.height(4.dp))
            listOf(Triple(Kind.SCENIC, "43", "2,8 km"), Triple(Kind.BALANCED, "36", "2,3 km"), Triple(Kind.DIRECT, "32", "2,1 km")).forEachIndexed { i, (k, t, d) ->
                Plate(Modifier.fillMaxWidth(if (i == 0) 1f else 0.86f), color = if (i == 0) Sign.blaze else Sign.sheet, contentColor = if (i == 0) Sign.onBlaze else Sign.ink) {
                    Blaze(k, color = if (i == 0) Sign.onBlaze else Sign.ink)
                    Text("$t min", style = MaterialTheme.typography.headlineLarge)
                    Text(d, style = MaterialTheme.typography.titleMedium)
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(Point.LEFT to Turn.LEFT, Point.AHEAD to Turn.STRAIGHT, Point.RIGHT to Turn.RIGHT).forEach { (p, t) ->
                Plate(Modifier.weight(1f), point = p) { Icon(painterResource(t.icon), null, Modifier.size(56.dp)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Turn.entries.forEach { Icon(painterResource(it.icon), null, Modifier.size(32.dp)) } }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Kind.entries.forEach { Blaze(it, size = 32.dp, color = Sign.ink) }; HighlightMark(false, size = 32.dp); HighlightMark(true, size = 32.dp)
        }
        var a by remember { mutableStateOf(true) }
        SwitchRow("Spoken directions", a, { a = it }, detail = "Turns and highlights, also with the screen off")
        SwitchRow("Avoid stairs", false, {})
        var o by remember { mutableIntStateOf(0) }
        Picker(listOf(Option(0, "30 min"), Option(1, "60 min"), Option(2, "90 min")), o, { o = it })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { PlainButton({}) { Text("Download") }; PlainButton({}, filled = true) { Text("Save") }; PlainButton({}, danger = true) { Text("Delete") } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { MapButton(R.drawable.ic_locate, "", {}); MapButton(R.drawable.ic_follow, "", {}, active = true) }
        Text("Marineta Cassiana", style = MaterialTheme.typography.displaySmall)
        Text("12 min longer. 2.1 km by the sea.", style = MaterialTheme.typography.bodyLarge)
    }
}
