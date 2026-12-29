package io.github.norobb.longcut.car

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.live.AlertStage
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Offer
import io.github.norobb.longcut.nav.instruction
import io.github.norobb.longcut.nav.offerSentence
import io.github.norobb.longcut.nav.shown
import io.github.norobb.longcut.nav.speedUnit
import io.github.norobb.longcut.nav.wording
import io.github.norobb.longcut.ui.MILE
import io.github.norobb.longcut.ui.small
import io.github.norobb.longcut.ui.smallImperial
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import java.util.Locale
import java.util.TimeZone
import io.github.norobb.longcut.core.Step as RouteStep

// Übersetzt den Führungszustand des Handys in die Vorlagen des Autos.

internal fun distance(m: Double, imperial: Pair<Double, Boolean>? = smallImperial(Locale.getDefault())): Distance = when {
    imperial != null && m < MILE / 10 -> Distance.create(small(m.coerceAtLeast(0.0), imperial.first).toDouble(), if (imperial.second) Distance.UNIT_FEET else Distance.UNIT_YARDS)
    imperial != null -> Distance.create(m / MILE, Distance.UNIT_MILES_P1)
    m < 995 -> Distance.create(Math.round(m.coerceAtLeast(0.0) / 10) * 10.0, Distance.UNIT_METERS)
    else -> Distance.create(m / 1000, Distance.UNIT_KILOMETERS_P1)
}

internal fun estimate(meters: Double, seconds: Double, now: Long = System.currentTimeMillis()): TravelEstimate {
    val s = seconds.coerceAtLeast(0.0).toLong()
    return TravelEstimate.Builder(distance(meters), DateTimeWithZone.create(now + s * 1000, TimeZone.getDefault()))
        .setRemainingTimeSeconds(s).build()
}

internal fun maneuver(ctx: CarContext, step: RouteStep): Maneuver {
    val type = when (step.turn) {
        Turn.DEPART -> Maneuver.TYPE_DEPART
        Turn.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        Turn.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
        Turn.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
        Turn.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        Turn.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        Turn.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
        Turn.U_TURN -> Maneuver.TYPE_U_TURN_LEFT
        // Rechtsverkehr. Die Art mit Ausfahrt verlangt eine Nummer. Without the angle some clusters draw "straight on".
        Turn.ROUNDABOUT -> when {
            step.exit <= 0 -> Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
            step.angle in 1..360 -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE
            else -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        }
        Turn.FERRY -> Maneuver.TYPE_FERRY_BOAT
        Turn.ARRIVE -> Maneuver.TYPE_DESTINATION
        Turn.STRAIGHT, Turn.RIDE, Turn.PUSH, Turn.STEPS_UP, Turn.STEPS_DOWN -> Maneuver.TYPE_STRAIGHT
    }
    val b = Maneuver.Builder(type).setIcon(CarIcon.Builder(IconCompat.createWithResource(ctx, step.turn.icon)).build())
    if (step.turn == Turn.ROUNDABOUT && step.exit > 0) b.setRoundaboutExitNumber(step.exit)
    if (type == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE) b.setRoundaboutExitAngle(step.angle)
    return b.build()
}

private fun carStep(ctx: CarContext, step: RouteStep) =
    Step.Builder(ctx.resources.instruction(step)).setManeuver(maneuver(ctx, step)).apply { if (step.name.isNotBlank()) setRoad(step.name) }.build()

/** Null, solange es noch keinen Standort gibt. */
internal fun trip(ctx: CarContext, s: GuideState): Trip? {
    val view = s.view ?: return null
    val step = s.session.route.steps.getOrNull(view.step) ?: return null
    val name = s.session.to?.name?.ifBlank { null } ?: ctx.getString(R.string.kind_round)
    val pace = if (view.leftM > 0) view.leftS / view.leftM else 0.0
    val b = Trip.Builder().addDestination(Destination.Builder().setName(name).build(), estimate(view.leftM, view.leftS))
    // While a new route is computed the old turn would be wrong, also on the cluster.
    if (s.rerouting || s.approaching) return b.setLoading(true).build()
    return b.addStep(carStep(ctx, step), estimate(view.stepDistM, view.stepDistM * pace)).build()
}

/** Pan and zoom, also for cars without a touch screen. */
internal fun mapButtons(ctx: CarContext, centre: Boolean = false): ActionStrip {
    fun zoom(icon: Int, factor: Float) = Action.Builder()
        .setIcon(CarIcon.Builder(IconCompat.createWithResource(ctx, icon)).build())
        .setOnClickListener { carZoom.tryEmit(factor) }.build()
    return ActionStrip.Builder()
        // Ohne diesen Knopf reicht das Auto keine Gesten weiter.
        .addAction(Action.PAN).addAction(zoom(R.drawable.ic_zoom_in, 2f)).addAction(zoom(R.drawable.ic_zoom_out, 0.5f))
        .apply { if (centre) addAction(Action.Builder().setIcon(CarIcon.Builder(IconCompat.createWithResource(ctx, R.drawable.ic_locate)).build()).setOnClickListener { carCentre.tryEmit(Unit) }.build()) }
        .build()
}

