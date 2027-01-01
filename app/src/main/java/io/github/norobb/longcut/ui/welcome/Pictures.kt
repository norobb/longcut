package io.github.norobb.longcut.ui.welcome

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.ui.sign.PlainButton
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Photo(
    val image: String,
    val features: List<String>,
    val author: String,
    val license: String,
    @SerialName("license_url") val licenseUrl: String = "",
    @SerialName("source_url") val sourceUrl: String,
    val description: Map<String, String>,
) {
    fun text(language: String) = description[language] ?: description.getValue("en")
}

@Serializable
data class PhotoPair(val left: Photo, val right: Photo)

@Serializable
private data class PhotoFile(val pairs: List<PhotoPair>)

private val lenient = Json { ignoreUnknownKeys = true }

/** Names as in `feat::NAMES` in the core. */
private val names = listOf("sea", "water", "green", "forest", "historic", "view", "quiet", "tree_shade", "canyon", "lively", "remote", "ugly")

fun photoPairs(ctx: Context): List<PhotoPair> =
    lenient.decodeFromString<PhotoFile>(ctx.assets.open("photos.json").bufferedReader().use { it.readText() }).pairs

private fun Photo.feats() = features.map { names.indexOf(it) }.toSet()

/** One pair after another: a tap means "rather this way". After each answer the weights go to [onWeights]. */
@Composable
fun TastePairs(onWeights: (List<Float>) -> Unit) {
    val ctx = LocalContext.current
    val pairs = remember { photoPairs(ctx) }
    var given by rememberSaveable { mutableStateOf("") }
    fun set(next: String) {
        given = next
        onWeights(tasteWeights(next.withIndex().associate { (i, c) -> TastePair(pairs[i].left.feats(), pairs[i].right.feats()) to Answer.entries[c - '0'] }))
    }
    val pair = pairs.getOrNull(given.length)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pair == null) {
            Text(stringResource(R.string.pairs_done), style = MaterialTheme.typography.bodyLarge)
            PlainButton({ set("") }) { Text(stringResource(R.string.pairs_again)) }
        } else {
            Text(stringResource(R.string.pairs_question, given.length + 1, pairs.size), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Side(pair.left, Modifier.weight(1f)) { set(given + Answer.LEFT.ordinal) }
                Side(pair.right, Modifier.weight(1f)) { set(given + Answer.RIGHT.ordinal) }
            }
            PlainButton({ set(given + Answer.EITHER.ordinal) }) { Text(stringResource(R.string.pairs_either)) }
        }
    }
}

@Composable
private fun Side(p: Photo, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val res = LocalResources.current
    val id = remember(p.image) { @Suppress("DiscouragedApi") res.getIdentifier(p.image, "drawable", ctx.packageName) }
    val text = p.text(res.configuration.locales[0].language)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Image(
            ImageBitmap.imageResource(id), null,
            Modifier.fillMaxWidth().aspectRatio(3f / 4).clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = text },
            contentScale = ContentScale.Crop,
        )
        Text(stringResource(R.string.pairs_credit, p.author, p.license), style = MaterialTheme.typography.bodySmall)
    }
}
