package io.github.norobb.longcut.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import io.github.norobb.longcut.App
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.Turn
import io.github.norobb.longcut.data.Vehicle
import io.github.norobb.longcut.data.VehicleColour
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.data.fixes
import io.github.norobb.longcut.data.mapFiles
import io.github.norobb.longcut.map.FRAME_MS
import io.github.norobb.longcut.map.FollowLogic
import io.github.norobb.longcut.map.MapFiles
import io.github.norobb.longcut.map.MapRoute
import io.github.norobb.longcut.map.Shown
import io.github.norobb.longcut.map.tileBounds
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.map.Me
import io.github.norobb.longcut.map.SRC_CAMERAS
import io.github.norobb.longcut.map.SRC_ME
import io.github.norobb.longcut.map.SRC_PLACES
import io.github.norobb.longcut.map.SRC_ROUTES
import io.github.norobb.longcut.map.SRC_TRAFFIC
import io.github.norobb.longcut.map.Shot
import io.github.norobb.longcut.map.Travel
import io.github.norobb.longcut.map.VehicleLook
import io.github.norobb.longcut.map.camerasJson
import io.github.norobb.longcut.map.drawnFrom
import io.github.norobb.longcut.map.icons
import io.github.norobb.longcut.map.mapColors
import io.github.norobb.longcut.map.mapStyle
import io.github.norobb.longcut.map.marksJson
import io.github.norobb.longcut.map.meJson
import io.github.norobb.longcut.map.moved
import io.github.norobb.longcut.map.routesJson
import io.github.norobb.longcut.map.trafficJson
import io.github.norobb.longcut.map.vehicleBitmap
import io.github.norobb.longcut.map.vehicleColor
import io.github.norobb.longcut.nav.Aim
import io.github.norobb.longcut.nav.Glide
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Lens
import io.github.norobb.longcut.nav.LimitSign
import io.github.norobb.longcut.nav.Track
import io.github.norobb.longcut.nav.aimOf
import io.github.norobb.longcut.nav.allowedCameras
import io.github.norobb.longcut.nav.facing
import io.github.norobb.longcut.nav.limitSign
import io.github.norobb.longcut.nav.mapCameras
import io.github.norobb.longcut.nav.mapTraffic
import io.github.norobb.longcut.ui.Day
import io.github.norobb.longcut.ui.Night
import io.github.norobb.longcut.ui.SignColors
import io.github.norobb.longcut.ui.sign.drawLimit
import io.github.norobb.longcut.ui.sign.limitWords
import kotlin.math.log2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The same map as on the phone: same style, same sources, and the same movement between the fixes ([Glide],
 * [FollowLogic], [Lens]).
 */
class MapLibrePane(private val ctx: Context, private val dpi: Float = ctx.resources.displayMetrics.density) : MapPane {
    private val scope = MainScope()
    private val app = ctx.applicationContext as App
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var files: List<MapFiles>? = null
    private val net = Shown()
    private var dark = false
    private var state: GuideState? = null
    private var area = Rect()
    private var preview = emptyList<Route>()
    private var places = emptyList<Mark>()
    /** Own position while nothing is being driven. */
    private var here: Fix? = null
    /** The vehicle image the style holds. */
    private var vehicle: Pair<Vehicle, VehicleColour>? = null
    private var look: VehicleLook? = null
    /** This long the map stays where it was moved by hand. */
    private var heldUntil = 0L

    private val glide = Glide()
    private var track: Track? = null
    private var logic = FollowLogic()
    private val lens = Lens()
    /** How to look at the road; null while nothing is being driven. */
    private var shot: Shot? = null
    private var seenAt = -1L
    private var drawn: Me? = null
    private var ticking = false
    private var lastFrame = 0L
    /** What the slow sources show, so that a fix does not write a long route again. */
    private var lines: Any? = null
    private var points: Any? = null
    /** What is still to be written, by source. Only the newest counts: a slow phone must not fall behind. */
    private val waiting = LinkedHashMap<String, () -> String>()
    private var writing: Job? = null
    private var locating: Job? = null

