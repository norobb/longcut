//! Builds a region's way graph from OSM ways.

use crate::access::{self, Land, Rules, barrier, place, promenade, road, rules};
use crate::beaches::{self, Walk};
use crate::features::{Env, Model, Sample};
use crate::osm::{Osm, Rel, Tags, tag};
use crate::raster::{Grid, Sums};
use rayon::prelude::*;
use std::collections::{HashMap, HashSet, hash_map::Entry};
use longcut_core::api::{Profile, Taste};
use longcut_core::cost::{Ctx, bearing, dist};
use longcut_core::format::{Ban, Class, Edge, Half, Hours, Node, REV, Raw, Sign, Surface, access as bit, feat, flag};
use longcut_core::route::{deg, project};

/// Longer edges are split so features and heights fit the spot.
const MAX_M: f64 = 400.0;
/// Smaller cut-off networks are blocked per profile.
const ISLAND_M: f64 = 20_000.0;
/// A point counts as inside a park only this far behind its border: ways along the fence often wobble over the line.
const FENCE_M: f64 = 3.0;

/// What the graph needs from OSM.
pub fn wants_way(t: &Tags) -> bool {
    let is = |k: &str, v: &[&str]| tag(t, k).is_some_and(|x| v.contains(&x));
    tag(t, "highway").is_some() || is("man_made", &["pier"]) || is("route", &["ferry"]) || area_bits(t) != 0 || timed_area(t).is_some() || beaches::wants_way(t)
}
pub fn wants_node(t: &Tags) -> bool {
    ["barrier", "entrance", "door"].iter().any(|k| tag(t, k).is_some()) || signal(t) != 0 || matches!(tag(t, "highway"), Some("speed_camera" | "motorway_junction"))
}
pub fn wants_rel(t: &Tags) -> bool {
    area_bits(t) != 0
        || timed_area(t).is_some()
        || beaches::wants_rel(t)
        || tag(t, "route") == Some("ferry") && tag(t, "type") == Some("route")
        || tag(t, "type") == Some("multipolygon") && tag(t, "highway").is_some()
        || tag(t, "type").is_some_and(|v| v == "enforcement" || v.starts_with("restriction"))
}

fn hours(t: &Tags) -> Option<&str> {
    tag(t, "opening_hours").filter(|h| *h != "24/7")
}

/// Hours of a gate people walk through. Those of lift gates and bollards are mostly meant for vehicles.
fn timed_gate(t: &Tags) -> Option<&str> {
    let gate = match tag(t, "barrier") {
        Some(b) => matches!(b, "gate" | "sliding_gate" | "wicket_gate" | "kissing_gate" | "turnstile" | "full-height_turnstile" | "entrance"),
        None => ["entrance", "door"].iter().any(|k| tag(t, k).is_some()),
    };
    hours(t).filter(|_| gate)
}

/// Hours of a park or cemetery, which close it as a whole.
fn timed_area(t: &Tags) -> Option<&str> {
    let is = |k, v: &[&str]| tag(t, k).is_some_and(|x| v.contains(&x));
    hours(t).filter(|_| is("leisure", &["park", "garden", "nature_reserve"]) || is("landuse", &["cemetery"]) || is("amenity", &["grave_yard"]))
}

/// Internal only: state of Hamburg.
const HAMBURG: u16 = 1 << 15;

fn area_bits(t: &Tags) -> u16 {
    let v = |k| tag(t, k).unwrap_or("");
    let mut b = match v("landuse") {
        "residential" | "commercial" | "retail" => place::URBAN,
        "industrial" => place::URBAN | place::INDUSTRIAL,
        "forest" => place::FOREST,
        "military" => place::MILITARY,
        "port" | "harbour" | "construction" | "quarry" | "landfill" => place::PREMISES,
        _ => 0,
    };
    b |= match v("natural") {
        "wood" => place::FOREST,
        "beach" => place::BEACH,
        _ => 0,
    };
    b |= match v("leisure") {
        "park" => place::PARK,
        "playground" => place::PLAYGROUND,
        _ => 0,
    };
    if v("industrial") == "port" {
        b |= place::PREMISES;
    }
    if matches!(v("military"), "base" | "barracks" | "training_area" | "danger_area" | "range" | "naval_base" | "airfield") {
        b |= place::MILITARY;
    }
    if v("boundary") == "protected_area" && v("name").ends_with("del Montgó") {
        b |= place::MONTGO;
    }
    if v("boundary") == "administrative" && v("admin_level") == "4" && v("name") == "Hamburg" {
        b |= HAMBURG;
    }
    b
}

/// 1 = traffic light applies in the way's direction, 2 = against it.
fn signal(t: &Tags) -> u8 {
    let car = tag(t, "highway") == Some("traffic_signals");
    if !car && tag(t, "crossing") != Some("traffic_signals") && tag(t, "crossing:signals") != Some("yes") {
        return 0;
    }
    match tag(t, "traffic_signals:direction") {
        Some("forward") => 1,
        Some("backward") => 2,
        _ => 3,
    }
}

/// Closed rings of an area relation as node sequences.
pub fn rings(r: &Rel, o: &Osm) -> Vec<Vec<i64>> {
    let mut open: Vec<Vec<i64>> = r.ways.iter().filter_map(|w| o.way(w.0)).map(|w| w.refs.clone()).filter(|r| r.len() > 1).collect();
    let mut done = vec![];
    while let Some(mut c) = open.pop() {
        while c[0] != c[c.len() - 1] {
            let end = c[c.len() - 1];
            let Some(i) = open.iter().position(|w| w[0] == end || w[w.len() - 1] == end) else { break };
            let mut w = open.swap_remove(i);
            if w[0] != end {
                w.reverse();
            }
            c.extend(&w[1..]);
        }
        if c.len() > 3 && c[0] == c[c.len() - 1] {
            done.push(c);
        }
    }
    done
}

/// Areas as a grid.
struct Areas {
    grid: Grid,
    bits: Vec<u16>,
}

impl Areas {
    fn new(o: &Osm, bbox: [f64; 4], land: Land) -> Areas {
        let grid = Grid::new(bbox, 100.0, 10.0);
        let mut bits = vec![0u16; grid.w * grid.h];
        let xy = |ids: &[i64]| ids.iter().filter_map(|&i| o.coord(i)).map(|p| grid.xy(p)).collect::<Vec<_>>();
        let mut paint = |b: u16, rings: Vec<Vec<_>>| {
            if b != 0 {
                grid.fill(&rings, |from, to| bits[from..to].iter_mut().for_each(|c| *c |= b));
            }
        };
        for w in &o.ways {
            if w.refs.len() > 3 && w.refs.first() == w.refs.last() {
                paint(area_bits(&w.tags), vec![xy(&w.refs)]);
            }
        }
        for r in &o.rels {
            paint(area_bits(&r.tags), rings(r, o).iter().map(|c| xy(c)).collect());
        }
        // Close up settlements: streets between the blocks lie in no area themselves.
        let grow = |v: Vec<u16>, full: u32| -> Vec<u16> {
            let s = Sums::new(&grid, &v);
            (0..v.len()).into_par_iter().map(|i| (s.sum(i % grid.w, i / grid.w, 3) >= full) as u16).collect()
        };
        let urban = grow(grow(bits.iter().map(|b| b & place::URBAN).collect(), 1), 49);
        for (b, u) in bits.iter_mut().zip(urban) {
            *b = *b & !place::URBAN | u * place::URBAN;
            if land == Land::Es || *b & HAMBURG == 0 {
                *b &= !(place::PARK | place::FOREST);
            }
            *b &= !HAMBURG;
        }
        Areas { grid, bits }
    }

    fn at(&self, p: Node) -> u16 {
        let (x, y) = self.grid.xy(p);
        self.grid.index(x, y).map_or(0, |i| self.bits[i])
    }

    /// Areas the larger part of the line lies in.
    fn along(&self, pts: &[Node]) -> u16 {
        let s: Vec<u16> = [0.2, 0.5, 0.8].iter().map(|&t| self.at(point(pts, t))).collect();
        s[0] & s[1] | s[1] & s[2] | s[0] & s[2]
    }
}

fn metres(pts: &[Node]) -> f64 {
    pts.windows(2).map(|w| dist(deg(w[0]), deg(w[1]))).sum()
}

fn mix(a: Node, b: Node, t: f64) -> Node {
    let f = |a: i32, b: i32| a + ((b - a) as f64 * t).round() as i32;
    Node { lat: f(a.lat, b.lat), lon: f(a.lon, b.lon) }
}

