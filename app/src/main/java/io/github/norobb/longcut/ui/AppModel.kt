package io.github.norobb.longcut.ui

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.norobb.longcut.data.ReportKind
import io.github.norobb.longcut.data.MapRequest
import io.github.norobb.longcut.data.postMapRequest
import io.github.norobb.longcut.data.postReport
import io.github.norobb.longcut.ui.place.named
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.SharedTrip
import io.github.norobb.longcut.core.RoundReq
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.data.AiAccount
import io.github.norobb.longcut.data.Google
import io.github.norobb.longcut.data.AiSearch
import io.github.norobb.longcut.data.KeyVault
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.data.forgetCrash
import io.github.norobb.longcut.data.lastCrash
import io.github.norobb.longcut.data.fixes
import io.github.norobb.longcut.data.freshFix
import io.github.norobb.longcut.data.mapFiles
import io.github.norobb.longcut.map.MapFiles
import io.github.norobb.longcut.TOMTOM_FILE
import io.github.norobb.longcut.core.Live
import io.github.norobb.longcut.core.Routes
import io.github.norobb.longcut.nav.withTraffic
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.along
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.around
import io.github.norobb.longcut.ui.place.inBox
import io.github.norobb.longcut.ui.place.zoneAt
import java.time.ZoneId
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** So far, in metres, "around here" reaches. */
private const val AROUND_M = 1_200.0

/** Pages above the map. [Home] is the map itself. */
sealed interface Page {
    data object Home : Page
    /**
     * `start` = the starting point is being searched, otherwise the destination; `spot` = the saved place is being
     * set.
     */
    data class Search(val start: Boolean = false, val spot: Spot? = null) : Page
    data object Walks : Page
    data class WalkDetail(val id: Long) : Page
    data object Regions : Page
    data object Settings : Page
    data object Sources : Page
    /** Report a problem; `route` = profile and kind of the route it is about. */
    data class Report(val route: String? = null) : Page
    /** `id` from the region, or just a hit without details. */
    data class Place(val id: String = "", val hit: Hit? = null) : Page
    data object Drive : Page
    /** The saved places, and files of other apps. */
    data object Saved : Page
    data object Keys : Page
    data object Wish : Page
    /** The Easter egg behind the version number. */
    data object Egg : Page
    /** Further out than the map reaches. */
    data object Space : Page
}

enum class PlanStatus { LOCATING, LOADING, READY, FAILED }

enum class LocationAsk { NONE, REQUEST, WAITING, DENIED }

/** One planning: a way to a destination or, with `roundMin`, a round trip. */
data class Plan(
    val to: Hit? = null,
    /** Null = current location. */
    val from: Hit? = null,
    val roundMin: Int? = null,
    /** Desired arrival in Unix seconds. */
    val arriveBy: Long? = null,
    val status: PlanStatus = PlanStatus.LOCATING,
    val routes: List<Route> = emptyList(),
    val picked: Int = 0,
    /** For FAILED; null = no location. */
    val err: Err? = null,
    /** Extra preferences for this planning only, for instance from a wish in words. */
    val likes: Set<Like> = emptySet(),
    /** Round trip: a different number, different suggestions. */
    val seed: Int = 0,
    /** Stops in this order; without a destination the way leads through them back to the start. */
    val via: List<Hit> = emptyList(),
    /** Numbers in [via] that no way leads to. */
    val skipped: List<Int> = emptyList(),
    /** A route received in a link, with the profile it was made for: shown as it is and never recalculated. */
    val received: Profile? = null,
    /** While roads load from the net: 0 to 1, or [Core.COMPUTING] once they are there. */
    val progress: Float? = null,
) {
    val route get() = routes.getOrNull(picked)
}

/** Looking for a stop while guiding, by kind or by words. [found] null once [done]: the way could not be searched. */
data class StopSearch(val kind: Category? = null, val q: String = "", val done: Boolean = false, val found: List<Stop>? = null) {
    /** Those of [found] one has not passed yet, [m] metres from the start of the route. */
    fun ahead(m: Double) = found?.filter { it.m > m }
}

/** As many hits as one can still tell apart on the map. */
private const val MOST_STOPS = 15

class AppModel(app: Application) : AndroidViewModel(app) {
    private val longcut = app as App
    val store = longcut.store
    val core = longcut.core
    val updater = longcut.updater
    val live get() = longcut.live.state
    val cameras get() = longcut.cameras
    suspend fun loadCameras(regions: List<Meta>) = longcut.loadCameras(regions)
    fun updateCameras() = longcut.updateCameras()
    /** The turn one looks at while being guided; null = the next one, as usual. */
    var lookStep by mutableStateOf<Int?>(null)

