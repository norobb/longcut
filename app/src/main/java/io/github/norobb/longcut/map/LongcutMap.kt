package io.github.norobb.longcut.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.ui.sign.MapButton
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Vehicle
import io.github.norobb.longcut.data.VehicleColour
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.nav.Glide
import io.github.norobb.longcut.nav.Look
import io.github.norobb.longcut.nav.Pose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import io.github.norobb.longcut.ui.placeIcon
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.SignColors
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.gestures.StandardScaleGestureDetector
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/** Camera of the map. Calls made before loading are applied later. */
@Stable
class MapState(start: LatLon, zoom: Double) {
    internal var map: MapLibreMap? = null
        set(m) { field = m; m?.let { pending?.invoke(it) }; pending = null }
    private var pending: ((MapLibreMap) -> Unit)? = {
        it.cameraPosition = CameraPosition.Builder().target(LatLng(start[0], start[1])).zoom(zoom).build()
    }
    /** Margin covered by the controls, in pixels: left, top, right, bottom. */
    var inset by mutableStateOf(intArrayOf(0, 0, 0, 0))
    /** How far the map is turned and tilted, in degrees; drives the compass. */
    var bearing by mutableStateOf(0.0)
        private set
    var tilted by mutableStateOf(false)
        private set
    internal fun looked(c: CameraPosition) {
        bearing = if (c.bearing in 0.5..359.5) c.bearing else 0.0
        tilted = c.tilt > 0.5
        turnVehicle(c)
    }
    /** North up and flat again; where the map looks stays. */
    fun north() = run { m -> m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().bearing(0.0).tilt(0.0).build())) }
    /** Is guidance running? Then the buildings stand up when the map is tilted. */
    var guiding by mutableStateOf(false)
    /** Where the own position glides, see [Position]. */
    internal val glide = Glide()
    internal val wake = Channel<Unit>(Channel.CONFLATED)
    /** On foot the marker looks where the phone looks, whatever way one walks. */
    internal var side: Double? = null
    /** The camera that goes along with the marker during guidance. */
    internal var onPose: ((Pose, Long) -> Unit)? = null
    internal var style: Style? = null
        set(s) { field = s; marked = false; wake.trySend(Unit) }
    /** The style holds the marker; a fresh one does not yet. */
    internal var marked = false
        private set
    /** The picture of the chosen vehicle, drawn again as the angle changes. */
    internal var vehicle: VehicleLook? = null
        set(v) { field = v; turnVehicle() }
    private var heading: Double? = null
    /** [turn] false where the camera moves next and [turnVehicle] follows: else a turn draws the vehicle twice a frame. */
    internal fun me(me: Me?, turn: Boolean = true) {
        heading = me?.bearing
        if (turn) turnVehicle()
        val source = style?.getSourceAs<GeoJsonSource>(SRC_ME) ?: return
        source.setGeoJson(meJson(me))
        marked = true
    }
    internal fun turnVehicle() {
        map?.let { turnVehicle(it.cameraPosition) }
    }
    private fun turnVehicle(camera: CameraPosition) {
        vehicle?.look(style ?: return, heading ?: camera.bearing, camera)
    }
    /** The camera right here, without a flight of its own. */
    internal fun follow(at: LatLon, look: Look) {
        val m = map ?: return
        val c = CameraPosition.Builder().target(LatLng(at[0], at[1])).padding(inset.map(Int::toDouble).toDoubleArray()).tilt(look.tilt).bearing(look.bearing)
        look.zoom?.let(c::zoom)
        m.moveCamera(CameraUpdateFactory.newCameraPosition(c.build()))
    }
    /** Free height above the camera centre in dp: half of the uncovered area. */
    val aheadDp: Double get() = map?.let { ((it.height - inset[1] - inset[3]) / 2.0 / density).coerceAtLeast(0.0) } ?: 0.0
    internal var density = 1f

    /** What the map shows between the controls: south, west, north, east. Null before it is there. */
    fun box(): List<Double>? {
        val m = map ?: return null
        val (l, t, r, b) = inset.toList()
        val corners = listOf(l.toFloat() to t.toFloat(), m.width - r to t.toFloat(), l.toFloat() to m.height - b, m.width - r to m.height - b)
            .map { (x, y) -> m.projection.fromScreenLocation(PointF(x, y)) }
        return listOf(corners.minOf { it.latitude }, corners.minOf { it.longitude }, corners.maxOf { it.latitude }, corners.maxOf { it.longitude })
    }

    /** [at] is on screen but under the controls, or so close to them that its dot would be. */
    fun covered(at: LatLon): Boolean {
        val m = map ?: return false
        val p = m.projection.toScreenLocation(LatLng(at[0], at[1]))
        val (l, t, r, b) = inset.toList()
        val dot = 20 * density
        return p.x in 0f..m.width && p.y in 0f..m.height && (p.x < l + dot || p.y < t + dot || p.x > m.width - r - dot || p.y > m.height - b - dot)
    }

    val center: LatLon? get() = map?.cameraPosition?.target?.let { listOf(it.latitude, it.longitude) }

    private fun run(f: (MapLibreMap) -> Unit) { val m = map; if (m != null) f(m) else pending = f }

    fun go(at: LatLon, zoom: Double? = null, bearing: Double? = null, tilt: Double? = null, ms: Int = 700) = run { m ->
        val c = CameraPosition.Builder().target(LatLng(at[0], at[1])).padding(inset.map(Int::toDouble).toDoubleArray())
        zoom?.let(c::zoom); bearing?.let(c::bearing); tilt?.let(c::tilt)
        m.animateCamera(CameraUpdateFactory.newCameraPosition(c.build()), ms.coerceAtLeast(1))
    }

    fun fit(points: List<LatLon>, ms: Int = 900) = run { m ->
        if (points.size < 2) return@run
        val b = LatLngBounds.Builder().includes(points.map { LatLng(it[0], it[1]) }).build()
        // Here the padding belongs in the computation of the view, not additionally in the camera.
        m.moveCamera(CameraUpdateFactory.paddingTo(0.0, 0.0, 0.0, 0.0))
        val (l, t, r, u) = inset.toList()
        m.animateCamera(CameraUpdateFactory.newLatLngBounds(b, 0.0, 0.0, l, t, r, u), ms.coerceAtLeast(1))
    }
}

