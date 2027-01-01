package io.github.norobb.longcut.nav

import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.widget.Toast
import androidx.car.app.CarContext
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.TOMTOM_FILE
import io.github.norobb.longcut.data.KeyVault
import java.io.File
import io.github.norobb.longcut.car.LongcutCarService
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.NavEvent
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.core.ShareReq
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraReq
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Line
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.live.AlertStage
import io.github.norobb.longcut.live.CameraAlerts
import io.github.norobb.longcut.live.SourceFailure
import io.github.norobb.longcut.live.withListed
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.data.closingAt
import io.github.norobb.longcut.data.hoursOf
import io.github.norobb.longcut.ui.place.localTime
import io.github.norobb.longcut.ui.place.time
import io.github.norobb.longcut.ui.place.zoneAt
import io.github.norobb.longcut.map.running
import io.github.norobb.longcut.map.cut
import io.github.norobb.longcut.map.nearest
import io.github.norobb.longcut.data.fixes
import io.github.norobb.longcut.ui.clock
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.icon
import io.github.norobb.longcut.ui.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The language chosen for this app (Android 13+). Once the last activity is gone, the process falls back to the
 * system's configuration, so a service that lives on has to ask for it itself.
 */
// shortcut: read when the service starts; a language change during guidance shows from the next start.
fun Context.inAppLanguage(): Context {
    if (Build.VERSION.SDK_INT < 33) return this
    val locales = getSystemService(LocaleManager::class.java).applicationLocales
    return if (locales.isEmpty) this else createConfigurationContext(Configuration(resources.configuration).apply { setLocales(locales) })
}

private const val ID = 1
private const val CHANNEL = "guide"
private const val STOP = "io.github.norobb.longcut.guide.STOP"
private const val VOICE = "io.github.norobb.longcut.guide.VOICE"

/** Guides even with the screen off: location → core → [Guide.state], announcements, notification. */
class GuideService : Service() {
    private val scope = MainScope()
    private var job: Job? = null
    /** Fix and route swap one after the other, otherwise an old answer overwrites the new route. */
    private val nav = Mutex()
    private lateinit var announcer: Announcer
    private val app get() = application as App

    private var lastFix = 0L
    private var lastSave = 0L
    private var rerouteAfter = 0L
    private var rerouteFailures = 0
    private var shown = ""
    /** The newest request for a route while it is computed, also where the display does not say so. Older answers are dropped. */
    private var pending: Change? = null

    private var regions = emptyList<Meta>()
    /** The route the loaded speed cameras belong to. */
    private var camerasFor: Route? = null
    private var cameras = emptyList<Camera>()
    private val alerts = CameraAlerts()
    private val live get() = app.live
    private var lastTraffic = 0L
    private var lastCount = 0L
    /** Jams and closures that have already been asked about. */
    private var baselineS = 0
    private var known = emptySet<String>()
    /** What the refused offer would have saved. */
    private var refusedS: Int? = null
    /** Not before this another plan on a long way with no region here, see [worthPlanning]. */
    private var costlyAfter = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(base.inAppLanguage())

    companion object {
        const val TAKE = "io.github.norobb.longcut.guide.TAKE"
        const val KEEP = "io.github.norobb.longcut.guide.KEEP"
        const val CHOOSE = "io.github.norobb.longcut.guide.CHOOSE"
        const val KIND = "kind"
        const val STOP_AT = "io.github.norobb.longcut.guide.STOP_AT"
        const val AT = "at"
    }

