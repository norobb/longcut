//! Turns edge pieces into a route: line, sections, reasons, sights, directions.
//! Only what the edges say is claimed.

use crate::api::{Kind, LatLon, Profile, Route, RoutePoi, Seg, Speed, Step, Turn, Warn, Why};
use crate::cost::{Ctx, bearing, dist};
use crate::format::{Class, Edge, PoiKind, REV, access, feat, flag};
use crate::route::{Piece, Region, angle, bearing_deg, deg, project};

/// So far from the ring its arms are looked at: behind the splitter islands, mostly before the next junction.
const ARM_M: f64 = 30.0;

/// A piece of edge with everything the following steps need.
struct Part<'a> {
    e: &'a Edge,
    edge: u32,
    rev: bool,
    /// First point in the line.
    i0: usize,
    m: f64,
    t: f64,
    jam: f64,
    share: f64,
    beauty: f64,
    push: bool,
    shade: f64,
    /// Turns back in the middle of the edge; that only happens at a via point.
    back: bool,
}

/// `jams`: seconds lost per half-edge to traffic.
pub fn route(r: &Region, ctx: &Ctx, kind: Kind, pieces: &[Piece], jams: &std::collections::HashMap<u32, f32>) -> Route {
    let mut line: Vec<LatLon> = vec![];
    let mut parts: Vec<Part> = vec![];
    // A way that ends right at a junction has a last piece without length; the time to turn into it still counts.
    let mut wait = 0.0;
    for p in pieces {
        let e = &r.g.edges()[p.edge as usize];
        let pts = cut(&r.g.line(p.edge, false).into_iter().map(deg).collect::<Vec<_>>(), p.from as f64, p.to as f64);
        let share = (p.from - p.to).abs() as f64;
        if share == 0.0 {
            wait += p.t as f64;
            continue;
        }
        // The last point of the previous one is the same as the first one here.
        let i0 = line.len().saturating_sub(1);
        line.extend(pts.into_iter().skip(usize::from(!line.is_empty())));
        let dir = bearing(r.g.nodes()[e.a as usize], r.g.nodes()[e.b as usize]);
        parts.push(Part {
            e,
            edge: p.edge,
            rev: p.rev,
            i0,
            m: e.len_dm as f64 / 10.0 * share,
            t: p.t as f64 + std::mem::take(&mut wait),
            jam: jams.get(&(p.edge | if p.rev { REV } else { 0 })).filter(|j| j.is_finite()).map_or(0.0, |&j| j as f64 * share),
            share,
            beauty: ctx.beauty(e, dir) as f64,
            push: ctx.pushes(e, p.rev),
            shade: ctx.shade(e, dir) as f64,
            back: !parts.is_empty() && p.from > 0.0 && p.from < 1.0,
        });
    }
    if let Some(last) = parts.last_mut() {
        last.t += wait;
    }
    let at = running(&line);
    let len_m: f64 = parts.iter().map(|p| p.m).sum();
    let dur_s: f64 = parts.iter().map(|p| p.t).sum();
    let climb = |up: bool| parts.iter().map(|p| if up != p.rev { p.e.up_dm } else { p.e.down_dm } as f64 / 10.0 * p.share).sum();
    Route {
        kind,
        dur_s,
        len_m,
        up_m: climb(true),
        down_m: climb(false),
        beauty: (100.0 * parts.iter().map(|p| p.beauty * p.t).sum::<f64>() / dur_s.max(1e-9)).clamp(0.0, 100.0),
        segs: segments(&parts),
        why: why(ctx, &parts, len_m),
        pois: pois(r, &line, &at),
        steps: steps(r, ctx, &parts, &line, &at),
        warn: warnings(ctx, &parts),
        line,
    }
}

/// Running meters per line point.
pub fn running(line: &[LatLon]) -> Vec<f64> {
    let mut m = 0.0;
    let mut out = Vec::with_capacity(line.len());
    for (i, p) in line.iter().enumerate() {
        if i > 0 {
            m += dist(line[i - 1], *p);
        }
        out.push(m);
    }
    out
}