/// Point at length fraction `t`.
fn point(pts: &[Node], t: f64) -> Node {
    let mut left = metres(pts) * t;
    for w in pts.windows(2) {
        let l = dist(deg(w[0]), deg(w[1]));
        if left <= l && l > 0.0 {
            return mix(w[0], w[1], left / l);
        }
        left -= l;
    }
    pts[pts.len() - 1]
}

/// Splits a line into pieces up to `MAX_M`; `sig` comes along as the traffic light info per point.
fn split(pts: &[Node], sig: &[u8], least: usize) -> Vec<(Vec<Node>, Vec<u8>)> {
    let total = metres(pts);
    let n = ((total / MAX_M).ceil() as usize).max(least).max(1);
    let step = total / n as f64;
    let mut out = vec![];
    let (mut p, mut s, mut at) = (vec![pts[0]], vec![sig[0]], 0.0);
    for i in 1..pts.len() {
        let l = dist(deg(pts[i - 1]), deg(pts[i]));
        while out.len() + 1 < n && at + l > step * (out.len() + 1) as f64 {
            let cut = mix(pts[i - 1], pts[i], (step * (out.len() + 1) as f64 - at) / l);
            p.push(cut);
            s.push(0);
            out.push((std::mem::replace(&mut p, vec![cut]), std::mem::replace(&mut s, vec![0])));
        }
        at += l;
        p.push(pts[i]);
        s.push(sig[i]);
    }
    out.push((p, s));
    out
}

#[derive(Clone)]
struct Draft {
    a: u32,
    b: u32,
    pts: Vec<Node>,
    /// Piece that decides the urban situation; empty = `pts`.
    zone: Vec<Node>,
    sig: Vec<u8>,
    /// Index into `Build::src`.
    src: u32,
    /// Bits that cannot get through here (only connecting pieces at gates).
    block: u16,
    /// Access every part of a crossing allows.
    keep: u16,
    r: Rules,
    name: String,
    /// Opening hours, empty = always open.
    hours: String,
    up: f64,
    down: f64,
}

struct Src<'a> {
    /// OSM way, 0 for area relations.
    id: i64,
    tags: &'a Tags,
    ferry: bool,
    /// Added along or onto a beach (see `beaches`): on foot only.
    beach: bool,
    runs: Vec<Vec<i64>>,
}

pub fn build(o: &Osm, bbox: [f64; 4], land: Land, env: &Env, model: &Model) -> Raw {
    let areas = Areas::new(o, bbox, land);
    let mut src = sources(o, land);
    eprintln!("{} ways", src.len());
    // Ways onto a beach: anyone's on foot, not only for those who belong there.
    let walks: Vec<Walk> = src
        .iter()
        .filter(|s| !s.ferry && rules(s.tags, land, 0).is_some_and(|r| (r.access | r.access >> bit::BACK) & bit::FOOT != 0 && r.flags & flag::DESTINATION == 0))
        .flat_map(|s| {
            let over = ["bridge", "tunnel"].iter().any(|k| tag(s.tags, k).is_some_and(|v| v != "no"));
            s.runs.iter().map(move |r| Walk { refs: r, over })
        })
        .collect();
    let closed = |p| env.building(p) || areas.at(p) & (place::MILITARY | place::PREMISES) != 0;
    let beach = beaches::ways(o, &walks, &closed, &|p| env.ground(p));
    eprintln!("{} beach ways", beach.ways.len());
    src.extend(beach.ways.iter().map(|(tags, ids)| Src { id: 0, tags, ferry: false, beach: true, runs: vec![ids.clone()] }));
    let (mut nodes, index, mut d) = drafts(o, &src, land, &beach.nodes);
    eprintln!("{} nodes, {} raw edges", nodes.len(), d.len());
    d.par_iter_mut().for_each(|e| {
        let s = &src[e.src as usize];
        let r = if s.beach {
            let foot = bit::FOOT | bit::FOOT << bit::BACK;
            Some(Rules { access: foot, class: Class::Path, surface: Surface::Sand, sac: 0, flags: 0, speed: [0; 2] })
        } else if s.ferry { access::ferry(s.tags) } else { rules(s.tags, land, areas.along(if e.zone.is_empty() { &e.pts } else { &e.zone })) };
        let Some(mut r) = r else { return };
        r.access = gate(r.access, e.block) & e.keep;
        if e.block == 0 && metres(&e.pts) >= 30.0 || e.sig[0] == 0 || e.sig[e.sig.len() - 1] == 0 {
            // Short pieces between two lights of the same junction do not wait twice.
            let inner = e.sig[1..e.sig.len() - 1].iter().fold(0, |a, b| a | b);
            if (e.sig[e.sig.len() - 1] | inner) & 1 != 0 {
                r.flags |= flag::SIGNAL_B;
            }
            if (e.sig[0] | inner) & 2 != 0 {
                r.flags |= flag::SIGNAL_A;
            }
        }
        e.r = r;
    });
    d.retain(|e| e.r.access != 0);
    names(&src, &mut d);
    let mut d = borders(&mut nodes, d, &timed_areas(o), &|e| street(&src[e.src as usize], e.r.class, land));
    // On streets and squares hours are market times or bans on driving, on these they close arcades and stairs.
    for e in d.iter_mut().filter(|e| e.hours.is_empty() && matches!(e.r.class, Class::Footway | Class::Path | Class::Steps | Class::Corridor)) {
        e.hours = hours(src[e.src as usize].tags).unwrap_or("").into();
    }
    climbs(&nodes, &mut d, env, &|e| src[e.src as usize].beach);
    let drawn: Vec<u32> = d.iter().map(|e| e.src).collect();
    let times: Vec<String> = d.iter().map(|e| e.hours.clone()).collect();
    let mut raw = assemble(&nodes, d);
    islands(&mut raw);
    let (mut raw, node_to, edge_from) = compact(raw);
    let way: Vec<i64> = edge_from.iter().map(|&i| src[drawn[i] as usize].id).collect();
    let (bans, skipped) = restrictions(o, &raw, &way, &|id| index.get(&id).map(|&n| node_to[n as usize]).filter(|&n| n != u32::MAX));
    eprintln!("{} turn restrictions, {skipped} relations not representable", bans.len());
    raw.bans = bans;
    let tags: Vec<&Tags> = edge_from.iter().map(|&i| src[drawn[i] as usize].tags).collect();
    let junctions: HashMap<u32, &str> = o
        .nodes
        .iter()
        .filter(|n| tag(&n.2, "highway") == Some("motorway_junction"))
        .filter_map(|n| Some((node_to[*index.get(&n.0)? as usize], tag(&n.2, "ref")?)))
        .collect();
    signs(&mut raw, &tags, &junctions);
    let mut seen: HashMap<&str, u32> = HashMap::new();
    for (edge, &i) in edge_from.iter().enumerate().filter(|(_, i)| !times[**i].is_empty()) {
        let spec = *seen.entry(&times[i]).or_insert_with_key(|s| raw.add_string(s));
        raw.hours.push(Hours { edge: edge as u32, spec });
    }
    eprintln!("{} edges with {} different opening hours", raw.hours.len(), seen.len());
    paint(&mut raw, env, model);
    raw
}

/// Signposts and exit numbers per direction of travel. `tags` belongs to the edges, `junctions` to the nodes.
fn signs(raw: &mut Raw, tags: &[&Tags], junctions: &HashMap<u32, &str>) {
    let mut seen: HashMap<String, u32> = HashMap::new();
    let mut out = vec![];
    for (i, t) in tags.iter().enumerate() {
        let e = raw.edges[i];
        for (rev, way, half) in [(false, "forward", i as u32), (true, "backward", i as u32 | REV)] {
            if e.access(rev) & bit::CARS == 0 {
                continue;
            }
            // Without a direction suffix a signpost only applies on one-ways.
            let oneway = e.access(!rev) & bit::CARS == 0;
            let get = |key: &str| tag(t, &format!("{key}:{way}")).or_else(|| if oneway { tag(t, key) } else { None });
            let dest = get("destination").or_else(|| get("destination:ref")).unwrap_or("");
            let junction = junctions.get(&if rev { e.b } else { e.a }).filter(|_| e.flags & flag::MOTORWAY_LINK != 0);
            let exit = tag(t, "junction:ref").or(junction.copied()).unwrap_or("");
            if dest.is_empty() && exit.is_empty() {
                continue;
            }
            let [exit, dest] = [exit, dest].map(|s| {
                let s = s.replace(';', ", ");
                *seen.entry(s).or_insert_with_key(|s| raw.add_string(s))
            });
            out.push(Sign { half, exit, dest });
        }
    }
    out.sort_unstable_by_key(|s| s.half);
    raw.signs = out;
}

