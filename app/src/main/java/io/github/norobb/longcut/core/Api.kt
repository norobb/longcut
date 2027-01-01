package io.github.norobb.longcut.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.ExperimentalSerializationApi

// Mirror of core/src/api.rs. Names and meaning are documented there.

/** [latitude, longitude] in degrees. */
typealias LatLon = List<Double>

@Serializable
enum class Profile {
    @SerialName("foot") FOOT,
    @SerialName("bike") BIKE,
    @SerialName("scooter") SCOOTER,
    @SerialName("car") CAR,
}

@Serializable
enum class Kind {
    @SerialName("scenic") SCENIC,
    @SerialName("balanced") BALANCED,
    @SerialName("direct") DIRECT,
    @SerialName("round") ROUND,
}

/** Index of the features in `Seg.f` and in the taste, like `format::feat`. */
object Feat {
    const val SEA = 0
    const val WATER = 1
    const val GREEN = 2
    const val FOREST = 3
    const val HISTORIC = 4
    const val VIEW = 5
    const val QUIET = 6
    const val TREE_SHADE = 7
    const val CANYON = 8
    const val LIVELY = 9
    const val REMOTE = 10
    const val UGLY = 11
    const val COUNT = 12
}

/** Roads to stay off, `Avoid` in `core/src/api.rs`. */
@Serializable
enum class Avoid {
    @SerialName("toll") TOLL,
    @SerialName("motorway") MOTORWAY,
    @SerialName("ferry") FERRY,
    @SerialName("unpaved") UNPAVED,
    @SerialName("stairs") STAIRS;

    fun fits(profile: Profile) = if (profile == Profile.CAR) this != STAIRS else this != TOLL && this != MOTORWAY
}

@Serializable
data class RouteReq(
    val from: LatLon,
    val to: LatLon,
    val profile: Profile,
    val taste: List<Float>,
    val time: Long,
    @SerialName("max_s") val maxS: Double? = null,
    val only: Kind? = null,
    val heading: Double? = null,
    /** Current traffic situation, affects only the car. Older cores ignore it. */
    val live: List<Live> = emptyList(),
    /** Waypoints in this order, at most 10. */
    val via: List<LatLon> = emptyList(),
    val avoid: List<Avoid> = emptyList(),
    /** Offset of local time to UTC, filled in by [Core]: opening hours of gates and parks count with it. */
    @SerialName("tz_s") val tzS: Int? = null,
)

/** [line] is the running route or a piece of it, untouched; with stops ahead ask once for each piece between them. At most 200 points in [at]. */
@Serializable
data class DetoursReq(
    val profile: Profile,
    val time: Long,
    val line: List<LatLon>,
    val at: List<LatLon>,
    val live: List<Live> = emptyList(),
    val avoid: List<Avoid> = emptyList(),
    /** As in [RouteReq]. */
    @SerialName("tz_s") val tzS: Int? = null,
)

/** Traffic jam or closure as a line in driving direction. */
@Serializable
data class Live(
    val line: List<LatLon>,
    val closed: Boolean = false,
    @SerialName("delay_s") val delayS: Double = 0.0,
    /** Counts when a way is chosen, never as time. */
    @SerialName("weight_s") val weightS: Double = 0.0,
)

/** A whole trip as it travels in a link (`core/src/share.rs`). Its segments carry no scenery features. */
@Serializable
data class SharedTrip(val route: Route, val profile: Profile, val title: String = "")

/** Without `fromM`/`toM` the whole route. */
@Serializable
data class ShareReq(
    val route: Route,
    val profile: Profile,
    val title: String = "",
    @SerialName("from_m") val fromM: Double? = null,
    @SerialName("to_m") val toM: Double? = null,
)

@Serializable
data class Code(val code: String)

/** Only the line of the route counts. */
@Serializable
data class Line(val line: List<LatLon>)

@Serializable
data class CameraReq(val bbox: List<Double>? = null, val route: Line? = null)

@Serializable
enum class CameraType {
    @SerialName("fixed") FIXED,
    @SerialName("red_light") RED_LIGHT,
    @SerialName("section") SECTION,
}

/** `kmh` 0 = unknown, `m` from the start only for requests with a route. */
@Serializable
data class Camera(val at: LatLon, val kmh: Int = 0, val kind: CameraType = CameraType.FIXED, val dir: Int? = null, val m: Double? = null,
    /** Section control: where it ends, and that in metres along the route. Only listed ones know; the core has the start alone. */
    val end: LatLon? = null, val endM: Double? = null,
)

/** `kmh` 255 = no limit, 0 = not specified. */
@Serializable
data class Speed(val m: Double, val kmh: Int, val assumed: Boolean = false)

@Serializable
data class RoundReq(
    val from: LatLon,
    val profile: Profile,
    val taste: List<Float>,
    val time: Long,
    @SerialName("dur_s") val durS: Double,
    val seed: Int = 0,
    val live: List<Live> = emptyList(),
    val avoid: List<Avoid> = emptyList(),
    /** As in [RouteReq]. */
    @SerialName("tz_s") val tzS: Int? = null,
)