    override fun onCreate() {
        super.onCreate()
        announcer = Announcer(this) { app.store.settings() }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.guide_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> { Guide.stop(this); stopSelf(); return START_NOT_STICKY }
            VOICE -> { Guide.state.value?.let { setVoice(!it.voice) }; return START_STICKY }
            TAKE, KEEP -> if (job != null) { answer(intent.action == TAKE); return START_STICKY }
            CHOOSE -> if (job != null) { intent.getStringExtra(KIND)?.let { k -> Kind.entries.find { it.name == k } }?.let(::choose); return START_STICKY }
            STOP_AT -> if (job != null) { intent.getDoubleArrayExtra(AT)?.toList()?.takeIf { it.size == 2 }?.let(::stopAt); return START_STICKY }
        }
        try {
            // Must come even if it is ended again right away.
            startForeground(ID, notification(Guide.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: RuntimeException) {
            // Android forbids location services from the background; the app resumes when opened.
            Guide.state.value = null
            stopSelf()
            return START_NOT_STICKY
        }
        if (Guide.state.value != null) run()
        // Restart by the system: the process is new, the state only remains in the session.
        else scope.launch {
            val session = app.store.session()?.takeUnless { expired(it, System.currentTimeMillis()) }
            // Set meanwhile: whoever did that has started the service too.
            if (Guide.state.value != null) return@launch
            if (session == null) return@launch stopSelf()
            Guide.state.value = GuideState(session, voice = app.store.settings().voice)
            run()
        }
        return START_STICKY
    }

    private fun run() {
        job?.cancel()
        pending = null
        camerasFor = null
        costlyAfter = 0
        job = scope.launch {
            lastFix = SystemClock.elapsedRealtime()
            nav.withLock { restart() }
            app.core.release() // Planned in the car there is no closing of a plan; guidance does not need that graph.
            regions = try { app.core.regions() } catch (_: CoreError) { emptyList() }
            Guide.state.value?.session?.route?.steps?.firstOrNull()?.let { prepareTurn(0) }
            // A way that starts with pushing has no maneuver for it, so say it once when setting off.
            Guide.state.value?.takeIf { it.voice && !warningsOnly && it.session.state == null && it.session.profile != Profile.FOOT && segAt(it.session.route, 0.0)?.push == true }
                ?.let { announcer.say(getString(R.string.guide_push)) }
            launch {
                while (true) {
                    delay(1_000)
                    if (SystemClock.elapsedRealtime() - lastFix > COAST_AFTER_MS) coast()
                    val s = Guide.state.value ?: continue
                    if (!s.weakGps && SystemClock.elapsedRealtime() - lastFix > NO_GPS_MS) {
                        Guide.state.value = s.copy(weakGps = true)
                        announce(listOf(NavEvent.WeakGps))
                    }
                }
            }
            launch {
                // Sound from the UI as well: the notification and the running announcement follow.
                var voice = Guide.state.value?.voice
                Guide.state.collect { s ->
                    if (s != null && s.voice != voice) { voice = s.voice; if (!s.voice) announcer.hush() }
                    update(s)
                }
            }
            launch { simulate() }
            fixes(this@GuideService, if (Guide.state.value?.session?.profile == Profile.CAR) 500 else 1_000).collect { if (!Guide.simulating) onFix(it) }
        }
    }

    /** Stands in for the receiver while [Guide.simulating]. */
    private suspend fun simulate() {
        var route: Route? = null
        var m = 0.0
        while (true) {
            delay(1_000)
            val r = Guide.state.value?.session?.route?.takeIf { Guide.simulating } ?: continue
            if (r !== route) { route = r; m = 0.0 }
            val fix = simulatedFix(r, m, System.currentTimeMillis(), SystemClock.elapsedRealtime())
            m += fix.speed ?: 0.0
            onFix(fix)
        }
    }

    /** Without GPS a car goes on by estimate, so that the turn behind the tunnel is still announced. */
    private suspend fun coast(): Unit = nav.withLock {
        val old = Guide.state.value ?: return
        val before = old.view ?: return
        val last = old.fix ?: return
        if (old.session.profile != Profile.CAR || old.aside) return
        val view = try { app.core.navFix(placeless(last, SystemClock.elapsedRealtime())) } catch (_: CoreError) { return }
        val moves = view.leftM < before.leftM
        Guide.state.value = old.copy(view = view.withJam(old.jamS, old.hereS), seenAt = SystemClock.elapsedRealtime(), coasting = moves, heading = if (moves) view.bearing else old.heading, weakGps = old.weakGps || NavEvent.WeakGps in view.events)
        if (view.step != before.step) prepareTurn(view.step)
        announce(view.events.filter { it != NavEvent.WeakGps || !old.weakGps })
        count()
    }

    private suspend fun restart() {
        val s = Guide.state.value?.session ?: return
        try { app.core.navStart(s.route, s.profile, s.state) } catch (_: CoreError) {}
    }

    /** The last fix the course can be told from. */
    private var before: Fix? = null

    private suspend fun onFix(measured: Fix) {
        val fix = withCourse(measured, before)
        if (startsCourse(fix, before)) before = fix
        // The last known location can be hours old.
        if (SystemClock.elapsedRealtime() - fix.elapsedMs > 30_000) return
        lastFix = SystemClock.elapsedRealtime()
        nav.withLock {
            val view = try {
                app.core.navFix(fix)
            } catch (_: CoreError) {
                restart()
                return
            }
            val old = Guide.state.value ?: return
            signsMph = countryAt(regions, view.at) in MPH
            val jump = jumped(old.session.profile, old.session.state, view.state, fix.speed)
            val next = old.copy(
                session = old.session.copy(state = view.state, skippedM = old.session.skippedM + jump),
                view = view.withJam(old.jamS, old.hereS),
                fix = fix,
                sure = sure(fix, old.sure),
                droveOn = droveOn(old.droveOn, Seen.connected, fix.speed, view.state.speed),
                heading = going(old.session.profile, fix, view.bearing.takeUnless { old.copy(view = view, fix = fix).apart }, old.heading.takeIf { old.view != null }),
                seenAt = fix.elapsedMs,
                coasting = false,
                weakGps = NavEvent.WeakGps in view.events || (old.weakGps && fix.acc > 30),
            )
            Guide.state.value = next
            val warning = watch(next)
            if (view.step != old.view?.step) prepareTurn(view.step)
            if (!Guide.simulating && (view.step != old.view?.step || lastFix - lastSave >= 10_000)) {
                app.store.save(next.session)
                lastSave = lastFix
            }
            // Report weak GPS only when it changes, not on every fix.
            // Not having reached a shared route yet is not leaving it.
            val approach = old.approaching || next.approaching
            announce(view.events.filter { (it != NavEvent.WeakGps || !old.weakGps) && !(approach && (it == NavEvent.OffRoute || it == NavEvent.BackOnRoute)) }, warning)
            if (view.state.arrived || NavEvent.Arrived in view.events) {
                Guide.end(this, arrived = true)
                return
            }
        }
        reroute(fix)
        traffic()
        count()
        arrival()
    }

    /** Between two checks one drives on: what has been passed must not stay in the time left. */
    private suspend fun count() {
        val s = Guide.state.value ?: return
        val m = s.view?.state?.m ?: return
        val now = SystemClock.elapsedRealtime()
        if (s.jamS == null || now - lastCount < COUNT_MS) return
        lastCount = now
        val here = withContext(Dispatchers.Default) { ahead(s.traffic, s.session.route.line, m) }
        val cur = Guide.state.value ?: return
        if (cur.session.route !== s.session.route || cur.jamS == null) return
        Guide.state.value = cur.copy(jamS = here.delayS, hereS = here.hereS, view = cur.view?.withJam(here.delayS, here.hereS))
    }

    private var lastArrival = 0L
    /** What was last known about the destination at arrival: nothing, closing soon, shut; and for which one. */
    private var told = 0
    private var toldFor: Hit? = null

    /** Once a minute: a jam or a break may make one arrive after the destination has closed. */
    private fun arrival() {
        val s = Guide.state.value ?: return
        val to = s.session.to ?: return
        val view = s.view ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastArrival < 60_000 && to == toldFor) return
        if (to != toldFor) told = 0
        lastArrival = now
        toldFor = to
        scope.launch(job!!) {
            val left = view.leftS
            val key = KeyVault(File(filesDir, TOMTOM_FILE)).loadText().orEmpty()
            val hours = hoursOf(app.core, to, regions, app.store.settings().onlineMap, key) ?: return@launch
            val at = System.currentTimeMillis() / 1000 + left.toLong()
            val zone = regions.zoneAt(to.at)
            val closing = closingAt(app.core, hours, to.at, at, zone)
            val level = if (closing == null) 0 else if (closing.shut) 2 else 1
            val worse = level > told
            told = level
            if (closing == null || !worse) return@launch
            val words = if (closing.shut) getString(R.string.places_closed_arrival) else
                // As the hours are meant: in the time of the place.
                getString(R.string.places_closes_soon, localTime(closing.next)?.let { time(it.toLocalTime(), resources.configuration.locales[0]) }.orEmpty())
            Toast.makeText(this@GuideService, words, Toast.LENGTH_LONG).show()
            announcer.buzz(Buzz.ALERT)
            if (Guide.state.value?.voice == true) announcer.say(words, urgent = false)
        }
    }

