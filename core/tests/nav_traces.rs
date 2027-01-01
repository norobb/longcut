//! Guidance against generated GPS traces with time-correlated noise. All deterministic.
//! Measurements: `cargo test --release -p longcut-core --test nav_traces -- --nocapture`.

use longcut_core::api::*;
use longcut_core::nav::Nav;

type P = (f64, f64); // meters east, north
const ORIGIN: LatLon = [53.55, 9.99];
const T0: i64 = 1_800_000_000_000;

fn deg(p: P) -> LatLon {
    [ORIGIN[0] + p.1 / 111_195.0, ORIGIN[1] + p.0 / (111_195.0 * ORIGIN[0].to_radians().cos())]
}
fn dist(a: P, b: P) -> f64 {
    (a.0 - b.0).hypot(a.1 - b.1)
}

/// Change to check with other random numbers; the tuning was done with 0.
const FIRST: u64 = 0;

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
    fn range(&mut self, a: f64, b: f64) -> f64 {
        a + (b - a) * self.uniform()
    }
}

/// Route from corner points: every corner over 30° is a step.
fn route(pts: &[P], speed: f64) -> Route {
    let mut m = vec![0.0];
    for w in pts.windows(2) {
        m.push(m[m.len() - 1] + dist(w[0], w[1]));
    }
    let step = |i: usize, turn| Step { i: i as u32, m: m[i], turn, name: String::new(), class: 1, exit: 0, angle: 0, ring_m: 0.0, exit_ref: String::new(), destination: String::new(), speeds: vec![] };
    let mut steps = vec![step(0, Turn::Depart)];
    for i in 1..pts.len() - 1 {
        let dir = |a: P, b: P| (b.0 - a.0).atan2(b.1 - a.1).to_degrees();
        let t = (dir(pts[i], pts[i + 1]) - dir(pts[i - 1], pts[i]) + 540.0).rem_euclid(360.0) - 180.0;
        if t.abs() > 150.0 {
            steps.push(step(i, Turn::UTurn));
        } else if t.abs() > 30.0 {
            steps.push(step(i, if t > 0.0 { Turn::Right } else { Turn::Left }));
        }
    }
    steps.push(step(pts.len() - 1, Turn::Arrive));
    let len = m[m.len() - 1];
    let segs = m.windows(2).enumerate().map(|(i, w)| Seg {
        i: i as u32, beauty: 50, len_m: (w[1] - w[0]) as f32, dur_s: ((w[1] - w[0]) / speed) as f32,
        push: false, steps: false, f: Default::default(), jam_s: 0.0,
    });
    Route {
        kind: Kind::Scenic, dur_s: len / speed, len_m: len, up_m: 0.0, down_m: 0.0, beauty: 50.0,
        line: pts.iter().map(|p| deg(*p)).collect(), segs: segs.collect(), why: vec![], pois: vec![], steps, warn: vec![],
    }
}

/// True positions once per second along a way.
fn walk(pts: &[P], speed: f64) -> Vec<P> {
    let mut out = vec![pts[0]];
    let mut left = speed;
    for w in pts.windows(2) {
        let len = dist(w[0], w[1]);
        while left <= len {
            let f = left / len;
            out.push((w[0].0 + (w[1].0 - w[0].0) * f, w[0].1 + (w[1].1 - w[0].1) * f));
            left += speed;
        }
        left -= len;
    }
    out.push(pts[pts.len() - 1]);
    out
}
fn stay(at: P, secs: usize) -> Vec<P> {
    vec![at; secs]
}

/// Noise: Gauss-Markov with 30 s memory; `acc` is the 68 % radius. The reported accuracy
/// differs from it by ±30 %, speed and course come from the movement as with real GPS.
fn fixes(truth: &[P], acc: f64, rng: &mut Rng) -> Vec<Fix> {
    let sd = acc / 1.51;
    let (mut x, mut y) = (rng.normal() * sd, rng.normal() * sd);
    let keep: f64 = (-1.0f64 / 30.0).exp();
    let fresh = (1.0 - keep * keep).sqrt() * sd;
    truth.iter().enumerate().map(|(i, p)| {
        x = x * keep + rng.normal() * fresh;
        y = y * keep + rng.normal() * fresh;
        let (a, b) = (truth[i.saturating_sub(1)], truth[(i + 1).min(truth.len() - 1)]);
        let v = dist(a, b) / 2.0;
        Fix {
            at: deg((p.0 + x + rng.normal(), p.1 + y + rng.normal())),
            acc: acc * rng.range(0.7, 1.3),
            t: T0 + i as i64 * 1000,
            speed: Some((v + rng.normal() * 0.3).max(0.0)),
            bearing: (v > 0.5).then(|| ((b.0 - a.0).atan2(b.1 - a.1).to_degrees() + rng.normal() * 15.0).rem_euclid(360.0)),
        }
    }).collect()
}

fn run(nav: &mut Nav, fixes: &[Fix]) -> Vec<NavView> {
    fixes.iter().map(|f| nav.update(*f)).collect()
}
fn count(views: &[NavView], f: impl Fn(&NavEvent) -> bool) -> usize {
    views.iter().flat_map(|v| &v.events).filter(|e| f(e)).count()
}
fn off(views: &[NavView]) -> usize {
    count(views, |e| *e == NavEvent::OffRoute)
}
fn arrived(views: &[NavView]) -> usize {
    count(views, |e| *e == NavEvent::Arrived)
}

/// Random city walk: pieces of 25 to 250 m with turns of 40 to 120°.
fn city(rng: &mut Rng, n: usize) -> Vec<P> {
    let (mut p, mut dir) = ((0.0, 0.0), rng.range(0.0, std::f64::consts::TAU));
    let mut out = vec![p];
    for _ in 0..n {
        let len = 25.0 * (10f64).powf(rng.uniform());
        p = (p.0 + len * f64::sin(dir), p.1 + len * f64::cos(dir));
        out.push(p);
        dir += rng.range(0.7, 2.1) * if rng.uniform() < 0.5 { -1.0 } else { 1.0 };
    }
    out
}