@Composable
fun LongcutMap(
    state: MapState,
    files: List<MapFiles>,
    modifier: Modifier = Modifier,
    routes: List<MapRoute> = emptyList(),
    marks: List<Mark> = emptyList(),
    /** A position that does not move by itself; the live one comes from [Position]. */
    me: Me? = null,
    /** What a driver is drawn as, where [Me.vehicle] asks for it. */
    vehicle: Vehicle = Vehicle.ARROW,
    vehicleColour: VehicleColour = VehicleColour.BLUE,
    /** Tiles from the network where there is no region. Off: the map fetches nothing. */
    onlineMap: Boolean = false,
    traffic: List<Traffic> = emptyList(),
    cameras: List<SpeedCamera> = emptyList(),
    shops: List<Shop> = emptyList(),
    onShop: (String) -> Unit = {},
    /** One of [marks] was tapped, named by its image. True = taken care of. */
    onMark: (String, LatLon) -> Boolean = { _, _ -> false },
    onLongPress: (LatLon) -> Unit = {},
    /** The map was moved by hand: stop following. */
    onMoved: () -> Unit = {},
    /** Aerial imagery under roads and names; it comes from the network. */
    satellite: Boolean = false,
    /** Set while a place is being picked on the map: point and, if one was hit, the building outline. */
    onPick: ((LatLon, List<LatLon>?) -> Unit)? = null,
    picked: List<LatLon> = emptyList(),
    /** Pulled further out at the limit: beyond the map, space begins. */
    onSpace: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val colors = Sign
    val desc = stringResource(R.string.map_desc)
    val lang = LocalConfiguration.current.locales[0].language
    val boxes = remember(files) { files.mapNotNull { tileBounds(it.map) } }
    val json = remember(colors, files, lang, onlineMap, satellite) { mapStyle(mapColors(colors), files, lang, onlineMap, boxes, satellite) }
    val net = remember { Shown() }
    net.allowed = onlineMap
    net.boxes = boxes
    net.satellite = satellite
    val tap by rememberUpdatedState(onShop)
    val mark by rememberUpdatedState(onMark)
    var style by remember { mutableStateOf<Style?>(null) }
    val press by rememberUpdatedState(onLongPress)
    val moved by rememberUpdatedState(onMoved)
    val pick by rememberUpdatedState(onPick)
    val space by rememberUpdatedState(onSpace)
    val view = remember {
        MapView(ctx).apply {
            onCreate(null)
            getMapAsync { m ->
                m.uiSettings.apply { isLogoEnabled = false; isAttributionEnabled = false; isCompassEnabled = false }
                m.setMinZoomPreference(MIN_ZOOM)
                var out = 1f
                m.addOnScaleListener(object : MapLibreMap.OnScaleListener {
                    override fun onScaleBegin(detector: StandardScaleGestureDetector) { out = 1f }
                    override fun onScaleEnd(detector: StandardScaleGestureDetector) {}
                    override fun onScale(detector: StandardScaleGestureDetector) {
                        if (m.cameraPosition.zoom > MIN_ZOOM + 0.05) return
                        out = (out * detector.scaleFactor).coerceAtMost(1f)
                        if (out < 0.7f) { out = 1f; space() }
                    }
                })
                m.addOnMapLongClickListener { press(listOf(it.latitude, it.longitude)); true }
                m.addOnMapClickListener { at ->
                    pick?.let { done ->
                        val here = listOf(at.latitude, at.longitude)
                        done(here, building(m, at, here))
                        return@addOnMapClickListener true
                    }
                    val p = m.projection.toScreenLocation(at)
                    // 48 dp around the finger.
                    val r = 24 * resources.displayMetrics.density
                    val hit = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), M_POI).firstNotNullOfOrNull { f ->
                        val g = f.geometry() as? Point ?: return@firstNotNullOfOrNull null
                        f.getStringProperty("icon")?.let { it to listOf(g.latitude(), g.longitude()) }
                    }
                    if (hit != null && mark(hit.first, hit.second)) return@addOnMapClickListener true
                    val id = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), M_SHOP).firstOrNull()?.getStringProperty("id")
                    id?.also { tap(it) } != null
                }
                m.addOnCameraMoveListener { net.solid(m, state.guiding); state.looked(m.cameraPosition) }
                m.addOnCameraIdleListener { net.solid(m, state.guiding); net.look(m, state.guiding) }
                state.density = resources.displayMetrics.density
                m.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) moved() }
                state.map = m
            }
        }
    }
    val life = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(life) {
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> {}
            }
        }
        life.addObserver(o)
        onDispose {
            life.removeObserver(o)
            if (life.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (life.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            state.map = null
            state.style = null
            view.onDestroy()
        }
    }
    Box(modifier) {
        AndroidView({ view }, Modifier.fillMaxSize().semantics { contentDescription = desc })
        MapNotes(state.inset, regions = net.local, online = net.wanted, imagery = net.imagery)
        Compass(state)
    }

    // Before the style, so that the first network tile already lands in the limited cache.
    if (onlineMap) LaunchedEffect(Unit) { limitCache(ctx) }

    LaunchedEffect(json) {
        style = null
        state.style = null
        view.getMapAsync { m ->
            m.setStyle(Style.Builder().fromJson(json)) { s ->
                icons(ctx, colors).forEach { (k, b) -> s.addImage(k, b) }
                style = s
                state.style = s
                net.loaded(s)
                net.solid(m, state.guiding)
                net.look(m)
            }
        }
    }
    fun put(id: String, json: String) { style?.getSourceAs<GeoJsonSource>(id)?.setGeoJson(json) }
    // A long route takes a while to write down; the picture must not wait for it.
    LaunchedEffect(style, routes) { val text = withContext(Dispatchers.Default) { routesJson(routes) }; put(SRC_ROUTES, text) }
    LaunchedEffect(style, marks) { put(SRC_PLACES, marksJson(marks)) }
    LaunchedEffect(style, vehicle, vehicleColour) {
        val density = ctx.resources.displayMetrics.density
        state.vehicle = VehicleLook { yaw, tilt -> vehicleBitmap(density, vehicle, vehicleColor(vehicleColour, colors), colors, yaw, tilt) }
    }
    LaunchedEffect(style, me) { if (me != null) state.me(me) }
    LaunchedEffect(style, traffic) { val text = withContext(Dispatchers.Default) { trafficJson(traffic) }; put(SRC_TRAFFIC, text) }
    LaunchedEffect(style, cameras) { val text = withContext(Dispatchers.Default) { camerasJson(cameras) }; put(SRC_CAMERAS, text) }
    LaunchedEffect(style, shops) { put(SRC_SHOPS, shopsJson(shops)) }
    LaunchedEffect(style, picked) { put(SRC_PICK, polygonJson(picked)) }
}

