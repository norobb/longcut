package io.github.norobb.longcut.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Warn
import io.github.norobb.longcut.data.mapFiles
import io.github.norobb.longcut.map.MapRoute
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.map.LongcutMap
import io.github.norobb.longcut.ui.Plan
import io.github.norobb.longcut.ui.PlanStatus
import io.github.norobb.longcut.ui.route.PlanActions
import io.github.norobb.longcut.ui.route.PlanContent
import io.github.norobb.longcut.ui.route.rememberReveal

private val routes = listOf("scenic", "balanced", "direct").map(Fake.ROUTES::getValue)
private val round = Fake.ROUTES.getValue("round")
private val ready = Plan(to = Fake.HITS[0], status = PlanStatus.READY, routes = routes)
private val loop = Plan(roundMin = 60, status = PlanStatus.READY, routes = listOf(round, routes[0].copy(kind = round.kind), routes[1].copy(kind = round.kind)))

/** Like Root: map, drawing up to the reveal, the plan on top. */
@Composable
private fun PlanShot(start: Plan, sunset: Long? = null, expanded: Boolean = false, timeOpen: Boolean = false, avoid: Set<Avoid> = emptySet(), avoidOpen: Boolean = false) {
    val ctx = LocalContext.current
    val files = remember { mapFiles(ctx, Fake.METAS) }
    val map = remember { MapState(listOf(38.8405, 0.1085), 13.6) }
    var plan by remember { mutableStateOf(start) }
    val reveal = rememberReveal(plan)
    Box(Modifier.fillMaxSize()) {
        LongcutMap(
            map, files, Modifier.fillMaxSize(),
            routes = plan.routes.mapIndexed { i, r -> MapRoute(r, i == plan.picked, to = if (i == plan.picked) reveal else Double.MAX_VALUE) },
            marks = plan.route?.let { r -> r.pois.map { Mark(it.at, "poi-${it.kind}", it.name) } + Mark(r.line.last(), "pin", pin = true) }.orEmpty(),
        )
        PlanContent(plan, map, PlanActions(pick = { plan = plan.copy(picked = it) }), if (avoid.isEmpty()) Profile.FOOT else Profile.CAR, sunset, expanded, timeOpen, avoid = avoid, startAvoidOpen = avoidOpen)
    }
}

val routeShots: Shots = mapOf(
    "route-ready" to { PlanShot(ready) },
    "route-details" to { PlanShot(ready, expanded = true) },
    "route-late" to {
        PlanShot(ready.copy(arriveBy = System.currentTimeMillis() / 1000 + 1500, routes = listOf(routes[2].copy(warn = listOf(Warn.LATE, Warn.DARK, Warn.STAIRS)))))
    },
    "route-avoid" to { PlanShot(ready, avoid = setOf(Avoid.TOLL, Avoid.FERRY)) },
    "route-avoid-open" to { PlanShot(ready, avoid = setOf(Avoid.TOLL), avoidOpen = true) },
    "route-time" to { PlanShot(ready, timeOpen = true) },
    "route-loading" to { PlanShot(Plan(to = Fake.HITS[0], status = PlanStatus.LOADING)) },
    "route-toofar" to { PlanShot(Plan(to = Fake.HITS[6], status = PlanStatus.FAILED, err = Err.TOO_FAR)) },
    "route-noloc" to { PlanShot(Plan(to = Fake.HITS[0], status = PlanStatus.FAILED)) },
    "route-round" to { PlanShot(loop, sunset = System.currentTimeMillis() / 1000 + 1800) },
    "route-round-details" to { PlanShot(loop, sunset = System.currentTimeMillis() / 1000 + 1800, expanded = true) },
    "route-round-loading" to { PlanShot(Plan(roundMin = 30, status = PlanStatus.LOADING)) },
)