/// Counts per turn: missed, twice, too late (only after the corner).
#[derive(Default, Debug)]
struct Said { turns: usize, missed: usize, twice: usize, late: usize, early: usize }
fn said(r: &Route, truth_m: &[f64], views: &[NavView], out: &mut Said, max_early: f64) {
    for (k, s) in r.steps.iter().enumerate().filter(|(_, s)| ![Turn::Depart, Turn::Arrive].contains(&s.turn)) {
        out.turns += 1;
        for stage in [1, 2] {
            let at: Vec<usize> = views.iter().enumerate()
                .filter(|(_, v)| v.events.iter().any(|e| matches!(e, NavEvent::Turn { step, stage: s, .. } if *step == k as u32 && *s == stage)))
                .map(|(i, _)| i).collect();
            out.twice += at.len().saturating_sub(1);
            if stage == 2 {
                match at.first() {
                    None => out.missed += 1,
                    Some(&i) if truth_m[i] > s.m + 3.0 => out.late += 1,
                    Some(&i) if truth_m[i] < s.m - max_early => out.early += 1,
                    _ => {}
                }
            }
        }
    }
}

/// False alarms per hour and share of missing, doubled, late announcements; limits per accuracy.
fn normal(profile: Profile, speed: f64, runs: u64) {
    for acc in [5.0, 10.0, 15.0, 25.0] {
        let (mut s, mut alarms, mut secs, mut no_end, mut early_end) = (Said::default(), 0, 0, 0, 0);
        let mut err = vec![];
        for seed in FIRST..FIRST + runs {
            let mut rng = Rng(seed * 1000 + acc as u64);
            let pts = city(&mut rng, 14);
            let r = route(&pts, 1.05 * speed);
            let mut truth = walk(&pts, speed);
            let truth_m: Vec<f64> = (0..truth.len()).map(|i| (i as f64 * speed).min(r.len_m)).chain([r.len_m; 40]).collect();
            truth.extend(stay(pts[pts.len() - 1], 40));
            let v = run(&mut Nav::new(r.clone(), profile, None), &fixes(&truth, acc, &mut rng));
            alarms += off(&v);
            secs += v.len();
            said(&r, &truth_m, &v, &mut s, 60.0 * speed / 1.3);
            match v.iter().position(|v| v.state.arrived) {
                None => no_end += 1,
                Some(i) => early_end += (r.len_m - truth_m[i] > 60.0) as usize,
            }
            err.extend(v.iter().zip(&truth_m).take_while(|(v, _)| !v.state.arrived).map(|(v, m)| (v.state.m - m).abs()));
        }
        err.sort_by(f64::total_cmp);
        println!(
            "{profile:?} {acc:>2} m: {:.1} h, wrongly off route {alarms}, {s:?}, not arrived {no_end}, too early {early_end}, error along route median {:.0} m, 95 % {:.0} m",
            secs as f64 / 3600.0, err[err.len() / 2], err[err.len() * 95 / 100]
        );
        let share = |n: usize| n as f64 / s.turns as f64;
        let bad = acc > 15.0;
        assert!(alarms as f64 / (secs as f64 / 3600.0) < 0.25);
        assert!(share(s.missed) < if bad { 0.01 } else { 0.002 });
        assert!(share(s.twice) < if bad { 0.01 } else { 0.001 });
        assert!(share(s.late) < if bad { 0.03 } else { 0.01 });
        assert!(early_end + no_end <= if bad { runs as usize / 20 } else { 1 });
    }
}

#[test]
fn normal_walk_and_ride() {
    normal(Profile::Foot, 1.35, 300);
    normal(Profile::Bike, 4.8, 300);
}

const LINE: [P; 4] = [(0.0, 0.0), (0.0, 400.0), (300.0, 400.0), (300.0, 900.0)];

#[test]
fn detour_and_return() {
    let (mut lost, mut back, mut delay) = (0, 0, vec![]);
    for seed in FIRST..FIRST + 200 {
        let mut rng = Rng(seed);
        let truth = walk(&[(0.0, 0.0), (0.0, 200.0), (-120.0, 200.0), (-120.0, 330.0), (0.0, 330.0), LINE[1], LINE[2], LINE[3]], 1.35);
        let v = run(&mut Nav::new(route(&LINE, 1.35), Profile::Foot, None), &fixes(&truth, 8.0, &mut rng));
        assert_eq!(off(&v), 1, "seed {seed}");
        assert_eq!(count(&v, |e| *e == NavEvent::BackOnRoute), 1, "seed {seed}");
        assert_eq!(arrived(&v), 1, "seed {seed}");
        let at = |e: NavEvent| v.iter().position(|v| v.events.contains(&e)).unwrap();
        let (l, b) = (at(NavEvent::OffRoute), at(NavEvent::BackOnRoute));
        lost += l - 148; // turn-off after 200 m
        back += b.abs_diff(422); // back on the route
        delay.push(-truth[l].0);
        assert!(v[l..b].iter().all(|v| v.off_route));
    }
    delay.sort_by(f64::total_cmp);
    println!("detour: detected after {} s, at {:.0} m (at most {:.0} m), return exact to {} s", lost / 200, delay[100], delay[199], back / 200);
}

#[test]
fn leaving_for_good() {
    for (profile, speed, most) in [(Profile::Foot, 1.35, 75.0), (Profile::Bike, 4.8, 110.0), (Profile::Scooter, 5.0, 110.0)] {
        for seed in FIRST..FIRST + 100 {
            let truth = walk(&[(0.0, 0.0), (0.0, 250.0), (-900.0, 250.0)], speed);
            let v = run(&mut Nav::new(route(&LINE, speed), profile, None), &fixes(&truth, 10.0, &mut Rng(seed)));
            assert_eq!((off(&v), count(&v, |e| *e == NavEvent::BackOnRoute)), (1, 0), "{profile:?} {seed}");
            let i = v.iter().position(|v| v.off_route).unwrap();
            assert!(-truth[i].0 > 5.0 && -truth[i].0 < most, "{profile:?} {seed}: {}", truth[i].0);
            assert!(v[i..].iter().all(|v| v.off_route) && !v[v.len() - 1].state.arrived);
        }
    }
}

