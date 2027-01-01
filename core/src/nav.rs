//! Guidance along a route: a state machine without clock and I/O. Everything mutable is in
//! `NavState`; `Nav::new(route, profile, Some(state))` carries on right there after the process ended.
//!
//! The app calls `update` with every GPS fix. If fixes stop coming, it should send one every few
//! seconds with the current time and `at` = NaN; that produces `WeakGps`.

use crate::api::{Fix, LatLon, NavEvent, NavState, NavView, Profile, Route, Turn};

/// Settings per means of travel, times in seconds.
struct Rule {
    /// Nobody moves faster: exposes GPS jumps.
    max_speed: f64,
    /// Distance (m) and duration from which the route counts as left.
    off_m: f64,
    off_s: f64,
    /// From this distance (m) and speed (m/s) on, a course that points elsewhere counts as having left:
    /// two fixes in a row are enough, no waiting.
    stray_m: f64,
    stray_v: f64,
    /// Time before the turn for advance notice and "now", minimum gap between them.
    early: f64,
    now: f64,
    gap: f64,
    arrive_m: f64,
    /// Lead time for beautiful spots.
    poi: f64,
    /// The route can be planned at most this fast (m/s).
    top: f64,
    /// How fast you really get on: anything more does not count as covered.
    real: f64,
    /// Advance notices by meters where the approach is fast.
    far: &'static [f64],
    /// Keep estimating with the last speed without GPS (tunnel).
    coasts: bool,
    /// For so many planned seconds ahead the measured pace counts in full; farther on only a little. On foot and
    /// by bike it is the person's own and holds all the way, by car it is the traffic around right now.
    horizon: f64,
    /// Slowest progress against the plan that still is pace and not a break.
    crawl: f64,
}
const FOOT: Rule = Rule { max_speed: 8.0, off_m: 30.0, off_s: 8.0, stray_m: f64::MAX, stray_v: f64::MAX, early: 45.0, now: 13.0, gap: 10.0, arrive_m: 18.0, poi: 25.0, top: 12.0, real: 4.0, far: &[], coasts: false, horizon: f64::INFINITY, crawl: 0.25 };
const WHEELS: Rule = Rule { max_speed: 20.0, off_m: 35.0, off_s: 5.0, stray_m: 28.0, stray_v: 2.5, early: 28.0, now: 8.0, gap: 7.0, arrive_m: 22.0, poi: 14.0, top: 12.0, real: 15.0, far: &[], coasts: false, horizon: f64::INFINITY, crawl: 0.25 };
const CAR: Rule = Rule { max_speed: 60.0, off_m: 50.0, off_s: 4.0, stray_m: 22.0, stray_v: 3.0, early: 30.0, now: 7.0, gap: 6.0, arrive_m: 30.0, poi: 10.0, top: 45.0, real: 60.0, far: &[2000.0, 1000.0, 400.0], coasts: true, horizon: 600.0, crawl: 0.1 };
/// From this planned approach speed (80 km/h) on, announce by meters.
const FAST: f64 = 22.0;
/// No estimating beyond this without GPS, and only if you were moving briskly before.
const COAST_MS: i64 = 120_000;
const COAST_SPEED: f64 = 8.0;
/// `NavState::said_stage` for "now"; the advance notices lie below it.
const NOW: u8 = 4;

/// Without a usable fix, GPS counts as weak after this time.
const WEAK_MS: i64 = 10_000;
/// Fixes worse than this (m) do not help.
const MAX_ACC: f64 = 60.0;
/// Gap between two notes about beautiful spots, seconds by the plan.
const POI_EVERY: f64 = 150.0;
const POI_RANK: u8 = 100;
/// Smoothing of the progress, seconds.
const SMOOTH: f64 = 2.0;
/// Below this (m/s, smoothed) the user is standing.
const STILL: f64 = 0.4;
/// A car standing this long, this near the destination (as the crow flies) and with at most this much route left has
/// parked. Longer than a red light: 90 s is about the longest cycle.
const PARK_MS: i64 = 90_000;
const PARK_M: f64 = 150.0;
const PARK_LEFT: f64 = 500.0;
/// Weight of the walking direction in positioning.
const COURSE: f64 = 2.5;
/// Degrees between course and route from which on one drives elsewhere.
const ELSEWHERE: f64 = 40.0;
/// How long a clearly wrong course has to last, seconds: with a fix per second the second one tells, with
/// middling GPS (from `VAGUE` metres on) the third.
const STRAY_S: f64 = 0.9;
const VAGUE: f64 = 9.0;

