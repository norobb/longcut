//! A whole trip in a link: route, profile and title as compact bytes in base64url.
//! The link travels in the URL fragment, so no server ever sees it. Input is untrusted.
//!
//! Layout: version, deflated body, 2 bytes checksum (messengers cut long links). Numbers are LEB128,
//! coordinates 1e-5 degrees (about half a metre) as deltas, every string is written once.
//! Points that lie on the line anyway (within `STRAIGHT`) are left out.

use crate::api::{Kind, LatLon, Profile, Route, RoutePoi, Seg, Speed, Step, Turn, Warn, Why};
use crate::cost::dist;
use serde::{Deserialize, Serialize};

const VERSION: u8 = 1;
const SCALE: f64 = 1e5;
/// Beauty is stored in steps of five.
const BEAUTY: f64 = 5.0;
const MAX_POINTS: usize = 100_000;
const MAX_TEXT: usize = 200;
const MAX_POIS: usize = 12;
/// Metres a dropped point may lie off the line; GPS is off by ten times that.
const STRAIGHT: f64 = 0.7;
/// Unpacked bytes, against links that blow up.
const MAX_BYTES: usize = 2 << 20;

const PROFILES: [Profile; 4] = [Profile::Foot, Profile::Bike, Profile::Scooter, Profile::Car];
const KINDS: [Kind; 4] = [Kind::Scenic, Kind::Balanced, Kind::Direct, Kind::Round];
const TURNS: [Turn; 16] = [
    Turn::Depart, Turn::Straight, Turn::SlightLeft, Turn::Left, Turn::SharpLeft, Turn::SlightRight, Turn::Right, Turn::SharpRight,
    Turn::UTurn, Turn::Roundabout, Turn::StepsUp, Turn::StepsDown, Turn::Push, Turn::Ride, Turn::Ferry, Turn::Arrive,
];
/// New ones only at the end: the position is the bit in the link.
const WARNS: [Warn; 10] = [Warn::Danger, Warn::Dark, Warn::Stairs, Warn::Push, Warn::Ferry, Warn::Mountain, Warn::FarSnap, Warn::Late, Warn::Closed, Warn::DarkEstimated];

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Trip {
    pub route: Route,
    pub profile: Profile,
    #[serde(default)]
    pub title: String,
}

/// What to put into a link. Without `from_m`/`to_m` the whole route.
#[derive(Deserialize, Clone, Debug)]
pub struct ShareReq {
    #[serde(flatten)]
    pub trip: Trip,
    /// Metres from the start: share only this part, for hiding home.
    #[serde(default)]
    pub from_m: Option<f64>,
    #[serde(default)]
    pub to_m: Option<f64>,
}

fn sum(b: &[u8]) -> [u8; 2] {
    let h = b.iter().fold(0x811c_9dc5u32, |h, x| (h ^ *x as u32).wrapping_mul(0x0100_0193));
    ((h ^ (h >> 16)) as u16).to_le_bytes()
}

const ABC: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

fn to_text(b: &[u8]) -> String {
    let mut s = String::with_capacity(b.len() * 4 / 3 + 3);
    for c in b.chunks(3) {
        let n = c.iter().fold(0u32, |n, x| n << 8 | *x as u32) << (8 * (3 - c.len()));
        (0..=c.len()).for_each(|i| s.push(ABC[(n >> (18 - 6 * i)) as usize & 63] as char));
    }
    s
}

fn from_text(s: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(s.len() * 3 / 4);
    for c in s.as_bytes().chunks(4) {
        let mut n = 0u32;
        for x in c {
            n = n << 6 | ABC.iter().position(|a| a == x)? as u32;
        }
        n <<= 6 * (4 - c.len());
        out.extend((0..c.len().checked_sub(1).filter(|k| *k > 0)?).map(|i| (n >> (16 - 8 * i)) as u8));
    }
    Some(out)
}

#[derive(Default)]
struct Out {
    b: Vec<u8>,
    words: Vec<String>,
}