#[test]
fn two_minutes_without_gps() {
    let mut worst: f64 = 0.0;
    for seed in FIRST..FIRST + 200 {
        let mut rng = Rng(seed);
        let truth = [walk(&LINE, 1.35), stay(LINE[3], 30)].concat();
        let mut f = fixes(&truth, 8.0, &mut rng);
        let from = 150 + (rng.uniform() * 300.0) as usize;
        // Meanwhile the app sends an empty fix every 5 s.
        for x in &mut f[from..from + 120] {
            *x = Fix { at: [f64::NAN; 2], acc: f64::NAN, t: x.t, ..Fix::default() };
        }
        let f: Vec<Fix> = f.into_iter().enumerate().filter(|(i, x)| x.at[0].is_finite() || i % 5 == 0).map(|x| x.1).collect();
        let v = run(&mut Nav::new(route(&LINE, 1.35), Profile::Foot, None), &f);
        assert_eq!((count(&v, |e| *e == NavEvent::WeakGps), off(&v), arrived(&v)), (1, 0, 1), "seed {seed}");
        let i = f.iter().position(|x| x.t >= T0 + (from as i64 + 125) * 1000).unwrap();
        worst = worst.max((v[i].state.m - (f[i].t - T0) as f64 / 1000.0 * 1.35).abs());
    }
    println!("outage: 5 s afterwards off by at most {worst:.0} m");
    assert!(worst < 45.0);
}

/// GPS fails 60 m before the destination and only returns once one stands there.
#[test]
fn arriving_without_gps() {
    let pts = [(0.0, 0.0), (0.0, 400.0), (60.0, 400.0)];
    for (profile, speed) in [(Profile::Foot, 1.3), (Profile::Bike, 4.5), (Profile::Car, 8.0)] {
        for seed in FIRST..FIRST + 50 {
            let r = route(&pts, speed);
            let mut truth = walk(&pts, speed);
            let gone = truth.iter().position(|p| p.1 > 385.0).unwrap();
            let back = truth.len() + 15;
            truth.extend(stay(pts[2], 45));
            let mut f = fixes(&truth, 8.0, &mut Rng(seed));
            for x in &mut f[gone..back] {
                *x = Fix { at: [f64::NAN; 2], acc: f64::NAN, t: x.t, ..Fix::default() };
            }
            let v = run(&mut Nav::new(r, profile, None), &f);
            assert_eq!((off(&v), arrived(&v)), (0, 1), "{profile:?} seed {seed}");
        }
    }
}

#[test]
fn pause_in_a_cafe() {
    let (mut walked, mut spread, mut alarms) = (0.0f64, 0.0f64, 0);
    for seed in FIRST..FIRST + 100 {
        let mut truth = walk(&LINE[..2], 1.35);
        let before = truth.len();
        truth.extend(stay((8.0, 400.0), 2400));
        truth.extend(walk(&LINE[1..], 1.35));
        truth.extend(stay(LINE[3], 30));
        let v = run(&mut Nav::new(route(&LINE, 1.35), Profile::Foot, None), &fixes(&truth, 20.0, &mut Rng(seed)));
        let (a, b) = (&v[before + 5], &v[before + 2400]);
        walked = walked.max(b.state.walked_m - a.state.walked_m);
        spread = v[before..before + 2400].iter().map(|v| (v.left_s - 800.0 / 1.35).abs()).fold(spread, f64::max);
        alarms += off(&v);
        assert_eq!(arrived(&v), 1, "seed {seed}");
    }
    println!("café, 40 min at 20 m: time left off by at most {spread:.0} s, {walked:.0} m phantom distance, {alarms} false alarms in 67 h");
    assert!(spread < 180.0 && alarms <= 3);
}

#[test]
fn round_trip() {
    let ring: Vec<P> = (0..=36).map(|i| f64::to_radians(i as f64 * 10.0)).map(|a| (200.0 * a.sin(), 200.0 - 200.0 * a.cos())).collect();
    let back: Vec<P> = ring.iter().rev().copied().collect();
    let mut alarms = 0;
    for seed in FIRST..FIRST + 100 {
        let r = route(&ring, 1.35);
        let truth = [walk(&ring, 1.35), stay(ring[0], 30)].concat();
        let v = run(&mut Nav::new(r.clone(), Profile::Foot, None), &fixes(&truth, 12.0, &mut Rng(seed)));
        let end = v.iter().position(|v| v.state.arrived).expect("arrived");
        assert!(end as f64 * 1.35 > r.len_m - 70.0, "seed {seed}: too early at {end} s");
        alarms += off(&v);
        // Walked the wrong way round: left the route, but not "arrived" right away.
        let half: Vec<P> = walk(&back, 1.35).into_iter().take(600).collect();
        let v = run(&mut Nav::new(r, Profile::Foot, None), &fixes(&half, 12.0, &mut Rng(seed)));
        assert_eq!((off(&v), arrived(&v)), (1, 0), "seed {seed}");
    }
    println!("round trip at 12 m: {alarms} false alarms in 26 h");
    assert!(alarms <= 1);
}

#[test]
fn hairpins_15_m_apart() {
    let pts: Vec<P> = (0..16).map(|i| (if (i + 1) / 2 % 2 == 0 { 0.0 } else { 120.0 }, (i / 2) as f64 * 15.0)).collect();
    for acc in [5.0, 10.0, 15.0] {
        let (mut err, mut wrong, mut alarms) = (vec![], 0, 0);
        for seed in FIRST..FIRST + 100 {
            let r = route(&pts, 1.2);
            let v = run(&mut Nav::new(r.clone(), Profile::Foot, None), &fixes(&walk(&pts, 1.2), acc, &mut Rng(seed)));
            alarms += off(&v);
            err.extend(v.iter().enumerate().take_while(|(_, v)| !v.state.arrived).map(|(i, v)| (v.state.m - i as f64 * 1.2).abs()));
            wrong += v.iter().enumerate().any(|(i, v)| (v.state.m - i as f64 * 1.2).abs() > 130.0) as usize;
        }
        err.sort_by(f64::total_cmp);
        println!("hairpins {acc} m: median {:.0} m, 95 % {:.0} m, {wrong} of 100 a hairpin off for a while, {alarms} false alarms", err[err.len() / 2], err[err.len() * 95 / 100]);
        assert!(err[err.len() * 95 / 100] < 45.0 && alarms <= 2 && wrong <= if acc > 10.0 { 10 } else { 2 });
    }
}