/// Kind of turn restriction for cars: (only allowed direction, U-turn).
fn restriction(t: &Tags) -> Option<(bool, bool)> {
    if !matches!(tag(t, "type"), Some("restriction" | "restriction:motorcar" | "restriction:motor_vehicle")) {
        return None;
    }
    if tag(t, "except").is_some_and(|e| e.split(';').any(|v| matches!(v.trim(), "motorcar" | "motor_vehicle"))) {
        return None;
    }
    // Conditional restrictions always apply: better a detour than a forbidden turn.
    let v = ["restriction:motorcar", "restriction:motor_vehicle", "restriction", "restriction:conditional"].iter().find_map(|k| tag(t, k))?;
    let v = v.split('@').next()?.trim();
    (v.starts_with("only_") || v.starts_with("no_")).then(|| (v.starts_with("only_"), v.ends_with("u_turn")))
}

/// Restrictions with a node as `via`; second value: relations that cannot be represented this way.
fn restrictions(o: &Osm, raw: &Raw, way: &[i64], node: &dyn Fn(i64) -> Option<u32>) -> (Vec<Ban>, usize) {
    let (mut out, mut skipped) = (vec![], 0);
    for r in &o.rels {
        let Some((only, uturn)) = restriction(&r.tags) else { continue };
        let vias: Vec<i64> = r.nodes.iter().filter(|n| &*n.1 == "via").map(|n| n.0).collect();
        // shortcut: `via` as a way needs search states over two edges; only once such spots show up.
        if vias.len() != 1 || r.ways.iter().any(|w| &*w.1 == "via") {
            skipped += 1;
            continue;
        }
        let Some(via) = node(vias[0]) else { continue };
        let leaving: &[Half] = &raw.halves[raw.first[via as usize] as usize..raw.first[via as usize + 1] as usize];
        let ids = |role: &str| r.ways.iter().filter(|w| &*w.1 == role).map(|w| w.0).collect::<Vec<_>>();
        let (from, to) = (ids("from"), ids("to"));
        let on = |list: &[i64], h: &Half| list.contains(&way[(h.edge & !REV) as usize]);
        if !leaving.iter().any(|h| on(&from, h)) || !leaving.iter().any(|h| on(&to, h)) {
            skipped += 1;
            continue;
        }
        let shared = from.iter().any(|w| to.contains(w));
        for f in leaving.iter().filter(|h| on(&from, h)) {
            let arrive = f.edge ^ REV;
            for h in leaving {
                // Same way as `from` and `to`: only the edge tells whether U-turn or straight on is meant.
                let meant = on(&to, h) && (!shared || (h.edge == f.edge) == uturn);
                if meant != only {
                    out.push(Ban { from: arrive, via, to: h.edge });
                }
            }
        }
    }
    out.sort_unstable_by_key(|b| (b.from, b.to));
    out.dedup_by_key(|b| (b.from, b.to));
    (out, skipped)
}

/// Access of a connecting piece at a gate with blocked bits.
fn gate(access: u16, block: u16) -> u16 {
    let one = |a: u16| {
        let rides = a & (bit::BIKE | bit::SCOOTER);
        let mut k = a & !block;
        // Where riding ends but walking goes on, you push.
        if rides & block != 0 && a & bit::FOOT != 0 && block & (bit::PUSH | bit::FOOT) == 0 {
            k |= bit::PUSH;
        }
        k
    };
    one(access & bit::DIR) | one(access >> bit::BACK & bit::DIR) << bit::BACK
}

fn sources(o: &Osm, land: Land) -> Vec<Src<'_>> {
    // HVV transit lines are often only in the relation; skip sightseeing tours and long-distance ferries.
    let whole = |ids: &[i64]| ids.len() > 1 && ids.iter().all(|&i| o.coord(i).is_some());
    let mut ferries: HashMap<i64, &Tags> = HashMap::new();
    for r in o.rels.iter().filter(|r| tag(&r.tags, "route") == Some("ferry") && access::ferry(&r.tags).is_some()) {
        for (id, role) in &r.ways {
            if !role.contains("platform") {
                ferries.insert(*id, &r.tags);
            }
        }
    }
    // Excursion routes often carry their name only on the relation.
    let trips: HashSet<i64> = o.rels.iter().filter(|r| tag(&r.tags, "route") == Some("ferry") && access::tour(&r.tags)).flat_map(|r| r.ways.iter().map(|w| w.0)).collect();
    let mut v = vec![];
    for w in &o.ways {
        let own = tag(&w.tags, "route") == Some("ferry");
        if tag(&w.tags, "highway").is_none() && (own || ferries.contains_key(&w.id)) {
            let long = tag(&w.tags, "duration").is_some_and(|d| d.split(':').next().and_then(|h| h.parse::<u32>().ok()).is_some_and(|h| h >= 1 && d.contains(':')));
            let tags = if access::ferry(&w.tags).is_some() { &w.tags } else { ferries.get(&w.id).copied().unwrap_or(&w.tags) };
            let ring = w.refs.first() == w.refs.last();
            let trip = trips.contains(&w.id) && !ferries.contains_key(&w.id);
            if access::ferry(tags).is_some() && whole(&w.refs) && !long && !ring && !trip {
                v.push(Src { id: w.id, tags, ferry: true, beach: false, runs: vec![w.refs.clone()] });
            }
            continue;
        }
        if rules(&w.tags, land, 0).is_none() {
            continue;
        }
        // The way ends at the edge of the extract.
        let runs = w.refs.split(|&i| o.coord(i).is_none()).filter(|r| r.len() > 1).map(<[i64]>::to_vec).collect();
        v.push(Src { id: w.id, tags: &w.tags, ferry: false, beach: false, runs });
    }
    for r in &o.rels {
        if tag(&r.tags, "route").is_none() && rules(&r.tags, land, 0).is_some() {
            let runs = rings(r, o).into_iter().filter(|c| whole(c)).collect();
            v.push(Src { id: 0, tags: &r.tags, ferry: false, beach: false, runs });
        }
    }
    v
}

/// Streets and what belongs to them stay open, even where a park is drawn up to their middle.
fn street(s: &Src, class: Class, land: Land) -> bool {
    road(class) && class != Class::Service || s.ferry || s.beach || rules(s.tags, land, 0).is_some_and(|r| r.flags & (flag::SIDEPATH | flag::CROSSING) != 0)
}

/// Parks and cemeteries with opening hours, as rings.
fn timed_areas(o: &Osm) -> Vec<(Vec<Vec<Node>>, &str)> {
    // An area reaching out of the extract has no inside.
    let place = |rings: Vec<Vec<i64>>| rings.iter().map(|r| r.iter().map(|&i| o.coord(i)).collect()).collect::<Option<Vec<Vec<Node>>>>().filter(|r| !r.is_empty());
    let ways = o.ways.iter().filter(|w| w.refs.len() > 3 && w.refs.first() == w.refs.last()).filter_map(|w| timed_area(&w.tags).and_then(|h| Some((place(vec![w.refs.clone()])?, h))));
    // Without its whole outline only the holes of a relation could be left.
    let whole = o.rels.iter().filter(|r| r.ways.iter().all(|w| o.way(w.0).is_some()));
    ways.chain(whole.filter_map(|r| timed_area(&r.tags).and_then(|h| Some((place(rings(r, o))?, h))))).collect()
}