    // TextureView: a SurfaceView would stay empty on a virtual display.
    private val mapView = MapView(ctx, MapLibreMapOptions.createFromAttributes(ctx).textureMode(true))
    private val credit = TextView(ctx).apply {
        setText(R.string.map_credit)
        textSize = 12f
    }
    private val sign = LimitView(ctx)
    private val corner = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(sign, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins((8 * dpi).toInt(), 0, 0, (8 * dpi).toInt()) })
        addView(credit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    /** Exactly the free area: what lies in it needs no size of the whole view, which is unknown before the first layout. */
    private val safe = FrameLayout(ctx).apply {
        addView(corner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
    }
    override val view: View = FrameLayout(ctx).apply {
        addView(mapView)
        addView(safe)
    }
    private val frame = Choreographer.FrameCallback { tick() }

    init {
        mapView.onCreate(null)
        mapView.onStart()
        mapView.onResume()
        mapView.getMapAsync { m ->
            m.uiSettings.apply { isLogoEnabled = false; isAttributionEnabled = false; isCompassEnabled = false }
            map = m
            m.addOnCameraIdleListener { coverage(m) }
            m.addOnCameraMoveListener { turnVehicle(m) }
            load()
        }
        scope.launch {
            val regions = try { app.core.reload() } catch (_: CoreError) { emptyList() }
            files = mapFiles(ctx, regions)
            load()
            app.loadCameras(regions)
        }
        locate()
        scope.launch { app.cameras.collect { draw() } }
    }

    /** Without the permission the flow stays silent for good, so it only starts once that is there. */
    private fun locate() {
        if (locating != null || !canLocate(ctx)) return
        locating = scope.launch {
            fixes(ctx, 1_000).collect {
                here = it
                carHere = it
                if (state == null) {
                    aim()
                    // Another country may allow other cameras.
                    draw()
                }
            }
        }
    }

    override fun style(dark: Boolean) {
        this.dark = dark
        val c = if (dark) Night else Day
        credit.setTextColor(c.ink.toArgb())
        credit.setBackgroundColor(c.ground.toArgb())
        sign.board = c
        load()
    }

    private fun coverage(m: MapLibreMap) {
        net.look(m, often = state != null)
        net.solid(m, state != null)
        credit.text = if (net.wanted) "OpenFreeMap © OpenMapTiles Data from OpenStreetMap" else ctx.getString(R.string.map_credit)
    }

    private fun load() {
        val m = map ?: return
        val maps = files ?: return
        val colors = if (dark) Night else Day
        style = null
        net.allowed = app.store.settings().onlineMap
        net.boxes = maps.mapNotNull { tileBounds(it.map) }
        m.setStyle(Style.Builder().fromJson(mapStyle(mapColors(colors), maps, ctx.resources.configuration.locales[0].language, net.allowed, net.boxes))) { s ->
            icons(ctx, colors).forEach { (k, b) -> s.addImage(k, b) }
            style = s
            net.loaded(s)
            coverage(m)
            vehicle = null
            lines = null
            points = null
            drawn = null
            draw()
        }
    }

    override fun show(state: GuideState?, area: Rect, preview: List<Route>, places: List<Mark>) {
        if (this.preview !== preview || this.places != places) heldUntil = 0
        // Back from the places to the road.
        if (places.isEmpty() && this.places.isNotEmpty()) lens.reset()
        if (state?.session?.route !== this.state?.session?.route) {
            track = state?.let { Track(it.session.route.line) }
            seenAt = -1
        }
        if ((state == null) != (this.state == null)) {
            logic = FollowLogic()
            lens.reset()
            shot = null
        }
        this.state = state
        this.preview = preview
        this.places = places
        locate()
        if (this.area != area) {
            this.area = Rect(area)
            // What is shown as a whole has to fit into the new one.
            points = null
            safe.layoutParams = FrameLayout.LayoutParams(area.width(), area.height(), Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = area.left
                topMargin = area.top
            }
            sign.size = (minOf(area.width(), area.height()) / 5f).coerceIn(56 * dpi, 88 * dpi).toInt()
        }
        sign.show(state?.let(::limitSign))
        aim()
        draw()
    }

    override fun scroll(dx: Float, dy: Float) = byHand { it.scrollBy(-dx, -dy) }

    override fun zoom(factor: Float) = byHand { if (factor > 0) it.moveCamera(CameraUpdateFactory.zoomBy(log2(factor.toDouble()))) }

    override fun centre() {
        locate()
        heldUntil = 0
        lens.reset()
        wake()
    }

    private fun byHand(move: (MapLibreMap) -> Unit) {
        val m = map ?: return
        heldUntil = SystemClock.elapsedRealtime() + 10_000
        lens.reset()
        move(m)
        wake()
    }

    /** Hands what a fix brought to the marker and to the camera. */
    private fun aim() {
        val now = SystemClock.elapsedRealtime()
        val g = state
        if (g == null) {
            val f = here ?: return
            glide.aim(Aim(f.at, facing(f.bearing, f.speed, null, inCar = true) ?: drawn?.bearing, (f.speed ?: 0.0).takeIf { f.bearing != null && it > 2 } ?: 0.0, f.elapsedMs), now)
        } else if (g.seenAt != seenAt) {
            // The same state comes again with cameras or traffic; only a new fix says where one is.
            val aim = track?.let { aimOf(g, it) } ?: return
            seenAt = g.seenAt
            glide.aim(aim, now)
            val set = app.store.settings()
            val v = g.view!!
            val turn = g.session.route.steps.getOrNull(v.step)?.turn
            val ahead = area.height() * (if (set.headingUp) 1 / 3.0 else 1 / 2.0) / dpi
            shot = logic.next(
                Travel.CAR, g.fix?.speed, g.heading, v.stepDistM.takeUnless { g.apart || turn == null || turn == Turn.STRAIGHT || turn == Turn.DEPART },
                v.step, ahead, g.place[0], set.mapTilt, set.headingUp, set.autoZoom,
            )
        }
        wake()
    }

    private fun wake() {
        if (ticking || map == null) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun tick() {
        ticking = false
        val m = map ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrame >= FRAME_MS - 8) {
            lastFrame = now
            step(m, now)
            // After the camera has moved: else a turn draws the vehicle twice a frame.
            turnVehicle(m)
        }
        // While it is held, the camera has to find its way back by itself.
        if (!glide.still(now) || now < heldUntil || now - heldUntil < 1_000) wake()
    }

    private fun step(m: MapLibreMap, now: Long) {
        val s = style ?: return
        val pose = glide.pose(now) ?: return
        val set = app.store.settings()
        val g = state
        // In the car it is the chosen vehicle that stands there, driving or not.
        val me = Me(pose.at, (g?.fix ?: here)?.acc ?: 0.0, pose.heading, vehicle = true)
        if (moved(drawn, me)) {
            drawn = me
            s.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(meJson(me))
        }
        if (now < heldUntil) return
        // They are looked at as a whole, see [overview].
        if (places.isNotEmpty()) return
        if (g != null) {
            val look = lens.next(shot ?: return, pose.heading, set.headingUp, false, now)
            // The location lies in the lower third of the free part of the view.
            // North up, the way may lead anywhere: then it stays in the middle.
            val c = CameraPosition.Builder().target(LatLng(pose.at[0], pose.at[1])).tilt(look.tilt).bearing(look.bearing).padding(insets(if (set.headingUp) area.height() / 3.0 else 0.0))
            look.zoom?.let(c::zoom)
            m.cameraPosition = c.build()
        } else if (preview.isEmpty()) {
            m.cameraPosition = CameraPosition.Builder().tilt(0.0).bearing(0.0).target(LatLng(pose.at[0], pose.at[1])).zoom(15.0).padding(insets()).build()
        }
    }

    private fun turnVehicle(m: MapLibreMap) {
        look?.look(style ?: return, drawn?.bearing ?: m.cameraPosition.bearing, m.cameraPosition)
    }

    /** Everything that does not move: routes, places, reports. Only what changed is written, and away from the screen's thread. */
    private fun draw() {
        val m = map ?: return
        val s = style ?: return
        val set = app.store.settings()
        if (net.allowed != set.onlineMap) return load()
        if (vehicle != set.vehicle to set.vehicleColour) {
            vehicle = set.vehicle to set.vehicleColour
            val colors = if (dark) Night else Day
            look = VehicleLook { yaw, tilt -> vehicleBitmap(dpi, set.vehicle, vehicleColor(set.vehicleColour, colors), colors, yaw, tilt) }
            turnVehicle(m)
        }
        val g = state
        val done = drawnFrom(g?.view?.state?.m ?: 0.0, g?.session?.route?.lenM ?: 0.0)
        val nextLines = listOf(g?.session?.route?.let(System::identityHashCode), g?.offer?.route?.let(System::identityHashCode), done, preview.map(System::identityHashCode))
        val fresh = nextLines != lines
        if (fresh) lines = nextLines
        val route = g?.session?.route
        val routes = when {
            !fresh -> null
            g == null -> preview.mapIndexed { i, r -> MapRoute(r, i == 0) }
            else -> listOfNotNull(g.offer?.route?.let { MapRoute(it, false) }, MapRoute(route!!, true, from = done))
        }
        val (regions, known) = app.cameras.value
        val cameras = (g?.view?.at ?: here?.at)?.let { allowedCameras(known, regions, it, set::warnsAt) }.orEmpty()
        val nextPoints = listOf(route?.let(System::identityHashCode), preview.firstOrNull()?.let(System::identityHashCode), places, g?.session?.via, cameras, g?.traffic?.let(System::identityHashCode))
        val freshPoints = nextPoints != points
        if (freshPoints) points = nextPoints
        if (routes == null && !freshPoints) return
        if (routes != null) waiting[SRC_ROUTES] = { routesJson(routes) }
        if (freshPoints) {
            val places = places
            val ahead = preview.firstOrNull()
            waiting[SRC_PLACES] = {
                marksJson(
                    places + route?.pois.orEmpty().map { Mark(it.at, "poi-${it.kind}", it.name) } + g?.session?.via.orEmpty().map { Mark(it, "stop") } +
                        listOfNotNull((route ?: ahead)?.let { Mark(it.line.last(), "pin", pin = true) }),
                )
            }
            waiting[SRC_TRAFFIC] = { trafficJson(g?.mapTraffic().orEmpty()) }
            waiting[SRC_CAMERAS] = { camerasJson(cameras.mapCameras()) }
        }
        if (writing?.isActive != true) writing = scope.launch {
            while (waiting.isNotEmpty()) {
                val next = waiting.toList()
                waiting.clear()
                val texts = withContext(Dispatchers.Default) { next.map { (id, json) -> id to json() } }
                // Another style than when it was asked for: that one has everything drawn anew right after.
                texts.forEach { (id, json) -> style?.getSourceAs<GeoJsonSource>(id)?.setGeoJson(json) }
            }
        }
        if (g == null || places.isNotEmpty()) overview(m)
    }

    private fun insets(top: Double = 0.0) = doubleArrayOf(
        area.left.toDouble(), area.top + top,
        (view.width - area.right).coerceAtLeast(0).toDouble(), (view.height - area.bottom).coerceAtLeast(0).toDouble(),
    )

    /** North up: all previewed routes or places; while driving the places alone. */
    private fun overview(m: MapLibreMap) {
        if (SystemClock.elapsedRealtime() < heldUntil) return
        val g = state
        val shown = if (g == null && preview.isNotEmpty()) preview.flatMap { it.line } else if (places.isEmpty()) return else places.map { it.at } + listOfNotNull(g?.place ?: here?.at)
        if (shown.size < 2 || view.width == 0) return
        val (l, t, r, b) = insets().map { it.toInt() + 40 }
        m.cameraPosition = CameraPosition.Builder().tilt(0.0).bearing(0.0).padding(doubleArrayOf(0.0, 0.0, 0.0, 0.0)).build()
        m.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(shown.map { LatLng(it[0], it[1]) }).build(), l, t, r, b))
    }

    override fun close() {
        scope.cancel()
        Choreographer.getInstance().removeFrameCallback(frame)
        map = null
        style = null
        mapView.onPause()
        mapView.onStop()
        mapView.onDestroy()
    }
}

