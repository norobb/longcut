//! Region file `graph.bin`: sections of fixed records, usable via mmap without reading them in.
//! Little-endian; phone (arm64) and server (arm64/x86_64) are both little-endian.

use bytemuck::{Pod, Zeroable};
use std::{io, path::Path};
#[cfg(not(target_arch = "wasm32"))]
use std::{fs::File, io::Write};

pub const MAGIC: [u8; 8] = *b"LONGCUT\x02";

/// Junction or end point. Coordinates in 1e-7 degrees.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Node {
    pub lat: i32,
    pub lon: i32,
}

/// Half-edge: target and edge number; `REV` set = edge is used from b to a.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Half {
    pub to: u32,
    pub edge: u32,
}
pub const REV: u32 = 1 << 31;

/// Beauty features per edge, 0..=255 each. Order = index into `Edge::f`.
pub mod feat {
    /// Sea in sight or right next to it (line of sight checked against the elevation model).
    pub const SEA: usize = 0;
    /// River, lake, canal close to the way.
    pub const WATER: usize = 1;
    /// Parks, gardens, meadows, street trees.
    pub const GREEN: usize = 2;
    pub const FOREST: usize = 3;
    /// Old town, historic buildings, squares, pedestrian zones.
    pub const HISTORIC: usize = 4;
    /// Far views (open line of sight and visible relief).
    pub const VIEW: usize = 5;
    /// 255 = very quiet, 0 = right on a main road.
    pub const QUIET: usize = 6;
    /// Shading by trees.
    pub const TREE_SHADE: usize = 7;
    /// Ratio of building height to street width; 128 = 1:1.
    pub const CANYON: usize = 8;
    /// Lively: shops, restaurants, transit stops.
    pub const LIVELY: usize = 9;
    /// Distance to the nearest buildings; 255 = 1 km or more.
    pub const REMOTE: usize = 10;
    /// Industry, parking lots, commerce, construction sites.
    pub const UGLY: usize = 11;
    pub const COUNT: usize = 12;
    pub const NAMES: [&str; COUNT] = [
        "sea", "water", "green", "forest", "historic", "view", "quiet", "tree_shade", "canyon",
        "lively", "remote", "ugly",
    ];
}

/// Access bits of one direction. In `Edge::access`, b→a sits `BACK` bits above a→b.
pub mod access {
    pub const FOOT: u16 = 1;
    /// Riding allowed.
    pub const BIKE: u16 = 2;
    /// Riding an e-scooter allowed (rules of the region's country already factored in).
    pub const SCOOTER: u16 = 4;
    /// Only by pushing (bike and e-scooter), e.g. pedestrian zone, sidewalk, opposite direction.
    pub const PUSH: u16 = 8;
    /// Cars may drive through.
    pub const CAR: u16 = 1 << 8;
    /// Cars only if start or destination are there (private, residents, driveway).
    pub const CAR_DEST: u16 = 1 << 9;
    pub const CARS: u16 = CAR | CAR_DEST;
    pub const BACK: u32 = 4;
    pub const DIR: u16 = 0x0F0F;
}