/// Part of a line between two length fractions; `from > to` reverses the direction.
pub(crate) fn cut(line: &[LatLon], from: f64, to: f64) -> Vec<LatLon> {
    if from > to {
        let mut v = cut(line, to, from);
        v.reverse();
        return v;
    }
    let at = running(line);
    let total = *at.last().unwrap_or(&0.0);
    let (a, b) = (from * total, to * total);
    let mut v = vec![point_at(line, &at, a)];
    v.extend(line.iter().zip(&at).filter(|(_, m)| **m > a + 0.01 && **m < b - 0.01).map(|(p, _)| *p));
    v.push(point_at(line, &at, b));
    v
}

/// Point at `m` meters.
pub fn point_at(line: &[LatLon], at: &[f64], m: f64) -> LatLon {
    let i = at.partition_point(|x| *x < m).clamp(1, line.len().max(2) - 1);
    let (Some(a), Some(b)) = (line.get(i - 1), line.get(i)) else { return line.first().copied().unwrap_or_default() };
    let l = at[i] - at[i - 1];
    let t = if l > 0.0 { ((m - at[i - 1]) / l).clamp(0.0, 1.0) } else { 0.0 };
    [a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])]
}

fn segments(parts: &[Part]) -> Vec<Seg> {
    struct Acc {
        i: usize,
        m: f64,
        t: f64,
        jam: f64,
        b: f64,
        f: [f64; feat::COUNT],
        push: bool,
        steps: bool,
    }
    let mut v: Vec<Acc> = vec![];
    for p in parts {
        let steps = p.e.has(flag::STEPS);
        let b = p.beauty * 100.0;
        // Merge while the impression barely changes; short pieces melt into their neighbor.
        let join = v.last().is_some_and(|l| l.push == p.push && l.steps == steps && ((l.b / l.m.max(1e-9) - b).abs() < 6.0 || p.m < 15.0 || l.m < 15.0));
        if !join {
            v.push(Acc { i: p.i0, m: 0.0, t: 0.0, jam: 0.0, b: 0.0, f: [0.0; feat::COUNT], push: p.push, steps });
        }
        let l = v.last_mut().expect("just pushed");
        l.m += p.m;
        l.t += p.t;
        l.jam += p.jam;
        l.b += b * p.m;
        for (sum, f) in l.f.iter_mut().zip(p.e.f) {
            *sum += f as f64 * p.m;
        }
    }
    v.into_iter()
        .map(|a| Seg {
            i: a.i as u32,
            beauty: (a.b / a.m.max(1e-9)).round() as u8,
            len_m: a.m as f32,
            dur_s: a.t as f32,
            jam_s: a.jam as f32,
            push: a.push,
            steps: a.steps,
            f: a.f.map(|s| (s / a.m.max(1e-9)).round() as u8),
        })
        .collect()
}

fn why(ctx: &Ctx, parts: &[Part], len: f64) -> Vec<Why> {
    let sum = |f: &dyn Fn(&Part) -> bool| -> f64 { parts.iter().filter(|p| f(p)).map(|p| p.m).sum() };
    let over = |i: usize, min: u8| move |p: &Part| p.e.f[i] >= min;
    let promenade = sum(&|p| p.e.has(flag::PROMENADE));
    let sea = sum(&over(feat::SEA, 100));
    // (key, meters, weight: rare and striking things first)
    let mut v = vec![
        ("sea", sea, 3.0),
        ("promenade", promenade, 2.0),
        ("water", sum(&over(feat::WATER, 130)), 2.2),
        ("historic", sum(&over(feat::HISTORIC, 130)), 2.0),
        ("view", sum(&over(feat::VIEW, 160)), 1.8),
        ("forest", sum(&over(feat::FOREST, 140)), 1.6),
        ("green", sum(&|p| p.e.f[feat::GREEN] >= 140 && p.e.f[feat::FOREST] < 140), 1.2),
        ("quiet", sum(&over(feat::QUIET, 200)), 0.6),
    ];
    if ctx.heat > 0.3 && ctx.profile != Profile::Car {
        v.push(("shade", sum(&|p| p.shade > 0.55), 1.4));
    }
    if ctx.night && ctx.profile != Profile::Car {
        let lit = sum(&|p| p.e.has(flag::LIT));
        let guessed = sum(&|p| p.e.has(flag::LIT) && !p.e.has(flag::LIT_KNOWN) && !p.e.has(flag::FERRY));
        v.push((if guessed > 0.1 * lit { "lit_estimated" } else { "lit" }, lit, 2.5));
    }
    v.retain(|w| w.1 >= 100.0 && w.1 >= 0.06 * len);
    v.sort_by(|a, b| (b.1 * b.2).total_cmp(&(a.1 * a.2)));
    v.into_iter().map(|(k, m, _)| Why { k: k.into(), m }).collect()
}

