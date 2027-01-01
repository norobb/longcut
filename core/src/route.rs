//! From two points to finished routes: snap, build the subgraph, solve.

use crate::api::{Camera, CameraKind, CameraReq, DetoursReq, Err, GapReq, Kind, LatLon, Live, Profile, RoundReq, Route, RouteReq, Routes, Taste, Warn};
use crate::cost::{Ctx, bearing, dist};
use crate::describe;
use crate::format::{Class, Edge, Graph, Hours, Node, REV, access, camera};
use crate::hours;
use crate::solve::{Arc, Item, NONE, Path, Sub};
use crate::sun;
use std::collections::{BinaryHeap, HashMap, HashSet};
use std::sync::OnceLock;

/// Weight of pure time against dislike: small = detours pay off sooner.
const LAMBDA_SCENIC: f64 = 0.08;
const LAMBDA_BALANCED: f64 = 0.4;
/// With a fixed arrival time the free time may be used up.
const LAMBDA_FREE: f64 = 0.03;
/// Upper bound of the label search; above it the remaining gap is reported.
const LABELS: usize = 60_000;
const MAX_VIA: usize = 10;
/// Turning a car round at a dead end takes this long, in seconds.
const DEAD_END_S: f32 = 30.0;
/// What turning round counts as for a driver already on the way, in seconds.
const U_TURN_S: f32 = 180.0;
/// Farther off than this a via point counts as unreachable.
const VIA_M: f64 = 500.0;
/// More nodes than this are not a locked park any more.
const LOCKED: usize = 20_000;

pub struct Region {
    pub g: Graph,
    grid: Grid,
    /// More visited nodes count as too far (phone); the server sets more.
    pub max_nodes: usize,
    /// Nodes in the largest network of unrestricted car roads, computed on the first car route.
    main: OnceLock<Vec<bool>>,
}

/// Edges per grid cell, for snapping.
struct Grid {
    first: Vec<u32>,
    edges: Vec<u32>,
    lat0: i32,
    lon0: i32,
    w: i32,
    h: i32,
}
const CELL: i32 = 30_000; // 0.003° ≈ 330 m

impl Grid {
    fn new(g: &Graph) -> Grid {
        let (mut lo, mut hi) = ((i32::MAX, i32::MAX), (i32::MIN, i32::MIN));
        for n in g.nodes() {
            lo = (lo.0.min(n.lat), lo.1.min(n.lon));
            hi = (hi.0.max(n.lat), hi.1.max(n.lon));
        }
        if lo.0 > hi.0 {
            lo = (0, 0);
            hi = (0, 0);
        }
        let mut s = Grid { first: vec![], edges: vec![], lat0: lo.0, lon0: lo.1, w: (hi.1 - lo.1) / CELL + 1, h: (hi.0 - lo.0) / CELL + 1 };
        let mut items: Vec<(u32, u32)> = vec![];
        let nodes = g.nodes();
        for (i, e) in g.edges().iter().enumerate() {
            let mut p = nodes[e.a as usize];
            for q in g.geom(i as u32).iter().chain([&nodes[e.b as usize]]) {
                let ((y0, x0), (y1, x1)) = (s.cell(p), s.cell(*q));
                for y in y0.min(y1)..=y0.max(y1) {
                    for x in x0.min(x1)..=x0.max(x1) {
                        let c = ((y * s.w + x) as u32, i as u32);
                        if items.last() != Some(&c) {
                            items.push(c);
                        }
                    }
                }
                p = *q;
            }
        }
        items.sort_unstable();
        items.dedup();
        s.first = vec![0; (s.w * s.h) as usize + 1];
        for (c, _) in &items {
            s.first[*c as usize + 1] += 1;
        }
        for i in 1..s.first.len() {
            s.first[i] += s.first[i - 1];
        }
        s.edges = items.into_iter().map(|i| i.1).collect();
        s
    }
    fn cell(&self, p: Node) -> (i32, i32) {
        (((p.lat - self.lat0) / CELL).clamp(0, self.h - 1), ((p.lon - self.lon0) / CELL).clamp(0, self.w - 1))
    }
    fn at(&self, y: i32, x: i32) -> &[u32] {
        if y < 0 || x < 0 || y >= self.h || x >= self.w {
            return &[];
        }
        let c = (y * self.w + x) as usize;
        &self.edges[self.first[c] as usize..self.first[c + 1] as usize]
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Snap {
    pub edge: u32,
    /// Fraction of the edge length from a.
    pub frac: f32,
    pub at: LatLon,
    pub off_m: f64,
}

pub fn deg(n: Node) -> LatLon {
    [n.lat as f64 * 1e-7, n.lon as f64 * 1e-7]
}

/// Nearest point on the segment a–b: (fraction, distance in m).
pub fn project(p: LatLon, a: LatLon, b: LatLon) -> (f64, f64) {
    let k = p[0].to_radians().cos();
    let (bx, by) = ((b[1] - a[1]) * k, b[0] - a[0]);
    let (px, py) = ((p[1] - a[1]) * k, p[0] - a[0]);
    let l = bx * bx + by * by;
    let t = if l > 0.0 { ((px * bx + py * by) / l).clamp(0.0, 1.0) } else { 0.0 };
    (t, (px - t * bx).hypot(py - t * by) * 111_195.0)
}

/// A piece of the finished route: edge, direction, start and end as a fraction from a.
#[derive(Clone, Copy, Debug)]
pub struct Piece {
    pub edge: u32,
    pub rev: bool,
    pub from: f32,
    pub to: f32,
    /// Duration in seconds including turns and traffic.
    pub t: f32,
}

impl Piece {
    fn half(&self) -> u32 {
        self.edge | if self.rev { REV } else { 0 }
    }
    /// Fraction of the edge between the end of this piece and the node ahead.
    fn left(&self) -> f32 {
        if self.rev { self.to } else { 1.0 - self.to }
    }
}

/// What holds for a request while driving on.
///
/// On foot, by bike and scooter the search states are the nodes. In a car, how to go on depends on where
/// you come from (turn restrictions, turn time): the state is the half-edge at whose end you stand.
struct Query<'a> {
    ctx: &'a Ctx,
    /// Edges with `CAR_DEST` that are reachable from start or destination without an unrestricted road.
    local: HashSet<u32>,
    /// Time lost per half-edge from traffic, `INFINITY` = closed. Only filled for cars.
    live: HashMap<u32, f32>,
    /// Seconds a half-edge counts for more when choosing, without being time lost.
    weight: HashMap<u32, f32>,
    /// Edges closed by their opening hours at the expected time.
    shut: HashSet<u32>,
}

/// When a section starts, for the opening hours along it.
struct Clock<'a> {
    time: i64,
    tz_s: Option<i32>,
    /// Hours that turned out to be over on arrival in an earlier pass.
    late: &'a HashSet<u32>,
}

impl Query<'_> {
    fn car(&self) -> bool {
        self.ctx.profile == Profile::Car
    }
}

/// State "at the end of this half-edge".
fn state(half: u32) -> u32 {
    (half & !REV) * 2 + u32::from(half & REV != 0)
}
/// Without the stretches that go in and straight back out. Stays as it is where a car may not turn past them:
/// its nodes know where one came from, so the arc behind the gap is another one.
fn unspur(sub: &Sub, path: &[u32]) -> Path {
    let (Some(&first), Some(&last)) = (path.first(), path.last()) else { return vec![] };
    let (start, end) = (sub.arcs[first as usize].from, sub.arcs[last as usize].to);
    let mut out: Path = vec![];
    for &i in path {
        let a = &sub.arcs[i as usize];
        let last = out.last().map(|&k| &sub.arcs[k as usize]);
        // At both ends lies only a part of an edge: that does not cancel out a whole one.
        if last.is_some_and(|b| b.id == a.id ^ REV && b.from != start && a.to != end) {
            out.pop();
        } else if let Some(k) = sub.arc(last.map_or(start, |b| b.to), a.to, a.id) {
            out.push(k);
        } else {
            return path.to_vec();
        }
    }
    out
}

fn half(state: u32) -> u32 {
    (state / 2) | if state % 2 == 1 { REV } else { 0 }
}

/// Last connection to the destination.
struct Goal {
    state: u32,
    half: u32,
    part: f32,
    turn: f32,
    /// Seconds from the state to the destination.
    rest: f32,
}

/// Subgraph around start and destination; the last two nodes are start and destination themselves.
struct Local {
    sub: Sub,
    s: u32,
    e: u32,
    from: Snap,
    to: Snap,
    /// Way graph node per subgraph node.
    nodes: Vec<u32>,
    /// Arcs of `sub` that turn a moving driver round.
    turned: HashSet<u32>,
}

/// Section from one stop to the next with its shortest way.
struct Leg {
    l: Local,
    direct: Path,
    /// Duration of the shortest way in seconds.
    base: f64,
    /// Everything known as closed, also what had to be passed anyway.
    shut: HashSet<u32>,
}

/// Speed as the crow flies in m/s, for a first guess at arrival times.
fn pace(profile: Profile) -> f64 {
    match profile {
        Profile::Foot => 1.1,
        Profile::Bike | Profile::Scooter => 3.5,
        Profile::Car => 12.0,
    }
}

/// Leeway without a given arrival time.
fn limit(profile: Profile, t: f64) -> f64 {
    match profile {
        Profile::Car => (t * 1.4 + 300.0).min(t + 2700.0),
        _ => (t * 1.6 + 900.0).min(t + 2700.0),
    }
}

impl Region {
    pub fn new(g: Graph, max_nodes: usize) -> Region {
        Region { grid: Grid::new(&g), g, max_nodes, main: OnceLock::new() }
    }

    pub fn contains(&self, p: LatLon) -> bool {
        let [s, w, n, e] = self.g.meta.bbox;
        p[0] >= s && p[0] <= n && p[1] >= w && p[1] <= e
    }

    /// Nearest usable way. `moving` is the direction of travel when rerouting: only then
    /// can a car be on the motorway, and only on the carriageway going that way.
    pub fn snap(&self, p: LatLon, ctx: &Ctx, max_m: f64, moving: Option<f64>) -> Option<Snap> {
        let car = ctx.profile == Profile::Car;
        let me = Node { lat: (p[0] * 1e7) as i32, lon: (p[1] * 1e7) as i32 };
        let (cy, cx) = self.grid.cell(me);
        let mut best: Option<Snap> = None;
        let cell_m = CELL as f64 * 1e-7 * 111_195.0 * p[0].to_radians().cos();
        for ring in 0..=(max_m / cell_m) as i32 + 1 {
            // Everything in rings farther out is at least that far away.
            if best.is_some_and(|b| b.off_m < (ring - 1) as f64 * cell_m) {
                break;
            }
            for y in cy - ring..=cy + ring {
                let step = if (y - cy).abs() == ring { 1 } else { (2 * ring).max(1) };
                for x in (cx - ring..=cx + ring).step_by(step as usize) {
                    for &i in self.grid.at(y, x) {
                        let e = &self.g.edges()[i as usize];
                        let ways = [ctx.allowed(e, false), ctx.allowed(e, true)];
                        if ways == [false; 2] || car && moving.is_none() && e.class == Class::Motorway as u8 {
                            continue;
                        }
                        self.snap_edge(p, i, moving.filter(|_| car).map(|h| (h, ways)), &mut best);
                    }
                }
            }
        }
        best.filter(|b| b.off_m <= max_m)
    }

