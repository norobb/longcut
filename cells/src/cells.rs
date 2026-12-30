//! Join cells using stable IDs. A native region and the global fallback never
//! share an ID space, so every corridor uses exactly one source.
use crate::{access::Land, rd5};
use longcut_core::api::LatLon;
use longcut_core::format::{Ban, Class, Edge, Graph, Hours, Node, Poi, REV, Raw, Sign, flag};
use longcut_core::route::{deg, project};
use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use serde_json::Value;

fn take<'a>(data: &mut &'a [u8], n: usize) -> Result<&'a [u8], ()> {
    let (a, b) = data.split_at_checked(n).ok_or(())?;
    *data = b;
    Ok(a)
}
fn read<T: bytemuck::Pod>(data: &mut &[u8]) -> Result<T, ()> {
    Ok(bytemuck::pod_read_unaligned(take(data, size_of::<T>())?))
}
fn text(data: &mut &[u8], raw: &mut Raw) -> Result<u32, ()> {
    let n: u16 = read(data)?;
    Ok(raw.add_string(std::str::from_utf8(take(data, n as usize)?).map_err(|_| ())?))
}

#[derive(Default)]
struct Native {
    nodes: HashMap<u32, u32>,
    edges: HashMap<u32, u32>,
}
impl Native {
    fn cell(&mut self, r: &mut Raw, mut data: &[u8]) -> Result<(), ()> {
        while !data.is_empty() {
            match read::<u8>(&mut data)? {
                1 => {
                    let id = read(&mut data)?;
                    let a: Node = read(&mut data)?;
                    let b: Node = read(&mut data)?;
                    let mut e: Edge = read(&mut data)?;
                    let mut node = |i, p| {
                        *self.nodes.entry(i).or_insert_with(|| {
                            r.nodes.push(p);
                            r.nodes.len() as u32 - 1
                        })
                    };
                    e.a = node(e.a, a);
                    e.b = node(e.b, b);
                    e.name = text(&mut data, r)?;
                    e.geom = r.geom.len() as u32;
                    let count = read::<u32>(&mut data)?;
                    for _ in 0..count {
                        r.geom.push(read(&mut data)?);
                    }
                    self.edges.insert(id, r.edges.len() as u32);
                    r.edges.push(e);
                }
                2 => r.bans.push(read::<Ban>(&mut data)?),
                3 => {
                    let mut poi = read::<Poi>(&mut data)?;
                    poi.name = text(&mut data, r)?;
                    r.pois.push(poi);
                }
                4 => {
                    let half = read(&mut data)?;
                    let exit = text(&mut data, r)?;
                    let dest = text(&mut data, r)?;
                    r.signs.push(Sign { half, exit, dest });
                }
                5 => {
                    let edge = read(&mut data)?;
                    let spec = text(&mut data, r)?;
                    r.hours.push(Hours { edge, spec });
                }
                _ => return Err(()),
            }
        }
        Ok(())
    }
    fn finish(self, r: &mut Raw) {
        let half = |h: u32| self.edges.get(&(h & !REV)).map(|&i| i | (h & REV));
        r.bans.retain_mut(|b| {
            let (Some(from), Some(to), Some(&via)) =
                (half(b.from), half(b.to), self.nodes.get(&b.via))
            else {
                return false;
            };
            *b = Ban { from, to, via };
            true
        });
        r.signs.retain_mut(|s| {
            let Some(i) = half(s.half) else { return false };
            s.half = i;
            true
        });
        r.signs.sort_unstable_by_key(|s| s.half);
        r.hours.retain_mut(|h| {
            let Some(&i) = self.edges.get(&h.edge) else { return false };
            h.edge = i;
            true
        });
        r.hours.sort_unstable_by_key(|h| h.edge);
        r.pois.sort_unstable_by_key(|p| p.lat);
    }
}

// Do not snap to a disconnected courtyard, service lane or platform. The
// native packer already prunes these. Retain the largest component plus any
// substantial independent networks that were separated by the crop.
fn prune(raw: &mut Raw, mode: u8) {
    use longcut_core::{
        api::{Profile, Taste},
        cost::Ctx,
        format::components,
    };
    let profile = match mode {
        1 => Profile::Bike,
        2 => Profile::Car,
        3 => Profile::Scooter,
        _ => Profile::Foot,
    };
    let ctx = Ctx::new(profile, Taste::default(), 0, [0., 0.]);
    let ok = |e: &Edge, rev| ctx.allowed(e, rev);
    let comp = components(raw, &ok);
    let mut length = vec![0u64; raw.nodes.len()];
    let edges = raw.edges.len() - 1;
    for e in &raw.edges[..edges] {
        let c = comp[e.a as usize];
        if c == comp[e.b as usize] && (ok(e, false) || ok(e, true)) {
            length[c as usize] += e.len_dm as u64;
        }
    }
    let limit = length.iter().max().copied().unwrap_or(0).min(50000);
    for e in &mut raw.edges[..edges] {
        let c = comp[e.a as usize];
        if c != comp[e.b as usize] || length[c as usize] < limit {
            e.access = 0;
        }
    }
}

