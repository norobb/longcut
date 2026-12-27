package io.github.norobb.longcut.gallery

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.data.mapFiles
import io.github.norobb.longcut.map.MapRoute
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.map.Me
import io.github.norobb.longcut.map.LongcutMap
import io.github.norobb.longcut.ui.LongcutTheme

typealias Shots = Map<String, @Composable () -> Unit>

/** Nur Debug: zeigt jeden Bildschirm mit festem Zustand. Aufruf über bin/shoot.sh: `id`, `dark`, `font`, `land`. */
class GalleryActivity : ComponentActivity() {
    private var shown by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show(intent)
        setContent {
            val i = shown ?: return@setContent
            val dark = i.getStringExtra("dark") == "1"
            val base = LocalConfiguration.current
            val conf = remember(base, dark) {
                Configuration(base).apply { uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO }
            }
            CompositionLocalProvider(
                LocalConfiguration provides conf,
                LocalDensity provides Density(LocalDensity.current.density, i.getStringExtra("font")?.toFloat() ?: 1f),
            ) {
                LongcutTheme(dark = dark, wallpaper = i.getStringExtra("wall") == "1") {
                    Surface(Modifier.fillMaxSize()) { key(i) { val id = i.getStringExtra("id"); all[id]?.invoke() ?: Text("? $id\n" + all.keys.joinToString()) } }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); show(intent) }

    private fun show(i: Intent) {
        val dark = i.getStringExtra("dark") == "1"
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear))
        requestedOrientation = if (i.getStringExtra("land") == "1") ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        shown = i
    }
}

/** Karte mit Beispielroute als Hintergrund für Bildschirme, die über der Karte liegen. */
@Composable
fun MapBackdrop(routes: List<Route> = emptyList(), picked: Int = 0, from: Double = 0.0, me: Me? = null, marks: List<Mark>? = null, state: MapState = remember { MapState(listOf(38.8405, 0.1085), 13.6) }, online: Boolean = false, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val files = remember { mapFiles(ctx, Fake.METAS) }
    Box(Modifier.fillMaxSize()) {
        LongcutMap(
            state, files, Modifier.fillMaxSize(),
            routes = remember(routes, picked, from) { routes.mapIndexed { i, r -> MapRoute(r, i == picked, if (i == picked) from else 0.0) } },
            marks = marks ?: remember(routes, picked) {
                routes.getOrNull(picked)?.let { r -> r.pois.map { Mark(it.at, "poi-${it.kind}", it.name) } + Mark(r.line.last(), "pin", pin = true) + Mark(r.line.first(), "start") }.orEmpty()
            },
            me = me,
            onlineMap = online,
        )
        content()
    }
}

private val baseShots: Shots = mapOf(
    "map" to { MapBackdrop {} },
    "map-routes" to { MapBackdrop(listOf("scenic", "balanced", "direct").map(Fake.ROUTES::getValue), me = Me(listOf(38.8420, 0.1036), 20.0, 60.0)) {} },
)

private fun near(lat: Double, lon: Double, z: Double): @Composable () -> Unit = { MapBackdrop(listOf(Fake.ROUTES.getValue("scenic")), state = remember { MapState(listOf(lat, lon), z) }) {} }

private val signShots: Shots = mapOf("signs" to { SignBoard() })

private val nearShots: Shots = mapOf(
    "map-old-town" to near(38.8428, 0.1085, 16.0),
    "map-port" to near(38.8440, 0.1120, 17.0),
    "map-hamburg" to near(53.5605, 9.9850, 15.0),
    "map-speicher" to near(53.5440, 9.9930, 16.3),
    "map-coast" to near(38.82, 0.15, 13.0),
)

private val all: Shots by lazy { baseShots + nearShots + signShots + welcomeShots + homeShots + routeShots + placeShots + guideShots + walkShots + settingsShots + mapShots + carShots }
