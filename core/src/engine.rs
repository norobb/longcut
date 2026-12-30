//! One entry point for everything: `call("{"m":…,"p":…}")`. Holds the loaded regions and the running guidance.

use crate::api::{CameraReq, DetoursReq, Err, GapReq, Hit, LatLon, NavState, Place, PlaceReq, PlacesReq, Profile, RoundReq, Route, RouteReq, Routes, SearchReq};
use crate::format::Graph;
use crate::nav::Nav;
use crate::route::Region;
use crate::cost::dist;
use crate::search::{Search, coordinate};
use crate::share::{self, ShareReq, Trip};
use crate::{hours, sun};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use std::{io, path::PathBuf};
use std::sync::{Arc, Mutex, RwLock};
#[cfg(not(target_arch = "wasm32"))]
use std::time::Instant;
#[cfg(target_arch = "wasm32")]
#[link(wasm_import_module = "env")]
unsafe extern "C" {
    fn now_ms() -> f64;
}

struct Loaded {
    region: Region,
    search: Option<Search>,
}

pub struct Engine {
    root: Option<PathBuf>,
    max_nodes: usize,
    regions: RwLock<Vec<Arc<Loaded>>>,
    nav: Mutex<Option<Nav>>,
}

#[derive(Deserialize)]
struct Call {
    m: String,
    #[serde(default)]
    p: Value,
}

#[derive(Deserialize)]
struct At {
    at: LatLon,
    #[serde(default)]
    time: i64,
}

#[derive(Deserialize)]
struct NavStart {
    route: Route,
    profile: Profile,
    state: Option<NavState>,
}

fn arg<T: DeserializeOwned>(v: Value) -> Result<T, Err> {
    serde_json::from_value(v).map_err(|_| Err::BadRequest)
}
/// Time and offset for opening hours: outside of this no calendar computes anything useful.
fn clock(time: Option<i64>, tz_s: i32) -> Result<(), Err> {
    if time.is_none_or(|t| (0..1 << 38).contains(&t)) && tz_s.unsigned_abs() <= 18 * 3600 { Ok(()) } else { Err(Err::BadRequest) }
}
fn ok(v: impl Serialize) -> Result<Value, Err> {
    serde_json::to_value(v).map_err(|_| Err::Internal)
}
/// Do not even let NaN and nonsense coordinates into the search.
fn valid(p: LatLon) -> Result<(), Err> {
    if p[0].abs() <= 85.0 && p[1].abs() <= 180.0 { Ok(()) } else { Err(Err::BadRequest) }
}

impl Engine {
    /// `root` holds one folder per region with `graph.bin` and `search.bin`.
    pub fn open(root: PathBuf, max_nodes: usize) -> Engine {
        let e = Engine { root: Some(root), max_nodes, regions: RwLock::default(), nav: Mutex::default() };
        e.reload();
        e
    }

    /// Empty engine for environments without a file system, such as wasm32.
    pub fn new(max_nodes: usize) -> Engine {
        Engine { root: None, max_nodes, regions: RwLock::default(), nav: Mutex::default() }
    }

