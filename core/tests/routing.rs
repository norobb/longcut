//! Properties of the finished routes on random small towns.

use proptest::prelude::*;
use longcut_core::api::{Avoid, DetoursReq, Err, Fix, Kind, Live, NavEvent, Profile, RoundReq, Route, RouteReq, Taste, Turn, Warn};
use longcut_core::engine::Engine;
use longcut_core::cost::{Ctx, dist};
use longcut_core::format::{Ban, Class, Edge, Graph, Meta, Node, REV, Raw, Surface, access, feat, flag};
use longcut_core::describe::{point_at, running};
use longcut_core::nav::Nav;
use longcut_core::route::Region;
use longcut_core::share::{Trip, decode, encode};

const N: i32 = 9;
const LAT: i32 = 535_500_000;
const LON: i32 = 99_900_000;

/// Street grid with gaps, one-ways, barriers, stairs, turn restrictions and random features.
fn city(bits: &[u32]) -> Raw {
    let mut r = Raw { meta: Meta { id: "test".into(), bbox: [53.5, 9.9, 53.7, 10.1], ..Meta::default() }, ..Raw::default() };
    for y in 0..N {
        for x in 0..N {
            let j = bits[(y * N + x) as usize] as i32;
            r.nodes.push(Node { lat: LAT + y * 12_000 + j % 3000, lon: LON + x * 20_000 + (j / 7) % 5000 });
        }
    }
    let name = r.add_string("Hauptstraße");
    let mut k = 0;
    for y in 0..N {
        for x in 0..N {
            for (dy, dx) in [(0, 1), (1, 0)] {
                if y + dy >= N || x + dx >= N {
                    continue;
                }
                k += 1;
                let b = bits[k % bits.len()].rotate_left(k as u32 % 31);
                let (a, c) = ((y * N + x) as u32, ((y + dy) * N + x + dx) as u32);
                if b % 11 == 0 {
                    continue;
                }

                let len = dist(deg(r.nodes[a as usize]), deg(r.nodes[c as usize]));
                let acc = match b % 9 {
                    0 => access::FOOT,
                    1 => access::FOOT | access::PUSH,
                    2 => 0,
                    _ => access::FOOT | access::BIKE | access::SCOOTER,
                };
                let back = if b % 7 == 0 { acc & access::FOOT } else { acc };
                let car = match (b >> 3) % 12 {
                    0 => 0,
                    1 => access::CAR_DEST,
                    _ => access::CAR,
                };
                let (acc, back) = (acc | car, back | if (b >> 7) % 6 == 0 { 0 } else { car });
                let mut f = [0; feat::COUNT];
                for (i, v) in f.iter_mut().enumerate() {
                    *v = b.rotate_left(i as u32 * 3) as u8;
                }
                r.edges.push(Edge {
                    a,
                    b: c,
                    len_dm: (len * 10.0) as u32,
                    geom: r.geom.len() as u32,
                    name: if b % 3 == 0 { name } else { 0 },
                    up_dm: (b % 40) as u16,
                    down_dm: (b / 40 % 40) as u16,
                    class: if b % 13 == 0 { Class::Steps } else { Class::Residential } as u8,
                    access: acc | back << access::BACK,
                    speed: [30 + (b % 70) as u8; 2],
                    sac: if b % 17 == 0 { 4 } else { 0 },
                    flags: if b % 13 == 0 { flag::STEPS } else { 0 } | if b % 5 == 0 { flag::DANGER_FOOT } else { 0 } | if b % 2 == 0 { flag::LIT } else { 0 },
                    beauty: (b >> 8) as u8,
                    f,
                    ..Edge::default()
                });
            }
        }
    }
    r.link();
    for n in 0..r.nodes.len() {
        let leaving = &r.halves[r.first[n] as usize..r.first[n + 1] as usize];
        for x in leaving {
            for y in leaving {
                if x != y && (x.edge.wrapping_mul(2_654_435_761) ^ y.edge ^ bits[n % bits.len()]) % 7 == 0 {
                    r.bans.push(Ban { from: x.edge ^ REV, via: n as u32, to: y.edge });
                }
            }
        }
    }
    r.bans.sort_unstable_by_key(|b| (b.from, b.to));
    r
}

fn deg(n: Node) -> [f64; 2] {
    [n.lat as f64 * 1e-7, n.lon as f64 * 1e-7]
}

/// Half-edge the line piece p→q lies on. In the grid it is unambiguous.
fn under(g: &Graph, p: [f64; 2], q: [f64; 2]) -> Option<u32> {
    g.edges().iter().enumerate().find_map(|(i, _)| {
        let l = g.line(i as u32, false);
        let (a, b) = (deg(l[0]), deg(l[l.len() - 1]));
        let on = |x| longcut_core::route::project(x, a, b).1 < 0.3;
        let forward = (q[0] - p[0]) * (b[0] - a[0]) + (q[1] - p[1]) * (b[1] - a[1]) > 0.0;
        (on(p) && on(q)).then_some(i as u32 | if forward { 0 } else { REV })
    })
}

/// Half-edges of the route in order.
fn halves(g: &Graph, line: &[[f64; 2]]) -> Vec<u32> {
    let mut out: Vec<u32> = line.windows(2).filter(|w| dist(w[0], w[1]) > 0.5).filter_map(|w| under(g, w[0], w[1])).collect();
    out.dedup();
    out
}

/// No forbidden turn, no U-turn except at the end of a dead end, destination-only ways only at the ends.
fn car_rules(g: &Graph, line: &[[f64; 2]]) -> Result<(), String> {
    let path = halves(g, line);
    let edge = |h: u32| &g.edges()[(h & !REV) as usize];
    for w in path.windows(2) {
        if g.banned(w[0], w[1]) {
            return Err(format!("forbidden turn {w:?}"));
        }
        if w[1] == w[0] ^ REV {
            let e = edge(w[0]);
            let via = if w[0] & REV != 0 { e.a } else { e.b };
            let other = g.out(via).iter().any(|x| x.edge != w[1] && edge(x.edge).sac <= 2 && edge(x.edge).access(x.edge & REV != 0) & access::CAR != 0);
            if other {
                return Err(format!("U-turn in the middle of the network {w:?}"));
            }
        }
    }
    let only = |h: &u32| edge(*h).access(*h & REV != 0) & access::CAR == 0;
    let head = path.iter().position(|h| !only(h)).unwrap_or(path.len());
    let tail = path.iter().rposition(|h| !only(h)).map_or(path.len(), |i| i + 1);
    // Between the first and last unrestricted piece at most destination-only ways that belong to one end.
    let ends: Vec<u32> = path[..head].iter().chain(&path[tail.max(head)..]).chain(path.first()).chain(path.last()).map(|h| h & !REV).collect();
    // Unrestricted roads outside the largest network belong to the destination-only area behind them.
    let free = |j: u32| (edge(j).access(false) | edge(j).access(true)) & access::CAR != 0;
    // Largest network in which you can freely get there and back.
    let reach = |from: u32, back: bool| {
        let mut net = vec![from];
        let mut k = 0;
        while k < net.len() {
            for x in g.out(net[k]) {
                let h = if back { x.edge ^ REV } else { x.edge };
                if edge(h).access(h & REV != 0) & access::CAR != 0 && !net.contains(&x.to) {
                    net.push(x.to);
                }
            }
            k += 1;
        }
        net
    };
    let nodes = (0..g.nodes().len() as u32).map(|n| {
        let back = reach(n, true);
        reach(n, false).into_iter().filter(|m| back.contains(m)).collect::<Vec<_>>()
    });
    let big = nodes.max_by_key(Vec::len).unwrap_or_default();
    let main: Vec<u32> = (0..g.edges().len() as u32).filter(|&j| free(j) && big.contains(&edge(j).a) && big.contains(&edge(j).b)).collect();
    let near = |h: u32| {
        let mut seen = vec![h & !REV];
        let mut i = 0;
        while i < seen.len() {
            let e = &g.edges()[seen[i] as usize];
            for x in g.out(e.a).iter().chain(g.out(e.b)) {
                let j = x.edge & !REV;
                let f = &g.edges()[j as usize];
                if (f.access(false) | f.access(true)) & access::CARS != 0 && !main.contains(&j) && !seen.contains(&j) {
                    seen.push(j);
                }
            }
            i += 1;
        }
        ends.iter().any(|e| seen.contains(e))
    };
    match path.iter().find(|h| only(h) && !near(**h)) {
        Some(h) => Err(format!("destination-only way {h} in the middle of the route")),
        None => Ok(()),
    }
}