pub struct Nav {
    route: Route,
    rule: &'static Rule,
    /// Meters from the start per line point.
    cum: Vec<f64>,
    /// (meters, planned time) at the section boundaries.
    plan: Vec<(f64, f64)>,
    /// (meters, planned seconds of traffic) at the same places.
    jams: Vec<(f64, f64)>,
    /// Meters from the start per step.
    steps: Vec<f64>,
    /// Notes planned in advance: (planned time of the announcement, meters of the spot, index in `route.pois`).
    pois: Vec<(f64, f64, u32)>,
    state: NavState,
    last: Option<NavView>,
    /// Estimated progress while GPS is missing.
    coast: Option<f64>,
}

/// Foot of the perpendicular on the route.
#[derive(Clone, Copy)]
struct Foot {
    m: f64,
    d: f64,
}

impl Nav {
    pub fn new(route: Route, profile: Profile, state: Option<NavState>) -> Nav {
        let rule = match profile {
            Profile::Foot => &FOOT,
            Profile::Bike | Profile::Scooter => &WHEELS,
            // Any further kind drives itself.
            #[allow(unreachable_patterns)]
            _ => &CAR,
        };
        Nav::with(route, rule, state)
    }

    /// For cars, as long as `Profile` does not know them.
    pub fn car(route: Route, state: Option<NavState>) -> Nav {
        Nav::with(route, &CAR, state)
    }

    fn with(route: Route, rule: &'static Rule, state: Option<NavState>) -> Nav {
        let mut cum = Vec::with_capacity(route.line.len());
        let mut m = 0.0;
        for (i, p) in route.line.iter().enumerate() {
            if i > 0 {
                m += dist(route.line[i - 1], *p);
            }
            cum.push(m);
        }
        let at = |i: u32| cum.get(i as usize).copied().unwrap_or(m);
        let mut plan = vec![];
        let mut jams = vec![];
        let (mut t, mut jam) = (0.0, 0.0);
        for s in &route.segs {
            plan.push((at(s.i), t));
            jams.push((at(s.i), jam));
            t += (s.dur_s as f64).max(0.0);
            jam += (s.jam_s as f64).max(0.0).min((s.dur_s as f64).max(0.0));
        }
        if t <= 0.0 {
            // Without sections: evenly by total time.
            plan = vec![(0.0, 0.0)];
            (jams, jam) = (vec![(0.0, 0.0)], 0.0);
            t = if route.dur_s > 0.0 { route.dur_s } else { m / 1.3 };
        }
        plan.push((m, t));
        jams.push((m, jam));
        let steps: Vec<f64> = route.steps.iter().map(|s| at(s.i)).collect();
        let mut nav = Nav { rule, cum, plan, jams, steps, pois: vec![], state: state.unwrap_or_default(), last: None, coast: None, route };
        nav.pois = nav.plan_pois();
        if nav.state.pace <= 0.0 || !nav.state.pace.is_finite() {
            nav.state.pace = 1.0;
        }
        nav.state.m = if nav.state.m.is_finite() { nav.state.m.clamp(0.0, m) } else { 0.0 };
        if nav.state.started != 0 {
            nav.last = Some(nav.show(nav.state.last_at, vec![]));
        }
        nav
    }

    /// Last state without events; `None` before the first fix.
    pub fn view(&self) -> Option<NavView> {
        self.last.clone()
    }

    pub fn update(&mut self, fix: Fix) -> NavView {
        let mut events = vec![];
        let at = self.step_state(fix, &mut events);
        let shown = at.or(self.last.as_ref().map(|v| v.at)).or(self.state.last_at);
        let view = self.show(shown, events);
        self.last = Some(NavView { events: vec![], ..view.clone() });
        view
    }