/// Cuts ways where they enter or leave an area with opening hours and puts a short piece there that carries them,
/// like at a gate. Ways `open` says yes to stay as they are, and so do those at a gate with hours of its own.
fn borders(nodes: &mut Vec<Node>, d: Vec<Draft>, areas: &[(Vec<Vec<Node>>, &str)], open: &dyn Fn(&Draft) -> bool) -> Vec<Draft> {
    let gates: HashSet<u32> = d.iter().filter(|e| !e.hours.is_empty()).flat_map(|e| [e.a, e.b]).collect();
    // Where a path leaves a street or sidewalk the park begins, even if both lie on its area.
    let outside: HashSet<u32> = d.iter().filter(|e| open(e) && e.r.flags & flag::CROSSING == 0).flat_map(|e| [e.a, e.b]).collect();
    let boxes: Vec<[i32; 4]> = areas
        .iter()
        .map(|(r, _)| r.iter().flatten().fold([i32::MAX, i32::MAX, i32::MIN, i32::MIN], |b, p| [b[0].min(p.lat), b[1].min(p.lon), b[2].max(p.lat), b[3].max(p.lon)]))
        .collect();
    let mut out = Vec::with_capacity(d.len());
    for e in d {
        // Segment, fraction of it, hours.
        let mut cuts: Vec<(usize, f64, &str)> = vec![];
        if !gates.contains(&e.a) && !gates.contains(&e.b) {
            for ((rings, spec), b) in areas.iter().zip(&boxes) {
                let near = |f: fn(&Node) -> i32, lo: i32, hi: i32| e.pts.iter().any(|p| f(p) >= lo) && e.pts.iter().any(|p| f(p) <= hi);
                if !near(|p| p.lat, b[0], b[2]) || !near(|p| p.lon, b[1], b[3]) || open(&e) {
                    continue;
                }
                let within = |p: Node| inside(rings, p) && rings.iter().flat_map(|r| r.windows(2)).all(|w| project(deg(p), deg(w[0]), deg(w[1])).1 > FENCE_M);
                let mut was = within(e.pts[0]) && !outside.contains(&e.a);
                for (i, w) in e.pts.windows(2).enumerate() {
                    let n = (dist(deg(w[0]), deg(w[1])) / 5.0).ceil().max(2.0);
                    for k in 1..=n as usize {
                        let (mut lo, mut hi) = ((k - 1) as f64 / n, k as f64 / n);
                        let end = i + 2 == e.pts.len() && k == n as usize && outside.contains(&e.b);
                        if (within(mix(w[0], w[1], hi)) && !end) == was {
                            continue;
                        }
                        for _ in 0..6 {
                            let t = (lo + hi) / 2.0;
                            if within(mix(w[0], w[1], t)) == was { lo = t } else { hi = t }
                        }
                        cuts.push((i, hi, spec));
                        was = !was;
                    }
                }
            }
        }
        cuts.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.total_cmp(&b.1)));
        let (mut from, mut pts, mut sig, mut flags) = (e.a, vec![e.pts[0]], vec![e.sig[0]], e.r.flags);
        for i in 1..e.pts.len() {
            for (_, t, spec) in cuts.iter().filter(|c| c.0 == i - 1) {
                let x = mix(e.pts[i - 1], e.pts[i], *t);
                let mid = nodes.len() as u32;
                nodes.extend([x, x]);
                pts.push(x);
                sig.push(0);
                // The lights stay at the ends where they are.
                let r = |flags| Rules { flags, ..e.r };
                out.push(Draft { a: from, b: mid, pts: std::mem::replace(&mut pts, vec![x]), sig: std::mem::replace(&mut sig, vec![0]), r: r(flags & !flag::SIGNAL_B), ..e.clone() });
                flags &= !flag::SIGNAL_A;
                out.push(Draft { a: mid, b: mid + 1, pts: vec![x, x], sig: vec![0, 0], r: r(flags & !flag::SIGNAL_B), hours: (*spec).into(), ..e.clone() });
                from = mid + 1;
            }
            pts.push(e.pts[i]);
            sig.push(e.sig[i]);
        }
        out.push(Draft { a: from, pts, sig, r: Rules { flags, ..e.r }, ..e });
    }
    out
}

/// Nodes, mapping OSM node → node, and raw edges.
fn drafts(o: &Osm, src: &[Src], land: Land, new_nodes: &[Node]) -> (Vec<Node>, HashMap<i64, u32>, Vec<Draft>) {
    let mut marks: HashMap<i64, (u16, u8)> = HashMap::new();
    for (id, _, t) in &o.nodes {
        let m = (barrier(t), signal(t));
        if m != (0, 0) {
            marks.insert(*id, m);
        }
    }
    let timed: HashMap<i64, &str> = o.nodes.iter().filter_map(|n| Some((n.0, timed_gate(&n.2)?))).collect();
    // How many line ends hang on each node? Two = simply passing through.
    let mut uses: Vec<i64> = vec![];
    for s in src.iter().filter(|s| !s.ferry) {
        for r in &s.runs {
            let closed = r[0] == r[r.len() - 1];
            uses.extend(&r[usize::from(closed)..]);
        }
    }
    uses.par_sort_unstable();
    let count = |id: i64| uses.partition_point(|&x| x <= id) - uses.partition_point(|&x| x < id);
    // The same without pure car ways: they must not change the urban situation of the other ways.
    let mut others: Vec<i64> = src
        .iter()
        .filter(|s| !s.ferry && rules(s.tags, land, 0).is_some_and(|r| r.access & !(bit::CARS | bit::CARS << bit::BACK) != 0))
        .flat_map(|s| s.runs.iter().flat_map(|r| &r[usize::from(r[0] == r[r.len() - 1])..]).copied())
        .collect();
    others.par_sort_unstable();
    let junction = |id: i64| others.partition_point(|&x| x <= id) - others.partition_point(|&x| x < id) >= 2;

    let mut nodes: Vec<Node> = vec![];
    let mut index: HashMap<i64, u32> = HashMap::new();
    let mut d: Vec<Draft> = vec![];
    let none = Rules { access: 0, class: Class::Path, surface: longcut_core::format::Surface::Paved, sac: 0, flags: 0, speed: [0; 2] };
    let new = |a, b, pts, sig, src, block| Draft { a, b, pts, zone: vec![], sig, src, block, keep: u16::MAX, r: none, name: String::new(), hours: String::new(), up: 0.0, down: 0.0 };
    // Negative IDs are the nodes added for beaches.
    let pos = |id: i64| if id < 0 { new_nodes[(-1 - id) as usize] } else { o.coord(id).expect("runs contain only known nodes") };
    let allowed: Vec<u16> = src.iter().map(|s| if s.ferry { access::ferry(s.tags).map_or(0, |r| r.access) } else { 0 }).collect();
    for (k, keep, run) in crossings(src, &allowed, &|id| count(id) > 0) {
        let pts: Vec<Node> = run.iter().map(|&i| pos(i)).collect();
        let (a, b) = (at(run[0], &mut nodes, &mut index, pts[0]), at(run[run.len() - 1], &mut nodes, &mut index, pts[pts.len() - 1]));
        d.push(Draft { keep, ..new(a, b, pts, vec![0; run.len()], k, 0) });
    }
    for (k, s) in src.iter().enumerate().filter(|s| !s.1.ferry) {
        let k = k as u32;
        for r in &s.runs {
            let mut start = 0;
            // Piece as it would be split without car ways and car bollards: (start in `r`, first edge).
            let mut zone = (0, d.len());
            for i in 1..r.len() {
                let last = i == r.len() - 1;
                let shut = |id: i64| marks.get(&id).map_or(0, |m| m.0);
                if !last && count(r[i]) < 2 && shut(r[i]) == 0 && !timed.contains_key(&r[i]) {
                    continue;
                }
                let part = &r[start..=i];
                start = i;
                let pts: Vec<Node> = part.iter().map(|&i| pos(i)).collect();
                if metres(&pts) < 0.05 {
                    // Duplicate points: only merge, else the network would break here.
                    if part[0] != part[part.len() - 1] {
                        d.push(new(at(part[0], &mut nodes, &mut index, pts[0]), at(part[part.len() - 1], &mut nodes, &mut index, pts[pts.len() - 1]), vec![pts[0], pts[pts.len() - 1]], vec![0, 0], k, 0));
                    }
                    continue;
                }
                let sig: Vec<u8> = part.iter().map(|i| marks.get(i).map_or(0, |m| m.1)).collect();
                // Before a gate the edge ends at its own copy of the node.
                let mut end = |id: i64, p: Node, first: bool| {
                    let block = shut(id);
                    let lonely = count(id) == 1 && (id == r[0] || id == r[r.len() - 1]);
                    let spec = timed.get(&id);
                    if block == 0 && spec.is_none() || lonely {
                        return at(id, &mut nodes, &mut index, p);
                    }
                    nodes.push(p);
                    let copy = nodes.len() as u32 - 1;
                    // If the gate blocks everything, the piece is dropped later.
                    let mid = at(id, &mut nodes, &mut index, p);
                    // In the way's direction, else the piece blocks passage on one-ways.
                    let (from, to) = if first { (mid, copy) } else { (copy, mid) };
                    d.push(Draft { hours: spec.map_or(String::new(), |s| (*s).into()), ..new(from, to, vec![p, p], vec![0, 0], k, block) });
                    copy
                };
                let (a, b) = (end(part[0], pts[0], true), end(part[part.len() - 1], pts[pts.len() - 1], false));
                // Closed loops need a second node, else they are not a way.
                let pieces = split(&pts, &sig, if a == b { 2 } else { 1 });
                let n = pieces.len();
                let mut from = a;
                for (j, (p, s)) in pieces.into_iter().enumerate() {
                    let to = if j + 1 == n {
                        b
                    } else {
                        nodes.push(p[p.len() - 1]);
                        nodes.len() as u32 - 1
                    };
                    d.push(new(from, to, p, s, k, 0));
                    from = to;
                }
                if last || junction(r[i]) || shut(r[i]) & !bit::CARS != 0 {
                    let cars_only = |&id: &i64| (shut(id) != 0 || timed.contains_key(&id)) && shut(id) & !bit::CARS == 0;
                    if r[zone.0..=i].iter().any(cars_only) || r[zone.0 + 1..i].iter().any(|&id| count(id) >= 2) {
                        let whole: Vec<Node> = r[zone.0..=i].iter().map(|&i| pos(i)).collect();
                        for e in d[zone.1..].iter_mut().filter(|e| e.block & !bit::CARS == 0) {
                            e.zone.clone_from(&whole);
                        }
                    }
                    zone = (i, d.len());
                }
            }
        }
        let class = tag(s.tags, "highway").unwrap_or("");
        let ring = !s.runs.is_empty() && s.runs.iter().all(|r| r.len() > 3 && r[0] == r[r.len() - 1]);
        let plaza = ring && (tag(s.tags, "area") == Some("yes") || tag(s.tags, "type") == Some("multipolygon"));
        if plaza && matches!(class, "pedestrian" | "footway" | "path") {
            for (a, b) in across(s, &|id| count(id) > 1, &pos) {
                let (p, q) = (pos(a), pos(b));
                for (x, y) in [(a, p), (b, q)] {
                    at(x, &mut nodes, &mut index, y);
                }
                let ends = (index[&a], index[&b]);
                let mut from = ends.0;
                let pieces = split(&[p, q], &[0, 0], 1);
                let n = pieces.len();
                for (j, (p, s)) in pieces.into_iter().enumerate() {
                    let to = if j + 1 == n {
                        ends.1
                    } else {
                        nodes.push(p[1]);
                        nodes.len() as u32 - 1
                    };
                    d.push(new(from, to, p, s, k, 0));
                    from = to;
                }
            }
        }
    }
    (nodes, index, d)
}