#[test]
fn there_and_back_on_the_same_street() {
    let pts = [(0.0, 0.0), (600.0, 0.0), (0.0, 0.0)];
    for early in [0.0, 25.0, 60.0, 250.0] {
        for seed in FIRST..FIRST + 100 {
            let r = route(&pts, 1.35);
            let mut truth = walk(&[(0.0, 0.0), (600.0 - early, 0.0), (0.0, 0.0)], 1.35);
            truth.extend(stay((0.0, 0.0), 30));
            let v = run(&mut Nav::new(r, Profile::Foot, None), &fixes(&truth, 10.0, &mut Rng(seed)));
            let end = v.iter().position(|v| v.state.arrived).unwrap_or_else(|| panic!("{early} {seed}: never arrived"));
            assert!((end as f64) > truth.len() as f64 - 80.0, "{early} {seed}: too early");
            assert!(v[..truth.len() / 2 - 55].iter().all(|v| v.state.m < 600.0), "{early} {seed}: too early on the way back");
            assert_eq!(off(&v), 0);
        }
    }
}

#[test]
fn killed_and_resumed_anywhere() {
    let mut rng = Rng(7);
    let truth = walk(&[(0.0, 0.0), (0.0, 200.0), (-90.0, 200.0), (-90.0, 330.0), (0.0, 330.0), LINE[1], LINE[2], LINE[3]], 1.35);
    let mut f = fixes(&truth, 12.0, &mut rng);
    for x in &mut f[500..540] {
        x.acc = 500.0;
    }
    let mut r = route(&LINE, 1.35);
    r.pois = vec![poi(560.0, 180)];
    let whole = run(&mut Nav::new(r.clone(), Profile::Foot, None), &f);
    assert!(off(&whole) > 0 && count(&whole, |e| *e == NavEvent::WeakGps) == 1 && arrived(&whole) == 1);
    for cut in 0..f.len() {
        let mut nav = Nav::new(r.clone(), Profile::Foot, None);
        run(&mut nav, &f[..cut]);
        let saved = nav.view().map(|v| serde_json::to_string(&v.state).unwrap());
        let mut nav = Nav::new(r.clone(), Profile::Foot, saved.map(|s| serde_json::from_str(&s).unwrap()));
        for (v, w) in run(&mut nav, &f[cut..]).iter().zip(&whole[cut..]) {
            assert_eq!(kinds(v), kinds(w), "cut {cut}");
            assert!((v.state.m - w.state.m).abs() < 1e-6 && (v.left_s - w.left_s).abs() < 1e-6 && v.off_route == w.off_route, "cut {cut}");
        }
    }
}
fn kinds(v: &NavView) -> Vec<(u8, u32, u8)> {
    v.events.iter().map(|e| match *e {
        NavEvent::Turn { step, stage, .. } => (0, step, stage),
        NavEvent::Poi { idx, .. } => (1, idx, 0),
        NavEvent::OffRoute => (2, 0, 0),
        NavEvent::BackOnRoute => (3, 0, 0),
        NavEvent::WeakGps => (4, 0, 0),
        NavEvent::Arrived => (5, 0, 0),
    }).collect()
}

fn poi(m: f64, rank: u8) -> RoutePoi {
    RoutePoi { at: ORIGIN, m, off_m: 10.0, kind: "viewpoint".into(), name: "Aussicht".into(), rank }
}

#[test]
fn beautiful_points() {
    let mut r = route(&LINE, 1.35);
    // Significant; right at the corner; too close to the first; insignificant.
    r.pois = vec![poi(250.0, 200), poi(400.0, 150), poi(300.0, 120), poi(1000.0, 40), poi(1100.0, 110)];
    for seed in FIRST..FIRST + 50 {
        let v = run(&mut Nav::new(r.clone(), Profile::Foot, None), &fixes(&walk(&LINE, 1.35), 8.0, &mut Rng(seed)));
        let said: Vec<_> = v.iter().enumerate().flat_map(|(i, v)| v.events.iter().map(move |e| (i, e))).collect();
        let pois: Vec<u32> = said.iter().filter_map(|(_, e)| if let NavEvent::Poi { idx, .. } = e { Some(*idx) } else { None }).collect();
        assert_eq!(pois, [0, 4], "seed {seed}");
        for (i, e) in &said {
            if let NavEvent::Poi { dist_m, .. } = e {
                assert!((5.0..80.0).contains(dist_m));
                assert!(said.iter().all(|(j, t)| !matches!(t, NavEvent::Turn { .. }) || i.abs_diff(*j) >= 4), "seed {seed}");
            }
        }
    }
}

#[test]
fn remaining_time_follows_pace() {
    let line = [(0.0, 0.0), (0.0, 3000.0)];
    let v = run(&mut Nav::new(route(&line, 1.35), Profile::Foot, None), &fixes(&walk(&line, 0.9), 10.0, &mut Rng(3)));
    let half = &v[v.len() / 2];
    let real = v.len() as f64 / 2.0;
    println!("slow walker: {:.0} s left, really {real:.0} s", half.left_s);
    assert!((half.left_s - real).abs() < 0.12 * real);
}

/// By car a slow stretch is traffic, not the driver: it counts for what lies ahead, not for hours of it.
#[test]
fn a_slow_car_does_not_stretch_the_whole_trip() {
    let line = [(0.0, 0.0), (0.0, 60_000.0)];
    let mut r = route(&line, 20.0);
    r.segs[0].jam_s = 100.0;
    let slow = walk(&line, 8.0);
    let v = run(&mut Nav::new(r, Profile::Car, None), &fixes(&slow[..900], 8.0, &mut Rng(3)));
    let last = &v[v.len() - 1];
    // 3000 s planned; at 40 % of it all along it would be 6600 s.
    let plain = (60_000.0 - last.state.m) / 20.0;
    assert!(last.left_s > plain * 1.2 && last.left_s < plain * 1.45, "{} vs {plain}", last.left_s);
    assert!((last.jam_s - 100.0 * (1.0 - last.state.m / 60_000.0)).abs() < 2.0, "{}", last.jam_s);
    // At the floor of half the planned speed the next ten minutes take twenty.
    assert!((last.slow_s - 600.0).abs() < 1.0, "{}", last.slow_s);
}

