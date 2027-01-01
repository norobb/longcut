//! One interface for phone (JNI) and server (HTTP): JSON in, JSON out.
//! Replies are `{"ok": …}` or `{"err": "<code>"}`; texts are only made in the app.

use serde::{Deserialize, Serialize};

/// [latitude, longitude] in degrees.
pub type LatLon = [f64; 2];

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum Profile {
    #[default]
    Foot,
    Bike,
    Scooter,
    Car,
}

/// Road features to keep away from: a strong surcharge, not a ban.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Avoid {
    Toll,
    Motorway,
    Ferry,
    /// Gravel, ground and sand; compacted is fine.
    Unpaved,
    /// For a stroller, luggage or a bike one would have to carry.
    Stairs,
}

/// Personal weights, −1..=1 per feature (index as in `format::feat`), 0 = neutral.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Default)]
#[serde(default)]
pub struct Taste(pub [f32; crate::format::feat::COUNT]);

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct RouteReq {
    pub from: LatLon,
    pub to: LatLon,
    /// Via points in this order, at most 10.
    pub via: Vec<LatLon>,
    pub profile: Profile,
    pub taste: Taste,
    /// Start time in Unix seconds; decides shade, sunset and night rules.
    pub time: i64,
    /// Time until the wanted arrival in seconds (upper bound for all routes except `direct`).
    pub max_s: Option<f64>,
    /// When rerouting on the way: deliver only this kind.
    pub only: Option<Kind>,
    /// Direction of driving or walking in degrees, avoids U-turns when rerouting.
    pub heading: Option<f64>,
    /// Current traffic, only affects cars.
    pub live: Vec<Live>,
    /// Also send it when rerouting.
    pub avoid: Vec<Avoid>,
    /// Offset of local time to UTC in seconds; without it opening hours of gates and parks do not count.
    pub tz_s: Option<i32>,
}

/// Jam or closure: a line in the direction of travel.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct Live {
    pub line: Vec<LatLon>,
    pub closed: bool,
    /// Time lost over the whole line in seconds.
    pub delay_s: f64,
    /// Seconds the line counts for more when a way is chosen, without being part of any duration.
    pub weight_s: f64,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct RoundReq {
    pub from: LatLon,
    pub profile: Profile,
    pub taste: Taste,
    pub time: i64,
    /// Wanted duration in seconds.
    pub dur_s: f64,
    /// Other number = other suggestion.
    pub seed: u32,
    pub live: Vec<Live>,
    pub avoid: Vec<Avoid>,
    /// As in `RouteReq`.
    pub tz_s: Option<i32>,
}

/// Speed cameras in a viewport `[south, west, north, east]` or along a route.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct CameraReq {
    pub bbox: Option<[f64; 4]>,
    pub route: Option<Line>,
}

