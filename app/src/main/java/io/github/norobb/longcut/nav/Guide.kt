package io.github.norobb.longcut.nav

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.norobb.longcut.App
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.Parked
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.data.Walk
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.live.CameraAlert
import io.github.norobb.longcut.live.LiveEvent
import io.github.norobb.longcut.map.meters
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Was die laufende Führung zeigt. `view` ist null, bis der erste Standort da ist. */
data class GuideState(
    val session: Session,
    val view: NavView? = null,
    val voice: Boolean = true,
    /** Neue Route wird gerade gerechnet. */
    val rerouting: Boolean = false,
    val weakGps: Boolean = false,
    /** No GPS, but the core goes on with the last speed (car, tunnel): turns still count. */
    val coasting: Boolean = false,
    /** Letzter Standort, ungeglättet: neben der Route zählt er, nicht der Punkt auf der Linie. */
    val fix: Fix? = null,
    /** The last one exact enough to say where the car stands, see [io.github.norobb.longcut.nav.sure]. */
    val sure: Fix? = null,
    /** The car has let go of the phone, but was driven on since. */
    val droveOn: Boolean = false,
    /** Blickrichtung für Kamera und Rückweg-Pfeil in Grad. */
    val heading: Double = 0.0,
    /** Nur im Auto und mit eingeschalteten Live-Daten. */
    val traffic: List<LiveEvent> = emptyList(),
    /** Seconds of traffic ahead as last counted; `null` without live data. */
    val jamS: Int? = null,
    /** Part of [jamS] that is the jam one is in or just before. */
    val hereS: Int = 0,
    /** Blitzer entlang der Route; leer, wo die Warnung aus ist. The map shows all of the region instead. */
    val cameras: List<Camera> = emptyList(),
    val alert: CameraAlert? = null,
    val offer: Offer? = null,
    /** `elapsedRealtime` of what [view] is based on. */
    val seenAt: Long = 0,
) {
    /** A shared route that has not been reached yet: guidance only shows the way to its start. */
    val approaching get() = session.shared && session.done == null && view != null && view.state.saidStage == 0 && !view.state.arrived
    /** Straight-line metres from the last position to the start of the route. */
    val toStart get() = fix?.let { meters(it.at, session.route.line.first()) } ?: 0.0
    /** Not on the route: the position is the measured one, not a point on the line. */
    val aside get() = approaching || view?.offRoute == true
    /** Beside the route, perhaps not yet confirmed: the marker already goes along instead of waiting on the line. */
    val apart get() = aside || (view?.offM ?: 0.0) > maxOf(APART_M, 1.5 * (fix?.acc ?: 0.0))
    /** Where the own position belongs on the map. */
    val place: LatLon get() = (if (apart) fix?.at else null) ?: view?.at ?: session.route.line.first()
}

/** From here on the measured point counts, not the one on the line. */
private const val APART_M = 22.0

/** Vorschlag für einen anderen Weg; gefahren wird er nur auf Zustimmung. */
data class Offer(
    val savedS: Int,
    val closed: Boolean,
    val accident: Boolean = false,
    /** The other way, to be seen on the map before one decides. */
    val route: Route? = null,
)

/** Brücke zwischen Führungsdienst und Oberfläche: der Dienst schreibt, die Oberfläche liest. */
object Guide {
    val state = MutableStateFlow<GuideState?>(null)
    /** Gerade beendeter Weg, bis Ankunft und Rückmeldung geschlossen sind. Der [io.github.norobb.longcut.data.Store] sichert ihn schon. */
    val finished = MutableStateFlow<Walk?>(null)
    /** Kamera führt mit. Die Karte setzt false, sobald sie von Hand bewegt wird. */
    val following = MutableStateFlow(true)
    /** The car's test drive: positions come from the route, nothing is stored. */
    @Volatile var simulating = false
    private val scope = MainScope()

    /** Nur aus dem Vordergrund aufrufen, sonst verweigert Android den Standortdienst. */
    fun start(ctx: Context, session: Session) {
        if (!canLocate(ctx)) return
        val store = (ctx.applicationContext as App).store
        finished.value = null
        following.value = true
        state.value = GuideState(session, voice = store.settings().voice)
        if (!simulating) store.save(session)
        // Scheitert der Start, bleibt die Session liegen und `resume` versucht es beim nächsten Öffnen.
        runCatching { ctx.startForegroundService(Intent(ctx, GuideService::class.java)) }.onFailure { state.value = null }
    }

    /** Beim Öffnen der App: eine unterbrochene Führung fortsetzen oder eine veraltete abschließen. */
    fun resume(ctx: Context): Job = scope.launch {
        if (state.value != null) return@launch
        val session = (ctx.applicationContext as App).store.session() ?: return@launch
        // The service or another screen was quicker.
        if (state.value != null) return@launch
        // Angekommen, aber noch da: der Rückblick ließ sich beim letzten Mal nicht speichern.
        val arrived = session.state?.arrived == true
        if (!arrived && !expired(session, System.currentTimeMillis())) start(ctx, session)
        else record(ctx, session, arrived, end = lastActive(session))
    }

    fun stop(ctx: Context) = end(ctx, arrived = false)

    /** The car lets go of the phone. Near the destination that is the arrival (true), elsewhere guidance goes on on the phone. */
    fun carGone(ctx: Context): Boolean {
        val there = !simulating && state.value?.let { parkedAt(it, SystemClock.elapsedRealtime()) } == true
        if (there) end(ctx, arrived = true, at = state.value?.sure)
        return there
    }

    /** Antwort auf [GuideState.offer]. */
    fun answer(ctx: Context, take: Boolean) {
        ctx.startService(Intent(ctx, GuideService::class.java).setAction(if (take) GuideService.TAKE else GuideService.KEEP))
    }

    /** Another kind of way to the same destination, from where one is. */
    fun choose(ctx: Context, kind: Kind) { ctx.startService(Intent(ctx, GuideService::class.java).setAction(GuideService.CHOOSE).putExtra(GuideService.KIND, kind.name)) }

    /** A stop on the way; the destination stays. */
    fun stopAt(ctx: Context, at: LatLon) { ctx.startService(Intent(ctx, GuideService::class.java).setAction(GuideService.STOP_AT).putExtra(GuideService.AT, at.toDoubleArray())) }

    fun voice(on: Boolean) { state.value = state.value?.copy(voice = on) }

    internal fun end(ctx: Context, arrived: Boolean, at: Fix? = state.value?.fix) {
        val s = state.value ?: return
        val store = (ctx.applicationContext as App).store
        // The old spot is no use once one has driven off; the new one only counts where one really got to.
        if (s.session.profile == Profile.CAR && !simulating && store.settings().autoPark && arrived) at?.takeUnless { leftBehind(store.parked(), s.session, it.at, driven = Seen.connected || s.droveOn) }?.let { store.park(Parked(it.at, System.currentTimeMillis(), s.session.to?.name.orEmpty())) }
        record(ctx, s.session, arrived, System.currentTimeMillis())?.let { finished.value = it }
        state.value = null
        ctx.stopService(Intent(ctx, GuideService::class.java))
    }

    private fun record(ctx: Context, s: Session, arrived: Boolean, end: Long): Walk? {
        if (simulating) return null
        val store = (ctx.applicationContext as App).store
        val walk = if (s.walkedM > 100) Walk(s.started, end, s.profile, s.to?.name.orEmpty(), joined(s.done, s.route), s.walkedM, arrived, passedM = passed(s), shared = s.shared) else null
        store.finish(s, walk)
        return walk
    }
}
