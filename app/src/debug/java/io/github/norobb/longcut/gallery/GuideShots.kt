package io.github.norobb.longcut.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.NavView
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Speed
import io.github.norobb.longcut.live.AlertStage
import io.github.norobb.longcut.live.CameraAlert
import io.github.norobb.longcut.live.CameraDirection
import io.github.norobb.longcut.live.CameraKind
import io.github.norobb.longcut.live.CameraPoint
import io.github.norobb.longcut.nav.Offer
import io.github.norobb.longcut.data.Session
import io.github.norobb.longcut.map.MapState
import io.github.norobb.longcut.map.Me
import io.github.norobb.longcut.map.pointAt
import io.github.norobb.longcut.map.running
import io.github.norobb.longcut.nav.GuideState
import io.github.norobb.longcut.nav.heading
import io.github.norobb.longcut.ui.guide.FollowCamera
import io.github.norobb.longcut.ui.guide.GuideContent

/** Guidance `m` metres after the start of the most scenic sample route. */
@Composable
private fun Guided(
    m: Double,
    kind: String = "scenic",
    off: Boolean = false,
    waiting: Boolean = false,
    following: Boolean = true,
    armed: Boolean = false,
    speed: Double? = null,
    online: Boolean = false,
    profile: Profile = Profile.FOOT,
    look2: Int? = null,
    change: (GuideState) -> GuideState = { it },
) {
    val route = Fake.ROUTES.getValue(kind)
    val at = running(route.line)
    val on = pointAt(route.line, at, m)
    val look = heading(on, pointAt(route.line, at, m + 25))
    val here = if (off) listOf(on[0] + 0.0005, on[1] + 0.0004) else on
    val step = route.steps.indexOfFirst { it.m > m }.let { if (it < 0) route.steps.lastIndex else it }
    val left = route.lenM - m
    val view = NavView(on, look, off, if (off) 64.0 else 0.0, step, route.steps[step].m - m, left, left / 1.3, state = NavState(m = m))
    val s = change(GuideState(Session(route, profile, Fake.HITS[0], null, 0), view.takeUnless { waiting }, fix = Fix(here, 8.0, 0, speed), heading = look))
    val map = remember { MapState(on, 16.0) }
    var inset by remember { mutableStateOf<List<Int>?>(null) }
    MapBackdrop(listOf(route), from = m, me = Me(here, 8.0, look), state = map, online = online) {
        FollowCamera(map, s, following, inset)
        // Fixed time of day, so the images stay comparable.
        GuideContent(s, following, {}, {}, {}, { inset = it }, now = 1_766_660_000_000, armed = armed, look = look2)
    }
}

/** Sample route with speed limit and signpost, as the core delivers it for the car. */
private fun GuideState.car(limit: Int = 50, assumed: Boolean = false) = copy(
    session = session.copy(route = session.route.copy(steps = session.route.steps.map { it.copy(speeds = listOf(Speed(it.m, limit, assumed)), destination = "Xàbia;Puerto") })),
)

val guideShots: Shots = mapOf(
    // From above shortly before a turn, otherwise tilted looking ahead.
    "guide-turn" to { Guided(682.0, speed = 1.4) },
    "guide-ahead" to { Guided(420.0, speed = 1.4) },
    "guide-wait" to { Guided(0.0, waiting = true) },
    "guide-straight" to { Guided(420.0) },
    "guide-soon" to { Guided(640.0) },
    "guide-now" to { Guided(690.0) },
    "guide-then" to { Guided(860.0) },
    "guide-poi" to { Guided(830.0, following = false) },
    "guide-push" to { Guided(1050.0, profile = Profile.BIKE) { s -> s.copy(session = s.session.copy(route = s.session.route.copy(segs = s.session.route.segs.map { it.copy(push = true) }))) } },
    "guide-off" to { Guided(1180.0, off = true) },
    "guide-reroute" to { Guided(1180.0, off = true) { it.copy(rerouting = true) } },
    "guide-weak" to { Guided(1500.0) { it.copy(weakGps = true, voice = false) } },
    // Car: speed and limit, speed camera ahead, suggestion on a traffic jam.
    "guide-camera" to { Guided(640.0, speed = 16.0, profile = Profile.CAR) { s -> s.car().copy(alert = CameraAlert(CameraPoint("a", 820.0, 30, CameraKind.Fixed, CameraDirection.Both), 180.0, AlertStage.Early, true, false)) } },
    "guide-offer" to { Guided(420.0, speed = 8.0, profile = Profile.CAR) { s -> s.car().copy(offer = Offer(480, false)) } },
    "guide-limit" to { Guided(420.0, speed = 36.0, following = false, profile = Profile.CAR) { it.car(120) } },
    "guide-limit-none" to { Guided(420.0, speed = 36.0, profile = Profile.CAR) { it.car(255) } },
    "guide-limit-assumed" to { Guided(420.0, speed = 13.0, profile = Profile.CAR) { it.car(assumed = true) } },
    "guide-look" to { Guided(420.0, following = false, look2 = 3) },
    "guide-end" to { Guided(1500.0, armed = true) },
)
