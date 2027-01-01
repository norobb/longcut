package io.github.norobb.longcut.car

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import android.view.View
import androidx.car.app.AppManager
import androidx.car.app.Screen
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.car.app.testing.navigation.TestNavigationManager
import androidx.lifecycle.Lifecycle
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.live.BBox
import io.github.norobb.longcut.live.FetchResult
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.live.LiveKind
import io.github.norobb.longcut.live.LiveRepository
import io.github.norobb.longcut.live.LiveSource
import io.github.norobb.longcut.nav.Seen
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.withTraffic
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.text
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.OnlineHit
import io.github.norobb.longcut.data.Source
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.ui.search.Web
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.live.AlertStage
import io.github.norobb.longcut.live.CameraAlert
import io.github.norobb.longcut.live.CameraDirection
import io.github.norobb.longcut.live.CameraKind
import io.github.norobb.longcut.live.CameraPoint
import io.github.norobb.longcut.nav.Change
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideService
import io.github.norobb.longcut.nav.instruction
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Offer
import io.github.norobb.longcut.nav.request
import org.junit.After
import org.maplibre.android.MapLibre
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.time.Duration

private val HERE = listOf(38.84, 0.10)
private val PLACE = Hit("Castell de Dénia", "Dénia", "historic", listOf(38.8436, 0.1108))

private fun route(kind: Kind, min: Int, steps: List<Step> = listOf(Step(0, 0.0, Turn.LEFT, "Carrer de la Mar"))) =
    Route(kind, min * 60.0, min * 80.0, 0.0, 0.0, 50.0, listOf(HERE, PLACE.at), emptyList(), steps = steps)

private val AVOID_FIRST = io.github.norobb.longcut.core.Avoid.entries.first()

private class Trips(var at: LatLon? = HERE, var fail: Err? = null) : CarTrips {
    var region = true
    var web = emptyList<OnlineHit>()
    var offline = false
    override suspend fun online(text: String, local: List<Hit>) = Web(text, web, failed = offline)
    override suspend fun hasRegion() = region
    override suspend fun here() = at
    override suspend fun search(text: String, near: LatLon?): List<Hit> {
        fail?.let { throw CoreError(it) }
        return listOf(PLACE).filter { text in it.name }
    }
    override suspend fun routes(from: LatLon, to: Hit?, roundMin: Int?): List<Route> {
        fail?.let { throw CoreError(it) }
        return if (to == null) listOf(route(Kind.ROUND, roundMin!!)) else listOf(route(Kind.DIRECT, 10), route(Kind.SCENIC, 18), route(Kind.BALANCED, 13))
    }
    var traffic: kotlinx.coroutines.CompletableDeferred<List<Route>?>? = null
    override suspend fun withTraffic(from: LatLon, to: Hit?, roundMin: Int?, first: List<Route>) = traffic?.await()
    override suspend fun alternatives(s: GuideState) = listOf(route(Kind.SCENIC, 18), route(Kind.DIRECT, 8))
    var stops: List<Stop>? = emptyList()
    var detour = 0.0
    var asked: Pair<Category?, String>? = null
    override suspend fun places(c: Category?, text: String, s: GuideState?, n: Int): List<Stop>? { asked = c to text; return stops?.take(n) }
    override suspend fun detours(s: GuideState, places: List<Place>) = places.map { Stop(it, 700.0, 100.0, detour) }
}

private class Pane(ctx: Context) : MapPane {
    override val view = View(ctx)
    var closed = false
    var dark: Boolean? = null
    var shown: GuideState? = null
    var preview = emptyList<Route>()
    var places = emptyList<io.github.norobb.longcut.map.Mark>()
    var area = Rect()
    override fun show(state: GuideState?, area: Rect, preview: List<Route>, places: List<io.github.norobb.longcut.map.Mark>) { shown = state; this.area = area; this.preview = preview; this.places = places }
    override fun centre() {}
    override fun style(dark: Boolean) { this.dark = dark }
    override fun scroll(dx: Float, dy: Float) {}
    override fun zoom(factor: Float) {}
    override fun close() { closed = true }
}

/** The app starts MapLibre; its native library does not exist in the JVM. */
@Implements(MapLibre::class)
class NoMapLibre {
    companion object {
        @JvmStatic @Implementation fun getInstance(context: Context): MapLibre? = null
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [NoMapLibre::class], instrumentedPackages = ["org.maplibre.android"])
class CarTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val car = TestCarContext.createCarContext(app)
    private val trips = Trips()
    private val panes = mutableListOf<Pane>()
    private lateinit var controller: SessionController
    private lateinit var session: LongcutCarSession

