//! Endurance test on real regions: `soak <routes per profile> <graph.bin>…`, optional `SEED=n`, `SHOW=n` (examples per finding), `HOUR=n` (of the day in
//! Central Europe, 9 by default).
//! Random trips are planned and then driven with poor GPS. Prints how often something was wrong, with a request to repeat it.

use longcut_core::{api::*, cost, format::Graph, nav::Nav, route::{Region, deg}};
use std::{collections::BTreeMap, path::Path, time::Instant};

const T0: i64 = 1_800_000_000; // a Friday, 9:00 in Central Europe

struct Rng(u64);
impl Rng {
    fn uniform(&mut self) -> f64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        ((z ^ (z >> 31)) >> 11) as f64 / (1u64 << 53) as f64
    }
    fn normal(&mut self) -> f64 {
        (-2.0 * (1.0 - self.uniform()).ln()).sqrt() * (std::f64::consts::TAU * self.uniform()).cos()
    }
}

/// How the GPS behaves: accuracy in metres, seconds without a fix, speed and course missing, a 400 m jump now and then.
struct Gps { name: &'static str, acc: f64, gap: usize, bare: bool, jumps: bool }
const GPS: [Gps; 5] = [
    Gps { name: "good", acc: 5.0, gap: 0, bare: false, jumps: false },
    Gps { name: "city", acc: 15.0, gap: 0, bare: false, jumps: false },
    Gps { name: "bare", acc: 10.0, gap: 0, bare: true, jumps: false },
    Gps { name: "gap", acc: 8.0, gap: 40, bare: false, jumps: false },
    Gps { name: "jumps", acc: 8.0, gap: 0, bare: false, jumps: true },
];

/// Position and metres once per second at the planned speed, then half a minute standing at the end.
fn drive(r: &Route, cum: &[f64]) -> Vec<(LatLon, f64)> {
    let mut out = vec![];
    let (mut m, mut i, mut k) = (0.0, 1, 0);
    let end = cum[cum.len() - 1];
    while m < end {
        while i + 1 < cum.len() && cum[i] <= m { i += 1; }
        while k + 1 < r.segs.len() && r.segs[k + 1].i as usize <= i - 1 { k += 1; }
        let f = (m - cum[i - 1]) / (cum[i] - cum[i - 1]).max(1e-9);
        let (a, b) = (r.line[i - 1], r.line[i]);
        out.push(([a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f], m));
        let s = &r.segs[k];
        m += (s.len_m as f64 / (s.dur_s as f64).max(0.01)).clamp(0.3, 45.0);
    }
    out.extend(vec![(r.line[r.line.len() - 1], end); 30]);
    out
}

fn fixes(truth: &[(LatLon, f64)], g: &Gps, rng: &mut Rng) -> Vec<Fix> {
    let sd = g.acc / 1.51 / 111_195.0;
    let keep: f64 = (-1.0f64 / 30.0).exp();
    let fresh = (1.0 - keep * keep).sqrt() * sd;
    let (mut x, mut y) = (rng.normal() * sd, rng.normal() * sd);
    let hole = if g.gap > 0 { (rng.uniform() * truth.len() as f64) as usize } else { usize::MAX };
    truth.iter().enumerate().map(|(i, (p, m))| {
        x = x * keep + rng.normal() * fresh;
        y = y * keep + rng.normal() * fresh;
        let t = T0 * 1000 + i as i64 * 1000;
        if i >= hole && i - hole < g.gap { return Fix { at: [f64::NAN; 2], acc: f64::NAN, t, ..Fix::default() }; }
        let (a, b) = (truth[i.saturating_sub(1)], truth[(i + 1).min(truth.len() - 1)]);
        let v = (b.1 - a.1) / 2.0;
        let k = p[0].to_radians().cos();
        let jump = if g.jumps && rng.uniform() < 0.01 { 400.0 / 111_195.0 } else { 0.0 };
        let _ = m;
        Fix {
            at: [p[0] + y + jump, p[1] + x / k],
            acc: g.acc * (0.7 + 0.6 * rng.uniform()),
            t,
            speed: (!g.bare).then(|| (v + rng.normal() * 0.3).max(0.0)),
            bearing: (!g.bare && v > 0.5).then(|| (((b.0[1] - a.0[1]) * k).atan2(b.0[0] - a.0[0]).to_degrees() + rng.normal() * 12.0).rem_euclid(360.0)),
        }
    }).collect()
}

#[derive(Default)]
struct Found(BTreeMap<String, (usize, Vec<String>)>);
impl Found {
    fn add(&mut self, what: String, how: impl FnOnce() -> String, show: usize) {
        let e = self.0.entry(what).or_default();
        e.0 += 1;
        if e.1.len() < show { e.1.push(how()); }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let n: usize = args.first().and_then(|a| a.parse().ok()).expect("usage: soak <routes per profile> <graph.bin>…");
    let var = |k: &str, d: u64| std::env::var(k).ok().and_then(|v| v.parse().ok()).unwrap_or(d);
    let show = var("SHOW", 1) as usize;
    let (time, tz_s) = (T0 + (var("HOUR", 9) as i64 - 9) * 3600, Some(3600));
    for file in &args[1..] {
        let region = Region::new(Graph::open(Path::new(file)).expect("region"), usize::MAX);
        println!("== {file}");
        for (profile, lo, hi) in [(Profile::Foot, 300.0, 4000.0), (Profile::Bike, 800.0, 10_000.0), (Profile::Scooter, 800.0, 8000.0), (Profile::Car, 1500.0, 40_000.0)] {
            let mut rng = Rng(var("SEED", 1) * 1000 + profile as u64);
            let mut found = Found::default();
            let (mut ms, mut routes, mut hours, mut turns, mut tries) = (vec![], 0, 0.0, 0, 0);
            while tries < n {
                let nodes = region.g.nodes();
                let mut pick = || deg(nodes[(rng.uniform() * nodes.len() as f64) as usize]);
                let (from, to) = (pick(), pick());
                if !(lo..hi).contains(&cost::dist(from, to)) { continue; }
                tries += 1;
                let req = RouteReq { from, to, profile, time, tz_s, ..Default::default() };
                // Own numbers per trip, so the trips stay the same whatever the routes are.
                let mut noise = Rng(tries as u64 * 7919);
                let json = || serde_json::json!({ "from": from, "to": to, "profile": profile, "time": time, "tz_s": tz_s }).to_string();
                let t = Instant::now();
                let got = match region.route(&req) {
                    Ok(r) => r,
                    Err(e) => { found.add(format!("route error {e:?}"), json, show); continue; }
                };
                ms.push(t.elapsed().as_secs_f64() * 1000.0);
                let mut got = got;
                // Round trips are searched differently: one from every start, for an hour.
                match region.round(&RoundReq { from, profile, time, tz_s, dur_s: 3600.0, ..Default::default() }) {
                    Ok(r) => {
                        for r in &r.routes { if !(0.6..1.4).contains(&(r.dur_s / 3600.0)) { found.add("Round: not about an hour".into(), || format!("{:.0} min {}", r.dur_s / 60.0, json()), show); } }
                        got.routes.extend(r.routes);
                    }
                    Err(e) => found.add(format!("round trip error {e:?}"), json, show),
                }
                let direct = got.routes.iter().find(|r| r.kind == Kind::Direct).map(|r| r.dur_s);
                for r in &got.routes {
                    routes += 1;
                    let tag = |s: &str| format!("{:?}: {s}", r.kind);
                    if let Some(d) = direct.filter(|_| r.kind != Kind::Round) {
                        let most = if profile == Profile::Car { d * 1.4 + 300.0 } else { d * 1.6 + 900.0 }.min(d + 2700.0);
                        if r.dur_s > most + 2.0 { found.add(tag("over budget"), json, show); }
                        if r.dur_s < d - 2.0 { found.add(tag("faster than direct"), || format!("{:.0} < {d:.0} {}", r.dur_s, json()), show); }
                    }
                    if r.warn.contains(&Warn::Closed) { found.add(tag("through something closed"), json, show); }
                    let sum: f64 = r.segs.iter().map(|s| s.dur_s as f64).sum();
                    if (sum - r.dur_s).abs() > 0.01 * r.dur_s + 1.0 { found.add(tag("sections do not add up to the time"), || format!("{sum:.0} / {:.0} {}", r.dur_s, json()), show); }
                    let mut cum = vec![0.0];
                    for w in r.line.windows(2) { cum.push(cum[cum.len() - 1] + cost::dist(w[0], w[1])); }
                    let end = cum[cum.len() - 1];
                    if (end - r.len_m).abs() > 0.02 * r.len_m + 5.0 { found.add(tag("line and length differ"), || format!("{end:.0} / {:.0} {}", r.len_m, json()), show); }
                    if r.steps.first().is_none_or(|s| s.turn != Turn::Depart) || r.steps.last().is_none_or(|s| s.turn != Turn::Arrive) { found.add(tag("no start or no end step"), json, show); }
                    if r.steps.windows(2).any(|w| w[1].i < w[0].i || w[1].m < w[0].m) { found.add(tag("steps out of order"), json, show); }
                    // Straight back over the same points: how far in, by size.
                    for i in 1..r.line.len() - 1 {
                        let mut k = 0;
                        while i > k && i + k + 1 < r.line.len() && r.line[i - k - 1] == r.line[i + k + 1] { k += 1; }
                        let deep = cum[i] - cum[i - k];
                        if deep > 1.0 {
                            found.add(tag(if deep < 30.0 { "there and back, under 30 m" } else if deep < 150.0 { "there and back, 30 to 150 m" } else { "there and back, over 150 m" }), || format!("{deep:.0} m at {:.0} of {end:.0} m {}", cum[i], json()), show);
                        }
                    }
                    for s in &r.steps { if s.turn == Turn::UTurn { found.add(tag("U-turn"), || format!("at {:.0} m {}", s.m, json()), show); } }
                    for g in &GPS {
                        let truth = drive(r, &cum);
                        hours += truth.len() as f64 / 3600.0;
                        let mut nav = Nav::new(r.clone(), profile, None);
                        let mut said = vec![None; r.steps.len()];
                        let (mut off, mut arrived, mut astray) = (0, None, 0);
                        for (f, (_, m)) in fixes(&truth, g, &mut noise).iter().zip(&truth) {
                            let v = nav.update(*f);
                            if (v.state.m - m).abs() > 150.0 && f.acc > 0.0 && !v.state.arrived { astray += 1; }
                            for e in &v.events {
                                match e {
                                    NavEvent::OffRoute => { off += 1; found.add(format!("{}: wrongly off the route", g.name), || format!("{:?} at {m:.0} of {end:.0} m {}", r.kind, json()), show); }
                                    NavEvent::Turn { step, stage: 2, .. } => said[*step as usize] = said[*step as usize].or(Some(*m)),
                                    NavEvent::Arrived => arrived = arrived.or(Some(*m)),
                                    _ => {}
                                }
                            }
                        }
                        match arrived {
                            None => found.add(format!("{}: never arrived", g.name), || {
                                let v = nav.view().unwrap();
                                format!("{:?} stands at {:.0} of {end:.0} m, off route {} {}", r.kind, v.state.m, v.off_route, json())
                            }, show),
                            Some(m) if end - m > 100.0 => found.add(format!("{}: arrived too early", g.name), || format!("{:?} at {m:.0} of {end:.0} m {}", r.kind, json()), show),
                            _ => {}
                        }
                        if astray > 5 && off == 0 { found.add(format!("{}: lost on the route (150 m wrong)", g.name), || format!("{:?} {astray} s {}", r.kind, json()), show); }
                        for (s, at) in r.steps.iter().zip(&said).filter(|(s, _)| ![Turn::Depart, Turn::Arrive].contains(&s.turn)) {
                            // Beside the destination: "you have arrived" says enough.
                            if end - s.m < 30.0 { continue; }
                            turns += 1;
                            let slack = if profile == Profile::Car { 15.0 } else { 6.0 } + g.acc;
                            match at {
                                None => found.add(format!("{}: turn never announced", g.name), || format!("{:?} {:?} at {:.0} m of {end:.0} {}", r.kind, s.turn, s.m, json()), show),
                                Some(m) if *m > s.m + slack => found.add(format!("{}: turn announced too late", g.name), || format!("{:?} {:?} at {:.0}, said at {m:.0} {}", r.kind, s.turn, s.m, json()), show),
                                _ => {}
                            }
                        }
                    }
                }
            }
            ms.sort_by(f64::total_cmp);
            let q = |p: f64| ms.get(((ms.len() as f64 - 1.0) * p) as usize).copied().unwrap_or(0.0);
            println!("-- {profile:?}: {n} trips, {routes} routes, {hours:.0} h driven, {turns} turns; ms median {:.0}, 95 % {:.0}, max {:.0}", q(0.5), q(0.95), q(1.0));
            for (what, (count, how)) in &found.0 {
                println!("{count:>6}  {what}");
                for h in how { println!("          {h}"); }
            }
        }
    }
}