/** Only while the map is turned or tilted, and not during guidance, which turns it on purpose. */
@Composable
private fun BoxScope.Compass(state: MapState) {
    if (state.guiding || state.bearing == 0.0 && !state.tilted) return
    val d = LocalDensity.current
    val top = with(d) { maxOf(state.inset[1], WindowInsets.statusBars.getTop(this)).toDp() }
    MapButton(
        R.drawable.ic_north, stringResource(R.string.map_north), state::north,
        Modifier.align(Alignment.TopEnd).padding(top = top + 8.dp, end = with(d) { state.inset[2].toDp() } + 12.dp),
        turn = -state.bearing.toFloat(),
    )
}

private const val MIN_ZOOM = 1.5

/** Outline of the building under the finger, from the drawn tiles. */
private fun building(m: MapLibreMap, at: LatLng, here: LatLon): List<LatLon>? {
    val layers = m.style?.layers?.map { it.id }?.filter { it.startsWith("building@") }.orEmpty()
    if (layers.isEmpty()) return null
    val found = m.queryRenderedFeatures(m.projection.toScreenLocation(at), *layers.toTypedArray())
    val rings = found.flatMap { f ->
        when (val g = f.geometry()) {
            is Polygon -> listOfNotNull(g.coordinates().firstOrNull())
            is MultiPolygon -> g.coordinates().mapNotNull { it.firstOrNull() }
            else -> emptyList()
        }
    }.map { ring -> ring.map { listOf(it.latitude(), it.longitude()) } }
    return rings.firstOrNull { inside(it, here) }
}

