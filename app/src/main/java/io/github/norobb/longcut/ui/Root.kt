package io.github.norobb.longcut.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.map.centroid
import io.github.norobb.longcut.ui.home.PickOverlay
import io.github.norobb.longcut.data.INSTALLED
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.map.MapRoute
import io.github.norobb.longcut.map.Position
import io.github.norobb.longcut.map.Traffic
import io.github.norobb.longcut.map.drawnFrom
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.nav.mark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.norobb.longcut.ui.spots.PointOverlay
import io.github.norobb.longcut.ui.spots.SavedPage
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.map.LongcutMap
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.ui.guide.GuideOverlay
import io.github.norobb.longcut.ui.home.HomeOverlay
import io.github.norobb.longcut.ui.place.PlacePage
import io.github.norobb.longcut.ui.place.PlacesOverlay
import io.github.norobb.longcut.ui.place.placeMark
import io.github.norobb.longcut.ui.place.stopMark
import io.github.norobb.longcut.ui.regions.RegionsPage
import io.github.norobb.longcut.ui.route.PlanOverlay
import io.github.norobb.longcut.ui.route.rememberReveal
import io.github.norobb.longcut.ui.search.SearchPage
import io.github.norobb.longcut.nav.allowedCameras
import io.github.norobb.longcut.nav.countriesAt
import io.github.norobb.longcut.nav.mapCameras
import io.github.norobb.longcut.nav.mapTraffic
import io.github.norobb.longcut.ui.settings.DrivePage
import io.github.norobb.longcut.ui.settings.ReportPage
import io.github.norobb.longcut.ui.settings.SettingsPage
import io.github.norobb.longcut.ui.settings.SourcesPage
import io.github.norobb.longcut.ui.space.EggPage
import io.github.norobb.longcut.ui.space.SpacePage
import io.github.norobb.longcut.ui.walk.ArriveOverlay
import io.github.norobb.longcut.ui.walk.WalkPage
import io.github.norobb.longcut.ui.walk.WalksPage
import io.github.norobb.longcut.ui.welcome.KeysPage
import io.github.norobb.longcut.ui.welcome.WelcomePage
import io.github.norobb.longcut.ui.welcome.WishPage

private enum class Mode { BROWSE, PICK, PLAN, GUIDE, ARRIVED }