/// Ferries as one edge per crossing from pier to pier: every ferry edge costs a waiting time,
/// so forks of the lines in the middle of the water must not become edges of their own.
fn crossings(src: &[Src], allowed: &[u16], pier: &dyn Fn(i64) -> bool) -> Vec<(u32, u16, Vec<i64>)> {
    let mut near: HashMap<i64, Vec<(i64, u32)>> = HashMap::new();
    for (k, s) in src.iter().enumerate().filter(|s| s.1.ferry) {
        for w in s.runs.iter().flat_map(|r| r.windows(2)) {
            near.entry(w[0]).or_default().push((w[1], k as u32));
            near.entry(w[1]).or_default().push((w[0], k as u32));
        }
    }
    let mut starts: Vec<i64> = near.keys().copied().filter(|&n| pier(n)).collect();
    starts.sort_unstable();
    let mut out = vec![];
    for a in starts {
        // Breadth-first search: the lines are drawn evenly coarse, few points = short way.
        let mut via: HashMap<i64, (i64, u32, u16)> = HashMap::from([(a, (a, 0, u16::MAX))]);
        let mut queue = std::collections::VecDeque::from([a]);
        while let Some(n) = queue.pop_front() {
            if n != a && pier(n) {
                if n > a {
                    let (mut run, mut at) = (vec![n], n);
                    while at != a {
                        at = via[&at].0;
                        run.push(at);
                    }
                    out.push((via[&n].1, via[&n].2, run));
                }
                continue;
            }
            let so_far = via[&n].2;
            for &(m, k) in &near[&n] {
                via.entry(m).or_insert_with(|| {
                    queue.push_back(m);
                    (n, k, so_far & allowed[k as usize])
                });
            }
        }
    }
    out
}

fn at(id: i64, nodes: &mut Vec<Node>, index: &mut HashMap<i64, u32>, p: Node) -> u32 {
    match index.entry(id) {
        Entry::Occupied(e) => *e.get(),
        Entry::Vacant(e) => {
            nodes.push(p);
            *e.insert(nodes.len() as u32 - 1)
        }
    }
}

fn inside(rings: &[Vec<Node>], p: Node) -> bool {
    let mut c = false;
    for r in rings {
        for w in r.windows(2) {
            let (a, b) = (w[0], w[1]);
            if (a.lat > p.lat) != (b.lat > p.lat) {
                let x = a.lon as f64 + (p.lat - a.lat) as f64 / (b.lat - a.lat) as f64 * (b.lon - a.lon) as f64;
                c ^= x > p.lon as f64;
            }
        }
    }
    c
}

/// Shortcuts across a square: between all accesses as far as the straight line stays on the area.
/// Left out is whatever is at most 10 % longer over existing connections.
fn across(s: &Src, joined: &dyn Fn(i64) -> bool, pos: &dyn Fn(i64) -> Node) -> Vec<(i64, i64)> {
    let rings: Vec<Vec<Node>> = s.runs.iter().map(|r| r.iter().map(|&i| pos(i)).collect()).collect();
    let mut gates: Vec<(i64, Node, usize, f64)> = vec![];
    for (k, r) in s.runs.iter().enumerate() {
        let mut m = 0.0;
        for i in 0..r.len() - 1 {
            if joined(r[i]) {
                gates.push((r[i], rings[k][i], k, m));
            }
            m += dist(deg(rings[k][i]), deg(rings[k][i + 1]));
        }
    }
    // shortcut: at most 80 accesses per square, more only once a square visibly suffers from it.
    let step = gates.len().div_ceil(80).max(1);
    let gates: Vec<_> = gates.into_iter().step_by(step).collect();
    let n = gates.len();
    let mut far = vec![f64::INFINITY; n * n];
    let mut pairs = vec![];
    for i in 0..n {
        far[i * n + i] = 0.0;
        for j in 0..n {
            if gates[i].2 == gates[j].2 && i != j {
                let around = metres(&rings[gates[i].2]);
                let m = (gates[i].3 - gates[j].3).abs();
                far[i * n + j] = m.min(around - m);
            }
            if i < j {
                pairs.push((dist(deg(gates[i].1), deg(gates[j].1)), i, j));
            }
        }
    }
    pairs.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut out = vec![];
    for (l, i, j) in pairs {
        if l < 1.0 || far[i * n + j] <= 1.1 * l {
            continue;
        }
        let steps = (l / 2.0).ceil().max(2.0) as usize;
        if !(1..steps).all(|k| inside(&rings, mix(gates[i].1, gates[j].1, k as f64 / steps as f64))) {
            continue;
        }
        out.push((gates[i].0, gates[j].0));
        for x in 0..n {
            let via = (far[x * n + i] + l).min(f64::INFINITY);
            let back = far[x * n + j] + l;
            for y in 0..n {
                let m = (via + far[j * n + y]).min(back + far[i * n + y]);
                if m < far[x * n + y] {
                    far[x * n + y] = m;
                }
            }
        }
    }
    out
}

/// Names: own, else number; sidewalks and cycleways without a name are called like the road next to them.
fn names(src: &[Src], d: &mut [Draft]) {
    for e in d.iter_mut() {
        let t = src[e.src as usize].tags;
        let v = |k| tag(t, k).filter(|v| !v.is_empty());
        e.name = v("name").or_else(|| v("is_sidepath:of:name")).or_else(|| v("street:name")).or_else(|| v("ref")).unwrap_or("").to_string();
    }
    const CELL: i32 = 5000; // 0.0005° ≈ 55 m north-south
    let cell = |p: Node| (p.lat.div_euclid(CELL), p.lon.div_euclid(CELL));
    let mut grid: HashMap<(i32, i32), Vec<(u32, u32)>> = HashMap::new();
    for (i, e) in d.iter().enumerate() {
        if road(e.r.class) && !matches!(e.r.class, Class::Service | Class::Motorway) && !e.name.is_empty() {
            for (j, w) in e.pts.windows(2).enumerate() {
                let (a, b) = (cell(w[0]), cell(w[1]));
                for y in a.0.min(b.0)..=a.0.max(b.0) {
                    for x in a.1.min(b.1)..=a.1.max(b.1) {
                        grid.entry((y, x)).or_default().push((i as u32, j as u32));
                    }
                }
            }
        }
    }
    let found: Vec<Option<String>> = d
        .par_iter()
        .map(|e| {
            let foot = matches!(e.r.class, Class::Footway | Class::Path | Class::Cycleway);
            if !e.name.is_empty() || !foot || e.r.flags & flag::CROSSING != 0 || e.block != 0 || !e.hours.is_empty() || src[e.src as usize].beach {
                return None;
            }
            let tagged = e.r.flags & flag::SIDEPATH != 0;
            let len = metres(&e.pts);
            if !tagged && len < 15.0 {
                return None;
            }
            let reach = if tagged { 30.0 } else { 18.0 };
            // All samples must have the same road running parallel next to them.
            let mut names: Option<HashMap<&str, f64>> = None;
            for t in [0.15, 0.5, 0.85] {
                let (p, back, on) = (point(&e.pts, t), point(&e.pts, (t - 0.1f64).max(0.0)), point(&e.pts, t + 0.1));
                let dir = bearing(back, on);
                let c = cell(p);
                let mut here: HashMap<&str, f64> = HashMap::new();
                for (y, x) in (-1..=1).flat_map(|y| (-1..=1).map(move |x| (y, x))) {
                    for &(i, j) in grid.get(&(c.0 + y, c.1 + x)).into_iter().flatten() {
                        let r = &d[i as usize];
                        let (a, b) = (r.pts[j as usize], r.pts[j as usize + 1]);
                        let turn = (bearing(a, b) - dir + 360.0) % 180.0;
                        let (_, off) = project(deg(p), deg(a), deg(b));
                        if off <= reach && !(25.0..=155.0).contains(&turn) {
                            let m = here.entry(&r.name).or_insert(off);
                            *m = m.min(off);
                        }
                    }
                }
                names = Some(match names {
                    None => here,
                    Some(old) => old.into_iter().filter_map(|(n, o)| here.get(n).map(|h| (n, o + h))).collect(),
                });
            }
            names?.into_iter().min_by(|a, b| a.1.total_cmp(&b.1).then(a.0.cmp(b.0))).map(|n| n.0.to_string())
        })
        .collect();
    for (e, n) in d.iter_mut().zip(found) {
        if let Some(n) = n {
            e.name = n;
            e.r.flags |= flag::SIDEPATH;
        }
    }
}