    private fun reroute(fix: Fix) {
        val s = Guide.state.value ?: return
        val now = SystemClock.elapsedRealtime()
        if (s.view?.offRoute != true) rerouteFailures = 0
        if (!mayReroute(s.session.route.kind, s.view?.offRoute == true, pending != null, now, rerouteAfter, s.session.shared)) return
        // On a shared route but not yet recognised: walking along it does that, leading to the start would not.
        if (s.approaching && (nearest(s.session.route.line, fix.at)?.off ?: 0.0) < ON_ROUTE_M) return
        // Without a new route, or back on the old one: everything stays, the display leads back.
        replace(fix, back = s.session.shared) { it.view?.offRoute == true }
    }

    private suspend fun fresh(s: GuideState, fix: Fix, kind: Kind = s.session.route.kind, via: List<LatLon>? = null): Route? =
        try { app.ask(s, fix.at, kind, via).firstOrNull() } catch (_: CoreError) { null }

    /** Another way to the destination; shortens a scenic one that got far longer. */
    private suspend fun other(s: GuideState, fix: Fix, kind: Kind, via: List<LatLon>?, asked: Boolean): Route? {
        // Whoever asked for this very way or stop gets it, however long it takes: the old way still holds.
        if (asked) return fresh(s, fix, kind, via)
        // Both at once: if the wished kind takes too long, the direct way is there already. What comes too late is dropped,
        // since the core cannot be interrupted.
        val direct = if (kind == Kind.DIRECT) null else scope.async { fresh(s, fix, Kind.DIRECT, via)?.copy(kind = kind) }
        val wish = scope.async { fresh(s, fix, kind, via) }
        val found = withTimeoutOrNull(PATIENCE_MS) { wish.await() } ?: direct?.await() ?: wish.await()
        // Someone who takes one wrong turn should not suddenly be on the way twice as long.
        return if (found?.kind == Kind.SCENIC && tooLong(found.durS, s.view?.leftS)) {
            fresh(s, fix, Kind.BALANCED, via)?.takeIf { it.durS < found.durS }?.copy(kind = Kind.SCENIC) ?: found
        } else found
    }