private const val OFFER = 1
private const val CAMERA = 2

/** Umleitung und Blitzer als Hinweis über der Karte, auf alten Autos (API unter 5) als kurze Meldung. */
internal class CarAlerts(private val ctx: CarContext) {
    private var offer: Offer? = null
    private var camera: String? = null

    fun follow(s: GuideState?) {
        if (s?.offer != offer) {
            offer = s?.offer
            val o = offer
            if (o == null) { if (modern) app.dismissAlert(OFFER) } else show(OFFER, ctx.resources.offerSentence(o), null, 30_000) {
                addAction(answer(R.string.drive_take, true))
                addAction(answer(R.string.drive_keep, false))
            }
        }
        val a = s?.alert?.takeIf { it.stage != AlertStage.Passed }
        if (a?.camera?.id != camera) {
            camera = a?.camera?.id
            if (a == null) { if (modern) app.dismissAlert(CAMERA) } else {
                val limit = a.camera.limitKmh.takeIf { it > 0 }?.let { "${shown(it)} ${ctx.getString(speedUnit)}" }
                show(CAMERA, ctx.getString(R.string.drive_camera), limit, 8_000) {}
            }
        }
    }

    private val modern get() = ctx.carAppApiLevel >= 5
    private val app get() = ctx.getCarService(AppManager::class.java)

    private fun answer(text: Int, take: Boolean) =
        Action.Builder().setTitle(ctx.getString(text)).setOnClickListener { Guide.answer(ctx, take) }.build()

    private fun show(id: Int, title: String, more: String?, ms: Long, build: Alert.Builder.() -> Unit) {
        if (!modern) return CarToast.makeText(ctx, listOfNotNull(title, more).joinToString(", "), CarToast.LENGTH_LONG).show()
        val b = Alert.Builder(id, CarText.create(title), ms)
        if (more != null) b.setSubtitle(CarText.create(more))
        app.showAlert(b.apply(build).build())
    }
}

/** Everything the template says, so that it is only sent again when that changes. */
internal fun guideKey(ctx: CarContext, s: GuideState): Any {
    val v = s.view
    val res = ctx.resources
    return listOf(
        System.identityHashCode(s.session.route), s.rerouting, s.approaching, v?.offRoute, s.weakGps && !s.coasting, v?.step,
        v?.let { res.distance(it.stepDistM) }, v?.let { res.distance(it.leftM) }, v?.let { (it.leftS / 60).toInt() }, if (s.approaching) res.distance(s.toStart) else null,
    )
}

internal fun guideTemplate(ctx: CarContext, s: GuideState?, strip: ActionStrip? = null): NavigationTemplate {
    val view = s?.view
    val step = view?.let { s.session.route.steps.getOrNull(it.step) }
    val message = when {
        s?.approaching == true -> R.string.guide_to_start
        // Said in words: a spinner alone does not tell why the turn is gone.
        s?.rerouting == true -> R.string.guide_rerouting
        view?.offRoute == true -> R.string.guide_off_route
        s?.weakGps == true && !s.coasting -> R.string.guide_weak_gps
        else -> null
    }
    val info = when {
        message != null -> MessageInfo.Builder(ctx.getString(message)).apply {
            if (s?.approaching == true) setText(ctx.resources.distance(s.toStart))
            else if (message == R.string.guide_off_route) setText(ctx.getString(R.string.guide_way_back))
        }.build()
        step == null -> RoutingInfo.Builder().setLoading(true).build()
        else -> RoutingInfo.Builder().setCurrentStep(carStep(ctx, step), distance(view.stepDistM)).apply {
            // Two turns close together: the car shows both, by the same rule as the voice.
            wording(s.session.profile, s.session.route.steps, view.step, now = false, s.fix?.speed).then?.let { setNextStep(carStep(ctx, it)) }
        }.build()
    }
    val actions = strip ?: ActionStrip.Builder().addAction(Action.Builder().setTitle(ctx.getString(R.string.guide_end)).setOnClickListener { Guide.stop(ctx) }.build()).build()
    val b = NavigationTemplate.Builder().setNavigationInfo(info).setActionStrip(actions).setMapActionStrip(mapButtons(ctx, centre = true))
    if (view != null) b.setDestinationTravelEstimate(estimate(view.leftM, view.leftS))
    return b.build()
}