    fn len(&self) -> f64 {
        self.cum.last().copied().unwrap_or(0.0)
    }

    fn is_off(&self) -> bool {
        self.state.off_since.is_some_and(|t| self.state.last_t.saturating_sub(t) as f64 >= self.rule.off_s * 1000.0)
    }

    /// Processes a fix; returns the measured position if it was usable.
    fn step_state(&mut self, fix: Fix, events: &mut Vec<NavEvent>) -> Option<LatLon> {
        let len = self.len();
        let s = &mut self.state;
        if s.started == 0 {
            s.started = fix.t.max(1);
            s.last_t = fix.t;
            s.mark_t = fix.t;
        } else if fix.t < s.last_t.saturating_sub(WEAK_MS) {
            // The clock was set back: re-anchor instead of discarding everything that follows.
            (s.last_t, s.mark_t) = (fix.t, fix.t);
            s.off_since = s.off_since.map(|_| fix.t);
            s.still_since = s.still_since.map(|_| fix.t);
        } else if fix.t <= s.last_t && s.last_at.is_some() {
            return None;
        }
        let dt = fix.t.saturating_sub(s.last_t) as f64 / 1000.0;
        // 0 or NaN means "unknown" on some devices.
        let acc = if fix.acc > 0.0 { fix.acc.max(3.0) } else { 20.0 };
        let valid = fix.at[0].abs() <= 90.0 && fix.at[1].abs() <= 180.0 && acc <= MAX_ACC && self.route.line.len() > 1;
        let speed = fix.speed.filter(|v| (0.0..60.0).contains(v));
        let hop = acc.max(15.0);
        let moved = s.last_at.map(|a| dist(a, fix.at));
        let reach = self.rule.max_speed.max(speed.unwrap_or(0.0) * 1.5) * dt + 3.0 * acc + hop;
        let jump = dt * 1000.0 < WEAK_MS as f64 && moved.is_some_and(|d| d > reach);
        if !valid || jump {
            let gone = fix.t.saturating_sub(s.last_t);
            if gone > WEAK_MS && !s.weak {
                s.weak = true;
                events.push(NavEvent::WeakGps);
            }
            let v = s.speed.filter(|v| *v > COAST_SPEED);
            if let Some(v) = v.filter(|_| self.rule.coasts && !s.arrived && gone <= COAST_MS)
                && !self.is_off()
            {
                let m = (self.state.m + v * gone as f64 / 1000.0).min(len);
                self.coast = Some(m);
                // Only announce, never arrive or advance the state: estimated is not measured.
                self.announce(m, 20.0, Some(v), events);
            }
            return None;
        }
        s.weak = false;
        self.coast = None;
        if s.arrived {
            s.last_t = fix.t;
            return Some(fix.at);
        }

        // The position drifts while standing, the measured speed does not.
        if let Some(v) = speed {
            let old = s.speed.unwrap_or(v);
            s.speed = Some(old + (v - old) * (1.0 - (-dt / 10.0).exp()));
        }
        let still = s.speed.is_some_and(|v| v < STILL);

        // Direction of movement: GPS course when moving, else the way since the last mark.
        let heading = match (fix.bearing, speed) {
            (Some(b), Some(v)) if v > 1.0 && b.is_finite() => Some(b),
            _ => self.state.last_at.filter(|a| dist(*a, fix.at) >= 10.0).map(|a| bearing(a, fix.at)),
        };
        let was_off = self.is_off();
        let limit = {
            // Before setting off (house, courtyard) more distance is normal.
            let base = if self.state.said_stage == 0 { 150.0 } else { self.rule.off_m };
            f64::max(base, 2.2 * acc)
        };
        // Dead reckoning: measured speed in route direction, if known.
        let forward = match (speed, heading) {
            (Some(v), Some(h)) if v > 0.7 && !was_off => v.min(self.rule.max_speed) * turn(h, self.bearing_at(self.state.m)).to_radians().cos().max(0.0) * dt.min(10.0),
            _ => 0.0,
        };
        let (foot, jumped) = self.locate(fix.at, acc, dt, fix.t, heading, limit, was_off);
        let toward = self.bearing_at(foot.m);

        let s = &mut self.state;
        s.last_t = fix.t;
        // Without a measured speed the place has to stay. What happened during a gap is not known: start over.
        let stands = still || speed.is_none() && moved.is_some_and(|d| d < hop);
        s.still_since = stands.then(|| s.still_since.filter(|_| dt * 1000.0 <= WEAK_MS as f64).unwrap_or(fix.t));
        // Someone who drives past a turn is not "near" for another 50 m.
        let stray = s.said_stage > 0 && !still && speed.is_some_and(|v| v > self.rule.stray_v)
            && foot.d > self.rule.stray_m.max(if self.rule.coasts { 2.0 } else { 2.6 } * acc) && heading.is_some_and(|h| turn(h, toward).abs() > ELSEWHERE);
        let near = !stray && foot.d <= if was_off { limit * 0.6 } else { limit };
        if near {
            if jumped {
                s.m = foot.m;
                s.peak_m = foot.m;
            } else {
                // Smooths the jitter, much more while standing; after gaps the new point counts, standing or not.
                let k = if s.last_at.is_none() { 1.0 } else { 1.0 - (-dt / if still { 10.0 * SMOOTH } else { SMOOTH }).exp() };
                let guess = (s.m + forward).min(len);
                s.m = guess + (foot.m - guess) * k;
                s.peak_m = s.peak_m.max(s.m);
            }
            s.off_since = None;
            if was_off {
                events.push(NavEvent::BackOnRoute);
            }
        } else if still && !was_off {
            s.off_since = None;
        } else if s.off_since.is_none() || (dt * 1000.0 > WEAK_MS as f64 && !was_off) {
            let spent = if stray { self.rule.off_s - STRAY_S - if acc > VAGUE { 1.0 } else { 0.0 } } else { 0.0 };
            s.off_since = Some(fix.t - (spent * 1000.0) as i64);
        } else if !was_off {
            // Parallel to the route it is more likely GPS offset than a wrong way: the grace period runs slower.
            // Not in a car with good GPS, though: that far beside, it is the other branch of a fork.
            let parallel = (acc > 12.0 || !self.rule.coasts) && foot.d < 1.5 * limit && heading.is_some_and(|h| turn(h, toward).abs() < 35.0);
            if parallel {
                self.state.off_since = self.state.off_since.map(|o| o.saturating_add((dt * 650.0) as i64));
            }
            if self.is_off() {
                events.push(NavEvent::OffRoute);
            }
        }

        if !still {
            self.measure(fix, hop, near && !jumped);
        }
        let left = len - self.state.m;
        // Parking spaces are rarely at the destination, often not even on the route.
        let parked = self.rule.coasts && self.state.walked_m > 100.0 && left <= PARK_LEFT
            && self.state.still_since.is_some_and(|t| fix.t.saturating_sub(t) >= PARK_MS)
            && self.route.line.last().is_some_and(|end| dist(fix.at, *end) <= PARK_M);
        if !near && !parked {
            return Some(fix.at);
        }
        // Whoever stops shortly before is there: entrances are rarely exactly at the end of the route.
        // With poor GPS the progress may hang before the last bend: then the distance to the destination itself counts.
        let beside = (still || speed.is_none()) && left <= 2.5 * self.rule.arrive_m
            && self.route.line.last().is_some_and(|end| dist(fix.at, *end) <= self.rule.arrive_m);
        if parked || beside || left <= self.rule.arrive_m + if still { acc.min(15.0) } else { 0.0 } {
            self.state.arrived = true;
            events.push(NavEvent::Arrived);
        } else {
            self.announce(self.done_m(), acc, speed, events);
        }
        Some(fix.at)
    }

