//! Decoder for one 1/32-degree RD5 MicroCache2, adapted from BRouter's
//! brouter-codec and brouter-util (MIT, © 2019 BRouter contributors).
//! Lookup schema and format reference a53f122809b0db9ed0fae0487c1b4219b4f1886c.
//! See web/licenses/BRouter-MIT.txt.
use crate::{
    access::{self, Land},
    osm::{Tags, tag},
};
use longcut_core::{
    cost::dist,
    format::{Ban, Class, Edge, Node, REV, Raw, feat, flag},
    route::deg,
};
use std::collections::HashMap;

struct Bits<'a> {
    data: &'a [u8],
    pos: usize,
}

impl Bits<'_> {
    fn bit(&mut self) -> Result<u32, ()> {
        let i = self.pos;
        self.pos += 1;
        Ok(((self.data.get(i / 8).ok_or(())? >> (i % 8)) & 1) as u32)
    }
    /// The next bits from `pos`, at least 57 of them; past the end they read as 0.
    fn window(&self) -> u64 {
        let rest = self.data.get(self.pos / 8..).unwrap_or(&[]);
        let mut word = [0; 8];
        let n = rest.len().min(8);
        word[..n].copy_from_slice(&rest[..n]);
        u64::from_le_bytes(word) >> (self.pos % 8)
    }
    fn skip(&mut self, n: u32) -> Result<(), ()> {
        self.pos += n as usize;
        if self.pos > self.data.len() * 8 { Err(()) } else { Ok(()) }
    }
    fn low(&mut self, n: u32) -> Result<u32, ()> {
        if n > 30 {
            return Err(());
        }
        let v = self.window() as u32 & ((1u32 << n) - 1);
        self.skip(n)?;
        Ok(v)
    }
    fn var(&mut self) -> Result<u32, ()> {
        let n = self.window().trailing_zeros();
        if n > 30 {
            return Err(());
        }
        self.skip(n + 1)?;
        Ok((1 << n) - 1 + self.low(n)?)
    }
    fn number(&mut self, n: u32) -> Result<u32, ()> {
        Ok(self.low(n)? | (self.var()? << n))
    }
    fn diff(&mut self, n: u32) -> Result<i32, ()> {
        let a = self.low(n)? as i32 - ((1 << n) >> 1);
        let b = (self.var()? << n) as i32;
        Ok(if b != 0 && self.bit()? != 0 {
            a - b
        } else {
            a + b
        })
    }
    fn predicted(&mut self, p: i32) -> Result<i32, ()> {
        let mut n = 0;
        while p.unsigned_abs() >> n > 2 {
            n += 1;
        }
        Ok(p + self.diff(n)?)
    }
    // A sorted array of Morton codes, split by each bit from high to low.
    fn sorted(&mut self, out: &mut [u32], width: u32, prefix: u32) -> Result<(), ()> {
        if out.is_empty() {
            return Ok(());
        }
        if width == 0 {
            out.fill(prefix);
            return Ok(());
        }
        if out.len() == 1 {
            out[0] = prefix | (self.low(width)?.reverse_bits() >> (32 - width));
            return Ok(());
        }
        let (mut count, mut mask) = (0, 1);
        while count | mask <= out.len() {
            if self.bit()? != 0 {
                count |= mask;
            }
            mask <<= 1;
        }
        self.sorted(&mut out[..count], width - 1, prefix)?;
        self.sorted(&mut out[count..], width - 1, prefix | (1 << (width - 1)))
    }
}

type Schema = Vec<(&'static str, Vec<&'static str>)>;
fn schema(source: &'static str) -> Schema {
    let mut keys: Schema = vec![("", vec![])]; // first tag is implicit
    for line in source.lines() {
        let Some((key, rest)) = line.split_once(';') else {
            continue;
        };
        let Some(v) = rest.split_whitespace().nth(1) else {
            continue;
        };
        if let Some((_, values)) = keys.iter_mut().find(|(k, _)| *k == key) {
            if !values.contains(&v) {
                values.push(v);
            }
        } else {
            keys.push((key, vec![v]));
        }
    }
    keys
}