    fn snap_edge(&self, p: LatLon, i: u32, moving: Option<(f64, [bool; 2])>, best: &mut Option<Snap>) {
        let line = self.g.line(i, false);
        let (mut m, mut hit) = (0.0, None);
        for w in line.windows(2) {
            let (a, b) = (deg(w[0]), deg(w[1]));
            let (t, off) = project(p, a, b);
            let len = dist(a, b);
            let fits = moving.is_none_or(|(head, ways)| {
                let dir = bearing_deg(a, b);
                ways[0] && angle(dir, head).abs() < 90.0 || ways[1] && angle(dir + 180.0, head).abs() < 90.0
            });
            if fits && best.is_none_or(|b| off < b.off_m) {
                let at = [a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])];
                *best = Some(Snap { edge: i, frac: 0.0, at, off_m: off });
                hit = Some(m + t * len);
            }
            m += len;
        }
        if let (Some(h), Some(b)) = (hit, best) {
            b.frac = if m > 0.0 { (h / m) as f32 } else { 0.0 };
        }
    }

    fn head(&self, h: u32) -> u32 {
        let e = &self.g.edges()[(h & !REV) as usize];
        if h & REV != 0 { e.a } else { e.b }
    }
    fn tail(&self, h: u32) -> u32 {
        self.head(h ^ REV)
    }

    fn open(&self, q: &Query, h: u32) -> bool {
        let e = &self.g.edges()[(h & !REV) as usize];
        let rev = h & REV != 0;
        q.ctx.allowed(e, rev) && (!q.car() || e.access(rev) & access::CAR != 0 || q.local.contains(&(h & !REV))) && q.live.get(&h).is_none_or(|d| d.is_finite()) && !q.shut.contains(&(h & !REV))
    }

    /// Seconds for this half-edge, if passable.
    fn time(&self, q: &Query, h: u32) -> Option<f32> {
        if !self.open(q, h) {
            return None;
        }
        q.ctx.time(&self.g.edges()[(h & !REV) as usize], h & REV != 0).map(|t| t + q.live.get(&h).copied().unwrap_or(0.0))
    }

    /// Direction of travel at the start (`end` = at the end) of the half-edge.
    pub(crate) fn heading(&self, h: u32, end: bool) -> Option<f32> {
        let (i, rev) = (h & !REV, h & REV != 0);
        let e = &self.g.edges()[i as usize];
        let (a, b) = (self.g.nodes()[e.a as usize], self.g.nodes()[e.b as usize]);
        let geom = self.g.geom(i);
        // Look at it in storage direction, turn around at the end.
        let (p, q) = if end != rev { (geom.last().copied().unwrap_or(a), b) } else { (a, geom.first().copied().unwrap_or(b)) };
        (p != q).then(|| (bearing(p, q) + if rev { 180.0 } else { 0.0 }) % 360.0)
    }

    /// Direction of travel of the half-edge where its edge is `frac` of the way along: on a bend it is not that of its start.
    fn heading_at(&self, h: u32, frac: f32) -> Option<f64> {
        let line = self.g.line(h & !REV, false);
        let mut left = line.windows(2).map(|w| dist(deg(w[0]), deg(w[1]))).sum::<f64>() * frac as f64;
        let mut dir = None;
        for w in line.windows(2).filter(|w| w[0] != w[1]) {
            dir = Some(bearing_deg(deg(w[0]), deg(w[1])));
            left -= dist(deg(w[0]), deg(w[1]));
            if left <= 0.0 {
                break;
            }
        }
        dir.map(|d| if h & REV != 0 { (d + 180.0) % 360.0 } else { d })
    }

    /// Turn time in a car from `from` to `to`, `None` = forbidden.
    fn turn(&self, q: &Query, from: u32, to: u32) -> Option<f32> {
        if self.g.banned(from, to) {
            return None;
        }
        let via = self.head(from);
        let choice = self.g.out(via).iter().any(|x| x.edge != to && x.edge != from ^ REV && self.open(q, x.edge));
        // U-turns only where there is no way on.
        if to == from ^ REV {
            return (!choice).then_some(DEAD_END_S);
        }
        if !choice {
            return Some(0.0);
        }
        let (Some(a), Some(b)) = (self.heading(from, true), self.heading(to, false)) else { return Some(0.0) };
        // shortcut: right-hand traffic; in left-hand traffic swap the values for left and right.
        Some(match angle(a as f64, b as f64) {
            x if x.abs() < 30.0 => 0.0,
            x if x.abs() >= 150.0 => 12.0,
            x if x > 0.0 => 4.0,
            _ => 8.0,
        })
    }

    /// Neighbor states. Forward: (state, half-edge driven, turn time, travel time). With `back` the
    /// predecessors; the times are then those of the step from there to here.
    fn next(&self, q: &Query, at: u32, back: bool, mut f: impl FnMut(u32, u32, f32, f32)) {
        if !q.car() {
            for x in self.g.out(at) {
                let h = if back { x.edge ^ REV } else { x.edge };
                if let Some(t) = self.time(q, h) {
                    f(x.to, h, 0.0, t);
                }
            }
            return;
        }
        let here = half(at);
        if !back {
            for x in self.g.out(self.head(here)) {
                if let Some(t) = self.time(q, x.edge)
                    && let Some(turn) = self.turn(q, here, x.edge)
                {
                    f(state(x.edge), x.edge, turn, t);
                }
            }
        } else if let Some(t) = self.time(q, here) {
            for x in self.g.out(self.tail(here)) {
                let before = x.edge ^ REV;
                if self.open(q, before)
                    && let Some(turn) = self.turn(q, before, here)
                {
                    f(state(before), here, turn, t);
                }
            }
        }
    }

    fn states(&self, q: &Query) -> usize {
        if q.car() { self.g.edges().len() * 2 } else { self.g.nodes().len() }
    }
    /// Way graph node a state stands at.
    fn node(&self, q: &Query, at: u32) -> u32 {
        if q.car() { self.head(half(at)) } else { at }
    }

    fn car_bits(&self, i: u32) -> u16 {
        let e = &self.g.edges()[i as usize];
        (e.access(false) | e.access(true)) & access::CARS
    }

    /// Reachable from `seed` without destination-only ways, with `back`: those that get from there to `seed`.
    fn flood(&self, seed: u32, back: bool) -> Vec<bool> {
        let mut seen = vec![false; self.g.nodes().len()];
        seen[seed as usize] = true;
        let mut todo = vec![seed];
        while let Some(n) = todo.pop() {
            for x in self.g.out(n) {
                let h = if back { x.edge ^ REV } else { x.edge };
                if self.g.edges()[(h & !REV) as usize].access(h & REV != 0) & access::CAR != 0 && !seen[x.to as usize] {
                    seen[x.to as usize] = true;
                    todo.push(x.to);
                }
            }
        }
        seen
    }

    /// Nodes you can freely go between both ways: the largest such network.
    fn main_net(&self) -> &[bool] {
        self.main.get_or_init(|| {
            let mut best = (0, vec![false; self.g.nodes().len()]);
            // One start node from the large network is enough; spread over the file, almost every one is.
            let edges = self.g.edges();
            let free = |e: &&Edge| (e.access(false) | e.access(true)) & access::CAR != 0;
            let all = edges.iter().filter(free).count();
            let mut used = vec![false; best.1.len()];
            edges.iter().filter(free).for_each(|e| (used[e.a as usize], used[e.b as usize]) = (true, true));
            let half = used.iter().filter(|u| **u).count() / 2;
            for e in edges.iter().filter(free).step_by((all / 16).max(1)) {
                let (to, from) = (self.flood(e.a, false), self.flood(e.a, true));
                let net: Vec<bool> = to.iter().zip(&from).map(|(a, b)| *a && *b).collect();
                let size = net.iter().filter(|n| **n).count();
                if size > best.0 {
                    best = (size, net);
                }
                if best.0 > half {
                    break;
                }
            }
            best.1
        })
    }

    /// Destination-only ways that belong to start or destination: those beginning there and those connecting a
    /// cut-off unrestricted piece of road with the rest of the network.
    fn local_ways(&self, seeds: &[u32]) -> HashSet<u32> {
        let main = self.main_net();
        let mut seen: HashSet<u32> = seeds.iter().copied().collect();
        let mut todo: Vec<u32> = seen.iter().copied().collect();
        while let Some(i) = todo.pop() {
            let e = &self.g.edges()[i as usize];
            // The destination-only area ends at the main network.
            if self.car_bits(i) & access::CAR != 0 && main[e.a as usize] && main[e.b as usize] {
                continue;
            }
            for x in self.g.out(e.a).iter().chain(self.g.out(e.b)) {
                let j = x.edge & !REV;
                if self.car_bits(j) != 0 && seen.insert(j) {
                    todo.push(j);
                }
            }
        }
        seen.retain(|&i| self.car_bits(i) & access::CAR_DEST != 0);
        seen
    }

    /// Duration from (or with `back` to) the start points per state. `limit` may shrink while searching.
    fn reach(&self, q: &Query, seeds: &[(u32, f32)], back: bool, mut limit: impl FnMut(u32, f32) -> bool) -> Option<Vec<f32>> {
        let mut d = vec![f32::INFINITY; self.states(q)];
        let mut heap = BinaryHeap::new();
        for &(n, t) in seeds {
            if t < d[n as usize] {
                d[n as usize] = t;
                heap.push(Item(t as f64, n));
            }
        }
        // In a car there are about twice as many states as nodes.
        let (mut count, most) = (0, self.max_nodes * if q.car() { 2 } else { 1 });
        while let Some(Item(t, n)) = heap.pop() {
            let t = t as f32;
            if t > d[n as usize] {
                continue;
            }
            if !limit(n, t) {
                d[n as usize] = f32::INFINITY;
                continue;
            }
            count += 1;
            if count > most {
                return None;
            }
            self.next(q, n, back, |to, _, turn, time| {
                let new = t + turn + time;
                if new < d[to as usize] {
                    d[to as usize] = new;
                    heap.push(Item(new as f64, to));
                }
            });
        }
        Some(d)
    }

    /// Cost of a half-edge, with direction for the shade.
    fn arc(&self, q: &Query, half: u32, from: u32, to: u32, part: f32, turn: f32) -> Option<Arc> {
        let (i, rev) = (half & !REV, half & REV != 0);
        let e: &Edge = &self.g.edges()[i as usize];
        let ctx = q.ctx;
        let dir = if ctx.heat > 0.0 { bearing(self.g.nodes()[e.a as usize], self.g.nodes()[e.b as usize]) } else { 0.0 };
        let c = ctx.cost(e, rev, dir)?;
        // Traffic and turning are lost time, there is nothing beautiful about them.
        let jam = q.live.get(&half).copied().unwrap_or(0.0);
        let add = |v: f32| (v + jam) * part + turn;
        let more = q.weight.get(&half).copied().filter(|w| w.is_finite()).unwrap_or(0.0) * part;
        Some(Arc { from, to, t: add(c.t), safe: add(c.safe) + more, pain: add(c.pain) + more, id: half })
    }

    /// Arcs from the snap point to the edge ends (or the other way round): (node, half-edge, fraction).
    fn ends(&self, s: Snap, leaving: bool) -> [(u32, u32, f32); 2] {
        let e = &self.g.edges()[s.edge as usize];
        if leaving {
            [(e.b, s.edge, 1.0 - s.frac), (e.a, s.edge | REV, s.frac)]
        } else {
            [(e.a, s.edge, s.frac), (e.b, s.edge | REV, 1.0 - s.frac)]
        }
    }

    /// First states after setting off: (state, seconds, half-edge, fraction).
    fn starts(&self, q: &Query, s: Snap) -> Vec<(u32, f32, u32, f32)> {
        self.ends(s, true).into_iter().filter_map(|(n, h, part)| self.time(q, h).map(|t| (if q.car() { state(h) } else { n }, t * part, h, part))).collect()
    }

    fn goals(&self, q: &Query, s: Snap) -> Vec<Goal> {
        let mut out = vec![];
        for (n, h, part) in self.ends(s, false) {
            let Some(t) = self.time(q, h) else { continue };
            if !q.car() {
                out.push(Goal { state: n, half: h, part, turn: 0.0, rest: t * part });
                continue;
            }
            for x in self.g.out(n) {
                let before = x.edge ^ REV;
                if self.open(q, before)
                    && let Some(turn) = self.turn(q, before, h)
                {
                    out.push(Goal { state: state(before), half: h, part, turn, rest: turn + t * part });
                }
            }
        }
        out
    }

    fn query<'a>(&self, ctx: &'a Ctx, ends: &[u32], live: &[Live]) -> Query<'a> {
        let car = ctx.profile == Profile::Car;
        let local = if car { self.local_ways(ends) } else { HashSet::new() };
        let weight = if car { self.traffic(live, |l| l.weight_s) } else { HashMap::new() };
        let mut live = if car { self.traffic(live, |l| l.delay_s) } else { HashMap::new() };
        // Whoever already is on the closed stretch or lives there may get away and back.
        live.retain(|h, d| d.is_finite() || !ends.contains(&(h & !REV)));
        Query { ctx, local, live, weight, shut: HashSet::new() }
    }

    fn closed(&self, h: &Hours, time: i64, tz_s: i32) -> bool {
        let at = deg(self.g.nodes()[self.g.edges()[h.edge as usize].a as usize]);
        hours::closed(self.g.string(h.spec), time, tz_s, &self.g.meta.country, at)
    }

    /// Edges probably closed on arrival, guessed from the distance to `from`. Those more than `most` seconds out of
    /// the way are not looked at; should the way lead there after all, the next pass knows.
    fn shut(&self, from: LatLon, to: LatLon, most: f64, profile: Profile, c: &Clock) -> HashSet<u32> {
        let Some(tz) = c.tz_s else { return HashSet::new() };
        let closed = |h: &&Hours| {
            let at = deg(self.g.nodes()[self.g.edges()[h.edge as usize].a as usize]);
            let [there, on] = [from, to].map(|p| dist(p, at) / pace(profile));
            // Do not cut it fine: whoever strolls would stand in front of the gate.
            c.late.contains(&h.spec) || there + on < most && [there, there * 1.25 + 600.0].iter().any(|s| self.closed(h, c.time + *s as i64, tz))
        };
        self.g.hours().iter().filter(closed).map(|h| h.edge).collect()
    }

    /// The closed gates around `end` and how much lies within them; `None` if one gets away from there or to `other`.
    fn locked(&self, q: &Query, end: u32, other: Option<u32>) -> Option<(usize, Vec<(u32, u32)>)> {
        let e = &self.g.edges()[end as usize];
        let (mut seen, mut count, mut todo, mut gates) = (vec![false; self.g.nodes().len()], 0, vec![e.a, e.b], vec![]);
        (seen[e.a as usize], seen[e.b as usize]) = (true, true);
        while let Some(n) = todo.pop() {
            for x in self.g.out(n) {
                let i = x.edge & !REV;
                if q.shut.contains(&i) {
                    gates.push((i, x.to));
                } else if Some(i) == other || count > LOCKED {
                    return None;
                } else if !seen[x.to as usize] && (self.open(q, i) || self.open(q, i | REV)) {
                    seen[x.to as usize] = true;
                    count += 1;
                    todo.push(x.to);
                }
            }
        }
        gates.retain(|g| !seen[g.1 as usize]);
        (!gates.is_empty()).then_some((count, gates))
    }

    /// Whoever is locked in at `end`, or wants to get into something locked at `other`, has to pass its gates anyway:
    /// they count as open, so that there still is a way. Unless both are inside.
    fn unlock(&self, q: &mut Query, end: u32, other: Option<u32>) {
        let ends = [Some((end, other)), other.map(|o| (o, Some(end)))];
        ends.iter().flatten().for_each(|e| _ = q.shut.remove(&e.0));
        while !q.shut.is_empty() {
            // The smaller side is the locked one: around the other may lie a whole island.
            let sides = ends.iter().flatten().filter_map(|&(e, o)| self.locked(q, e, o));
            let Some((_, gates)) = sides.min_by_key(|s| s.0) else { return };
            // A gate can be several closed pieces in a row.
            let mut todo: Vec<u32> = gates.iter().map(|g| g.1).collect();
            gates.iter().for_each(|g| _ = q.shut.remove(&g.0));
            while let Some(n) = todo.pop() {
                todo.extend(self.g.out(n).iter().filter(|x| q.shut.remove(&(x.edge & !REV))).map(|x| x.to));
            }
        }
    }

    /// Does this way meet closed gates? What the search took for open goes to `over`.
    fn meets_closed(&self, way: &[Piece], time: i64, tz_s: Option<i32>, known: &HashSet<u32>, over: &mut HashSet<u32>) -> bool {
        let (Some(tz), all) = (tz_s, self.g.hours()) else { return false };
        let (mut t, mut met) = (0.0, false);
        for p in way {
            if p.from != p.to
                && let Ok(i) = all.binary_search_by_key(&p.edge, |h| h.edge)
                && self.closed(&all[i], time + t as i64, tz)
            {
                met = true;
                if !known.contains(&p.edge) {
                    over.insert(all[i].spec);
                }
            }
            t += p.t as f64;
        }
        met
    }

    /// Passable half-edge near `p` (≤ 25 m) that leads in direction `head` (±45°).
    fn matching(&self, p: LatLon, head: f64) -> Option<u32> {
        let (dy, dx) = (25.0 / 111_195.0, 25.0 / (111_195.0 * p[0].to_radians().cos().max(0.05)));
        let cell = |y: f64, x: f64| self.grid.cell(Node { lat: (y * 1e7) as i32, lon: (x * 1e7) as i32 });
        let ((y0, x0), (y1, x1)) = (cell(p[0] - dy, p[1] - dx), cell(p[0] + dy, p[1] + dx));
        let mut best = (25.0, None);
        for y in y0..=y1 {
            for x in x0..=x1 {
                for &i in self.grid.at(y, x) {
                    let e = &self.g.edges()[i as usize];
                    let drive = [e.access(false), e.access(true)].map(|a| a & access::CARS != 0);
                    if drive == [false; 2] {
                        continue;
                    }
                    let mut a = deg(self.g.nodes()[e.a as usize]);
                    for &n in self.g.geom(i).iter().chain([&self.g.nodes()[e.b as usize]]) {
                        let b = deg(n);
                        let (_, off) = project(p, a, b);
                        if off <= best.0 {
                            let dir = bearing_deg(a, b);
                            if drive[0] && angle(dir, head).abs() <= 45.0 {
                                best = (off, Some(i));
                            } else if drive[1] && angle(dir + 180.0, head).abs() <= 45.0 {
                                best = (off, Some(i | REV));
                            }
                        }
                        a = b;
                    }
                }
            }
        }
        best.1
    }

    /// Map traffic lines onto half-edges: one sample every 10 m.
    fn traffic(&self, live: &[Live], seconds: impl Fn(&Live) -> f64) -> HashMap<u32, f32> {
        const EVERY: f64 = 10.0;
        // shortcut: stops after 500 km of line; the rest does not count.
        let mut samples = 50_000u32;
        let mut out: HashMap<u32, f32> = HashMap::new();
        for l in live {
            let delay = seconds(l).clamp(0.0, 4.0 * 3600.0);
            if !l.closed && (delay.is_nan() || delay <= 0.0) {
                continue;
            }
            let mut hit: HashMap<u32, f64> = HashMap::new();
            for w in l.line.windows(2) {
                let (a, b) = (w[0], w[1]);
                // Do not even sample far outside (or nonsense).
                if !self.contains(a) && !self.contains(b) {
                    continue;
                }
                let len = dist(a, b);
                let n = ((len / EVERY).ceil() as u32).clamp(1, samples.max(1)).min(samples);
                samples -= n;
                for k in 0..n {
                    let t = (k as f64 + 0.5) / n as f64;
                    if let Some(h) = self.matching([a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])], bearing_deg(a, b)) {
                        *hit.entry(h).or_default() += len / n as f64;
                    }
                }
            }
            // A few meters at a junction are not yet "this road".
            hit.retain(|h, m| *m >= (self.g.edges()[(h & !REV) as usize].len_dm as f64 / 20.0).min(20.0));
            let all: f64 = hit.values().sum();
            for (h, m) in hit {
                let d = out.entry(h).or_default();
                *d += if l.closed { f32::INFINITY } else { (delay * m / all) as f32 };
            }
        }
        out
    }

    /// Speed cameras in the viewport, or those the route passes in the monitored direction.
    pub fn cameras(&self, r: &CameraReq) -> Vec<Camera> {
        let line = r.route.as_ref().map(|l| l.line.as_slice());
        let [s, w, n, e] = match line {
            Some(l) => l.iter().fold([f64::MAX, f64::MAX, f64::MIN, f64::MIN], |b, p| [b[0].min(p[0] - 0.0005), b[1].min(p[1] - 0.001), b[2].max(p[0] + 0.0005), b[3].max(p[1] + 0.001)]),
            None => r.bbox.unwrap_or_default(),
        };
        let at = line.map(describe::running).unwrap_or_default();
        let all = self.g.cameras();
        let start = all.partition_point(|c| (c.lat as f64) < s * 1e7);
        let mut out = vec![];
        for c in all[start..].iter().take_while(|c| c.lat as f64 <= n * 1e7) {
            let here = [c.lat as f64 * 1e-7, c.lon as f64 * 1e-7];
            if here[1] < w || here[1] > e {
                continue;
            }
            let kind = match c.kind {
                camera::RED_LIGHT => CameraKind::RedLight,
                camera::SECTION => CameraKind::Section,
                _ => CameraKind::Fixed,
            };
            let dir = (c.dir != camera::ANY_DIR).then_some(c.dir);
            let found = |m| Camera { at: here, kmh: c.speed, kind, dir, m };
            let Some(line) = line else {
                out.push(found(None));
                continue;
            };
            // Once per pass, at the closest point: (distance, meters from the start).
            let mut pass: Option<(f64, f64)> = None;
            for i in 1..line.len() {
                let (t, off) = project(here, line[i - 1], line[i]);
                if off > 30.0 || dir.is_some_and(|d| angle(bearing_deg(line[i - 1], line[i]), d as f64).abs() > 60.0) {
                    continue;
                }
                let m = at[i - 1] + t * (at[i] - at[i - 1]);
                match pass {
                    Some((best, near)) if m - near < 100.0 => {
                        if off < best {
                            pass = Some((off, m));
                        }
                    }
                    _ => {
                        out.extend(pass.map(|p| found(Some(p.1))));
                        pass = Some((off, m));
                    }
                }
            }
            out.extend(pass.map(|p| found(Some(p.1))));
        }
        out.sort_by(|a, b| a.m.unwrap_or(0.0).total_cmp(&b.m.unwrap_or(0.0)));
        out
    }

    /// All ways that can connect start and destination within the budget.
    fn local(&self, q: &Query, from: Snap, to: Snap, budget: impl Fn(f64) -> f64, heading: Option<f64>) -> Result<Local, Err> {
        let goals = self.goals(q, to);
        let same = (from.edge == to.edge).then(|| {
            let h = if from.frac <= to.frac { from.edge } else { from.edge | REV };
            self.time(q, h).map(|t| t * (from.frac - to.frac).abs())
        });
        let mut quickest = same.flatten().unwrap_or(f32::INFINITY);
        let mut cap = if quickest.is_finite() { budget(quickest as f64) as f32 } else { f32::INFINITY };
        let mut rest: HashMap<u32, f32> = HashMap::new();
        for g in &goals {
            let r = rest.entry(g.state).or_insert(g.rest);
            *r = r.min(g.rest);
        }
        let seeds: Vec<(u32, f32)> = self.starts(q, from).iter().map(|s| (s.0, s.1)).collect();
        let tf = self
            .reach(q, &seeds, false, |n, t| {
                if let Some(r) = rest.get(&n)
                    && t + r < quickest
                {
                    quickest = t + r;
                    cap = budget(quickest as f64) as f32;
                }
                t <= cap
            })
            .ok_or(Err::TooFar)?;
        if !quickest.is_finite() {
            return Err(Err::NoRoute);
        }
        let back: Vec<(u32, f32)> = goals.iter().map(|g| (g.state, g.rest)).collect();
        let tb = self.reach(q, &back, true, |n, t| t + tf[n as usize] <= cap).ok_or(Err::TooFar)?;
        self.build(q, from, to, &tf, &tb, cap, heading)
    }

    #[allow(clippy::too_many_arguments)]
    fn build(&self, q: &Query, from: Snap, to: Snap, tf: &[f32], tb: &[f32], cap: f32, heading: Option<f64>) -> Result<Local, Err> {
        let mut index = vec![NONE; self.states(q)];
        let mut states = vec![];
        for n in 0..index.len() {
            if tf[n] + tb[n] <= cap {
                index[n] = states.len() as u32;
                states.push(n as u32);
            }
        }
        let (s, e) = (states.len() as u32, states.len() as u32 + 1);
        let mut arcs = vec![];
        // Arcs that turn the moving driver round, by their place in `arcs`.
        let mut turned = HashSet::new();
        for (i, &n) in states.iter().enumerate() {
            self.next(q, n, false, |m, h, turn, _| {
                let j = index[m as usize];
                if j != NONE
                    && m != n
                    && let Some(mut a) = self.arc(q, h, i as u32, j, 1.0, turn)
                    && tf[n as usize] + a.t + tb[m as usize] <= cap
                {
                    // Else the price at the start is dodged by turning in the next cul-de-sac.
                    if heading.is_some() && q.car() && turn == DEAD_END_S {
                        a.safe += U_TURN_S - DEAD_END_S;
                        a.pain += U_TURN_S - DEAD_END_S;
                        turned.insert(arcs.len() as u32);
                    }
                    arcs.push(a);
                }
            });
        }
        // A car has to stop and often may not turn round: on and round the block, unless that takes minutes longer.
        // Anyone else turns around with half a minute of willpower.
        let penalty = |h: u32, a: &mut Arc| {
            let back = heading.is_some_and(|head| self.heading_at(h, from.frac).is_some_and(|dir| angle(head, dir).abs() > 110.0));
            if back {
                let s = if q.car() { U_TURN_S } else { 30.0 };
                a.safe += s;
                a.pain += s;
            }
            // Only a car's price is high enough to upset what counts the turns.
            back && q.car()
        };
        for (n, _, h, part) in self.starts(q, from) {
            if index[n as usize] != NONE
                && let Some(mut a) = self.arc(q, h, s, index[n as usize], part, 0.0)
            {
                if penalty(h, &mut a) {
                    turned.insert(arcs.len() as u32);
                }
                arcs.push(a);
            }
        }
        for g in self.goals(q, to) {
            if index[g.state as usize] != NONE {
                arcs.extend(self.arc(q, g.half, index[g.state as usize], e, g.part, g.turn));
            }
        }
        let direct = if from.frac <= to.frac { from.edge } else { from.edge | REV };
        if from.edge == to.edge
            && self.open(q, direct)
            && let Some(mut a) = self.arc(q, direct, s, e, (from.frac - to.frac).abs(), 0.0)
        {
            if penalty(direct, &mut a) {
                turned.insert(arcs.len() as u32);
            }
            arcs.push(a);
        }
        let nodes = states.iter().map(|&n| self.node(q, n)).collect();
        Ok(Local { sub: Sub::new(states.len() + 2, arcs), s, e, from, to, nodes, turned })
    }

    fn pieces(&self, l: &Local, p: &[u32]) -> Vec<Piece> {
        p.iter()
            .map(|&i| {
                let a = &l.sub.arcs[i as usize];
                let (edge, rev) = (a.id & !REV, a.id & REV != 0);
                let (start, end) = if rev { (1.0, 0.0) } else { (0.0, 1.0) };
                Piece {
                    edge,
                    rev,
                    from: if a.from == l.s { l.from.frac } else { start },
                    to: if a.to == l.e { l.to.frac } else { end },
                    t: a.t,
                }
            })
            .collect()
    }

    fn leg(&self, ctx: &Ctx, r: &RouteReq, from: Snap, to: Snap, heading: Option<f64>, clock: &Clock) -> Result<Leg, Err> {
        // The same subgraph for every kind: otherwise "Direct only" gives another route than the full choice.
        let widest = |t: f64| match r.max_s {
            Some(m) => m.min(4.0 * t + 1800.0).max(t),
            None => limit(r.profile, t),
        };
        let mut q = self.query(ctx, &[from.edge, to.edge], &r.live);
        let shut = self.shut(from.at, to.at, 4.0 * dist(from.at, to.at) / pace(r.profile) + 3600.0, r.profile, clock);
        q.shut = shut.clone();
        self.unlock(&mut q, from.edge, Some(to.edge));
        let search = |q: &Query| {
            let usual = || self.local(q, from, to, widest, heading);
            if r.avoid.is_empty() {
                return usual();
            }
            // The way around may take far longer than the quickest one: look wider, unless the area gets too big.
            // shortcut: a way around longer than twice the usual cap is not found; search it separately if that shows.
            match self.local(q, from, to, |t| 2.0 * widest(t), heading) {
                Err(Err::TooFar) => usual(),
                l => l,
            }
        };
        let l = match search(&q) {
            // Better a way with a warning than none.
            Err(Err::NoRoute | Err::TooFar) if !q.shut.is_empty() => {
                q.shut.clear();
                search(&q)?
            }
            l => l?,
        };
        let t = l.sub.tree(l.s, false, l.e, |a| a.safe as f64);
        let direct = l.sub.path(&t, l.e, false).ok_or(Err::NoRoute)?;
        let base = l.sub.sum(&direct, |a| a.t as f64);
        Ok(Leg { l, direct, base, shut })
    }

    /// Where a graph cut to a corridor along `r.line` breaks: the last point of the line that a way
    /// from its start comes near, and the first from which one comes near its end.
    pub fn gap(&self, r: &GapReq) -> Result<[usize; 2], Err> {
        let [first, .., last] = r.line[..] else { return Err(Err::BadRequest) };
        let ctx = Ctx::new(r.profile, Taste::default(), 0, first);
        let from = self.snap(first, &ctx, 1500.0, None).ok_or(Err::NoWayStart)?;
        let to = self.snap(last, &ctx, 1500.0, None).ok_or(Err::NoWayEnd)?;
        let q = self.query(&ctx, &[from.edge, to.edge], &[]);
        // Squares of 1/32°, two of them around a point count as near.
        let square = |p: LatLon| (((p[0] + 90.0) * 32.0) as i32, ((p[1] + 180.0) * 32.0) as i32);
        let near = |seeds: Vec<(u32, f32)>, back| {
            let d = self.reach(&q, &seeds, back, |_, _| true).ok_or(Err::TooFar)?;
            let seen: HashSet<(i32, i32)> = (0..d.len())
                .filter(|&s| d[s].is_finite())
                .map(|s| square(deg(self.g.nodes()[self.node(&q, s as u32) as usize])))
                .collect();
            Ok(r.line.iter().map(|&p| {
                let (y, x) = square(p);
                (-2..=2).any(|i| (-2..=2).any(|j| seen.contains(&(y + i, x + j))))
            }).collect::<Vec<bool>>())
        };
        let ahead = near(self.starts(&q, from).iter().map(|s| (s.0, s.1)).collect(), false)?;
        let behind = near(self.goals(&q, to).iter().map(|g| (g.state, g.rest)).collect(), true)?;
        let end = r.line.len() - 1;
        Ok([ahead.iter().rposition(|&b| b).unwrap_or(0), behind.iter().position(|&b| b).unwrap_or(end)])
    }

    /// The pieces of edge under the line of a route from this graph, `None` if it came from another one. A shared line will
    /// do: its points are rounded, and those on a straight stretch are missing.
    /// The seconds are without turns and traffic; stretches no edge fits are guessed and added to the next piece.
    fn trace(&self, ctx: &Ctx, line: &[LatLon]) -> Option<Vec<Piece>> {
        const OFF: f64 = 1.5;
        let at = describe::running(line);
        let last = line.len() - 1;
        let snap = |p: LatLon, edge: u32| {
            let mut s = None;
            self.snap_edge(p, edge, None, &mut s);
            s.filter(|s| s.off_m <= OFF)
        };
        // How far beside the line `p` lies, about `m` metres from its start.
        let beside = |p: LatLon, m: f64, slack: f64| {
            let i = at.partition_point(|x| *x < m - slack).max(1);
            (i..=last).take_while(|&i| at[i - 1] <= m + slack).filter_map(|i| {
                let (t, off) = project(p, line[i - 1], line[i]);
                let here = at[i - 1] + t * (at[i] - at[i - 1]);
                (off <= OFF && (here - m).abs() <= slack).then_some((off, here))
            }).min_by(|a, b| a.0.total_cmp(&b.0))
        };
        // Drives on from `m` over the half-edge: the piece, where on the line it ends and how far beside it lies.
        let drive = |h: u32, from: f32, m: f64| {
            let (edge, rev) = (h & !REV, h & REV != 0);
            let e = &self.g.edges()[edge as usize];
            let len = e.len_dm as f64 / 10.0;
            let slack = 2.0 + 0.03 * len;
            let node: f32 = if rev { 0.0 } else { 1.0 };
            // The line may end in the middle of it. No margin: the stored length is rounded, and `beside` allows only `OFF`
            // past the end. A shared line is a little short, so an end that is not on this edge leaves it whole.
            let to = if len * f64::from((node - from).abs()) > at[last] - m { snap(line[last], edge).map_or(node, |s| s.frac) } else { node };
            let pts = describe::cut(&self.g.line(edge, false).into_iter().map(deg).collect::<Vec<_>>(), f64::from(from), f64::from(to));
            let (mut d, mut off, mut end) = (0.0, 0f64, m);
            for w in pts.windows(2) {
                d += dist(w[0], w[1]);
                let b = beside(w[1], m + d, slack)?;
                (off, end) = (off.max(b.0), b.1);
            }
            let t = ctx.time(e, rev).filter(|_| end > m + 0.01 && (to > from) != rev)? * (to - from).abs();
            Some((Piece { edge, rev, from, to, t }, end, off))
        };
        let (mut out, mut lost, mut owed) = (vec![], 0.0, 0.0);
        let (mut m, mut node) = (0.0, None);
        while m < at[last] - 0.01 {
            // On from the last junction; at the start and behind a gap from the middle of any edge there.
            let best = |all: Vec<(u32, f32)>| all.into_iter().filter_map(|(h, from)| drive(h, from, m)).min_by(|a, b| a.2.total_cmp(&b.2));
            let p = describe::point_at(line, &at, m);
            let anew = || {
                let (y, x) = self.grid.cell(Node { lat: (p[0] * 1e7).round() as i32, lon: (p[1] * 1e7).round() as i32 });
                best(self.grid.at(y, x).iter().filter_map(|&i| snap(p, i)).flat_map(|s| [(s.edge, s.frac), (s.edge | REV, s.frac)]).collect())
            };
            let on = node.and_then(|n| best(self.g.out(n).iter().map(|x| (x.edge, if x.edge & REV != 0 { 1.0 } else { 0.0 })).collect()));
            match on.or_else(anew) {
                Some((p, end, _)) => {
                    node = Some(self.head(p.half()));
                    out.push(Piece { t: p.t + std::mem::take(&mut owed), ..p });
                    m = end;
                }
                None => {
                    let next = at[at.partition_point(|x| *x < m + 0.01).min(last)];
                    lost += next - m;
                    owed += ((next - m) / pace(ctx.profile)) as f32;
                    (m, node) = (next, None);
                }
            }
        }
        // An overlapping region knows a part of the line, but not what lies along the rest.
        (!out.is_empty() && lost <= 0.1 * at[last]).then_some(out)
    }

    /// Seconds more for leaving the line for each point and coming back to it, wherever that is quickest.
    /// `None`: no way there and back, or more than 40 minutes for both.
    pub fn detours(&self, r: &DetoursReq) -> Result<Vec<Option<f64>>, Err> {
        const FAR: f32 = 1200.0;
        // A stretch that is not the quickest was taken for its beauty: missing it is no time saved, the more it takes the more
        // is lost. At 1.0 a stop on the quickest way would be free, however much is missed; higher figures than this are
        // further off from what planning anew gives.
        const MISSED: f32 = 1.5;
        let ([start, .., goal], 0..=200) = (&r.line[..], r.at.len()) else { return Err(Err::BadRequest) };
        let ctx = Ctx { avoid: r.avoid.clone(), ..Ctx::new(r.profile, Taste::default(), r.time, *start) };
        let way = self.trace(&ctx, &r.line).ok_or(Err::OutsideRegion)?;
        let (Some(first), Some(last)) = (way.first(), way.last()) else { return Err(Err::OutsideRegion) };
        // What the line needs is open: both its ends and the destination-only ways it runs over.
        let only = |p: &Piece| self.g.edges()[p.edge as usize].access(p.rev) & access::CAR == 0;
        let mine: Vec<u32> = way.iter().filter(|p| p.edge == first.edge || p.edge == last.edge || only(p)).map(|p| p.edge).collect();
        let mut q = self.query(&ctx, &mine, &r.live);
        let most = 4.0 * dist(*start, *goal) / pace(r.profile) + 3600.0;
        q.shut = self.shut(*start, *goal, most, r.profile, &Clock { time: r.time, tz_s: r.tz_s, late: &HashSet::new() });
        if !r.avoid.is_empty() {
            q.shut.extend(self.g.edges().iter().zip(0..).filter(|(e, _)| ctx.avoided(e)).map(|(_, i)| i));
        }
        way.iter().for_each(|p| _ = q.shut.remove(&p.edge));

        // Seconds from the start for each place where one can leave the line and come back to it: start, junctions, end.
        // Doors of the line: (state, seconds between it and the line, which place).
        let key = |h: u32| if q.car() { state(h) } else { self.head(h) };
        let (mut at, mut all, mut leave) = (vec![0f32], 0f32, vec![]);
        for (k, p) in way.iter().enumerate() {
            let h = p.half();
            let turn = if q.car() && k > 0 { self.turn(&q, way[k - 1].half(), h).unwrap_or(0.0) } else { 0.0 };
            let jam = q.live.get(&h).copied().filter(|d| d.is_finite()).unwrap_or(0.0);
            all += turn + p.t + jam * (p.from - p.to).abs();
            if p.left() < 1e-3 {
                leave.push((key(h), 0.0, at.len()));
                at.push(all);
            }
        }
        let (mut back, last_at) = (leave.clone(), at.len());
        at.push(all);
        let [from, to] = [(first, first.from, start), (last, last.to, goal)].map(|(p, frac, &at)| Snap { edge: p.edge, frac, at, off_m: 0.0 });
        // At first only onward in a car, on foot also back; the end can be passed or reached from the other side.
        leave.extend(self.starts(&q, from).iter().filter(|s| !q.car() || s.2 == first.half()).map(|s| (s.0, s.1, 0)));
        leave.push((key(last.half()), self.time(&q, last.half()).unwrap_or(0.0) * last.left(), last_at));
        back.extend(self.goals(&q, to).iter().map(|g| (g.state, g.rest, last_at)));
        // At a junction itself every way out of it and into it is open.
        if !q.car() && (if first.rev { 1.0 - first.from } else { first.from }) < 1e-3 {
            leave.push((self.tail(first.half()), 0.0, 0));
        }
        if last.left() < 1e-3 {
            back.extend(self.g.out(self.head(last.half())).iter().map(|x| (key(x.edge ^ REV), 0.0, last_at)));
        }

        // For each stop the way from the line to its nearest door, `turned`: from there back to it. As (seconds, place on the
        // line): the one with which the whole trip is quickest, or with `near` the shortest one. Also the seconds per state.
        let sweep = |q: &Query, turned: bool, near: bool, slow: &[f32], doors: &[Vec<(u32, f32)>]| {
            let mut seeds: HashMap<u32, (f32, f32, usize)> = HashMap::new();
            for &(n, w, k) in if turned { &back } else { &leave } {
                let v = w + if near { 0.0 } else if turned { all - at[k] + MISSED * slow[k] } else { at[k] - MISSED * slow[k] };
                let s = seeds.entry(n).or_insert((v, w, k));
                if v < s.0 {
                    *s = (v, w, k);
                }
            }
            let mut open: HashMap<u32, Vec<(usize, f32)>> = HashMap::new();
            doors.iter().enumerate().for_each(|(i, d)| d.iter().for_each(|&(n, t)| open.entry(n).or_default().push((i, t))));
            let mut best = vec![(f32::INFINITY, 0); doors.len()];
            let (mut cap, mut left) = (if near { FAR } else { all + MISSED * slow[last_at] + FAR }, doors.iter().filter(|d| !d.is_empty()).count());
            let least = if near || turned { 0.0 } else { all };
            let d = self.reach(q, &seeds.iter().map(|(n, s)| (*n, s.0)).collect::<Vec<_>>(), turned, |n, t| {
                for &(i, rest) in open.get(&n).filter(|_| t <= cap).into_iter().flatten() {
                    left -= usize::from(best[i].0.is_infinite());
                    if t + rest < best[i].0 {
                        best[i] = (t + rest, n);
                    }
                }
                if left == 0 {
                    cap = cap.min(best.iter().map(|b| b.0).filter(|b| b.is_finite()).fold(least, f32::max));
                    left = usize::MAX;
                }
                t <= cap
            }).ok_or(Err::TooFar)?;
            let found: Vec<Option<(f32, usize)>> = best.iter().map(|&(t, mut n)| {
                // Back along the way found, to where it left the line.
                let mut seen = HashSet::new();
                while t.is_finite() && seen.insert(n) {
                    let mut before = (f32::INFINITY, n);
                    self.next(q, n, !turned, |m, _, turn, time| {
                        let v = d[m as usize] + turn + time;
                        if v < before.0 && !seen.contains(&m) {
                            before = (v, m);
                        }
                    });
                    if let Some(s) = seeds.get(&n).filter(|s| s.0 <= before.0) {
                        return Some((t - s.0 + s.1, s.2));
                    }
                    n = before.1;
                }
                None
            }).collect();
            Ok((d, found))
        };
        let local = q.local.clone();
        // Both on the same edge: straight there.
        let direct = |q: &Query, a: Snap, b: Snap| {
            let h = a.edge | if a.frac > b.frac { REV } else { 0 };
            self.time(q, h).filter(|_| a.edge == b.edge).map(|t| t * (a.frac - b.frac).abs())
        };
        let ask = |q: &mut Query, stops: &[Snap]| {
            let (mut there, mut home, mut near) = (vec![], vec![], vec![]);
            for &s in stops {
                // What only this stop needs is open for no other: its own edge, and the destination-only ways around it.
                let mut own = if q.car() { self.local_ways(&[s.edge]) } else { HashSet::new() };
                own.retain(|i| !local.contains(i));
                q.local.extend(&own);
                let shut = q.shut.remove(&s.edge);
                let closed: Vec<u32> = [s.edge, s.edge | REV].into_iter().filter(|h| q.live.get(h).is_some_and(|d| d.is_infinite())).collect();
                closed.iter().for_each(|h| _ = q.live.remove(h));
                let hidden = |n: u32| q.car() && {
                    let (i, rev) = (half(n) & !REV, half(n) & REV != 0);
                    i == s.edge && (shut || !closed.is_empty()) || own.contains(&i) && self.g.edges()[i as usize].access(rev) & access::CAR == 0
                };
                // A piece of free road among them is cut off as well.
                let inside = |n: u32| hidden(n) || q.car() && {
                    let (e, main) = (&self.g.edges()[(half(n) & !REV) as usize], self.main_net());
                    !(main[e.a as usize] && main[e.b as usize])
                };
                let doors = |seeds: Vec<(u32, f32)>, turned| {
                    if !seeds.iter().any(|x| inside(x.0)) {
                        return Ok(seeds);
                    }
                    let mut out = vec![];
                    self.reach(q, &seeds, turned, |n, t| {
                        if !hidden(n) {
                            out.push((n, t));
                        }
                        inside(n) && t <= FAR
                    }).map(|_| out).ok_or(Err::TooFar)
                };
                there.push(doors(self.goals(q, s).iter().map(|g| (g.state, g.rest)).collect(), true)?);
                home.push(doors(self.starts(q, s).iter().map(|s| (s.0, s.1)).collect(), false)?);
                let ahead = !q.car() || (s.frac < from.frac) == first.rev;
                near.push([direct(q, from, s).filter(|_| ahead).map(|t| (t, 0)), direct(q, s, to).map(|t| (t, last_at))]);
                own.iter().for_each(|i| _ = q.local.remove(i));
                q.shut.extend(shut.then_some(s.edge));
                q.live.extend(closed.iter().map(|&h| (h, f32::INFINITY)));
            }
            let (quick, go) = sweep(q, false, false, &vec![0.0; at.len()], &there)?;
            // How much later than by the quickest way one is at each place of the line.
            let mut slow = vec![0f32; at.len()];
            leave.iter().for_each(|l| slow[l.2] = slow[l.2].max(at[l.2] + l.1 - quick[l.0 as usize]));
            back.iter().filter(|b| b.2 == last_at).for_each(|b| slow[last_at] = slow[last_at].max(all - quick[b.0 as usize] - b.1));
            (1..slow.len()).for_each(|k| slow[k] = slow[k].max(slow[k - 1]));
            let (mut go, mut come) = (vec![go], vec![sweep(q, true, false, &slow, &home)?.1]);
            // On the quickest way that is all there is to know.
            if slow[last_at] > 1.0 {
                go.extend([sweep(q, false, false, &slow, &there)?.1, sweep(q, false, true, &slow, &there)?.1]);
                come.push(sweep(q, true, true, &slow, &home)?.1);
            }
            let extra = |k: usize| {
                let ways = |by: &[Vec<Option<(f32, usize)>>], own| by.iter().map(|b| b[k]).chain([own]).flatten().collect::<Vec<(f32, usize)>>();
                let (go, come) = (ways(&go, near[k][0]), ways(&come, near[k][1]));
                go.iter().flat_map(|&(t, i)| come.iter().map(move |&(u, j)| (t + u, i, j)))
                    .map(|(t, i, j)| t + at[i] - at[j] + MISSED * (slow[j] - slow[i]).max(0.0)).fold(f32::INFINITY, f32::min)
            };
            Ok((0..stops.len()).map(extra).collect::<Vec<f32>>())
        };
        let mut out: Vec<Option<f64>> = vec![None; r.at.len()];
        let mut open: Vec<(usize, Snap)> = vec![];
        for (k, &p) in r.at.iter().enumerate() {
            let Some(s) = self.snap(p, &ctx, VIA_M, None) else { continue };
            if way.iter().any(|p| p.edge == s.edge && (p.from.min(p.to)..=p.from.max(p.to)).contains(&s.frac)) {
                out[k] = Some(0.0);
            } else {
                open.push((k, s));
            }
        }
        while !open.is_empty() {
            let extra = ask(&mut q, &open.iter().map(|o| o.1).collect::<Vec<_>>())?;
            for (o, t) in open.iter().zip(&extra).filter(|x| *x.1 <= 2.0 * FAR) {
                out[o.0] = Some(t.max(0.0) as f64);
            }
            // As when planning: what is to be avoided or closed only counts while there is another way.
            if q.shut.is_empty() {
                break;
            }
            open.retain(|o| out[o.0].is_none());
            q.shut.clear();
        }
        Ok(out)
    }

    pub fn route(&self, r: &RouteReq) -> Result<Routes, Err> {
        self.until_open(|over| self.route_once(r, over))
    }

    /// Searches again when the way reaches a gate only after it closes.
    fn until_open(&self, find: impl Fn(&mut HashSet<u32>) -> Result<Routes, Err>) -> Result<Routes, Err> {
        let mut over = HashSet::new();
        let (mut out, mut known) = (find(&mut over)?, 0);
        for _ in 0..2 {
            if over.len() == known {
                break;
            }
            known = over.len();
            // Nothing else to be found: then the way there was, with its warning.
            let Ok(next) = find(&mut over) else { break };
            out = next;
        }
        Ok(out)
    }

    fn route_once(&self, r: &RouteReq, over: &mut HashSet<u32>) -> Result<Routes, Err> {
        if !self.contains(r.from) || !self.contains(r.to) {
            return Err(Err::OutsideRegion);
        }
        if r.via.len() > MAX_VIA {
            return Err(Err::BadRequest);
        }
        let mut last = r.from;
        let air: f64 = r.via.iter().chain([&r.to]).map(|&p| dist(std::mem::replace(&mut last, p), p)).sum();
        // Daylight at the middle of the trip, not only when setting off.
        let ctx = Ctx { avoid: r.avoid.clone(), ..Ctx::new(r.profile, r.taste, r.time + (air / pace(r.profile) * 0.6) as i64, r.from) };
        let from = self.snap(r.from, &ctx, 1500.0, r.heading).ok_or(Err::NoWayStart)?;
        let to = self.snap(r.to, &ctx, 1500.0, None).ok_or(Err::NoWayEnd)?;
        let mut out = Routes { region: self.g.meta.id.clone(), ..Routes::default() };
        // Stops in order, first and last are start and destination; with the numbers of the via points there.
        let mut stops = vec![(from, vec![])];
        for (i, &p) in r.via.iter().enumerate() {
            match self.snap(p, &ctx, VIA_M, None) {
                Some(s) => stops.push((s, vec![i as u32])),
                None => out.skipped_via.push(i as u32),
            }
        }
        stops.push((to, vec![]));
        let mut legs: Vec<Leg> = vec![];
        while legs.len() + 1 < stops.len() {
            let i = legs.len();
            let (a, b) = (stops[i].0, stops[i + 1].0);
            let (via_a, via_b) = (i > 0, i + 2 < stops.len());
            // Stops at the same spot become one: they are then reached or skipped together.
            if dist(a.at, b.at) < 10.0 {
                if via_b {
                    let same = stops.remove(i + 1).1;
                    stops[i].1.extend(same);
                } else if via_a {
                    let same = stops.remove(i).1;
                    stops[i].1.extend(same);
                    legs.pop();
                } else {
                    // With via points this means: none of them could be reached.
                    return Err(if r.via.is_empty() { Err::TooClose } else { Err::NoRoute });
                }
                continue;
            }
            let clock = Clock { time: r.time + legs.iter().map(|g| g.base).sum::<f64>() as i64, tz_s: r.tz_s, late: over };
            match self.leg(&ctx, r, a, b, r.heading.filter(|_| i == 0), &clock) {
                Ok(leg) => legs.push(leg),
                Err(Err::NoRoute) if via_b => out.skipped_via.extend(stops.remove(i + 1).1),
                // There was a way there, but none onward from it.
                Err(Err::NoRoute) if via_a => {
                    out.skipped_via.extend(stops.remove(i).1);
                    legs.pop();
                }
                Err(e) => return Err(e),
            }
        }
        out.skipped_via.sort_unstable();
        let time = |p: &[Piece]| p.iter().map(|p| p.t as f64).sum::<f64>();
        let base: f64 = legs.iter().map(|g| g.base).sum();
        let shut: HashSet<u32> = legs.iter().flat_map(|g| &g.shut).copied().collect();
        let late = r.max_s.is_some_and(|m| base > m);
        let free = r.max_s.filter(|_| !late).map(|m| m.min(4.0 * base + 1800.0));
        let wanted = match r.only {
            Some(k) => vec![k],
            None => vec![Kind::Scenic, Kind::Balanced, Kind::Direct],
        };
        let mut taken: Vec<Vec<Piece>> = vec![];
        let jams = if ctx.profile == Profile::Car { self.traffic(&r.live, |l| l.delay_s) } else { HashMap::new() };
        // How much beauty each minute over the shortest way has to bring. More behind the wheel, less with a given time.
        let extra = match (r.profile, free) {
            (Profile::Car, _) => 0.3,
            (_, Some(_)) => 0.06,
            _ => 0.1,
        };
        let mut gap = 0.0;
        let mut find = |kind: Kind| -> Result<Vec<Piece>, Err> {
            // The budget is for the whole trip.
            let plan = match (kind, free) {
                (Kind::Direct | Kind::Round, _) => None,
                (Kind::Scenic, Some(f)) => Some((LAMBDA_FREE, f)),
                (Kind::Scenic, None) => Some((LAMBDA_SCENIC, limit(r.profile, base))),
                (Kind::Balanced, f) => Some((LAMBDA_BALANCED, (base * 1.25 + 180.0).min(f.unwrap_or(f64::INFINITY)))),
            };
            let (mut spent, mut rest) = (0.0, base);
            let mut all: Vec<Piece> = vec![];
            for g in &legs {
                let path = match plan {
                    None => g.direct.clone(),
                    Some((lambda, total)) => {
                        // What earlier sections do not need is left for the later ones.
                        let budget = ((total - spent) * (g.base / rest)).max(g.base);
                        let s = g.l.sub.constrained(g.l.s, g.l.e, lambda, budget, LABELS).ok_or(Err::NoRoute)?;
                        gap = f64::max(gap, s.gap);
                        // The price of turning round would count as ugliness there, and any long enough loop would beat it.
                        let turns = s.path.iter().any(|a| g.l.turned.contains(a));
                        if kind == Kind::Scenic && !turns { self.detour(&g.l, s.path, lambda, budget, extra) } else { s.path }
                    }
                };
                let pieces = self.pieces(&g.l, &path);
                spent += time(&pieces);
                rest -= g.base;
                join(&mut all, pieces);
            }
            Ok(all)
        };
        for kind in wanted {
            let mut path = find(kind)?;
            let mut route = describe::route(self, &ctx, kind, &path, &jams);
            // "Most scenic" must never be less scenic than another kind.
            if kind == Kind::Scenic {
                for other in [Kind::Balanced, Kind::Direct] {
                    let p = find(other)?;
                    let o = describe::route(self, &ctx, kind, &p, &jams);
                    if o.beauty > route.beauty || o.beauty == route.beauty && o.dur_s < route.dur_s {
                        (path, route) = (p, o);
                    }
                }
            }
            // Offer almost identical ways only once. "Direct" stays whenever it saves half a minute: it is what one compares with.
            let same = |t: &Vec<Piece>| overlap(t, &path) > 0.9 && (time(t) - time(&path)).abs() < 0.05 * base;
            if let Some(i) = taken.iter().position(same) {
                if kind != Kind::Direct || out.routes[i].kind == Kind::Scenic && time(&taken[i]) - time(&path) < 30.0 {
                    continue;
                }
                if out.routes[i].kind != Kind::Scenic {
                    out.routes.remove(i);
                    taken.remove(i);
                }
            }
            if late {
                route.warn.push(Warn::Late);
            }
            if from.off_m > 50.0 || to.off_m > 50.0 {
                route.warn.push(Warn::FarSnap);
            }
            if self.meets_closed(&path, r.time, r.tz_s, &shut, over) {
                route.warn.push(Warn::Closed);
            }
            out.routes.push(route);
            taken.push(path);
        }
        out.gap = gap;
        if out.routes.len() > 1 {
            let all = out.routes.clone();
            out.routes.retain(|a| a.kind == Kind::Scenic || !all.iter().any(|b| b.kind != a.kind && beats(b, a)));
        }
        Ok(out)
    }

    /// The smallest sum never goes to the water by choice when start and destination lie away from it: every extra
    /// minute costs. So let it compete against ways via scenic places, measured per minute.
    fn detour(&self, l: &Local, plain: Path, lambda: f64, budget: f64, extra: f64) -> Path {
        const CANDIDATES: usize = 16;
        const CELL_M: f64 = 350.0;
        // Else all candidates may come from the same park.
        const APART_M: f64 = 700.0;
        let w = |a: &Arc| a.pain as f64 + lambda * a.t as f64;
        let time = |p: &[u32]| l.sub.sum(p, |a| a.t as f64);
        let (there, home) = (l.sub.tree(l.s, false, NONE, w), l.sub.tree(l.e, true, NONE, w));
        let (go, back) = (along(&l.sub, &there, false), along(&l.sub, &home, true));
        let base = time(&plain);
        let rate = |pain: f64, t: f64| pain / t + extra * (t / base - 1.0);
        let mut cells: HashMap<(i32, i32), (f64, u32)> = HashMap::new();
        for (i, &n) in l.nodes.iter().enumerate() {
            let t = go[i] + back[i];
            if !t.is_finite() || t > budget {
                continue;
            }
            let r = rate(there.dist[i] + home.dist[i], t);
            let p = deg(self.g.nodes()[n as usize]);
            let step = CELL_M / 111_195.0;
            let cell = ((p[0] / step) as i32, (p[1] * l.from.at[0].to_radians().cos() / step) as i32);
            let best = cells.entry(cell).or_insert((f64::INFINITY, NONE));
            if (r, i as u32) < *best {
                *best = (r, i as u32);
            }
        }
        let mut turn: Vec<(f64, u32)> = cells.into_values().collect();
        turn.sort_by(|a, b| a.0.total_cmp(&b.0).then(a.1.cmp(&b.1)));
        let pain = |p: &[u32]| l.sub.sum(p, w);
        let mut best = (rate(pain(&plain), base) + 1.5 * self.doubled(l, &plain) / base, plain);
        let mut tried: Vec<LatLon> = vec![];
        for (_, n) in turn {
            if tried.len() == CANDIDATES {
                break;
            }
            let here = deg(self.g.nodes()[l.nodes[n as usize] as usize]);
            if tried.iter().any(|&p| dist(p, here) < APART_M) {
                continue;
            }
            tried.push(here);
            let Some(out) = l.sub.path(&there, n, false) else { continue };
            let used: HashSet<u32> = out.iter().map(|&i| l.sub.arcs[i as usize].id & !REV).collect();
            let again = |a: &Arc| used.contains(&(a.id & !REV));
            let rest = l.sub.tree(n, false, l.e, |a| w(a) * if again(a) { 5.0 } else { 1.0 });
            let Some(rest) = l.sub.path(&rest, l.e, false) else { continue };
            // The place is any node near something pretty: one off the way is not worth walking in and out again.
            let path = unspur(&l.sub, &out.into_iter().chain(rest).collect::<Path>());
            let mut seen = HashSet::new();
            let twice = l.sub.sum(&path, |a| if seen.insert(a.id & !REV) { 0.0 } else { a.t as f64 });
            let t = time(&path);
            let r = rate(pain(&path), t) + 1.5 * twice.max(self.doubled(l, &path)) / t;
            if t <= budget && r < best.0 {
                best = (r, path);
            }
        }
        best.1
    }

    /// Seconds a way runs back right next to itself, e.g. out and back on a jetty.
    fn doubled(&self, l: &Local, path: &[u32]) -> f64 {
        const CELL_M: f64 = 30.0;
        const AFTER_M: f64 = 400.0;
        let at = |i: u32| if i == l.s { l.from.at } else if i == l.e { l.to.at } else { deg(self.g.nodes()[l.nodes[i as usize] as usize]) };
        let (dy, dx) = (CELL_M / 111_195.0, CELL_M / 111_195.0 / l.from.at[0].to_radians().cos());
        let mut seen: HashMap<(i32, i32), f64> = HashMap::new();
        let (mut gone, mut sum) = (0.0, 0.0);
        for &i in path {
            let a = &l.sub.arcs[i as usize];
            let (p, q) = (at(a.from), at(a.to));
            let len = dist(p, q);
            let n = (len / CELL_M).ceil().max(1.0) as usize;
            for k in 1..=n {
                gone += len / n as f64;
                let f = k as f64 / n as f64;
                let c = (((p[0] + (q[0] - p[0]) * f) / dy) as i32, ((p[1] + (q[1] - p[1]) * f) / dx) as i32);
                let near = (-1..=1).flat_map(|y| (-1..=1).map(move |x| (c.0 + y, c.1 + x)));
                if near.filter_map(|c| seen.get(&c)).any(|&m| gone - m > AFTER_M) {
                    sum += a.t as f64 / n as f64;
                }
                seen.entry(c).or_insert(gone);
            }
        }
        sum
    }

    /// Round trips: scenic way to a turning point, back on other ways where possible.
    pub fn round(&self, r: &RoundReq) -> Result<Routes, Err> {
        self.until_open(|over| match self.round_once(r, over, false) {
            // Locked in with too little space for a round.
            Err(Err::NoRoute) if r.tz_s.is_some() => self.round_once(r, over, true),
            x => x,
        })
    }

    fn round_once(&self, r: &RoundReq, over: &mut HashSet<u32>, unlock: bool) -> Result<Routes, Err> {
        if !self.contains(r.from) {
            return Err(Err::OutsideRegion);
        }
        if !(300.0..=6.0 * 3600.0).contains(&r.dur_s) {
            return Err(Err::BadRequest);
        }
        let ctx = Ctx { avoid: r.avoid.clone(), ..Ctx::new(r.profile, r.taste, r.time + (r.dur_s * 0.6) as i64, r.from) };
        let at = self.snap(r.from, &ctx, 1500.0, None).ok_or(Err::NoWayStart)?;
        let cap = r.dur_s as f32;
        let mut q = self.query(&ctx, &[at.edge], &r.live);
        let shut = self.shut(at.at, at.at, 1.5 * r.dur_s, r.profile, &Clock { time: r.time, tz_s: r.tz_s, late: over });
        q.shut = shut.clone();
        // Whoever starts on a closed stretch gets off it.
        q.shut.remove(&at.edge);
        if unlock {
            self.unlock(&mut q, at.edge, None);
        }
        let seeds: Vec<(u32, f32)> = self.starts(&q, at).iter().map(|s| (s.0, s.1)).collect();
        let tf = self.reach(&q, &seeds, false, |_, t| t <= cap * 0.6).ok_or(Err::TooFar)?;
        let back: Vec<(u32, f32)> = self.goals(&q, at).iter().map(|g| (g.state, g.rest)).collect();
        let tb = self.reach(&q, &back, true, |n, t| t + tf[n as usize] <= cap).ok_or(Err::TooFar)?;
        let l = self.build(&q, at, at, &tf, &tb, cap, None)?;
        let w = |a: &Arc| a.pain as f64 + LAMBDA_SCENIC * a.t as f64;
        let there = l.sub.tree(l.s, false, NONE, w);
        let sunset = sun::next_sunset(r.time, r.from[0], r.from[1]).map(|s| (s - r.time) as f64);

        // The most pleasant turning point per compass direction and distance.
        const DIRS: usize = 12;
        const RINGS: usize = 3;
        let mut turn = [(f64::INFINITY, NONE); DIRS * RINGS];
        let time = along(&l.sub, &there, false);
        for (i, &n) in l.nodes.iter().enumerate() {
            let (t, c) = (time[i], there.dist[i]);
            let ring = (t / r.dur_s - 0.26) / 0.08;
            if !c.is_finite() || !(0.0..RINGS as f64).contains(&ring) {
                continue;
            }
            let dir = (bearing_deg(at.at, deg(self.g.nodes()[n as usize])) / 360.0 * DIRS as f64) as usize % DIRS;
            let slot = dir * RINGS + ring as usize;
            let mut score = c / t;
            // Be at a place with a view for sunset.
            if let Some(s) = sunset
                && (t - (s - 300.0)).abs() < 600.0
            {
                let best = self.g.out(n).iter().map(|h| {
                    let f = &self.g.edges()[(h.edge & !REV) as usize].f;
                    f[crate::format::feat::VIEW].max(f[crate::format::feat::SEA])
                });
                score -= 0.3 * best.max().unwrap_or(0) as f64 / 255.0;
            }
            if score < turn[slot].0 {
                turn[slot] = (score, i as u32);
            }
        }
        let mut found: Vec<(f64, Path)> = vec![];
        for (k, &(_, n)) in turn.iter().enumerate().filter(|t| t.1.1 != NONE) {
            let out = l.sub.path(&there, n, false).unwrap_or_default();
            let used: HashSet<u32> = out.iter().map(|&i| l.sub.arcs[i as usize].id & !REV).collect();
            let back = l.sub.tree(n, false, l.e, |a| w(a) * if used.contains(&(a.id & !REV)) { 4.0 } else { 1.0 });
            let Some(home) = l.sub.path(&back, l.e, false) else { continue };
            let full: Path = out.into_iter().chain(home).collect();
            let short = unspur(&l.sub, &full);
            let timed = |p: Path| {
                let t = l.sub.sum(&p, |a| a.t as f64);
                let miss = (t - r.dur_s).abs() / r.dur_s;
                (miss <= 0.2).then_some((p, t, miss))
            };
            // Without the dead end at the turning point, unless the time is only met with it.
            let Some((path, t, miss)) = timed(short).or_else(|| timed(full)) else { continue };
            let mut seen = HashSet::new();
            let again = l.sub.sum(&path, |a| if seen.insert(a.id & !REV) { 0.0 } else { a.t as f64 });
            let pain = l.sub.sum(&path, |a| a.pain as f64) / t;
            let luck = (hash(r.seed, k as u32) % 1000) as f64 / 1000.0 * if r.seed == 0 { 0.0 } else { 0.15 };
            found.push((pain + 1.5 * again / t + (miss - 0.08).max(0.0) * 1.5 + luck, path));
        }
        found.sort_by(|a, b| a.0.total_cmp(&b.0));
        let mut out = Routes { region: self.g.meta.id.clone(), ..Routes::default() };
        let mut taken: Vec<Vec<Piece>> = vec![];
        for (_, p) in found {
            let p = self.pieces(&l, &p);
            if taken.len() < 3 && taken.iter().all(|t| overlap(t, &p) < 0.5) {
                let mut route = describe::route(self, &ctx, Kind::Round, &p, &q.live);
                if self.meets_closed(&p, r.time, r.tz_s, &shut, over) {
                    route.warn.push(Warn::Closed);
                }
                out.routes.push(route);
                taken.push(p);
            }
        }
        if out.routes.is_empty() { Err(Err::NoRoute) } else { Ok(out) }
    }

}