#[test]
fn nonsense_is_survived() {
    let mut rng = Rng(5);
    let f = fixes(&walk(&LINE, 1.35), 8.0, &mut rng);
    let bad = [f64::NAN, f64::INFINITY, f64::NEG_INFINITY, 0.0, -5.0, 1e300, 91.0];
    let pick = |r: &mut Rng| bad[(r.uniform() * bad.len() as f64) as usize];
    let mut mixed = vec![];
    for x in &f {
        mixed.push(*x);
        // Time stays sensible, the rest is nonsense.
        mixed.push(Fix { at: [pick(&mut rng), pick(&mut rng)], acc: 8.0, t: x.t + 300, speed: Some(pick(&mut rng)), bearing: Some(pick(&mut rng)) });
        // Outlier of 300 m
        mixed.push(Fix { at: [x.at[0] + 0.0027, x.at[1]], t: x.t + 600, ..*x });
    }
    let v = run(&mut Nav::new(route(&LINE, 1.35), Profile::Foot, None), &mixed);
    assert_eq!((off(&v), arrived(&v)), (0, 1));
    // Clock jumps far ahead and back again.
    let mut jumpy = f.clone();
    jumpy[100].t = i64::MAX;
    jumpy[200].t = i64::MIN;
    let v = run(&mut Nav::new(route(&LINE, 1.35), Profile::Foot, None), &jumpy);
    assert!(v.iter().all(|v| v.left_s.is_finite() && v.state.m.is_finite()));
    assert_eq!(arrived(&v), 1);
    // Empty and broken routes, broken state.
    let mut empty = route(&LINE, 1.35);
    (empty.line, empty.segs, empty.steps) = (vec![], vec![], vec![]);
    let mut odd = route(&LINE, 1.35);
    odd.steps[1].i = 9999;
    odd.segs[0].dur_s = f32::NAN;
    odd.pois = vec![poi(f64::NAN, 255), poi(-1e9, 255)];
    let state = NavState { m: f64::NAN, pace: f64::NAN, said_step: u32::MAX, said_stage: 9, said_poi: u32::MAX, mark_m: f64::NAN, started: 1, last_t: i64::MAX, ..NavState::default() };
    for r in [empty, odd] {
        for s in [None, Some(state.clone())] {
            let mut nav = Nav::new(r.clone(), Profile::Bike, s);
            let _ = nav.view();
            assert!(run(&mut nav, &mixed).iter().all(|v| v.state.m.is_finite() && v.left_s.is_finite()));
        }
    }
}

// ---- Car, tunnel, crossings, jumps ----

fn car(r: Route) -> Nav {
    Nav::car(r, None)
}

/// Route with its own speed per section and the true drive for it (one place per second).
fn drive(pts: &[P], speeds: &[f64]) -> (Route, Vec<P>, Vec<f64>) {
    let mut r = route(pts, speeds[0]);
    for (s, v) in r.segs.iter_mut().zip(speeds) {
        s.dur_s = (s.len_m as f64 / v) as f32;
    }
    r.dur_s = r.segs.iter().map(|s| s.dur_s as f64).sum();
    let (mut truth, mut at_m, mut done, mut left) = (vec![pts[0]], vec![0.0], 0.0, 1.0);
    for (w, v) in pts.windows(2).zip(speeds) {
        let len = dist(w[0], w[1]);
        let mut x = 0.0;
        while x + left * v <= len {
            x += left * v;
            left = 1.0;
            truth.push((w[0].0 + (w[1].0 - w[0].0) * x / len, w[0].1 + (w[1].1 - w[0].1) * x / len));
            at_m.push(done + x);
        }
        left -= (len - x) / v;
        done += len;
    }
    truth.extend(stay(pts[pts.len() - 1], 40));
    at_m.extend([done; 40]);
    (r, truth, at_m)
}

/// Town, country and expressway mixed.
fn country(rng: &mut Rng, n: usize) -> (Vec<P>, Vec<f64>) {
    let (mut p, mut dir) = ((0.0, 0.0), rng.range(0.0, std::f64::consts::TAU));
    let (mut pts, mut speeds) = (vec![p], vec![]);
    for _ in 0..n {
        let (v, len) = match (rng.uniform() * 4.0) as u32 {
            0 => (8.3, rng.range(80.0, 300.0)),
            1 => (13.9, rng.range(150.0, 800.0)),
            2 => (27.8, rng.range(800.0, 3000.0)),
            _ => (36.1, rng.range(1500.0, 5000.0)),
        };
        p = (p.0 + len * f64::sin(dir), p.1 + len * f64::cos(dir));
        pts.push(p);
        speeds.push(v);
        dir += rng.range(0.7, 2.1) * if rng.uniform() < 0.5 { -1.0 } else { 1.0 };
    }
    (pts, speeds)
}

/// Announcement distances of turn `k`: (stage, meters).
fn calls(views: &[NavView], k: usize) -> Vec<(u8, f64)> {
    views.iter().flat_map(|v| &v.events)
        .filter_map(|e| match *e {
            NavEvent::Turn { step, stage, dist_m } if step == k as u32 => Some((stage, dist_m)),
            _ => None,
        })
        .collect()
}