enum Tree<T> {
    Fork(Box<[Tree<T>; 2]>),
    Leaf(T),
}
impl<T> Tree<T> {
    fn read(
        b: &mut Bits,
        keys: &Schema,
        make: &mut impl FnMut(Vec<u32>) -> T,
        depth: u8,
    ) -> Result<Self, ()> {
        if depth > 48 {
            return Err(());
        }
        if b.bit()? != 0 {
            return Ok(Self::Fork(Box::new([
                Self::read(b, keys, make, depth + 1)?,
                Self::read(b, keys, make, depth + 1)?,
            ])));
        }
        let mut pairs = vec![];
        let mut idx = 0usize;
        loop {
            let delta = b.var()?;
            if delta == 0 {
                break;
            }
            idx = idx.checked_add(delta as usize).ok_or(())?;
            let value = b.var()?;
            if idx < keys.len() {
                pairs.extend([idx as u32, value]);
            }
        }
        Ok(Self::Leaf(make(pairs)))
    }
    fn get(&self, b: &mut Bits) -> Result<&T, ()> {
        let mut t = self;
        while let Self::Fork(pair) = t {
            t = &pair[b.bit()? as usize];
        }
        match t {
            Self::Leaf(value) => Ok(value),
            _ => Err(()),
        }
    }
}

fn tags(keys: &Schema, pairs: &[u32]) -> Tags {
    pairs
        .chunks_exact(2)
        .map(|pair| {
            let (k, values) = &keys[pair[0] as usize];
            // Values 0..6 are the seven most common. Code 7 means unknown.
            let v = match pair[1] as usize {
                n @ 0..=6 => values.get(n),
                7 => None,
                n => values.get(n - 1),
            };
            ((*k).into(), (*v.unwrap_or(&"unknown")).into())
        })
        .collect()
}

// Use measured road attributes where available. RD5 has no Longcut photo model
// or street-name table. Estimate pleasantness from traffic, water and woodland.
fn way(tags: &Tags, land: Land) -> Option<Edge> {
    let level = |key| {
        tag(tags, key)
            .and_then(|v| v.parse::<u8>().ok())
            .unwrap_or(0)
            .min(6)
    };
    let place = if level("estimated_town_class") > 0 {
        access::place::URBAN
    } else {
        0
    };
    let r = if tag(tags, "route") == Some("ferry") {
        access::ferry(tags)
    } else {
        access::rules(tags, land, place)
    }?;
    let mut e = Edge {
        class: r.class as u8,
        access: r.access,
        surface: r.surface as u8,
        sac: r.sac,
        flags: r.flags,
        speed: r.speed,
        ..Edge::default()
    };
    let road_noise = match e.class {
        17 | 13 | 12 => 5,
        11 => 4,
        10 => 3,
        8 | 9 => 2,
        _ => 1,
    };
    let noise = level("estimated_noise_class")
        .max(level("estimated_traffic_class"))
        .max(road_noise);
    e.f[feat::QUIET] = 255 - 40 * noise;
    e.f[feat::FOREST] = level("estimated_forest_class") * 42;
    e.f[feat::WATER] = level("estimated_river_class") * 42;
    e.beauty = 55 + e.f[feat::QUIET] / 2 + e.f[feat::FOREST] / 4;
    Some(e)
}

fn major(class: u8, mode: u8) -> bool {
    let c = Class::from_u8(class);
    use Class::*;
    match c {
        Tertiary | Secondary | Primary | Trunk | Motorway | Ferry => true,
        Track | Cycleway | Residential | Unclassified => mode != 2,
        _ => false,
    }
}