    /**
     * A shared route is never swapped for another way: the shortest way leads back to it and the rest stays as it was sent.
     * Returns the joined route and the metres of the way back. Null without a region here; the arrow still points the way.
     */
    private suspend fun leadBack(
        s: GuideState, fix: Fix,
        from: Double = rejoin(s.session.route.line, fix.at, s.session.state?.m ?: 0.0, s.session.lead),
    ): Pair<Route, Double>? = try {
        val session = s.session
        // The core cuts routes for links; the same cut gives the rest with its turns and limits.
        val rest = if (from <= 0) session.route else app.core.openShare(app.core.share(ShareReq(session.route, session.profile, fromM = from))).route
        app.core.route(
            RouteReq(
                fix.at, rest.line.first(), session.profile, app.taste(session),
                System.currentTimeMillis() / 1000, only = Kind.DIRECT, heading = fix.bearing, live = liveFor(s.traffic),
                avoid = app.store.settings().avoiding(session.profile),
            ),
            online = app.store.settings().onlineMap, country = s.session.to?.countryCode.orEmpty(),
            // The old way up to where it is joined again may bend far off the straight line.
            along = session.route.line.let { cut(it, running(it), session.state?.m ?: 0.0, from) },
        ).routes.firstOrNull()?.let { spliced(it, rest) to it.lenM }
    } catch (_: CoreError) {
        null
    }

    /** One downloaded region holds the way between both. */
    private fun local(a: LatLon, b: LatLon) = regions.any { it.contains(a) && it.contains(b) }

    /** A wrong turn on a long way with no region here: back to it a bit further on, not the whole of it anew. */
    private suspend fun rejoined(s: GuideState, fix: Fix, change: Change): Pair<Route, Double>? {
        // A new wish asks for a new way.
        if (change.kind != null || change.via != null || s.view?.offRoute != true) return null
        val line = s.session.route.line
        val end = line.lastOrNull() ?: return null
        if (local(fix.at, end)) return null
        val to = wayBackOn(line, fix.at, s.session.state?.m ?: 0.0, openVias(s.session)) ?: return null
        // No lead: a way of one's own is shared whole.
        return leadBack(s, fix, to)?.let { it.first to 0.0 }
    }