/** Shows network tiles and building bodies depending on the view. MapLibre does not load invisible layers. */
internal class Shown {
    var allowed = false
    var boxes = emptyList<DoubleArray>()
    var satellite = false
    /** Whose aerial imagery is currently visible. */
    var imagery by mutableStateOf(emptyList<String>())
        private set
    var wanted by mutableStateOf(false)
        private set
    /** Part of a region is visible. */
    var local by mutableStateOf(false)
        private set
    private var style: Style? = null
    private var online = false
    private var solid = false

    fun loaded(s: Style) {
        style = s
        online = false
        solid = false
    }

    private var looked = 0L

    /** [often] while the camera moves with every frame: twice a second is enough then. */
    fun look(m: MapLibreMap, often: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (often && now - looked < 500) return
        looked = now
        val b = m.projection.visibleRegion.latLngBounds
        val view = doubleArrayOf(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast)
        local = touches(view, boxes)
        imagery = if (satellite) imageryCredits(view, m.cameraPosition.zoom) else emptyList()
        wanted = allowed && needsOnline(view, boxes)
        if (wanted == online) return
        online = wanted
        show({ it.endsWith(ONLINE) && !it.startsWith(SOLID) }, online)
        if (solid) show({ it == SOLID + ONLINE }, online)
    }

    fun solid(m: MapLibreMap, guiding: Boolean) {
        val on = guiding && m.cameraPosition.tilt >= 20
        if (on == solid) return
        solid = on
        show({ it.startsWith(SOLID) && (online || !it.endsWith(ONLINE)) }, on)
    }

    private fun show(which: (String) -> Boolean, on: Boolean) {
        val s = style?.takeIf { it.isFullyLoaded } ?: return
        val v = PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE)
        s.layers.filter { which(it.id) }.forEach { it.setProperties(v) }
    }
}

private val POI_KINDS = listOf("viewpoint", "beach", "park", "historic", "attraction", "water", "church", "art", "peak", "square", "cafe", "restaurant", "drinking_water", "toilets", "lighthouse", "bench")