pub mod flag {
    pub const LIT: u32 = 1;
    /// `lit` was set explicitly in OSM (yes or no).
    pub const LIT_KNOWN: u32 = 1 << 1;
    pub const STEPS: u32 = 1 << 2;
    pub const TUNNEL: u32 = 1 << 3;
    pub const BRIDGE: u32 = 1 << 4;
    /// Fast or large road without sidewalk or cycleway.
    pub const DANGER_FOOT: u32 = 1 << 5;
    pub const DANGER_BIKE: u32 = 1 << 6;
    /// Destination traffic only: use at most at the start or end.
    pub const DESTINATION: u32 = 1 << 7;
    pub const ROUNDABOUT: u32 = 1 << 8;
    pub const CROSSING: u32 = 1 << 9;
    /// Sidewalk/cycleway as its own line next to a road.
    pub const SIDEPATH: u32 = 1 << 10;
    pub const FERRY: u32 = 1 << 11;
    /// There is a traffic light at end b or a of this edge.
    pub const SIGNAL_B: u32 = 1 << 12;
    pub const SIGNAL_A: u32 = 1 << 13;
    /// Beach promenade, waterfront path, `highway=pedestrian` by the water.
    pub const PROMENADE: u32 = 1 << 14;
    /// From `SCOOTER_CUTOFF` on the e-scooter may ride here wherever `BIKE` is set (Germany).
    pub const SCOOTER_LATER: u32 = 1 << 15;
    pub const TOLL: u32 = 1 << 16;
    /// Motorway on-ramp, off-ramp or link.
    pub const MOTORWAY_LINK: u32 = 1 << 17;
    /// `Edge::speed` is a national default, not a tagged limit.
    pub const SPEED_ASSUMED: u32 = 1 << 18;
    /// 2027-03-01 00:00 CET: new road traffic rules for small electric vehicles (docs/research/rules.md).
    pub const SCOOTER_CUTOFF: i64 = 1_803_855_600;
}

/// `Edge::speed`: no limit (German motorway).
pub const NO_LIMIT: u8 = 255;

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Class {
    Path = 0,
    Footway = 1,
    Pedestrian = 2,
    Steps = 3,
    Track = 4,
    Cycleway = 5,
    LivingStreet = 6,
    Service = 7,
    Residential = 8,
    Unclassified = 9,
    Tertiary = 10,
    Secondary = 11,
    Primary = 12,
    Trunk = 13,
    Ferry = 14,
    Bridleway = 15,
    Corridor = 16,
    Motorway = 17,
}
impl Class {
    pub fn from_u8(v: u8) -> Class {
        assert!(v <= 17, "unknown way class {v}");
        // SAFETY: repr(u8), gapless 0..=17, checked above.
        unsafe { std::mem::transmute(v) }
    }
}

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Surface {
    Paved = 0,
    Compacted = 1,
    Cobble = 2,
    Gravel = 3,
    Ground = 4,
    Sand = 5,
}

/// Piece of way between two junctions. 48 bytes.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Edge {
    pub a: u32,
    pub b: u32,
    pub len_dm: u32,
    /// Start in `geom` (intermediate points without a and b); end = `geom` of the next edge.
    pub geom: u32,
    /// Byte offset into `strings`, 0 = no name.
    pub name: u32,
    pub flags: u32,
    pub up_dm: u16,
    pub down_dm: u16,
    pub access: u16,
    pub class: u8,
    pub surface: u8,
    /// `sac_scale` 0 = not given, 1 = hiking … 6 = difficult_alpine_hiking.
    pub sac: u8,
    /// Beauty from the model, 0..=255, already transferred to the region.
    pub beauty: u8,
    /// Speed limit for cars in km/h, a→b and b→a; 0 = no car way (or ferry), `NO_LIMIT` = unlimited.
    pub speed: [u8; 2],
    pub f: [u8; feat::COUNT],
}

impl Edge {
    pub fn has(&self, flag: u32) -> bool {
        self.flags & flag != 0
    }
    /// Access bits in the direction of travel.
    pub fn access(&self, rev: bool) -> u16 {
        self.access >> (if rev { access::BACK } else { 0 }) & access::DIR
    }
}

/// Turn restriction: arriving over half-edge `from` at node `via`, you may not go on into `to`.
/// Half-edges like `Half::edge` (edge, with `REV` for b→a). Sorted by (`from`, `to`).
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Ban {
    pub from: u32,
    pub via: u32,
    pub to: u32,
}

/// Kind of speed camera, `Camera::kind`.
pub mod camera {
    pub const FIXED: u8 = 0;
    pub const RED_LIGHT: u8 = 1;
    /// Start of an average speed check.
    pub const SECTION: u8 = 2;
    pub const ANY_DIR: u16 = u16::MAX;
}