@Serializable
data class Route(
    val kind: Kind,
    @SerialName("dur_s") val durS: Double,
    @SerialName("len_m") val lenM: Double,
    @SerialName("up_m") val upM: Double,
    @SerialName("down_m") val downM: Double,
    val beauty: Double,
    val line: List<LatLon>,
    val segs: List<Seg>,
    val why: List<Why> = emptyList(),
    val pois: List<RoutePoi> = emptyList(),
    val steps: List<Step> = emptyList(),
    val warn: List<Warn> = emptyList(),
)

@Serializable
data class Seg(
    val i: Int,
    val beauty: Int,
    @SerialName("len_m") val lenM: Double,
    @SerialName("dur_s") val durS: Double,
    val push: Boolean = false,
    val steps: Boolean = false,
    val f: List<Int>,
    /** Part of [durS] that is traffic as known when planning. */
    @SerialName("jam_s") val jamS: Double = 0.0,
)

@Serializable
data class Why(val k: String, val m: Double)

@Serializable
data class RoutePoi(
    val at: LatLon,
    val m: Double,
    @SerialName("off_m") val offM: Double,
    val kind: String,
    val name: String,
    val rank: Int,
)

@Serializable
enum class Turn {
    @SerialName("depart") DEPART,
    @SerialName("straight") STRAIGHT,
    @SerialName("slight_left") SLIGHT_LEFT,
    @SerialName("left") LEFT,
    @SerialName("sharp_left") SHARP_LEFT,
    @SerialName("slight_right") SLIGHT_RIGHT,
    @SerialName("right") RIGHT,
    @SerialName("sharp_right") SHARP_RIGHT,
    @SerialName("u_turn") U_TURN,
    @SerialName("roundabout") ROUNDABOUT,
    @SerialName("steps_up") STEPS_UP,
    @SerialName("steps_down") STEPS_DOWN,
    @SerialName("push") PUSH,
    @SerialName("ride") RIDE,
    @SerialName("ferry") FERRY,
    @SerialName("arrive") ARRIVE,
}

@Serializable
data class Step(
    val i: Int,
    val m: Double,
    val turn: Turn,
    val name: String = "",
    val `class`: Int = 0,
    val exit: Int = 0,
    /** Roundabout: degrees driven around it, 90 = right, 180 = straight on, 270 = left; 0 = not known. */
    val angle: Int = 0,
    /** Metres from the entry of the roundabout to its exit. */
    @SerialName("ring_m") val ringM: Double = 0.0,
    /** Number of the motorway exit; the core delivers it only with the car. */
    @SerialName("exit_ref") val exitRef: String? = null,
    /** Signpost, otherwise empty. */
    val destination: String = "",
    /** Car only: speed limits up to the next step. */
    val speeds: List<Speed> = emptyList(),
)

@Serializable
enum class Warn {
    @SerialName("danger") DANGER,
    @SerialName("dark") DARK,
    @SerialName("stairs") STAIRS,
    @SerialName("push") PUSH,
    @SerialName("ferry") FERRY,
    @SerialName("mountain") MOUNTAIN,
    @SerialName("far_snap") FAR_SNAP,
    @SerialName("late") LATE,
    @SerialName("closed") CLOSED,
    /** Instead of [DARK] when it rests on ways without a `lit` tag. */
    @SerialName("dark_estimated") DARK_ESTIMATED,
}

@Serializable
data class Routes(
    val routes: List<Route>, val gap: Double = 0.0, val ms: Double = 0.0, val region: String = "",
    /** Index in `via`: skipped stops. */
    @SerialName("skipped_via") val skippedVia: List<Int> = emptyList(),
)

@Serializable
enum class Err {
    @SerialName("roads") ROADS,
    @SerialName("outside_region") OUTSIDE_REGION,
    @SerialName("no_way_start") NO_WAY_START,
    @SerialName("no_way_end") NO_WAY_END,
    @SerialName("no_route") NO_ROUTE,
    @SerialName("too_close") TOO_CLOSE,
    @SerialName("too_far") TOO_FAR,
    @SerialName("bad_request") BAD_REQUEST,
    @SerialName("internal") INTERNAL,
}

@Serializable
data class SearchReq(val q: String, val near: LatLon? = null, val limit: Int = 20)

@Serializable
data class Hit(
    val name: String,
    val area: String = "",
    val kind: String = "",
    val at: LatLon,
    @SerialName("dist_m") val distM: Double? = null,
    /** Identifier for `place`, only on entries with details; valid only for the loaded region. */
    val id: String? = null,
    /** Part of the query that is missing in the map package, such as the house number. */
    val missing: String? = null,
    /** An essential query word matches nothing here ("Hamburg" for a town hall in Dénia). */
    val partial: Boolean = false,
    @SerialName("country_code") val countryCode: String? = null,
)