/** Images for the map: location, destination as a signpost and one waymark per kind of place. */
internal fun icons(ctx: Context, c: SignColors): Map<String, Bitmap> {
    val dp = ctx.resources.displayMetrics.density
    fun paint(c: Color, shadow: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.toArgb(); if (shadow) setShadowLayer(0.01f, 0f, 1.5f, 0x4015181A) }
    fun stroke(c: Color, w: Float) = paint(c).apply { style = Paint.Style.STROKE; strokeWidth = w; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    fun bitmap(w: Float, h: Float = w, draw: Canvas.() -> Unit) = blank((w * dp).toInt(), (h * dp).toInt(), dp).also { Canvas(it).apply { scale(dp, dp) }.draw() }
    fun poly(vararg p: Float) = Path().apply { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]); close() }
    fun Canvas.icon(res: Int, x: Float, y: Float, size: Float, c: Color) = ctx.getDrawable(res)!!.mutate().run {
        setTint(c.toArgb()); setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt()); draw(this@icon)
    }
    val mark = poly(18f, 3f, 33f, 18f, 18f, 33f, 3f, 18f)
    fun poi(kind: String, passed: Boolean) = bitmap(36f) {
        val bg = if (passed) c.blaze else c.sheet
        drawPath(mark, paint(bg, true).apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3f; strokeJoin = Paint.Join.ROUND })
        drawPath(mark, stroke(c.ink, 1.8f)); icon(placeIcon(kind), 18f, 18f, 17f, if (passed) c.onBlaze else c.ink)
    }
    fun square(bg: Color, edge: Color) = bitmap(32f) {
        drawRoundRect(4f, 4f, 28f, 28f, 5f, 5f, paint(bg, true))
        drawRoundRect(4f, 4f, 28f, 28f, 5f, 5f, stroke(edge, 1.8f))
    }
    fun lines(vararg p: Float) = Path().apply { for (i in p.indices step 4) { moveTo(p[i], p[i + 1]); lineTo(p[i + 2], p[i + 3]) } }
    fun shop(k: ShopCategory) = square(c.sheet, c.ink).also { b ->
        Canvas(b).run {
            scale(dp, dp)
            val line = stroke(c.ink, 2f)
            when (k) {
                // Basket
                ShopCategory.SUPERMARKET -> { drawPath(poly(9f, 14f, 23f, 14f, 21f, 23f, 11f, 23f), line); drawPath(lines(12f, 14f, 15f, 9f, 20f, 14f, 17f, 9f), line) }
                // Bread with scores
                ShopCategory.BAKERY -> { drawRoundRect(8f, 12f, 24f, 22f, 5f, 5f, line); drawPath(lines(14f, 12f, 12f, 17f, 20f, 12f, 18f, 17f), line) }
                ShopCategory.PHARMACY -> drawPath(poly(13f, 9f, 19f, 9f, 19f, 13f, 23f, 13f, 23f, 19f, 19f, 19f, 19f, 23f, 13f, 23f, 13f, 19f, 9f, 19f, 9f, 13f, 13f, 13f), paint(c.ink))
                // Fuel pump
                ShopCategory.FUEL -> { drawRect(10f, 9f, 18f, 23f, line); drawPath(lines(10f, 14f, 18f, 14f, 18f, 17f, 22f, 19f, 22f, 19f, 22f, 11f), line) }
                ShopCategory.CHARGING -> drawPath(poly(18f, 7f, 10f, 18f, 15f, 18f, 14f, 25f, 22f, 14f, 17f, 14f), paint(c.ink))
                ShopCategory.PARKING -> drawText("P", 16f, 22.5f, paint(c.ink).apply { textSize = 18f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD })
                // Bag
                ShopCategory.OTHER -> { drawRect(10f, 13f, 22f, 23f, line); drawPath(lines(13f, 13f, 13f, 9f, 13f, 9f, 19f, 9f, 19f, 9f, 19f, 13f), line) }
            }
        }
    }
    fun traffic(k: TrafficKind) = when (k) {
        // Three vehicles one behind another.
        TrafficKind.JAM -> square(c.sheet, c.rowan).also { b ->
            Canvas(b).run { scale(dp, dp); for (y in listOf(9f, 14.5f, 20f)) drawRoundRect(10f, y, 22f, y + 3.5f, 1f, 1f, paint(c.ink)) }
        }
        TrafficKind.ROADWORKS -> bitmap(32f) {
            val t = poly(16f, 4f, 29f, 27f, 3f, 27f)
            drawPath(t, paint(c.blaze, true)); drawPath(t, stroke(c.onBlaze, 2f))
            drawPath(lines(10f, 23f, 20f, 14f, 17f, 23f, 22f, 23f), stroke(c.onBlaze, 2.5f))
        }
        // Two cars that have met.
        TrafficKind.ACCIDENT -> square(c.rowan, c.sheet).also { b ->
            Canvas(b).run {
                scale(dp, dp)
                for (a in listOf(-35f, 35f)) { save(); rotate(a, 16f, 16f); drawRoundRect(if (a < 0) 8f else 17f, 13f, if (a < 0) 15f else 24f, 19f, 1.5f, 1.5f, paint(c.sheet)); restore() }
                drawPath(lines(16f, 7f, 16f, 11f, 12f, 8f, 14f, 11f, 20f, 8f, 18f, 11f), stroke(c.sheet, 1.8f))
            }
        }
        TrafficKind.HAZARD -> bitmap(32f) {
            val t = poly(16f, 4f, 29f, 27f, 3f, 27f)
            drawPath(t, paint(c.blaze, true)); drawPath(t, stroke(c.onBlaze, 2f))
            drawPath(lines(16f, 12f, 16f, 19f, 16f, 23.4f, 16f, 23.6f), stroke(c.onBlaze, 2.8f))
        }
        TrafficKind.CLOSED -> square(c.rowan, c.sheet).also { b ->
            Canvas(b).run { scale(dp, dp); drawRoundRect(9f, 13.5f, 23f, 18.5f, 1f, 1f, paint(c.sheet)) }
        }
    }
    // Camera on a post that stands exactly on the spot.
    val camera = bitmap(34f, 40f) {
        drawRect(15.5f, 24f, 18.5f, 40f, paint(c.ink))
        drawRoundRect(3f, 6f, 31f, 27f, 4f, 4f, paint(c.ink, true))
        drawRoundRect(3f, 6f, 31f, 27f, 4f, 4f, stroke(c.sheet, 1.5f))
        drawRect(8f, 12f, 26f, 22f, stroke(c.sheet, 2f))
        drawRect(10f, 9.5f, 15f, 12f, paint(c.sheet))
        drawPath(poly(17f, 13.5f, 20.5f, 17f, 17f, 20.5f, 13.5f, 17f), paint(c.sheet))
    }
    return ShopCategory.entries.associate { "shop-${it.name}" to shop(it) } +
        TrafficKind.entries.associate { "traffic-${it.name}" to traffic(it) } +
        ("camera" to camera) + POI_KINDS.flatMap { listOf("poi-$it" to poi(it, false), "poi-$it-done" to poi(it, true)) }.toMap() + mapOf(
        "me" to meDot(dp, false, c.water, c),
        "me-dir" to meDot(dp, true, c.water, c),
        "start" to bitmap(22f) { drawRoundRect(4f, 4f, 18f, 18f, 3f, 3f, paint(c.sheet)); drawRoundRect(4f, 4f, 18f, 18f, 3f, 3f, stroke(c.ink, 3f)) },
        // A place of one's own, a stop on the way and the parked car stand on boards of their own.
        "saved" to square(c.blaze, c.ink).also { Canvas(it).run { scale(dp, dp); icon(R.drawable.ic_place, 16f, 16f, 18f, c.onBlaze) } },
        "stop" to square(c.blaze, c.ink).also { Canvas(it).run { scale(dp, dp); drawPath(poly(16f, 10f, 22f, 16f, 16f, 22f, 10f, 16f), paint(c.onBlaze)) } },
        "parked" to square(c.water, c.sheet).also { Canvas(it).run { scale(dp, dp); icon(R.drawable.ic_car, 16f, 16f, 19f, c.ground) } },
        // Where a turn is that one only looks at.
        "look" to bitmap(40f) { drawCircle(20f, 20f, 15f, stroke(c.sheet, 7f)); drawCircle(20f, 20f, 15f, stroke(c.ink, 3.5f)) },
        // Small signpost: the post stands exactly on the destination (bottom centre of the image).
        "pin" to bitmap(64f, 54f) {
            drawRoundRect(29.5f, 4f, 34.5f, 54f, 1.5f, 1.5f, paint(c.ink))
            val plate = poly(14f, 10f, 48f, 10f, 57f, 21f, 48f, 32f, 14f, 32f)
            drawPath(plate, paint(c.blaze).apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = 4f; strokeJoin = Paint.Join.ROUND })
            drawPath(poly(31f, 14f, 38f, 21f, 31f, 28f, 24f, 21f), paint(c.onBlaze))
        },
    )
}