impl Out {
    fn num(&mut self, mut v: u64) {
        while v > 127 {
            self.b.push(v as u8 | 128);
            v >>= 7;
        }
        self.b.push(v as u8);
    }
    /// Negative and NaN become 0.
    fn real(&mut self, v: f64) {
        self.num(v.round() as u64);
    }
    fn int(&mut self, v: i64) {
        self.num(((v << 1) ^ (v >> 63)) as u64);
    }
    fn text(&mut self, s: &str) {
        let s: String = s.chars().take(MAX_TEXT).collect();
        if let Some(i) = self.words.iter().position(|w| *w == s) {
            return self.num(i as u64 + 1);
        }
        self.num(0);
        self.num(s.len() as u64);
        self.b.extend(s.as_bytes());
        self.words.push(s);
    }
    fn point(&mut self, p: LatLon, last: &mut [i64; 2]) {
        for k in 0..2 {
            let v = (p[k] * SCALE).round() as i64;
            self.int(v - last[k]);
            last[k] = v;
        }
    }
}

struct In<'a> {
    b: &'a [u8],
    words: Vec<String>,
}

impl In<'_> {
    fn byte(&mut self) -> Option<u8> {
        let (x, rest) = self.b.split_first()?;
        self.b = rest;
        Some(*x)
    }
    fn num(&mut self) -> Option<u64> {
        let mut v = 0;
        for shift in (0..49).step_by(7) {
            let x = self.byte()?;
            v |= ((x & 127) as u64) << shift;
            if x < 128 {
                return Some(v);
            }
        }
        None
    }
    /// Every item takes at least a byte, so a short link cannot ask for much memory.
    fn count(&mut self) -> Option<usize> {
        self.num().map(|n| n as usize).filter(|n| *n <= self.b.len().min(MAX_POINTS))
    }
    fn real(&mut self) -> Option<f64> {
        self.num().map(|v| v as f64)
    }
    fn int(&mut self) -> Option<i64> {
        self.num().map(|v| (v >> 1) as i64 ^ -((v & 1) as i64))
    }
    fn text(&mut self) -> Option<String> {
        let i = self.num()? as usize;
        if i > 0 {
            return self.words.get(i - 1).cloned();
        }
        let n = self.num()? as usize;
        if n > self.b.len() || n > 4 * MAX_TEXT {
            return None;
        }
        let (s, rest) = self.b.split_at(n);
        self.b = rest;
        let s: String = std::str::from_utf8(s).ok()?.chars().filter(|c| !c.is_control()).collect();
        self.words.push(s.clone());
        Some(s)
    }
    fn point(&mut self, last: &mut [i64; 2]) -> Option<LatLon> {
        for l in last.iter_mut() {
            *l += self.int()?;
        }
        let p = last.map(|v| v as f64 / SCALE);
        (p[0].abs() <= 85.0 && p[1].abs() <= 180.0).then_some(p)
    }
    fn list<T>(&mut self, mut f: impl FnMut(&mut Self) -> Option<T>) -> Option<Vec<T>> {
        let n = self.count()?;
        (0..n).map(|_| f(self)).collect()
    }
}

fn metres(line: &[LatLon]) -> Vec<f64> {
    let mut m = 0.0;
    line.iter().enumerate().map(|(i, p)| { if i > 0 { m += dist(line[i - 1], *p); } m }).collect()
}

/// Which points are needed to keep the line within `STRAIGHT` (Douglas-Peucker between the points already kept).
fn needed(line: &[LatLon], mut keep: Vec<bool>) -> Vec<bool> {
    let fixed: Vec<usize> = (0..line.len()).filter(|i| keep[*i]).collect();
    let mut open: Vec<_> = fixed.windows(2).map(|w| (w[0], w[1])).collect();
    while let Some((a, b)) = open.pop() {
        let k = line[a][0].to_radians().cos();
        let flat = |i: usize| ((line[i][1] - line[a][1]) * k * 111_195.0, (line[i][0] - line[a][0]) * 111_195.0);
        let (x, y) = flat(b);
        let sq = x * x + y * y;
        let off = |i: usize| {
            let p = flat(i);
            let f = if sq > 0.0 { ((p.0 * x + p.1 * y) / sq).clamp(0.0, 1.0) } else { 0.0 };
            (p.0 - f * x).hypot(p.1 - f * y)
        };
        if let Some((i, d)) = (a + 1..b).map(|i| (i, off(i))).max_by(|p, q| p.1.total_cmp(&q.1))
            && d > STRAIGHT
        {
            keep[i] = true;
            open.extend([(a, i), (i, b)]);
        }
    }
    keep
}

