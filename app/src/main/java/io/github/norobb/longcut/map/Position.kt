package io.github.norobb.longcut.map

import android.content.Context
import android.os.SystemClock
import android.provider.Settings.Global
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.canLocate
import io.github.norobb.longcut.data.compass
import io.github.norobb.longcut.nav.Aim
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.Track
import io.github.norobb.longcut.nav.aimOf
import io.github.norobb.longcut.nav.facing
import io.github.norobb.longcut.nav.turned
import kotlin.math.abs
import kotlinx.coroutines.delay

/** Thirty pictures a second look smooth and leave the battery alone; on foot fewer do. */
const val FRAME_MS = 33L
private const val SLOW_FRAME_MS = 60L

/** "Remove animations" is on: then the position steps from fix to fix. */
fun calm(ctx: Context) = Global.getFloat(ctx.contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** The marker worth drawing again: nobody sees less than this. */
fun moved(a: Me?, b: Me?): Boolean {
    if (a == null || b == null) return a != b
    val turn = if (a.bearing == null || b.bearing == null) a.bearing != b.bearing else abs(turned(a.bearing, b.bearing)) > 0.4
    return turn || meters(a.at, b.at) > 0.08 || abs(a.acc - b.acc) > 1 || a.vehicle != b.vehicle
}

/**
 * The own position between the fixes, frame by frame: during guidance what [guide] knows, else [here].
 * On foot and while nothing is guided it points where the phone points.
 */
@Composable
fun Position(map: MapState, guide: GuideState?, here: Fix?) {
    val ctx = LocalContext.current
    val life = LocalLifecycleOwner.current.lifecycle
    val glide = map.glide
    val calm = remember { calm(ctx) }
    val now by rememberUpdatedState(guide)
    val fix by rememberUpdatedState(here)
    var looking by remember { mutableStateOf<Double?>(null) }
    val byCompass = (guide == null || guide.session.profile == Profile.FOOT) && (guide?.fix ?: here) != null
    if (byCompass) LaunchedEffect(life) {
        life.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Each step would wake the drawing: a degree is as fine as the sensor gets.
            compass(ctx) { (now?.fix ?: fix)?.at }.collect { c ->
                val old = looking
                if (c == null || old == null || abs(turned(old, c)) >= 1) looking = c
            }
        }
    } else looking = null

    val route = guide?.session?.route
    val track = remember(route) { route?.let { Track(it.line) } }
    // A new route alone tells nothing new about where one is; the next fix does.
    LaunchedEffect(guide?.seenAt, guide == null, here.takeIf { guide == null }, looking) {
        val t = SystemClock.elapsedRealtime()
        val g = now
        // Without movement each fix is shown as it is, not on the way there.
        if (calm) glide.clear()
        if (g != null) {
            val aim = track?.let { aimOf(g, it) } ?: return@LaunchedEffect
            val foot = g.session.profile == Profile.FOOT
            map.side = facing(g.fix?.bearing, g.fix?.speed, looking, inCar = false).takeIf { foot && looking != null }
            glide.aim(aim, t)
        } else {
            map.side = null
            val f = fix ?: return@LaunchedEffect glide.clear()
            if (!canLocate(ctx)) return@LaunchedEffect glide.clear()
            glide.aim(Aim(f.at, facing(f.bearing, f.speed, looking, inCar = false), (f.speed ?: 0.0).takeIf { f.bearing != null && it > 2 } ?: 0.0, f.elapsedMs), t)
        }
        map.wake.trySend(Unit)
    }

    LaunchedEffect(map) {
        var drawn: Me? = null
        while (true) {
            val t = withFrameMillis { SystemClock.elapsedRealtime() }
            val g = now
            val car = g?.session?.profile == Profile.CAR
            val pose = glide.pose(t)
            val me = pose?.let { p ->
                val acc = (g?.fix ?: fix)?.acc ?: 0.0
                Me(p.at, acc, map.side ?: p.heading, g != null && car)
            }
            if (moved(drawn, me) || me != null && !map.marked) { map.me(me, turn = false); drawn = me }
            if (pose != null) map.onPose?.invoke(pose, t)
            map.turnVehicle()
            if (calm) { map.wake.receive(); continue }
            if (glide.still(t) && map.onPose == null || pose == null) map.wake.receive()
            else delay((if (g == null || g.session.profile == Profile.FOOT) SLOW_FRAME_MS else FRAME_MS) - 8)
        }
    }
}