    /**
     * Recalculates from the location and swaps the route if `still` still holds afterwards. `back` = lead back to
     * the shared route.
     */
    private fun replace(fix: Fix, back: Boolean = false, change: Change = Change(), still: (GuideState) -> Boolean) {
        val s = Guide.state.value ?: return
        // On the route the old way holds until the new one is there. Leading back often has nothing to offer (no map): then the
        // arrow stays instead of a "calculating" that leads nowhere.
        Guide.state.value = s.copy(rerouting = !back && s.view?.offRoute == true, offer = null)
        pending = change
        // Child of the running job: dies with the guidance but does not hold up the locations.
        scope.launch(job!!) {
            val found = withContext(Dispatchers.Default) {
                if (back) leadBack(s, fix) else rejoined(s, fix, change)
                    ?: other(s, fix, change.kind ?: s.session.route.kind, change.via, asked = s.view?.offRoute != true)?.let { it to 0.0 }
            }
            app.core.release()
            nav.withLock {
                if (pending !== change) return@withLock
                rerouteFailures = if (found == null) rerouteFailures + 1 else 0
                rerouteAfter = SystemClock.elapsedRealtime() + rerouteWait(rerouteFailures)
                val cur = Guide.state.value ?: return@withLock
                if (found == null || cur.session.started != s.session.started || !still(cur)) {
                    Guide.state.value = cur.copy(rerouting = false)
                    // It was kept back because a new route usually follows at once.
                    if (found == null && !back && rerouteFailures == 1 && cur.voice && cur.view?.offRoute == true) announcer.say(getString(R.string.guide_say_off), urgent = true)
                    // Whoever asked for a way or a stop would otherwise believe it is on the route.
                    else if (found == null && (change.kind != null || change.via != null)) {
                        Toast.makeText(this@GuideService, R.string.err_internal, Toast.LENGTH_LONG).show()
                        if (cur.voice && !warningsOnly) announcer.say(getString(R.string.err_internal))
                    }
                    return@withLock
                }
                val (route, lead) = found
                val (session, there) = withContext(Dispatchers.Default) {
                    val walked = head(cur.session.route, cur.session.state?.m ?: 0.0)
                    cur.session.copy(route = route, state = carried(cur.session.state), done = joined(cur.session.done, walked), via = change.via ?: openVias(cur.session), lead = lead) to
                        ahead(cur.traffic, route.line, 0.0)
                }
                val view = try { app.core.navStart(route, session.profile, session.state) } catch (_: CoreError) { null }
                if (view == null) restart()
                // Read again after all that waiting. Ended or another trip meanwhile: the old one must not come back. Muted: stays so.
                val live = Guide.state.value?.takeIf { it.session.started == cur.session.started } ?: return@withLock
                if (view == null) {
                    Guide.state.value = live.copy(rerouting = false)
                    return@withLock
                }
                baselineS = there.delayS
                val jam = live.jamS?.let { there.delayS }
                Guide.state.value = live.copy(session = session, view = view.withJam(jam, there.hereS), jamS = jam, hereS = there.hereS, rerouting = false, cameras = emptyList(), alert = null, offer = null)
                if (!Guide.simulating) app.store.save(session)
                if (live.voice && !warningsOnly) announcer.say(getString(if (back) R.string.guide_to_shared else R.string.guide_new_route))
                announcer.buzz(Buzz.TICK)
            }
            // Only now: whoever asks during the swap still finds what was asked for here.
            if (pending === change) pending = null
        }
    }

    private fun answer(take: Boolean) {
        val s = Guide.state.value ?: return
        if (s.offer == null) return
        val fix = s.fix
        if (take && fix != null) replace(fix) { true } else {
            refusedS = s.offer.savedS
            Guide.state.value = s.copy(offer = null)
        }
    }

    private fun choose(kind: Kind) {
        val s = Guide.state.value ?: return
        if (!s.session.swappable || kind == Kind.ROUND) return
        replace(s.fix ?: return, change = (pending ?: Change()).way(kind)) { true }
    }

