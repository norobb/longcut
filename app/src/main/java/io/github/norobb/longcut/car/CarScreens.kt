package io.github.norobb.longcut.car

import android.Manifest
import android.os.Build
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import io.github.norobb.longcut.data.Suggestion
import io.github.norobb.longcut.data.suggestions
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.ui.placeIcon
import java.time.DayOfWeek
import java.time.LocalDateTime
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.norobb.longcut.ui.place.named
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.place
import io.github.norobb.longcut.ui.ahead
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.search.Web
import io.github.norobb.longcut.ui.search.icon
import io.github.norobb.longcut.ui.search.label
import io.github.norobb.longcut.ui.search.matchFavourites
import io.github.norobb.longcut.ui.search.matchSpots
import io.github.norobb.longcut.ui.search.ranked
import io.github.norobb.longcut.ui.search.words
import io.github.norobb.longcut.ui.text
import io.github.norobb.longcut.widget.ROUND_MINUTES
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val CarContext.app get() = applicationContext as App

internal fun CarContext.icon(res: Int, tint: CarColor? = null) =
    CarIcon.Builder(IconCompat.createWithResource(this, res)).apply { tint?.let(::setTint) }.build()

internal fun row(title: String, onClick: () -> Unit) = Row.Builder().setTitle(title).setOnClickListener(onClick)

/** What the host shows at once; hosts before API 2 cannot say. */
internal val CarContext.listLimit
    get() = if (carAppApiLevel >= 2) getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST) else 6

/** A list, from API 7 over the map; older hosts get the list alone. */
internal fun CarContext.mapList(title: String?, back: Action, actions: ActionStrip? = null, fill: ListTemplate.Builder.() -> Unit): Template {
    val list = ListTemplate.Builder().apply(fill)
    if (carAppApiLevel < 7) {
        title?.let(list::setTitle)
        list.setHeaderAction(back)
        actions?.let(list::setActionStrip)
        return list.build()
    }
    list.setHeader(Header.Builder().setStartHeaderAction(back).apply { title?.let(::setTitle) }.build())
    val map = MapWithContentTemplate.Builder().setContentTemplate(list.build())
        .setMapController(MapController.Builder().setMapActionStrip(mapButtons(this)).build())
    actions?.let(map::setActionStrip)
    return map.build()
}

/** Without location nothing works; the dialog opens on the phone. */
private fun Screen.permission(granted: () -> Unit = {}): Template =
    MessageTemplate.Builder("${carContext.getString(R.string.home_ask)} ${carContext.getString(R.string.car_phone_safe)}")
        .setHeaderAction(Action.APP_ICON)
        .addAction(
            Action.Builder().setTitle(carContext.getString(R.string.home_allow)).setOnClickListener(
                // The dialog appears on the phone, so only while standing still.
                ParkedOnlyOnClickListener.create {
                    // Android ignores a request for the precise location alone. Notifications carry the turns.
                    val wanted = listOfNotNull(
                        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
                        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
                    )
                    carContext.requestPermissions(wanted) { _, _ ->
                        if (canLocate(carContext)) {
                            granted()
                            // The map started without the position; this sets it going.
                            carCentre.tryEmit(Unit)
                        }
                        invalidate()
                    }
                },
            ).build(),
        ).build()

internal fun CarContext.button(icon: Int, onClick: () -> Unit) = Action.Builder().setIcon(icon(icon)).setOnClickListener(onClick).build()

/**
 * Start: the whole screen is map. Destinations, search and settings are one tap away in the strip instead of a list
 * that covers half of it from the beginning.
 */
class CarHomeScreen(ctx: CarContext, private val trips: CarTrips) : Screen(ctx) {
    private var noRegion = false