#[test]
fn car_drive() {
    for acc in [5.0, 10.0, 15.0] {
        let (mut alarms, mut secs, mut turns, mut missed, mut twice, mut late, mut no_end) = (0, 0, 0, 0, 0, 0, 0);
        let (mut fast, mut fast_full, mut err) = (0, 0, vec![]);
        for seed in FIRST..FIRST + 200 {
            let mut rng = Rng(seed * 1000 + acc as u64);
            let (pts, speeds) = country(&mut rng, 12);
            let (r, truth, truth_m) = drive(&pts, &speeds);
            let v = run(&mut car(r.clone()), &fixes(&truth, acc, &mut rng));
            alarms += off(&v);
            secs += v.len();
            no_end += v.iter().all(|v| !v.state.arrived) as usize;
            err.extend(v.iter().zip(&truth_m).take_while(|(v, _)| !v.state.arrived).map(|(v, m)| (v.state.m - m).abs()));
            for (k, s) in r.steps.iter().enumerate().filter(|(_, s)| ![Turn::Depart, Turn::Arrive].contains(&s.turn)) {
                turns += 1;
                let said = calls(&v, k);
                let now: Vec<_> = said.iter().filter(|c| c.0 == 2).collect();
                missed += now.is_empty() as usize;
                twice += now.len().saturating_sub(1);
                twice += said.windows(2).filter(|w| w[0].0 == 1 && w[1].0 == 1 && w[0].1 - w[1].1 < 100.0).count();
                late += v.iter().zip(&truth_m).any(|(v, m)| *m > s.m + 3.0 && v.events.iter().any(|e| matches!(e, NavEvent::Turn { step, stage: 2, .. } if *step == k as u32))) as usize;
                // Long approach on the expressway: 2 km, 1 km, 400 m.
                let i = s.i as usize;
                if speeds[i - 1] > 22.0 && s.m - r.steps[k - 1].m > 2300.0 {
                    fast += 1;
                    fast_full += [2000.0, 1000.0, 400.0].iter().all(|d| said.iter().any(|c| c.0 == 1 && c.1 <= *d && c.1 > d * 0.6)) as usize;
                }
            }
        }
        err.sort_by(f64::total_cmp);
        let h = secs as f64 / 3600.0;
        println!(
            "car {acc:>2} m: {h:.1} h, wrongly off route {alarms}, {turns} turns, missed {missed}, twice {twice}, too late {late}, not arrived {no_end}, 2 km/1 km/400 m {fast_full} of {fast}, error along route median {:.0} m, 95 % {:.0} m",
            err[err.len() / 2], err[err.len() * 95 / 100]
        );
        assert!(alarms as f64 / h < 0.25 && no_end == 0);
        assert!(missed * 500 < turns && twice == 0 && late * 100 < turns);
        assert!(fast_full * 100 > fast * 95, "{fast_full} of {fast}");
    }
}

/// 1.8 km without GPS at 80 km/h; the exit is 300 m behind the tunnel mouth.
#[test]
fn car_tunnel() {
    let pts = [(0.0, 0.0), (0.0, 3000.0), (500.0, 3000.0)];
    let (mut warned, mut worst, mut blind) = (0, 0.0f64, 0.0f64);
    for seed in FIRST..FIRST + 100 {
        let (r, truth, truth_m) = drive(&pts, &[22.2, 13.9]);
        let mut f = fixes(&truth, 10.0, &mut Rng(seed));
        let (from, to) = (truth_m.iter().position(|m| *m > 900.0).unwrap(), truth_m.iter().position(|m| *m > 2700.0).unwrap());
        // Through JSON there is no NaN: the app sends a place outside the world.
        let (at, acc) = if seed % 2 == 0 { ([f64::NAN; 2], f64::NAN) } else { ([999.0; 2], 0.0) };
        for x in &mut f[from..to] {
            *x = Fix { at, acc, t: x.t, ..Fix::default() };
        }
        let v = run(&mut car(r), &f);
        assert_eq!((count(&v, |e| *e == NavEvent::WeakGps), off(&v), arrived(&v)), (1, 0, 1), "seed {seed}");
        let said = calls(&v, 1);
        warned += said.iter().any(|c| c.0 == 1 && c.1 > 150.0) as usize;
        assert!(said.iter().any(|c| c.0 == 2), "seed {seed}");
        blind = blind.max((from + 15..to).map(|i| (r_m(&v[i]) - truth_m[i]).abs()).fold(0.0, f64::max));
        worst = worst.max((v[to + 5].state.m - truth_m[to + 5]).abs());
    }
    println!("tunnel: advance notice {warned} of 100, in the tunnel off by at most {blind:.0} m, 5 s after the exit {worst:.0} m");
    assert!(warned == 100 && blind < 150.0 && worst < 60.0);
}
/// Displayed progress, even if it is only estimated.
fn r_m(v: &NavView) -> f64 {
    3500.0 - v.left_m
}

#[test]
fn car_pause_and_way_back() {
    let pts = [(0.0, 0.0), (0.0, 2000.0), (0.0, 0.0)];
    let (mut alarms, mut walked, mut worst) = (0, 0.0f64, 0.0f64);
    for seed in FIRST..FIRST + 100 {
        let (r, mut truth, mut truth_m) = drive(&pts, &[22.2, 22.2]);
        let at = truth_m.iter().position(|m| *m > 1000.0).unwrap();
        truth.splice(at..at, stay((6.0, truth[at].1), 600));
        truth_m.splice(at..at, vec![truth_m[at]; 600]);
        let v = run(&mut car(r), &fixes(&truth, 15.0, &mut Rng(seed)));
        alarms += off(&v);
        assert_eq!(arrived(&v), 1, "seed {seed}");
        walked = walked.max((v[v.len() - 1].state.walked_m - 4000.0).abs());
        worst = v.iter().zip(&truth_m).take_while(|(v, _)| !v.state.arrived).map(|(v, m)| (v.state.m - m).abs()).fold(worst, f64::max);
    }
    println!("car, there and back with a 10 min break at 15 m: {alarms} false alarms, distance wrong by at most {walked:.0} of 4000 m, position by at most {worst:.0} m");
    assert!(alarms <= 1 && walked < 400.0 && worst < 150.0);
}

/// Figure eight that crosses itself in the middle.
#[test]
fn crossing_loop() {
    let loop_of = |r: f64| -> Vec<P> {
        (0..=48).map(|i| f64::to_radians(i as f64 * 7.5)).map(|a| (r * a.sin(), r * a.sin() * a.cos())).collect()
    };
    for (profile, speed, size) in [("on foot", 1.35, 250.0), ("car", 13.9, 600.0)] {
        let pts = loop_of(size);
        let (mut alarms, mut worst, mut wrong) = (0, 0.0f64, 0);
        for seed in FIRST..FIRST + 100 {
            let (r, truth, truth_m) = drive(&pts, &vec![speed; pts.len() - 1]);
            let mut nav = if speed > 2.0 { car(r) } else { Nav::new(r, Profile::Foot, None) };
            let v = run(&mut nav, &fixes(&truth, 12.0, &mut Rng(seed)));
            alarms += off(&v);
            assert_eq!(arrived(&v), 1, "{profile} {seed}");
            let e = v.iter().zip(&truth_m).take_while(|(v, _)| !v.state.arrived).map(|(v, m)| (v.state.m - m).abs()).fold(0.0, f64::max);
            worst = worst.max(e);
            wrong += (e > 100.0) as usize;
        }
        println!("figure eight {profile}: {alarms} false alarms, {wrong} of 100 on the wrong branch, off by at most {worst:.0} m");
        assert!(alarms <= 1 && wrong == 0);
    }
}

