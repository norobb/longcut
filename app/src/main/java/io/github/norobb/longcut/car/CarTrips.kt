package io.github.norobb.longcut.car

import android.content.Context
import android.os.SystemClock
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Live
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.RoundReq
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.core.SearchReq
import io.github.norobb.longcut.data.fixes
import io.github.norobb.longcut.data.freshFix
import io.github.norobb.longcut.data.wantsOnline
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Stop
import io.github.norobb.longcut.nav.along
import io.github.norobb.longcut.nav.alternatives
import io.github.norobb.longcut.nav.detours
import io.github.norobb.longcut.nav.withTraffic
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.nearby
import io.github.norobb.longcut.ui.place.named
import io.github.norobb.longcut.ui.search.Web
import io.github.norobb.longcut.ui.search.askOnline
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

/**
 * What the car screens need before guidance: location, search, planning. Throws
 * [io.github.norobb.longcut.core.CoreError].
 */
interface CarTrips {
    suspend fun here(): LatLon?
    suspend fun search(text: String, near: LatLon?): List<Hit>
    /** Without [to] a round trip of [roundMin] minutes. */
    suspend fun routes(from: LatLon, to: Hit?, roundMin: Int?): List<Route>
    /** [first] planned again with live traffic; null if they stay as they are. */
    suspend fun withTraffic(from: LatLon, to: Hit?, roundMin: Int?, first: List<Route>): List<Route>? = null
    /** Web hits where the own maps lack something; empty if switched off. */
    suspend fun online(text: String, local: List<Hit>): Web = Web(text)
    suspend fun hasRegion(): Boolean = true
    /** The ways one could take instead of the running one. */
    suspend fun alternatives(s: GuideState): List<Route> = emptyList()
    /** At most [n] places of a kind or, along the route, by words: there while guiding, else around the car. Null: could not be searched. */
    suspend fun places(c: Category?, text: String, s: GuideState?, n: Int): List<Stop>? = emptyList()
    /** The same places seen from the route as it is now. */
    suspend fun detours(s: GuideState, places: List<Place>): List<Stop> = emptyList()
}

class AppTrips(private val ctx: Context) : CarTrips {
    private val app = ctx.applicationContext as App

    override suspend fun here() = carHere?.takeIf { SystemClock.elapsedRealtime() - it.elapsedMs < 20_000 }?.at ?: freshFix(ctx, 12_000)?.at

    /** The last known position; search must not wait for a fresh one. */
    private suspend fun last() = (carHere ?: withTimeoutOrNull(500) { fixes(ctx, 1_000).first() })?.at

    override suspend fun search(text: String, near: LatLon?) = app.core.search(SearchReq(text, near ?: last(), limit = 10)).map { it.named(ctx.resources) }

    override suspend fun online(text: String, local: List<Hit>): Web {
        if (!app.store.settings().onlineSearch || !wantsOnline(text, local)) return Web(text)
        // As on the phone: the text only leaves once typing rests.
        delay(180)
        return askOnline(text, last(), ctx.resources.configuration.locales[0].language, local)
    }

    override suspend fun alternatives(s: GuideState) = app.alternatives(s)

    override suspend fun detours(s: GuideState, places: List<Place>) = app.detours(s, places)

    override suspend fun places(c: Category?, text: String, s: GuideState?, n: Int): List<Stop>? {
        if (s != null) return app.along(s, c?.cats.orEmpty().toList(), text, n)
        val at = last()
        if (at == null || c == null) return emptyList()
        val now = System.currentTimeMillis() / 1000
        return try { nearby(app.core, c, at, false, now, ZoneId.systemDefault()) } catch (_: CoreError) { emptyList() }.take(n).map { Stop(it, it.distM ?: 0.0, 0.0) }
    }

    override suspend fun hasRegion() = app.store.settings().onlineMap || try { app.core.regions().isNotEmpty() } catch (_: CoreError) { true }

    override suspend fun routes(from: LatLon, to: Hit?, roundMin: Int?) = plan(from, to, roundMin, emptyList())

    override suspend fun withTraffic(from: LatLon, to: Hit?, roundMin: Int?, first: List<Route>) =
        app.withTraffic(Profile.CAR, first) { plan(from, to, roundMin, it) }

    private suspend fun plan(from: LatLon, to: Hit?, roundMin: Int?, live: List<Live>): List<Route> {
        val s = app.store.settings()
        val now = System.currentTimeMillis() / 1000
        return if (to == null) app.core.round(RoundReq(from, Profile.CAR, s.taste, now, roundMin!! * 60.0, live = live, avoid = s.avoiding(Profile.CAR)), s.onlineMap).routes
        else app.core.route(RouteReq(from, to.at, Profile.CAR, s.taste, now, live = live, avoid = s.avoiding(Profile.CAR)), s.onlineMap, to.countryCode.orEmpty()).routes
    }
}

internal fun point(ctx: Context, name: String?, at: LatLon) = Hit(name ?: ctx.getString(R.string.map_point), kind = "point", at = at)
