//! Properties of the finished routes on random small towns.

use proptest::prelude::*;
use longcut_core::api::{Avoid, Err, Kind, Profile, RoundReq, Route, RouteReq, Taste, Turn, Warn};
use longcut_core::cost::{Ctx, dist};
use longcut_core::format::{Ban, Class, Edge, Graph, Meta, Node, REV, Raw, Surface, access, feat, flag};
use longcut_core::route::Region;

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
    let mut r = Raw { meta: Meta { id: "test".into(), bbox: [53.5, 9.9, 53.7, 10.1], ..Meta::default() }, ..Raw::default() };
    r.nodes = nodes.iter().map(|&(x, y)| deg_node(at(x, y))).collect();
    for &(a, b, there, back, flags) in ways {
        let len_dm = (dist(deg(r.nodes[a as usize]), deg(r.nodes[b as usize])) * 10.0) as u32;
        r.edges.push(Edge { a, b, len_dm, class: Class::Residential as u8, access: there | back << access::BACK, speed: [30; 2], flags: flags | flag::LIT, ..Edge::default() });
    }
    r.link();
    Region::new(Graph::from_raw(&r), 10_000)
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
    let req: RouteReq = serde_json::from_str(r#"{"avoid":["toll","motorway","ferry","unpaved"]}"#).unwrap();
    assert_eq!(req.avoid.len(), 4);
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