/// `None` if there is nothing to walk or an index points nowhere.
pub fn encode(t: &Trip) -> Option<String> {
    let r = &t.route;
    let n = r.line.len();
    let ok = |i: u32| (i as usize) < n;
    if !(2..=MAX_POINTS).contains(&n) || !r.segs.iter().all(|s| ok(s.i)) || !r.steps.iter().all(|s| ok(s.i)) {
        return None;
    }
    let mut o = Out::default();
    o.num(PROFILES.iter().position(|x| *x == t.profile)? as u64);
    o.num(KINDS.iter().position(|x| *x == r.kind)? as u64);
    o.text(&t.title);
    let jam: f64 = r.segs.iter().map(|s| f64::from(s.jam_s)).sum();
    [(r.dur_s - jam).max(0.0), r.len_m, r.up_m, r.down_m, r.beauty].into_iter().for_each(|v| o.real(v));
    // Older readers do not know `DarkEstimated`; for them it is `Dark` as well.
    let has = |w: &Warn| r.warn.contains(w) || *w == Warn::Dark && r.warn.contains(&Warn::DarkEstimated);
    o.num(WARNS.iter().enumerate().filter(|(_, w)| has(w)).map(|(i, _)| 1 << i).sum());

    // Neighbours that look and ride alike become one; time is rounded on the running total.
    let mut segs: Vec<(u32, u64, f64, f64)> = vec![];
    for s in &r.segs {
        let look = ((s.beauty as f64 / BEAUTY).round() as u64) << 2 | (s.push as u64) << 1 | s.steps as u64;
        // Without the traffic of now: whoever opens the link counts their own on top.
        let (len, dur) = (s.len_m as f64, (s.dur_s - s.jam_s).max(0.0) as f64);
        match segs.last_mut() {
            Some(l) if l.1 == look && (l.2 * dur - len * l.3).abs() <= 0.1 * len * l.3 => (l.2, l.3) = (l.2 + len, l.3 + dur),
            _ => segs.push((s.i, look, len, dur)),
        }
    }
    let mut keep = vec![false; n];
    (keep[0], keep[n - 1]) = (true, true);
    segs.iter().map(|s| s.0).chain(r.steps.iter().map(|s| s.i)).for_each(|i| keep[i as usize] = true);
    let keep = needed(&r.line, keep);
    // Old index to new one; only asked for kept points.
    let place: Vec<u32> = keep.iter().scan(0, |k, x| { *k += *x as u32; Some(k.saturating_sub(1)) }).collect();
    let line: Vec<LatLon> = r.line.iter().zip(&keep).filter(|(_, k)| **k).map(|(p, _)| *p).collect();
    o.num(line.len() as u64);
    let mut last = [0; 2];
    line.iter().for_each(|p| o.point(*p, &mut last));

    o.num(segs.len() as u64);
    let (mut i, mut time, mut told) = (0, 0.0, 0);
    for s in segs {
        let at = place[s.0 as usize];
        o.num(at.checked_sub(i)? as u64);
        o.num(s.1);
        time += s.3.max(0.0);
        let now = (time * 2.0).round() as u64;
        o.num(now - told);
        (i, told) = (at, now);
    }

    o.num(r.steps.len() as u64);
    let cum = metres(&r.line);
    i = 0;
    for s in &r.steps {
        let at = place[s.i as usize];
        o.num(at.checked_sub(i)? as u64);
        i = at;
        o.num(TURNS.iter().position(|x| *x == s.turn)? as u64);
        [&s.name, &s.exit_ref, &s.destination].into_iter().for_each(|x| o.text(x));
        o.num(s.class as u64);
        o.num(s.exit as u64);
        o.num(s.speeds.len() as u64);
        let mut m = cum[s.i as usize];
        for v in &s.speeds {
            // Relative to the step, so rounding does not add up over a long drive.
            o.real(v.m - m);
            m = m.max(v.m);
            o.num((v.kmh as u64) << 1 | v.assumed as u64);
        }
    }

    o.num(r.why.len() as u64);
    for w in &r.why {
        o.text(&w.k);
        o.real(w.m);
    }

    // The best ones, in the order of the way.
    let mut best: Vec<_> = r.pois.iter().enumerate().collect();
    best.sort_by_key(|(i, p)| (std::cmp::Reverse(p.rank), *i));
    best.truncate(MAX_POIS);
    best.sort_by_key(|(i, _)| *i);
    o.num(best.len() as u64);
    let mut last = [0, 1].map(|k| (r.line[0][k] * SCALE).round() as i64);
    for (_, p) in best {
        o.point(p.at, &mut last);
        o.real(p.m);
        o.real(p.off_m);
        o.text(&p.kind);
        o.text(&p.name);
        o.num(p.rank as u64);
    }
    Some(seal(&o.b))
}