/// Fixed speed camera, sorted by `lat`.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Camera {
    pub lat: i32,
    pub lon: i32,
    /// Direction of travel of the monitored traffic in degrees, `camera::ANY_DIR` = unknown.
    pub dir: u16,
    /// km/h, 0 = unknown.
    pub speed: u8,
    pub kind: u8,
}

/// Signpost on a half-edge (exit number, destinations), sorted by `half`.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Sign {
    pub half: u32,
    pub exit: u32,
    pub dest: u32,
}

/// Opening hours of a gate, park border or passage on an edge, sorted by `edge`.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Hours {
    pub edge: u32,
    /// OSM `opening_hours` in `strings`.
    pub spec: u32,
}

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PoiKind {
    Viewpoint = 0,
    Beach = 1,
    Park = 2,
    Historic = 3,
    Attraction = 4,
    Water = 5,
    Church = 6,
    Art = 7,
    Peak = 8,
    Square = 9,
    Cafe = 10,
    DrinkingWater = 11,
    Toilets = 12,
    Lighthouse = 13,
    Bench = 14,
}
impl PoiKind {
    pub const ALL: [PoiKind; 15] = {
        use PoiKind::*;
        [
            Viewpoint, Beach, Park, Historic, Attraction, Water, Church, Art, Peak, Square, Cafe,
            DrinkingWater, Toilets, Lighthouse, Bench,
        ]
    };
}

/// Sights or useful things along the way, sorted by `lat`.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Poi {
    pub lat: i32,
    pub lon: i32,
    pub name: u32,
    pub kind: u8,
    /// Importance 0..=255 (Wikidata, Wikipedia, number of tags).
    pub rank: u8,
    pub _pad: u16,
}

/// Region data as JSON in the `meta` section.
#[derive(serde::Serialize, serde::Deserialize, Clone, Debug, Default)]
pub struct Meta {
    pub id: String,
    pub name: String,
    /// ISO country; decides the e-scooter rules in force at packing time.
    pub country: String,
    /// South, west, north, east in degrees.
    pub bbox: [f64; 4],
    /// Date of the OSM data, YYYY-MM-DD.
    pub osm_date: String,
    pub attribution: Vec<String>,
}

/// Sections in fixed order; the file header holds offset and length in bytes for each.
#[derive(Clone, Copy)]
#[allow(dead_code)] // names only used as index
enum Sec {
    Meta,
    Nodes,
    First,
    Halves,
    Edges,
    Geom,
    Strings,
    Pois,
    Bans,
    Cameras,
    Signs,
    Hours,
}
const SECS: usize = 12;
/// Sections every file of this version has. Later ones are optional: old apps skip them, old files lack them.
const LEAST: usize = 11;
const HEAD: usize = 8 + SECS * 16;

/// Data in memory, the way the packer writes it and tests build it.
#[derive(Default, Clone, Debug)]
pub struct Raw {
    pub meta: Meta,
    pub nodes: Vec<Node>,
    /// `first[n]..first[n+1]` are the half-edges of node n.
    pub first: Vec<u32>,
    pub halves: Vec<Half>,
    /// One edge more than exist: the last entry only bounds `geom`.
    pub edges: Vec<Edge>,
    pub geom: Vec<Node>,
    /// Texts: u16 length (LE) + UTF-8. Offset 0 is reserved (empty).
    pub strings: Vec<u8>,
    pub pois: Vec<Poi>,
    pub bans: Vec<Ban>,
    pub cameras: Vec<Camera>,
    pub signs: Vec<Sign>,
    pub hours: Vec<Hours>,
}