/** Map at the bottom, above it the controls for the current situation and, if needed, a whole page. */
@Composable
fun Root(m: AppModel) {
    if (!m.settings.welcomed) return WelcomePage(m)
    val map = remember { MapState(m.draftStart?.at ?: listOf(30.0, 0.0), if (m.draftStart == null) 1.5 else 14.0) }
    val guide by Guide.state.collectAsState()
    val finished by Guide.finished.collectAsState()
    val plan = m.plan
    val live by m.live.collectAsState()
    val mode = when {
        guide != null -> Mode.GUIDE
        finished != null -> Mode.ARRIVED
        plan != null -> Mode.PLAN
        m.picking != null -> Mode.PICK
        else -> Mode.BROWSE
    }
    // NavDisplay keeps a page's content; without State it would always see the old situation.
    val shownMode by rememberUpdatedState(mode)
    val reveal = rememberReveal(plan)
    val shown = guide?.session?.route ?: finished?.route ?: plan?.route
    val to = guide?.session?.to ?: plan?.to

    val places = if (mode == Mode.BROWSE) m.mapPlaces else emptyList()
    val stops = m.stopSearch?.takeIf { mode == Mode.GUIDE }?.ahead(guide?.view?.state?.m ?: 0.0).orEmpty()
    val res = LocalResources.current
    // One's own places and the parked car; during guidance only the car, which one may be walking to.
    val own = when (mode) {
        Mode.BROWSE -> m.store.favourites().map { Mark(it.at, "saved", it.name) }
        else -> emptyList()
    } + listOfNotNull(m.store.parked()?.takeIf { mode == Mode.BROWSE || mode == Mode.GUIDE || mode == Mode.PLAN }?.let { Mark(it.at, "parked") })
    val point = m.point?.takeIf { mode == Mode.BROWSE }
    // The turn one looks at ahead of time.
    val look = guide?.let { m.lookStep }?.let { shown?.steps?.getOrNull(it) }?.let { s -> shown?.line?.getOrNull(s.i) }
    // The choice on the map: centre and outline of the tapped building.
    var choice by remember(m.picking) { mutableStateOf<Pair<LatLon, List<LatLon>>?>(null) }

    // Aerial images are dark: the status bar icons over them must be light. Space, on top of home, sets its own.
    val imagery = m.settings.satellite && m.pages.last().let { it == Page.Home || it == Page.Space } &&
        (mode == Mode.BROWSE || mode == Mode.PICK || mode == Mode.GUIDE)
    val view = LocalView.current
    val dark = Sign.dark
    DisposableEffect(view, imagery, dark) {
        (view.context as? Activity)?.let { WindowCompat.getInsetsController(it.window, view).isAppearanceLightStatusBars = !imagery && !dark }
        onDispose {}
    }

    AskLocation(m)
    TripDialogs(m)
    // Here and not in the settings: the app opens on the map if the system ended it behind Google's window.
    val googleWindow = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { m.google.answer(it.data) }
    LaunchedEffect(Unit) {
        // The CI channel also installs releases; without this a CI build would then fall back to "Release".
        if (INSTALLED.run > 0 && m.settings.ci == null) m.update { it.copy(ci = true) }
        m.updater.check(manual = false, m.settings)
        m.updateRegions()
    }
    LaunchedEffect(m.regions, m.settings.cameraList) {
        val regions = m.regions ?: return@LaunchedEffect
        m.loadCameras(regions)
        // The map does not wait for the list from the net.
        if (withContext(Dispatchers.IO) { m.updateCameras() }) m.loadCameras(regions)
    }
    val known by m.cameras.collectAsState()
    val at = guide?.view?.at ?: m.here?.at
    val cameras = remember(known, at?.let { countriesAt(known.first, it) }, m.settings.cameraWarn, guide?.session?.profile ?: m.settings.profile) {
        if (at == null || (guide?.session?.profile ?: m.settings.profile) != Profile.CAR) emptyList()
        else allowedCameras(known.second, known.first, at, m.settings::warnsAt).mapCameras()
    }
    // The settings page shows the dialog itself; two would lie on top of each other.
    if (mode == Mode.BROWSE && m.pages.last() != Page.Settings) UpdateDialog(m.updater)

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        LongcutMap(
            map, m.maps, Modifier.fillMaxSize(),
            routes = when (mode) {
                Mode.GUIDE -> listOfNotNull(guide?.offer?.route?.let { MapRoute(it, false) }, MapRoute(shown!!, true, from = drawnFrom(guide?.view?.state?.m ?: 0.0, shown.lenM)))
                Mode.ARRIVED -> listOf(MapRoute(shown!!, true))
                Mode.PLAN -> plan!!.routes.mapIndexed { i, r -> MapRoute(r, i == plan.picked, to = if (i == plan.picked) reveal else Double.MAX_VALUE, push = r === m.pushShown) }
                Mode.BROWSE, Mode.PICK -> emptyList()
            },
            marks = remember(shown, to, places, choice, plan?.via, own, point, look, guide?.session?.via, plan?.from, m.draftStart, stops, res) {
                shown?.pois.orEmpty().map { Mark(it.at, "poi-${it.kind}", it.name) } + own.filter { o -> o.at != to?.at && o.at != point?.at || o.icon == "parked" } +
                    listOfNotNull((to?.at ?: choice?.first ?: point?.at)?.let { Mark(it, "pin", pin = true) }, look?.let { Mark(it, "look") }) + guide?.session?.via.orEmpty().map { Mark(it, "stop") } +
                    listOfNotNull((plan?.from ?: m.draftStart)?.let { Mark(it.at, "start") }) + places.map(::placeMark) + plan?.via.orEmpty().map { Mark(it.at, "poi-attraction", it.name) } + stops.map(res::stopMark)
            },
            onMark = { icon, at ->
                // The tile's coordinates are rounded: the place is the one next to the tap.
                if (mode == Mode.GUIDE) return@LongcutMap stops.minByOrNull { meters(it.place.at, at) }?.takeIf { meters(it.place.at, at) < 30 }?.let { m.stopAt(it.place) } != null
                val own = (m.store.favourites() + listOfNotNull(m.parkedHit())).minByOrNull { meters(it.at, at) }?.takeIf { meters(it.at, at) < 30 }
                if (mode == Mode.BROWSE && (icon == "saved" || icon == "parked") && own != null) { m.point = own; true } else false
            },
            onLongPress = { if (mode == Mode.BROWSE) { if (m.browsing || m.mapPlaces.isNotEmpty()) m.lookAround(it) else m.drop(it) } else if (mode == Mode.PLAN) m.goTo(it) else if (mode == Mode.PICK) choice = it to emptyList() },
            satellite = m.settings.satellite,
            vehicle = m.settings.vehicle, vehicleColour = m.settings.vehicleColour,
            // No building hit, for instance on the aerial image: then the tapped point counts.
            onPick = if (mode == Mode.PICK) ({ at, ring -> choice = (ring?.let(::centroid) ?: at) to ring.orEmpty() }) else null,
            picked = choice?.second.orEmpty(),
            onSpace = { if (mode == Mode.BROWSE && m.pages.size == 1) m.open(Page.Space) },
            onlineMap = m.settings.onlineMap, traffic = if (guide != null) guide!!.mapTraffic() else if (mode == Mode.PLAN && m.settings.liveTraffic && m.settings.profile == Profile.CAR) live.events.map { Traffic(it.line, it.mark) } else emptyList(), cameras = cameras,
            onMoved = { Guide.following.value = false },
        )
        Position(map, guide, m.here)
        NavDisplay(m.pages, onBack = m::back, entryProvider = { page ->
            NavEntry(page) {
                when (page) {
                    Page.Home -> AnimatedContent(shownMode, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "Lage") {
                        when (it) {
                            Mode.BROWSE -> when {
                                m.browsing || m.mapPlaces.isNotEmpty() -> PlacesOverlay(m, map)
                                m.point != null -> m.point?.let { p -> PointOverlay(m, map, p) }
                                else -> HomeOverlay(m, map)
                            }
                            Mode.PICK -> m.picking?.let { s -> PickOverlay(m, map, s, choice?.first) }
                            Mode.PLAN -> PlanOverlay(m, map)
                            Mode.GUIDE -> GuideOverlay(m, map)
                            Mode.ARRIVED -> ArriveOverlay(m, map)
                        }
                    }
                    is Page.Search -> SearchPage(m, page.start, page.spot, remember { map.center })
                    Page.Walks -> WalksPage(m)
                    is Page.WalkDetail -> WalkPage(m, page.id)
                    Page.Regions -> RegionsPage(m)
                    Page.Settings -> SettingsPage(m) {
                        // After a turn of the screen there is nothing left to open the window from.
                        try { googleWindow.launch(IntentSenderRequest.Builder(it.intentSender).build()) } catch (_: IllegalStateException) {}
                    }
                    Page.Sources -> SourcesPage(m)
                    is Page.Report -> ReportPage(m, page.route)
                    is Page.Place -> PlacePage(m, page.id, page.hit)
                    Page.Drive -> DrivePage(m)
                    Page.Saved -> SavedPage(m)
                    Page.Keys -> KeysPage(m, m::back)
                    Page.Wish -> WishPage(m)
                    Page.Egg -> EggPage(m::back)
                    Page.Space -> SpacePage(remember { map.center ?: listOf(0.0, 0.0) }, m::back)
                }
            }
        })
    }
}