fn warnings(ctx: &Ctx, parts: &[Part]) -> Vec<Warn> {
    let sum = |f: &dyn Fn(&Part) -> bool| -> f64 { parts.iter().filter(|p| f(p)).map(|p| p.m).sum() };
    let car = ctx.profile == Profile::Car;
    let mut v = vec![];
    let mut add = |yes: bool, w| if yes { v.push(w) };
    add(sum(&|p| ctx.danger(p.e, p.push)) > 20.0, Warn::Danger);
    if !car && ctx.night && sum(&|p| !p.e.has(flag::LIT)) > 150.0 {
        // Enough metres tagged as unlit stand on their own.
        add(true, if sum(&|p| !p.e.has(flag::LIT) && p.e.has(flag::LIT_KNOWN)) > 150.0 { Warn::Dark } else { Warn::DarkEstimated });
    }
    add(sum(&|p| p.e.has(flag::STEPS)) > 0.0, Warn::Stairs);
    add(sum(&|p| p.push) > 30.0, Warn::Push);
    add(sum(&|p| p.e.has(flag::FERRY)) > 0.0, Warn::Ferry);
    add(sum(&|p| p.e.sac >= 2) > 0.0, Warn::Mountain);
    v
}

fn pois(r: &Region, line: &[LatLon], at: &[f64]) -> Vec<RoutePoi> {
    use PoiKind::*;
    const REACH: f64 = 70.0;
    let (mut lo, mut hi) = ([f64::MAX; 2], [f64::MIN; 2]);
    for p in line {
        for k in 0..2 {
            lo[k] = lo[k].min(p[k] - 0.0015);
            hi[k] = hi[k].max(p[k] + 0.0015);
        }
    }
    let all = r.g.pois();
    let start = all.partition_point(|p| (p.lat as f64) < lo[0] * 1e7);
    let mut v: Vec<RoutePoi> = vec![];
    for p in &all[start..] {
        let here = [p.lat as f64 * 1e-7, p.lon as f64 * 1e-7];
        if here[0] > hi[0] {
            break;
        }
        let Some(&kind) = PoiKind::ALL.get(p.kind as usize) else { continue };
        let name = r.g.string(p.name);
        let show = matches!(kind, Viewpoint | Beach | Lighthouse | Peak | DrinkingWater) || !name.is_empty() && !matches!(kind, Cafe | Toilets | Bench);
        if !show || here[1] < lo[1] || here[1] > hi[1] {
            continue;
        }
        let mut best = (f64::MAX, 0.0);
        for i in 1..line.len() {
            if (line[i][0] - here[0]).abs().min((line[i - 1][0] - here[0]).abs()) > 0.01 {
                continue;
            }
            let (t, off) = project(here, line[i - 1], line[i]);
            if off < best.0 {
                best = (off, at[i - 1] + t * (at[i] - at[i - 1]));
            }
        }
        if best.0 <= REACH {
            let kind = serde_name(kind);
            v.push(RoutePoi { at: here, m: best.1, off_m: best.0, kind, name: name.into(), rank: p.rank });
        }
    }
    // Keep the most important ones, then order them in travel direction; the same name only once.
    v.sort_by(|a, b| b.rank.cmp(&a.rank).then(a.off_m.total_cmp(&b.off_m)));
    let mut seen = std::collections::HashSet::new();
    v.retain(|p| p.name.is_empty() || seen.insert(p.name.clone()));
    v.truncate(24);
    v.sort_by(|a, b| a.m.total_cmp(&b.m));
    v
}

fn serde_name(k: PoiKind) -> String {
    let mut s = String::new();
    for c in format!("{k:?}").chars() {
        if c.is_uppercase() && !s.is_empty() {
            s.push('_');
        }
        s.push(c.to_ascii_lowercase());
    }
    s
}