@Serializable
data class PlacesReq(
    val at: LatLon,
    /** Category (`bakery`) or OSM value (`shop=convenience`), empty = all. */
    val cat: String = "",
    @SerialName("open_at") val openAt: Long? = null,
    val time: Long? = null,
    @SerialName("tz_s") val tzS: Int = 0,
    val limit: Int = 50,
    /** South, west, north, east. */
    val bbox: List<Double>? = null,
)

@Serializable
data class Status(val open: Open, val next: String? = null)

@Serializable
data class PlaceReq(val id: String, val time: Long? = null, @SerialName("tz_s") val tzS: Int = 0)

@Serializable
enum class Open {
    @SerialName("open") OPEN,
    @SerialName("closed") CLOSED,
    @SerialName("unknown") UNKNOWN,
}

/** Empty strings: not given in OSM. */
@Serializable
data class Place(
    val id: String,
    val name: String = "",
    val kind: String = "",
    val sub: String = "",
    val area: String = "",
    val at: LatLon,
    @SerialName("dist_m") val distM: Double? = null,
    val addr: String = "",
    val brand: String = "",
    @SerialName("opening_hours") val openingHours: String = "",
    val phone: String = "",
    val website: String = "",
    val wheelchair: String = "",
    val open: Open? = null,
    /** Next change in local time, `JJJJ-MM-TTThh:mm`. */
    val next: String? = null,
)

/** Details of a loaded region (`format::Meta`). */
@Serializable
data class Meta(
    val id: String,
    val name: String,
    val country: String = "",
    /** South, west, north, east. */
    val bbox: List<Double>,
    @SerialName("osm_date") val osmDate: String = "",
    val attribution: List<String> = emptyList(),
)

@Serializable
data class Sun(val az: Double, val alt: Double, val sunset: Long? = null)

@Serializable
data class Fix(
    val at: LatLon,
    val acc: Double,
    val t: Long,
    val speed: Double? = null,
    val bearing: Double? = null,
    /** `SystemClock.elapsedRealtime` of the measurement: the wall clock can jump. Not passed to the core. */
    @Transient val elapsedMs: Long = 0,
)

@Serializable
data class NavState(
    val m: Double = 0.0,
    @SerialName("off_since") val offSince: Long? = null,
    @SerialName("last_t") val lastT: Long = 0,
    @SerialName("said_step") val saidStep: Int = 0,
    @SerialName("said_stage") val saidStage: Int = 0,
    @SerialName("said_poi") val saidPoi: Int = 0,
    @SerialName("walked_m") val walkedM: Double = 0.0,
    val started: Long = 0,
    val arrived: Boolean = false,
    val pace: Double = 1.0,
    @SerialName("last_at") val lastAt: LatLon? = null,
    @SerialName("mark_t") val markT: Long = 0,
    @SerialName("mark_m") val markM: Double = 0.0,
    @SerialName("peak_m") val peakM: Double = 0.0,
    val weak: Boolean = false,
    /** Smoothed measured speed in m/s. */
    val speed: Double? = null,
    /** Standing without a break since then. */
    @SerialName("still_since") val stillSince: Long? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("e")
sealed interface NavEvent {
    @Serializable @SerialName("turn")
    data class TurnAhead(val step: Int, val stage: Int, @SerialName("dist_m") val distM: Double) : NavEvent
    @Serializable @SerialName("poi")
    data class PoiAhead(val idx: Int, @SerialName("dist_m") val distM: Double) : NavEvent
    @Serializable @SerialName("off_route") data object OffRoute : NavEvent
    @Serializable @SerialName("back_on_route") data object BackOnRoute : NavEvent
    @Serializable @SerialName("weak_gps") data object WeakGps : NavEvent
    @Serializable @SerialName("arrived") data object Arrived : NavEvent
}

@Serializable
data class NavView(
    val at: LatLon,
    val bearing: Double,
    @SerialName("off_route") val offRoute: Boolean = false,
    @SerialName("off_m") val offM: Double = 0.0,
    val step: Int,
    @SerialName("step_dist_m") val stepDistM: Double,
    @SerialName("left_m") val leftM: Double,
    @SerialName("left_s") val leftS: Double,
    val events: List<NavEvent> = emptyList(),
    val state: NavState = NavState(),
    /** Part of [leftS] that is traffic as known when planning. */
    @SerialName("jam_s") val jamS: Double = 0.0,
    /** Part of [leftS] that the present slowness adds. */
    @SerialName("slow_s") val slowS: Double = 0.0,
    /** What [withJam] has put on top of the core's [leftS]. */
    @Transient val addedS: Double = 0.0,
) {
    /**
     * [leftS] with the traffic known now in place of the planned one; `null` where nothing is known. [hereS] of it is
     * the jam one stands in: the slow pace there and its report tell of the same delay, so only the larger counts.
     */
    fun withJam(nowS: Int?, hereS: Int = 0): NavView {
        var add = if (nowS == null) 0.0 else nowS - jamS
        // shortcut: judged by the change along the whole way, so a jam gone far ahead hides a new one here; then the core
        // would have to tell the planned jam at this place.
        if (add > 0) add -= minOf(add, slowS, hereS.toDouble())
        return copy(leftS = leftS - addedS + add, addedS = add)
    }
}
