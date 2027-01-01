package io.github.norobb.longcut.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.cameraPoints
import io.github.norobb.longcut.nav.label
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.nav.speedUnit
import io.github.norobb.longcut.nav.reportsAhead
import io.github.norobb.longcut.ui.ahead
import io.github.norobb.longcut.ui.differs
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.hit
import io.github.norobb.longcut.ui.place.placeMark
import io.github.norobb.longcut.ui.place.stopMark
import io.github.norobb.longcut.ui.place.title
import io.github.norobb.longcut.ui.placeIcon
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** What a driver stops for. */
internal val CAR_KINDS = listOf(Category.FUEL, Category.CHARGING, Category.PARKING, Category.RESTAURANT, Category.TOILETS)

private val Category.icon get() = when (this) {
    Category.FUEL -> R.drawable.ic_fuel
    Category.CHARGING -> R.drawable.ic_charging
    Category.PARKING -> R.drawable.ic_parking
    else -> placeIcon(cats[0])
}

private fun Screen.kindRow(c: Category, trips: CarTrips) = row(carContext.getString(c.label)) { screenManager.push(CarStopsScreen(carContext, trips, c)) }
    .setImage(carContext.icon(c.icon, CarColor.DEFAULT)).setBrowsable(true).build()

/** Kinds of places around the car. */
class CarKindsScreen(ctx: CarContext, private val trips: CarTrips) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        carPlaces.value = emptyList()
        return carContext.mapList(null, Action.BACK) {
            setSingleList(ItemList.Builder().apply { CAR_KINDS.take(carContext.listLimit).forEach { addItem(kindRow(it, trips)) } }.build())
        }
    }
}

/** On the way: the nearest reports and cameras, then the kinds of places. */
class CarAheadScreen(ctx: CarContext, private val trips: CarTrips) : Screen(ctx) {
    /** The reports ahead and the state they were looked up for. */
    private var known: Pair<GuideState, List<Pair<LiveEvent, Double>>>? = null

    override fun onGetTemplate(): Template {
        carPlaces.value = emptyList()
        val s = Guide.state.value
        val reports = known?.takeIf { (of, _) -> of.traffic === s?.traffic && of.session.route === s.session.route }?.second
        if (s != null && s.traffic.isNotEmpty() && reports == null) {
            lifecycleScope.launch {
                known = s to reportsAhead(s)
                invalidate()
            }
            return carContext.mapList(carContext.getString(R.string.car_ahead), Action.BACK) { setLoading(true) }
        }
        val warnings = s?.let { carContext.warnings(it, reports.orEmpty()) }.orEmpty().take((carContext.listLimit - CAR_KINDS.size).coerceAtLeast(1))
        return carContext.mapList(carContext.getString(R.string.car_ahead), Action.BACK) {
            setSingleList(ItemList.Builder().apply {
                warnings.forEach(::addItem)
                CAR_KINDS.take((carContext.listLimit - warnings.size).coerceAtLeast(0)).forEach { addItem(kindRow(it, trips)) }
            }.build())
        }
    }
}

/** Reports and, where announcing them is switched on, cameras ahead, nearest first. */
internal fun CarContext.warnings(s: GuideState, reports: List<Pair<LiveEvent, Double>>): List<Row> {
    val m = s.view?.state?.m ?: return emptyList()
    val events = reports.filter { it.second > m }.map { (e, at) ->
        val far = at - m
        far to Row.Builder().setTitle(getString(e.label)).setImage(icon(if (e.closed) R.drawable.ic_close else R.drawable.ic_warning, CarColor.DEFAULT))
            .addText(listOfNotNull(resources.distance(far), e.delayS?.takeIf { it >= 60 }?.let { "+" + resources.minutes(it.toDouble()) }, e.road).joinToString(", ")).build()
    }
    val cameras = cameraPoints(s.cameras).filter { it.routeM > m }.map { c ->
        val far = c.routeM - m
        val limit = c.limitKmh.takeIf { it > 0 }?.let { "${getString(R.string.drive_limit)} ${shown(it)} ${getString(speedUnit)}" }
        far to Row.Builder().setTitle(getString(R.string.drive_camera)).setImage(icon(R.drawable.ic_camera, CarColor.DEFAULT))
            .addText(listOfNotNull(resources.distance(far), limit).joinToString(", ")).build()
    }
    return (events + cameras).sortedBy { it.first }.map { it.second }
}