fn seal(body: &[u8]) -> String {
    let mut b = vec![VERSION];
    b.extend(miniz_oxide::deflate::compress_to_vec(body, 9));
    let end = sum(&b);
    b.extend(end);
    to_text(&b)
}

/// Reads a code from a link; `None` for anything damaged, cut or from a newer version.
pub fn decode(code: &str) -> Option<Trip> {
    let b = from_text(code.trim())?;
    let (body, end) = b.split_at_checked(b.len().checked_sub(2)?)?;
    if body.first() != Some(&VERSION) || sum(body) != end {
        return None;
    }
    let body = miniz_oxide::inflate::decompress_to_vec_with_limit(&body[1..], MAX_BYTES).ok()?;
    let mut r = In { b: &body, words: vec![] };
    let profile = *PROFILES.get(r.num()? as usize)?;
    let kind = *KINDS.get(r.num()? as usize)?;
    let title = r.text()?;
    let (dur_s, len_m, up_m, down_m, beauty) = (r.real()?, r.real()?, r.real()?, r.real()?, r.real()?.min(100.0));
    let bits = r.num()?;
    let mut warn: Vec<Warn> = WARNS.iter().enumerate().filter(|(i, _)| bits >> i & 1 == 1).map(|(_, w)| *w).collect();
    if warn.contains(&Warn::DarkEstimated) {
        warn.retain(|w| *w != Warn::Dark);
    }

    let mut last = [0; 2];
    let line = r.list(|r| r.point(&mut last))?;
    if line.len() < 2 {
        return None;
    }
    let cum = metres(&line);
    let (mut i, end) = (0u64, line.len() as u64);
    let mut next = |r: &mut In| {
        i = i.checked_add(r.num()?)?;
        (i < end).then_some(i as u32)
    };
    let mut segs = r.list(|r| {
        let (i, look, half) = (next(r)?, r.num()?, r.real()?);
        let beauty = ((look >> 2) as f64 * BEAUTY).min(100.0) as u8;
        Some(Seg { i, beauty, len_m: 0.0, dur_s: (half / 2.0) as f32, jam_s: 0.0, push: look & 2 != 0, steps: look & 1 != 0, f: Default::default() })
    })?;
    for k in 0..segs.len() {
        let to = segs.get(k + 1).map_or(line.len() - 1, |s| s.i as usize);
        segs[k].len_m = (cum[to] - cum[segs[k].i as usize]) as f32;
    }
    i = 0;
    let mut next = |r: &mut In| {
        i = i.checked_add(r.num()?)?;
        (i < end).then_some(i as u32)
    };
    let steps = r.list(|r| {
        let i = next(r)?;
        let turn = *TURNS.get(r.num()? as usize)?;
        let (name, exit_ref, destination) = (r.text()?, r.text()?, r.text()?);
        let (class, exit) = (r.num()?.try_into().ok()?, r.num()?.try_into().ok()?);
        let m = cum[i as usize];
        let mut at = m;
        let speeds = r.list(|r| {
            at += r.real()?;
            let v = r.num()?;
            Some(Speed { m: at, kmh: (v >> 1).try_into().ok()?, assumed: v & 1 == 1 })
        })?;
        // Not in the link: without them the exit number alone counts.
        Some(Step { i, m, turn, name, class, exit, angle: 0, ring_m: 0.0, exit_ref, destination, speeds })
    })?;
    let why = r.list(|r| Some(Why { k: r.text()?, m: r.real()? }))?;
    let mut last = [0, 1].map(|k| (line[0][k] * SCALE).round() as i64);
    let pois = r.list(|r| {
        Some(RoutePoi { at: r.point(&mut last)?, m: r.real()?, off_m: r.real()?, kind: r.text()?, name: r.text()?, rank: r.num()?.try_into().ok()? })
    })?;
    if !r.b.is_empty() {
        return None;
    }
    Some(Trip { route: Route { kind, dur_s, len_m, up_m, down_m, beauty, line, segs, why, pois, steps, warn }, profile, title })
}