    private fun stopAt(at: LatLon) {
        val s = Guide.state.value ?: return
        if (!s.session.swappable) return
        replace(s.fix ?: return, change = (pending ?: Change()).stop(s.session, at)) { true }
    }

    /** Speed cameras for the current location. Returns the announcement if one is due right now. */
    private fun watch(s: GuideState): Pair<String, Boolean>? {
        if (s.session.profile != Profile.CAR) return null
        val view = s.view ?: return null
        val route = s.session.route
        if (route !== camerasFor) {
            camerasFor = route
            alerts.reset()
            cameras = emptyList()
            // Along a long route this takes a while, and neither the next fix nor an announcement waits for it.
            scope.launch(job!!) {
                val own = try { app.core.cameras(CameraReq(route = Line(route.line))) } catch (_: CoreError) { emptyList() }
                val all = if (!app.store.settings().cameraList) own else withContext(Dispatchers.Default) { withListed(own, app.cameraList.all(), route.line) }
                if (route === camerasFor) cameras = all
            }
        }
        val allowed = allowedCameras(cameras, regions, view.at, app.store.settings()::warnsAt)
        val fix = s.fix
        val kmh = (fix?.speed ?: 0.0) * 3.6
        val alert = if (allowed.isEmpty() || s.aside || fix == null) null else alerts.next(
            cameraPoints(allowed), view.state.m, kmh, limitAt(route, view.state.m).limitKmh, fix.elapsedMs / 1000.0,
        )
        Guide.state.value = (Guide.state.value ?: return null).copy(cameras = allowed, alert = alert)
        if (alert == null || !alert.playTone || alert.stage == AlertStage.Passed) return null
        announcer.buzz(Buzz.ALERT)
        val near = alert.stage == AlertStage.Near
        if (!near) announcer.prepare(resources.cameraSentence(true, 0.0, 0, alert.speeding))
        return resources.cameraSentence(near, alert.distanceM, alert.camera.limitKmh, alert.speeding) to near
    }

    /** Every three minutes, clocked by the location: a timer would stall with the screen off. */
    private fun traffic() {
        val s = Guide.state.value ?: return
        if (s.session.profile != Profile.CAR || !app.store.settings().liveTraffic) {
            if (s.jamS != null || s.traffic.isNotEmpty() || s.offer != null) {
                Guide.state.value = s.copy(traffic = emptyList(), jamS = null, view = s.view?.withJam(null), offer = null)
            }
            return
        }
        val view = s.view ?: return
        val now = SystemClock.elapsedRealtime()
        if (s.aside || pending != null || now - lastTraffic < TRAFFIC_MS) return
        lastTraffic = now
        scope.launch(job!!) {
            val box = withContext(Dispatchers.Default) {
                app.motorways = roads(s.session.route, view.step)
                boxAhead(s.session.route.line, view.state.m)
            } ?: return@launch
            live.refresh(box)
            consider()
        }
    }