    /** While it is set, the map shows its hits instead of following; whoever follows again closes it. */
    var stopSearch by mutableStateOf<StopSearch?>(null)
    fun findStops(q: StopSearch) {
        stopSearch = q
        Guide.following.value = false
    }
    /** For the route as it is now. What was found for another one goes at once: its metres count from another start. */
    suspend fun findStops(s: GuideState) {
        val q = stopSearch?.copy(done = false, found = null) ?: return
        stopSearch = q
        val found = longcut.along(s, q.kind?.cats.orEmpty().toList(), q.q, MOST_STOPS)
        stopSearch = q.copy(done = true, found = found)
    }
    fun stopAt(p: Place) {
        Guide.stopAt(getApplication(), p.at)
        closeStops()
    }
    fun closeStops() {
        stopSearch = null
        Guide.following.value = true
    }

    val pages = mutableStateListOf<Page>(Page.Home)
    fun open(p: Page) { if (pages.last() != p) pages += p }
    fun back() { if (pages.size > 1) pages.removeAt(pages.lastIndex) }
    /** Where the home map is asked to go next; the home screen takes it and clears it. */
    var mapTarget by mutableStateOf<LatLon?>(null)
    fun toMap(at: LatLon) {
        closePlan()
        mapPlaces = emptyList()
        category = null
        pages.retainAll { it == Page.Home }
        mapTarget = at
        if (!settings.welcomed) update { it.copy(welcomed = true) }
    }
    /** Search text from a link; the search page takes it over and sets it to null. */
    var searchText by mutableStateOf<String?>(null)

    val google = Google(app, store, viewModelScope)

    private val aiVault = KeyVault(File(app.filesDir, "ai.bin"))
    private val tomtomVault = KeyVault(File(app.filesDir, TOMTOM_FILE))
    /** The one active AI account; null without a key. */
    var ai by mutableStateOf(aiVault.load())
        private set
    var tomtom by mutableStateOf(tomtomVault.loadText())
        private set
    fun saveAi(a: AiAccount?) {
        if (a == null) aiVault.delete() else aiVault.save(a)
        ai = a
        aiJob?.cancel()
        aiFound = null
    }

    /** The last AI search; it outlives the page, so coming back to it costs nothing. */
    var aiFound by mutableStateOf<AiSearch?>(null)
        private set
    private var aiJob: Job? = null
    /** One at a time. The same text keeps its answer; [again] asks a failed one once more. */
    fun askAi(q: String, again: Boolean = false, run: suspend () -> AiSearch) {
        aiFound?.let { if (it.q == q && (it.busy || it.error == null || !again)) return }
        aiJob?.cancel()
        aiFound = AiSearch(q, busy = true)
        aiJob = viewModelScope.launch { aiFound = run() }
    }
    /** Another text ends the running request. */
    fun dropAi(q: String) {
        if (aiFound?.let { it.busy && it.q != q } != true) return
        aiJob?.cancel()
        aiFound = null
    }
    fun saveTomtom(key: String?) { if (key == null) tomtomVault.delete() else tomtomVault.saveText(key); tomtom = key }

    /** The trace of the last crash, and whether to still hint at it on the home screen. */
    val crash = lastCrash(app.filesDir)
    var crashHint by mutableStateOf(crash != null)
    /** Dismissed or sent: not to be offered again after this run. */
    fun crashHandled() {
        forgetCrash(getApplication<App>().filesDir)
        crashHint = false
    }

    /** The last report sent from the app; `ok` is null while it is on its way. */
    data class Sending(val kind: ReportKind, val body: String, val ok: Boolean? = null)
    var sending by mutableStateOf<Sending?>(null)
        private set