impl Raw {
    /// Builds `first`/`halves` from the edges (without the closing entry) and appends that one.
    pub fn link(&mut self) {
        let n = self.nodes.len();
        let mut first = vec![0u32; n + 1];
        for e in &self.edges {
            first[e.a as usize + 1] += 1;
            first[e.b as usize + 1] += 1;
        }
        for i in 0..n {
            first[i + 1] += first[i];
        }
        let mut at = first.clone();
        let mut halves = vec![Half::default(); self.edges.len() * 2];
        for (i, e) in self.edges.iter().enumerate() {
            for (from, to, rev) in [(e.a, e.b, 0), (e.b, e.a, REV)] {
                let slot = &mut at[from as usize];
                halves[*slot as usize] = Half { to, edge: i as u32 | rev };
                *slot += 1;
            }
        }
        self.first = first;
        self.halves = halves;
        self.edges.push(Edge { geom: self.geom.len() as u32, ..Edge::default() });
    }

    pub fn add_string(&mut self, s: &str) -> u32 {
        if self.strings.is_empty() {
            self.strings.extend([0, 0]);
        }
        if s.is_empty() {
            return 0;
        }
        let mut end = s.len().min(u16::MAX as usize);
        while !s.is_char_boundary(end) {
            end -= 1;
        }
        let at = self.strings.len() as u32;
        self.strings.extend((end as u16).to_le_bytes());
        self.strings.extend(&s.as_bytes()[..end]);
        at
    }

    pub fn to_bytes(&self) -> Vec<u8> {
        let meta = serde_json::to_vec(&self.meta).expect("meta always serializes");
        let secs: [&[u8]; SECS] = [
            &meta,
            bytemuck::cast_slice(&self.nodes),
            bytemuck::cast_slice(&self.first),
            bytemuck::cast_slice(&self.halves),
            bytemuck::cast_slice(&self.edges),
            bytemuck::cast_slice(&self.geom),
            &self.strings,
            bytemuck::cast_slice(&self.pois),
            bytemuck::cast_slice(&self.bans),
            bytemuck::cast_slice(&self.cameras),
            bytemuck::cast_slice(&self.signs),
            bytemuck::cast_slice(&self.hours),
        ];
        let mut out = MAGIC.to_vec();
        let mut at = HEAD;
        for s in secs {
            at = at.next_multiple_of(8);
            out.extend((at as u64).to_le_bytes());
            out.extend((s.len() as u64).to_le_bytes());
            at += s.len();
        }
        for s in secs {
            out.resize(out.len().next_multiple_of(8), 0);
            out.extend(s);
        }
        out
    }

    pub fn write(&self, path: &Path) -> io::Result<()> {
        #[cfg(not(target_arch = "wasm32"))]
        {
        File::create(path)?.write_all(&self.to_bytes())
        }
        #[cfg(target_arch = "wasm32")]
        {
            let _ = path;
            Err(io::Error::new(io::ErrorKind::Unsupported, "file access is not available on wasm32"))
        }
    }
}

/// Strongly connected components per node (Kosaraju, without recursion).
pub fn components(raw: &Raw, ok: &(dyn Fn(&Edge, bool) -> bool + Sync)) -> Vec<u32> {
    let n = raw.nodes.len();
    let out = |v: u32| &raw.halves[raw.first[v as usize] as usize..raw.first[v as usize + 1] as usize];
    let mut order = Vec::with_capacity(n);
    let mut seen = vec![false; n];
    for s in 0..n as u32 {
        if std::mem::replace(&mut seen[s as usize], true) {
            continue;
        }
        let mut stack = vec![(s, 0)];
        while let Some((v, i)) = stack.last_mut() {
            let Some(h) = out(*v).get(*i) else {
                order.push(*v);
                stack.pop();
                continue;
            };
            *i += 1;
            if !seen[h.to as usize] && ok(&raw.edges[(h.edge & !REV) as usize], h.edge & REV != 0) {
                seen[h.to as usize] = true;
                stack.push((h.to, 0));
            }
        }
    }
    let mut comp = vec![u32::MAX; n];
    for (c, &s) in order.iter().rev().enumerate() {
        if comp[s as usize] != u32::MAX {
            continue;
        }
        comp[s as usize] = c as u32;
        let mut stack = vec![s];
        while let Some(v) = stack.pop() {
            for h in out(v) {
                // Backwards: the edge is used from `h.to` to `v`.
                if comp[h.to as usize] == u32::MAX && ok(&raw.edges[(h.edge & !REV) as usize], h.edge & REV == 0) {
                    comp[h.to as usize] = c as u32;
                    stack.push(h.to);
                }
            }
        }
    }
    comp
}