fn spot() -> impl Strategy<Value = [f64; 2]> {
    (0.0..1.0f64, 0.0..1.0f64).prop_map(|(y, x)| [53.55 + y * 0.0096, 9.99 + x * 0.016])
}

/// Checks a route against the graph: every point lies on an edge allowed for the profile.
/// Riding only where riding is allowed; pushing only where pushing (for the scooter also walking) is allowed.
fn on_allowed(g: &Graph, p: Profile, route: &Route) -> bool {
    route.line.windows(2).enumerate().filter(|(_, w)| dist(w[0], w[1]) > 0.5).all(|(k, w)| {
        let push = route.segs.iter().take_while(|s| s.i as usize <= k).last().is_some_and(|s| s.push);
        let mid = [(w[0][0] + w[1][0]) / 2.0, (w[0][1] + w[1][1]) / 2.0];
        g.edges().iter().enumerate().any(|(i, e)| {
            let l = g.line(i as u32, false);
            let d = |n: Node| [n.lat as f64 * 1e-7, n.lon as f64 * 1e-7];
            let (a, b) = (d(l[0]), d(l[1]));
            let near = longcut_core::route::project(mid, a, b).1 < 0.3;
            let forward = (w[1][0] - w[0][0]) * (b[0] - a[0]) + (w[1][1] - w[0][1]) * (b[1] - a[1]) > 0.0;
            let bits = e.access(!forward);
            near && e.sac <= 2
                && match p {
                    Profile::Foot => !push && bits & access::FOOT != 0,
                    Profile::Bike => bits & if push { access::PUSH } else { access::BIKE } != 0,
                    Profile::Scooter => bits & if push { access::PUSH | access::FOOT } else { access::SCOOTER } != 0,
                    Profile::Car => !push && bits & access::CARS != 0,
                }
        })
    })
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(400))]

    #[test]
    fn routes_are_legal_and_in_budget(
        bits in prop::collection::vec(any::<u32>(), 200),
        from in spot(), to in spot(),
        prof in prop_oneof![Just(Profile::Foot), Just(Profile::Bike), Just(Profile::Scooter), Just(Profile::Car)],
        time in 1_780_000_000i64..1_810_000_000,
        taste in prop::array::uniform12(-1f32..1.0),
        max_s in prop::option::of(100f64..4000.0),
    ) {
        let r = Region::new(Graph::from_raw(&city(&bits)), 1_000_000);
        let req = RouteReq { from, to, profile: prof, time, taste: Taste(taste), max_s, ..RouteReq::default() };
        let out = match r.route(&req) {
            Ok(o) => o,
            Err(e) => {
                prop_assert!(matches!(e, Err::NoRoute | Err::TooClose | Err::NoWayStart | Err::NoWayEnd), "{e:?}");
                return Ok(());
            }
        };
        prop_assert!(!out.routes.is_empty());
        let direct = r.route(&RouteReq { only: Some(Kind::Direct), ..req.clone() }).unwrap().routes.remove(0);
        for x in &out.routes {
            prop_assert!(on_allowed(&r.g, prof, x), "{:?} uses a closed way", x.kind);
            if prof == Profile::Car {
                prop_assert_eq!(car_rules(&r.g, &x.line), Ok(()), "{:?}", x.kind);
            }
            let cap = match max_s {
                Some(m) if m >= direct.dur_s => m,
                _ => direct.dur_s * 1.6 + 900.0,
            };
            prop_assert!(x.kind == Kind::Direct || x.dur_s <= cap + 1.0, "{} > {cap}", x.dur_s);
            // Length matches the line, sections and steps are ordered.
            let len: f64 = x.line.windows(2).map(|w| dist(w[0], w[1])).sum();
            prop_assert!((len - x.len_m).abs() < 2.0 + 0.01 * len, "{len} instead of {}", x.len_m);
            prop_assert_eq!(x.segs[0].i, 0);
            prop_assert!(x.segs.windows(2).all(|s| s[0].i <= s[1].i));
            prop_assert!((x.segs.iter().map(|s| s.dur_s as f64).sum::<f64>() - x.dur_s).abs() < 1.0);
            prop_assert_eq!(x.steps[0].turn, Turn::Depart);
            prop_assert_eq!(x.steps.last().unwrap().turn, Turn::Arrive);
            prop_assert!(x.steps.windows(2).all(|s| s[0].m <= s[1].m && s[0].i <= s[1].i));
            prop_assert!((0.0..=100.0).contains(&x.beauty));
        }
    }

    #[test]
    fn rounds_come_home(
        bits in prop::collection::vec(any::<u32>(), 200), from in spot(), dur in 600f64..2400.0, seed in 0u32..5,
        profile in prop_oneof![Just(Profile::Foot), Just(Profile::Car), Just(Profile::Scooter)],
    ) {
        let r = Region::new(Graph::from_raw(&city(&bits)), 1_000_000);
        // By car the grid is crossed in a few minutes.
        let dur = if profile == Profile::Car { dur / 4.0 } else { dur }.max(300.0);
        let req = RoundReq { from, profile, dur_s: dur, seed, time: 1_782_040_000, ..RoundReq::default() };
        if let Ok(out) = r.round(&req) {
            for x in out.routes {
                prop_assert!((x.dur_s - dur).abs() <= 0.21 * dur, "{} instead of {dur}", x.dur_s);
                prop_assert!(dist(x.line[0], *x.line.last().unwrap()) < 1.0);
                prop_assert!(on_allowed(&r.g, profile, &x));
                if profile == Profile::Car {
                    prop_assert_eq!(car_rules(&r.g, &x.line), Ok(()));
                }
            }
        }
    }
}

/// Guards against the tests above only ever seeing failures.
#[test]
fn most_requests_find_a_way() {
    for (profile, round_s, want) in [(Profile::Foot, 1500.0, (70, 30, 50)), (Profile::Car, 400.0, (40, 15, 40))] {
        let (mut routes, mut kinds, mut rounds) = (0, 0, 0);
        for s in 0..100u32 {
            let bits: Vec<u32> = (0..200u32).map(|i| (s * 1000 + i).wrapping_mul(2_654_435_761).rotate_left(i % 13)).collect();
            let r = Region::new(Graph::from_raw(&city(&bits)), 1_000_000);
            let req = RouteReq { from: [53.5502, 9.9902], to: [53.5590, 10.0050], profile, time: 1_782_040_000, ..RouteReq::default() };
            if let Ok(o) = r.route(&req) {
                routes += 1;
                kinds += usize::from(o.routes.len() > 1);
            }
            rounds += usize::from(r.round(&RoundReq { from: [53.5545, 9.997], profile, dur_s: round_s, time: 1_782_040_000, ..RoundReq::default() }).is_ok());
        }
        println!("{profile:?}: {routes} routes, {kinds} with a choice, {rounds} round trips of 100");
        assert!(routes > want.0 && kinds > want.1 && rounds > want.2, "{profile:?}: {routes} {kinds} {rounds}");
    }
}

/// The touchstone from the brief: start and destination lie on one road, two cross streets lead to the promenade.
/// The smallest sum would stay on the road; "most scenic" has to go to the sea.
#[test]
fn scenic_goes_to_the_sea() {
    let at = |y: i32, x: i32| Node { lat: 388_400_000 + y * 18_000, lon: 1_100_000 + x * 23_000 };
    let mut r = Raw { nodes: (0..2).flat_map(|y| (0..4).map(move |x| at(y, x))).collect(), ..Raw::default() };
    let mut way = |a: u32, b: u32, beauty: u8, sea: u8, quiet: u8| {
        let mut f = [0; feat::COUNT];
        (f[feat::SEA], f[feat::QUIET]) = (sea, quiet);
        let m = dist(deg(r.nodes[a as usize]), deg(r.nodes[b as usize]));
        r.edges.push(Edge { a, b, len_dm: (m * 10.0) as u32, access: 0xff, beauty, f, flags: flag::LIT, ..Edge::default() });
    };
    for x in 0..3 {
        way(x, x + 1, 110, 0, 60);
        way(x + 4, x + 5, 200, 220, 230);
    }
    way(0, 4, 130, 40, 200);
    way(3, 7, 130, 40, 200);
    r.edges.push(Edge::default());
    r.meta.bbox = [38.83, 0.10, 38.86, 0.13];
    r.link();
    let region = Region::new(Graph::from_raw(&r), 1000);
    let req = RouteReq { from: deg(at(0, 0)), to: deg(at(0, 3)), time: 1_782_040_000, ..RouteReq::default() };
    let out = region.route(&req).unwrap().routes;
    assert!(out[0].why.iter().any(|w| w.k == "sea" && w.m > 500.0), "{:?}", out[0].why);
    let direct = out.last().unwrap();
    assert!(out[0].dur_s > direct.dur_s && out[0].beauty > direct.beauty + 20.0);
}