/** The signposted limit beside the road, over the map. Once one is too fast, a word stands beside it; the sign itself never changes. */
class LimitView(ctx: Context) : LinearLayout(ctx) {
    var board: SignColors = Day
        set(c) { field = c; paint() }
    /** Pixels across. */
    var size = 0
        set(px) { field = px; disc.layoutParams = LinearLayout.LayoutParams(px, px) }
    private var now: LimitSign? = null
    private val font by lazy { resources.getFont(R.font.national_park) }
    private val disc = object : View(ctx) {
        override fun onDraw(canvas: Canvas) { now?.let { drawLimit(canvas, width.toFloat(), it.kmh, font) } }
    }
    private val warning = TextView(ctx).apply {
        setText(R.string.drive_too_fast)
        textSize = 18f
        typeface = font
        fontVariationSettings = "'wght' 700"
        val pad = (8 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, pad / 2)
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(disc)
        addView(warning, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * resources.displayMetrics.density).toInt() })
    }

    fun show(s: LimitSign?) {
        if (s == now) return
        now = s
        paint()
    }

    private fun paint() {
        val s = now
        visibility = if (s == null) View.GONE else View.VISIBLE
        if (s == null) return
        disc.contentDescription = resources.limitWords(s.kmh)
        disc.invalidate()
        warning.visibility = if (s.over) View.VISIBLE else View.GONE
        warning.setTextColor(board.ground.toArgb())
        warning.background = GradientDrawable().apply {
            cornerRadius = 6 * resources.displayMetrics.density
            setColor(board.rowan.toArgb())
        }
    }
}