/** Places of one kind or found by words, on the map and in the list: along the route while guiding, else around the car. */
class CarStopsScreen(ctx: CarContext, private val trips: CarTrips, private val kind: Category?, private val text: String = "") : Screen(ctx) {
    private var found: List<Stop>? = null
    private var busy = true

    init {
        lifecycleScope.launch {
            Guide.state.distinctUntilChangedBy { it?.session?.route }.collectLatest { s ->
                val known = found.orEmpty()
                if (busy) found = trips.places(kind, text, s, carContext.listLimit)
                // Another route: the same rows with new figures. Other rows would count as one more step for the host.
                else if (s != null && known.isNotEmpty()) found = trips.detours(s, known.map { it.place })
                busy = false
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val title = kind?.let { carContext.getString(it.label) } ?: text
        if (busy) return carContext.mapList(title, Action.BACK) { setLoading(true) }
        val s = Guide.state.value
        val res = carContext.resources
        val shown = found.orEmpty()
        carPlaces.value = shown.map { if (s == null) placeMark(it.place) else res.stopMark(it) }
        return carContext.mapList(title, Action.BACK) {
            setSingleList(ItemList.Builder().apply {
                // A list without rows needs words, or the host draws nothing.
                if (shown.isEmpty()) setNoItemsMessage(carContext.getString(if (s == null) R.string.places_none else if (found == null) R.string.stop_unsearched else R.string.car_none_ahead))
                shown.forEach { stop ->
                    val place = stop.place
                    addItem(
                        row(place.title(res)) {
                            if (Guide.state.value?.session?.swappable == true) {
                                Guide.stopAt(carContext, place.at)
                                carContext.toGuidance()
                            } else screenManager.push(CarRouteScreen(carContext, trips, place.hit(res)))
                        }.addText(if (s == null) res.distance(stop.m) else res.ahead(stop, s.view?.state?.m ?: 0.0))
                            .apply { place.addr.ifBlank { place.area }.ifBlank { null }?.let(::addText) }
                            .setImage(carContext.icon(kind?.icon ?: placeIcon(place.kind), CarColor.DEFAULT)).build(),
                    )
                }
            }.build())
        }
    }
}

/** The ways one could still take, while driving. What is chosen replaces the running one from here on. */
class CarWaysScreen(ctx: CarContext, private val trips: CarTrips) : Screen(ctx) {
    private var ways: List<Route>? = null

    init {
        lifecycleScope.launch {
            ways = Guide.state.value?.let { trips.alternatives(it) }.orEmpty()
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val title = carContext.getString(R.string.car_ways)
        val s = Guide.state.value ?: return carContext.mapList(title, Action.BACK) { setLoading(true) }
        val list = ways ?: return carContext.mapList(title, Action.BACK) { setLoading(true) }
        val res = carContext.resources
        carPreview.value = list
        return carContext.mapList(title, Action.BACK) {
            setSingleList(ItemList.Builder().apply {
                // The settings row below would hide a message for an empty list.
                if (list.isEmpty()) addItem(Row.Builder().setTitle(carContext.getString(R.string.err_no_route)).build())
                list.take(carContext.listLimit - 1).forEach { r ->
                    addItem(
                        row(res.getString(r.kind.label)) {
                            Guide.choose(carContext, r.kind)
                            carContext.toGuidance()
                        }.addText("${res.minutes(r.durS)}, ${res.distance(r.lenM)}")
                            .addText(if (r.kind == s.session.route.kind) res.getString(R.string.car_way_now) else res.differs(r.durS - (s.view?.leftS ?: r.durS))).build(),
                    )
                }
                // Here the ways have taken the settings button, so this leads to the settings and with them to the voice.
                addItem(
                    row(res.getString(R.string.home_settings)) { screenManager.push(CarSettingsScreen(carContext)) }
                        .setImage(carContext.icon(R.drawable.ic_settings, CarColor.DEFAULT)).setBrowsable(true).build(),
                )
            }.build())
        }
    }
}