/// A kilometre at night in pieces of 100 m, each with its flags: what is said about light, and how sure it is.
#[test]
fn light_without_a_tag_is_an_estimate() {
    const YES: u32 = flag::LIT | flag::LIT_KNOWN;
    const NO: u32 = flag::LIT_KNOWN;
    let says = |flags: &[(usize, u32)], profile| {
        let mut r = Raw { meta: Meta { id: "test".into(), bbox: [53.5, 9.9, 53.7, 10.1], ..Meta::default() }, ..Raw::default() };
        r.nodes = (0..=10).map(|i| deg_node(at(i as f64 * 100.0, 0.0))).collect();
        for (a, flags) in flags.iter().flat_map(|&(n, f)| std::iter::repeat_n(f, n)).enumerate() {
            let a = a as u32;
            r.edges.push(Edge { a, b: a + 1, len_dm: 1000, class: Class::Residential as u8, access: ALL | ALL << access::BACK, speed: [30; 2], flags, ..Edge::default() });
        }
        r.link();
        let req = RouteReq { from: at(0.0, 0.0), to: at(1000.0, 0.0), profile, time: 1_782_000_000, only: Some(Kind::Direct), ..RouteReq::default() };
        let x = Region::new(Graph::from_raw(&r), 10_000).route(&req).unwrap().routes.remove(0);
        let lit = x.why.iter().find(|w| w.k.starts_with("lit")).map(|w| (w.k.clone(), (w.m / 100.0).round() as u32));
        (lit, x.warn.into_iter().find(|w| matches!(w, Warn::Dark | Warn::DarkEstimated)))
    };
    let lit = |m| Some(("lit".to_string(), m));
    let guess = |m| Some(("lit_estimated".to_string(), m));
    for (flags, want) in [
        (vec![(10, YES)], (lit(10), None)),
        (vec![(10, NO)], (None, Some(Warn::Dark))),
        (vec![(5, YES), (5, NO)], (lit(5), Some(Warn::Dark))),
        (vec![(10, flag::LIT)], (guess(10), None)),
        (vec![(10, 0)], (None, Some(Warn::DarkEstimated))),
        (vec![(5, flag::LIT), (5, NO)], (guess(5), Some(Warn::Dark))),
        (vec![(5, YES), (5, 0)], (lit(5), Some(Warn::DarkEstimated))),
        // A tenth guessed does not carry the statement; two hundred metres tagged as dark do.
        (vec![(9, YES), (1, flag::LIT)], (lit(10), None)),
        (vec![(8, YES), (2, flag::LIT)], (guess(10), None)),
        (vec![(2, NO), (8, 0)], (None, Some(Warn::Dark))),
        (vec![(1, NO), (9, 0)], (None, Some(Warn::DarkEstimated))),
    ] {
        assert_eq!(says(&flags, Profile::Foot), want, "{flags:?}");
        assert_eq!(says(&flags, Profile::Car), (None, None), "{flags:?}");
    }
}

/// Nodes in meters (x to the east, y to the north) and ways between them: (a, b, forth, back, flags).
fn town(nodes: &[(f64, f64)], ways: &[(u32, u32, u16, u16, u32)]) -> Region {
    Region::new(Graph::from_raw(&plan(nodes, ways)), 10_000)
}
fn plan(nodes: &[(f64, f64)], ways: &[(u32, u32, u16, u16, u32)]) -> Raw {
    let mut r = Raw { meta: Meta { id: "test".into(), bbox: [53.5, 9.9, 53.7, 10.1], ..Meta::default() }, ..Raw::default() };
    r.nodes = nodes.iter().map(|&(x, y)| deg_node(at(x, y))).collect();
    for &(a, b, there, back, flags) in ways {
        let len_dm = (dist(deg(r.nodes[a as usize]), deg(r.nodes[b as usize])) * 10.0) as u32;
        r.edges.push(Edge { a, b, len_dm, class: Class::Residential as u8, access: there | back << access::BACK, speed: [30; 2], flags: flags | flag::LIT, ..Edge::default() });
    }
    r.link();
    r
}
fn at(x: f64, y: f64) -> [f64; 2] {
    [53.55 + y / 111_195.0, 9.99 + x / (111_195.0 * 53.55f64.to_radians().cos())]
}
fn deg_node(p: [f64; 2]) -> Node {
    Node { lat: (p[0] * 1e7).round() as i32, lon: (p[1] * 1e7).round() as i32 }
}
const ALL: u16 = access::FOOT | access::BIKE | access::SCOOTER | access::CAR;