    /// Finds the place on the route. Normally only in a window around the progress so far, so that
    /// loops, hairpins and ways back are not mixed up; `true` = deliberate jump.
    #[allow(clippy::too_many_arguments)]
    fn locate(&self, at: LatLon, acc: f64, dt: f64, t: i64, heading: Option<f64>, limit: f64, off: bool) -> (Foot, bool) {
        let s = &self.state;
        let v = self.speed_at(s.m) * s.pace;
        // Briefly beside the route (cutting a corner) the progress keeps running.
        let since = s.off_since.filter(|_| !off).map_or(dt, |o| t.saturating_sub(o) as f64 / 1000.0).max(dt).min(3600.0);
        let ahead = s.m + v * dt.min(3600.0);
        let wide = 8.0 + acc + v * since;
        let (lo, hi) = (s.m - 20.0 - acc - v * 1.5 * since, s.m + 30.0 + acc + v * 2.0 * since);
        let cost = |f: &Foot| {
            let gap = f.m - ahead;
            // At corners the course is the first to tell that the next section already applies.
            let course = heading.map_or(0.0, |h| COURSE * (1.0 - turn(h, self.bearing_at(f.m)).to_radians().cos()));
            course + (f.d / (4.0 + acc / 1.5)).powi(2) + (gap * if gap < 0.0 { 1.3 } else { 1.0 } / wide).powi(2)
        };
        let here = self
            .feet(at, lo, hi)
            .min_by(|a, b| cost(a).total_cmp(&cost(b)))
            .unwrap_or(Foot { m: s.m, d: f64::MAX });

        let along = |f: &Foot| heading.is_some_and(|h| turn(h, self.bearing_at(f.m)).abs() < 60.0);
        let against = heading.is_some_and(|h| turn(h, self.bearing_at(here.m)).abs() > 120.0);
        // Whoever goes clearly back and is already on the way back or the next hairpin has turned around
        // before the turning point. The farther back, the farther the jump may be.
        let back = s.peak_m - here.m;
        if against && back > (1.5 * acc).max(20.0) && here.d <= limit {
            let reach = if back < 100.0 { (4.0 * back + 60.0).min(200.0) } else { 4.0 * back + 60.0 };
            let next = self
                .feet(at, s.peak_m, s.peak_m + reach)
                .filter(|f| f.d <= here.d + 3.0 && along(f))
                .min_by(|a, b| a.m.total_cmp(&b.m));
            if let Some(f) = next {
                return (f, true);
            }
        }
        if here.d <= if off { limit * 0.6 } else { limit } {
            return (here, false);
        }
        // Beside the route: a near section ahead counts only in walking direction (round trips would else
        // end at once, backwards) and not at the first outlier. After leaving, the whole route counts.
        if !off && since < 0.5 * self.rule.off_s {
            return (here, false);
        }
        let score = |f: &Foot| {
            let gap = f.m - s.m - v * since;
            (f.d / (4.0 + acc / 1.5)).powi(2) + if gap < 0.0 { -3.0 * gap } else { gap } / 40.0
        };
        let (lo, hi) = if off { (0.0, self.len()) } else { (s.m, s.m + 300.0) };
        self.feet(at, lo, hi)
            .filter(|f| f.d <= limit * 0.6 && (along(f) || (off && (f.m - s.m).abs() < 150.0)))
            .min_by(|a, b| score(a).total_cmp(&score(b)))
            .map_or((here, false), |f| (f, true))
    }