fn steps(r: &Region, ctx: &Ctx, parts: &[Part], line: &[LatLon], at: &[f64]) -> Vec<Step> {
    let total = at.last().copied().unwrap_or(0.0);
    let look = if ctx.profile == Profile::Foot { 15.0 } else { 22.0 };
    let before = |m: f64| bearing_deg(point_at(line, at, (m - look).max(0.0)), point_at(line, at, m));
    let after = |m: f64| bearing_deg(point_at(line, at, m), point_at(line, at, (m + look).min(total)));
    let named = |p: &Part| r.g.string(p.e.name).to_string();
    let step = |i: usize, turn: Turn, p: &Part, exit: u8| {
        let sign = r.g.sign(half(p)).filter(|_| ctx.profile == Profile::Car);
        let text = |at: Option<u32>| at.map_or(String::new(), |at| r.g.string(at).to_string());
        Step { i: i as u32, m: at[i], turn, name: named(p), class: p.e.class, exit, angle: 0, ring_m: 0.0, exit_ref: text(sign.map(|s| s.exit)), destination: text(sign.map(|s| s.dest)), speeds: vec![] }
    };
    let rings = |p: &Part| ctx.profile != Profile::Foot && !p.push && p.e.has(flag::ROUNDABOUT);
    let enters = |a: &Part, b: &Part| rings(b) && !a.e.has(flag::ROUNDABOUT);
    let Some(first) = parts.first() else { return vec![] };
    let mut v = vec![step(0, Turn::Depart, first, 0)];

    // Where the last turn was done.
    let mut from = 0.0;
    // Whoever sets off in the middle of a roundabout, after a new route, still has to find the exit.
    let mut k = usize::from(!rings(first));
    while k < parts.len() {
        let (a, b) = (&parts[k.saturating_sub(1)], &parts[k]);
        let m = at[b.i0];
        // Exits often branch off so flatly that the angle alone says nothing.
        let motorway = |p: &Part| p.e.class == Class::Motorway as u8 && !p.e.has(flag::MOTORWAY_LINK);
        if ctx.profile == Profile::Car && motorway(a) && b.e.has(flag::MOTORWAY_LINK) {
            let node = if b.rev { b.e.b } else { b.e.a };
            let on = r.g.out(node).iter().find(|h| {
                let i = h.edge & !REV;
                let e = &r.g.edges()[i as usize];
                i != a.edge && e.class == Class::Motorway as u8 && !e.has(flag::MOTORWAY_LINK) && ctx.allowed(e, h.edge & REV != 0)
            });
            let link = bearing_deg(point_at(line, at, m), point_at(line, at, (m + 100.0).min(total)));
            let ahead = on.and_then(|h| r.heading(h.edge, false)).map_or_else(|| before(m), f64::from);
            v.push(step(b.i0, if angle(ahead, link) < 0.0 { Turn::SlightLeft } else { Turn::SlightRight }, b, 0));
            from = m;
            k += 1;
            continue;
        }
        let special = special(a, b, ctx);
        if k == 0 || enters(a, b) {
            let mut exit = 0u8;
            let mut j = k;
            while j < parts.len() && parts[j].e.has(flag::ROUNDABOUT) {
                let n = if parts[j].rev { parts[j].e.a } else { parts[j].e.b };
                let leaves = parts.get(j + 1).is_some_and(|p| !p.e.has(flag::ROUNDABOUT));
                if r.g.out(n).iter().any(|h| {
                    let (e, rev) = (&r.g.edges()[(h.edge & !REV) as usize], h.edge & REV != 0);
                    // Nobody behind the wheel counts a driveway or the way into a car park, unless that is where to go.
                    // The streets of an industrial area are marked the same way, but have a name.
                    let minor = ctx.profile == Profile::Car && e.class == Class::Service as u8 && e.access(rev) & access::CAR == 0 && r.g.string(e.name).is_empty();
                    !e.has(flag::ROUNDABOUT) && ctx.allowed(e, rev) && (leaves || !minor)
                }) {
                    exit = exit.saturating_add(1);
                }
                j += 1;
            }
            if j < parts.len() {
                let end = at[parts[j].i0];
                // Seen from the middle: where entry and exit are lanes of their own, they bend away from the direction of the road.
                // A turn or another ring close by is no part of this one.
                let into = point_at(line, at, if m - from > 1.0 { from.max(m - ARM_M) } else { (m - ARM_M).max(0.0) });
                let out = |to: f64| bearing_deg(point_at(line, at, end), point_at(line, at, to));
                let stop = parts[j..].windows(2).map(|w| (w, at[w[1].i0])).take_while(|(_, p)| *p < end + ARM_M)
                    .find(|(w, p)| p - end > 1.0 && (enters(&w[0], &w[1]) || decision(r, ctx, &w[0], &w[1]) && angle(out(*p), after(*p)).abs() >= 30.0))
                    .map_or(total, |(_, p)| p);
                let angle = middle(r, ctx, b).filter(|_| k > 0).map_or(0, |c| around(c, into, &line[b.i0..=parts[j].i0], point_at(line, at, (end + ARM_M).min(stop))));
                v.push(Step { angle, ring_m: (end - m) as f32, ..step(b.i0, Turn::Roundabout, &parts[j], exit) });
                from = end;
            }
            k = j + 1;
            continue;
        }
        if let Some(turn) = special {
            v.push(step(b.i0, turn, b, 0));
            from = m;
            k += 1;
            continue;
        }
        if !decision(r, ctx, a, b) {
            k += 1;
            continue;
        }
        // Join closely spaced bends (crossing a road with an offset) into one direction.
        let mut j = k;
        while j + 1 < parts.len() && at[parts[j + 1].i0] - at[parts[k].i0] < look && self::special(&parts[j], &parts[j + 1], ctx).is_none() && !enters(&parts[j], &parts[j + 1]) {
            j += 1;
        }
        let end = at[parts[j].i0];
        // The bend into a roundabout belongs to the roundabout.
        let stop = parts.get(j + 1).filter(|n| enters(&parts[j], n)).map_or(total, |n| at[n.i0]);
        let angle = angle(before(m), bearing_deg(point_at(line, at, end), point_at(line, at, (end + look).min(stop))));
        let same = !named(a).is_empty() && a.e.name == parts[j].e.name;
        let turn = match angle.abs() {
            x if x < 30.0 => None,
            x if x < 50.0 && same => None,
            x if x < 50.0 => Some(if angle < 0.0 { Turn::SlightLeft } else { Turn::SlightRight }),
            x if x < 120.0 => Some(if angle < 0.0 { Turn::Left } else { Turn::Right }),
            // Two bends into another street are a sharp turn, not turning around; the first bend says to which side.
            x if x >= 165.0 && a.e.name != parts[j].e.name && !named(&parts[j]).is_empty() => {
                Some(if self::angle(before(m), after(m)) < 0.0 { Turn::SharpLeft } else { Turn::SharpRight })
            }
            x if x < 165.0 => Some(if angle < 0.0 { Turn::SharpLeft } else { Turn::SharpRight }),
            _ => Some(Turn::UTurn),
        };
        if let Some(t) = turn.or_else(|| fork(r, ctx, a, b)) {
            v.push(step(b.i0, t, &parts[j], 0));
            from = end;
        }
        k = j + 1;
    }
    let last = line.len() - 1;
    v.push(Step { i: last as u32, m: total, turn: Turn::Arrive, name: String::new(), class: 0, exit: 0, angle: 0, ring_m: 0.0, exit_ref: String::new(), destination: String::new(), speeds: vec![] });
    if ctx.profile == Profile::Car {
        limits(parts, at, &mut v);
    }
    v
}