/// Duration along the tree to every node; `back` for trees searched backwards.
/// Follows the tree itself: by cost, a free first step (start right at a junction) could come before its parent.
fn along(sub: &Sub, t: &crate::solve::Tree, back: bool) -> Vec<f64> {
    let mut out = vec![f64::INFINITY; sub.n];
    let mut open = vec![];
    for n in (0..sub.n as u32).filter(|&n| t.dist[n as usize].is_finite()) {
        let mut at = n;
        while !out[at as usize].is_finite() && t.via[at as usize] != NONE {
            open.push(at);
            let a = &sub.arcs[t.via[at as usize] as usize];
            at = if back { a.to } else { a.from };
        }
        let mut sum = if t.via[at as usize] == NONE { 0.0 } else { out[at as usize] };
        out[at as usize] = sum;
        while let Some(k) = open.pop() {
            sum += sub.arcs[t.via[k as usize] as usize].t as f64;
            out[k as usize] = sum;
        }
    }
    out
}

/// Not slower and at least as scenic.
fn beats(a: &Route, b: &Route) -> bool {
    a.dur_s <= b.dur_s && a.beauty >= b.beauty
}

/// Share of the time of `b` that also occurs in `a`.
fn overlap(a: &[Piece], b: &[Piece]) -> f64 {
    let ids: HashSet<u32> = a.iter().map(|p| p.edge).collect();
    let all: f64 = b.iter().map(|p| p.t as f64).sum();
    b.iter().filter(|p| ids.contains(&p.edge)).map(|p| p.t as f64).sum::<f64>() / all.max(1e-9)
}