/// Elevation meters. Node heights are smoothed along the network; bridges, tunnels and ferries
/// run straight between their ends.
fn climbs(nodes: &[Node], d: &mut [Draft], env: &Env, beach: &dyn Fn(&Draft) -> bool) {
    let over = |e: &Draft| e.r.flags & (flag::BRIDGE | flag::TUNNEL | flag::FERRY) != 0;
    let mut ground: Vec<f64> = nodes.par_iter().map(|&p| env.ground(p) as f64).collect();
    let mut firm = vec![false; nodes.len()];
    let mut near: Vec<Vec<(u32, f64)>> = vec![vec![]; nodes.len()];
    // Beaches leave the heights of everything else as they are.
    for e in d.iter().filter(|e| !beach(e)) {
        let m = metres(&e.pts).max(0.1);
        near[e.a as usize].push((e.b, m));
        near[e.b as usize].push((e.a, m));
        if !over(e) {
            firm[e.a as usize] = true;
            firm[e.b as usize] = true;
        }
    }
    let raw = ground.clone();
    let mean = |h: &[f64], i: usize, pull: f64, short: &dyn Fn(f64) -> f64| {
        let (mut s, mut w) = (raw[i] * pull, pull);
        for &(j, m) in &near[i] {
            s += h[j as usize] * short(m);
            w += short(m);
        }
        if w > 0.0 { s / w } else { raw[i] }
    };
    for _ in 0..8 {
        ground = (0..nodes.len()).into_par_iter().map(|i| if firm[i] { mean(&ground, i, 1.0, &|m| (30.0 / m).min(1.0)) } else { ground[i] }).collect();
    }
    // Average floating nodes (mid-bridge) from their neighbors until it settles.
    let loose: Vec<usize> = (0..nodes.len()).filter(|&i| !firm[i]).collect();
    for _ in 0..500 {
        for &i in &loose {
            ground[i] = mean(&ground, i, 0.0, &|m| 1.0 / m);
        }
    }
    d.par_iter_mut().for_each(|e| {
        let len = metres(&e.pts);
        let (ha, hb) = (ground[e.a as usize], ground[e.b as usize]);
        let mut h = vec![ha, hb];
        let n = (len / 25.0).round() as usize;
        if !over(e) && n >= 3 {
            let g: Vec<f64> = (0..=n).map(|i| env.ground(point(&e.pts, i as f64 / n as f64)) as f64).collect();
            let fix = |i: usize| (ha - g[0]) * (1.0 - i as f64 / n as f64) + (hb - g[n]) * i as f64 / n as f64;
            let even: Vec<f64> = (0..=n).map(|i| g[i.saturating_sub(1)..=(i + 1).min(n)].iter().sum::<f64>() / g[i.saturating_sub(1)..=(i + 1).min(n)].len() as f64 + fix(i)).collect();
            h = even;
            h[0] = ha;
            h[n] = hb;
        }
        (e.up, e.down) = updown(&h, len);
    });
}

/// Ups and downs of a height profile without noise: swings below 2 m and slopes below 1 % do not count.
fn updown(h: &[f64], len: f64) -> (f64, f64) {
    let (mut up, mut down) = (0.0, 0.0);
    let mut keep = vec![h[0]];
    for &x in &h[1..h.len() - 1] {
        let last = keep[keep.len() - 1];
        let rising = keep.len() < 2 || last >= keep[keep.len() - 2];
        // Keep going in the same direction, else count a reversal as real only from 2 m on.
        if keep.len() > 1 && (x >= last) == rising {
            *keep.last_mut().expect("not empty") = x;
        } else if (x - last).abs() >= 2.0 {
            keep.push(x);
        }
    }
    keep.push(h[h.len() - 1]);
    for w in keep.windows(2) {
        let s = w[1] - w[0];
        if s > 0.0 { up += s } else { down -= s }
    }
    if up.max(down) < 0.01 * len { (0.0, 0.0) } else { (up, down) }
}

fn assemble(nodes: &[Node], d: Vec<Draft>) -> Raw {
    let mut raw = Raw { nodes: nodes.to_vec(), ..Raw::default() };
    raw.add_string("");
    let mut seen: HashMap<String, u32> = HashMap::new();
    for e in d {
        let geom = raw.geom.len() as u32;
        raw.geom.extend(&e.pts[1..e.pts.len() - 1]);
        let name = match seen.get(&e.name) {
            Some(n) => *n,
            None => {
                let n = raw.add_string(&e.name);
                seen.insert(e.name, n);
                n
            }
        };
        let dm = |m: f64| (m * 10.0).round();
        raw.edges.push(Edge {
            a: e.a,
            b: e.b,
            len_dm: dm(metres(&e.pts)).max(1.0) as u32,
            geom,
            name,
            up_dm: dm(e.up) as u16,
            down_dm: dm(e.down) as u16,
            class: e.r.class as u8,
            surface: e.r.surface as u8,
            access: e.r.access,
            sac: e.r.sac,
            flags: e.r.flags,
            speed: e.r.speed,
            ..Edge::default()
        });
    }
    raw.link();
    raw
}

/// Removes per profile the access to networks you cannot get out of or into.
fn islands(raw: &mut Raw) {
    let m = raw.edges.len() - 1;
    let mut good: Vec<Vec<[bool; 2]>> = vec![];
    // The fourth pass checks the e-scooter under the rules from 2027.
    let passes = [("foot", Profile::Foot, 0), ("bike", Profile::Bike, 0), ("E-Scooter", Profile::Scooter, 0), ("E-Scooter from 2027", Profile::Scooter, flag::SCOOTER_CUTOFF), ("car", Profile::Car, 0)];
    for (label, profile, time) in passes {
        let ctx = Ctx::new(profile, Taste::default(), time, [0.0, 0.0]);
        let ok = |e: &Edge, rev: bool| ctx.allowed(e, rev);
        let comp = longcut_core::format::components(raw, &ok);
        let mut size: HashMap<u32, f64> = HashMap::new();
        let mut total = 0.0;
        for e in &raw.edges[..m] {
            if ok(e, false) || ok(e, true) {
                total += e.len_dm as f64 / 1e4;
                if comp[e.a as usize] == comp[e.b as usize] {
                    *size.entry(comp[e.a as usize]).or_default() += e.len_dm as f64 / 10.0;
                }
            }
        }
        let mut big: Vec<(f64, u32)> = size.iter().map(|(c, m)| (*m, *c)).collect();
        big.sort_by(|a, b| b.0.total_cmp(&a.0));
        let kept: HashSet<u32> = big.iter().enumerate().filter(|(i, c)| *i == 0 || c.0 >= ISLAND_M).map(|(_, c)| c.1).collect();
        let g: Vec<[bool; 2]> = raw.edges[..m]
            .iter()
            .map(|e| {
                let joined = comp[e.a as usize] == comp[e.b as usize] && kept.contains(&comp[e.a as usize]);
                [joined && ok(e, false), joined && ok(e, true)]
            })
            .collect();
        let left: f64 = raw.edges[..m].iter().zip(&g).filter(|(_, g)| g[0] || g[1]).map(|(e, _)| e.len_dm as f64 / 1e4).sum();
        let km: Vec<String> = big.iter().take(8).map(|b| format!("{:.1}", b.0 / 1000.0)).collect();
        eprintln!("{label}: {left:.0} of {total:.0} km in the network; largest parts (km): {}", km.join(", "));
        good.push(g);
    }
    for (i, e) in raw.edges[..m].iter_mut().enumerate() {
        for (rev, shift) in [(0, 0), (1, bit::BACK)] {
            let a = e.access >> shift & bit::DIR;
            let [foot, bike, scooter, later, car] = [0, 1, 2, 3, 4].map(|p| good[p][i][rev]);
            let mut k = a;
            if !foot {
                k &= !bit::FOOT;
            }
            if !bike {
                k &= !bit::BIKE;
            }
            if !scooter {
                k &= !bit::SCOOTER;
            }
            // Pushing applies to both vehicles: drop it only once neither needs it any more.
            if !scooter && !later && (!bike || a & bit::BIKE != 0) {
                k &= !bit::PUSH;
            }
            if !car {
                k &= !bit::CARS;
                e.speed[rev] = 0;
            }
            if a & bit::BIKE != 0 && !later {
                e.flags &= !flag::SCOOTER_LATER;
            }
            e.access = e.access & !(bit::DIR << shift) | k << shift;
        }
    }
}