fn direct(r: &Region, profile: Profile, from: [f64; 2], to: [f64; 2], via: &[[f64; 2]]) -> Result<(Route, Vec<u32>), Err> {
    let req = RouteReq { from, to, via: via.to_vec(), profile, time: 1_782_040_000, only: Some(Kind::Direct), ..RouteReq::default() };
    r.route(&req).map(|mut o| (o.routes.remove(0), o.skipped_via))
}
/// `avoid` costs, it does not forbid: taken around when there is a way, however long, and used when there is none.
#[test]
fn avoided_ways_only_without_an_alternative() {
    // The last number: how far north the way around leads. On foot it is longer than the usual search area reaches.
    let cases = [
        (Avoid::Toll, Profile::Car, Class::Residential, Surface::Paved, flag::TOLL, 600.0),
        (Avoid::Motorway, Profile::Car, Class::Motorway, Surface::Paved, 0, 600.0),
        (Avoid::Ferry, Profile::Foot, Class::Ferry, Surface::Paved, flag::FERRY, 2500.0),
        (Avoid::Unpaved, Profile::Foot, Class::Residential, Surface::Gravel, 0, 1200.0),
        (Avoid::Stairs, Profile::Foot, Class::Steps, Surface::Paved, flag::STEPS, 1200.0),
    ];
    for (avoid, profile, class, surface, flags, north) in cases {
        for way_round in [true, false] {
            // Straight across on the avoided way, or around it.
            // Start and destination lie on stubs, a car never sets off on the motorway itself.
            let points = [(0.0, 0.0), (400.0, 0.0), (0.0, north), (400.0, north), (-100.0, 0.0), (500.0, 0.0)];
            let mut raw = Raw { meta: Meta { id: "test".into(), bbox: [53.5, 9.9, 53.7, 10.1], ..Meta::default() }, ..Raw::default() };
            raw.nodes = points.iter().map(|&(x, y)| deg_node(at(x, y))).collect();
            let mut way = |a: u32, b: u32, class: Class, surface: Surface, flags: u32| {
                let len_dm = (dist(deg(raw.nodes[a as usize]), deg(raw.nodes[b as usize])) * 10.0) as u32;
                raw.edges.push(Edge { a, b, len_dm, class: class as u8, surface: surface as u8, access: ALL | ALL << access::BACK, speed: [30; 2], flags: flags | flag::LIT, ..Edge::default() });
            };
            way(0, 1, class, surface, flags);
            way(4, 0, Class::Residential, Surface::Paved, 0);
            way(1, 5, Class::Residential, Surface::Paved, 0);
            if way_round {
                for (a, b) in [(0, 2), (2, 3), (3, 1)] {
                    way(a, b, Class::Residential, Surface::Paved, 0);
                }
            }
            raw.link();
            let region = Region::new(Graph::from_raw(&raw), 10_000);
            let req = RouteReq { from: at(-90.0, 0.0), to: at(490.0, 0.0), profile, time: 1_782_040_000, only: Some(Kind::Direct), ..RouteReq::default() };
            let len = |avoid: Vec<Avoid>| region.route(&RouteReq { avoid, ..req.clone() }).unwrap().routes[0].len_m;
            assert!(len(vec![]) < 700.0, "{avoid:?}");
            let got = len(vec![avoid]);
            assert_eq!(got > 2.0 * north, way_round, "{avoid:?}: {got} m");
        }
    }
    let req: RouteReq = serde_json::from_str(r#"{"avoid":["toll","motorway","ferry","unpaved","stairs"]}"#).unwrap();
    assert_eq!(req.avoid.len(), 5);
}

fn turns(x: &Route) -> Vec<Turn> {
    x.steps.iter().map(|s| s.turn).collect()
}

/// Where riding is forbidden the scooter is pushed, with the same warnings as on foot. Where walking is forbidden, not at all.
#[test]
fn scooter_is_pushed_only_where_walking_is_allowed() {
    let nodes = [(0.0, 0.0), (200.0, 0.0), (400.0, 0.0), (600.0, 0.0)];
    let r = town(&nodes, &[(0, 1, ALL, ALL, 0), (1, 2, access::FOOT, access::FOOT, flag::DANGER_FOOT), (2, 3, ALL, ALL, 0)]);
    let (x, _) = direct(&r, Profile::Scooter, at(0.0, 0.0), at(600.0, 0.0), &[]).unwrap();
    assert!(x.warn.contains(&Warn::Push) && x.warn.contains(&Warn::Danger), "{:?}", x.warn);
    let pushed: f32 = x.segs.iter().filter(|s| s.push).map(|s| s.len_m).sum();
    assert!((pushed - 200.0).abs() < 2.0, "{pushed}");
    assert!(turns(&x).contains(&Turn::Push) && turns(&x).contains(&Turn::Ride), "{:?}", turns(&x));
    assert!(on_allowed(&r.g, Profile::Scooter, &x));
    // The bike stays as it was: without `PUSH` there is no way through.
    assert_eq!(direct(&r, Profile::Bike, at(0.0, 0.0), at(600.0, 0.0), &[]).unwrap_err(), Err::NoRoute);
    // Neither riding nor walking: no way.
    let r = town(&nodes, &[(0, 1, ALL, ALL, 0), (1, 2, access::CAR | access::BIKE, access::CAR | access::BIKE, 0), (2, 3, ALL, ALL, 0)]);
    assert_eq!(direct(&r, Profile::Scooter, at(0.0, 0.0), at(600.0, 0.0), &[]).unwrap_err(), Err::NoRoute);
}

/// A rideable detour beats a long stretch of pushing, even if it is several times as far.
#[test]
fn scooter_prefers_riding_around() {
    let nodes = [(0.0, 0.0), (200.0, 0.0), (0.0, 200.0), (200.0, 200.0)];
    let r = town(&nodes, &[(0, 1, access::FOOT, access::FOOT, 0), (0, 2, ALL, ALL, 0), (2, 3, ALL, ALL, 0), (3, 1, ALL, ALL, 0)]);
    let (from, to) = (at(0.0, 20.0), at(200.0, 20.0));
    let (x, _) = direct(&r, Profile::Scooter, from, to, &[]).unwrap();
    assert!(x.len_m > 500.0 && x.segs.iter().all(|s| !s.push), "{} {:?}", x.len_m, x.segs);
    assert!(direct(&r, Profile::Foot, from, to, &[]).unwrap().0.len_m < 250.0);
}

/// The quickest way by scooter is never slower than walking: else one would leave it behind.
#[test]
fn scooter_is_not_slower_than_walking() {
    // 200 m where riding is forbidden, or 900 m around.
    let nodes = [(0.0, 0.0), (200.0, 0.0), (0.0, 350.0), (200.0, 350.0)];
    let r = town(&nodes, &[(0, 1, access::FOOT, access::FOOT, 0), (0, 2, ALL, ALL, 0), (2, 3, ALL, ALL, 0), (3, 1, ALL, ALL, 0)]);
    let (from, to) = (at(0.0, 0.0), at(200.0, 0.0));
    let scooter = direct(&r, Profile::Scooter, from, to, &[]).unwrap().0;
    let walk = direct(&r, Profile::Foot, from, to, &[]).unwrap().0;
    assert!(scooter.dur_s <= walk.dur_s + 1.0, "{} s, walking {} s", scooter.dur_s, walk.dur_s);
}

/// Main road A–B–C, at B a dead-end street to the north.
fn stub() -> Region {
    town(&[(0.0, 0.0), (200.0, 0.0), (400.0, 0.0), (200.0, 200.0)], &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (1, 3, ALL, ALL, 0)])
}

#[test]
fn via_is_one_continuous_route() {
    let r = stub();
    for profile in [Profile::Foot, Profile::Bike, Profile::Scooter, Profile::Car] {
        // There and back in the dead-end street, turning around in the middle of the edge.
        let (x, skipped) = direct(&r, profile, at(0.0, 0.0), at(400.0, 0.0), &[at(200.0, 100.0)]).unwrap();
        assert!(skipped.is_empty());
        assert!((x.len_m - 600.0).abs() < 3.0, "{profile:?}: {}", x.len_m);
        assert_eq!(turns(&x), [Turn::Depart, Turn::Left, Turn::UTurn, Turn::Left, Turn::Arrive], "{profile:?}");
        assert!(x.line.iter().any(|&p| dist(p, at(200.0, 100.0)) < 1.0));
        // A via point on the way changes nothing.
        let plain = direct(&r, profile, at(0.0, 0.0), at(400.0, 0.0), &[]).unwrap().0;
        let (through, _) = direct(&r, profile, at(0.0, 0.0), at(400.0, 0.0), &[at(100.0, 0.0)]).unwrap();
        assert_eq!(turns(&through), turns(&plain), "{profile:?}");
        assert!((through.dur_s - plain.dur_s).abs() < 0.1 && (through.len_m - plain.len_m).abs() < 1.0);
    }
}

#[test]
fn round_trip_over_vias_in_order() {
    let r = stub();
    let (home, north, east) = (at(0.0, 0.0), at(200.0, 200.0), at(400.0, 0.0));
    assert_eq!(direct(&r, Profile::Foot, home, home, &[]).unwrap_err(), Err::TooClose);
    // Duplicate via points and one at the start do no harm either.
    let (x, skipped) = direct(&r, Profile::Foot, home, home, &[home, north, north, east]).unwrap();
    assert!(skipped.is_empty());
    assert!((x.len_m - 1200.0).abs() < 5.0, "{}", x.len_m);
    let first = |p| x.line.iter().position(|&q| dist(p, q) < 1.0).unwrap();
    assert!(first(north) < first(east));
    assert!(dist(x.line[0], *x.line.last().unwrap()) < 1.0);
    assert_eq!(x.steps.iter().filter(|s| matches!(s.turn, Turn::Depart | Turn::Arrive)).count(), 2);
}

/// Four arms, driven into from the south: right, straight on and left, also with a side street just before the ring.
#[test]
fn a_roundabout_knows_its_exit_and_the_way_around() {
    let ring = (0..8).map(|i| f64::to_radians(i as f64 * 45.0)).map(|a| (12.0 * a.sin(), -12.0 * a.cos()));
    for side in [None, Some(5.0), Some(15.0), Some(40.0)] {
        // 0..8 ring from the south counterclockwise, 8..12 ends of the arms, 12 and 13 the side street.
        let before = -12.0 - side.unwrap_or(60.0);
        let nodes: Vec<_> = ring.clone().chain([(0.0, -212.0), (212.0, 0.0), (0.0, 212.0), (-212.0, 0.0), (0.0, before), (100.0, before)]).collect();
        let mut ways: Vec<_> = (0..8).map(|i| (i, (i + 1) % 8, ALL, 0, flag::ROUNDABOUT)).collect();
        ways.extend([(8, 12, ALL, ALL, 0), (12, 0, ALL, ALL, 0), (2, 9, ALL, ALL, 0), (4, 10, ALL, ALL, 0), (6, 11, ALL, ALL, 0)]);
        ways.extend(side.map(|_| (12, 13, ALL, ALL, 0)));
        let r = town(&nodes, &ways);
        for (exit, to, angle) in [(1, at(200.0, 0.0), 90), (2, at(0.0, 200.0), 180), (3, at(-200.0, 0.0), 270)] {
            let (x, _) = direct(&r, Profile::Car, at(0.0, -200.0), to, &[]).unwrap();
            assert_eq!(turns(&x), [Turn::Depart, Turn::Roundabout, Turn::Arrive], "{side:?} {exit}");
            let s = &x.steps[1];
            assert_eq!((s.exit, s.angle), (exit, angle), "{side:?}");
            // An eighth of the octagon is 9.18 m.
            assert!((s.ring_m - 18.37 * f32::from(exit)).abs() < 0.5, "{side:?} {exit}: {} m", s.ring_m);
        }
    }
}