/** A link that cannot be read, and the question before a received trip ends the running one. */
@Composable
private fun TripDialogs(m: AppModel) {
    val ctx = LocalContext.current
    if (m.linkBroken) AlertDialog(
        onDismissRequest = { m.linkBroken = false },
        text = { Text(stringResource(R.string.link_broken)) },
        confirmButton = { TextButton({ m.linkBroken = false }) { Text(stringResource(R.string.close)) } },
    )
    val trip = m.incoming ?: return
    AlertDialog(
        onDismissRequest = { m.incoming = null },
        text = { Text(stringResource(R.string.link_replace)) },
        confirmButton = { TextButton({ m.incoming = null; Guide.stop(ctx); m.show(trip) }) { Text(stringResource(R.string.link_replace_yes)) } },
        dismissButton = { TextButton({ m.incoming = null }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Before the first guidance: ask for the precise location and, if it is missing, say why nothing starts. */
@Composable
private fun AskLocation(m: AppModel) {
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (canLocate(ctx)) {
            m.locationAsk = LocationAsk.NONE
            m.locate(true)
            m.start()
        } else m.locationAsk = LocationAsk.DENIED
    }
    LaunchedEffect(m.locationAsk) {
        if (m.locationAsk == LocationAsk.REQUEST) {
            m.locationAsk = LocationAsk.WAITING
            ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    if (m.locationAsk != LocationAsk.DENIED) return
    AlertDialog(
        onDismissRequest = { m.locationAsk = LocationAsk.NONE },
        text = { Text(stringResource(R.string.guide_needs_location)) },
        confirmButton = {
            TextButton(onClick = {
                m.locationAsk = LocationAsk.NONE
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
            }) { Text(stringResource(R.string.home_app_settings)) }
        },
        dismissButton = { TextButton(onClick = { m.locationAsk = LocationAsk.NONE }) { Text(stringResource(R.string.cancel)) } },
    )
}
