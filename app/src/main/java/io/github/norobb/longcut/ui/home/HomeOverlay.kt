package io.github.norobb.longcut.ui.home

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import kotlinx.coroutines.delay
import java.lang.ref.WeakReference

/** On which map the view has already moved to the location once; survives leaving the home page. */
private var centered = WeakReference<MapState>(null)
private var placed = WeakReference<MapState>(null)

@Composable
fun HomeOverlay(m: AppModel, map: MapState) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("home", Context.MODE_PRIVATE) }
    var dismissed by rememberSaveable { mutableStateOf(if (prefs.getBoolean("hint", false)) listOf(Notice.LONG_PRESS) else emptyList()) }

    val here = m.here
    val step = rememberLocationStep(m)
    val access = step.access
    val notice = notice(access, here, m.regions, dismissed.toSet(), m.settings.onlineMap)
    fun locate() {
        if (access == Access.SEARCHING || access == Access.FOUND) here?.let { map.go(it.at, 15.0) } else step.go()
    }

    var inset by remember { mutableStateOf<List<Int>?>(null) }
    LaunchedEffect(here != null, inset != null) {
        if (m.draftStart == null && here != null && inset != null && centered.get() !== map) {
            centered = WeakReference(map)
            map.go(here.at, 15.0)
        }
    }

    // A hint that appears or grows must not sit on one's own position.
    LaunchedEffect(inset) {
        delay(900) // after the first move to the position has finished
        if (m.draftStart == null) m.here?.at?.let { if (map.covered(it)) map.go(it) }
    }

    // A chosen region, or without a position any region: the map never opens on empty land.
    LaunchedEffect(inset != null, m.mapTarget, m.regions, m.draftStart) {
        if (inset == null) return@LaunchedEffect
        val target = m.mapTarget
        val start = m.draftStart
        if (target != null) {
            centered = WeakReference(map)
            map.go(target, if (target == m.here?.at) 15.0 else 12.0)
            m.mapTarget = null
        } else if (start != null) {
            map.go(start.at, 14.0)
        } else if (m.here == null && placed.get() !== map) {
            val regions = m.regions?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
            while (map.center == null) delay(100)
            placed = WeakReference(map)
            val at = map.center ?: return@LaunchedEffect
            if (m.here == null && regions.none { it.contains(at) }) regions[0].bbox.let { map.go(listOf((it[0] + it[2]) / 2, (it[1] + it[3]) / 2), 12.0) }
        }
    }

    HomeContent(
        HomeUi(m.settings.profile, notice, m.settings.onlineMap || m.regions?.isEmpty() != true, here?.acc ?: 0.0, access == Access.FOUND, m.ai != null, m.store.spots(), m.settings.satellite, m.crashHint, m.store.favourites(), m.store.parked() != null, m.regions?.isEmpty() != true, m.draftStart),
        HomeActions(
            start = { m.open(Page.Search(start = true)) },
            search = { m.open(Page.Search()) },
            profile = { p -> m.update { it.copy(profile = p) } },
            locate = ::locate,
            // Without a location there would only be “no location”; then better offer the way to fix it right away.
            round = { if (m.draftStart != null || access == Access.FOUND || access == Access.SEARCHING) m.roundTrip(it) else locate() },
            open = m::open,
            act = { if (it == Notice.NO_REGION || it == Notice.OUTSIDE) m.update { s -> s.copy(onlineMap = true) } else locate() },
            dismiss = {
                dismissed = dismissed + it
                if (it == Notice.LONG_PRESS) prefs.edit().putBoolean("hint", true).apply()
            },
            inset = { map.inset = it; inset = it.toList() },
            spot = { m.goTo(it) },
            satellite = { m.update { it.copy(satellite = !it.satellite) } },
            report = { m.crashHint = false; m.open(Page.Report()) },
            dismissCrash = m::crashHandled,
            parking = m::parking,
            places = m::browse,
        ),
    )
}