/// A turn right before or behind the ring, or a second ring, does not bend the way around it.
#[test]
fn a_roundabout_ignores_what_is_close_by() {
    let ring = |y: f64| (0..8).map(|i| f64::to_radians(i as f64 * 45.0)).map(move |a| (12.0 * a.sin(), y - 12.0 * a.cos()));
    let circle = |from: u32| (0..8).map(move |i| (from + i, from + (i + 1) % 8, ALL, 0, flag::ROUNDABOUT));
    let rings = |x: &Route| x.steps.iter().filter(|s| s.turn == Turn::Roundabout).map(|s| (s.exit, s.angle)).collect::<Vec<_>>();
    for gap in [5.0, 10.0] {
        // The ring with four arms; the side street joins the one in the south, `gap` before the ring.
        let nodes: Vec<_> = ring(0.0).chain([(0.0, -212.0), (212.0, 0.0), (0.0, 212.0), (-212.0, 0.0), (0.0, -12.0 - gap), (200.0, -12.0 - gap), (-200.0, -12.0 - gap)]).collect();
        let mut ways: Vec<_> = circle(0).collect();
        ways.extend([(8, 12, ALL, ALL, 0), (12, 0, ALL, ALL, 0), (2, 9, ALL, ALL, 0), (4, 10, ALL, ALL, 0), (6, 11, ALL, ALL, 0), (12, 13, ALL, ALL, 0), (12, 14, ALL, ALL, 0)]);
        let r = town(&nodes, &ways);
        for side in [-190.0, 190.0] {
            let street = at(side, -12.0 - gap);
            for (exit, to, angle) in [(1, at(200.0, 0.0), 90), (2, at(0.0, 200.0), 180), (3, at(-200.0, 0.0), 270)] {
                let (x, _) = direct(&r, Profile::Car, street, to, &[]).unwrap();
                assert_eq!(rings(&x), [(exit, angle)], "from {side}, {gap} m before");
            }
            // The other way round: out of the ring to the south and at once into the side street.
            let (x, _) = direct(&r, Profile::Car, at(0.0, 200.0), street, &[]).unwrap();
            assert_eq!(rings(&x), [(2, 180)], "to {side}, {gap} m behind");
        }
    }
    // Two rings, 6 m apart: straight through both.
    let nodes: Vec<_> = ring(0.0).chain(ring(30.0)).chain([(0.0, -212.0), (0.0, 242.0)]).collect();
    let ways: Vec<_> = circle(0).chain(circle(8)).chain([(16, 0, ALL, ALL, 0), (4, 8, ALL, ALL, 0), (12, 17, ALL, ALL, 0)]).collect();
    let (x, _) = direct(&town(&nodes, &ways), Profile::Car, at(0.0, -200.0), at(0.0, 230.0), &[]).unwrap();
    assert_eq!(rings(&x).iter().map(|s| s.1).collect::<Vec<_>>(), [180, 180]);
}

/// Entry and exit as lanes of their own that bend away from the road, as at most rings outside of towns.
/// `side` −1: the same ring mirrored, for left-hand traffic.
fn flared(side: f64) -> Region {
    // Per arm, counterclockwise from the south: exit from the ring, entry, where the lanes meet, the lane out, the lane in, the far end.
    let arm = |k: u32| [(20.0, -20.0), (20.0, 20.0), (60.0, 0.0), (24.0, -2.0), (24.0, 2.0), (300.0, 0.0)]
        .map(|(m, a): (f64, f64)| (m, (a + 90.0 * f64::from(k)).to_radians())).map(|(m, a)| (side * m * a.sin(), -m * a.cos()));
    let nodes: Vec<_> = (0..4).flat_map(arm).collect();
    let ways: Vec<_> = (0..4).flat_map(|k| {
        let n = 6 * k;
        [(n, n + 1, flag::ROUNDABOUT), (n + 1, (n + 6) % 24, flag::ROUNDABOUT), (n, n + 3, 0), (n + 3, n + 2, 0), (n + 2, n + 4, 0), (n + 4, n + 1, 0)]
            .map(|(a, b, f)| (a, b, ALL, 0, f)).into_iter().chain([(n + 2, n + 5, ALL, ALL, 0)])
    }).collect();
    town(&nodes, &ways)
}

#[test]
fn a_flared_roundabout_points_along_its_roads() {
    for (side, to) in [(1.0, [(1, 290.0, 0.0, 90), (2, 0.0, 290.0, 180), (3, -290.0, 0.0, 270)]), (-1.0, [(1, -290.0, 0.0, 270), (2, 0.0, 290.0, 180), (3, 290.0, 0.0, 90)])] {
        for (exit, x, y, angle) in to {
            let (x, _) = direct(&flared(side), Profile::Car, at(0.0, -290.0), at(x, y), &[]).unwrap();
            let s = x.steps.iter().find(|s| s.turn == Turn::Roundabout).unwrap();
            assert!(s.exit == exit && s.angle.abs_diff(angle) <= 15, "{side}: exit {} {}°, not {exit} {angle}°", s.exit, s.angle);
        }
    }
}

/// The main road runs straight through the ring: the arm in the west lies across from where one enters it.
#[test]
fn a_ring_with_a_road_through_it_knows_left_from_right() {
    let ring = (0..8).map(|i| f64::to_radians(f64::from(i) * 45.0)).map(|a| (20.0 * a.sin(), -20.0 * a.cos()));
    let nodes: Vec<_> = ring.chain([(0.0, -200.0), (200.0, 0.0), (0.0, 200.0), (-200.0, 0.0)]).collect();
    let mut ways: Vec<_> = (0..8).map(|i| (i, (i + 1) % 8, ALL, 0, flag::ROUNDABOUT)).collect();
    ways.extend([(0, 8, ALL, ALL, 0), (2, 9, ALL, ALL, 0), (4, 10, ALL, ALL, 0), (6, 11, ALL, ALL, 0), (6, 2, ALL, ALL, 0)]);
    for (y, angle) in [(190.0, 270), (-190.0, 90)] {
        let (x, _) = direct(&town(&nodes, &ways), Profile::Car, at(-190.0, 0.0), at(0.0, y), &[]).unwrap();
        assert_eq!(x.steps.iter().map(|s| (s.turn, s.exit, s.angle)).collect::<Vec<_>>(), [(Turn::Depart, 0, 0), (Turn::Roundabout, 1, angle), (Turn::Arrive, 0, 0)]);
    }
}

/// A new route while driving around: the exits are counted from there, on foot there are none.
#[test]
fn a_route_can_begin_in_a_roundabout() {
    let nodes = [(0.0, -40.0), (40.0, 0.0), (0.0, 40.0), (-40.0, 0.0), (0.0, -240.0), (240.0, 0.0), (0.0, 240.0), (-240.0, 0.0)];
    let ways: Vec<_> = (0..4).map(|i| (i, (i + 1) % 4, ALL, 0, flag::ROUNDABOUT)).chain((0..4).map(|i| (i, i + 4, ALL, ALL, 0))).collect();
    let go = |profile, to| direct(&town(&nodes, &ways), profile, at(20.0, -20.0), to, &[]).unwrap().0;
    let x = go(Profile::Car, at(0.0, 200.0));
    assert_eq!(x.steps.iter().map(|s| (s.turn, s.exit, s.angle, s.m == 0.0)).collect::<Vec<_>>(), [(Turn::Depart, 0, 0, true), (Turn::Roundabout, 2, 0, true), (Turn::Arrive, 0, 0, false)]);
    assert!((x.steps[1].ring_m - 84.9).abs() < 0.5, "{}", x.steps[1].ring_m);
    // The guidance says it right after setting off and shows it until the ring is left.
    let mut nav = Nav::new(x.clone(), Profile::Car, None);
    let (mut said, mut shown) = (vec![], vec![]);
    let along = running(&x.line);
    for k in 0..16 {
        let m = f64::from(k) * 8.0;
        let v = nav.update(Fix { at: point_at(&x.line, &along, m), acc: 5.0, t: i64::from(k) * 1000, speed: Some(8.0), bearing: None });
        said.extend(v.events.iter().filter_map(|e| if let NavEvent::Turn { step, .. } = e { Some(*step) } else { None }));
        shown.push(v.step);
    }
    assert_eq!(said[..2], [0, 1]);
    assert!(shown[..10].iter().all(|s| *s == 1) && shown[12] == 2, "{shown:?}");
    // Not left at all, and no matter for walkers.
    assert_eq!(turns(&go(Profile::Car, at(20.0, 20.0))), [Turn::Depart, Turn::Arrive]);
    assert!(!turns(&go(Profile::Foot, at(0.0, 200.0))).contains(&Turn::Roundabout));
}

