package io.github.norobb.longcut.ui.place

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Catalog
import io.github.norobb.longcut.data.MapRequest
import io.github.norobb.longcut.data.Photo
import io.github.norobb.longcut.data.RegionInfo
import io.github.norobb.longcut.data.Review
import io.github.norobb.longcut.data.get
import io.github.norobb.longcut.data.stars
import io.github.norobb.longcut.ui.LongcutTheme
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.regions.AskButton
import io.github.norobb.longcut.ui.regions.Asking
import io.github.norobb.longcut.ui.settings.header
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Waiting
import java.io.IOException
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The place lies outside the loaded regions: what the catalogue says about it. */
data class Outside(
    val catalog: Catalog = Catalog.IDLE, val offer: RegionInfo? = null,
    /** To ask for a map of this place; null when the catalogue covers it after all. */
    val request: MapRequest? = null, val asking: Asking = Asking(),
)

/** Photos and reviews; null = still loading, `failed` = not reachable. */
data class Media(val photos: List<Photo>? = null, val reviews: List<Review>? = null, val failed: Boolean = false)

class ExtraActions(
    val look: () -> Unit = {},
    val live: () -> Unit = {},
    val download: (String) -> Unit = {},
    val otherApp: () -> Unit = {},
    val google: () -> Unit = {},
    val web: (String) -> Unit = {},
)

internal fun LazyListScope.outside(o: Outside, on: ExtraActions) {
    item {
        val wide = Modifier.fillMaxWidth()
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.live_hint), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium)
            PlainButton(on.live, wide, filled = true) { Text(stringResource(R.string.live_map)) }
            Text(stringResource(R.string.offline_maps), style = MaterialTheme.typography.titleMedium)
            val offer = o.offer
            when {
                o.catalog == Catalog.LOADING -> Box(wide.padding(8.dp), Alignment.Center) { Waiting() }
                offer != null -> PlainButton({ on.download(offer.id) }, wide, filled = true) {
                    Text(stringResource(R.string.place_download, offer.label(), Formatter.formatShortFileSize(LocalContext.current, offer.size)))
                }
                o.catalog == Catalog.OK -> {
                    Text(stringResource(R.string.place_no_region), Modifier.padding(horizontal = 4.dp))
                    if (o.request != null) {
                        Text(stringResource(R.string.region_request_why), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
                        AskButton(o.request, o.asking, R.string.region_request)
                    }
                }
                else -> {
                    if (o.catalog != Catalog.IDLE) Text(stringResource(R.string.place_region_unknown), Modifier.padding(horizontal = 4.dp))
                    PlainButton(on.look, wide, filled = true) { Text(stringResource(R.string.place_look_region)) }
                }
            }
            PlainButton(on.otherApp, wide) { Text(stringResource(R.string.place_other_app)) }
        }
    }
}

internal fun LazyListScope.photos(media: Media, on: ExtraActions) {
    val list = media.photos
    if (list?.isEmpty() == true) return
    // Without a single photo that names the place, they only show what is around.
    header { stringResource(if (list?.none { it.match } == true) R.string.place_photos_nearby else R.string.place_photos) }
    item {
        var broken by remember(list) { mutableStateOf(emptySet<String>()) }
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        val shown = list?.filter { it.thumb !in broken }
        when {
            shown == null -> Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { if (!media.failed) Waiting() else Text(stringResource(R.string.place_media_failed)) }
            shown.isEmpty() -> Text(stringResource(R.string.place_media_failed), Modifier.padding(horizontal = 4.dp))
            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(shown, key = { it.thumb }) { p -> Shot(p, fail = { broken = broken + p.thumb }) { open = p.thumb } }
            }
        }
        val at = shown?.indexOfFirst { it.thumb == open } ?: -1
        if (at >= 0) Viewer(shown!!, at, close = { open = null }, web = on.web)
    }
}

private fun credit(p: Photo) = listOf(p.author, p.license).filter { it.isNotEmpty() }.joinToString(", ")

/** Loads a photo; [fail] is called when there is nothing to show. */
@Composable
internal fun loaded(url: String, fail: () -> Unit = {}): State<ImageBitmap?> = produceState<ImageBitmap?>(null, url) {
    value = withContext(Dispatchers.IO) {
        try {
            get(url, 3 * 1024 * 1024)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
        } catch (_: IOException) {
            null
        }
    }
    if (value == null) fail()
}

@Composable
private fun Shot(p: Photo, fail: () -> Unit, open: () -> Unit) {
    val image by loaded(p.thumb, fail)
    Column(Modifier.width(260.dp).clickable(role = Role.Button, onClick = open)) {
        val frame = Modifier.width(260.dp).height(180.dp).clip(RoundedCornerShape(10.dp)).background(Sign.sheetHigh)
        image?.let { Image(it, stringResource(R.string.place_photo_desc, p.author), frame, contentScale = ContentScale.Crop) } ?: Box(frame)
        Text(credit(p), Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = Sign.post, maxLines = 2)
    }
}

/** Photos full screen: swipe, close, who took it, and the way to the source. */
@Composable
private fun Viewer(photos: List<Photo>, start: Int, close: () -> Unit, web: (String) -> Unit) {
    val pager = rememberPagerState(start) { photos.size }
    // Always the night colours: the stage behind a photo is black.
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        LongcutTheme(dark = true) { Column(Modifier.fillMaxSize().background(Color.Black).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(close, Modifier.align(Alignment.End)) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close), tint = Color.White) }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), pageSpacing = 12.dp) { i ->
                var gone by remember { mutableStateOf(false) }
                val image by loaded(photos[i].thumb) { gone = true }
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    image?.let { Image(it, stringResource(R.string.place_photo_desc, photos[i].author), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        ?: if (gone) Text(stringResource(R.string.place_media_failed), color = Color.White) else Waiting()
                }
            }
            val p = photos[pager.currentPage.coerceIn(photos.indices)]
            Text(credit(p), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            PlainButton({ web(p.page) }, Modifier.fillMaxWidth(), filled = true) { Text(stringResource(R.string.place_photo_source)) }
        } }
    }
}

internal fun LazyListScope.reviews(media: Media?, on: ExtraActions) {
    header { stringResource(R.string.place_reviews) }
    val list = media?.reviews
    if (media != null) item {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                list == null -> if (media.failed) Text(stringResource(R.string.place_media_failed)) else Waiting()
                list.isEmpty() -> Text(stringResource(R.string.place_reviews_none), style = MaterialTheme.typography.bodyLarge)
                else -> {
                    stars(list)?.let { Text(rating(it), style = MaterialTheme.typography.headlineSmall) }
                    Text(pluralStringResource(R.plurals.place_review_count, list.size, list.size))
                    list.forEach { r ->
                        Column {
                            r.rating?.let { Text(rating(it / 20.0), style = MaterialTheme.typography.titleMedium) }
                            if (r.text.isNotEmpty()) Text(r.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    Text(stringResource(R.string.place_reviews_source), style = MaterialTheme.typography.bodySmall, color = Sign.post)
                }
            }
        }
    }
    item { PlainButton(on.google, Modifier.fillMaxWidth()) { Text(stringResource(R.string.place_reviews_google)) } }
}

@Composable
private fun rating(v: Double): String {
    val f = NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).apply { maximumFractionDigits = 1 }
    return stringResource(R.string.place_rating, f.format(v))
}