    init {
        // A region may have been loaded on the phone meanwhile.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = check()
        })
    }

    private fun check() {
        lifecycleScope.launch {
            val none = !trips.hasRegion()
            if (none != noRegion) {
                noRegion = none
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        carPreview.value = emptyList()
        carPlaces.value = emptyList()
        if (!canLocate(carContext)) return permission()
        if (noRegion) return MessageTemplate.Builder("${carContext.getString(R.string.home_no_region)} ${carContext.getString(R.string.car_phone_safe)}")
            .setHeaderAction(Action.APP_ICON)
            .addAction(Action.Builder().setTitle(carContext.getString(R.string.retry)).setOnClickListener { check() }.build())
            .build()
        val strip = ActionStrip.Builder()
            .addAction(carContext.button(R.drawable.ic_search) { screenManager.push(CarSearchScreen(carContext, trips)) })
            .addAction(carContext.button(R.drawable.ic_place) { screenManager.push(CarPlacesScreen(carContext, trips)) })
            .addAction(carContext.button(R.drawable.ic_fuel) { screenManager.push(CarKindsScreen(carContext, trips)) })
            .addAction(carContext.button(R.drawable.ic_settings) { screenManager.push(CarSettingsScreen(carContext)) })
            .build()
        return NavigationTemplate.Builder().setActionStrip(strip).setMapActionStrip(mapButtons(carContext, centre = true)).build()
    }
}

/** Where to: likely destinations first, then the other saved places, the last ones and round trips. */
class CarPlacesScreen(ctx: CarContext, private val trips: CarTrips) : Screen(ctx) {
    override fun onGetTemplate(): Template = carContext.mapList(null, Action.BACK) {
        val limit = (carContext.listLimit - ROUND_MINUTES.size).coerceAtLeast(1)
        val all = carContext.suggested(limit)
        // The car shows only a few rows; round trips always stay in.
        val likely = all.take(2)
        if (likely.isNotEmpty()) section(R.string.car_suggested, likely.map(::place))
        if (all.size > 2) section(R.string.car_saved, all.drop(2).map(::place))
        section(
            R.string.home_round,
            ROUND_MINUTES.map { min -> row(carContext.getString(R.string.home_minutes, min)) { screenManager.push(CarRouteScreen(carContext, trips, null, min)) }.build() },
        )
    }

    private fun ListTemplate.Builder.section(@StringRes header: Int, rows: List<Row>) {
        val items = ItemList.Builder().apply { rows.forEach(::addItem) }.build()
        addSectionedList(SectionedItemList.create(items, carContext.getString(header)))
    }

    private fun place(s: Suggestion) = carContext.placeRow(s) { screenManager.push(CarRouteScreen(carContext, trips, it)) }
}

/** What the lists and the empty search offer, from what is kept on the phone. */
internal fun CarContext.suggested(limit: Int): List<Suggestion> {
    val now = LocalDateTime.now()
    return suggestions(
        app.store.spots(), app.store.favourites(), app.store.recents(), carHere?.at, now.hour,
        now.dayOfWeek in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), limit,
    )
}

/** Name, area and how far it is. */
internal fun CarContext.placeRow(s: Suggestion, extra: String? = null, go: (Hit) -> Unit): Row {
    val hit = s.hit.named(resources)
    val far = carHere?.let { resources.distance(meters(it.at, hit.at)) }
    val saved = app.store.favourites().any { it.at == hit.at }
    val where = listOfNotNull(far, hit.area.ifBlank { null }).joinToString(", ")
    return row(s.spot?.let { getString(it.label) } ?: hit.name) { go(hit) }
        .setImage(icon(s.spot?.icon ?: if (saved) R.drawable.ic_place else placeIcon(hit.kind), CarColor.DEFAULT))
        // At most two lines below the name, or the host refuses the whole list.
        .apply { (listOfNotNull(if (s.spot != null) hit.name else null, where.ifBlank { null }, extra)).take(2).forEach(::addText) }.build()
}

class CarSearchScreen(ctx: CarContext, private val trips: CarTrips, private val start: String = "") : Screen(ctx) {
    private var query = start
    private var hits = emptyList<Hit>()
    private var web = Web("")
    private var message = R.string.search_none
    /** The list on the screen belongs to an older text. */
    private var busy = false
    private var searching: Job? = null

    init { if (query.isNotBlank()) search(query, 0) }

    private fun search(text: String, wait: Long) {
        query = text
        searching?.cancel()
        if (text.isBlank()) {
            hits = emptyList()
            web = Web("")
            busy = false
            return invalidate()
        }
        busy = true
        searching = lifecycleScope.launch {
            delay(wait)
            val found = try {
                message = R.string.search_none
                trips.search(text, null)
            } catch (e: CoreError) {
                message = e.err.text
                emptyList()
            }
            hits = found
            web = Web(text)
            // Without anything of one's own the web still may know it: then "nothing found" would come too early.
            busy = found.isEmpty()
            if (!busy) invalidate()
            web = trips.online(text, found)
            busy = false
            if (found.isEmpty() || web.hits.isNotEmpty() || web.failed) invalidate()
        }
    }

    /** While guiding to where a stop can be added, words are looked for on the way first. */
    private val along get() = Guide.state.value?.session?.swappable == true

    private fun searchAlong() = screenManager.push(CarStopsScreen(carContext, trips, null, query.trim()))