/// Single GPS jumps must not lengthen the distance walked.
#[test]
fn jumps_are_not_walked() {
    let mut worst = [0.0f64; 2];
    for seed in FIRST..FIRST + 100 {
        let mut rng = Rng(seed);
        let truth = walk(&LINE, 1.35);
        let real = 1200.0;
        let clean = fixes(&truth, 8.0, &mut rng);
        let mut jumpy = clean.clone();
        for i in (60..jumpy.len() - 60).step_by(90) {
            // 40 to 160 m sideways, with reported accuracy bad enough for the fix to pass.
            let far = rng.range(40.0, 160.0);
            jumpy[i].at[1] += far / (111_195.0 * ORIGIN[0].to_radians().cos());
            jumpy[i].acc = far / 3.0;
        }
        for (k, f) in [clean, jumpy].iter().enumerate() {
            let v = run(&mut Nav::new(route(&LINE, 1.35), Profile::Foot, None), f);
            worst[k] = worst[k].max(v[v.len() - 1].state.walked_m - real);
        }
    }
    println!("distance walked (1200 m): at most {:.0} m too much without jumps, {:.0} m with jumps", worst[0], worst[1]);
    assert!(worst[1] < worst[0] + 60.0);
}

/// Seconds from leaving the route to `OffRoute` over seeds, sorted.
fn seconds_to_notice(profile: Profile, speed: f64, planned: &[P], driven: &[P], left_after_m: f64, acc: f64) -> Vec<usize> {
    let mut took = vec![];
    for seed in FIRST..FIRST + 100 {
        let v = run(&mut Nav::new(route(planned, speed), profile, None), &fixes(&walk(driven, speed), acc, &mut Rng(seed)));
        let gone = (left_after_m / speed) as usize;
        let i = v.iter().position(|v| v.off_route).unwrap_or(v.len());
        assert!(i >= gone, "{profile:?} {speed} seed {seed}: off the route {} s before leaving it", gone - i);
        assert!(v[i..].iter().all(|v| v.off_route), "{profile:?} {speed} seed {seed}: flutters");
        took.push(i - gone);
    }
    took.sort();
    took
}

/// Whoever drives on where the route turns has to hear of it at once, not after the next block.
#[test]
fn missed_turns_are_noticed_at_once() {
    let ahead = [(0.0, 0.0), (0.0, 600.0), (600.0, 600.0)];
    let on = [(0.0, 0.0), (0.0, 1500.0)];
    // The motorway goes on, the route takes the exit that leaves at 15°.
    let exit = [(0.0, 0.0), (0.0, 1500.0), (390.0, 2955.0)];
    let past = [(0.0, 0.0), (0.0, 3500.0)];
    let mut late = vec![];
    for (what, profile, speed, planned, driven, left, acc, most) in [
        ("town, 50 km/h", Profile::Car, 13.9, &ahead[..], &on[..], 600.0, 6.0, 5),
        ("town, 30 km/h", Profile::Car, 8.3, &ahead[..], &on[..], 600.0, 6.0, 6),
        ("town, poor GPS", Profile::Car, 13.9, &ahead[..], &on[..], 600.0, 15.0, 6),
        ("motorway exit", Profile::Car, 30.0, &exit[..], &past[..], 1500.0, 6.0, 13),
        ("bicycle", Profile::Bike, 5.0, &ahead[..], &on[..], 600.0, 6.0, 9),
    ] {
        let took = seconds_to_notice(profile, speed, planned, driven, left, acc);
        println!("{what}: noticed after {} s (median), {} s (95 %), {} s (worst)", took[50], took[95], took[99]);
        late.extend((took[95] > most).then_some(what));
    }
    assert!(late.is_empty(), "{late:?}");
}

/// Whoever circles still needs the exit, not the turn after it.
#[test]
fn a_roundabout_stays_the_step_until_its_exit() {
    let ring = (0..=4).map(|i| f64::to_radians(i as f64 * 45.0)).map(|a| (15.0 * a.sin(), 215.0 - 15.0 * a.cos()));
    let pts: Vec<P> = [(0.0, 0.0)].into_iter().chain(ring).chain([(0.0, 600.0), (300.0, 600.0)]).collect();
    let mut r = route(&pts, 7.0);
    let at = |i: usize| pts[..=i].windows(2).map(|w| dist(w[0], w[1])).sum::<f64>();
    let (enter, leave) = (at(1), at(5));
    r.steps.retain(|s| ![2, 3, 4, 5].contains(&s.i));
    (r.steps[1].turn, r.steps[1].exit, r.steps[1].ring_m) = (Turn::Roundabout, 2, (leave - enter) as f32);
    assert_eq!(r.steps.iter().map(|s| s.turn).collect::<Vec<_>>(), [Turn::Depart, Turn::Roundabout, Turn::Right, Turn::Arrive]);
    let mut inside = 0;
    for seed in FIRST..FIRST + 50 {
        let v = run(&mut car(r.clone()), &fixes(&walk(&pts, 7.0), 5.0, &mut Rng(seed)));
        for v in v.iter().filter(|v| v.state.m > 20.0 && !v.state.arrived) {
            let m = v.state.m;
            // The step never goes back by more than the jitter.
            if m < leave - 25.0 { assert_eq!(v.step, 1, "seed {seed} at {m:.0}") }
            if m > leave { assert!(v.step >= 2, "seed {seed} at {m:.0}") }
            if v.step == 1 && m > enter { inside += 1; assert_eq!(v.step_dist_m, 0.0) }
        }
        assert_eq!(calls(&v, 1).iter().filter(|c| c.0 == 2).count(), 1, "seed {seed}");
    }
    assert!(inside > 100, "{inside}");
    // Joined to a way that leads there, the ring became an ordinary turn and is over once taken.
    r.steps[1].turn = Turn::Right;
    for v in run(&mut car(r.clone()), &fixes(&walk(&pts, 7.0), 5.0, &mut Rng(1))).iter().filter(|v| v.state.m > enter && !v.state.arrived) {
        assert!(v.step >= 2, "at {:.0}", v.state.m);
    }
}