    /// Feet of the perpendiculars on all line pieces between `lo` and `hi` meters.
    fn feet(&self, at: LatLon, lo: f64, hi: f64) -> impl Iterator<Item = Foot> + '_ {
        let (lo, hi) = (lo.max(0.0), hi.min(self.len()));
        let first = self.cum.partition_point(|c| *c <= lo).max(1);
        let k = at[0].to_radians().cos();
        let flat = move |p: LatLon| ((p[1] - at[1]) * k * DEG, (p[0] - at[0]) * DEG);
        (first..self.cum.len()).take_while(move |i| self.cum[i - 1] <= hi).map(move |i| {
            let (a, b) = (flat(self.route.line[i - 1]), flat(self.route.line[i]));
            let (dx, dy, len) = (b.0 - a.0, b.1 - a.1, self.cum[i] - self.cum[i - 1]);
            let sq = dx * dx + dy * dy;
            let f = if sq > 0.0 { -(a.0 * dx + a.1 * dy) / sq } else { 0.0 };
            let m = (self.cum[i - 1] + f.clamp(0.0, 1.0) * len).clamp(lo, hi);
            let f = if len > 0.0 { (m - self.cum[i - 1]) / len } else { 0.0 };
            Foot { m, d: (a.0 + f * dx).hypot(a.1 + f * dy) }
        })
    }

    /// Covered distance and speed, in steps of at least `hop` meters, so jitter does not count.
    fn measure(&mut self, fix: Fix, hop: f64, steady: bool) {
        let m = self.state.m;
        let moved = self.state.last_at.map(|a| dist(a, fix.at));
        if moved.is_some_and(|d| d < hop) && steady {
            return;
        }
        if let Some(d) = moved.filter(|d| *d >= hop) {
            let way = m - self.state.mark_m;
            let add = if steady { way.abs().max(d.min(way.abs() * 1.5)) } else { d };
            // A GPS jump is farther than you can have come since the mark: keep the mark.
            let fastest = self.state.speed.map_or(self.rule.real, |v| (2.0 * v).clamp(2.0, self.rule.real));
            if add > fastest * fix.t.saturating_sub(self.state.mark_t) as f64 / 1000.0 + 15.0 {
                return;
            }
            self.state.walked_m += add;
            let took = fix.t.saturating_sub(self.state.mark_t) as f64 / 1000.0;
            let ratio = (self.time_at(m) - self.time_at(self.state.mark_m)) / took;
            // Breaks and detours are not a pace. Crawling in a jam is one, as long as it keeps moving.
            let slowest = if took < 180.0 { self.rule.crawl } else { 0.25 };
            if steady && (slowest..4.0).contains(&ratio) {
                let p = &mut self.state.pace;
                *p = (*p + (took / 240.0).min(0.3) * (ratio - *p)).clamp(0.3, 3.0);
            }
        } else if moved.is_some() {
            return;
        }
        let s = &mut self.state;
        (s.last_at, s.mark_t, s.mark_m) = (Some(fix.at), fix.t, m);
    }

    /// Progress for steps: a short GPS jump back does not bring finished ones back.
    fn done_m(&self) -> f64 {
        self.state.m.max(self.state.peak_m.min(self.state.m + 25.0))
    }
    fn step_after(&self, m: f64) -> usize {
        self.steps.iter().position(|p| *p > m).unwrap_or(self.steps.len().saturating_sub(1))
    }

    /// At most one announcement per fix; turning comes first.
    fn announce(&mut self, m: f64, acc: f64, speed: Option<f64>, events: &mut Vec<NavEvent>) {
        let r = self.rule;
        let s = &self.state;
        if s.said_stage == 0 && self.route.steps.first().is_some_and(|s| s.turn == Turn::Depart) {
            self.state.said_stage = NOW;
            events.push(NavEvent::Turn { step: 0, stage: 2, dist_m: 0.0 });
            return;
        }
        let mut k = self.step_after(m);
        // Went really far back: steps may be announced again, else not.
        let done = s.said_step as usize + (s.said_stage >= NOW) as usize;
        if done > k && s.peak_m - s.m > f64::max(70.0, 6.0 * acc) {
            (self.state.said_step, self.state.said_stage) = (k.saturating_sub(1) as u32, NOW);
        } else if done > k {
            k = done;
        } else if done < k && m - self.steps[k - 1] < 12.0 + 0.5 * acc {
            // Skipped by jitter: shortly after is better than never.
            k -= 1;
        }
        let Some(&pos) = self.steps.get(k) else { return };
        let s = &self.state;
        let said = if s.said_step as usize == k { s.said_stage } else { 0 };
        let dist_m = (pos - m).max(0.0);
        // Inaccurate GPS: rather a bit earlier.
        let left = (dist_m - 0.3 * acc).max(0.0);
        let planned = (self.time_at(pos) - self.time_at(pos - left)) / s.pace;
        let secs = speed.filter(|v| *v > 0.5).map_or(planned, |v| planned.min(left / v));
        let since = if k > 0 { (self.time_at(m) - self.time_at(self.steps[k - 1])) / s.pace } else { f64::MAX };
        let last = self.route.steps[k].turn == Turn::Arrive;
        // On the expressway by meters (2 km, 1 km, 400 m), else once by time.
        let far = (!r.far.is_empty() && self.speed_at((pos - 200.0).max(0.0)) >= FAST)
            .then(|| r.far.iter().rposition(|d| dist_m <= *d))
            .flatten();
        let stage = if secs <= r.now && !last {
            NOW
        } else if let Some(i) = far {
            // Only close to the stage: "in 1 km" should not follow right after "in 2 km" at 1.1 km.
            if dist_m >= 0.6 * r.far[i] && since >= 3.0 { i as u8 + 1 } else { 0 }
        } else if secs <= r.early && secs > r.now + r.gap && since >= 3.0 {
            1
        } else {
            0
        };
        if stage > said {
            (self.state.said_step, self.state.said_stage) = (k as u32, stage);
            events.push(NavEvent::Turn { step: k as u32, stage: if stage == NOW { 2 } else { 1 }, dist_m });
            return;
        }
        let now = self.time_at(m);
        while let Some(&(t, at, idx)) = self.pois.get(self.state.said_poi as usize) {
            if m >= at {
                self.state.said_poi += 1; // passed
            } else {
                if now >= t {
                    self.state.said_poi += 1;
                    events.push(NavEvent::Poi { idx, dist_m: at - m });
                }
                break;
            }
        }
    }

    /// Picks the most important spots with distance between them and places the announcement so that it
    /// does not coincide with a turn announcement.
    fn plan_pois(&self) -> Vec<(f64, f64, u32)> {
        let r = self.rule;
        let scale = if self.route.len_m > 0.0 { self.len() / self.route.len_m } else { 1.0 };
        let handy = ["bench", "toilets", "drinking_water", "cafe"];
        let mut all: Vec<_> = self.route.pois.iter().enumerate()
            .filter(|(_, p)| p.rank >= POI_RANK && p.m.is_finite() && !handy.contains(&p.kind.as_str()))
            .collect();
        all.sort_by_key(|(i, p)| (std::cmp::Reverse(p.rank), *i));
        let busy: Vec<(f64, f64)> = self.steps.iter().map(|p| self.time_at(*p))
            .flat_map(|t| [(t - r.now - 7.0, t + 3.0), (t - r.early - 6.0, t - r.early + 6.0)])
            .collect();
        let mut out: Vec<(f64, f64, u32)> = vec![];
        for (i, p) in all {
            let m = (p.m * scale).clamp(0.0, self.len());
            let t = self.time_at(m);
            let slot = [1.0, 0.8, 1.2, 0.6, 1.5, 1.8]
                .map(|f| t - f * r.poi)
                .into_iter()
                .find(|t| *t > 5.0 && !busy.iter().any(|b| (b.0..b.1).contains(t)));
            if let Some(t) = slot.filter(|t| out.iter().all(|o| (o.0 - t).abs() >= POI_EVERY)) {
                out.push((t, m, i as u32));
            }
        }
        out.sort_by(|a, b| a.0.total_cmp(&b.0));
        out
    }

    /// Planned time up to meter `m`.
    fn time_at(&self, m: f64) -> f64 {
        along(&self.plan, m)
    }
    /// Time left from meter `m` on, the part of it that is the traffic known when planning,
    /// and the part the present slowness adds to the stretch ahead.
    fn left(&self, m: f64) -> (f64, f64, f64) {
        let jam = (along(&self.jams, self.len()) - along(&self.jams, m)).max(0.0);
        let free = (self.time_at(self.len()) - self.time_at(m) - jam).max(0.0);
        let near = free.min(self.rule.horizon);
        let pace = self.state.pace;
        let (now, later) = if self.rule.horizon.is_finite() { (pace.clamp(0.5, 1.3), pace.clamp(0.85, 1.15)) } else { (pace, pace) };
        (near / now + (free - near) / later + jam, jam, (near / now - near).max(0.0))
    }
    /// Planned speed in m/s around `m`, averaged, so stairs do not slow everything down.
    fn speed_at(&self, m: f64) -> f64 {
        let (a, b) = ((m - 50.0).max(0.0), (m + 50.0).min(self.len()));
        let t = self.time_at(b) - self.time_at(a);
        if t > 0.0 { ((b - a) / t).clamp(0.5, self.rule.top) } else { 1.3 }
    }

    fn point_at(&self, m: f64) -> LatLon {
        let i = self.cum.partition_point(|c| *c <= m).clamp(1, self.cum.len().max(2) - 1);
        let line = &self.route.line;
        let (Some(a), Some(b)) = (line.get(i - 1), line.get(i)) else { return line.first().copied().unwrap_or_default() };
        let len = self.cum[i] - self.cum[i - 1];
        let f = if len > 0.0 { ((m - self.cum[i - 1]) / len).clamp(0.0, 1.0) } else { 0.0 };
        [a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f]
    }
    /// Direction of the route over the next 12 m, at the end over the last ones.
    fn bearing_at(&self, m: f64) -> f64 {
        let a = m.min(self.len() - 3.0).max(0.0);
        bearing(self.point_at(a), self.point_at(a + 12.0))
    }

    fn show(&self, at: Option<LatLon>, events: Vec<NavEvent>) -> NavView {
        let s = &self.state;
        let m = self.coast.unwrap_or(s.m);
        let on = self.point_at(m);
        let off_route = self.is_off();
        let done = self.coast.unwrap_or_else(|| self.done_m());
        let next = self.step_after(done);
        // The roundabout stays the current step until one has left it. The apps make other turns of it where they join two ways.
        let ring = |k: usize| Some(&self.route.steps[k]).filter(|s| s.turn == Turn::Roundabout).map_or(0.0, |s| f64::from(s.ring_m));
        let step = next.checked_sub(1).filter(|k| done < self.steps[*k] + ring(*k)).unwrap_or(next);
        let left_m = if s.arrived { 0.0 } else { self.len() - m };
        let (left_s, jam_s, slow_s) = if s.arrived { (0.0, 0.0, 0.0) } else { self.left(m) };
        NavView {
            at: at.filter(|_| off_route).unwrap_or(on),
            bearing: self.bearing_at(m),
            off_route,
            off_m: at.map_or(0.0, |a| self.feet(a, s.m - 50.0, s.m + 50.0).map(|f| f.d).fold(f64::MAX, f64::min)).min(1e7),
            step: step as u32,
            step_dist_m: (self.steps.get(step).copied().unwrap_or(0.0) - m).max(0.0),
            left_m,
            left_s,
            jam_s,
            slow_s,
            events,
            state: s.clone(),
        }
    }
}

/// Value at meter `m` of (meters, value) pairs in order.
fn along(all: &[(f64, f64)], m: f64) -> f64 {
    let i = all.partition_point(|p| p.0 <= m).clamp(1, all.len() - 1);
    let (a, b) = (all[i - 1], all[i]);
    if b.0 > a.0 { a.1 + (b.1 - a.1) * ((m - a.0) / (b.0 - a.0)).clamp(0.0, 1.0) } else { b.1 }
}

const DEG: f64 = 111_195.0;
/// Meters, flat approximation; line points and fixes lie close together.
fn dist(a: LatLon, b: LatLon) -> f64 {
    let k = ((a[0] + b[0]) / 2.0).to_radians().cos();
    ((a[1] - b[1]) * k * DEG).hypot((a[0] - b[0]) * DEG)
}
/// Degrees from north clockwise, 0..360.
fn bearing(a: LatLon, b: LatLon) -> f64 {
    let k = a[0].to_radians().cos();
    ((b[1] - a[1]) * k).atan2(b[0] - a[0]).to_degrees().rem_euclid(360.0)
}
fn turn(from: f64, to: f64) -> f64 {
    (to - from + 540.0).rem_euclid(360.0) - 180.0
}
