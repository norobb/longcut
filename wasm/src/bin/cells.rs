//! Split a prepared Longcut graph from stdin into independently cacheable road cells.
//! The client remaps original node/edge IDs when joining a set of cells.
use bytemuck::{bytes_of, cast_slice};
use longcut_core::format::{Graph, Node};
use std::{
    collections::HashMap,
    env, fs,
    io::{self, Read},
    path::PathBuf,
};

fn main() -> io::Result<()> {
    let dir = PathBuf::from(env::args_os().nth(1).expect("output directory"));
    let mut data = vec![];
    io::stdin().read_to_end(&mut data)?;
    let g = Graph::from_bytes(&data)?;
    let mut cells = HashMap::<(i32, i32), Vec<u8>>::new();
    let key = |n: Node| {
        (
            n.lon.div_euclid(156250) + 180 * 64,
            n.lat.div_euclid(156250) + 90 * 64,
        )
    };
    let text = |cell: &mut Vec<u8>, id| {
        let s = g.string(id);
        cell.extend((s.len() as u16).to_le_bytes());
        cell.extend(s.as_bytes());
    };
    for (i, edge) in g.edges().iter().enumerate() {
        let a = g.nodes()[edge.a as usize];
        let b = g.nodes()[edge.b as usize];
        let cell = cells.entry(key(a)).or_default();
        let geom = g.geom(i as u32);
        cell.push(1);
        cell.extend((i as u32).to_le_bytes());
        cell.extend(bytes_of(&a));
        cell.extend(bytes_of(&b));
        cell.extend(bytes_of(edge));
        text(cell, edge.name);
        cell.extend((geom.len() as u32).to_le_bytes());
        cell.extend(cast_slice::<_, u8>(geom));
    }
    for ban in g.bans() {
        let cell = cells.entry(key(g.nodes()[ban.via as usize])).or_default();
        cell.push(2);
        cell.extend(bytes_of(ban));
    }
    for p in g.pois() {
        let cell = cells
            .entry(key(Node {
                lat: p.lat,
                lon: p.lon,
            }))
            .or_default();
        cell.push(3);
        cell.extend(bytes_of(p));
        text(cell, p.name);
    }
    for s in g.signs() {
        let e = &g.edges()[(s.half & !longcut_core::format::REV) as usize];
        let cell = cells.entry(key(g.nodes()[e.a as usize])).or_default();
        cell.push(4);
        cell.extend(s.half.to_le_bytes());
        text(cell, s.exit);
        text(cell, s.dest);
    }
    for h in g.hours() {
        let e = &g.edges()[h.edge as usize];
        let cell = cells.entry(key(g.nodes()[e.a as usize])).or_default();
        cell.push(5);
        cell.extend(h.edge.to_le_bytes());
        text(cell, h.spec);
    }
    fs::create_dir_all(&dir)?;
    for ((x, y), data) in cells {
        fs::write(dir.join(format!("{x}-{y}")), data)?;
    }
    Ok(())
}