    /// Adds a fully checked region from bytes or replaces the same ID.
    pub fn add_region(&self, id: &str, graph: &[u8], search: &[u8]) -> io::Result<()> {
        let graph = Graph::from_bytes(graph)?;
        if graph.meta.id != id {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "region ID does not match the graph"));
        }
        self.install_graph(graph, Some(Search::from_bytes(search)?));
        Ok(())
    }

    /// The tiled web planner supplies a graph without a regional geocoder.
    pub fn install_graph(&self, graph: Graph, search: Option<Search>) {
        let id = graph.meta.id.clone();
        let loaded = Arc::new(Loaded { region: Region::new(graph, self.max_nodes), search });
        let mut regions = self.regions.write().unwrap_or_else(|e| e.into_inner());
        if let Some(old) = regions.iter_mut().find(|r| r.region.g.meta.id == id) {
            *old = loaded;
        } else {
            regions.push(loaded);
        }
        regions.sort_by(|a, b| a.region.g.meta.id.cmp(&b.region.g.meta.id));
    }

    /// Damaged or half-loaded regions are skipped, the rest stays usable.
    fn reload(&self) {
        let Some(root) = &self.root else { return };
        #[cfg(not(target_arch = "wasm32"))]
        let mut v: Vec<_> = std::fs::read_dir(root)
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|d| {
                let g = Graph::open(&d.path().join("graph.bin")).ok()?;
                let search = Search::open(&d.path().join("search.bin")).ok();
                Some(Arc::new(Loaded { region: Region::new(g, self.max_nodes), search }))
            })
            .collect();
        #[cfg(not(target_arch = "wasm32"))]
        {
            v.sort_by(|a, b| a.region.g.meta.id.cmp(&b.region.g.meta.id));
            *self.regions.write().unwrap_or_else(|e| e.into_inner()) = v;
        }
        #[cfg(target_arch = "wasm32")]
        let _ = root;
    }

    fn all(&self) -> Vec<Arc<Loaded>> {
        self.regions.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn call(&self, req: &[u8]) -> Vec<u8> {
        // A program bug must not take down the app or the server.
        let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| self.run(req))).unwrap_or(Err(Err::Internal));
        let v = match r {
            Ok(v) => json!({ "ok": v }),
            Err(e) => json!({ "err": e }),
        };
        serde_json::to_vec(&v).unwrap_or_else(|_| br#"{"err":"internal"}"#.to_vec())
    }

    fn run(&self, req: &[u8]) -> Result<Value, Err> {
        let c: Call = serde_json::from_slice(req).map_err(|_| Err::BadRequest)?;
        let nav = || self.nav.lock().unwrap_or_else(|e| e.into_inner());
        match c.m.as_str() {
            "reload" => {
                self.reload();
                ok(self.all().iter().map(|r| &r.region.g.meta).collect::<Vec<_>>())
            }
            "regions" => ok(self.all().iter().map(|r| &r.region.g.meta).collect::<Vec<_>>()),
            "route" => {
                let r: RouteReq = arg(c.p)?;
                valid(r.from)?;
                valid(r.to)?;
                r.via.iter().try_for_each(|&p| valid(p))?;
                r.tz_s.map_or(Ok(()), |tz| clock(Some(r.time), tz))?;
                self.timed(|x| x.route(&r))
            }
            "gap" => {
                let r: GapReq = arg(c.p)?;
                r.line.iter().try_for_each(|&p| valid(p))?;
                ok(self.all().first().ok_or(Err::OutsideRegion)?.region.gap(&r)?)
            }
            // Extra seconds per point, null where there is no way there and back or a far one.
            "detours" => {
                let r: DetoursReq = arg(c.p)?;
                r.line.iter().chain(&r.at).try_for_each(|&p| valid(p))?;
                r.tz_s.map_or(Ok(()), |tz| clock(Some(r.time), tz))?;
                ok(self.first(|x| x.detours(&r))?)
            }
            "round" => {
                let r: RoundReq = arg(c.p)?;
                valid(r.from)?;
                r.tz_s.map_or(Ok(()), |tz| clock(Some(r.time), tz))?;
                self.timed(|x| x.round(&r))
            }
            "cameras" => {
                let r: CameraReq = arg(c.p)?;
                match (&r.bbox, &r.route) {
                    (Some(b), None) => {
                        valid([b[0], b[1]])?;
                        valid([b[2], b[3]])?;
                    }
                    (None, Some(l)) if l.line.len() >= 2 => l.line.iter().try_for_each(|&p| valid(p))?,
                    _ => return Err(Err::BadRequest),
                }
                let mut all: Vec<_> = self.all().iter().flat_map(|l| l.region.cameras(&r)).collect();
                // Overlapping regions know the same speed camera.
                all.sort_by(|a, b| a.m.unwrap_or(0.0).total_cmp(&b.m.unwrap_or(0.0)).then(a.at[0].total_cmp(&b.at[0])).then(a.at[1].total_cmp(&b.at[1])));
                all.dedup_by(|a, b| a.at == b.at && a.m == b.m);
                ok(all)
            }
            "search" => {
                let r: SearchReq = arg(c.p)?;
                // Coordinates need no region; the town name is added if one is there.
                if let Some(at) = coordinate(&r.q) {
                    let area = self.all().iter().filter(|l| l.region.contains(at)).find_map(|l| l.search.as_ref()?.reverse(at)).map(|h| h.area).unwrap_or_default();
                    let name = format!("{:.5}, {:.5}", at[0], at[1]);
                    return ok([Hit { id: None, name, area, kind: "coordinate".into(), at, dist_m: r.near.map(|n| dist(n, at)), missing: None, partial: false }]);
                }
                let mut hits: Vec<_> = self.all().iter().flat_map(|l| {
                    let id = &l.region.g.meta.id;
                    let mut found = l.search.as_ref().map_or(vec![], |s| s.find(&r));
                    found.iter_mut().for_each(|h| h.id = h.id.as_ref().map(|i| format!("{id}:{i}")));
                    found
                }).collect();
                if r.near.is_some() && self.all().len() > 1 {
                    // Several regions: full matches first, then the own region (stable, ranking inside stays).
                    hits.sort_by_key(|h| (h.partial, h.dist_m.is_some_and(|d| d > 100_000.0)));
                }
                hits.truncate(r.limit.clamp(1, 50) as usize);
                ok(hits)
            }
            "places" => {
                let r: PlacesReq = arg(c.p)?;
                valid(r.at)?;
                clock(r.open_at, r.tz_s)?;
                clock(r.time, r.tz_s)?;
                let mut found: Vec<Place> = vec![];
                for l in self.all() {
                    let meta = &l.region.g.meta;
                    let here = l.search.as_ref().map_or(vec![], |s| s.places(&r, &meta.country));
                    found.extend(here.into_iter().map(|p| Place { id: format!("{}:{}", meta.id, p.id), ..p }));
                }
                found.sort_by(|a, b| a.dist_m.unwrap_or(0.0).total_cmp(&b.dist_m.unwrap_or(0.0)));
                found.truncate(if r.limit == 0 { 50 } else { r.limit.min(200) as usize });
                ok(found)
            }
            "place" => {
                let r: PlaceReq = arg(c.p)?;
                clock(r.time, r.tz_s)?;
                let (region, entry) = r.id.rsplit_once(':').ok_or(Err::BadRequest)?;
                let entry: usize = entry.parse().map_err(|_| Err::BadRequest)?;
                ok(self.all().iter().find(|l| l.region.g.meta.id == region).and_then(|l| {
                    let p = l.search.as_ref()?.place(entry, r.time, r.tz_s, &l.region.g.meta.country)?;
                    Some(Place { id: r.id.clone(), ..p })
                }))
            }
            // For a place no downloaded map knows: whoever asks brings its `opening_hours` along.
            "hours" => {
                #[derive(Deserialize)]
                struct Asked { spec: String, time: i64, tz_s: i32, #[serde(default)] country: String, at: LatLon }
                let a: Asked = arg(c.p)?;
                valid(a.at)?;
                clock(Some(a.time), a.tz_s)?;
                let (open, next) = hours::status(&a.spec, a.time, a.tz_s, &a.country, a.at);
                ok(json!({ "open": open, "next": next }))
            }
            "reverse" => {
                let a: At = arg(c.p)?;
                valid(a.at)?;
                ok(self.all().iter().filter(|l| l.region.contains(a.at)).find_map(|l| l.search.as_ref()?.reverse(a.at)))
            }
            "sun" => {
                let a: At = arg(c.p)?;
                valid(a.at)?;
                clock(Some(a.time), 0)?;
                let (az, alt) = sun::position(a.time, a.at[0], a.at[1]);
                ok(json!({ "az": az, "alt": alt, "sunset": sun::next_sunset(a.time, a.at[0], a.at[1]) }))
            }
            "nav_start" => {
                let s: NavStart = arg(c.p)?;
                if s.route.line.len() < 2 {
                    return Err(Err::BadRequest);
                }
                let n = Nav::new(s.route, s.profile, s.state);
                let view = n.view();
                *nav() = Some(n);
                ok(view)
            }
            "nav_fix" => {
                let fix = arg(c.p)?;
                ok(nav().as_mut().ok_or(Err::BadRequest)?.update(fix))
            }
            "nav_stop" => {
                *nav() = None;
                Ok(Value::Null)
            }
            "share" => {
                let s: ShareReq = arg(c.p)?;
                let r = &s.trip.route;
                r.line.iter().try_for_each(|&p| valid(p))?;
                let route = share::crop(r, s.from_m.unwrap_or(0.0), s.to_m.unwrap_or(f64::MAX)).ok_or(Err::TooClose)?;
                ok(json!({ "code": share::encode(&Trip { route, ..s.trip }).ok_or(Err::BadRequest)? }))
            }
            "open_share" => {
                #[derive(Deserialize)]
                struct Code { code: String }
                ok(share::decode(&arg::<Code>(c.p)?.code).ok_or(Err::BadRequest)?)
            }
            _ => Err(Err::BadRequest),
        }
    }

    /// Asks the regions in turn; the most telling error wins.
    fn first<T>(&self, f: impl Fn(&Region) -> Result<T, Err>) -> Result<T, Err> {
        let mut err = Err::OutsideRegion;
        for l in self.all() {
            match f(&l.region) {
                Err(Err::OutsideRegion) => {}
                Err(e) => err = e,
                found => return found,
            }
        }
        Err(err)
    }

    fn timed(&self, f: impl Fn(&Region) -> Result<Routes, Err>) -> Result<Value, Err> {
        #[cfg(not(target_arch = "wasm32"))]
        let start = Instant::now();
        #[cfg(target_arch = "wasm32")]
        let start = unsafe { now_ms() };
        let mut r = self.first(f)?;
        #[cfg(not(target_arch = "wasm32"))]
        let elapsed = start.elapsed().as_secs_f64() * 1000.0;
        #[cfg(target_arch = "wasm32")]
        let elapsed = unsafe { now_ms() } - start;
        r.ms = elapsed;
        ok(r)
    }
}