    /** One at a time, and it goes on when the page is left. */
    fun sendReport(kind: ReportKind, body: String, withCrash: Boolean) {
        if (sending?.let { it.ok == null } == true) return
        val report = Sending(kind, body)
        sending = report
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { postReport(kind, body) }
            sending = report.copy(ok = ok)
            if (ok && withCrash) crashHandled()
        }
    }

    /** The map request on its way, and the last one that did not arrive. */
    var asking by mutableStateOf<MapRequest?>(null)
        private set
    var askFailed by mutableStateOf<MapRequest?>(null)
        private set

    /** One at a time, and it goes on when the page is left. */
    fun askForMap(r: MapRequest) {
        if (asking != null) return
        asking = r
        askFailed = null
        viewModelScope.launch {
            if (withContext(Dispatchers.IO) { postMapRequest(r) }) store.keepAsked(r.copy(time = System.currentTimeMillis())) else askFailed = r
            asking = null
        }
    }

    val settings get() = store.settings()
    fun update(f: (Settings) -> Settings) = store.save(f(settings))

    /** Null until the regions are read. */
    var regions by mutableStateOf<List<Meta>?>(null)
        private set
    var maps by mutableStateOf<List<MapFiles>>(emptyList())
        private set
    fun reloadRegions() = viewModelScope.launch {
        val r = try { core.reload() } catch (_: CoreError) { emptyList() }
        maps = mapFiles(getApplication(), r)
        regions = r
    }
    /** The map must let go of the old files, whichever page is open. */
    fun updateRegions() = getApplication<App>().run {
        regionLoader.onChange = { reloadRegions() }
        updateRegions()
    }

    /** The place whose building is currently being chosen on the map. */
    var picking by mutableStateOf<Spot?>(null)
    fun pickOnMap(s: Spot) {
        closePlan()
        mapPlaces = emptyList()
        pages.retainAll { it == Page.Home }
        picking = s
    }

    /** Kind selected in the search; persists across the place view and the map. */
    var category by mutableStateOf<Category?>(null)
    var openNow by mutableStateOf(false)
    /** Hits that lie on the map as markers. */
    var mapPlaces by mutableStateOf<List<io.github.norobb.longcut.core.Place>>(emptyList())
    /** Looking for places right on the map, in what it shows; [mapPlaces] are the hits. */
    var browsing by mutableStateOf(false)
        private set
    var finding by mutableStateOf(false)
        private set
    /** The hits have just been put there from a list: the map moves to them once. */
    var fitPlaces by mutableStateOf(false)
    private var looking: Job? = null

    /** Around a point: restaurants first, and the map shows a good kilometre. */
    fun lookAround(at: LatLon) {
        mapTarget = null
        browsing = true
        findIn(category ?: Category.RESTAURANT, at, around(at, AROUND_M), AROUND_M)
        fitPlaces = true
    }
    fun browse() { browsing = true; mapPlaces = emptyList() }

    /** Places of a kind in a box of the map, nearest to [at] first. The last question counts. */
    fun findIn(c: Category, at: LatLon, box: List<Double>, withinM: Double = Double.MAX_VALUE) {
        category = c
        fitPlaces = false
        looking?.cancel()
        finding = true
        looking = viewModelScope.launch {
            mapPlaces = try { inBox(core, c, at, box, openNow, System.currentTimeMillis() / 1000, zone(at), withinM) } catch (_: CoreError) { emptyList() }
            finding = false
        }
    }
    fun closePlaces() {
        looking?.cancel()
        finding = false
        browsing = false
        mapPlaces = emptyList()
        category = null
    }

    /** A point on the map somebody looks at, with what one can do there. */
    var point by mutableStateOf<Hit?>(null)
    fun showPoint(h: Hit) {
        closePlaces()
        pages.retainAll { it == Page.Home }
        point = h
        mapTarget = h.at
    }
    /** Dropped with a long press: at once with its coordinates' name, a moment later with the address. */
    fun drop(at: LatLon) {
        val bare = Hit(getApplication<App>().getString(R.string.map_point), kind = "point", at = at)
        point = bare
        viewModelScope.launch {
            val near = try { core.reverse(at) } catch (_: CoreError) { null }?.named(getApplication<App>().resources) ?: return@launch
            if (point === bare) point = bare.copy(name = near.name, area = near.area)
        }
    }
    fun parkedHit(): Hit? = store.parked()?.let { Hit(getApplication<App>().getString(R.string.park_title), it.name, "point", it.at) }
    /** The parked car, or where one stands, to park it there. */
    fun parking() { parkedHit()?.let(::showPoint) ?: here?.let { drop(it.at) } }

    /** Time zone at the point `at`; without a matching region the device's zone applies. */
    fun zone(at: LatLon): ZoneId = regions.orEmpty().zoneAt(at)

    /** A received trip that waits for the answer whether it may replace the running guidance. */
    var incoming by mutableStateOf<SharedTrip?>(null)
    var linkBroken by mutableStateOf(false)

    fun openLink(code: String) {
        viewModelScope.launch {
            val trip = try { core.openShare(code) } catch (_: CoreError) { linkBroken = true; return@launch }
            if (Guide.state.value != null) incoming = trip else show(trip)
        }
    }

    /** The received trip on the plan page, in place of whatever was there. */
    fun show(trip: SharedTrip) {
        planning?.cancel()
        draftStart = null
        Guide.finished.value = null
        picking = null
        mapPlaces = emptyList()
        category = null
        pages.retainAll { it == Page.Home }
        val name = trip.title.ifBlank { getApplication<App>().getString(R.string.share_generic_name) }
        // A round trip without a name stays one: it has no destination.
        val to = Hit(name, kind = "point", at = trip.route.line.last()).takeUnless { trip.title.isBlank() && trip.route.kind == Kind.ROUND }
        plan = Plan(to = to, status = PlanStatus.READY, routes = listOf(trip.route), received = trip.profile)
    }

    var here by mutableStateOf<Fix?>(null)
        private set
    private var locating: Job? = null
    /** Only while the app is visible; during guidance the service delivers. */
    fun locate(on: Boolean) {
        locating?.cancel()
        locating = if (on) viewModelScope.launch { fixes(getApplication(), 1_000).collect { here = it } } else null
    }

    var draftStart by mutableStateOf<Hit?>(null)
        private set
    val searchOrigin get() = draftStart?.at ?: plan?.from?.at ?: here?.at
    var plan by mutableStateOf<Plan?>(null)
        private set
    /** The route whose stretches to push are highlighted; a new route is a new object, so this lapses by itself. */
    var pushShown by mutableStateOf<Route?>(null)
    private var planning: Job? = null

    fun placeWorthy(h: Hit) = h.id != null || h.kind !in setOf("address", "street", "point", "coordinate") || !settings.onlineMap && regions?.none { it.contains(h.at) } == true
    fun show(h: Hit) {
        if (draftStart != null || plan != null || !placeWorthy(h)) return goTo(h)
        remember(h)
        open(Page.Place(h.id.orEmpty(), h))
    }

    /** IDs are only valid until the next map package, so the history stores none. */
    private fun remember(hit: Hit) { store.remember(hit.copy(id = null)) }
    fun goTo(hit: Hit) {
        if (hit.at != store.parked()?.at) remember(hit)
        point = null
        browsing = false
        mapPlaces = emptyList()
        category = null
        pages.retainAll { it == Page.Home }
        compute(Plan(from = draftStart ?: plan?.from, to = hit))
    }
    /** Destination by long press: name from the surroundings, otherwise just the point. */
    fun goTo(at: LatLon) {
        viewModelScope.launch {
            val near = try { core.reverse(at) } catch (_: CoreError) { null }
            goTo((near?.named(getApplication<App>().resources) ?: Hit(getApplication<App>().getString(R.string.map_point), kind = "point", at = at)).copy(at = at))
        }
    }
    fun roundTrip(min: Int, likes: Set<Like> = emptySet()) = compute(Plan(from = draftStart, roundMin = min, likes = likes))
    /** A confirmed wish: destination, optionally with duration, stops and preferences for this planning only. */
    fun goTo(hit: Hit, minutes: Int?, likes: Set<Like>, via: List<Hit> = emptyList()) {
        store.remember(hit.copy(id = null))
        pages.retainAll { it == Page.Home }
        compute(Plan(from = draftStart ?: plan?.from, to = hit, arriveBy = arrival(minutes), likes = likes, via = via))
    }
    /** A wish without a destination: through the stops back to the start. */
    fun tour(via: List<Hit>, minutes: Int?, likes: Set<Like>) = compute(Plan(from = draftStart, arriveBy = arrival(minutes), likes = likes, via = via))
    private fun arrival(minutes: Int?) = minutes?.let { System.currentTimeMillis() / 1000 + it * 60L }
    fun otherRounds() { plan?.let { compute(it.copy(seed = it.seed + 1)) } }
    /** Another duration keeps the start and what was chosen for this trip. */
    fun roundFor(min: Int) { plan?.let { compute(it.copy(roundMin = min, seed = 0)) } ?: roundTrip(min) }
    fun likeForTrip(like: Like) { plan?.let { compute(it.copy(likes = if (like in it.likes) it.likes - like else it.likes + like, seed = 0)) } }
    /** A wish about the planned way: what it adds counts for this trip; new stops replace the old ones. */
    fun wishWay(likes: Set<Like>, via: List<Hit>, minutes: Int?, profile: Profile?) {
        val p = plan ?: return
        profile?.let { new -> update { it.copy(profile = new) } }
        compute(
            if (p.roundMin != null) p.copy(likes = p.likes + likes, roundMin = minutes ?: p.roundMin, seed = 0)
            else p.copy(likes = p.likes + likes, via = via.ifEmpty { p.via }, arriveBy = arrival(minutes) ?: p.arriveBy),
        )
    }
    fun dropVia(i: Int) { plan?.let { p -> compute(p.copy(via = p.via.filterIndexed { n, _ -> n != i })) } }
    fun startFrom(hit: Hit?) {
        pages.retainAll { it == Page.Home }
        plan?.let { return compute(it.copy(from = hit)) }
        draftStart = hit
        if (hit != null && settings.onlineMap && regions.orEmpty().none { it.contains(hit.at) }) {
            viewModelScope.launch { core.warm(hit.at) }
        }
        open(Page.Search())
    }
    fun arriveBy(unix: Long?) { plan?.let { compute(it.copy(arriveBy = unix)) } }
    fun retry() { plan?.let { compute(it) } }
    fun pick(i: Int) { plan = plan?.copy(picked = i) }
    fun toggleAvoid(a: Avoid) { update { it.copy(avoid = if (a in it.avoid) it.avoid - a else it.avoid + a) }; retry() }
    fun closePlan() {
        planning?.cancel()
        plan = null
        viewModelScope.launch { longcut.core.release() }
    }

    private fun compute(p: Plan) {
        draftStart = null
        planning?.cancel()
        plan = p.copy(status = PlanStatus.LOCATING, routes = emptyList(), picked = 0, err = null, skipped = emptyList(), progress = null)
        planning = viewModelScope.launch {
            try {
                val from = p.from?.at ?: position() ?: run { plan = p.copy(status = PlanStatus.FAILED, err = null); return@launch }
                plan = plan?.copy(status = PlanStatus.LOADING)
                val now = System.currentTimeMillis() / 1000
                val s = settings.let { it.copy(likes = it.likes + p.likes) }
                val country = p.from?.countryCode ?: p.to?.countryCode.orEmpty()
                val shares = MutableStateFlow<Float?>(null)
                val ask: suspend (List<Live>) -> Routes = { live ->
                    if (p.roundMin != null) core.round(RoundReq(from, s.profile, s.taste, now, p.roundMin * 60.0, p.seed, live, s.avoiding(s.profile)), s.onlineMap, country) { shares.value = it }
                    else core.route(RouteReq(from, p.to?.at ?: from, s.profile, s.taste, now, p.arriveBy?.let { (it - now).toDouble().coerceAtLeast(0.0) }, via = p.via.map { it.at }, live = live, avoid = s.avoiding(s.profile)), s.onlineMap, country) { shares.value = it }
                }
                val bar = launch { shares.collect { share -> if (share != null) plan = plan?.copy(progress = share) } }
                val r = try { ask(emptyList()) } finally { bar.cancel() }
                plan = if (r.routes.isEmpty()) p.copy(status = PlanStatus.FAILED, err = Err.NO_ROUTE)
                else p.copy(status = PlanStatus.READY, routes = r.routes, picked = 0, err = null, skipped = r.skippedVia)
                getApplication<App>().withTraffic(s.profile, r.routes) { ask(it).routes }?.let { better ->
                    plan = plan?.let { it.copy(routes = better, picked = it.picked.coerceAtMost(better.lastIndex)) }
                }
            } catch (e: CoreError) {
                plan = p.copy(status = PlanStatus.FAILED, err = e.err)
            }
        }
    }

    private suspend fun position(): LatLon? {
        // With location disabled the flow never emits. Offer manual start immediately.
        if (!canLocate(getApplication())) return null
        return here?.takeIf { SystemClock.elapsedRealtime() - it.elapsedMs < 120_000 }?.at
            ?: freshFix(getApplication(), 12_000)?.also { here = it }?.at
    }

    /** Guidance needs the precise location; [Root] asks for it and says when it is missing. */
    var locationAsk by mutableStateOf(LocationAsk.NONE)

    fun start() {
        val p = plan ?: return
        val r = p.route ?: return
        if (!canLocate(getApplication())) {
            locationAsk = LocationAsk.REQUEST
            return
        }
        val via = p.via.filterIndexed { i, _ -> i !in p.skipped }.map { it.at }
        Guide.start(getApplication(), Session(r, p.received ?: settings.profile, p.to, null, System.currentTimeMillis(), via = via, shared = p.received != null, likes = p.likes))
        closePlan()
    }

    init { reloadRegions() }
}