/// Position on the Hilbert curve: neighbors on the map also lie together in the file.
fn hilbert(mut x: u32, mut y: u32) -> u64 {
    let mut d = 0u64;
    for s in (0..16).rev().map(|i| 1u32 << i) {
        let (rx, ry) = ((x & s != 0) as u32, (y & s != 0) as u32);
        d += (s as u64) * (s as u64) * ((3 * rx) ^ ry) as u64;
        if ry == 0 {
            if rx == 1 {
                (x, y) = (65535 - x, 65535 - y);
            }
            std::mem::swap(&mut x, &mut y);
        }
    }
    d
}

/// Throws away the unusable and sorts nodes and edges spatially.
/// Also: new number per old node (`u32::MAX` = dropped) and old number per new edge.
fn compact(old: Raw) -> (Raw, Vec<u32>, Vec<usize>) {
    let m = old.edges.len() - 1;
    let mut used = vec![false; old.nodes.len()];
    for e in old.edges[..m].iter().filter(|e| e.access != 0) {
        used[e.a as usize] = true;
        used[e.b as usize] = true;
    }
    let lo = |f: fn(&Node) -> i32| old.nodes.iter().map(f).min().unwrap_or(0);
    let hi = |f: fn(&Node) -> i32| old.nodes.iter().map(f).max().unwrap_or(0);
    let (south, west) = (lo(|n| n.lat), lo(|n| n.lon));
    let span = (hi(|n| n.lat) - south).max(hi(|n| n.lon) - west).max(1) as i64;
    let mut order: Vec<(u64, u32)> = (0..old.nodes.len() as u32)
        .filter(|&i| used[i as usize])
        .map(|i| {
            let n = old.nodes[i as usize];
            let f = |v: i32| (v as i64 * 65535 / span) as u32;
            (hilbert(f(n.lon - west), f(n.lat - south)), i)
        })
        .collect();
    order.sort_unstable();
    let mut to = vec![u32::MAX; old.nodes.len()];
    for (new, (_, i)) in order.iter().enumerate() {
        to[*i as usize] = new as u32;
    }
    let mut edges: Vec<usize> = (0..m).filter(|&i| old.edges[i].access != 0).collect();
    edges.sort_by_key(|&i| {
        let (a, b) = (to[old.edges[i].a as usize], to[old.edges[i].b as usize]);
        (a.min(b), a.max(b), i)
    });
    let mut raw = Raw { nodes: order.iter().map(|(_, i)| old.nodes[*i as usize]).collect(), strings: old.strings.clone(), ..Raw::default() };
    for &i in &edges {
        let e = old.edges[i];
        let geom = raw.geom.len() as u32;
        raw.geom.extend(&old.geom[e.geom as usize..old.edges[i + 1].geom as usize]);
        raw.edges.push(Edge { a: to[e.a as usize], b: to[e.b as usize], geom, ..e });
    }
    raw.link();
    (raw, to, edges)
}