/// Middle of the ring that begins with `first`, `None` if it does not close.
fn middle(r: &Region, ctx: &Ctx, first: &Part) -> Option<LatLon> {
    let start = if first.rev { first.e.b } else { first.e.a };
    let (mut sum, mut len, mut h) = ([0.0; 2], 0.0, half(first));
    for _ in 0..64 {
        let line = r.g.line(h & !REV, h & REV != 0);
        for w in line.windows(2) {
            let (p, q) = (deg(w[0]), deg(w[1]));
            let m = dist(p, q);
            len += m;
            (0..2).for_each(|k| sum[k] += (p[k] + q[k]) / 2.0 * m);
        }
        let e = &r.g.edges()[(h & !REV) as usize];
        let n = if h & REV != 0 { e.a } else { e.b };
        if n == start {
            return (len > 0.0).then(|| sum.map(|s| s / len));
        }
        h = r.g.out(n).iter().map(|x| x.edge).find(|x| {
            let e = &r.g.edges()[(x & !REV) as usize];
            x & !REV != h & !REV && e.has(flag::ROUNDABOUT) && ctx.allowed(e, x & REV != 0)
        })?;
    }
    None
}

/// Degrees driven around `c` from the arm at `from` over `ring` to the one at `to`, 1..=360, see `Step::angle`.
fn around(c: LatLon, from: LatLon, ring: &[LatLon], to: LatLon) -> u16 {
    let way: Vec<LatLon> = [&[from], ring, &[to]].concat();
    let ahead: Vec<f64> = way.windows(2).filter(|w| dist(w[0], w[1]) > 0.5).map(|w| bearing_deg(w[0], w[1])).collect();
    let driven = 180.0 - ahead.windows(2).map(|w| angle(w[0], w[1])).sum::<f64>();
    // The arms alone cannot tell a very sharp first exit from turning back; how far the wheel was turned can, even where
    // a road runs straight through the ring and the arm lies across from the entry.
    // shortcut: driven clockwise, in left-hand traffic, it is only turned into the picture of a ring to the right.
    let arms = -angle(bearing_deg(c, from), bearing_deg(c, to));
    let seen = arms + 360.0 * ((driven - arms) / 360.0).round();
    // Nobody drives more than once around: then the arms are of no use.
    (if (-30.0..390.0).contains(&seen) { seen } else { driven }).round().clamp(1.0, 360.0) as u16
}