/// Without the rest of the ring its middle is not known, and so neither is the angle. The exit is.
#[test]
fn an_open_ring_has_no_angle() {
    let nodes = [(0.0, -12.0), (12.0, 0.0), (0.0, 12.0), (0.0, -212.0), (212.0, 0.0), (0.0, 212.0)];
    let r = town(&nodes, &[(0, 1, ALL, 0, flag::ROUNDABOUT), (1, 2, ALL, 0, flag::ROUNDABOUT), (3, 0, ALL, ALL, 0), (1, 4, ALL, ALL, 0), (2, 5, ALL, ALL, 0)]);
    let (x, _) = direct(&r, Profile::Car, at(0.0, -200.0), at(0.0, 200.0), &[]).unwrap();
    assert_eq!(x.steps.iter().map(|s| (s.turn, s.exit, s.angle)).collect::<Vec<_>>(), [(Turn::Depart, 0, 0), (Turn::Roundabout, 2, 0), (Turn::Arrive, 0, 0)]);
}

/// First arm to the east: the way into a car park, or a street for residents.
#[test]
fn a_driveway_is_an_exit_only_for_those_who_take_it() {
    let nodes = [(0.0, -12.0), (12.0, 0.0), (0.0, 12.0), (-12.0, 0.0), (0.0, -212.0), (212.0, 0.0), (0.0, 212.0)];
    let mut ways: Vec<_> = (0..4).map(|i| (i, (i + 1) % 4, ALL, 0, flag::ROUNDABOUT)).collect();
    let only = access::CAR_DEST | access::BIKE;
    ways.extend([(4, 0, ALL, ALL, 0), (1, 5, only, only, 0), (2, 6, ALL, ALL, 0)]);
    let exit = |class: Class, name: &str, bits: u16, profile, to| {
        let mut raw = plan(&nodes, &ways);
        raw.edges[5].name = raw.add_string(name);
        (raw.edges[5].class, raw.edges[5].access) = (class as u8, bits | bits << access::BACK);
        let x = direct(&Region::new(Graph::from_raw(&raw), 10_000), profile, at(0.0, -200.0), to, &[]).unwrap().0;
        x.steps.iter().find(|s| s.turn == Turn::Roundabout).unwrap().exit
    };
    let (on, car_park) = (at(0.0, 200.0), at(200.0, 0.0));
    assert_eq!(exit(Class::Service, "", only, Profile::Car, on), 1);
    assert_eq!(exit(Class::Service, "", only, Profile::Car, car_park), 1);
    assert_eq!(exit(Class::Service, "", ALL, Profile::Car, on), 2);
    // A street in an industrial area.
    assert_eq!(exit(Class::Service, "Carretera d'Agost", only, Profile::Car, on), 2);
    assert_eq!(exit(Class::Residential, "", only, Profile::Car, on), 2);
    assert_eq!(exit(Class::Service, "", only, Profile::Bike, on), 2);
}

fn detours(r: &Region, profile: Profile, line: &[[f64; 2]], to: &[[f64; 2]]) -> Result<Vec<Option<f64>>, Err> {
    r.detours(&DetoursReq { profile, line: line.to_vec(), at: to.to_vec(), time: 1_782_040_000, ..DetoursReq::default() })
}

/// Main road to the east with a dead end to the north, a one-way pair further on, an island and a road to residents.
#[test]
fn a_detour_is_the_way_there_and_back() {
    let nodes = [(0.0, 0.0), (400.0, 0.0), (800.0, 0.0), (1200.0, 0.0), (400.0, 300.0), (800.0, 300.0), (1200.0, 300.0), (400.0, -800.0), (700.0, -800.0), (1200.0, -300.0)];
    let raw = plan(&nodes, &[
        (0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (2, 3, ALL, ALL, 0), (1, 4, ALL, ALL, 0),
        // Up at 1200, west, and down at 800 again.
        (3, 6, ALL, 0, 0), (6, 5, ALL, 0, 0), (5, 2, ALL, 0, 0), (7, 8, ALL, ALL, 0), (3, 9, access::CAR_DEST, access::CAR_DEST, 0),
    ]);
    let r = Region::new(Graph::from_raw(&raw), 10_000);
    let (from, to) = (at(30.0, 0.0), at(1170.0, 0.0));
    let (on, north, west, island, far) = (at(600.0, 5.0), at(400.0, 200.0), at(1000.0, 300.0), at(550.0, -800.0), at(400.0, -5000.0));
    for profile in [Profile::Foot, Profile::Bike, Profile::Scooter, Profile::Car] {
        let (x, _) = direct(&r, profile, from, to, &[]).unwrap();
        let got = detours(&r, profile, &x.line, &[on, north, west, island, far]).unwrap();
        assert_eq!((got[0], got[3], got[4]), (Some(0.0), None, None), "{profile:?}");
        for (got, via) in [(got[1], north), (got[2], west)] {
            let real = direct(&r, profile, from, to, &[via]).unwrap().0.dur_s - x.dur_s;
            // Turning around in the dead end and the turns at its mouth are in both.
            assert!((got.unwrap() - real).abs() < 1.0, "{profile:?}: {got:?} instead of {real}");
        }
    }
    let (x, _) = direct(&r, Profile::Car, from, to, &[]).unwrap();
    let ask = |at: Vec<[f64; 2]>, live: Vec<Live>, avoid: Vec<Avoid>| r.detours(&DetoursReq { profile: Profile::Car, line: x.line.clone(), at, live, avoid, ..DetoursReq::default() }).unwrap();
    // 300 m beside the road, but against the one-way street: around the whole block.
    let [near, block] = ask(vec![at(400.0, 280.0), at(800.0, 280.0)], vec![], vec![])[..] else { panic!() };
    assert!(block.unwrap() > near.unwrap() * 1.5, "{near:?} {block:?}");
    // Residents' roads are open for the stop on them, and where the route itself ends in one.
    assert!(ask(vec![at(1200.0, -200.0)], vec![], vec![])[0].is_some());
    // Also for a stop on a free road that only such a one leads to.
    let cut_off = town(&[(0.0, 0.0), (400.0, 0.0), (800.0, 0.0), (400.0, 200.0), (400.0, 400.0)], &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (1, 3, access::CAR_DEST, access::CAR_DEST, 0), (3, 4, ALL, ALL, 0)]);
    let (y, _) = direct(&cut_off, Profile::Car, at(30.0, 0.0), at(770.0, 0.0), &[]).unwrap();
    assert!(detours(&cut_off, Profile::Car, &y.line, &[at(400.0, 300.0)]).unwrap()[0].is_some());
    let home = at(1200.0, -250.0);
    let (y, _) = direct(&r, Profile::Car, from, home, &[]).unwrap();
    let real = direct(&r, Profile::Car, from, home, &[north]).unwrap().0.dur_s - y.dur_s;
    let got = detours(&r, Profile::Car, &y.line, &[north]).unwrap()[0].unwrap();
    assert!((got - real).abs() < 1.0, "{got} instead of {real}");
    // A jam takes its time, a closed road leads nowhere.
    let live = |a: (f64, f64), b: (f64, f64), closed, delay_s| vec![Live { line: vec![at(a.0, a.1), at(b.0, b.1)], closed, delay_s, weight_s: 0.0 }];
    let jam = ask(vec![north], live((400.0, 10.0), (400.0, 290.0), false, 120.0), vec![])[0].unwrap();
    assert!(jam > ask(vec![north], vec![], vec![])[0].unwrap() + 30.0, "{jam}");
    assert_eq!(ask(vec![west], live((1200.0, 10.0), (1200.0, 290.0), true, 0.0), vec![]), [None]);
    // A part of the line, from the middle of a road to the middle of another, is enough.
    assert!((detours(&r, Profile::Car, &[at(100.0, 0.0), nodes_at(&nodes, 1), at(500.0, 0.0)], &[north]).unwrap()[0].unwrap() - ask(vec![north], vec![], vec![])[0].unwrap()).abs() < 1.0);
    // Within a single road, with the stop behind the end of it.
    let past = detours(&r, Profile::Car, &[at(100.0, 0.0), at(200.0, 0.0)], &[at(250.0, 0.0)]).unwrap()[0].unwrap();
    assert!((past - 100.0 * 3.6 / 27.0).abs() < 1.0, "{past}");
    // A line from elsewhere, or only partly from here, is for the next region.
    assert_eq!(detours(&r, Profile::Car, &[at(10.0, 40.0), at(300.0, 90.0)], &[north]), Err(Err::OutsideRegion));
    assert_eq!(detours(&r, Profile::Car, &[at(100.0, 0.0), nodes_at(&nodes, 1), at(500.0, 700.0)], &[north]), Err(Err::OutsideRegion));
    assert_eq!(detours(&r, Profile::Car, &[from], &[north]), Err(Err::BadRequest));
}
fn nodes_at(nodes: &[(f64, f64)], i: usize) -> [f64; 2] {
    deg(deg_node(at(nodes[i].0, nodes[i].1)))
}

