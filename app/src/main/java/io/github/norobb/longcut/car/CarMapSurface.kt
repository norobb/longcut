package io.github.norobb.longcut.car

import android.app.Presentation
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Surface
import android.view.View
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.map.Mark
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.GuideState
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Content of the map surface. Separate, so setup and teardown can be tested without MapLibre. */
interface MapPane {
    val view: View
    /** [area] is the part left free by the car's controls; [preview] counts only without guidance. */
    fun show(state: GuideState?, area: Rect, preview: List<Route>, places: List<Mark> = emptyList())
    fun style(dark: Boolean)
    /** Panned by hand, distance as in `GestureDetector.onScroll`. */
    fun scroll(dx: Float, dy: Float)
    fun zoom(factor: Float)
    /** Back to the own position. */
    fun centre()
    fun close()
}

/** Routes the car map shows while the driver chooses; nothing is being driven then. */
internal val carPreview = MutableStateFlow<List<Route>>(emptyList())
/** Places a list on the car's screen is about: a kind of place nearby or along the route. */
internal val carPlaces = MutableStateFlow<List<Mark>>(emptyList())
/** The last position the car's map got; the lists beside it measure from there. */
@Volatile internal var carHere: Fix? = null
/** Asks the map back to the own position. */
internal val carCentre = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
/** Zoom buttons of the car templates, as a factor like a pinch. */
internal val carZoom = MutableSharedFlow<Float>(extraBufferCapacity = 4)

/** Free of the car's own controls, also when hidden ones come back. An empty area means the car does not know it yet. */
internal fun freeArea(full: Rect, visible: Rect, stable: Rect) = Rect(full).apply {
    if (!visible.isEmpty) intersect(visible)
    if (!stable.isEmpty) intersect(stable)
}

/** Draws into the car's surface: a virtual display with a Presentation on it. */
class CarMapSurface(
    private val car: Context,
    private val pane: (Context) -> MapPane,
    private val cluster: Boolean = false,
    private val dark: () -> Boolean,
) : SurfaceCallback {
    private var display: VirtualDisplay? = null
    private var window: Presentation? = null
    internal var shown: MapPane? = null
        private set
    private var surface: Surface? = null
    private var full = Rect()
    private var visible = Rect()
    private var stable = Rect()
    private val area get() = freeArea(full, visible, stable)
    private var following: Job? = null
    private val scope = MainScope()
    private val preview get() = if (cluster) emptyList() else carPreview.value

    private val places get() = if (cluster) emptyList() else carPlaces.value

    init {
        if (!cluster) {
            scope.launch { carZoom.collect { shown?.zoom(it) } }
            scope.launch { carCentre.collect { shown?.centre() } }
        }
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        show(surfaceContainer.surface ?: return, surfaceContainer.width, surfaceContainer.height, surfaceContainer.dpi)
    }

    /** A new size means a new display: remove everything old, then build anew. */
    fun show(target: Surface, width: Int, height: Int, dpi: Int) {
        detach()
        if (!target.isValid || width <= 0 || height <= 0) return
        val next = car.getSystemService(DisplayManager::class.java)
            .createVirtualDisplay("longcut-map", width, height, dpi, target, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY) ?: return
        surface = target
        display = next
        val size = Rect(0, 0, width, height)
        // The car need not repeat its areas for a new surface of the same size, and may name them before the first one.
        if (!full.isEmpty && full != size) {
            visible = Rect()
            stable = Rect()
        }
        full = size
        val p = Presentation(car, next.display)
        val content = pane(p.context)
        p.setContentView(content.view)
        p.show()
        window = p
        shown = content
        content.style(dark())
        following = scope.launch { combine(Guide.state, carPreview, carPlaces) { s, _, _ -> s }.collect { content.show(it, area, preview, places) } }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        visible = Rect(visibleArea)
        shown?.show(Guide.state.value, area, preview, places)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        stable = Rect(stableArea)
        shown?.show(Guide.state.value, area, preview, places)
    }

    override fun onScroll(distanceX: Float, distanceY: Float) { shown?.scroll(distanceX, distanceY) }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) { shown?.zoom(scaleFactor) }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        // A late detach of the old surface must not hit the new one.
        if (surfaceContainer.surface === surface) detach()
    }

    fun restyle() { shown?.style(dark()) }

    fun detach() {
        following?.cancel()
        following = null
        shown?.close()
        shown = null
        window?.dismiss()
        window = null
        display?.release()
        display = null
        surface = null
    }

    fun close() {
        detach()
        scope.cancel()
    }
}