fn half(p: &Part) -> u32 {
    p.edge | if p.rev { REV } else { 0 }
}

/// Spread speed limits over the steps; each begins with what applies at its start.
fn limits(parts: &[Part], at: &[f64], steps: &mut [Step]) {
    let mut all: Vec<Speed> = vec![];
    for p in parts {
        let kmh = p.e.speed[usize::from(p.rev)];
        let assumed = p.e.has(flag::SPEED_ASSUMED);
        if all.last().is_none_or(|s| (s.kmh, s.assumed) != (kmh, assumed)) {
            all.push(Speed { m: at[p.i0], kmh, assumed });
        }
    }
    for k in 1..steps.len() {
        let (from, to) = (steps[k - 1].m, steps[k].m);
        let first = all.partition_point(|s| s.m <= from).saturating_sub(1);
        let mut own: Vec<Speed> = all[first..].iter().take_while(|s| s.m < to).copied().collect();
        if let Some(s) = own.first_mut() {
            s.m = from;
        }
        steps[k - 1].speeds = own;
    }
}

/// Changes that are announced regardless of the angle.
fn special(a: &Part, b: &Part, ctx: &Ctx) -> Option<Turn> {
    if b.back {
        return Some(Turn::UTurn);
    }
    if b.e.has(flag::FERRY) && !a.e.has(flag::FERRY) {
        return Some(Turn::Ferry);
    }
    if b.e.has(flag::STEPS) && !a.e.has(flag::STEPS) {
        let up = b.e.up_dm >= b.e.down_dm;
        return Some(if up != b.rev { Turn::StepsUp } else { Turn::StepsDown });
    }
    if ctx.profile != Profile::Foot && a.push != b.push && b.m > 15.0 {
        return Some(if b.push { Turn::Push } else { Turn::Ride });
    }
    None
}

/// Flat fork by car: if the route leaves the road, the angle alone says nothing.
fn fork(r: &Region, ctx: &Ctx, a: &Part, b: &Part) -> Option<Turn> {
    if ctx.profile != Profile::Car || a.e.name == b.e.name && !r.g.string(a.e.name).is_empty() {
        return None;
    }
    let (from, to) = (f64::from(r.heading(half(a), true)?), f64::from(r.heading(half(b), false)?));
    let node = if b.rev { b.e.b } else { b.e.a };
    r.g.out(node).iter().find_map(|h| {
        let i = h.edge & !REV;
        let e = &r.g.edges()[i as usize];
        let big = (Class::Tertiary as u8..=Class::Trunk as u8).contains(&e.class) || e.class == Class::Motorway as u8;
        if i == a.edge || i == b.edge || !big || !ctx.allowed(e, h.edge & REV != 0) {
            return None;
        }
        let other = f64::from(r.heading(h.edge, false)?);
        let side = angle(other, to);
        (angle(from, other).abs() < 40.0 && side.abs() > 1.0).then_some(if side < 0.0 { Turn::SlightLeft } else { Turn::SlightRight })
    })
}

/// Is there anything to decide at all at the junction between `a` and `b`?
fn decision(r: &Region, ctx: &Ctx, a: &Part, b: &Part) -> bool {
    let node = if b.rev { b.e.b } else { b.e.a };
    r.g.out(node).iter().any(|h| {
        let i = h.edge & !REV;
        i != a.edge && i != b.edge && ctx.allowed(&r.g.edges()[i as usize], h.edge & REV != 0)
    })
}