type Point = (i32, i32); // longitude, latitude in microdegrees
fn node((lon, lat): Point) -> Node {
    Node {
        lat: lat * 10,
        lon: lon * 10,
    }
}
fn compact(v: u32) -> i32 {
    let mut out = 0;
    for i in 0..15 {
        out |= ((v >> (2 * i)) & 1) << i;
    }
    out as i32
}
/// What the rules made of each set of tags. Sections repeat the same few thousand, and reading
/// them is the slowest part. Holds for one country.
#[derive(Default)]
pub struct Memo(HashMap<Vec<u32>, Option<Edge>>);

/// One section, read on its own: sections are independent, so cores can share the work.
pub struct Part {
    spots: Vec<Spot>,
    links: Vec<(Edge, Point)>,
    geom: Vec<Node>,
}
/// A point of a section and what it says about its node.
struct Spot {
    at: Point,
    /// A node is needed here. In a far section only where a road is kept.
    node: bool,
    info: (i32, u16, bool),
    turns: Vec<(Point, Point, bool)>,
    /// How many of the section's links start here.
    links: u32,
}

pub fn decode(data: &[u8], x: u32, y: u32, land: Land, mode: u8, far: bool, memo: &mut Memo) -> Result<Part, ()> {
    if x >= 360 * 32 || y >= 180 * 32 {
        return Err(());
    }
    let mut b = Bits { data, pos: 0 };
    static KEYS: std::sync::OnceLock<(Schema, Schema)> = std::sync::OnceLock::new();
    let (ways, nodes) = KEYS.get_or_init(|| {
        let (w, n) = include_str!("lookups.dat")
            .split_once("---context:node")
            .unwrap();
        (schema(w), schema(n))
    });
    let edges = Tree::read(
        &mut b,
        ways,
        &mut |pairs| match memo.0.get(&pairs) {
            Some(&known) => known,
            None => {
                let edge = way(&tags(ways, &pairs), land);
                // Rare combinations are endless; without a lid they take a hundred megabytes.
                if memo.0.len() >= 20_000 {
                    memo.0.clear();
                }
                memo.0.insert(pairs, edge);
                edge
            }
        },
        0,
    )?;
    let points = Tree::read(
        &mut b,
        nodes,
        &mut |pairs| {
            let t = tags(nodes, &pairs);
            (access::barrier(&t), tag(&t, "highway") == Some("traffic_signals"))
        },
        0,
    )?;
    let (index, ele, dx, dy, dz) = (b.var()?, b.var()?, b.var()?, b.var()?, b.var()?);
    let size = b.number(5)? as usize;
    if size > 200_000 {
        return Err(());
    }
    let mut ids = vec![0; size];
    b.sorted(&mut ids, 30, 0)?;
    let base = (x as i32 * 31250 - 180000000, y as i32 * 31250 - 90000000);
    let coords: Vec<_> = ids
        .iter()
        .map(|&v| (base.0 + compact(v), base.1 + compact(v >> 1)))
        .collect();
    b.number(10)?; // size of the Java unpacked representation
    let mut height = 0;
    let mut part = Part { spots: Vec::with_capacity(size), links: vec![], geom: vec![] };
    for (i, &p) in coords.iter().enumerate() {
        let mut spot = Spot { at: p, node: !far, info: (0, 0, false), turns: vec![], links: 0 };
        let mut exceptions = 0;
        loop {
            let feature = b.var()?;
            if feature == 0 {
                break;
            }
            let bits = b.number(5)?;
            match feature {
                2 => exceptions = b.low(10)?,
                1 => {
                    let only = b.bit()? != 0;
                    let from = (p.0 + b.diff(10)?, p.1 + b.diff(10)?);
                    let to = (p.0 + b.diff(10)?, p.1 + b.diff(10)?);
                    if mode != 0 && exceptions & mode as u32 == 0 {
                        spot.turns.push((from, to, only));
                    }
                    exceptions = 0;
                }
                _ => b.pos = b.pos.checked_add(bits as usize).ok_or(())?,
            }
        }
        height += b.diff(ele)?;
        let &(blocked, signal) = points.get(&mut b)?;
        spot.info = (height, blocked, signal);
        for _ in 0..b.number(1)? {
            let offset = b.diff(index)?;
            let (reverse, q) = if offset == 0 {
                (b.bit()? != 0, (p.0 + b.diff(dx)?, p.1 + b.diff(dy)?))
            } else {
                (false, *coords.get((i as i32 + offset) as usize).ok_or(())?)
            };
            // Far from the ends of a long trip only the bigger roads are kept, or the phone runs out of memory.
            let edge = edges.get(&mut b)?.filter(|e| !far || major(e.class, mode));
            // The node here also belongs to roads stored in the adjacent cell.
            spot.node |= edge.is_some();
            // External reverse links reference the forward geometry in the adjacent cell.
            if reverse {
                continue;
            }
            let count = b.var()?;
            if count > 100_000 {
                return Err(());
            }
            let geom = part.geom.len();
            let mut prev = p;
            let mut length = 0.;
            for left in (2..=count as i32 + 1).rev() {
                let mid = (
                    prev.0 + b.predicted((q.0 - prev.0) / left)?,
                    prev.1 + b.predicted((q.1 - prev.1) / left)?,
                );
                b.diff(dz)?;
                if edge.is_some() {
                    length += dist(deg(node(prev)), deg(node(mid)));
                    part.geom.push(node(mid));
                }
                prev = mid;
            }
            if let Some(mut e) = edge {
                length += dist(deg(node(prev)), deg(node(q)));
                e.len_dm = (length * 10.).round().max(1.) as u32;
                e.geom = geom as u32;
                part.links.push((e, q));
                spot.links += 1;
            }
        }
        part.spots.push(spot);
    }
    if b.pos.div_ceil(8) != data.len() {
        return Err(());
    }
    Ok(part)
}

