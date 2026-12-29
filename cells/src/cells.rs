//! Join cells using stable IDs. A native region and the global fallback never
//! share an ID space, so every corridor uses exactly one source.
use crate::{access::Land, rd5};
use longcut_core::format::{Ban, Edge, Graph, Hours, Node, Poi, REV, Raw, Sign};
use std::collections::HashMap;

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
    while !data.is_empty() {
        let x: u32 = read(&mut data)?;
        let y: u32 = read(&mut data)?;
        let len: u32 = read(&mut data)?;
        let cell = take(&mut data, len as usize)?;
        if cell.is_empty() {
            continue;
        }
        if native {
            local.cell(&mut raw, cell)?;
        } else {
            world.cell(
                &mut raw,
                cell,
                x,
                y,
                Land::from_iso(country),
                if mode == 3 { 1 } else { mode },
            )?;
        }
        if raw.edges.len() > 900_000 || raw.geom.len() > 4_000_000 {
            return Err(());
        }
    }
    if native {
        local.finish(&mut raw);
    } else {
        world.finish(&mut raw);
    }
    raw.bans.sort_unstable_by_key(|b| (b.from, b.to));
    raw.link();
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
}
