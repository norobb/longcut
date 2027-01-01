package io.github.norobb.longcut.gallery

import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.norobb.longcut.R
import io.github.norobb.longcut.widget.roundViews
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Feat
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.GoogleAccount
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.ui.settings.DriveContent
import io.github.norobb.longcut.ui.settings.GoogleUi
import io.github.norobb.longcut.ui.settings.ModelState
import io.github.norobb.longcut.ui.settings.SettingsContent
import io.github.norobb.longcut.ui.settings.SourcesContent

private val learned = MutableList(Feat.COUNT) { 0f }.apply {
    this[Feat.VIEW] = 0.4f; this[Feat.SEA] = 0.25f; this[Feat.UGLY] = -0.3f; this[Feat.LIVELY] = -0.15f
}

@Composable
private fun Demo(start: Settings, language: String? = "Deutsch", ask: Boolean = false, scrollTo: Int = 0, google: GoogleUi = GoogleUi()) {
    var s by remember { mutableStateOf(start) }
    SettingsContent(s, Fake.METAS, language, { f -> s = f(s) }, {}, {}, {}, {}, ask, scrollTo, google = google)
}

private val full = Settings(welcomed = true, profile = Profile.BIKE, likes = setOf(Like.SEA, Like.VIEW), learned = learned)

/** An adaptive icon shows only the middle 72 of the 108 dp of its layers. */
@Composable
private fun Icon(size: Int, shape: Shape, mono: Boolean) {
    val c = MaterialTheme.colorScheme
    val bg = if (mono) c.primaryContainer else colorResource(R.color.launcher_background)
    Box(Modifier.size(size.dp).clip(shape).background(bg), Alignment.Center) {
        Image(
            painterResource(if (mono) R.drawable.ic_launcher_monochrome else R.drawable.ic_launcher_foreground), null,
            Modifier.requiredSize((size * 1.5f).dp),
            colorFilter = if (mono) ColorFilter.tint(c.onPrimaryContainer) else null,
        )
    }
}

@Composable
private fun IconSheet() {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        for (mono in listOf(false, true)) {
            for (size in listOf(108, 48, 24)) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Icon(size, CircleShape, mono)
                Icon(size, RoundedCornerShape(percent = 36), mono)
            }
        }
    }
}

/** The real RemoteViews in three sizes. */
@Composable
private fun WidgetSheet() {
    val ctx = LocalContext.current.createConfigurationContext(LocalConfiguration.current)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        for ((layout, w, h) in listOf(Triple(R.layout.widget_full, 250, 130), Triple(R.layout.widget_row, 250, 56), Triple(R.layout.widget_column, 120, 230))) {
            AndroidView(
                { FrameLayout(ctx).apply { addView(roundViews(ctx, layout).apply(ctx, this)) } },
                Modifier.size(w.dp, h.dp),
            )
        }
    }
}

@Composable
private fun Drive(installed: Boolean = false, progress: Float? = null, notice: Boolean = false, scrollTo: Int = 0) {
    var s by remember { mutableStateOf(Settings(welcomed = true)) }
    DriveContent(s, Fake.METAS, ModelState(installed, progress), { f -> s = f(s) }, {}, {}, {}, notice, scrollTo)
}

val settingsShots: Shots = mapOf(
    "drive" to { Drive() },
    "drive-loading" to { Drive(progress = 0.4f) },
    "drive-vehicle" to { Drive(scrollTo = 9) },
    "drive-end" to { Drive(installed = true, scrollTo = 20) },
    "drive-notice" to { Drive(notice = true) },
    "settings" to { Demo(full) },
    "settings-new" to { Demo(Settings(welcomed = true)) },
    "settings-end" to { Demo(full, scrollTo = 20) },
    "settings-google" to { Demo(full, scrollTo = 23) },
    "settings-google-in" to { Demo(full, scrollTo = 23, google = GoogleUi(GoogleAccount("Ada Example", "ada@example.org"), noCalendar = true)) },
    "settings-reset" to { Demo(full, ask = true) },
    "sources" to { SourcesContent(Fake.METAS, {}) },
    "sources-mid" to { SourcesContent(Fake.METAS, {}, scrollTo = 14) },
    "sources-license" to { SourcesContent(Fake.METAS, {}, open = "OpenStreetMap") },
    "sources-voice" to { SourcesContent(Fake.METAS, {}, open = "Supertonic 3, model") },
    "sources-font" to { SourcesContent(Fake.METAS, {}, open = "National Park") },
    "sources-end" to { SourcesContent(Fake.METAS, {}, scrollTo = 40) },
    "widget-icon" to { IconSheet() },
    "widget" to { WidgetSheet() },
)