/// 1 km by car, `stop` seconds where one ends up, then `on` along the rest.
fn parks(profile: Profile, r: Route, way: &[P], stop: usize, on: &[P], seed: u64) -> Option<usize> {
    let speed = if profile == Profile::Car { 8.0 } else { 1.35 };
    let mut truth = walk(way, speed);
    let there = truth.len();
    truth.extend(stay(way[way.len() - 1], stop));
    if !on.is_empty() {
        truth.extend(walk(on, speed));
    }
    let v = run(&mut Nav::new(r, profile, None), &fixes(&truth, 6.0, &mut Rng(seed)));
    v.iter().position(|v| v.state.arrived).map(|i| i.saturating_sub(there))
}

/// Nobody finds a parking space right at the destination: near it and standing for long is there too.
#[test]
fn a_parked_car_has_arrived() {
    let pts = [(0.0, 0.0), (0.0, 1000.0)];
    let r = || route(&pts, 8.0);
    for seed in FIRST..FIRST + 50 {
        for spot in [&[(0.0, 0.0), (0.0, 860.0)][..], &[(0.0, 0.0), (0.0, 920.0)], &[(0.0, 0.0), (0.0, 950.0), (60.0, 950.0)]] {
            let after = parks(Profile::Car, r(), spot, 600, &[], seed);
            assert!(after.is_some_and(|s| (90..240).contains(&s)), "{spot:?} seed {seed}: {after:?}");
        }
        // Too far away.
        assert_eq!(parks(Profile::Car, r(), &[(0.0, 0.0), (0.0, 800.0)], 600, &[], seed), None, "seed {seed}");
        // A red light 80 m before the destination, then on to it.
        for red in [60, 90] {
            let after = parks(Profile::Car, r(), &[(0.0, 0.0), (0.0, 920.0)], red, &[(0.0, 920.0), (0.0, 1000.0)], seed);
            assert!(after.is_some_and(|s| s > red), "{red} s red, seed {seed}: {after:?}");
        }
        // On foot one sits down on a bench.
        assert_eq!(parks(Profile::Foot, r(), &[(0.0, 0.0), (0.0, 920.0)], 600, &[], seed), None, "seed {seed}");
        // A round trip begins where it ends: waiting there, or at a light on the first or last but one stretch, is not arriving.
        let round = [(0.0, 0.0), (0.0, 130.0), (600.0, 130.0), (600.0, -400.0), (0.0, -400.0), (0.0, 0.0)];
        for stop in [&[(0.0, 0.0), (0.0, 1.0)][..], &round[..2]] {
            assert_eq!(parks(Profile::Car, route(&round, 8.0), stop, 600, &[], seed), None, "{stop:?} seed {seed}");
        }
    }
}

/// Parked beside the route: the app asks for a new one meanwhile, and the time standing goes on.
#[test]
fn a_new_route_does_not_unpark() {
    let r = route(&[(0.0, 0.0), (0.0, 1000.0)], 8.0);
    let spot = (0.0, 900.0);
    let truth = [walk(&[(0.0, 0.0), spot], 8.0), stay(spot, 200)].concat();
    let f = fixes(&truth, 6.0, &mut Rng(1));
    let cut = truth.len() - 120;
    let mut nav = Nav::new(r, Profile::Car, None);
    let s = run(&mut nav, &f[..cut]).pop().unwrap().state;
    assert!(!s.arrived && s.still_since.is_some());
    // As `carried` in the apps does it, on a detour of 350 m.
    let s = NavState { m: 0.0, mark_m: 0.0, peak_m: 0.0, off_since: None, said_step: 0, said_stage: 0, said_poi: 0, ..s };
    let around = route(&[spot, (120.0, 900.0), (120.0, 1000.0), (0.0, 1000.0)], 8.0);
    let v = run(&mut Nav::new(around, Profile::Car, Some(s)), &f[cut..]);
    assert!(v.iter().position(|v| v.state.arrived).is_some_and(|i| i < 60));
}

/// Receivers without a speed: driving slowly is not standing, and a gap in between proves nothing.
#[test]
fn without_a_measured_speed_the_place_tells() {
    let pts = [(0.0, 0.0), (0.0, 1000.0)];
    let plain = |truth: &[P], seed| -> Vec<Fix> { fixes(truth, 5.0, &mut Rng(seed)).into_iter().map(|f| Fix { speed: None, bearing: None, ..f }).collect() };
    for seed in FIRST..FIRST + 50 {
        let truth = [walk(&[pts[0], (0.0, 880.0)], 8.0), stay((0.0, 880.0), 600)].concat();
        assert_eq!(arrived(&run(&mut car(route(&pts, 8.0)), &plain(&truth, seed))), 1, "seed {seed}");
        // In a queue at walking pace over the last 500 m.
        let truth = [walk(&[pts[0], (0.0, 500.0)], 8.0), walk(&[(0.0, 500.0), pts[1]], 1.0)].concat();
        let v = run(&mut car(route(&pts, 8.0)), &plain(&truth, seed));
        let i = v.iter().position(|v| v.state.arrived).unwrap();
        assert!(dist(truth[i], pts[1]) < 60.0, "seed {seed}: arrived {:.0} m before", dist(truth[i], pts[1]));
    }
    let mut truth = [walk(&[pts[0], (0.0, 880.0)], 8.0), stay((0.0, 880.0), 40)].concat();
    let from = truth.len();
    truth.extend(stay((0.0, 880.0), 130));
    let mut f = fixes(&truth, 5.0, &mut Rng(1));
    f.drain(from..from + 80);
    let v = run(&mut car(route(&pts, 8.0)), &f);
    assert_eq!(arrived(&v), 0);
}