#[derive(Default)]
pub struct Roads {
    ids: HashMap<Point, u32>,
    info: Vec<(i32, u16, bool)>,
    restrictions: Vec<(u32, Point, Point, bool)>,
}
impl Roads {
    fn id(&mut self, r: &mut Raw, p: Point) -> u32 {
        *self.ids.entry(p).or_insert_with(|| {
            self.info.push((-32768, 0, false));
            r.nodes.push(node(p));
            r.nodes.len() as u32 - 1
        })
    }

    pub fn add(&mut self, r: &mut Raw, part: Part) {
        let base = r.geom.len() as u32;
        r.geom.extend(part.geom);
        let mut links = part.links.into_iter();
        for spot in &part.spots {
            if spot.node {
                self.id(r, spot.at);
            }
            for (mut e, to) in links.by_ref().take(spot.links as usize) {
                e.a = self.id(r, spot.at);
                e.b = self.id(r, to);
                e.geom += base;
                r.edges.push(e);
            }
        }
        // Once all its roads are in: in a far section a later point's road may be the first to need a node.
        for spot in part.spots {
            let Some(&a) = self.ids.get(&spot.at) else { continue };
            self.info[a as usize] = spot.info;
            self.restrictions.extend(spot.turns.into_iter().map(|(from, to, only)| (a, from, to, only)));
        }
    }

