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
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.cameraPoints
import io.github.norobb.longcut.nav.label
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.nav.speedUnit
import io.github.norobb.longcut.nav.troubles
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.hit
import io.github.norobb.longcut.ui.place.placeMark
import io.github.norobb.longcut.ui.place.title
import io.github.norobb.longcut.ui.placeIcon
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
    override fun onGetTemplate(): Template {
        carPlaces.value = emptyList()
        val s = Guide.state.value
        val warnings = s?.let { carContext.warnings(it) }.orEmpty().take((carContext.listLimit - CAR_KINDS.size).coerceAtLeast(1))
        return carContext.mapList(carContext.getString(R.string.car_ahead), Action.BACK) {
            setSingleList(ItemList.Builder().apply {
                warnings.forEach(::addItem)
                CAR_KINDS.take((carContext.listLimit - warnings.size).coerceAtLeast(0)).forEach { addItem(kindRow(it, trips)) }
            }.build())
        }
    }
}

/** Reports and, where announcing them is switched on, cameras ahead, nearest first. */
internal fun CarContext.warnings(s: GuideState): List<Row> {
    val m = s.view?.state?.m ?: return emptyList()
    val reports = troubles(s.traffic, s.session.route.line, m).map { (e, far) ->
        far to Row.Builder().setTitle(getString(e.label)).setImage(icon(if (e.closed) R.drawable.ic_close else R.drawable.ic_warning, CarColor.DEFAULT))
            .addText(listOfNotNull(resources.distance(far), e.delayS?.takeIf { it >= 60 }?.let { "+" + resources.minutes(it.toDouble()) }, e.road).joinToString(", ")).build()
    }
    val cameras = cameraPoints(s.cameras).filter { it.routeM > m }.map { c ->
        val far = c.routeM - m
        val limit = c.limitKmh.takeIf { it > 0 }?.let { "${getString(R.string.drive_limit)} ${shown(it)} ${getString(speedUnit)}" }
        far to Row.Builder().setTitle(getString(R.string.drive_camera)).setImage(icon(R.drawable.ic_camera, CarColor.DEFAULT))
            .addText(listOfNotNull(resources.distance(far), limit).joinToString(", ")).build()
    }
    return (reports + cameras).sortedBy { it.first }.map { it.second }
}

/** Places of one kind, on the map and in the list: along the route while guiding, else around the car. */
class CarStopsScreen(ctx: CarContext, private val trips: CarTrips, private val kind: Category) : Screen(ctx) {
    private var found: List<Stop>? = null

    init {
        lifecycleScope.launch {
            found = trips.places(kind, Guide.state.value)
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val title = carContext.getString(kind.label)
        val list = found ?: return carContext.mapList(title, Action.BACK) { setLoading(true) }
        val s = Guide.state.value
        val res = carContext.resources
        val shown = list.take(carContext.listLimit)
        carPlaces.value = shown.map { placeMark(it.place) }
        return carContext.mapList(title, Action.BACK) {
            setSingleList(ItemList.Builder().apply {
                // A list without rows needs words, or the host draws nothing.
                if (shown.isEmpty()) setNoItemsMessage(carContext.getString(if (s == null) R.string.places_none else R.string.car_none_ahead))
                shown.forEach { stop ->
                    val far = if (s == null) stop.m else stop.m - (s.view?.state?.m ?: 0.0)
                    addItem(
                        row(stop.place.title(res)) { screenManager.push(CarRouteScreen(carContext, trips, stop.place.hit(res))) }
                            .addText(listOfNotNull(res.distance(far), stop.place.addr.ifBlank { stop.place.area }.ifBlank { null }).joinToString(", "))
                            .setImage(carContext.icon(kind.icon, CarColor.DEFAULT)).build(),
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
                if (list.isEmpty()) setNoItemsMessage(carContext.getString(R.string.err_no_route))
                list.forEach { r ->
                    addItem(
                        row(res.getString(r.kind.label)) {
                            Guide.choose(carContext, r.kind)
                            carContext.toGuidance()
                        }.addText("${res.minutes(r.durS)}, ${res.distance(r.lenM)}")
                            .addText(if (r.kind == s.session.route.kind) res.getString(R.string.car_way_now) else res.differs(r.durS - (s.view?.leftS ?: r.durS))).build(),
                    )
                }
            }.build())
        }
    }
}

/** "4 min quicker", "3 min longer" or "about as long". */
internal fun android.content.res.Resources.differs(seconds: Double): String {
    val min = (seconds / 60).roundToInt()
    return when {
        min == 0 -> getString(R.string.route_same)
        min > 0 -> getString(R.string.route_extra, minutes(min * 60.0))
        else -> getString(R.string.way_quicker, minutes(-min * 60.0))
    }
}