/// `work` for every number below `n`, in order, shared between one thread per state. A single
/// state works here: wasm has no threads.
fn shared<S: Send, T: Send>(n: usize, states: &mut [S], work: impl Fn(usize, &mut S) -> Result<T, ()> + Sync) -> Result<Vec<T>, ()> {
    if let [state] = states {
        return (0..n).map(|i| work(i, state)).collect();
    }
    let (next, work) = (AtomicUsize::new(0), &work);
    let mut done = std::thread::scope(|s| {
        let threads: Vec<_> = states
            .iter_mut()
            .map(|state| {
                let next = &next;
                s.spawn(move || {
                    let mut done = vec![];
                    loop {
                        let i = next.fetch_add(1, Ordering::Relaxed);
                        if i >= n {
                            return done;
                        }
                        done.push((i, work(i, state)));
                    }
                })
            })
            .collect();
        // A panic in one of them is an error like any other bad section.
        threads.into_iter().try_fold(vec![], |mut all, t| {
            all.extend(t.join().map_err(|_| ())?);
            Ok::<_, ()>(all)
        })
    })?;
    done.sort_unstable_by_key(|d| d.0);
    done.into_iter().map(|d| d.1).collect()
}

const FAR: u32 = 1 << 31;
/// As `y`: this section holds no roads but gates and parks with opening hours, an Overpass answer (`out geom`).
const HOURS: u32 = u32::MAX;

/// What the packer bakes into a region, laid over roads from the net: a gate closes the way it stands on,
/// a park the paths within it. Streets stay open. An answer that cannot be read closes nothing.
fn timed(raw: &mut Raw, data: &[u8]) {
    let Ok(answer) = serde_json::from_slice::<Value>(data) else { return };
    let point = |p: &Value| Some([p["lat"].as_f64()?, p["lon"].as_f64()?]);
    let line = |p: &Value| p.as_array().into_iter().flatten().filter_map(point).collect::<Vec<LatLon>>();
    let around = |points: &[LatLon]| points.iter().fold([90., 180., -90., -180.], |b: [f64; 4], p| [b[0].min(p[0]), b[1].min(p[1]), b[2].max(p[0]), b[3].max(p[1])]);
    let apart = |a: &[f64; 4], b: &[f64; 4]| a[0] > b[2] || b[0] > a[2] || a[1] > b[3] || b[1] > a[3];
    // Gates as points, parks as outlines; a relation's members only close a ring together, which even-odd allows.
    let (mut gates, mut parks) = (vec![], vec![]);
    for x in answer["elements"].as_array().into_iter().flatten() {
        let Some(spec) = x["tags"]["opening_hours"].as_str().filter(|h| *h != "24/7") else { continue };
        let rings: Vec<Vec<LatLon>> = match x["type"].as_str() {
            Some("node") => {
                gates.extend(point(x).map(|p| (p, spec)));
                continue;
            }
            Some("way") => vec![line(&x["geometry"])],
            _ => x["members"].as_array().into_iter().flatten().map(|m| line(&m["geometry"])).collect(),
        };
        let all: Vec<LatLon> = rings.iter().flatten().copied().collect();
        parks.push((around(&all), rings, spec));
    }
    if gates.is_empty() && parks.is_empty() {
        return;
    }
    let inside = |rings: &[Vec<LatLon>], p: LatLon| {
        let crosses = |w: &&[LatLon]| (w[0][0] > p[0]) != (w[1][0] > p[0]) && w[0][1] + (p[0] - w[0][0]) / (w[1][0] - w[0][0]) * (w[1][1] - w[0][1]) > p[1];
        rings.iter().flat_map(|r| r.windows(2)).filter(crosses).count() % 2 == 1
    };
    let mut found = vec![];
    for i in 0..raw.edges.len().saturating_sub(1) {
        let e = raw.edges[i];
        let via = &raw.geom[e.geom as usize..raw.edges[i + 1].geom as usize];
        let points: Vec<LatLon> = [raw.nodes[e.a as usize]].iter().chain(via).chain([&raw.nodes[e.b as usize]]).map(|&n| deg(n)).collect();
        let near = around(&points);
        let near = [near[0] - 1e-4, near[1] - 1e-4, near[2] + 1e-4, near[3] + 1e-4];
        for &(at, spec) in &gates {
            if !apart(&near, &[at[0], at[1], at[0], at[1]]) && points.windows(2).any(|w| project(at, w[0], w[1]).1 < 2.0) {
                found.push((i as u32, spec));
            }
        }
        let class = Class::from_u8(e.class);
        use Class::*;
        if e.has(flag::FERRY) || matches!(class, LivingStreet | Residential | Unclassified | Tertiary | Secondary | Primary | Trunk | Motorway) {
            continue;
        }
        for (b, rings, spec) in &parks {
            // Every few metres, clear of the fence: a path along the outside is not in the park.
            let within = |p: LatLon| inside(rings, p) && rings.iter().flat_map(|r| r.windows(2)).all(|w| project(p, w[0], w[1]).1 > 3.0);
            let through = !apart(&near, b)
                && points.windows(2).any(|w| {
                    let n = (project(w[0], w[1], w[1]).1 / 5.0).ceil().max(1.0) as usize;
                    (0..n).any(|k| {
                        let t = (k as f64 + 0.5) / n as f64;
                        within([w[0][0] + (w[1][0] - w[0][0]) * t, w[0][1] + (w[1][1] - w[0][1]) * t])
                    })
                });
            if through {
                found.push((i as u32, spec));
            }
        }
    }
    for (edge, spec) in found {
        let spec = raw.add_string(spec);
        raw.hours.push(Hours { edge, spec });
    }
    raw.hours.sort_unstable_by_key(|h| h.edge);
}