    private suspend fun consider() {
        val s = Guide.state.value ?: return
        val view = s.view ?: return
        val fix = s.fix ?: return
        val (events, sources) = live.state.value
        val with = s.copy(traffic = events)
        Guide.state.value = with
        // Nothing came and nothing is known from before: that is not a free road.
        if (events.isEmpty() && sources.values.any { it.failure != null && it.failure != SourceFailure.MissingKey }) return
        val here = withContext(Dispatchers.Default) { ahead(events, s.session.route.line, view.state.m) }
        if (Guide.state.value?.session?.route !== s.session.route) return
        baselineS = minOf(baselineS, here.delayS)
        Guide.state.value = Guide.state.value?.let { it.copy(jamS = here.delayS, hereS = here.hereS, view = it.view?.withJam(here.delayS, here.hereS)) }
        if (s.offer != null && here.known.isEmpty() && here.delayS < 120) Guide.state.value = Guide.state.value?.copy(offer = null)
        val leftS = view.withJam(here.delayS, here.hereS).leftS
        // A round trip has no destination that one could reach another way.
        if (!s.session.swappable || s.offer != null) return
        val sudden = worthAsking(here, baselineS, known, leftS)
        // Roads from the net for all of a long way are hundreds of megabytes: not every few minutes, also not after a failure.
        val costly = view.leftM >= LONG_M && !local(fix.at, s.session.route.line.last())
        val now = SystemClock.elapsedRealtime()
        if (!worthPlanning(sudden, here, baselineS, costly, rested = now >= costlyAfter)) return
        if (costly) costlyAfter = now + COSTLY_REST_MS
        val other = try { fresh(with, fix) } finally { app.core.release() } ?: return
        val saved = gain(here, leftS, withContext(Dispatchers.Default) { ahead(events, other.line, 0.0) }, other.durS)
        if (saved == null || !sudden && !mayOffer(saved, refusedS)) {
            // Turned down on its merits: there is no need to ask about the same again. An offer is marked where it is made.
            if (costly) {
                baselineS = here.delayS
                known = known + here.known
            }
            return
        }
        nav.withLock {
            val cur = Guide.state.value ?: return
            if (cur.session.route !== s.session.route || pending != null || cur.view?.offRoute != false) return
            baselineS = here.delayS
            known = known + here.known
            val offer = Offer(saved, here.closed, accident = here.accidentIds.isNotEmpty() && saved < 120, route = other)
            Guide.state.value = cur.copy(offer = offer)
            if (cur.voice && (!warningsOnly || offer.closed || offer.accident)) announcer.say(resources.offerSentence(offer))
            announcer.buzz(Buzz.ALERT)
        }
    }

    /** The turn's “now” announcement is known in advance; the advance notice names a distance and is not. */
    private fun prepareTurn(step: Int) {
        val s = Guide.state.value ?: return
        if (!s.voice || warningsOnly) return
        resources.spoken(NavEvent.TurnAhead(step, 2, 0.0), s.session.route, s.session.profile, s.fix?.speed)?.let(announcer::prepare)
    }

    private fun announce(events: List<NavEvent>, warning: Pair<String, Boolean>? = null) {
        val s = Guide.state.value ?: return
        val list = ordered(events)
        // One pattern per location, otherwise the second cuts off the first.
        list.firstNotNullOfOrNull { e ->
            when (e) {
                is NavEvent.TurnAhead -> s.session.route.steps.getOrNull(e.step)?.let { buzz(it.turn) }
                is NavEvent.PoiAhead -> Buzz.TICK
                NavEvent.OffRoute, NavEvent.WeakGps -> Buzz.ALERT
                NavEvent.Arrived -> Buzz.ARRIVE
                NavEvent.BackOnRoute -> Buzz.TICK
            }
        }?.let(announcer::buzz)
        if (!s.voice) return
        // One sentence per location: the voice holds only one waiting announcement.
        // A new route follows at once and is announced; two sentences would only be in each other's way.
        val follows = !warningsOnly && s.session.route.kind != Kind.ROUND && !s.session.shared
        val said = list.filter { (!warningsOnly || it.warns) && !(it == NavEvent.OffRoute && follows) }.mapNotNull { resources.spoken(it, s.session.route, s.session.profile, s.fix?.speed) } + listOfNotNull(warning?.first)
        if (said.isEmpty()) return
        val urgent = warning?.second == true || list.any { it is NavEvent.TurnAhead && it.stage >= 2 || it == NavEvent.OffRoute }
        announcer.say(said.joinToString(" "), urgent)
    }

    private val warningsOnly get() = app.store.settings().warningsOnly

    private fun setVoice(on: Boolean) {
        Guide.voice(on)
        app.store.save(app.store.settings().copy(voice = on))
    }

    private fun update(s: GuideState?) {
        if (s == null) return
        val key = describe(s).let { "${it.title}|${it.text}|${it.short}|${it.progress / 20}|${s.voice}|${s.offer?.savedS}|${s.view?.step}|${Seen.phone}|${Seen.car}" }
        if (key == shown) return
        shown = key
        // A new turn may pop up in the car; the same turn coming closer only updates it.
        val turn = s.view?.step ?: -1
        getSystemService(NotificationManager::class.java).notify(ID, notification(s, newTurn = turn != shownTurn))
        shownTurn = turn
    }

    private var shownTurn = -1

    /** [car] is title and text in the car: the distance, then what to do. */
    private class Lines(val title: String, val text: String, val short: String, val icon: Int, val progress: Int, val total: Int, val car: Pair<String, String> = title to text)