    private val screens get() = car.getCarService(TestScreenManager::class.java)
    private val top: Screen get() = screens.top

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun connect(intent: Intent = Intent()): SessionController {
        session = LongcutCarSession(trips) { Pane(it).also(panes::add) }
        // The screens hang on the CarContext; SessionController does not move its lifecycle along.
        car.lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        controller = SessionController(session, car, intent).moveToState(Lifecycle.State.RESUMED)
        idle()
        // The trip left behind is read off the main thread, and only then the car follows the guidance: wait for that read.
        kotlinx.coroutines.runBlocking { app.store.session() }
        idle()
        return controller
    }

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        // Otherwise done by the handshake with the host.
        car.updateHandshakeInfo(androidx.car.app.HandshakeInfo("test", 5))
        Guide.state.value = null
        Guide.finished.value = null
        Guide.simulating = false
        carPreview.value = emptyList()
        Spot.entries.forEach { app.store.setSpot(it, null) }
        app.store.favourites().forEach { app.store.setFavourite(it.at, null) }
        app.store.clearRecents()
        app.store.save(null as io.github.norobb.longcut.data.Session?)
    }

    @After fun tearDown() {
        if (::controller.isInitialized) controller.moveToState(Lifecycle.State.DESTROYED)
        Guide.state.value = null
    }

    private fun text(res: Int) = app.getString(res)
    private fun rows(t: Template): List<Row> {
        val l = ((t as? MapWithContentTemplate)?.contentTemplate ?: t) as ListTemplate
        return (l.singleList?.items ?: l.sectionedLists.flatMap { it.itemList.items }).map { it as Row }
    }
    private fun click(row: Row) { row.onClickDelegate!!.sendClick(object : androidx.car.app.OnDoneCallback {}); idle() }
    private fun template() = top.onGetTemplate()

    private fun press(actions: List<androidx.car.app.model.Action>, i: Int) { actions[i].onClickDelegate!!.sendClick(object : androidx.car.app.OnDoneCallback {}); idle() }
    private fun strip() = (template() as NavigationTemplate).actionStrip!!.actions
    private fun titles() = rows(template()).map { it.title.toString() }
    private fun guide(kind: Kind = Kind.DIRECT, shared: Boolean = false) {
        val session = io.github.norobb.longcut.data.Session(route(kind, 10), Profile.CAR, PLACE, null, 1, shared = shared)
        Guide.state.value = GuideState(session, view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0))
        idle()
    }

    @Test fun `start is all map, and one tap opens the destinations`() {
        app.store.remember(PLACE)
        connect()
        // No list, no name of the app: search, places, kinds and settings as pictures alone.
        assertNull((template() as NavigationTemplate).navigationInfo)
        assertEquals(4, strip().size)
        assertTrue(strip().all { it.title == null && it.icon != null })
        press(strip(), 1)
        assertTrue(top is CarPlacesScreen)
        assertEquals(listOf(PLACE.name, "30 minutes", "60 minutes", "90 minutes"), titles())
        assertNull((template() as ListTemplate).title)
        screens.pop()
        press(strip(), 0)
        assertTrue(top is CarSearchScreen)
        screens.pop()
        press(strip(), 3)
        assertTrue(top is CarSettingsScreen)
    }

    @Test fun `every setting in the car takes effect and fits its page`() {
        connect()
        screens.push(CarSettingsScreen(car))
        assertEquals(4, titles().size)
        for (i in 0..3) {
            click(rows(template())[i])
            assertTrue(top !is CarSettingsScreen && rows(template()).size in 2..6)
            screens.pop()
        }
        screens.push(CarTogglesScreen(car, R.string.route_avoid, AVOID))
        val before = app.store.settings()
        rows(template()).first().toggle!!.onCheckedChangeDelegate.sendCheckedChange(true, object : androidx.car.app.OnDoneCallback {})
        assertEquals(before.avoid + AVOID_FIRST, app.store.settings().avoid)
        assertTrue(rows(template()).first().toggle!!.isChecked)
        for (w in MAP + TRAFFIC) for (on in listOf(true, false)) assertEquals(on, w.on(w.set(before, on)))
        screens.push(CarVoiceScreen(car))
        click(rows(template())[2])
        assertTrue(!app.store.settings().voice)
        assertNotNull(rows(template())[2].image)
        app.store.save(before)
    }

    @Test fun `the first routes stay when planning again with traffic fails`() = kotlinx.coroutines.runBlocking {
        val before = app.store.settings()
        app.store.save(before.copy(liveTraffic = true))
        val first = listOf(route(Kind.DIRECT, 10))
        val closed = object : LiveSource {
            override val id = "t"
            override fun covers(bbox: BBox) = true
            override suspend fun fetch(bbox: BBox) = FetchResult.Data(listOf(LiveEvent("a", LiveKind.Works, first[0].line, closed = true, source = "t")), java.time.Instant.EPOCH)
        }
        var asked = 0
        assertNull(app.withTraffic(Profile.CAR, first, LiveRepository(listOf(closed))) { asked++; throw CoreError(Err.ROADS) })
        assertEquals(1, asked)
        app.store.save(before)
    }

    @Test fun `typing keeps the list and the text, and never shows a spinner in between`() {
        connect()
        screens.push(CarSearchScreen(car, trips))
        val callback = object : androidx.car.app.OnDoneCallback {}
        (template() as SearchTemplate).searchCallbackDelegate.sendSearchTextChanged("Castell", callback)
        // Before anything is found: hosts take the keyboard away for a loading template.
        assertTrue(!(template() as SearchTemplate).isLoading)
        idle()
        (template() as SearchTemplate).searchCallbackDelegate.sendSearchTextChanged("Castell de", callback)
        val typing = template() as SearchTemplate
        assertTrue(!typing.isLoading)
        assertEquals("Castell de", typing.initialSearchText)
        assertEquals(1, typing.itemList!!.items.size)
        // Enter does not wait for typing to rest.
        typing.searchCallbackDelegate.sendSearchSubmitted("Dénia", callback)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        assertEquals(PLACE.name, ((template() as SearchTemplate).itemList!!.items.single() as Row).title.toString())
    }

    @Test fun `search survives errors and answers without a hit`() {
        trips.fail = Err.INTERNAL
        connect()
        screens.push(CarSearchScreen(car, trips, "nowhere"))
        idle()
        val t = template() as SearchTemplate
        assertTrue(!t.isLoading && t.itemList!!.items.isEmpty())
        assertEquals(text(Err.INTERNAL.text), t.itemList!!.noItemsMessage.toString())
    }

    @Test fun `other ways can be chosen while driving`() {
        connect()
        guide()
        press(strip(), 2)
        assertTrue(top is CarWaysScreen)
        assertEquals(listOf("Most scenic", "Direct", "Settings"), titles())
        // The ways button took the place of the settings button, so they are reached from here.
        click(rows(template()).last())
        assertTrue(top is CarSettingsScreen)
        screens.pop()
        assertEquals(text(R.string.car_way_now), rows(template())[1].texts[1].toString())
        assertEquals(2, carPreview.value.size)
        click(rows(template())[0])
        assertTrue(top is CarGuideScreen)
        val sent = shadowOf(app).nextStartedServiceOf(GuideService.CHOOSE)!!
        assertEquals("SCENIC", sent.getStringExtra(GuideService.KIND))
        // A shared route is not to be swapped.
        guide(shared = true)
        press(strip(), 2)
        assertTrue(top is CarSettingsScreen)
    }

    private fun org.robolectric.shadows.ShadowApplication.nextStartedServiceOf(action: String): Intent? =
        generateSequence { nextStartedService }.firstOrNull { it.action == action }

    private val fuel = Place("1", "Fuel One", "fuel", at = listOf(38.842, 0.105), addr = "Street 1")
    private fun stopped() = shadowOf(app).nextStartedServiceOf(GuideService.STOP_AT)?.getDoubleArrayExtra(GuideService.AT)?.toList()

    @Test fun `places on the way are listed with their detour, marked and become a stop`() {
        trips.stops = listOf(Stop(fuel, 900.0, 40.0, 240.0), Stop(fuel.copy(id = "2", name = "Fuel Two", addr = ""), 1_200.0, 350.0))
        connect()
        guide()
        press(strip(), 1)
        assertTrue(top is CarAheadScreen)
        click(rows(template()).first { it.title.toString() == text(R.string.places_fuel) })
        assertEquals(Category.FUEL to "", trips.asked)
        assertEquals(listOf("Fuel One", "Fuel Two"), titles())
        val far = app.getString(R.string.stop_in, app.resources.distance(900.0))
        assertEquals(listOf("$far, +4\u00A0min", "Street 1"), rows(template())[0].texts.map { it.toString() })
        // Without roads to tell there is no invented time.
        assertTrue(rows(template())[1].texts.single().toString().endsWith(app.getString(R.string.stop_beside, app.resources.distance(350.0))))
        assertEquals(listOf("shop-FUEL", "Fuel One, +4\u00A0min"), carPlaces.value.first().let { listOf(it.icon, it.name) })
        click(rows(template()).first())
        assertTrue(top is CarGuideScreen)
        assertEquals(fuel.at, stopped())
        idle()
        template()
        assertTrue(carPlaces.value.isEmpty())
    }

    @Test fun `another route keeps the rows and renews the figures`() {
        trips.stops = listOf(Stop(fuel, 900.0, 40.0, 240.0))
        connect()
        guide()
        screens.push(CarStopsScreen(car, trips, Category.FUEL))
        idle()
        trips.stops = emptyList()
        trips.detour = 600.0
        guide(Kind.SCENIC)
        assertEquals(listOf("Fuel One"), titles())
        assertTrue(rows(template()).single().texts.first().toString().endsWith("+10\u00A0min"))
    }

    @Test fun `a way that was not searched is not empty`() {
        connect()
        guide()
        for ((found, words) in listOf(emptyList<Stop>() to R.string.car_none_ahead, null to R.string.stop_unsearched)) {
            trips.stops = found
            screens.push(CarStopsScreen(car, trips, Category.FUEL))
            idle()
            assertEquals(text(words), (template() as ListTemplate).singleList!!.noItemsMessage.toString())
        }
    }

    @Test fun `while guiding, words are looked for on the way first`() {
        val callback = object : androidx.car.app.OnDoneCallback {}
        trips.stops = listOf(Stop(fuel, 900.0, 40.0, 240.0))
        connect()
        guide()
        press(strip(), 0)
        (template() as SearchTemplate).searchCallbackDelegate.sendSearchTextChanged("Castell", callback)
        idle()
        val typed = (template() as SearchTemplate).itemList!!.items.map { it as Row }
        assertEquals(listOf(text(R.string.stop_search), PLACE.name), typed.map { it.title.toString() })
        click(typed[0])
        assertTrue(top is CarStopsScreen)
        assertEquals(null to "Castell", trips.asked)
        template()
        assertEquals(1, carPlaces.value.size)
        screens.pop()
        // The marks belong to the list one has left.
        template()
        assertTrue(carPlaces.value.isEmpty())
        // Dictated or confirmed: at once.
        (template() as SearchTemplate).searchCallbackDelegate.sendSearchSubmitted("Fuel", callback)
        idle()
        assertTrue(top is CarStopsScreen)
        assertEquals(null to "Fuel", trips.asked)
        click(rows(template()).single())
        assertTrue(top is CarGuideScreen)
        assertEquals(fuel.at, stopped())
        // A shared route takes no stops: there the search is for destinations alone.
        guide(shared = true)
        press(strip(), 0)
        (template() as SearchTemplate).searchCallbackDelegate.sendSearchSubmitted("Castell", callback)
        idle()
        assertEquals(PLACE.name, ((template() as SearchTemplate).itemList!!.items.single() as Row).title.toString())
    }

    @Test fun `while guiding, an empty search says why`() {
        connect()
        guide()
        for ((offline, why) in listOf(true to R.string.search_online_failed, false to R.string.search_none)) {
            trips.offline = offline
            screens.push(CarSearchScreen(car, trips, "nowhere"))
            idle()
            assertEquals(listOf(text(R.string.stop_search), text(why)), (template() as SearchTemplate).itemList!!.items.map { (it as Row).title.toString() })
        }
    }

    @Test fun `a destination found while guiding is offered as a stop first`() {
        trips.detour = 180.0
        connect()
        guide()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        val first = rows(template()).first()
        assertEquals(text(R.string.car_add_stop), first.title.toString())
        assertTrue(first.texts[0].toString().endsWith("+3\u00A0min"))
        assertEquals(4, rows(template()).size)
        click(first)
        assertTrue(top is CarGuideScreen)
        assertEquals(PLACE.at, stopped())
    }

    @Test fun `without a stop the list says so`() {
        connect()
        screens.push(CarStopsScreen(car, trips, Category.CHARGING))
        idle()
        assertEquals(text(R.string.places_none), (template() as ListTemplate).singleList!!.noItemsMessage.toString())
    }

    @Test fun `accidents and cameras ahead stand in the list`() {
        connect()
        val way = Route(Kind.DIRECT, 600.0, 11_000.0, 0.0, 0.0, 50.0, (0..10).map { listOf(38.8 + it * 0.01, 0.1) }, emptyList())
        val session = io.github.norobb.longcut.data.Session(way, Profile.CAR, PLACE, null, 1)
        val s = GuideState(
            session, view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0),
            traffic = listOf(LiveEvent("a", LiveKind.Accident, listOf(listOf(38.85, 0.1)), road = "N-332", source = "t")),
            cameras = listOf(Camera(listOf(38.82, 0.1), 80, m = 2_224.0)),
        )
        val rows = car.warnings(s, kotlinx.coroutines.runBlocking { io.github.norobb.longcut.nav.reportsAhead(s) })
        assertEquals(listOf(text(R.string.drive_camera), text(R.string.live_accident)), rows.map { it.title.toString() })
        assertTrue("N-332" in rows[1].texts.single().toString())
    }

    /** Lets what runs beside the screen's thread come back to it. */
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) { Thread.sleep(5); idle() }
        assertTrue(done())
    }

    @Test fun `the reports along the way are looked up beside the screen's thread`() {
        connect()
        guide()
        Guide.state.value = Guide.state.value!!.copy(traffic = listOf(LiveEvent("a", LiveKind.Accident, listOf(PLACE.at), source = "t")))
        screens.push(CarAheadScreen(car, trips))
        until { !(template() as ListTemplate).isLoading }
        assertEquals(text(R.string.live_accident), titles().first())
    }

    @Test fun `a trip that is over never comes back, and one under way does`() = kotlinx.coroutines.runBlocking {
        val store = app.store
        fun trip(started: Long, walked: Double) = io.github.norobb.longcut.data.Session(
            route(Kind.DIRECT, 10), Profile.CAR, PLACE, io.github.norobb.longcut.core.NavState(m = walked, walkedM = walked), started,
        )
        fun walk(id: Long) = io.github.norobb.longcut.data.Walk(id, id + 1, Profile.CAR, "", route(Kind.DIRECT, 10), 500.0, true)
        repeat(50) { store.save(trip(1, it.toDouble())) }
        assertEquals(49.0, store.session()!!.walkedM, 0.0)
        repeat(50) { store.save(trip(1, it.toDouble())) }
        store.finish(trip(1, 50.0), walk(1))
        assertNull(store.session())
        assertEquals(walk(1), store.walk(1))
        // The next one starts before the last one is written down.
        store.finish(trip(1, 50.0), walk(1))
        store.save(trip(2, 0.0))
        assertEquals(2L, store.session()!!.started)
        store.save(walk(1).copy(liked = true))
        assertEquals(listOf(true), store.walks().map { it.liked })
        store.delete(walk(1))
        assertNull(store.walk(1))
        // After the end of the process: the app is opened again.
        store.save(trip(System.currentTimeMillis(), 700.0))
        Guide.resume(app)
        until { Guide.state.value != null }
        assertEquals(700.0, Guide.state.value!!.session.walkedM, 0.0)
        // One from last week is only written down.
        Guide.state.value = null
        store.save(trip(5, 700.0))
        Guide.resume(app)
        until { kotlinx.coroutines.runBlocking { store.session() == null } }
        assertNull(Guide.state.value)
        assertEquals(700.0, store.walk(5)!!.walkedM, 0.0)
        store.delete(store.walk(5)!!)
    }

    @Test fun `a trip whose look back cannot be written stays`() = kotlinx.coroutines.runBlocking {
        val store = app.store
        val trip = io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10), Profile.CAR, PLACE, null, 9)
        // A folder where the new file is to be written.
        val inTheWay = java.io.File(app.filesDir, "walks/9.json.new").apply { mkdirs() }
        store.save(trip)
        store.finish(trip, io.github.norobb.longcut.data.Walk(9, 10, Profile.CAR, "", trip.route, 500.0, true))
        assertEquals(9L, store.session()?.started)
        assertNull(store.walk(9))
        inTheWay.delete()
        store.save(null as io.github.norobb.longcut.data.Session?)
    }

    @Test fun `an interrupted trip comes back beneath the destination the car asked for`() {
        app.store.save(io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10), Profile.CAR, PLACE, null, System.currentTimeMillis()))
        connect(Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:38.8436,0.1108")))
        until { screens.screenStack.any { it is CarGuideScreen } }
        assertTrue(top is CarRouteScreen)
        screens.pop()
        assertTrue(top is CarGuideScreen)
    }

    @Test fun `a new route is announced in words while it is computed`() {
        connect()
        guide()
        assertEquals(text(R.string.guide_rerouting), ((guideTemplate(car, Guide.state.value!!.copy(rerouting = true)).navigationInfo) as MessageInfo).title.toString())
    }

    /** Twice a second a fix comes, but the car only gets what reads differently. */
    @Test fun `the car is told only what changed`() {
        connect()
        guide()
        val s = Guide.state.value!!
        fun at(m: Double) = guideKey(car, s.copy(seenAt = m.toLong(), view = s.view!!.copy(stepDistM = m)))
        assertEquals(at(1000.0), at(1004.0))
        assertTrue(at(1000.0) != at(400.0))
        // On the way to a shared route the card counts down to its start.
        fun off(lat: Double) = guideKey(car, s.copy(session = s.session.copy(shared = true), fix = io.github.norobb.longcut.core.Fix(listOf(lat, HERE[1]), 5.0, 1)))
        assertEquals(off(38.83), off(38.83001))
        assertTrue(off(38.83) != off(38.835))
        val navigation = car.getCarService(TestNavigationManager::class.java)
        val sent = navigation.tripsSent.size
        repeat(5) { Guide.state.value = s.copy(seenAt = it.toLong()); idle() }
        assertEquals(sent, navigation.tripsSent.size)
    }

    @Test fun `turns pop up only while another app is in front in the car`() {
        connect()
        assertTrue(Seen.connected && Seen.car)
        controller.moveToState(Lifecycle.State.CREATED)
        assertTrue(Seen.connected && !Seen.car)
        controller.moveToState(Lifecycle.State.DESTROYED)
        assertTrue(!Seen.connected)
    }

    @Test fun `the car's marker is as large as the car's screen asks`() {
        for (density in listOf(1f, 2.625f)) {
            val b = io.github.norobb.longcut.map.vehicleBitmap(density, io.github.norobb.longcut.data.Vehicle.CITY, androidx.compose.ui.graphics.Color.Blue, io.github.norobb.longcut.ui.Day)
            // MapLibre divides the pixels by this: 66 dp on every screen, whatever the phone's own density is.
            assertEquals(66f, b.width / (b.density / 160f), 1f)
        }
    }

    @Test fun `without location permission the start asks for it`() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        connect()
        assertEquals("${text(R.string.home_ask)} ${text(R.string.car_phone_safe)}", (template() as MessageTemplate).message.toString())
        session.onNewIntent(Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:38.8436,0.1108")))
        assertTrue(template() is MessageTemplate)
    }

    @Test fun `search lists hits and opens the route choice`() {
        connect()
        screens.push(CarSearchScreen(car, trips))
        (template() as SearchTemplate).searchCallbackDelegate.sendSearchTextChanged("Castell", object : androidx.car.app.OnDoneCallback {})
        idle()
        val hit = (template() as SearchTemplate).itemList!!.items.single() as Row
        click(hit)
        assertTrue(top is CarRouteScreen)
    }

    @Test fun `route choice shows the three ways with extra time`() {
        connect()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        val rows = rows(template())
        assertEquals(listOf("Most scenic", "Balanced", "Direct"), rows.map { it.title.toString() })
        assertEquals(listOf("+8\u00A0min", "+3\u00A0min"), rows.dropLast(1).map { it.texts[1].toString() })
        assertEquals(1, rows.last().texts.size)
    }

    @Test fun `live traffic replaces the ways once it is there`() {
        val traffic = kotlinx.coroutines.CompletableDeferred<List<Route>?>().also { trips.traffic = it }
        connect()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        // The first ways do not wait for the sources.
        assertEquals(3, rows(template()).size)
        traffic.complete(listOf(route(Kind.DIRECT, 25)))
        idle()
        assertTrue(rows(template()).single().texts[0].toString().startsWith("25"))
    }

    @Test fun `route errors are told and can be retried`() {
        trips.fail = Err.OUTSIDE_REGION
        connect()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        assertEquals(text(R.string.err_outside), (template() as MessageTemplate).message.toString())
        // Roads from the web are what helps there.
        assertEquals(text(R.string.live_map), (template() as MessageTemplate).actions.single().title.toString())
        trips.fail = null
        trips.at = null
        screens.push(CarRouteScreen(car, trips, null, 30))
        idle()
        assertEquals(text(R.string.route_no_location), (template() as MessageTemplate).message.toString())
    }

    @Test fun `picking a way starts the one shared guidance`() {
        connect()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        click(rows(template()).first())
        assertTrue(top is CarGuideScreen)
        assertEquals(Kind.SCENIC, Guide.state.value!!.session.route.kind)
        val navigation = car.getCarService(TestNavigationManager::class.java)
        assertEquals(1, navigation.navigationStartedCount)

        Guide.state.value = Guide.state.value!!.copy(view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0))
        idle()
        val info = (template() as NavigationTemplate).navigationInfo as RoutingInfo
        // Robolectric runs as en-US, so in feet.
        assertEquals(130.0, info.currentDistance!!.displayDistance, 0.0)
        assertEquals(Maneuver.TYPE_TURN_NORMAL_LEFT, info.currentStep!!.maneuver!!.type)
        assertEquals(PLACE.name, navigation.tripsSent.last().destinations.single().name.toString())

        Guide.state.value = Guide.state.value!!.copy(view = Guide.state.value!!.view!!.copy(offRoute = true))
        assertTrue((template() as NavigationTemplate).navigationInfo is MessageInfo)
    }

    @Test fun `a second turn close behind is shown too`() {
        connect()
        fun next(gap: Double): androidx.car.app.navigation.model.Step? {
            val steps = listOf(Step(0, 0.0, Turn.LEFT, "A"), Step(1, gap, Turn.RIGHT, "B"), Step(1, 5000.0, Turn.ARRIVE))
            val session = io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10, steps), io.github.norobb.longcut.core.Profile.CAR, PLACE, null, 1)
            val s = GuideState(session, view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0))
            return (guideTemplate(car, s).navigationInfo as RoutingInfo).nextStep
        }
        assertEquals(Maneuver.TYPE_TURN_NORMAL_RIGHT, next(20.0)!!.maneuver!!.type)
        assertNull(next(2000.0))
    }

    @Test fun `in a tunnel the turn stays, without any position it does not`() {
        connect()
        val session = io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10), io.github.norobb.longcut.core.Profile.CAR, PLACE, null, 1)
        val s = GuideState(session, view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0), weakGps = true)
        assertTrue(guideTemplate(car, s.copy(coasting = true)).navigationInfo is RoutingInfo)
        assertTrue(guideTemplate(car, s).navigationInfo is MessageInfo)
    }

    @Test fun `guidance from the phone appears and ends in the car`() {
        connect()
        Guide.state.value = GuideState(io.github.norobb.longcut.data.Session(route(Kind.ROUND, 30), app.store.settings().profile, null, null, 1))
        idle()
        assertTrue(top is CarGuideScreen)
        press(strip(), strip().lastIndex)
        assertNull(Guide.state.value)
        assertTrue(top is CarHomeScreen)
        assertEquals(1, car.getCarService(TestNavigationManager::class.java).navigationEndedCount)
    }

    @Test fun `camera and detour are shown once and taken back`() {
        connect()
        val s = GuideState(io.github.norobb.longcut.data.Session(route(Kind.ROUND, 30), app.store.settings().profile, null, null, 1))
        val camera = CameraPoint("a", 500.0, 50, CameraKind.Fixed, CameraDirection.Both)
        val far = CameraAlert(camera, 300.0, AlertStage.Early, speeding = false, playTone = false)
        val shown = car.getCarService(androidx.car.app.testing.TestAppManager::class.java)
        // Level 8 takes the car's alert, level 4 only knows the short message.
        for (level in listOf(8, 4)) {
            car.updateHandshakeInfo(androidx.car.app.HandshakeInfo("test", level))
            shown.reset()
            val alerts = CarAlerts(car)
            alerts.follow(s.copy(alert = far))
            alerts.follow(s.copy(alert = far.copy(distanceM = 100.0, stage = AlertStage.Near)))
            alerts.follow(s.copy(offer = Offer(300, false)))
            alerts.follow(s)
            assertEquals(if (level < 5) 2 else 0, shown.toastsShown.size)
        }
    }

    @Test fun `roundabouts with and without exit build`() {
        connect()
        maneuver(car, Step(0, 0.0, Turn.ROUNDABOUT))
        val plain = maneuver(car, Step(0, 0.0, Turn.ROUNDABOUT, exit = 2))
        assertEquals(listOf(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, 2), listOf(plain.type, plain.roundaboutExitNumber))
        // With the angle the cluster can draw the way out instead of "straight on"; the road name is meant for it too.
        val s = Step(0, 0.0, Turn.ROUNDABOUT, "Carrer de la Mar", exit = 3, angle = 270)
        val m = maneuver(car, s)
        assertEquals(listOf(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE, 3, 270), listOf(m.type, m.roundaboutExitNumber, m.roundaboutExitAngle))
        // The picture says the same as the number.
        fun picture(angle: Int) = s.copy(angle = angle).icon
        assertEquals(
            listOf(R.drawable.ic_t_roundabout_90, R.drawable.ic_t_roundabout_180, R.drawable.ic_t_roundabout_270, R.drawable.ic_t_roundabout_360, R.drawable.ic_t_roundabout),
            listOf(90, 180, 270, 360, 0).map(::picture),
        )
        assertEquals(listOf(R.drawable.ic_t_roundabout_45, R.drawable.ic_t_roundabout_45, R.drawable.ic_t_roundabout_90, R.drawable.ic_t_roundabout_360), listOf(1, 67, 68, 338).map(::picture))
        assertEquals(R.drawable.ic_t_roundabout_270, m.icon!!.icon!!.resId)
        assertEquals(R.drawable.ic_t_roundabout_90, maneuver(car, s.copy(angle = 90)).icon!!.icon!!.resId)
        val session = io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10, listOf(s)), Profile.CAR, PLACE, null, 1)
        val told = trip(car, GuideState(session, view = NavView(HERE, 0.0, step = 0, stepDistM = 0.0, leftM = 1500.0, leftS = 600.0)))!!
        assertEquals("Carrer de la Mar", told.steps.single().road.toString())
        Turn.entries.forEach { maneuver(car, Step(0, 0.0, it)) }
    }

    @Test fun `geo target opens the route choice, text opens the search`() {
        connect()
        session.onNewIntent(Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:38.8436,0.1108")))
        assertTrue(top is CarRouteScreen)
        session.onNewIntent(Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:0,0?q=Castell")))
        assertTrue(top is CarSearchScreen)
    }

    @Test fun `resize, disconnect and reconnect close every map`() {
        connect()
        val surface = Surface(SurfaceTexture(0))
        val callback = car.getCarService(androidx.car.app.testing.TestAppManager::class.java).surfaceCallback as CarMapSurface
        callback.onSurfaceAvailable(SurfaceContainer(surface, 800, 480, 160))
        callback.onSurfaceAvailable(SurfaceContainer(surface, 1280, 720, 200))
        assertEquals(listOf(true, false), panes.map { it.closed })
        controller.moveToState(Lifecycle.State.DESTROYED)
        assertTrue(panes.all { it.closed })
        assertNull(callback.shown)

        connect()
        val again = car.getCarService(androidx.car.app.testing.TestAppManager::class.java).surfaceCallback as CarMapSurface
        val next = SurfaceContainer(surface, 800, 480, 160)
        again.onSurfaceAvailable(next)
        again.onSurfaceDestroyed(next)
        assertTrue(panes.all { it.closed })
    }

    @Test fun `only what the car's controls never cover is free`() {
        val full = Rect(0, 0, 800, 480)
        val visible = Rect(300, 0, 800, 400)
        assertEquals(full, freeArea(full, Rect(), Rect()))
        assertEquals(visible, freeArea(full, visible, Rect()))
        assertEquals(visible, freeArea(full, Rect(), visible))
        assertEquals(Rect(300, 60, 740, 400), freeArea(full, visible, Rect(200, 60, 740, 420)))
        // Two areas that do not meet cannot both hold; the visible one is left.
        assertEquals(visible, freeArea(full, visible, Rect(0, 420, 800, 480)))
        assertEquals(Rect(0, 0, 800, 480), full)
    }

    @Test fun `the map gets the car's areas and keeps them on a new surface of the same size`() {
        connect()
        val surface = Surface(SurfaceTexture(0))
        val callback = car.getCarService(androidx.car.app.testing.TestAppManager::class.java).surfaceCallback as CarMapSurface
        callback.onVisibleAreaChanged(Rect(0, 0, 800, 400))
        callback.onSurfaceAvailable(SurfaceContainer(surface, 800, 480, 160))
        idle()
        assertEquals(Rect(0, 0, 800, 400), panes.last().area)
        callback.onStableAreaChanged(Rect(0, 60, 740, 400))
        assertEquals(Rect(0, 60, 740, 400), panes.last().area)
        callback.onSurfaceAvailable(SurfaceContainer(surface, 800, 480, 160))
        idle()
        assertEquals(2, panes.size)
        assertEquals(Rect(0, 60, 740, 400), panes.last().area)
        callback.onSurfaceAvailable(SurfaceContainer(surface, 1280, 720, 200))
        idle()
        assertEquals(Rect(0, 0, 1280, 720), panes.last().area)
    }

    @Test fun `the limit sign keeps its size and says the rest in words`() {
        val sign = LimitView(app).apply { size = 88 }
        sign.show(io.github.norobb.longcut.nav.LimitSign(120, false))
        assertEquals(View.VISIBLE, sign.visibility)
        assertEquals("${text(R.string.drive_limit)} 120", sign.getChildAt(0).contentDescription)
        assertEquals(View.GONE, sign.getChildAt(1).visibility)
        sign.show(io.github.norobb.longcut.nav.LimitSign(120, true))
        assertEquals(View.VISIBLE, sign.getChildAt(1).visibility)
        assertEquals(88, sign.getChildAt(0).layoutParams.width)
        sign.show(io.github.norobb.longcut.nav.LimitSign(255, false))
        assertEquals(text(R.string.drive_no_limit), sign.getChildAt(0).contentDescription)
        sign.show(null)
        assertEquals(View.GONE, sign.visibility)
    }

    @Test fun `disconnecting leaves guidance running on the phone`() {
        Guide.state.value = GuideState(io.github.norobb.longcut.data.Session(route(Kind.SCENIC, 18), app.store.settings().profile, PLACE, null, 1))
        connect()
        controller.moveToState(Lifecycle.State.DESTROYED)
        assertNotNull(Guide.state.value)
        assertEquals(1, car.getCarService(TestNavigationManager::class.java).navigationEndedCount)
    }

    @Test fun `letting go of the phone near the destination ends as arrived and saves the spot`() {
        val before = app.store.settings()
        app.store.save(before.copy(autoPark = true))
        val here = listOf(PLACE.at[0] + 0.001, PLACE.at[1])
        val state = NavState(m = 700.0, walkedM = 700.0)
        val ride = io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10), Profile.CAR, PLACE, state, System.currentTimeMillis())
        try {
            connect()
            Guide.state.value = GuideState(ride, NavView(here, 0.0, step = 0, stepDistM = 40.0, leftM = 120.0, leftS = 20.0, state = state),
                // The garage only has a rough position of the network: the exact one before it counts.
                fix = Fix(listOf(here[0] + 0.002, here[1]), 250.0, 2, elapsedMs = android.os.SystemClock.elapsedRealtime()),
                sure = Fix(here, 5.0, 1, speed = 0.0, elapsedMs = android.os.SystemClock.elapsedRealtime()))
            idle()
            controller.moveToState(Lifecycle.State.DESTROYED)
            assertNull(Guide.state.value)
            assertEquals(true, Guide.finished.value?.arrived)
            assertEquals(listOf(here, PLACE.name), app.store.parked()?.let { listOf(it.at, it.name) })
        } finally {
            app.store.save(before)
            app.store.park(null)
        }
    }

    @Test fun `without a region the start says so until one is there`() {
        trips.region = false
        connect()
        assertEquals("${text(R.string.home_no_region)} ${text(R.string.car_phone_safe)}", (template() as MessageTemplate).message.toString())
        trips.region = true
        (template() as MessageTemplate).actions.single().onClickDelegate!!.sendClick(object : androidx.car.app.OnDoneCallback {})
        idle()
        assertTrue(template() is NavigationTemplate)
    }

    @Test fun `newer hosts show home and routes over the map`() {
        car.updateHandshakeInfo(androidx.car.app.HandshakeInfo("test", 7))
        app.store.setSpot(Spot.HOME, PLACE)
        connect()
        assertEquals(4, (template() as NavigationTemplate).mapActionStrip!!.actions.size)
        press(strip(), 1)
        val home = template() as MapWithContentTemplate
        assertEquals(3, home.mapController!!.mapActionStrip!!.actions.size)
        val saved = rows(home).first()
        assertEquals(listOf(text(R.string.spot_home), PLACE.name), listOf(saved.title.toString(), saved.texts.first().toString()))

        click(saved)
        val routes = template() as MapWithContentTemplate
        assertEquals(3, rows(routes).size)
        assertEquals(Kind.SCENIC, carPreview.value.first().kind)
        val surface = car.getCarService(androidx.car.app.testing.TestAppManager::class.java).surfaceCallback as CarMapSurface
        surface.onSurfaceAvailable(SurfaceContainer(Surface(SurfaceTexture(0)), 800, 480, 160))
        idle()
        assertEquals(3, panes.last().preview.size)
    }

    @Test fun `search offers saved places, their words and web hits`() {
        val web = Hit("Carrer del Web 1", "Dénia", "address", listOf(38.84, 0.11))
        trips.web = listOf(OnlineHit(web, Source.PHOTON))
        app.store.setSpot(Spot.HOME, PLACE)
        connect()
        fun names() = (template() as SearchTemplate).itemList!!.items.map { (it as Row).title.toString() }
        screens.push(CarSearchScreen(car, trips))
        assertEquals(listOf(text(R.string.spot_home)), names())
        screens.push(CarSearchScreen(car, trips, "home"))
        idle()
        assertEquals(listOf(text(R.string.spot_home), web.name), names())
        // No answer from the web is not "nothing found".
        trips.web = emptyList()
        trips.offline = true
        screens.push(CarSearchScreen(car, trips, "nowhere"))
        idle()
        assertEquals(text(R.string.search_online_failed), (template() as SearchTemplate).itemList!!.noItemsMessage.toString())
        screens.push(CarSearchScreen(car, trips, "home"))
        idle()
        assertEquals(listOf(text(R.string.spot_home), text(R.string.search_online_failed)), names())
    }

    @Test fun `favourites are kept, renamed, shown and found by name`() {
        val other = listOf(38.83, 0.12)
        app.store.setFavourite(PLACE.at, PLACE.copy(name = "Grandma"))
        app.store.setFavourite(other, PLACE.copy(name = "Tennis", at = other))
        app.store.setFavourite(PLACE.at, PLACE.copy(name = "Oma"))
        // Read from the file, as after a restart.
        assertEquals(listOf("Oma", "Tennis"), io.github.norobb.longcut.data.Store(app).favourites().map { it.name })
        connect()
        screens.push(CarSearchScreen(car, trips, "enni"))
        idle()
        assertEquals("Tennis", ((template() as SearchTemplate).itemList!!.items.first() as Row).title.toString())
        app.store.setFavourite(other, null)
        assertEquals(listOf("Oma"), app.store.favourites().map { it.name })
        // The widget shows them too.
        var told = 0
        val store = io.github.norobb.longcut.data.Store(app) { told++ }
        assertEquals(1, store.addFavourites(listOf(PLACE, PLACE.copy(at = other))))
        assertEquals(0, store.addFavourites(listOf(PLACE)))
        assertEquals(1, told)
    }

    @Test fun `a stop just added is asked for even beside what was already driven`() {
        guide()
        val s = Guide.state.value!!.let { it.copy(session = it.session.copy(state = io.github.norobb.longcut.core.NavState(m = 700.0))) }
        val stop = listOf(HERE[0], HERE[1] + 0.001)
        assertEquals(listOf(stop), app.request(s, HERE, null, Change().stop(s.session, stop).via!!).via)
    }

    @Test fun `a driven destination is a recent place, the parked car is not`() {
        connect()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        assertTrue(app.store.recents().isEmpty())
        click(rows(template()).first())
        assertEquals(listOf(PLACE.at), app.store.recents().map { it.at })
        app.store.clearRecents()
        app.store.park(io.github.norobb.longcut.data.Parked(PLACE.at, 1))
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        // Guiding by now: the first row adds a stop, the last one starts anew.
        click(rows(template()).last())
        assertTrue(app.store.recents().isEmpty())
        app.store.park(null)
    }

    @Test fun `in the car guidance is by car`() {
        connect()
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        click(rows(template()).first())
        assertEquals(Profile.CAR, Guide.state.value!!.session.profile)
    }

    @Test fun `a target while guiding lies on top of the guidance`() {
        Guide.state.value = GuideState(io.github.norobb.longcut.data.Session(route(Kind.SCENIC, 18), Profile.CAR, PLACE, null, 1))
        connect(Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:38.8436,0.1108")))
        assertTrue(top is CarRouteScreen)
        session.onNewIntent(Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:0,0?q=Castell")))
        assertTrue(top is CarSearchScreen)
        screens.pop()
        assertTrue(top is CarGuideScreen)
    }

    @Test fun `while a new route is computed the trip is loading`() {
        connect()
        val view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0)
        val s = GuideState(io.github.norobb.longcut.data.Session(route(Kind.DIRECT, 10), Profile.CAR, PLACE, null, 1), view = view)
        assertEquals(1, trip(car, s)!!.steps.size)
        val loading = trip(car, s.copy(rerouting = true))!!
        assertTrue(loading.isLoading)
        assertTrue(loading.steps.isEmpty())
    }

    @Test fun `the test drive stores nothing and ends with the car`() {
        connect()
        car.getCarService(TestNavigationManager::class.java).navigationManagerCallback!!.onAutoDriveEnabled()
        assertTrue(Guide.simulating)
        screens.push(CarRouteScreen(car, trips, PLACE))
        idle()
        click(rows(template()).first())
        assertNotNull(Guide.state.value)
        assertNull(kotlinx.coroutines.runBlocking { app.store.session() })
        controller.moveToState(Lifecycle.State.DESTROYED)
        assertNull(Guide.state.value)
        assertTrue(!Guide.simulating)
    }

    @Test fun `the cluster gets the map and no navigation`() {
        val cluster = LongcutClusterSession { Pane(it).also(panes::add) }
        car.lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        controller = SessionController(cluster, car, Intent()).moveToState(Lifecycle.State.RESUMED)
        assertNotNull((template() as NavigationTemplate).actionStrip)
        val surface = car.getCarService(androidx.car.app.testing.TestAppManager::class.java).surfaceCallback as CarMapSurface
        surface.onSurfaceAvailable(SurfaceContainer(Surface(SurfaceTexture(0)), 400, 240, 160))
        carPreview.value = listOf(route(Kind.DIRECT, 10))
        idle()
        assertTrue(panes.single().preview.isEmpty())
        controller.moveToState(Lifecycle.State.DESTROYED)
        assertTrue(panes.single().closed)
        assertEquals(0, car.getCarService(TestNavigationManager::class.java).navigationStartedCount)
    }

    @Test fun `guidance posts a turn-by-turn notification for the car`() {
        val view = NavView(HERE, 0.0, step = 0, stepDistM = 40.0, leftM = 1500.0, leftS = 600.0)
        val way = route(Kind.DIRECT, 10)
        Guide.state.value = GuideState(io.github.norobb.longcut.data.Session(way, Profile.CAR, PLACE, null, 1), view = view)
        val service = org.robolectric.Robolectric.buildService(GuideService::class.java).create().startCommand(0, 0).get()
        val n = shadowOf(service).lastForegroundNotification
        assertTrue(CarAppExtender.isExtended(n))
        assertEquals(Notification.CATEGORY_NAVIGATION, n.category)
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val shown = CarAppExtender(n)
        assertEquals(app.resources.distance(40.0), shown.contentTitle.toString())
        assertEquals(app.resources.instruction(way.steps[0]), shown.contentText.toString())
        assertNotNull(shown.contentIntent)
    }
}