/// Appends the next section. If it goes on in the same direction at a via point in the middle of an edge,
/// it stays one piece, so nothing is announced there.
fn join(all: &mut Vec<Piece>, next: Vec<Piece>) {
    let mut next = next.into_iter();
    if let (Some(a), Some(b)) = (all.last_mut(), next.as_slice().first().copied())
        && a.edge == b.edge && a.rev == b.rev && a.to == b.from && a.to > 0.0 && a.to < 1.0
    {
        a.to = b.to;
        a.t += b.t;
        next.next();
    }
    all.extend(next);
}

pub fn bearing_deg(a: LatLon, b: LatLon) -> f64 {
    let k = a[0].to_radians().cos();
    ((b[1] - a[1]) * k).atan2(b[0] - a[0]).to_degrees().rem_euclid(360.0)
}

/// Difference of two directions, −180..180, positive = right.
pub fn angle(from: f64, to: f64) -> f64 {
    (to - from + 540.0).rem_euclid(360.0) - 180.0
}

fn hash(a: u32, b: u32) -> u32 {
    let mut x = (a.wrapping_mul(0x9E37_79B9)) ^ b.wrapping_mul(0x85EB_CA6B);
    x ^= x >> 15;
    x = x.wrapping_mul(0x2C1B_3C6D);
    x ^ (x >> 13)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{Line, Speed};
    use crate::format::{Ban, Camera, Meta, Raw};
    use proptest::prelude::*;

    const N: u32 = 3;

    /// Small grid with gaps, one-ways, destination-only ways and turn restrictions.
    fn town(bits: &[u32]) -> Raw {
        let mut r = Raw { meta: Meta { id: "test".into(), ..Meta::default() }, ..Raw::default() };
        for i in 0..N * N {
            let j = (bits[i as usize] & 0x7fff) as i32;
            r.nodes.push(Node { lat: 535_500_000 + (i / N) as i32 * 12_000 + j % 3000, lon: 99_900_000 + (i % N) as i32 * 20_000 + j % 5000 });
        }
        let mut k = 0;
        for i in 0..N * N {
            for to in [(i % N + 1 < N).then_some(i + 1), (i / N + 1 < N).then_some(i + N)].into_iter().flatten() {
                k += 1;
                let b = bits[(k + 9) % bits.len()].rotate_left(k as u32);
                if b % 9 == 0 {
                    continue;
                }
                let all = access::FOOT | access::BIKE | access::SCOOTER;
                let fwd = all | if (b >> 3) % 9 == 0 { access::CAR_DEST } else { access::CAR };
                let back = if (b >> 7) % 4 == 0 { access::FOOT } else { fwd };
                let len = dist(deg(r.nodes[i as usize]), deg(r.nodes[to as usize]));
                r.edges.push(Edge {
                    a: i,
                    b: to,
                    len_dm: (len * 10.0) as u32,
                    class: if b % 5 == 0 { Class::Residential } else { Class::Tertiary } as u8,
                    access: fwd | back << access::BACK,
                    speed: [30 + (b % 70) as u8; 2],
                    beauty: (b >> 8) as u8,
                    ..Edge::default()
                });
            }
        }
        r.link();
        for n in 0..r.nodes.len() {
            let leaving = &r.halves[r.first[n] as usize..r.first[n + 1] as usize];
            for x in leaving {
                for y in leaving {
                    if (x.edge.wrapping_mul(2_654_435_761) ^ y.edge.wrapping_mul(40_503) ^ bits[n]) % 5 == 0 {
                        r.bans.push(Ban { from: x.edge ^ REV, via: n as u32, to: y.edge });
                    }
                }
            }
        }
        r.bans.sort_unstable_by_key(|b| (b.from, b.to));
        r
    }

    /// All allowed drives that use no half-edge twice, with its own version of the rules.
    struct Full<'a> {
        r: &'a Region,
        q: &'a Query<'a>,
        goals: Vec<Goal>,
        budget: f64,
        lambda: f64,
        /// Best `pain + lambda·t` within the budget and best `safe` without budget.
        best: (f64, f64),
        seen: Vec<u32>,
    }

    impl Full<'_> {
        fn usable(&self, h: u32) -> bool {
            let (e, rev) = (&self.r.g.edges()[(h & !REV) as usize], h & REV != 0);
            let shut = self.q.live.get(&h) == Some(&f32::INFINITY);
            self.q.ctx.allowed(e, rev) && !shut && (!self.q.car() || e.access(rev) & access::CAR != 0 || self.q.local.contains(&(h & !REV)))
        }

        fn end(&mut self, a: Arc, t: f64, value: f64, safe: f64) {
            self.best.1 = self.best.1.min(safe + a.safe as f64);
            if t + a.t as f64 <= self.budget {
                self.best.0 = self.best.0.min(value + a.pain as f64 + self.lambda * a.t as f64);
            }
        }

        /// At the end of half-edge `h`.
        fn go(&mut self, h: u32, t: f64, value: f64, safe: f64) {
            let here = if self.q.car() { state(h) } else { self.r.head(h) };
            for i in 0..self.goals.len() {
                let g = &self.goals[i];
                if g.state == here {
                    let a = self.r.arc(self.q, g.half, 0, 0, g.part, g.turn).expect("goals are passable");
                    self.end(a, t, value, safe);
                }
            }
            if value >= self.best.0 && safe >= self.best.1 {
                return;
            }
            let via = self.r.head(h);
            let dead_end = !self.r.g.out(via).iter().any(|y| y.edge != h ^ REV && self.usable(y.edge));
            for x in self.r.g.out(via).to_vec() {
                let x = x.edge;
                if !self.usable(x) || self.seen.contains(&x) {
                    continue;
                }
                let car = self.q.car();
                if car && (self.r.g.bans().contains(&Ban { from: h, via, to: x }) || x == h ^ REV && !dead_end) {
                    continue;
                }
                let turn = if car { self.r.turn(self.q, h, x).expect("just checked: allowed") } else { 0.0 };
                let a = self.r.arc(self.q, x, 0, 0, 1.0, turn).expect("passable");
                let after = t + a.t as f64;
                let value = if after <= self.budget && value.is_finite() { value + a.pain as f64 + self.lambda * a.t as f64 } else { f64::INFINITY };
                if value >= self.best.0 && safe + a.safe as f64 >= self.best.1 {
                    continue;
                }
                self.seen.push(x);
                self.go(x, after, value, safe + a.safe as f64);
                self.seen.pop();
            }
        }
    }

    fn spot() -> impl Strategy<Value = LatLon> {
        (0.0..1.0f64, 0.0..1.0f64).prop_map(|(y, x)| [53.55 + y * 0.0026, 9.99 + x * 0.0045])
    }

    /// Straight road A–B–C–E with a detour over D from A to C.
    fn fork() -> Region {
        Region::new(Graph::from_raw(&fork_raw()), 1_000)
    }

    fn fork_raw() -> Raw {
        let mut raw = Raw { meta: Meta { id: "test".into(), bbox: [53.54, 9.98, 53.56, 10.01], ..Meta::default() }, ..Raw::default() };
        for (lat, lon) in [(53.5500, 9.9900), (53.5500, 9.9930), (53.5500, 9.9960), (53.5512, 9.9930), (53.5500, 9.9990)] {
            raw.nodes.push(Node { lat: (lat * 1e7) as i32, lon: (lon * 1e7) as i32 });
        }
        for (a, b) in [(0, 1), (1, 2), (0, 3), (3, 2), (2, 4)] {
            let len_dm = (dist(deg(raw.nodes[a]), deg(raw.nodes[b])) * 10.0) as u32;
            raw.edges.push(Edge { a: a as u32, b: b as u32, len_dm, class: Class::Tertiary as u8, access: (access::CAR | access::FOOT) * 17, speed: [50, 30], ..Edge::default() });
        }
        raw.link();
        // Measures eastward, halfway from A to B.
        raw.cameras.push(Camera { lat: 535_500_000, lon: 99_915_000, dir: 90, speed: 50, kind: camera::FIXED });
        raw
    }

    /// The fork with opening hours on some edges.
    fn gated(edges: &[u32], spec: &str, change: impl Fn(&mut Raw)) -> Region {
        let mut raw = fork_raw();
        let spec = raw.add_string(spec);
        raw.hours = edges.iter().map(|&edge| Hours { edge, spec }).collect();
        change(&mut raw);
        Region::new(Graph::from_raw(&raw), 1_000)
    }

    #[test]
    fn closed_gates() {
        const MONDAY: i64 = 1_797_206_400 - 3600; // 2026-12-14 00:00 in Hamburg
        let (a, e) = ([53.55, 9.9901], [53.55, 9.998]);
        let walk = |r: &Region, to, time, tz_s| {
            let req = RouteReq { from: a, to, only: Some(Kind::Direct), time: MONDAY + time, tz_s, ..RouteReq::default() };
            r.route(&req).unwrap().routes.remove(0)
        };
        let (day, night, tz) = (12 * 3600, 22 * 3600, Some(3600));
        let plain = walk(&fork(), e, night, tz);
        let same = |x: &Route| (x.line == plain.line, x.dur_s == plain.dur_s, x.warn.contains(&Warn::Closed));

        // Around the closed gate at night, straight on by day.
        let gate = gated(&[1], "Mo-Su 09:00-21:00", |_| ());
        let around = walk(&gate, e, night, tz);
        assert!(around.len_m > plain.len_m + 50.0 && !around.warn.contains(&Warn::Closed));
        assert_eq!(same(&walk(&gate, e, day, tz)), (true, true, false));
        // Who does not say what time it is there gets what there was before; what is unclear closes nothing.
        assert_eq!(same(&walk(&gate, e, night, None)), (true, true, false));
        assert_eq!(same(&walk(&gated(&[1], "Mo-Su 09:00-21:00 \"nach Absprache\"", |_| ()), e, night, tz)), (true, true, false));

        // Behind the gate, without another way in: the same way with a warning.
        assert_eq!(same(&walk(&gated(&[1, 3], "Mo-Su 09:00-21:00", |_| ()), e, night, tz)), (true, true, true));

        // A long climb on both ways: open at the first guess, closed on arrival.
        let hill = |r: &mut Raw| [0, 2].iter().for_each(|&i| r.edges[i].up_dm = 5000);
        let slow = walk(&gated(&[1], "Mo-Su 09:00-22:25", hill), e, night, tz);
        assert!(slow.dur_s > 3000.0 && slow.len_m > plain.len_m + 50.0 && !slow.warn.contains(&Warn::Closed), "{slow:?}");
        assert!(walk(&gated(&[1], "Mo-Su 09:00-23:30", hill), e, night, tz).len_m < plain.len_m + 1.0);

        // Round trips keep clear of it as well; whoever is locked in still gets one.
        let round = |r: &Region, from, time| r.round(&RoundReq { from, time: MONDAY + time, dur_s: 800.0, tz_s: tz, ..RoundReq::default() }).unwrap().routes;
        let (b, c) = ([53.55, 9.993], [53.55, 9.996]);
        let same = |p: LatLon, q: LatLon| dist(p, q) < 1.0;
        let through = |v: &[Route]| v.iter().any(|x| x.line.windows(2).any(|w| same(w[0], b) && same(w[1], c) || same(w[0], c) && same(w[1], b)));
        assert!(through(&round(&gate, a, day)));
        let late = round(&gate, a, night);
        assert!(!through(&late) && late.iter().all(|x| !x.warn.contains(&Warn::Closed)));
        assert!(round(&gated(&[1, 3], "Mo-Su 09:00-21:00", |_| ()), e, night).iter().all(|x| x.warn.contains(&Warn::Closed)));
    }

    /// A small island with a closed park F: whoever stands outside is not locked in, however little there is outside.
    #[test]
    fn a_small_island_is_not_a_locked_park() {
        const NIGHT: i64 = 1_797_206_400 - 3600 + 22 * 3600;
        // Gates B–F and F–C lead through the park; F–G is its inside.
        let r = gated(&[5, 6], "Mo-Su 09:00-21:00", |raw| {
            raw.nodes.extend([(53.5497, 9.9945), (53.5490, 9.9945)].map(|(lat, lon)| Node { lat: (lat * 1e7) as i32, lon: (lon * 1e7) as i32 }));
            raw.edges.pop(); // `link` puts the end mark back.
            for (a, b) in [(1, 5), (5, 2), (5, 6)] {
                raw.edges.push(Edge { a, b, len_dm: if b == 6 { 800 } else { 1000 }, ..raw.edges[0] });
            }
            raw.link();
        });
        let mut q = RoundReq { from: [53.55, 9.9901], time: NIGHT, dur_s: 800.0, tz_s: Some(3600), ..RoundReq::default() };
        for dur_s in [600.0, 800.0, 1000.0] {
            q.dur_s = dur_s;
            assert!(r.round(&q).is_ok_and(|x| x.routes.iter().all(|x| !x.warn.contains(&Warn::Closed))), "{dur_s}");
        }
        // Start outside, destination inside: only the park is opened, not what lies around the start.
        let x = r.route(&RouteReq { from: q.from, to: [53.5491, 9.9945], time: NIGHT, tz_s: Some(3600), ..RouteReq::default() }).unwrap();
        assert!(x.routes.iter().all(|x| x.warn.contains(&Warn::Closed)));
    }

    /// An unrestricted road reachable only over a destination-only way stays reachable.
    #[test]
    fn a_free_first_step_reaches_everything() {
        // A chain that costs nothing at all: the order of equals must not matter.
        for n in 3..200u32 {
            let mut arcs = vec![Arc { from: n - 1, to: 0, t: 0.0, safe: 0.0, pain: 0.0, id: 0 }];
            arcs.extend((1..n - 1).map(|i| Arc { from: i - 1, to: i, t: 2.0, safe: 0.0, pain: 0.0, id: i }));
            let sub = Sub::new(n as usize, arcs);
            let out = along(&sub, &sub.tree(n - 1, false, NONE, |a| a.pain as f64), false);
            assert!((0..n - 1).all(|i| out[i as usize] == 2.0 * i as f64), "{n}: {out:?}");
        }
    }

    #[test]
    fn dead_ends_are_not_walked() {
        let arc = |from, to, id| Arc { from, to, id, t: 1.0, safe: 1.0, pain: 1.0 };
        // 0 → 1 → 2 → 3 with a branch 1 → 4 → 5, and an own way back from 5 to 1.
        let arcs = vec![arc(0, 1, 10), arc(1, 4, 11), arc(4, 5, 12), arc(5, 4, 12 | REV), arc(4, 1, 11 | REV), arc(1, 2, 13), arc(2, 3, 14), arc(5, 1, 15)];
        let sub = Sub::new(6, arcs);
        let at = |id: u32, from: u32| sub.arcs.iter().position(|a| a.id == id && a.from == from).unwrap() as u32;
        let (a, b, c, back_c, back_b, d, e, own) = (at(10, 0), at(11, 1), at(12, 4), at(12 | REV, 5), at(11 | REV, 4), at(13, 1), at(14, 2), at(15, 5));
        assert_eq!(unspur(&sub, &[a, b, c, back_c, back_b, d, e]), [a, d, e]);
        assert_eq!(unspur(&sub, &[a, b, c, own, d, e]), [a, b, c, own, d, e]);

        // A car: node 1 = came over 10, 2 = into the dead end 11, 3 = back out of it. Going on over 13 is allowed from both, over 14 only from 3.
        let arcs = vec![arc(0, 1, 10), arc(1, 2, 11), arc(2, 3, 11 | REV), arc(3, 4, 13), arc(1, 4, 13), arc(3, 5, 14)];
        let sub = Sub::new(6, arcs);
        let at = |id: u32, from: u32| sub.arcs.iter().position(|a| a.id == id && a.from == from).unwrap() as u32;
        assert_eq!(unspur(&sub, &[at(10, 0), at(11, 1), at(11 | REV, 2), at(13, 3)]), [at(10, 0), at(13, 1)]);
        let must = [at(10, 0), at(11, 1), at(11 | REV, 2), at(14, 3)];
        assert_eq!(unspur(&sub, &must), must);
    }

    #[test]
    fn leaving_a_fenced_street() {
        let mut raw = Raw { meta: Meta { id: "test".into(), bbox: [53.54, 9.98, 53.56, 10.01], ..Meta::default() }, ..Raw::default() };
        for k in 0..6 {
            raw.nodes.push(Node { lat: 535_500_000, lon: 99_900_000 + k * 20_000 });
        }
        raw.nodes.push(Node { lat: 535_505_000, lon: 99_920_000 });
        // 0–1 fenced in, 1–2 destination only, from 2 the open network. A one-way leads out over 6.
        let both = |bits: u16| bits | bits << access::BACK;
        let ways = [(0, 1, both(access::CAR)), (1, 2, both(access::CAR_DEST)), (2, 3, both(access::CAR)), (3, 4, both(access::CAR)), (4, 5, both(access::CAR)), (0, 6, access::CAR), (6, 2, access::CAR)];
        for (a, b, bits) in ways {
            let len_dm = (dist(deg(raw.nodes[a]), deg(raw.nodes[b])) * 10.0) as u32;
            raw.edges.push(Edge { a: a as u32, b: b as u32, len_dm, class: Class::Tertiary as u8, access: bits, speed: [50; 2], ..Edge::default() });
        }
        raw.link();
        let r = Region::new(Graph::from_raw(&raw), 1_000);
        let req = RouteReq { from: [53.55, 9.9905], to: [53.55, 9.999], profile: Profile::Car, time: 1_782_040_000, ..RouteReq::default() };
        assert!(r.route(&req).is_ok());
        assert!(r.route(&RouteReq { from: req.to, to: req.from, ..req }).is_ok());
    }

    /// One road that starts off westwards, turns and runs east; from both ends a way to the destination south of it.
    #[test]
    fn a_wrong_turn_in_a_car_goes_on_rather_than_round() {
        let at = |x: f64, y: f64| [53.55 + y / 111_195.0, 9.99 + x / (111_195.0 * 53.55f64.to_radians().cos())];
        let node = |p: LatLon| Node { lat: (p[0] * 1e7) as i32, lon: (p[1] * 1e7) as i32 };
        let mut raw = Raw { meta: Meta { id: "test".into(), bbox: [53.54, 9.97, 53.56, 10.02], ..Meta::default() }, ..Raw::default() };
        raw.nodes = [at(0.0, 0.0), at(1000.0, 100.0), at(450.0, -300.0)].map(node).to_vec();
        raw.geom = [at(-100.0, 0.0), at(-100.0, 100.0)].map(node).to_vec();
        let all = access::FOOT | access::BIKE | access::SCOOTER | access::CAR;
        for (a, b, geom, len) in [(0, 1, 0, 1300.0), (0, 2, 2, 541.0), (1, 2, 2, 680.0)] {
            let len_dm = (len * 10.0) as u32;
            raw.edges.push(Edge { a, b, geom, len_dm, class: Class::Tertiary as u8, access: all | all << access::BACK, speed: [50; 2], ..Edge::default() });
        }
        raw.edges.push(Edge { geom: 2, ..Edge::default() });
        raw.link();
        let r = Region::new(Graph::from_raw(&raw), 1_000);
        let drive = |heading| {
            let req = RouteReq { from: at(100.0, 100.0), to: at(450.0, -300.0), profile: Profile::Car, only: Some(Kind::Direct), heading: Some(heading), time: 1_782_040_000, ..RouteReq::default() };
            r.route(&req).unwrap().routes.remove(0).len_m
        };
        // Heading east, though the road set off to the west: on to its end, not back.
        assert!((drive(90.0) - 1580.0).abs() < 30.0, "{}", drive(90.0));
        assert!((drive(270.0) - 941.0).abs() < 30.0, "{}", drive(270.0));
    }

    /// A stub off the road must not serve to turn round for less than turning on the road.
    #[test]
    fn a_cul_de_sac_is_no_cheaper_way_round() {
        let at = |x: f64, y: f64| [53.55 + y / 111_195.0, 9.99 + x / (111_195.0 * 53.55f64.to_radians().cos())];
        let node = |p: LatLon| Node { lat: (p[0] * 1e7) as i32, lon: (p[1] * 1e7) as i32 };
        let mut raw = Raw { meta: Meta { id: "test".into(), bbox: [53.54, 9.97, 53.56, 10.02], ..Meta::default() }, ..Raw::default() };
        raw.nodes = [at(-500.0, 0.0), at(300.0, 0.0), at(900.0, 0.0), at(300.0, 30.0)].map(node).to_vec();
        let all = access::FOOT | access::BIKE | access::SCOOTER | access::CAR;
        for (a, b, len) in [(0, 1, 800.0), (1, 2, 600.0), (1, 3, 30.0)] {
            let len_dm = (len * 10.0) as u32;
            raw.edges.push(Edge { a, b, len_dm, class: Class::Tertiary as u8, access: all | all << access::BACK, speed: [50; 2], ..Edge::default() });
        }
        raw.edges.push(Edge::default());
        raw.link();
        let r = Region::new(Graph::from_raw(&raw), 1_000);
        let req = RouteReq { from: at(100.0, 0.0), to: at(-500.0, 0.0), profile: Profile::Car, only: Some(Kind::Direct), heading: Some(90.0), time: 1_782_040_000, ..RouteReq::default() };
        let len = r.route(&req).unwrap().routes.remove(0).len_m;
        assert!((len - 600.0).abs() < 30.0, "{len}");
    }

    #[test]
    fn traffic_cameras_and_limits() {
        let r = fork();
        let (a, c) = ([53.55, 9.9901], [53.55, 9.998]);
        let drive = |from, to, live: &[Live]| {
            let req = RouteReq { from, to, profile: Profile::Car, only: Some(Kind::Direct), live: live.to_vec(), time: 1_782_040_000, ..RouteReq::default() };
            r.route(&req).unwrap().routes.remove(0)
        };
        let jam = |closed, delay_s| vec![Live { line: vec![[53.55001, 9.9931], [53.55001, 9.9959]], closed, delay_s, weight_s: 0.0 }];
        // Only the line's direction of travel is affected, and of that only B–C.
        assert_eq!(r.traffic(&jam(true, 0.0), |l| l.delay_s).into_keys().collect::<Vec<_>>(), [1]);
        let free = drive(a, c, &[]);
        let slow = drive(a, c, &jam(false, 8.0));
        assert!((slow.dur_s - free.dur_s - 8.0).abs() < 0.5, "{} vs {}", slow.dur_s, free.dur_s);
        assert!(drive(a, c, &jam(true, 0.0)).len_m > free.len_m + 50.0);
        assert!(drive(c, a, &jam(true, 0.0)).len_m < free.len_m + 5.0);

        let seen = |line| r.cameras(&CameraReq { route: Some(Line { line }), ..CameraReq::default() });
        let east = seen(free.line.clone());
        assert_eq!(east.len(), 1);
        assert!((east[0].m.unwrap() - 92.0).abs() < 5.0, "{:?}", east[0].m);
        assert!(seen(drive(c, a, &[]).line).is_empty());
        assert_eq!(r.cameras(&CameraReq { bbox: Some([53.54, 9.98, 53.56, 10.01]), ..CameraReq::default() }).len(), 1);

        assert_eq!(free.steps[0].speeds, [Speed { m: 0.0, kmh: 50, assumed: false }]);
        assert_eq!(drive(c, a, &[]).steps[0].speeds, [Speed { m: 0.0, kmh: 30, assumed: false }]);
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(1500))]

        /// Subgraph, turn restrictions and budget together: nearly all drives tried out.
        #[test]
        fn region_search_equals_full_search(
            bits in prop::collection::vec(any::<u32>(), 24),
            a in spot(),
            b in spot(),
            profile in prop_oneof![Just(Profile::Car), Just(Profile::Car), Just(Profile::Foot), Just(Profile::Bike), Just(Profile::Scooter)],
            budget in 20.0..600.0f64,
            lambda in 0.0..2.0f64,
            jam in prop::collection::vec(any::<u8>(), 24),
        ) {
            let r = Region::new(Graph::from_raw(&town(&bits)), 1_000_000);
            let ctx = Ctx::new(profile, Default::default(), 1_782_040_000, a);
            let (Some(from), Some(to)) = (r.snap(a, &ctx, 1500.0, None), r.snap(b, &ctx, 1500.0, None)) else { return Ok(()) };
            let mut q = r.query(&ctx, &[from.edge, to.edge], &[]);
            let car = q.car();
            for (i, &v) in jam.iter().enumerate().filter(|_| car) {
                if v % 4 == 0 {
                    q.live.insert(half(i as u32), if v % 3 == 0 { f32::INFINITY } else { v as f32 });
                }
            }
            let mut full = Full { r: &r, q: &q, goals: r.goals(&q, to), budget, lambda, best: (f64::INFINITY, f64::INFINITY), seen: vec![] };
            let direct = if from.frac <= to.frac { from.edge } else { from.edge | REV };
            if from.edge == to.edge && full.usable(direct) {
                let a = r.arc(&q, direct, 0, 0, (from.frac - to.frac).abs(), 0.0).expect("passable");
                full.end(a, 0.0, 0.0, 0.0);
            }
            for (_, _, h, part) in r.starts(&q, from) {
                let a = r.arc(&q, h, 0, 0, part, 0.0).expect("passable");
                full.seen = vec![h];
                let value = if a.t as f64 <= budget { a.pain as f64 + lambda * a.t as f64 } else { f64::INFINITY };
                full.go(h, a.t as f64, value, a.safe as f64);
            }
            let near = |x: f64, y: f64| (x - y).abs() <= 1e-3 * y.max(1.0);

            // Without budget: the direct drive.
            let got = r.local(&q, from, to, |_| 1e9, None).ok().and_then(|l| {
                let t = l.sub.tree(l.s, false, l.e, |a| a.safe as f64);
                l.sub.path(&t, l.e, false).map(|_| t.dist[l.e as usize])
            });
            match got {
                Some(v) => prop_assert!(near(v, full.best.1), "direct {v} instead of {}", full.best.1),
                None => prop_assert!(full.best.1.is_infinite(), "drive missed: {}", full.best.1),
            }

            // With budget: the scenic one.
            let got = r.local(&q, from, to, |_| budget, None).ok().and_then(|l| {
                let s = l.sub.constrained(l.s, l.e, lambda, budget, 1_000_000)?;
                Some((l.sub.sum(&s.path, |a| a.pain as f64 + lambda * a.t as f64), l.sub.sum(&s.path, |a| a.t as f64), s.gap))
            });
            match got {
                Some((value, t, gap)) => {
                    prop_assert!(t <= budget + 1e-2, "budget exceeded: {t} > {budget}");
                    prop_assert!(near(value, full.best.0), "{value} instead of {}", full.best.0);
                    prop_assert!(gap < 1e-6);
                }
                None => prop_assert!(full.best.0.is_infinite(), "drive missed: {}", full.best.0),
            }
        }
    }
}