    /** Turn-by-turn notification for the car (NF-3), shown while another app is in front. */
    private fun forCar(b: Notification.Builder, l: Lines, newTurn: Boolean) {
        val open = CarPendingIntent.getCarApp(
            this, 0, Intent(CarContext.ACTION_NAVIGATE).setComponent(ComponentName(this, LongcutCarService::class.java)), PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pops = popsUp(newTurn, Seen.connected, Seen.car)
        CarAppExtender.Builder().setContentTitle(l.car.first).setContentText(l.car.second).setSmallIcon(l.icon).setContentIntent(open)
            .setImportance(if (pops) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW)
            .build().extend(b)
        // The phone channel stays silent either way.
        b.setOnlyAlertOnce(!pops)
    }

    private fun describe(s: GuideState): Lines {
        val v = s.view ?: return Lines(getString(R.string.guide_waiting), "", "", R.drawable.ic_gps, 0, s.session.route.lenM.toInt())
        val step = s.session.route.steps.getOrNull(v.step)
        val total = s.session.route.lenM.toInt().coerceAtLeast(1)
        val rest = getString(
            R.string.guide_note_rest,
            resources.minutes(v.leftS), resources.distance(v.leftM), clock(this, System.currentTimeMillis() + (v.leftS * 1000).toLong()),
        )
        val title = when {
            s.rerouting -> getString(R.string.guide_rerouting)
            s.approaching -> getString(R.string.guide_note_step, resources.distance(s.toStart), getString(R.string.guide_to_start))
            v.offRoute -> getString(R.string.guide_off_route)
            step == null -> getString(R.string.guide_straight)
            else -> getString(R.string.guide_note_step, if (v.stepDistM < 20) getString(R.string.guide_now) else resources.distance(v.stepDistM), resources.instruction(step))
        }
        val text = s.offer?.let { resources.offerSentence(it) } ?: if (s.weakGps) getString(R.string.guide_weak_gps) else rest
        val icon = if (v.offRoute && !s.approaching) R.drawable.ic_warning else step?.icon?.takeUnless { s.approaching } ?: R.drawable.ic_t_straight
        val short = if (s.aside) "" else if (v.stepDistM < 20) getString(R.string.guide_now) else resources.distance(v.stepDistM)
        val progress = (total - v.leftM.toInt()).coerceIn(0, total)
        return if (s.rerouting || s.aside || step == null) Lines(title, text, short, icon, progress, total)
        else Lines(title, text, short, icon, progress, total, short to resources.instruction(step))
    }

    private fun notification(s: GuideState?, newTurn: Boolean = false): Notification {
        val open = PendingIntent.getActivity(this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (s == null) return b.setContentTitle(getString(R.string.guide_waiting)).build()
        val l = describe(s)
        b.setSmallIcon(l.icon).setContentTitle(l.title).setContentText(l.text)
        if (s.view != null) forCar(b, l, newTurn)
        fun action(a: String, icon: Int, label: Int) = b.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, icon), getString(label),
                PendingIntent.getService(this, 0, Intent(this, GuideService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE),
            ).build(),
        )
        action(VOICE, if (s.voice) R.drawable.ic_mute else R.drawable.ic_voice, if (s.voice) R.string.guide_voice_off else R.string.guide_voice_on)
        if (s.offer != null) action(TAKE, R.drawable.ic_route, R.string.drive_take)
        action(STOP, R.drawable.ic_close, R.string.guide_end)
        if (Build.VERSION.SDK_INT >= 36) {
            b.setStyle(
                Notification.ProgressStyle()
                    .addProgressSegment(Notification.ProgressStyle.Segment(l.total.coerceAtLeast(1)))
                    .setProgress(l.progress)
                    .setProgressTrackerIcon(Icon.createWithResource(this, s.session.profile.icon)),
            )
            if (l.short.isNotEmpty()) b.setShortCriticalText(l.short)
            // As an extra: the method for it only exists from 36.1.
            b.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", !Seen.phone) })
        } else {
            b.setProgress(l.total, l.progress, s.view == null)
        }
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        announcer.close()
        // Blocks only briefly and keeps the stop from hitting a guidance that is restarted right after.
        runBlocking { runCatching { app.core.navStop() } }
        super.onDestroy()
    }
}