    pub fn finish(self, r: &mut Raw) {
        let mut turns = HashMap::<u32, Vec<u32>>::new();
        for &(via, _, _, _) in &self.restrictions {
            turns.entry(via).or_default();
        }
        for (i, e) in r.edges.iter_mut().enumerate() {
            let (ha, ba, sa) = self.info[e.a as usize];
            let (hb, bb, sb) = self.info[e.b as usize];
            if ha != -32768 && hb != -32768 {
                e.up_dm = ((hb - ha).max(0) * 5 / 2).min(65535) as u16;
                e.down_dm = ((ha - hb).max(0) * 5 / 2).min(65535) as u16;
            }
            e.access &= !((ba | bb) * 17);
            if sa {
                e.flags |= flag::SIGNAL_A;
            }
            if sb {
                e.flags |= flag::SIGNAL_B;
            }
            if let Some(out) = turns.get_mut(&e.a) {
                out.push(i as u32);
            }
            if let Some(out) = turns.get_mut(&e.b) {
                out.push(i as u32 | REV);
            }
        }
        // RD5 names the two roads of a restriction by their next point from the junction, which is a
        // bend as often as the next junction. Matching junctions only, an "only" rule shut every way.
        let next = |half: u32| {
            let (i, back) = ((half & !REV) as usize, half & REV != 0);
            let e = &r.edges[i];
            let end = r.edges.get(i + 1).map_or(r.geom.len(), |n| n.geom as usize);
            let bends = &r.geom[e.geom as usize..end];
            let bend = if back { bends.last() } else { bends.first() };
            bend.copied().unwrap_or(r.nodes[(if back { e.a } else { e.b }) as usize])
        };
        let mut bans = vec![];
        for (via, from, to, only) in self.restrictions {
            let (from, to) = (node(from), node(to));
            let links = &turns[&via];
            for &back in links {
                if next(back) != from {
                    continue;
                }
                for &on in links {
                    if (next(on) == to) != only {
                        bans.push(Ban { from: back ^ REV, via, to: on });
                    }
                }
            }
        }
        r.bans.extend(bans);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn light_is_only_known_from_a_readable_tag() {
        let light = |lit: Option<&str>| {
            let mut tags = vec![("highway", "residential"), ("estimated_town_class", "3")];
            tags.extend(lit.map(|v| ("lit", v)));
            let tags = tags.into_iter().map(|(k, v)| (k.into(), v.into())).collect();
            way(&tags, Land::De).unwrap().flags & (flag::LIT | flag::LIT_KNOWN)
        };
        assert_eq!(light(Some("yes")), flag::LIT | flag::LIT_KNOWN);
        assert_eq!(light(Some("no")), flag::LIT_KNOWN);
        assert_eq!((light(None), light(Some("unknown"))), (flag::LIT, flag::LIT));
    }

    /// The junction is at 0; the road to the north bends before its far end.
    #[test]
    fn restrictions_find_their_road_by_its_first_bend() {
        for only in [false, true] {
            let mut roads = Roads::default();
            let mut r = Raw::default();
            let [via, west, north, east] = [(0, 0), (-30, 0), (10, 30), (30, 0)].map(|p| roads.id(&mut r, p));
            let edge = |a, b, geom| Edge { a, b, geom, ..Edge::default() };
            r.edges = vec![edge(west, via, 0), edge(via, north, 0), edge(via, east, 1)];
            r.geom = vec![node((0, 10))];
            roads.restrictions.push((via, (-30, 0), (0, 10), only));
            roads.finish(&mut r);
            let shut: Vec<u32> = r.bans.iter().map(|b| b.to).collect();
            // From the west: not north, or only north (which rules out turning back and going east).
            assert_eq!(shut, if only { vec![REV, 2] } else { vec![1] }, "only={only}");
            assert!(r.bans.iter().all(|b| b.from == 0 && b.via == via));
        }
    }

    #[test]
    fn bits_are_read_from_the_low_end_and_not_past_the_data() {
        let mut b = Bits { data: &[0b1010_0100, 0xff], pos: 0 };
        // Two zeros, a one, then two bits of the number: 3 + 0.
        assert_eq!((b.var(), b.low(3), b.low(8)), (Ok(3), Ok(5), Ok(0xff)));
        assert_eq!((b.pos, b.low(1)), (16, Err(())));
        assert_eq!(Bits { data: &[0; 8], pos: 0 }.var(), Err(()));
    }
}