enum Bytes {
    #[cfg(not(target_arch = "wasm32"))]
    Map(memmap2::Mmap),
    Mem(Vec<u64>, usize),
}
impl Bytes {
    fn get(&self) -> &[u8] {
        match self {
            #[cfg(not(target_arch = "wasm32"))]
            Bytes::Map(m) => m,
            Bytes::Mem(v, n) => &bytemuck::cast_slice(v)[..*n],
        }
    }
}

/// Opened region.
pub struct Graph {
    data: Bytes,
    secs: [(usize, usize); SECS],
    pub meta: Meta,
}

impl Graph {
    pub fn open(path: &Path) -> io::Result<Graph> {
        #[cfg(not(target_arch = "wasm32"))]
        {
        let file = File::open(path)?;
        // SAFETY: region files are only replaced as a whole (renamed), never changed while in use.
        let map = unsafe { memmap2::Mmap::map(&file)? };
        Self::from(Bytes::Map(map))
        }
        #[cfg(target_arch = "wasm32")]
        {
            let _ = path;
            Err(io::Error::new(io::ErrorKind::Unsupported, "file access is not available on wasm32"))
        }
    }

    /// Loads a region from bytes. The copy aligns all POD sections to 8 bytes.
    pub fn from_bytes(bytes: &[u8]) -> io::Result<Graph> {
        let mut v = vec![0u64; bytes.len().div_ceil(8)];
        bytemuck::cast_slice_mut(&mut v)[..bytes.len()].copy_from_slice(bytes);
        Self::from(Bytes::Mem(v, bytes.len()))
    }

    pub fn from_raw(raw: &Raw) -> Graph {
        Self::from_bytes(&raw.to_bytes()).expect("self-generated data is valid")
    }

    /// Checks everything later accesses rely on: a damaged file is rejected here.
    fn from(data: Bytes) -> io::Result<Graph> {
        let bad = |m: &str| io::Error::new(io::ErrorKind::InvalidData, format!("region file: {m}"));
        let b = data.get();
        if b.len() < 16 || b[..8] != MAGIC {
            return Err(bad("wrong header or other version"));
        }
        let num = |at: usize| u64::from_le_bytes(b[at..at + 8].try_into().unwrap()) as usize;
        // The first section follows the header directly, which tells how many there are.
        let count = num(8).saturating_sub(8) / 16;
        if count < LEAST || b.len() < 8 + count.min(SECS) * 16 {
            return Err(bad("sections missing"));
        }
        let mut secs = [(0, 0); SECS];
        let sizes = [1, 8, 4, 8, size_of::<Edge>(), 8, 1, size_of::<Poi>(), size_of::<Ban>(), size_of::<Camera>(), size_of::<Sign>(), size_of::<Hours>()];
        for (i, s) in secs.iter_mut().enumerate().take(count) {
            let (off, len) = (num(8 + i * 16), num(16 + i * 16));
            let end = off.checked_add(len).ok_or_else(|| bad("section too large"))?;
            if off % 8 != 0 || end > b.len() || len % sizes[i] != 0 {
                return Err(bad("section outside the file"));
            }
            *s = (off, end);
        }
        let meta = serde_json::from_slice(&b[secs[0].0..secs[0].1]).map_err(|_| bad("meta"))?;
        let g = Graph { data, secs, meta };
        let (n, m) = (g.nodes().len(), g.edges_raw().len());
        let first = g.sec::<u32>(Sec::First);
        if m == 0 || first.len() != n + 1 || first[0] != 0 || first[n] as usize != g.halves().len() {
            return Err(bad("links"));
        }
        if !first.is_sorted() || g.halves().iter().any(|h| h.to as usize >= n || (h.edge & !REV) as usize >= m - 1) {
            return Err(bad("half-edges"));
        }
        let e = g.edges_raw();
        if e[..m - 1].iter().any(|e| e.a as usize >= n || e.b as usize >= n || e.class > 17)
            || !e.is_sorted_by_key(|e| e.geom)
            || e[m - 1].geom as usize != g.geom_all().len()
        {
            return Err(bad("edges"));
        }
        let half = |h: u32| ((h & !REV) as usize) < m - 1;
        if g.bans().iter().any(|b| !half(b.from) || !half(b.to) || b.via as usize >= n) || !g.bans().is_sorted_by_key(|b| (b.from, b.to)) {
            return Err(bad("turn restrictions"));
        }
        if !g.cameras().is_sorted_by_key(|c| c.lat) || g.signs().iter().any(|s| !half(s.half)) || !g.signs().is_sorted_by_key(|s| s.half) {
            return Err(bad("signs"));
        }
        if g.hours().iter().any(|h| h.edge as usize >= m - 1) || !g.hours().is_sorted_by_key(|h| h.edge) {
            return Err(bad("opening hours"));
        }
        Ok(g)
    }

