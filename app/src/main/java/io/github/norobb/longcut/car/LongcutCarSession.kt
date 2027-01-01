package io.github.norobb.longcut.car

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Parked
import io.github.norobb.longcut.geo.parseGeo
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.Seen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** One connection to the car. Reads the guidance from [Guide.state], computes nothing itself. */
class LongcutCarSession(
    trips: CarTrips? = null,
    private val pane: (Context) -> MapPane = ::MapLibrePane,
) : Session(), DefaultLifecycleObserver {
    private val trips by lazy { trips ?: AppTrips(carContext) }
    private var map: CarMapSurface? = null
    private var navigating = false
    /** What the car's cluster was told last. */
    private var told: Any? = null
    private val alerts by lazy { CarAlerts(carContext) }
    /** What the car asked for last. */
    private var asked: Intent? = null

    private val screens get() = carContext.getCarService(ScreenManager::class.java)
    private val navigation get() = carContext.getCarService(NavigationManager::class.java)

    init { lifecycle.addObserver(this) }

    override fun onCreateScreen(intent: Intent): Screen {
        val surface = CarMapSurface(carContext, pane) { carContext.isDarkMode }
        map = surface
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface)
        // Must come before navigationStarted.
        navigation.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                // The library also reports this when the session dies; guidance then stays on the phone.
                if (lifecycle.currentState != Lifecycle.State.DESTROYED) Guide.stop(carContext)
            }

            // Test drive for the store review (NF-7): `adb shell dumpsys activity service … AUTO_DRIVE`.
            override fun onAutoDriveEnabled() { Guide.simulating = true }
        })
        asked = intent
        val interrupted = Guide.state.value == null
        val resumed = Guide.resume(carContext)
        // Not „immediate“: only once the first screen is in place.
        lifecycleScope.launch(Dispatchers.Main) {
            resumed.join()
            // An interrupted trip has just come back: its guidance belongs beneath the destination asked for meanwhile.
            Guide.state.value?.takeIf { interrupted }?.let { follow(it); asked?.let(::target)?.let(screens::push) }
            Guide.state.collect(::follow)
        }
        val home = CarHomeScreen(carContext, trips)
        val target = target(intent) ?: return home
        screens.push(home)
        // Already guiding on the phone: the guidance stays underneath the new target.
        if (Guide.state.value != null) screens.push(CarGuideScreen(carContext, trips))
        return target
    }

    override fun onNewIntent(intent: Intent) {
        asked = intent
        target(intent)?.let {
            if (screens.screenStack.any { s -> s is CarGuideScreen }) while (screens.top !is CarGuideScreen) screens.pop()
            else screens.popToRoot()
            screens.push(it)
        }
    }

    /** Destination from `geo:`, also from the car's voice control. */
    private fun target(intent: Intent): Screen? {
        val t = intent.dataString?.let(::parseGeo) ?: return null
        val at = t.at ?: return CarSearchScreen(carContext, trips, t.text.orEmpty())
        return CarRouteScreen(carContext, trips, point(carContext, t.text, at))
    }

    private fun follow(state: io.github.norobb.longcut.nav.GuideState?) {
        alerts.follow(state)
        if (state != null) {
            if (!navigating) {
                navigating = true
                navigation.navigationStarted()
                if (screens.screenStack.none { it is CarGuideScreen }) { screens.popToRoot(); screens.push(CarGuideScreen(carContext, trips)) }
            }
            (screens.top as? CarGuideScreen)?.follow(state)
            val key = guideKey(carContext, state)
            if (key != told) { told = key; trip(carContext, state)?.let(navigation::updateTrip) }
        } else if (navigating) {
            navigating = false
            told = null
            navigation.navigationEnded()
            screens.popToRoot()
            if (Guide.finished.value?.arrived == true) CarToast.makeText(carContext, R.string.guide_say_arrived, CarToast.LENGTH_LONG).show()
        }
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        map?.restyle()
        screens.top.invalidate()
    }

    // The turns pop up as notifications only while another app covers this one.
    override fun onStart(owner: LifecycleOwner) { Seen.connected = true; Seen.car = true }
    override fun onStop(owner: LifecycleOwner) { Seen.car = false }

    /** The car lets go of the phone where it is parked. Only if that is wanted, and only with a position of just now. */
    private fun parkHere() {
        val store = (carContext.applicationContext as App).store
        val at = carHere?.takeIf { store.settings().autoPark && !Guide.simulating && SystemClock.elapsedRealtime() - it.elapsedMs < 120_000 && it.acc < 50 } ?: return
        store.park(Parked(at.at, System.currentTimeMillis()))
    }

    /** Disconnect: guidance continues on the phone, only the car is released. Near the destination one has arrived. */
    override fun onDestroy(owner: LifecycleOwner) {
        val surface = map ?: return
        map = null
        surface.close()
        carPreview.value = emptyList()
        carPlaces.value = emptyList()
        // The arrival saves the spot itself, with the name of the destination; for that the car still counts as connected.
        val arrived = Guide.carGone(carContext)
        Seen.connected = false
        Seen.car = false
        if (!arrived) parkHere()
        carHere = null
        // A test drive ends with the car; a real one goes on.
        if (Guide.simulating) {
            Guide.stop(carContext)
            Guide.simulating = false
        }
        // The host may already be gone.
        runCatching {
            if (navigating) navigation.navigationEnded()
            navigation.clearNavigationManagerCallback()
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        }
        navigating = false
    }
}

/** The instrument cluster: map and route only (NF-9). It never talks to the navigation service. */
class LongcutClusterSession(private val pane: (Context) -> MapPane = ::MapLibrePane) : Session(), DefaultLifecycleObserver {
    private var map: CarMapSurface? = null

    init { lifecycle.addObserver(this) }

    override fun onCreateScreen(intent: Intent): Screen {
        val surface = CarMapSurface(carContext, pane, cluster = true) { carContext.isDarkMode }
        map = surface
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface)
        return CarClusterScreen(carContext)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) { map?.restyle() }

    override fun onDestroy(owner: LifecycleOwner) {
        map?.close()
        map = null
    }
}

class CarClusterScreen(ctx: CarContext) : Screen(ctx) {
    // The template insists on an action strip; the cluster shows no buttons.
    override fun onGetTemplate(): Template =
        NavigationTemplate.Builder().setActionStrip(ActionStrip.Builder().addAction(Action.APP_ICON).build()).build()
}