/// Avoided and closed ways count while there is another one, as when planning.
#[test]
fn a_detour_avoids_what_the_route_avoids() {
    // To the stop in the north over the toll road, or further on without; a second one lies on a toll road alone.
    let nodes = [(0.0, 0.0), (400.0, 0.0), (1200.0, 0.0), (400.0, 300.0), (1200.0, 300.0), (400.0, 600.0)];
    let r = town(&nodes, &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (1, 3, ALL, ALL, flag::TOLL), (2, 4, ALL, ALL, 0), (4, 3, ALL, ALL, 0), (3, 5, ALL, ALL, flag::TOLL)]);
    let (x, _) = direct(&r, Profile::Car, at(30.0, 0.0), at(1170.0, 0.0), &[]).unwrap();
    let ask = |avoid| r.detours(&DetoursReq { profile: Profile::Car, line: x.line.clone(), at: vec![at(420.0, 300.0), at(400.0, 500.0)], avoid, ..DetoursReq::default() }).unwrap();
    let (any, none) = (ask(vec![]), ask(vec![Avoid::Toll]));
    assert!(none[0].unwrap() > any[0].unwrap() + 60.0, "{any:?} {none:?}");
    assert!(none[1].is_some());
    // The road of one stop is open for that one only, be it to avoid or closed.
    let both = |avoid, live, at: &[[f64; 2]]| r.detours(&DetoursReq { profile: Profile::Car, line: x.line.clone(), at: at.to_vec(), avoid, live, ..DetoursReq::default() }).unwrap();
    let (beyond, on) = (at(420.0, 300.0), at(400.0, 150.0));
    let shut = || vec![Live { line: vec![at(400.0, 5.0), at(400.0, 295.0)], closed: true, delay_s: 0.0, weight_s: 0.0 }];
    for (avoid, live) in [(vec![Avoid::Toll], vec![]), (vec![], shut())] {
        let (alone, pair) = (both(avoid.clone(), live.clone(), &[beyond]), both(avoid, live, &[beyond, on]));
        assert_eq!(alone[0], pair[0]);
        assert!(pair[1].unwrap() < pair[0].unwrap(), "{pair:?}");
    }
}

/// The first place to turn off that comes to hand is not always the best: here one would have to drive back from it.
#[test]
fn a_detour_leaves_the_route_where_it_is_quickest() {
    let nodes = [(0.0, 0.0), (3500.0, 0.0), (6000.0, 0.0), (0.0, 300.0), (3000.0, 300.0), (6000.0, 300.0), (3500.0, 300.0)];
    let one_way = [(0, 3), (3, 4), (4, 5), (5, 2)].map(|(a, b)| (a, b, ALL, 0, 0));
    let r = town(&nodes, &[&one_way[..], &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (1, 6, ALL, 0, 0), (6, 4, access::CAR, 0, 0)]].concat());
    let (from, to, stop) = (at(0.0, 0.0), at(5990.0, 0.0), at(3010.0, 300.0));
    let (x, _) = direct(&r, Profile::Car, from, to, &[]).unwrap();
    let real = direct(&r, Profile::Car, from, to, &[stop]).unwrap().0.dur_s - x.dur_s;
    let got = detours(&r, Profile::Car, &x.line, &[stop]).unwrap()[0].unwrap();
    assert!((got - real).abs() < 2.0, "{got} instead of {real}");
}

/// A route along the sea, and a stop on the straight road one did not want: going there misses the sea.
#[test]
fn missing_the_nice_part_is_no_time_saved() {
    let nodes = [(0.0, 0.0), (400.0, 0.0), (800.0, 0.0), (0.0, 300.0), (800.0, 300.0), (-400.0, 0.0), (1200.0, 0.0), (400.0, 700.0)];
    let r = town(&nodes, &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (0, 3, ALL, ALL, 0), (3, 7, ALL, ALL, 0), (7, 4, ALL, ALL, 0), (4, 2, ALL, ALL, 0), (5, 0, ALL, ALL, 0), (2, 6, ALL, ALL, 0)]);
    let nice: Vec<_> = [5, 0, 3, 7, 4, 2, 6].iter().map(|&i| nodes_at(&nodes, i)).collect();
    let quick: Vec<_> = [5, 0, 1, 2, 6].iter().map(|&i| nodes_at(&nodes, i)).collect();
    for profile in [Profile::Foot, Profile::Bike, Profile::Car] {
        let ask = |line: &[[f64; 2]], to| detours(&r, profile, line, &[to]).unwrap()[0].unwrap();
        // Through the stop the trip as a whole is shorter than along the sea.
        let (stop, there) = (ask(&nice, at(390.0, 0.0)), direct(&r, profile, at(0.0, 0.0), at(400.0, 0.0), &[]).unwrap().0.dur_s);
        assert!(stop > 0.3 * there && stop < 2.5 * there, "{profile:?}: {stop}, one way {there}");
        assert_eq!(ask(&quick, at(390.0, 0.0)), 0.0);
    }
}

/// A link rounds the points and leaves out those on a straight stretch, junctions too.
#[test]
fn a_shared_route_has_detours_too() {
    let nodes = [(0.0, 0.0), (300.0, 0.0), (600.0, 0.3), (900.0, 0.0), (900.0, 400.0), (300.0, 250.0), (900.0, 200.0), (1100.0, 200.0)];
    let r = town(&nodes, &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (2, 3, ALL, ALL, 0), (3, 6, ALL, ALL, 0), (6, 4, ALL, ALL, 0), (1, 5, ALL, ALL, 0), (6, 7, ALL, ALL, 0)]);
    let stops = [at(300.0, 200.0), at(1050.0, 200.0), at(450.0, 2.0)];
    for profile in [Profile::Foot, Profile::Bike, Profile::Scooter, Profile::Car] {
        let (x, _) = direct(&r, profile, at(40.0, 0.0), at(900.0, 350.0), &[]).unwrap();
        let link = encode(&Trip { route: x.clone(), profile, title: String::new() }).unwrap();
        let line = decode(&link).unwrap().route.line;
        assert!(line.len() < x.line.len(), "{line:?}");
        for (own, shared) in detours(&r, profile, &x.line, &stops).unwrap().into_iter().zip(detours(&r, profile, &line, &stops).unwrap()) {
            assert!((own.unwrap() - shared.unwrap()).abs() < 1.5, "{profile:?}: {own:?} {shared:?}");
        }
    }
}

