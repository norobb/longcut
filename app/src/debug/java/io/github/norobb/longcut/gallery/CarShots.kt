package io.github.norobb.longcut.gallery

import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.github.norobb.longcut.car.MapLibrePane
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Speed
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.live.LiveKind
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Track
import kotlinx.coroutines.delay

/**
 * The very map a car shows, on a screen of 160 dpi as cars have it, driven along the sample route with a fix a second.
 * The free area is named before the first layout, as cars do, with bars around it. [off] leaves the route after a while. No car and no Desktop Head Unit is needed to look at it.
 */
@Composable
private fun CarMap(guided: Boolean, off: Boolean = false, kmh: Double = 45.0, limit: Int = 40, dark: Boolean = false) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val phone = LocalContext.current
    val pane = remember {
        MapLibrePane(phone.createConfigurationContext(Configuration(phone.resources.configuration).apply { densityDpi = 160 })).apply { style(dark) }
    }
    DisposableEffect(pane) { onDispose { pane.close() } }
    val area = remember { Rect(constraints.maxWidth / 20, constraints.maxHeight / 10, constraints.maxWidth * 9 / 10, constraints.maxHeight * 5 / 6) }
    AndroidView({ pane.show(null, area, emptyList()); pane.view }, Modifier.fillMaxSize())
    LaunchedEffect(pane) {
        val base = Fake.ROUTES.getValue("direct")
        val route = base.copy(steps = base.steps.map { it.copy(speeds = listOf(Speed(it.m, limit))) })
        val track = Track(route.line)
        val v = kmh / 3.6
        while (pane.view.width == 0) delay(50)
        if (!guided) return@LaunchedEffect pane.show(null, area, listOf(base, Fake.ROUTES.getValue("scenic")))
        var m = 60.0
        while (true) {
            val at = track.point(m)
            val away = if (off && m > 200) (m - 200) / 111_195 else 0.0
            val here = listOf(at[0] - away, at[1] - away)
            val step = route.steps.indexOfFirst { it.m > m }.coerceAtLeast(0)
            val now = SystemClock.elapsedRealtime()
            val heading = if (away > 0) 225.0 else track.bearing(m)
            pane.show(
                GuideState(
                    Session(route, Profile.CAR, Fake.HITS[0], null, 0),
                    NavView(at, track.bearing(m), away > 0, away * 150_000, step, route.steps[step].m - m, track.length - m, 300.0, state = NavState(m = m)),
                    fix = Fix(here, 5.0, now, v, heading, now), heading = heading, seenAt = now,
                    traffic = listOf(LiveEvent("a", LiveKind.Accident, listOf(track.point(420.0)), source = "gallery")),
                    cameras = listOf(Camera(track.point(300.0), 40, m = 300.0)),
                ),
                area, emptyList(),
            )
            delay(1_000)
            m = (m + v).coerceAtMost(track.length - 20)
        }
    }
}

val carShots: Shots = mapOf(
    "car-map" to { CarMap(guided = true) },
    "car-map-120" to { CarMap(guided = true, kmh = 110.0, limit = 120) },
    "car-map-free" to { CarMap(guided = true, kmh = 150.0, limit = 255) },
    "car-map-slow" to { CarMap(guided = true, kmh = 35.0, dark = true) },
    "car-map-off" to { CarMap(guided = true, off = true) },
    "car-map-routes" to { CarMap(guided = false) },
)