/// Features and beauty, averaged over several points per edge.
fn paint(raw: &mut Raw, env: &Env, model: &Model) {
    let m = raw.edges.len() - 1;
    let done: Vec<([u8; feat::COUNT], u8, bool)> = (0..m)
        .into_par_iter()
        .map(|i| {
            let e = &raw.edges[i];
            let mut pts = vec![raw.nodes[e.a as usize]];
            pts.extend(&raw.geom[e.geom as usize..raw.edges[i + 1].geom as usize]);
            pts.push(raw.nodes[e.b as usize]);
            let n = (e.len_dm as usize / 600 + 1).min(7);
            let all: Vec<Sample> = (0..n).map(|k| env.at(point(&pts, (k as f64 + 0.5) / n as f64))).collect();
            let f = std::array::from_fn(|j| (all.iter().map(|s| s.feat[j] as u32).sum::<u32>() as f32 / n as f32).round() as u8);
            let beauty = (all.iter().map(|s| model.beauty(s) as u32).sum::<u32>() as f32 / n as f32).round() as u8;
            let at = e.name as usize;
            let len = u16::from_le_bytes([raw.strings[at], raw.strings[at + 1]]) as usize;
            let name = String::from_utf8_lossy(&raw.strings[at + 2..at + 2 + len]).to_lowercase();
            let class = Class::from_u8(e.class);
            let shore = f[feat::SEA].max(f[feat::WATER]) >= 130;
            let walk = !road(class) && !matches!(class, Class::Steps | Class::Ferry | Class::Track) || class == Class::LivingStreet;
            let grand = promenade(&name) || shore && (class == Class::Pedestrian || ["passeig", "paseo", "ufer", "strand", "kai"].iter().any(|k| name.contains(k)));
            (f, beauty, walk && grand && shore && e.surface != Surface::Sand as u8)
        })
        .collect();
    for (e, (f, beauty, grand)) in raw.edges.iter_mut().zip(done) {
        e.f = f;
        e.beauty = beauty;
        if grand {
            e.flags |= flag::PROMENADE;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tags(t: &[(&str, &str)]) -> Tags {
        t.iter().map(|(k, v)| ((*k).into(), (*v).into())).collect()
    }

    /// Junction at node 0 with four arms; edge i belongs to way 10 + i.
    fn cross(kind: &str, from: i64, to: i64) -> Vec<(u32, u32)> {
        let mut raw = Raw { nodes: vec![Node::default(); 5], ..Raw::default() };
        for i in 0..4 {
            raw.edges.push(Edge { a: 0, b: i + 1, ..Edge::default() });
        }
        raw.link();
        let mut o = Osm::default();
        let member = |id, role: &str| (id, role.into());
        o.rels.push(Rel { id: 1, tags: tags(&[("type", "restriction"), ("restriction", kind)]), ways: vec![member(from, "from"), member(to, "to")], nodes: vec![member(100, "via")] });
        let (bans, skipped) = restrictions(&o, &raw, &[10, 11, 12, 13], &|id| (id == 100).then_some(0));
        assert_eq!(skipped, 0);
        bans.iter().map(|b| (b.from & !REV, b.to & !REV)).collect()
    }

    /// Three piers whose lines meet in the middle of the water.
    #[test]
    fn one_edge_per_crossing() {
        let none = vec![];
        let src: Vec<Src> = [vec![1, 9], vec![2, 9], vec![3, 8, 9]].into_iter().map(|run| Src { id: 0, tags: &none, ferry: true, beach: false, runs: vec![run] }).collect();
        let got = crossings(&src, &[11, 11, 1], &|id| id < 8);
        // One edge per pair; over the foot-only line only the pedestrian is left.
        assert_eq!(got.iter().map(|c| (c.2[c.2.len() - 1], c.2[0], c.1)).collect::<Vec<_>>(), [(1, 2, 11), (1, 3, 1), (2, 3, 1)]);
    }

    /// A bollard on a one-way must not interrupt it for bikes.
    #[test]
    fn gates_keep_the_direction() {
        let mut o = Osm::default();
        for (id, t) in [(1, &[][..]), (2, &[("barrier", "bollard")]), (3, &[])] {
            o.push_node(id, Node { lat: id as i32 * 1000, lon: 0 }, t);
        }
        let way = tags(&[("highway", "residential"), ("oneway", "yes")]);
        let src: Vec<Src> = [vec![1, 2], vec![2, 3]].into_iter().map(|run| Src { id: 0, tags: &way, ferry: false, beach: false, runs: vec![run] }).collect();
        let (_, index, d) = drafts(&o, &src, Land::De, &[]);
        // Follow every piece in storage direction: from 1 you have to arrive at 3.
        let mut seen = vec![index[&1]];
        let mut k = 0;
        while k < seen.len() {
            let here = seen[k];
            seen.extend(d.iter().filter(|e| e.a == here).map(|e| e.b));
            k += 1;
        }
        assert!(seen.contains(&index[&3]));
    }

    /// Ways as (tags, nodes) through what is in `o`; the pieces with hours as (start, spec).
    fn closing(o: &mut Osm, ways: &[(&[(&str, &str)], &[i64])]) -> Vec<(Node, String)> {
        for (i, (t, refs)) in ways.iter().enumerate() {
            o.ways.push(crate::osm::Way { id: i as i64 + 100, tags: tags(t), refs: refs.to_vec() });
        }
        let src = sources(o, Land::De);
        let (mut nodes, index, mut d) = drafts(o, &src, Land::De, &[]);
        d.iter_mut().for_each(|e| e.r = rules(src[e.src as usize].tags, Land::De, 0).unwrap());
        let length: f64 = d.iter().map(|e| metres(&e.pts)).sum();
        let d = borders(&mut nodes, d, &timed_areas(o), &|e| street(&src[e.src as usize], e.r.class, Land::De));
        assert!((d.iter().map(|e| metres(&e.pts)).sum::<f64>() - length).abs() < 0.1);
        // Nothing comes apart: every way still leads from its first to its last node, in this direction.
        for (k, s) in src.iter().enumerate() {
            let (mut at, end) = (index[&s.runs[0][0]], index[s.runs[0].last().unwrap()]);
            while at != end {
                at = d.iter().find(|e| e.src == k as u32 && e.a == at).unwrap().b;
            }
        }
        d.into_iter().filter(|e| !e.hours.is_empty()).map(|e| (e.pts[0], e.hours)).collect()
    }

    /// A gate in the middle of a way gets a short piece on each side that carries the hours and lets everyone through.
    #[test]
    fn gates_with_hours() {
        let at = |kind: &str| {
            let mut o = Osm::default();
            for (id, t) in [(1, &[][..]), (2, &[("barrier", kind), ("opening_hours", "09:00-21:00")]), (3, &[])] {
                o.push_node(id, Node { lat: 535_500_000 + id as i32 * 1000, lon: 100_000_000 }, t);
            }
            closing(&mut o, &[(&[("highway", "footway")], &[1, 2, 3])])
        };
        let piece = (Node { lat: 535_502_000, lon: 100_000_000 }, "09:00-21:00".to_string());
        assert_eq!(at("gate"), [piece.clone(), piece]);
        assert_eq!(at("lift_gate"), []);
    }

    /// A park 200 m wide, closed at night: 1–4 are its corners, 5 lies on the southern edge.
    #[test]
    fn parks_with_hours() {
        let p = |north: i32, east: i32| Node { lat: 535_500_000 + north * 90, lon: 100_000_000 + east * 151 };
        let ring = [("leisure", "park"), ("opening_hours", "08:00-20:00")];
        let run = |way: &[(&str, &str)], line: &[Node], gate: bool| {
            let mut o = Osm::default();
            for (i, n) in [p(0, 0), p(0, 200), p(200, 200), p(200, 0), p(0, 100)].iter().chain(line).enumerate() {
                let own: &[_] = if gate && i == 4 { &[("barrier", "gate"), ("opening_hours", "05:00-23:00")] } else { &[] };
                o.push_node(i as i64 + 1, *n, own);
            }
            let ids: Vec<i64> = [6, 5].into_iter().chain(7..6 + line.len() as i64).collect();
            closing(&mut o, &[(&ring, &[1, 5, 2, 3, 4, 1]), (way, &ids)])
        };
        let path = [("highway", "footway")];
        // From the street to a place inside: once, right behind the border. Once more on the way out.
        let near = |n: &Node, north: i32, east: i32| dist(deg(*n), deg(p(north, east))) < 1.0;
        let into = run(&path, &[p(-50, 100), p(100, 100)], false);
        assert!(into.len() == 1 && near(&into[0].0, 3, 100) && into[0].1 == "08:00-20:00", "{into:?}");
        let across = run(&path, &[p(-50, 100), p(250, 100)], false);
        assert!(across.len() == 2 && near(&across[1].0, 197, 100), "{across:?}");
        assert_eq!(run(&[("highway", "service")], &[p(-50, 100), p(100, 100)], false).len(), 1);
        // Along the fence, on a street or on its sidewalk nothing closes.
        assert_eq!(run(&path, &[p(-2, -50), p(2, 250)], false), []);
        assert_eq!(run(&[("highway", "residential")], &[p(-50, 100), p(100, 100)], false), []);
        assert_eq!(run(&[("highway", "footway"), ("footway", "sidewalk")], &[p(-50, 100), p(100, 100)], false), []);
        // From a sidewalk that already lies on the park's area.
        let mut o = Osm::default();
        for (i, n) in [p(0, 0), p(0, 200), p(200, 200), p(200, 0), p(6, -50), p(6, 100), p(6, 250), p(100, 100)].into_iter().enumerate() {
            o.push_node(i as i64 + 1, n, &[]);
        }
        let aside = closing(&mut o, &[(&ring, &[1, 2, 3, 4, 1]), (&[("highway", "footway"), ("footway", "sidewalk")], &[5, 6, 7]), (&path, &[8, 6])]);
        assert!(aside.len() == 1 && near(&aside[0].0, 6, 100), "{aside:?}");
        // The gate knows better than the park.
        let gate = run(&path, &[p(-50, 100), p(100, 100)], true);
        assert!(!gate.is_empty() && gate.iter().all(|g| near(&g.0, 0, 100) && g.1 == "05:00-23:00"), "{gate:?}");
        // Of a park at the edge of the extract only a hole is left: that is not the park.
        let mut o = Osm::default();
        for (i, n) in [p(0, 0), p(0, 200), p(200, 200), p(200, 0)].into_iter().enumerate() {
            o.push_node(i as i64 + 1, n, &[]);
        }
        o.ways.push(crate::osm::Way { id: 1, tags: vec![], refs: vec![1, 2, 3, 4, 1] });
        let mut park = |ways: &[(i64, &str)]| {
            o.rels = vec![crate::osm::Rel { id: 1, tags: tags(&ring), ways: ways.iter().map(|w| (w.0, w.1.into())).collect(), nodes: vec![] }];
            timed_areas(&o).len()
        };
        assert_eq!((park(&[(1, "outer")]), park(&[(1, "inner"), (2, "outer")])), (1, 0));
    }

    #[test]
    fn exits_and_destinations() {
        let mut raw = Raw { nodes: vec![Node::default(); 2], ..Raw::default() };
        raw.add_string("");
        raw.edges.push(Edge { a: 0, b: 1, access: bit::CAR, flags: flag::MOTORWAY_LINK, ..Edge::default() });
        let way = tags(&[("destination", "Kiel;Flensburg")]);
        signs(&mut raw, &[&way], &HashMap::from([(0, "27")]));
        let s = raw.signs[0];
        let text = |at: u32| {
            let at = at as usize;
            let len = u16::from_le_bytes([raw.strings[at], raw.strings[at + 1]]) as usize;
            String::from_utf8_lossy(&raw.strings[at + 2..at + 2 + len]).into_owned()
        };
        assert_eq!((raw.signs.len(), s.half, text(s.exit), text(s.dest)), (1, 0, "27".into(), "Kiel, Flensburg".into()));
    }

    #[test]
    fn turn_restrictions() {
        assert_eq!(cross("no_left_turn", 10, 11), [(0, 1)]);
        assert_eq!(cross("only_straight_on", 10, 12), [(0, 0), (0, 1), (0, 3)]);
        assert_eq!(cross("no_u_turn", 10, 10), [(0, 0)]);
        assert!(restriction(&tags(&[("type", "restriction"), ("restriction", "no_left_turn"), ("except", "bus;motorcar")])).is_none());
        assert!(restriction(&tags(&[("type", "restriction"), ("restriction:hgv", "no_left_turn")])).is_none());
        assert_eq!(restriction(&tags(&[("type", "restriction"), ("restriction:conditional", "no_u_turn @ (Mo-Fr 07:00-09:00)")])), Some((false, true)));
    }
}