/// Over the JSON interface: the next region is asked when the line is not from the first one.
#[test]
fn detours_find_the_region_of_the_line() {
    let e = Engine::new(10_000);
    let ask = |p: String| String::from_utf8(e.call(format!(r#"{{"m":"detours","p":{p}}}"#).as_bytes())).unwrap();
    let there = [at(0.0, 0.0), at(200.0, 0.0), at(400.0, 0.0)].map(|p| deg(deg_node(p)));
    let req = format!(r#"{{"profile":"car","line":{there:?},"at":[{:?},{:?}]}}"#, at(100.0, 3.0), at(100.0, 900.0));
    assert_eq!(ask(req.clone()), r#"{"err":"outside_region"}"#);
    for (id, y) in [("a", 5000.0), ("b", 0.0)] {
        let mut raw = plan(&[(0.0, y), (200.0, y), (400.0, y)], &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0)]);
        raw.meta.id = id.into();
        e.install_graph(Graph::from_raw(&raw), None);
    }
    assert_eq!(ask(req), r#"{"ok":[0.0,null]}"#);
    for bad in [r#"{"line":[[1,1]],"at":[]}"#, r#"{"line":[[1,1],[99,1]],"at":[]}"#, r#"{"line":[[1,1],[1,2]],"at":[[1,999]]}"#, r#"{"line":[[1,1],[1,2]],"tz_s":999999}"#] {
        assert_eq!(ask(bad.into()), r#"{"err":"bad_request"}"#, "{bad}");
    }
}

/// Too far away, on an island or in a trap: skipped and reported.
#[test]
fn unreachable_vias_are_skipped() {
    let one_way = access::FOOT | access::CAR;
    let r = town(
        &[(0.0, 0.0), (200.0, 0.0), (400.0, 0.0), (200.0, 200.0), (600.0, 100.0), (700.0, 100.0)],
        &[(0, 1, ALL, ALL, 0), (1, 2, ALL, ALL, 0), (1, 3, one_way, access::FOOT, 0), (4, 5, ALL, ALL, 0)],
    );
    let (from, to, far, island, trap) = (at(0.0, 0.0), at(400.0, 0.0), at(200.0, -900.0), at(650.0, 100.0), at(200.0, 200.0));
    let (x, skipped) = direct(&r, Profile::Car, from, to, &[far, trap, island]).unwrap();
    assert_eq!(skipped, [0, 1, 2]);
    assert!((x.len_m - 400.0).abs() < 2.0, "{}", x.len_m);
    let (x, skipped) = direct(&r, Profile::Foot, from, to, &[far, trap, island]).unwrap();
    assert_eq!(skipped, [0, 2]);
    assert!(x.len_m > 790.0, "{}", x.len_m);
    // If nothing is left of the round trip, there is no route.
    assert_eq!(direct(&r, Profile::Foot, from, from, &[far]).unwrap_err(), Err::NoRoute);
    // The same unreachable spot twice: both count as skipped.
    let (_, skipped) = direct(&r, Profile::Car, from, to, &[trap, trap]).unwrap();
    assert_eq!(skipped, [0, 1]);
    assert_eq!(direct(&r, Profile::Foot, from, to, &[from; 11]).unwrap_err(), Err::BadRequest);
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(300))]

    /// Every stop a route can take in has a detour, unless it is too far, and none is worse than driving it all again.
    #[test]
    fn detours_reach_what_a_route_reaches(
        bits in prop::collection::vec(any::<u32>(), 200),
        from in spot(), to in spot(), stops in prop::collection::vec(spot(), 1..5),
        profile in prop_oneof![Just(Profile::Foot), Just(Profile::Bike), Just(Profile::Scooter)],
    ) {
        let r = Region::new(Graph::from_raw(&city(&bits)), 1_000_000);
        let Ok((x, _)) = direct(&r, profile, from, to, &[]) else { return Ok(()) };
        let ctx = Ctx::new(profile, Default::default(), 1_782_040_000, from);
        for (d, s) in detours(&r, profile, &x.line, &stops).unwrap().into_iter().zip(&stops) {
            let Ok((y, skipped)) = direct(&r, profile, from, to, &[*s]) else { continue };
            // A stop at one of the ends is none for the route.
            let ends = [x.line[0], x.line[x.line.len() - 1]];
            if !skipped.is_empty() || ends.iter().any(|&e| dist(e, r.snap(*s, &ctx, 500.0, None).unwrap().at) < 10.5) {
                continue;
            }
            prop_assert!(d.map_or(y.dur_s > 1200.0, |d| d <= y.dur_s + x.dur_s + 1.0), "{d:?}, really {}", y.dur_s - x.dur_s);
        }
    }

    /// Via points: allowed ways, one continuous route, budget for the whole trip, passed in order.
    #[test]
    fn vias_are_visited_legally_and_in_budget(
        bits in prop::collection::vec(any::<u32>(), 200),
        from in spot(), to in spot(), via in prop::collection::vec(spot(), 1..4), round in any::<bool>(),
        profile in prop_oneof![Just(Profile::Foot), Just(Profile::Bike), Just(Profile::Scooter), Just(Profile::Car)],
        max_s in prop::option::of(100f64..6000.0),
    ) {
        let r = Region::new(Graph::from_raw(&city(&bits)), 1_000_000);
        let to = if round { from } else { to };
        let req = RouteReq { from, to, via: via.clone(), profile, time: 1_782_040_000, max_s, ..RouteReq::default() };
        let out = match r.route(&req) {
            Ok(o) => o,
            Err(e) => {
                prop_assert!(matches!(e, Err::NoRoute | Err::TooClose | Err::NoWayStart | Err::NoWayEnd), "{e:?}");
                return Ok(());
            }
        };
        let direct = r.route(&RouteReq { only: Some(Kind::Direct), ..req.clone() }).unwrap().routes.remove(0);
        let ctx = Ctx::new(profile, Default::default(), req.time, from);
        for x in &out.routes {
            prop_assert!(on_allowed(&r.g, profile, x), "{:?} uses a closed way", x.kind);
            let cap = match max_s {
                Some(m) if m >= direct.dur_s => m,
                _ => direct.dur_s * 1.6 + 900.0,
            };
            prop_assert!(x.kind == Kind::Direct || x.dur_s <= cap + 1.0, "{} > {cap}", x.dur_s);
            let len: f64 = x.line.windows(2).map(|w| dist(w[0], w[1])).sum();
            prop_assert!((len - x.len_m).abs() < 2.0 + 0.01 * len, "{len} instead of {}", x.len_m);
            prop_assert!(x.line.windows(2).all(|w| dist(w[0], w[1]) < 250.0), "jump in the line");
            prop_assert!((x.segs.iter().map(|s| s.dur_s as f64).sum::<f64>() - x.dur_s).abs() < 1.0);
            prop_assert_eq!(x.steps.iter().filter(|s| matches!(s.turn, Turn::Depart | Turn::Arrive)).count(), 2);
            prop_assert!(x.steps.windows(2).all(|s| s[0].m <= s[1].m && s[0].i <= s[1].i));
            let mut k = 0;
            for (i, v) in via.iter().enumerate().filter(|(i, _)| !out.skipped_via.contains(&(*i as u32))) {
                let at = r.snap(*v, &ctx, 500.0, None).unwrap().at;
                // Closer than 10 m to the previous stop counts as visited.
                let near = x.line.windows(2).skip(k).position(|w| longcut_core::route::project(at, w[0], w[1]).1 < 10.0);
                prop_assert!(near.is_some(), "via point {i} missing");
                k += near.unwrap_or(0);
            }
        }
        // The shortest route is exactly the sum of its sections, turn rules included.
        if out.skipped_via.is_empty() {
            let mut stops = vec![from];
            stops.extend(&via);
            stops.push(to);
            let legs: Result<Vec<Route>, Err> = stops.windows(2).map(|w| {
                let req = RouteReq { from: w[0], to: w[1], via: vec![], only: Some(Kind::Direct), ..req.clone() };
                r.route(&req).map(|mut o| o.routes.remove(0))
            }).collect();
            if let Ok(legs) = legs {
                let sum: f64 = legs.iter().map(|l| l.len_m).sum();
                prop_assert!((sum - direct.len_m).abs() < 1.0 + 20.0 * via.len() as f64, "{sum} instead of {}", direct.len_m);
            }
        }
    }
}