/// Of a `Route` only the line counts here.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct Line {
    pub line: Vec<LatLon>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Camera {
    pub at: LatLon,
    /// Enforced speed in km/h, 0 = unknown.
    pub kmh: u8,
    pub kind: CameraKind,
    /// Monitored direction of travel in degrees, `None` = unknown.
    pub dir: Option<u16>,
    /// Meters from the start, only for requests with a route.
    pub m: Option<f64>,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum CameraKind {
    Fixed,
    RedLight,
    Section,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    Scenic,
    Balanced,
    Direct,
    Round,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Route {
    pub kind: Kind,
    pub dur_s: f64,
    pub len_m: f64,
    pub up_m: f64,
    pub down_m: f64,
    /// Time-weighted beauty 0..=100 (by personal taste).
    pub beauty: f64,
    pub line: Vec<LatLon>,
    /// Sections of equal properties, covering `line` without gaps.
    pub segs: Vec<Seg>,
    /// Verifiable reasons, most important first.
    pub why: Vec<Why>,
    pub pois: Vec<RoutePoi>,
    pub steps: Vec<Step>,
    /// Notes the user must know before setting off.
    pub warn: Vec<Warn>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Seg {
    /// Index of the first point in `line`; the end is the start of the next section.
    pub i: u32,
    /// 0..=100
    pub beauty: u8,
    pub len_m: f32,
    pub dur_s: f32,
    /// Part of `dur_s` that is traffic as known when planning.
    #[serde(default)]
    pub jam_s: f32,
    /// Bike/e-scooter: push here.
    pub push: bool,
    pub steps: bool,
    /// Features 0..=255 as in the edge (for learning and display).
    pub f: [u8; crate::format::feat::COUNT],
}

/// Stretch on which a feature is clearly present.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Why {
    /// `sea`, `promenade`, `water`, `forest`, `green`, `historic`, `view`, `quiet`, `shade`, `lit`,
    /// `lit_estimated` (more than a tenth of it on ways without a `lit` tag)
    pub k: String,
    pub m: f64,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct RoutePoi {
    pub at: LatLon,
    /// Meters from the start where the route is closest.
    pub m: f64,
    /// Distance to the route in meters.
    pub off_m: f64,
    /// `format::PoiKind` in snake_case.
    pub kind: String,
    pub name: String,
    pub rank: u8,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Turn {
    Depart,
    Straight,
    SlightLeft,
    Left,
    SharpLeft,
    SlightRight,
    Right,
    SharpRight,
    UTurn,
    Roundabout,
    /// Stairs begin.
    StepsUp,
    StepsDown,
    /// Push from here, or ride again.
    Push,
    Ride,
    Ferry,
    Arrive,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Step {
    /// Point in `line` where to act.
    pub i: u32,
    pub m: f64,
    pub turn: Turn,
    /// Name of the way after it, else empty.
    pub name: String,
    /// Way class after it (`format::Class` as a number), for announcements without names.
    pub class: u8,
    /// Roundabout exit, 0 = none.
    pub exit: u8,
    /// Roundabout: degrees driven around it, 90 = right, 180 = straight on, 270 = left, 360 = back; 0 = not known.
    #[serde(default)]
    pub angle: u16,
    /// Metres from the entry of the roundabout to its exit.
    #[serde(default)]
    pub ring_m: f32,
    /// Exit number (`junction:ref`), else empty.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub exit_ref: String,
    /// Signpost, else empty.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub destination: String,
    /// Car only: speed limits up to the next step.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub speeds: Vec<Speed>,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
pub struct Speed {
    /// Meters from the start from which this applies.
    pub m: f64,
    /// km/h, 255 = unlimited, 0 = not given (ferry).
    pub kmh: u8,
    /// National default, no tagged limit.
    pub assumed: bool,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Warn {
    /// A section on a road without sidewalk or cycleway could not be avoided.
    Danger,
    /// Partly unlit at night.
    Dark,
    Stairs,
    Push,
    Ferry,
    /// Mountain path (sac_scale 2 or higher).
    Mountain,
    /// Start or destination is more than 50 m from the nearest way.
    FarSnap,
    /// The upper bound `max_s` cannot be met even directly.
    Late,
    /// Leads through a gate or park that is closed by then, and there was no way around.
    Closed,
    /// Instead of `Dark` when it rests on ways without a `lit` tag.
    DarkEstimated,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct Routes {
    /// No duplicates: if two kinds are equal, the later one is dropped.
    pub routes: Vec<Route>,
    /// Proven upper bound of the gap to the optimum, 0.02 = 2 %.
    pub gap: f64,
    pub ms: f64,
    /// Region that did the computing.
    pub region: String,
    /// Via points (index in `via`) that were skipped: no way within 500 m or not reachable.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub skipped_via: Vec<u32>,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Err {
    /// Start or destination is outside all loaded regions.
    OutsideRegion,
    /// No way near the start or the destination.
    NoWayStart,
    NoWayEnd,
    NoRoute,
    /// Start and destination are practically the same point.
    TooClose,
    /// Too long for this device; the server can help.
    TooFar,
    BadRequest,
    /// Internal error.
    Internal,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct SearchReq {
    pub q: String,
    /// Reference point for proximity.
    pub near: Option<LatLon>,
    pub limit: u32,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Hit {
    /// Id for `place`; only for entries with details.
    pub id: Option<String>,
    pub name: String,
    /// Town or district, else empty.
    pub area: String,
    /// `address`, `street`, `place`, `coordinate` or a category like `beach`, `cafe`, `station`.
    pub kind: String,
    pub at: LatLon,
    pub dist_m: Option<f64>,
    /// Requested house number that this street lacks in the map; the app can look it up online.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub missing: Option<String>,
    /// An essential query word matches nothing here ("Hamburg" for a town hall in Dénia).
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub partial: bool,
}

/// Points of a rough way from start to destination, in order.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct GapReq {
    pub profile: Profile,
    pub line: Vec<LatLon>,
}

/// How much longer the way gets with a stop at each point: leave the route, go there, come back to it.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct DetoursReq {
    pub profile: Profile,
    pub time: i64,
    /// Line of a route this core gave, or a part of it, also from a link. With stops ahead ask once for each piece between them:
    /// coming back behind a stop would save the way to it.
    pub line: Vec<LatLon>,
    /// At most 200.
    pub at: Vec<LatLon>,
    /// These three as in `RouteReq`.
    pub live: Vec<Live>,
    pub avoid: Vec<Avoid>,
    pub tz_s: Option<i32>,
}

// ---- Places ----

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct PlacesReq {
    /// The nearest first.
    pub at: LatLon,
    /// South, west, north, east.
    pub bbox: Option<[f64; 4]>,
    /// Category (`cafe`, `fuel`, `shop`) or OSM value (`books`, `shop=books`), empty = all.
    pub cat: String,
    /// Only what is certainly open at this Unix time.
    pub open_at: Option<i64>,
    /// Time for which `open` is computed; without it `open_at` applies.
    pub time: Option<i64>,
    /// Offset of local time to UTC in seconds.
    pub tz_s: i32,
    pub limit: u32,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct PlaceReq {
    pub id: String,
    pub time: Option<i64>,
    pub tz_s: i32,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Open {
    Open,
    Closed,
    Unknown,
}

/// Empty texts: not given in OSM.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Place {
    pub id: String,
    pub name: String,
    pub kind: String,
    /// OSM kind, such as `shop=books`.
    pub sub: String,
    pub area: String,
    pub at: LatLon,
    pub dist_m: Option<f64>,
    pub addr: String,
    pub brand: String,
    pub opening_hours: String,
    pub phone: String,
    /// Always begins with `http://` or `https://`.
    pub website: String,
    /// `yes`, `limited`, `no` or empty.
    pub wheelchair: String,
    /// Only if the request names a time.
    pub open: Option<Open>,
    /// Next open/closed change in local time, `YYYY-MM-DDThh:mm`.
    pub next: Option<String>,
}

// ---- Guidance ----

#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default)]
#[serde(default)]
pub struct Fix {
    pub at: LatLon,
    /// Accuracy in meters (68 %).
    pub acc: f64,
    /// Unix time in milliseconds.
    pub t: i64,
    pub speed: Option<f64>,
    pub bearing: Option<f64>,
}

/// Everything needed to carry on after the process ended (besides the route itself).
#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub struct NavState {
    pub m: f64,
    pub off_since: Option<i64>,
    pub last_t: i64,
    /// Last announced step and stage, so nothing comes twice.
    pub said_step: u32,
    pub said_stage: u8,
    pub said_poi: u32,
    pub walked_m: f64,
    pub started: i64,
    pub arrived: bool,
    /// Measured pace relative to the plan, 1 = as planned.
    pub pace: f64,
    /// Mark of the last real movement: place, time and progress.
    pub last_at: Option<LatLon>,
    pub mark_t: i64,
    pub mark_m: f64,
    /// Farthest progress since the last jump.
    pub peak_m: f64,
    /// `WeakGps` was reported.
    pub weak: bool,
    /// Smoothed GPS speed in m/s, if the device provides one.
    pub speed: Option<f64>,
    /// Standing without a break since then.
    pub still_since: Option<i64>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "e", rename_all = "snake_case")]
pub enum NavEvent {
    /// `stage` 1 = advance notice, 2 = now.
    Turn { step: u32, stage: u8, dist_m: f64 },
    /// Beautiful spot just ahead.
    Poi { idx: u32, dist_m: f64 },
    OffRoute,
    BackOnRoute,
    WeakGps,
    Arrived,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct NavView {
    pub at: LatLon,
    /// Viewing direction along the route in degrees.
    pub bearing: f64,
    pub off_route: bool,
    pub off_m: f64,
    /// Index of the next step.
    pub step: u32,
    pub step_dist_m: f64,
    pub left_m: f64,
    pub left_s: f64,
    /// Part of `left_s` that is traffic as known when planning; replace it by what is known now.
    #[serde(default)]
    pub jam_s: f64,
    /// Part of `left_s` that the present slowness adds; a report of the jam one stands in tells of the same delay.
    #[serde(default)]
    pub slow_s: f64,
    pub events: Vec<NavEvent>,
    pub state: NavState,
}