    override fun onGetTemplate(): Template {
        carPlaces.value = emptyList()
        val b = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) { if (searchText != query) search(searchText, 300) }
            // Dictated or confirmed: now, even where the same text is still waiting for typing to rest.
            override fun onSearchSubmitted(searchText: String) {
                if (searchText != query || busy) search(searchText, 0)
                if (along && searchText.isNotBlank()) searchAlong()
            }
        }).setHeaderAction(Action.BACK).setShowKeyboardByDefault(start.isBlank()).setSearchHint(carContext.getString(R.string.search_hint)).setInitialSearchText(query)
        // A loading template in between makes hosts take the keyboard away while one types. So the old list stays,
        // and only a screen that has nothing at all to show waits.
        if (busy && hits.isEmpty() && web.hits.isEmpty() && start.isNotBlank() && query == start) return b.setLoading(true).build()
        val spots = carContext.app.store.spots()
        val favourites = carContext.app.store.favourites()
        // Empty field: likely destinations. Typed: "home" or an own name finds the saved place, then the hits in the phone's order.
        val found: List<Pair<Suggestion, String?>> = if (query.isBlank()) carContext.suggested(carContext.listLimit).map { it to null } else {
            val names = Spot.entries.associateWith { carContext.getString(it.label) + " " + carContext.getString(it.words) }
            matchSpots(query, names).mapNotNull { s -> spots[s]?.let { Suggestion(it, s) to null } } +
                matchFavourites(query, favourites).map { Suggestion(it) to null } + ranked(query, hits, web).map { (hit, source) -> Suggestion(hit) to source?.title }
        }
        val list = ItemList.Builder()
        // Without the web the list may lack the very place: say so instead of "nothing found".
        val failed = web.failed && !busy
        val note = carContext.getString(if (busy) R.string.search_online_asking else if (failed) R.string.search_online_failed else message)
        if (query.isNotBlank()) list.setNoItemsMessage(note)
        val onWay = along && query.isNotBlank()
        if (onWay) list.addItem(row(carContext.getString(R.string.stop_search), ::searchAlong).addText(query.trim()).setImage(carContext.icon(R.drawable.ic_route, CarColor.DEFAULT)).setBrowsable(true).build())
        val shown = found.distinctBy { it.first.hit.at }.take(carContext.listLimit - (if (failed) 1 else 0) - if (onWay) 1 else 0)
        shown.forEach { (s, source) ->
            list.addItem(
                carContext.placeRow(s, source) { screenManager.push(CarRouteScreen(carContext, trips, it)) },
            )
        }
        // The host shows its message only for a list without any row.
        if (if (shown.isEmpty()) onWay else failed) list.addItem(Row.Builder().setTitle(note).build())
        return b.setItemList(list.build()).build()
    }
}

/** Route choice to [to], without a destination round trips of [roundMin] minutes. */
class CarRouteScreen(ctx: CarContext, private val trips: CarTrips, private val to: Hit?, private val roundMin: Int? = null) : Screen(ctx) {
    private var routes: List<Route>? = null
    /** [to] as a stop of the running trip. */
    private var stop: Stop? = null
    private var failed: Int? = null

    init { if (canLocate(ctx)) load() }

    private fun load() {
        routes = null
        failed = null
        lifecycleScope.launch {
            var from: LatLon? = null
            try {
                coroutineScope {
                    val guide = Guide.state.value?.takeIf { it.session.swappable }
                    val detour = async { if (guide == null || to == null) null else trips.detours(guide, listOf(to.place())).firstOrNull() }
                    from = trips.here()
                    if (from == null) failed = R.string.route_no_location
                    else routes = trips.routes(from!!, to, roundMin).sortedBy { it.kind }
                        .also { if (it.isEmpty()) failed = if (to == null) R.string.route_err_round else R.string.err_no_route }
                    stop = detour.await()
                }
            } catch (e: CoreError) {
                failed = e.err.text
            }
            invalidate()
            // The sources may take seconds, so the first routes are on the screen by now.
            val first = routes?.takeIf { failed == null } ?: return@launch
            trips.withTraffic(from!!, to, roundMin, first)?.let { better ->
                routes = better.sortedBy { it.kind }
                invalidate()
            }
        }
    }

    private val title get() = to?.name ?: carContext.getString(R.string.route_round_title)