    fn sec<T: Pod>(&self, s: Sec) -> &[T] {
        let (a, b) = self.secs[s as usize];
        bytemuck::cast_slice(&self.data.get()[a..b])
    }
    pub fn nodes(&self) -> &[Node] {
        self.sec(Sec::Nodes)
    }
    pub fn halves(&self) -> &[Half] {
        self.sec(Sec::Halves)
    }
    fn edges_raw(&self) -> &[Edge] {
        self.sec(Sec::Edges)
    }
    pub fn edges(&self) -> &[Edge] {
        let e = self.edges_raw();
        &e[..e.len() - 1]
    }
    fn geom_all(&self) -> &[Node] {
        self.sec(Sec::Geom)
    }
    pub fn pois(&self) -> &[Poi] {
        self.sec(Sec::Pois)
    }
    pub fn bans(&self) -> &[Ban] {
        self.sec(Sec::Bans)
    }
    pub fn cameras(&self) -> &[Camera] {
        self.sec(Sec::Cameras)
    }
    pub fn signs(&self) -> &[Sign] {
        self.sec(Sec::Signs)
    }
    pub fn hours(&self) -> &[Hours] {
        self.sec(Sec::Hours)
    }
    pub fn banned(&self, from: u32, to: u32) -> bool {
        self.bans().binary_search_by_key(&(from, to), |b| (b.from, b.to)).is_ok()
    }
    pub fn sign(&self, half: u32) -> Option<&Sign> {
        let s = self.signs();
        s.binary_search_by_key(&half, |s| s.half).ok().map(|i| &s[i])
    }
    pub fn out(&self, n: u32) -> &[Half] {
        let first = self.sec::<u32>(Sec::First);
        &self.halves()[first[n as usize] as usize..first[n as usize + 1] as usize]
    }
    /// Intermediate points of an edge from a to b, without a and b.
    pub fn geom(&self, edge: u32) -> &[Node] {
        let e = &self.edges_raw()[edge as usize..edge as usize + 2];
        &self.geom_all()[e[0].geom as usize..e[1].geom as usize]
    }
    /// All points of an edge including a and b, in travel direction.
    pub fn line(&self, edge: u32, rev: bool) -> Vec<Node> {
        let e = self.edges()[edge as usize];
        let mut v = vec![self.nodes()[e.a as usize]];
        v.extend(self.geom(edge));
        v.push(self.nodes()[e.b as usize]);
        if rev {
            v.reverse();
        }
        v
    }
    pub fn string(&self, at: u32) -> &str {
        let s = self.sec::<u8>(Sec::Strings);
        let at = at as usize;
        let Some(len) = s.get(at..at + 2) else { return "" };
        let len = u16::from_le_bytes([len[0], len[1]]) as usize;
        s.get(at + 2..at + 2 + len).and_then(|b| std::str::from_utf8(b).ok()).unwrap_or("")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tiny() -> Raw {
        let mut r = Raw { nodes: vec![Node { lat: 1, lon: 2 }, Node { lat: 3, lon: 4 }], ..Raw::default() };
        let name = r.add_string("Straße");
        r.geom.push(Node { lat: 2, lon: 3 });
        r.edges.push(Edge { a: 0, b: 1, len_dm: 50, name, ..Edge::default() });
        r.link();
        r.bans.push(Ban { from: 0, via: 1, to: REV });
        r.cameras.push(Camera { lat: 2, lon: 3, dir: 90, speed: 50, kind: camera::RED_LIGHT });
        r.signs.push(Sign { half: 0, exit: name, dest: 0 });
        r.hours.push(Hours { edge: 0, spec: name });
        r
    }

    /// The file as it was written before the last section existed.
    #[test]
    fn files_without_hours_still_open() {
        let new = tiny().to_bytes();
        let mut old = MAGIC.to_vec();
        for i in 0..LEAST {
            let at = 8 + i * 16;
            let off = u64::from_le_bytes(new[at..at + 8].try_into().unwrap()) - 16;
            old.extend(off.to_le_bytes());
            old.extend(&new[at + 8..at + 16]);
        }
        old.extend(&new[HEAD..new.len() - size_of::<Hours>()]);
        let g = Graph::from_bytes(&old).unwrap();
        assert_eq!((g.string(g.edges()[0].name), g.signs().len(), g.hours().len()), ("Straße", 1, 0));
    }

    #[test]
    fn layout() {
        assert_eq!((size_of::<Edge>(), size_of::<Ban>(), size_of::<Camera>(), size_of::<Sign>()), (48, 12, 12, 12));
        let e = Edge { access: access::FOOT | access::CAR | (access::BIKE | access::CAR_DEST) << access::BACK, ..Edge::default() };
        assert_eq!((e.access(false), e.access(true)), (access::FOOT | access::CAR, access::BIKE | access::CAR_DEST));
    }

    #[test]
    fn roundtrip() {
        let bytes = tiny().to_bytes();
        let mut unaligned = vec![0];
        unaligned.extend(&bytes);
        let g = Graph::from_bytes(&unaligned[1..]).unwrap();
        assert_eq!(g.edges().len(), 1);
        assert_eq!(g.string(g.edges()[0].name), "Straße");
        assert_eq!(g.line(0, true).iter().map(|n| n.lat).collect::<Vec<_>>(), [3, 2, 1]);
        assert_eq!(g.out(1), [Half { to: 0, edge: REV }]);
        assert_eq!(g.string(9999), "");
        assert!(g.banned(0, REV) && !g.banned(REV, 0));
        assert_eq!((g.cameras()[0].speed, g.string(g.sign(0).unwrap().exit)), (50, "Straße"));
        assert_eq!(g.hours().iter().map(|h| (h.edge, g.string(h.spec))).collect::<Vec<_>>(), [(0, "Straße")]);
    }

    #[test]
    fn rejects_damage() {
        let good = tiny().to_bytes();
        let open = |b: &[u8]| {
            let mut v = vec![0u64; b.len().div_ceil(8)];
            bytemuck::cast_slice_mut(&mut v)[..b.len()].copy_from_slice(b);
            Graph::from(Bytes::Mem(v, b.len()))
        };
        assert!(open(&good).is_ok());
        for cut in 0..good.len() {
            // Truncating must never end in a panic.
            let _ = open(&good[..cut]);
        }
        for i in 0..good.len() {
            let mut b = good.clone();
            b[i] ^= 0xff;
            if let Ok(g) = open(&b) {
                g.line(0, false);
            }
        }
    }
}
