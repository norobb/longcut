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
    format::{Ban, Edge, Node, REV, Raw, feat, flag},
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
    fn low(&mut self, n: u32) -> Result<u32, ()> {
        if n > 30 {
            return Err(());
        }
        let mut v = 0;
        for i in 0..n {
            v |= self.bit()? << i;
        }
        Ok(v)
    }
    fn var(&mut self) -> Result<u32, ()> {
        let mut n = 0;
        while self.bit()? == 0 {
            n += 1;
            if n > 30 {
                return Err(());
            }
        }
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
        make: &impl Fn(&Tags) -> T,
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
        let mut tags = vec![];
        let mut idx = 0usize;
        loop {
            let delta = b.var()?;
            if delta == 0 {
                break;
            }
            idx = idx.checked_add(delta as usize).ok_or(())?;
            let value = b.var()? as usize;
            if let Some((k, values)) = keys.get(idx) {
                // Values 0..6 are the seven most common. Code 7 means unknown.
                let v = match value {
                    0..=6 => values.get(value),
                    7 => None,
                    _ => values.get(value - 1),
                };
                tags.push(((*k).into(), (*v.unwrap_or(&"unknown")).into()));
            }
        }
        Ok(Self::Leaf(make(&tags)))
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

    pub fn cell(
        &mut self,
        r: &mut Raw,
        data: &[u8],
        x: u32,
        y: u32,
        land: Land,
        mode: u8,
    ) -> Result<(), ()> {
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
        let edges = Tree::read(&mut b, ways, &|t| way(t, land), 0)?;
        let points = Tree::read(
            &mut b,
            nodes,
            &|t| {
                (
                    access::barrier(t),
                    tag(t, "highway") == Some("traffic_signals"),
                )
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
        for (i, &p) in coords.iter().enumerate() {
            let a = self.id(r, p);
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
                            self.restrictions.push((a, from, to, only));
                        }
                        exceptions = 0;
                    }
                    _ => b.pos = b.pos.checked_add(bits as usize).ok_or(())?,
                }
            }
            height += b.diff(ele)?;
            let &(blocked, signal) = points.get(&mut b)?;
            self.info[a as usize] = (height, blocked, signal);
            for _ in 0..b.number(1)? {
                let offset = b.diff(index)?;
                let (reverse, q) = if offset == 0 {
                    (b.bit()? != 0, (p.0 + b.diff(dx)?, p.1 + b.diff(dy)?))
                } else {
                    (false, *coords.get((i as i32 + offset) as usize).ok_or(())?)
                };
                let edge = *edges.get(&mut b)?;
                // External reverse links reference the forward geometry in the adjacent cell.
                if reverse {
                    continue;
                }
                let count = b.var()?;
                if count > 100_000 {
                    return Err(());
                }
                let geom = r.geom.len();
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
                        r.geom.push(node(mid));
                    }
                    prev = mid;
                }
                if let Some(mut e) = edge {
                    length += dist(deg(node(prev)), deg(node(q)));
                    e.a = a;
                    e.b = self.id(r, q);
                    e.len_dm = (length * 10.).round().max(1.) as u32;
                    e.geom = geom as u32;
                    r.edges.push(e);
                }
            }
        }
        if b.pos.div_ceil(8) != data.len() {
            return Err(());
        }
        Ok(())
    }

    pub fn finish(self, r: &mut Raw) {
        let mut turns = HashMap::<u32, Vec<(u32, u32)>>::new();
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
                out.push((i as u32, e.b));
            }
            if let Some(out) = turns.get_mut(&e.b) {
                out.push((i as u32 | REV, e.a));
            }
        }
        for (via, from, to, only) in self.restrictions {
            let Some(&src) = self.ids.get(&from) else {
                continue;
            };
            let dst = self.ids.get(&to);
            let links = &turns[&via];
            for &(back, n) in links {
                if n != src {
                    continue;
                }
                for &(next, m) in links {
                    if (Some(&m) == dst) != only {
                        r.bans.push(Ban {
                            from: back ^ REV,
                            via,
                            to: next,
                        });
                    }
                }
            }
        }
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
}