pub fn build(mut data: &[u8]) -> Result<Graph, ()> {
    let native = read::<u8>(&mut data)? == 1;
    let country = std::str::from_utf8(take(&mut data, 2)?).map_err(|_| ())?;
    let mode: u8 = read(&mut data)?;
    let mut raw = Raw::default();
    raw.meta.id = "corridor".into();
    raw.meta.country = country.into();
    raw.meta.bbox = [-85., -180., 85., 180.];
    let mut local = Native::default();
    let mut world = rd5::Roads::default();
    let mut sections = vec![];
    let mut hours: &[u8] = &[];
    while !data.is_empty() {
        let x: u32 = read(&mut data)?;
        let y: u32 = read(&mut data)?;
        // The top bit of x: a section far from both ends, see `major`.
        let (x, far) = (x & !FAR, x & FAR != 0);
        let len: u32 = read(&mut data)?;
        let cell = take(&mut data, len as usize)?;
        if y == HOURS {
            hours = cell;
        } else if !cell.is_empty() {
            sections.push((x, y, far, cell));
        }
    }
    // About 370 bytes an edge in all: more than this and a phone kills the app. Dénia → Hamburg has 0.9 million.
    let full = |raw: &Raw| raw.edges.len() > 2_500_000 || raw.geom.len() > 12_000_000;
    if native {
        for (.., cell) in sections {
            local.cell(&mut raw, cell)?;
            if full(&raw) {
                return Err(());
            }
        }
    } else {
        let land = Land::from_iso(country);
        let turns = if mode == 3 { 1 } else { mode };
        let threads = std::thread::available_parallelism().map_or(1, |n| n.get().min(8));
        let mut memos: Vec<rd5::Memo> = (0..threads).map(|_| Default::default()).collect();
        // In batches: what is decoded but not yet added takes memory too.
        for batch in sections.chunks(32 * threads) {
            let decode = |i: usize, memo: &mut rd5::Memo| {
                let (x, y, far, cell) = batch[i];
                rd5::decode(cell, x, y, land, turns, far, memo)
            };
            for part in shared(batch.len(), &mut memos, decode)? {
                world.add(&mut raw, part);
                if full(&raw) {
                    return Err(());
                }
            }
        }
    }
    if native {
        local.finish(&mut raw);
    } else {
        world.finish(&mut raw);
    }
    raw.bans.sort_unstable_by_key(|b| (b.from, b.to));
    raw.link();
    timed(&mut raw, hours);
    if !native {
        prune(&mut raw, mode);
    }
    Graph::from_bytes(&raw.to_bytes()).map_err(|_| ())
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytemuck::bytes_of;

    /// Edges get new numbers when cells are joined; the opening hours have to follow them.
    #[test]
    fn hours_stay_at_their_edge() {
        let mut cell = vec![];
        for (id, a, b) in [(70u32, 7u32, 8u32), (90, 8, 9)] {
            cell.push(1);
            cell.extend(id.to_le_bytes());
            for n in [a, b] {
                cell.extend(bytes_of(&Node { lat: n as i32, lon: 0 }));
            }
            cell.extend(bytes_of(&Edge { a, b, len_dm: id, ..Edge::default() }));
            cell.extend([0; 6]); // No name, no points in between.
        }
        // The second belongs to an edge in a cell that is not there.
        for id in [90u32, 1] {
            cell.push(5);
            cell.extend(id.to_le_bytes());
            cell.extend([5, 0]);
            cell.extend(b"08-20");
        }
        let mut packet = b"\x01DE\x00".to_vec();
        packet.extend([0; 8]);
        packet.extend((cell.len() as u32).to_le_bytes());
        packet.extend(&cell);
        let g = build(&packet).unwrap();
        let hours: Vec<_> = g.hours().iter().map(|h| (g.edges()[h.edge as usize].len_dm, g.string(h.spec))).collect();
        assert_eq!(hours, [(90, "08-20")]);
    }

    /// A gate on a path and a park around one close them; the street through that park stays open.
    #[test]
    fn hours_from_the_net_close_gates_and_parks() {
        let mut cell = vec![];
        // Eastwards along the equator, a path to 111 m, a path to 222 m, a street beside it.
        for (id, a, b, class) in [(1u32, 0u32, 1u32, 0u8), (2, 1, 2, 0), (3, 1, 2, 8)] {
            cell.push(1);
            cell.extend(id.to_le_bytes());
            for n in [a, b] {
                cell.extend(bytes_of(&Node { lat: 0, lon: n as i32 * 10_000 }));
            }
            cell.extend(bytes_of(&Edge { a, b, len_dm: id, class, ..Edge::default() }));
            cell.extend([0; 6]);
        }
        let hours = br#"{"elements":[
            {"type":"node","lat":0.0,"lon":0.0005,"tags":{"opening_hours":"08:00-20:00"}},
            {"type":"way","tags":{"opening_hours":"09:00-18:00"},"geometry":[{"lat":-0.0002,"lon":0.0012},{"lat":-0.0002,"lon":0.0018},{"lat":0.0002,"lon":0.0018},{"lat":0.0002,"lon":0.0012},{"lat":-0.0002,"lon":0.0012}]}]}"#;
        let mut packet = b"\x01DE\x00".to_vec();
        for (y, data) in [(0u32, &cell[..]), (HOURS, &hours[..])] {
            packet.extend(0u32.to_le_bytes());
            packet.extend(y.to_le_bytes());
            packet.extend((data.len() as u32).to_le_bytes());
            packet.extend(data);
        }
        let g = build(&packet).unwrap();
        let mut got: Vec<_> = g.hours().iter().map(|h| (g.edges()[h.edge as usize].len_dm, g.string(h.spec))).collect();
        got.sort_unstable();
        assert_eq!(got, [(1, "08:00-20:00"), (2, "09:00-18:00")]);
    }

    /// Two stretches of road with a hole between them: the gap says where on the line.
    #[test]
    fn a_broken_corridor_says_where() {
        use longcut_core::{engine::Engine, format::access};
        let mut cell = vec![];
        // A road eastwards along the equator, one point every 0.1°, missing from 0.4° to 0.6°.
        for i in (0u32..10).filter(|&i| !(4..6).contains(&i)) {
            cell.push(1);
            cell.extend(i.to_le_bytes());
            for n in [i, i + 1] {
                cell.extend(bytes_of(&Node { lat: 0, lon: n as i32 * 1_000_000 }));
            }
            let both = access::CAR | access::CAR << access::BACK;
            cell.extend(bytes_of(&Edge { a: i, b: i + 1, len_dm: 111_000, access: both, class: 12, speed: [50; 2], ..Edge::default() }));
            cell.extend([0; 6]);
        }
        let mut packet = b"\x01DE\x02".to_vec();
        packet.extend([0; 8]);
        packet.extend((cell.len() as u32).to_le_bytes());
        packet.extend(&cell);
        let engine = Engine::new(1000);
        engine.install_graph(build(&packet).unwrap(), None);
        let line: Vec<[f64; 2]> = (0..=10).map(|i| [0.0, i as f64 / 10.0]).collect();
        let req = format!(r#"{{"m":"gap","p":{{"profile":"car","line":{line:?}}}}}"#);
        assert_eq!(String::from_utf8(engine.call(req.as_bytes())).unwrap(), r#"{"ok":[4,6]}"#);
    }
}