    override fun onGetTemplate(): Template {
        // A "navigate to" from outside can land here before the phone app was ever opened.
        if (!canLocate(carContext)) return permission { load() }
        carPreview.value = routes.orEmpty()
        failed?.let {
            return MessageTemplate.Builder(carContext.getString(it)).setTitle(title).setHeaderAction(Action.BACK)
                .addAction(
                    // Outside the regions trying again helps only with roads from the web. The phone offers the same.
                    if (it == R.string.err_outside && !carContext.app.store.settings().onlineMap) Action.Builder().setTitle(carContext.getString(R.string.live_map)).setOnClickListener {
                        val store = carContext.app.store
                        store.save(store.settings().copy(onlineMap = true))
                        load()
                        invalidate()
                    }.build()
                    else Action.Builder().setTitle(carContext.getString(R.string.retry)).setOnClickListener { load(); invalidate() }.build(),
                )
                .build()
        }
        val found = routes ?: return carContext.mapList(title, Action.BACK) { setLoading(true) }
        val base = (found.firstOrNull { it.kind == Kind.DIRECT } ?: found.minBy { it.durS }).durS
        val res = carContext.resources
        val list = ItemList.Builder()
        val running = Guide.state.value
        if (to != null && running?.session?.swappable == true) list.addItem(
            row(res.getString(R.string.car_add_stop)) {
                remember(to)
                Guide.stopAt(carContext, to.at)
                carContext.toGuidance()
            }.setImage(carContext.icon(R.drawable.ic_route, CarColor.DEFAULT)).apply {
                stop?.let { addText(res.ahead(it, running.view?.state?.m ?: 0.0)) }
                running.session.to?.let { addText(res.getString(R.string.car_then_on, it.named(res).name)) }
            }.build(),
        )
        found.forEach { route ->
            val item = row(res.getString(route.kind.label)) { start(route) }
                .addText("${res.minutes(route.durS)}, ${res.distance(route.lenM)}")
            // Extra time compared with the direct way.
            if (to != null && route.kind != Kind.DIRECT) {
                val extra = Math.round((route.durS - base) / 60)
                item.addText(if (extra <= 0) res.getString(R.string.route_same) else res.getString(R.string.route_extra, res.minutes(extra * 60.0)))
            }
            list.addItem(item.build())
        }
        return carContext.mapList(title, Action.BACK) { setSingleList(list.build()) }
    }

    /** Every way of choosing a destination ends on this screen. The parked car is no recent place, as on the phone. */
    private fun remember(hit: Hit) {
        val store = carContext.app.store
        if (hit.at != store.parked()?.at) store.remember(hit.copy(id = null))
    }

    private fun start(route: Route) {
        // Finish a running guidance first, so it stays in the review.
        if (Guide.state.value != null) Guide.stop(carContext)
        // In the car it is a car, whatever the phone was last set to: rerouting, cameras and traffic depend on it.
        Guide.start(carContext, Session(route, Profile.CAR, to, null, System.currentTimeMillis()))
        // Without location permission, or if Android refuses the service, guidance stays off.
        if (Guide.state.value == null) return CarToast.makeText(carContext, R.string.route_no_location, CarToast.LENGTH_LONG).show()
        to?.let(::remember)
        val screens = carContext.getCarService(ScreenManager::class.java)
        screens.popToRoot()
        screens.push(CarGuideScreen(carContext, trips))
    }
}

/** Back to the turns, whatever lies above them. */
internal fun CarContext.toGuidance() {
    val screens = getCarService(ScreenManager::class.java)
    if (screens.screenStack.any { it is CarGuideScreen }) while (screens.top !is CarGuideScreen) screens.pop()
    else { screens.popToRoot(); screens.push(CarGuideScreen(this)) }
}

class CarGuideScreen(ctx: CarContext, private val trips: CarTrips = AppTrips(ctx)) : Screen(ctx) {
    private var shown: Any? = null

    init {
        // Back does not leave a running guidance; „Beenden“ is there for that.
        ctx.onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Unit
        })
    }

    /** Twice a second something moves, but the car only has to be told when a word or a figure changes. */
    fun follow(s: GuideState) {
        if (guideKey(carContext, s) != shown) invalidate()
    }

    override fun onGetTemplate(): Template {
        carPreview.value = emptyList()
        carPlaces.value = emptyList()
        val s = Guide.state.value
        shown = s?.let { guideKey(carContext, it) }
        val strip = ActionStrip.Builder()
            .addAction(carContext.button(R.drawable.ic_search) { screenManager.push(CarSearchScreen(carContext, trips)) })
            .addAction(carContext.button(R.drawable.ic_fuel) { screenManager.push(CarAheadScreen(carContext, trips)) })
        if (s?.session?.swappable == true) strip.addAction(carContext.button(R.drawable.ic_route) { screenManager.push(CarWaysScreen(carContext, trips)) })
        else strip.addAction(carContext.button(R.drawable.ic_settings) { screenManager.push(CarSettingsScreen(carContext)) })
        strip.addAction(Action.Builder().setTitle(carContext.getString(R.string.guide_end)).setOnClickListener { Guide.stop(carContext) }.build())
        return guideTemplate(carContext, s, strip.build())
    }
}