/// The part between two distances from the start, with its own start and arrival. `None` if under 50 m are left.
/// Climb is scaled by length; `why` stays only if nothing was cut, its metres cover the whole way.
pub fn crop(r: &Route, from_m: f64, to_m: f64) -> Option<Route> {
    let cum = metres(&r.line);
    let len = *cum.last()?;
    let (a, b) = (from_m.clamp(0.0, len), to_m.clamp(0.0, len));
    if a == 0.0 && b == len {
        return Some(r.clone());
    }
    // Not `b - a < 50.0`: NaN has to fail too.
    if !(b - a >= 50.0) {
        return None;
    }
    let point = |m: f64| {
        let i = cum.partition_point(|c| *c <= m).clamp(1, cum.len() - 1);
        let f = if cum[i] > cum[i - 1] { (m - cum[i - 1]) / (cum[i] - cum[i - 1]) } else { 0.0 };
        [0, 1].map(|k| r.line[i - 1][k] + (r.line[i][k] - r.line[i - 1][k]) * f)
    };
    // Points strictly inside; `first` becomes index 1 behind the new start.
    let (first, stop) = (cum.partition_point(|c| *c <= a), cum.partition_point(|c| *c < b));
    let mut line = vec![point(a)];
    line.extend(&r.line[first..stop.max(first)]);
    line.push(point(b));
    let index = |i: usize| if i < first { 0 } else { (i - first + 1).min(line.len() - 1) as u32 };

    let mut segs = vec![];
    for (k, s) in r.segs.iter().enumerate() {
        let whole = (*cum.get(s.i as usize)?, r.segs.get(k + 1).map_or(Some(len), |n| cum.get(n.i as usize).copied())?);
        let part = whole.1.min(b) - whole.0.max(a);
        if part > 0.0 {
            let f = (part / (whole.1 - whole.0)) as f32;
            segs.push(Seg { i: index(s.i as usize), len_m: s.len_m * f, dur_s: s.dur_s * f, jam_s: s.jam_s * f, ..s.clone() });
        }
    }
    let time = |s: &[Seg]| s.iter().map(|s| s.dur_s as f64).sum::<f64>();
    let (part, all) = (time(&segs), time(&r.segs));
    let share = (b - a) / len;
    let dur_s = r.dur_s * if all > 0.0 { part / all } else { share };

    let plain = |i: usize, m: f64, turn| Step { i: i as u32, m, turn, name: String::new(), class: 0, exit: 0, angle: 0, ring_m: 0.0, exit_ref: String::new(), destination: String::new(), speeds: vec![] };
    let mut steps = vec![];
    let mut start = plain(0, 0.0, Turn::Depart);
    for s in &r.steps {
        let m = *cum.get(s.i as usize)?;
        let limits: Vec<_> = s.speeds.iter().filter(|v| v.m < b).cloned().map(|v| Speed { m: (v.m - a).max(0.0), ..v }).collect();
        if m <= a {
            // The way the cut part starts on; its limits before the cut collapse to the last one.
            start.class = s.class;
            if !limits.is_empty() {
                let old = limits.iter().rposition(|v| v.m == 0.0).unwrap_or(0);
                start.speeds = limits[old..].to_vec();
            }
        } else if m < b && s.turn != Turn::Arrive {
            steps.push(Step { i: index(s.i as usize), m: m - a, speeds: limits, ..s.clone() });
        }
    }
    steps.insert(0, start);
    if b == len && r.steps.last().is_some_and(|s| s.turn == Turn::Arrive) {
        steps.push(Step { i: line.len() as u32 - 1, m: b - a, ..r.steps.last()?.clone() });
    } else {
        steps.push(plain(line.len() - 1, b - a, Turn::Arrive));
    }
    let pois = r.pois.iter().filter(|p| (a..=b).contains(&p.m)).cloned().map(|p| RoutePoi { m: p.m - a, ..p }).collect();
    Some(Route {
        kind: r.kind, dur_s, len_m: b - a, up_m: r.up_m * share, down_m: r.down_m * share, beauty: r.beauty,
        line, segs, why: vec![], pois, steps, warn: r.warn.clone(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn step(i: u32, turn: Turn, name: &str) -> Step {
        Step { i, m: 0.0, turn, name: name.into(), class: 3, exit: 0, angle: 0, ring_m: 0.0, exit_ref: String::new(), destination: String::new(), speeds: vec![] }
    }

    /// 1 km north in 10 pieces, 80 s each.
    fn trip() -> Trip {
        let line: Vec<LatLon> = (0..=10).map(|i| [38.84 + i as f64 * 0.0009, 0.1057]).collect();
        let cum = metres(&line);
        let segs = (0..10).map(|i| Seg { i, beauty: if i < 5 { 40 } else { 80 }, len_m: 100.0, dur_s: 80.0, jam_s: 0.0, push: i == 9, steps: false, f: Default::default() }).collect();
        let mut steps = vec![step(0, Turn::Depart, "Carrer Major"), step(4, Turn::Left, "Carrer de la Mar"), step(7, Turn::Right, "Carrer Major"), step(10, Turn::Arrive, "")];
        steps.iter_mut().for_each(|s| s.m = cum[s.i as usize]);
        steps[1].speeds = vec![Speed { m: cum[4], kmh: 50, assumed: false }, Speed { m: cum[4] + 120.0, kmh: 30, assumed: true }];
        let poi = |i: usize, name: &str| RoutePoi { at: line[i], m: cum[i], off_m: 12.0, kind: "beach".into(), name: name.into(), rank: 3 };
        let route = Route {
            kind: Kind::Scenic, dur_s: 800.0, len_m: cum[10], up_m: 20.0, down_m: 10.0, beauty: 60.0, segs, steps,
            why: vec![Why { k: "sea".into(), m: 400.0 }], pois: vec![poi(1, "Home"), poi(6, "Platja 🏖")], warn: vec![Warn::Dark, Warn::Push, Warn::Closed], line,
        };
        Trip { route, profile: Profile::Bike, title: "Zum Strand".into() }
    }

    #[test]
    fn a_trip_survives_the_link() {
        let t = trip();
        let code = encode(&t).unwrap();
        assert!(code.bytes().all(|c| ABC.contains(&c)), "{code}");
        let back = decode(&code).unwrap();
        assert_eq!((back.profile, &back.title, back.route.kind, &back.route.warn, &back.route.why), (t.profile, &t.title, t.route.kind, &t.route.warn, &t.route.why));
        // Of the straight line only the ends and the points where something happens stay.
        assert_eq!(back.route.line.len(), 6);
        for (a, b) in back.route.steps.iter().zip(&t.route.steps) {
            assert_eq!((a.turn, &a.name, a.speeds.len()), (b.turn, &b.name, b.speeds.len()));
            assert!((a.m - b.m).abs() < 2.0 && dist(back.route.line[a.i as usize], t.route.line[b.i as usize]) < 1.0);
            assert!(a.speeds.iter().zip(&b.speeds).all(|(x, y)| (x.m - y.m).abs() < 3.0 && x.kmh == y.kmh && x.assumed == y.assumed));
        }
        assert_eq!(back.route.pois.iter().map(|p| p.name.as_str()).collect::<Vec<_>>(), ["Home", "Platja 🏖"]);
        // Alike neighbours merge: plain, pretty, pretty while pushing.
        assert_eq!(back.route.segs.iter().map(|s| (s.i, s.dur_s, s.push)).collect::<Vec<_>>(), [(0, 400.0, false), (2, 320.0, false), (4, 80.0, true)]);
        // Encoding what came out changes nothing any more.
        assert_eq!(encode(&back).unwrap(), code);
    }

    #[test]
    fn a_link_keeps_no_traffic() {
        let mut t = trip();
        (t.route.segs[1].dur_s, t.route.segs[1].jam_s, t.route.dur_s) = (380.0, 300.0, 1100.0);
        let back = decode(&encode(&t).unwrap()).unwrap().route;
        assert_eq!((back.dur_s, back.segs.iter().map(|s| s.dur_s).sum::<f32>()), (800.0, 800.0));
    }

    #[test]
    fn an_estimate_survives_the_link() {
        let mut t = trip();
        t.route.warn = vec![Warn::Push, Warn::DarkEstimated];
        t.route.why = vec![Why { k: "lit_estimated".into(), m: 400.0 }];
        let back = decode(&encode(&t).unwrap()).unwrap().route;
        assert_eq!((back.warn, back.why), (t.route.warn.clone(), t.route.why.clone()));
        // What an older reader sees: the bits it knows, so still a warning.
        let body = |t: &Trip| {
            let b = from_text(&encode(t).unwrap()).unwrap();
            miniz_oxide::inflate::decompress_to_vec(&b[1..b.len() - 2]).unwrap()
        };
        let new = body(&t);
        t.route.warn = vec![Warn::Dark, Warn::Push, Warn::DarkEstimated];
        assert_eq!(new, body(&t));
    }

    #[test]
    fn damaged_links_are_refused() {
        let code = encode(&trip()).unwrap();
        for n in 0..code.len() {
            assert_eq!(decode(&code[..n]), None, "cut at {n}");
        }
        for bad in ["", "A", "!!!!", "äöü", &format!("{code}AAAA"), &code.to_lowercase()] {
            assert_eq!(decode(bad), None, "{bad}");
        }
    }

    #[test]
    fn hiding_the_ends_leaves_no_trace() {
        let r = trip().route;
        let c = crop(&r, 250.0, 850.0).unwrap();
        assert!((metres(&c.line).last().unwrap() - 600.0).abs() < 1.0);
        assert_eq!(c.steps.iter().map(|s| (s.turn, s.name.as_str())).collect::<Vec<_>>(),
            [(Turn::Depart, ""), (Turn::Left, "Carrer de la Mar"), (Turn::Right, "Carrer Major"), (Turn::Arrive, "")]);
        assert_eq!(c.pois.iter().map(|p| p.name.as_str()).collect::<Vec<_>>(), ["Platja 🏖"]);
        assert!((c.dur_s - 480.0).abs() < 3.0, "{}", c.dur_s);
        assert!(c.steps.iter().all(|s| (metres(&c.line)[s.i as usize] - s.m).abs() < 0.1));
        assert!(encode(&Trip { route: c, profile: Profile::Foot, title: String::new() }).is_some());
        assert_eq!(crop(&r, 0.0, f64::MAX).unwrap(), r);
        for (a, b) in [(500.0, 520.0), (900.0, 100.0), (f64::NAN, 500.0)] {
            assert_eq!(crop(&r, a, b), None);
        }
    }

    proptest! {
        #[test]
        fn no_bytes_crash_the_reader(b in prop::collection::vec(any::<u8>(), 0..300)) {
            if let Some(t) = decode(&seal(&b)) {
                prop_assert!(encode(&t).is_some());
            }
        }
        #[test]
        fn text_and_bytes_match(b in prop::collection::vec(any::<u8>(), 0..50)) {
            prop_assert_eq!(from_text(&to_text(&b)), Some(b));
        }
        #[test]
        fn every_cut_is_a_valid_route(a in 0.0..1000.0, b in 0.0..1000.0) {
            if let Some(c) = crop(&trip().route, a, b) {
                let m = metres(&c.line);
                prop_assert!(c.steps.windows(2).all(|w| w[0].i <= w[1].i));
                prop_assert!(c.steps.iter().all(|s| (m[s.i as usize] - s.m).abs() < 0.5));
                let code = encode(&Trip { route: c, profile: Profile::Foot, title: String::new() });
                prop_assert!(code.is_some());
            }
        }
    }
}
