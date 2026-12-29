//! Pack and inspect regions.
//!   longcut-packer graph --region <id> --data <dir> --out <dir>   writes <out>/graph.bin
//!   longcut-packer stats <graph.bin>
//!   longcut-packer geojson <graph.bin> --bbox S,W,N,E             edges and points to stdout

use serde_json::{Map, Value, json};
use std::{collections::BTreeMap, error::Error, path::{Path, PathBuf}, time::Instant};
use longcut_core::api::{Profile, Taste};
use longcut_core::cost::Ctx;
use longcut_core::format::{Class, Edge, Graph, Meta, Node, PoiKind, access, feat, flag};
use longcut_packer::access::Land;
use longcut_packer::features::{Env, Model};
use longcut_packer::{graph, osm::Osm, pois};

type Res<T> = Result<T, Box<dyn Error>>;

fn main() -> Res<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let opt = |k: &str| args.iter().position(|a| a == k).and_then(|i| args.get(i + 1)).map(String::as_str).ok_or(format!("{k} missing"));
    match args.first().map(String::as_str) {
        Some("graph") => pack(opt("--region")?, Path::new(opt("--data")?), Path::new(opt("--out")?)),
        Some("stats") => stats(Path::new(args.get(1).ok_or("file missing")?)),
        Some("geojson") => geojson(Path::new(args.get(1).ok_or("file missing")?), opt("--bbox")?),
        _ => Err("usage: graph | stats | geojson (see the head of packer/src/main.rs)".into()),
    }
}

/// Attributions per docs/research/data.md; the full texts are in NOTICE.
const ATTRIBUTION: [&str; 5] = [
    "© OpenStreetMap contributors, ODbL 1.0, https://www.openstreetmap.org/copyright",
    "produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved",
    "© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium, CC BY 4.0",
    "Meta and World Resources Institute (WRI) - 2026. Version 2 High Resolution Canopy Height Maps (CHMv2), CC BY 4.0",
    "ScenicOrNot (ODbL) for training the scenery model, https://scenicornot.datasciencelab.co.uk/",
];

fn pack(id: &str, data: &Path, out: &Path) -> Res<()> {
    let t = Instant::now();
    let all: Value = serde_json::from_str(&longcut_packer::regions()?)?;
    let r = all.get(id).ok_or(format!("unknown region {id}"))?;
    let bbox: [f64; 4] = serde_json::from_value(r["bbox"].clone())?;
    let country = r["country"].as_str().ok_or("country")?;
    let land = Land::from_iso(country);
    let names: Vec<String> = serde_json::from_value(r["osm"].clone())?;
    let files: Vec<PathBuf> = names.iter().map(|n| data.join(format!("osm/{n}.osm.pbf"))).collect();

    // The surroundings reach 10 km beyond the crop. If the coast ends there, the sea would run over the land.
    let coast = data.join("osm/coast.osm.pbf");
    let around: Vec<PathBuf> = files.iter().cloned().chain(coast.exists().then_some(coast)).collect();
    let env = Env::new(bbox, &around, data)?;
    let model = Model::load(&PathBuf::from(concat!(env!("CARGO_MANIFEST_DIR"), "/../ml/model.json")))?;
    eprintln!("surroundings loaded, {:.0?}", t.elapsed());
    let o = Osm::read(&files, bbox, |t| graph::wants_node(t) || pois::wants(t), |t| graph::wants_way(t) || pois::wants(t), |t| graph::wants_rel(t) || pois::wants(t))?;
    eprintln!("OSM read, {:.0?}", t.elapsed());
    let mut raw = graph::build(&o, bbox, land, &env, &model);
    raw.meta = Meta {
        id: id.into(),
        name: r["name"]["de"].as_str().unwrap_or(id).into(),
        country: country.into(),
        bbox,
        osm_date: osm_date(&files)?,
        attribution: ATTRIBUTION.map(String::from).to_vec(),
    };
    pois::find(&o, &mut raw);
    raw.cameras = pois::cameras(&o, bbox);
    eprintln!("graph done, {:.0?}", t.elapsed());

    std::fs::create_dir_all(out)?;
    let (tmp, file) = (out.join("graph.bin.tmp"), out.join("graph.bin"));
    raw.write(&tmp)?;
    // Check first, then replace in one step.
    Graph::open(&tmp)?;
    std::fs::rename(&tmp, &file)?;
    stats(&file)
}

/// Oldest state of the extracts as YYYY-MM-DD.
fn osm_date(files: &[PathBuf]) -> Res<String> {
    let mut oldest = i64::MAX;
    for f in files {
        let head = osmpbf::BlobReader::from_path(f)?.next().ok_or("empty OSM file")??.to_headerblock()?;
        oldest = oldest.min(head.osmosis_replication_timestamp().ok_or("OSM file without a date")?);
    }
    // Civil date from days since 1970 (Howard Hinnant, civil_from_days).
    let z = oldest.div_euclid(86400) + 719_468;
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    Ok(format!("{:04}-{m:02}-{:02}", yoe + z.div_euclid(146_097) * 400 + (m <= 2) as i64, doy - (153 * mp + 2) / 5 + 1))
}

fn stats(file: &Path) -> Res<()> {
    let g = Graph::open(file)?;
    println!("{} ({}, {}), OSM {}", g.meta.name, g.meta.id, g.meta.country, g.meta.osm_date);
    println!("{:.1} MB, {} nodes, {} edges, {} points", std::fs::metadata(file)?.len() as f64 / 1e6, g.nodes().len(), g.edges().len(), g.pois().len());
    let km = |f: &dyn Fn(&Edge) -> bool| g.edges().iter().filter(|e| f(e)).map(|e| e.len_dm as f64 / 1e4).sum::<f64>();
    let ctx = |p, t| Ctx::new(p, Taste::default(), t, [0.0, 0.0]);
    let (foot, bike, scooter, later, car) = (ctx(Profile::Foot, 0), ctx(Profile::Bike, 0), ctx(Profile::Scooter, 0), ctx(Profile::Scooter, flag::SCOOTER_CUTOFF), ctx(Profile::Car, 0));
    let rides = |c: &Ctx, e: &Edge| [false, true].iter().any(|&r| c.allowed(e, r) && !c.pushes(e, r));
    println!("\nClass              edges       km   foot km   bike km  e-scooter    2027+      push    car km");
    let row = |name: &str, only: &dyn Fn(&Edge) -> bool| {
        let n = g.edges().iter().filter(|e| only(e)).count();
        let c = |f: &dyn Fn(&Edge) -> bool| km(&|e| only(e) && f(e));
        println!("{name:14} {n:9} {:8.0} {:9.0} {:9.0} {:10.0} {:8.0} {:9.0} {:9.0}", c(&|_| true), c(&|e| rides(&foot, e)), c(&|e| rides(&bike, e)), c(&|e| rides(&scooter, e)), c(&|e| rides(&later, e)), c(&|e| e.access & (access::PUSH | access::PUSH << access::BACK) != 0), c(&|e| rides(&car, e)));
    };
    for c in 0..=17 {
        row(&format!("{:?}", Class::from_u8(c)), &|e| e.class == c);
    }
    row("total", &|_| true);
    println!();
    for (n, f) in FLAGS {
        println!("{n:14} {:8.1} km", km(&|e| e.has(f)));
    }
    println!("sac_scale >= 3 {:8.1} km", km(&|e| e.sac >= 3));
    println!("climb {:.1} m per km (both directions)", g.edges().iter().map(|e| (e.up_dm as f64 + e.down_dm as f64) / 10.0).sum::<f64>() / km(&|_| true));
    let mut kinds: BTreeMap<String, usize> = BTreeMap::new();
    for p in g.pois() {
        *kinds.entry(format!("{:?}", PoiKind::ALL[p.kind as usize])).or_default() += 1;
    }
    println!("points: {kinds:?}");
    println!("turn restrictions {}, speed cameras {}, signposts {}, opening hours {}", g.bans().len(), g.cameras().len(), g.signs().len(), g.hours().len());
    let mut top: Vec<_> = g.pois().iter().collect();
    top.sort_by_key(|p| std::cmp::Reverse(p.rank));
    println!("most important: {}", top.iter().take(25).map(|p| format!("{} {}", g.string(p.name), p.rank)).collect::<Vec<_>>().join(", "));
    Ok(())
}

const FLAGS: [(&str, u32); 19] = [
    ("lit", flag::LIT),
    ("lit_known", flag::LIT_KNOWN),
    ("steps", flag::STEPS),
    ("tunnel", flag::TUNNEL),
    ("bridge", flag::BRIDGE),
    ("danger_foot", flag::DANGER_FOOT),
    ("danger_bike", flag::DANGER_BIKE),
    ("destination", flag::DESTINATION),
    ("roundabout", flag::ROUNDABOUT),
    ("crossing", flag::CROSSING),
    ("sidepath", flag::SIDEPATH),
    ("ferry", flag::FERRY),
    ("signal_b", flag::SIGNAL_B),
    ("signal_a", flag::SIGNAL_A),
    ("promenade", flag::PROMENADE),
    ("scooter_later", flag::SCOOTER_LATER),
    ("toll", flag::TOLL),
    ("motorway_link", flag::MOTORWAY_LINK),
    ("speed_assumed", flag::SPEED_ASSUMED),
];

fn geojson(file: &Path, bbox: &str) -> Res<()> {
    let g = Graph::open(file)?;
    let b: Vec<f64> = bbox.split(',').map(str::parse).collect::<Result<_, _>>()?;
    let [s, w, n, e] = b[..] else { return Err("--bbox S,W,N,E".into()) };
    let ll = |p: &Node| [p.lon as f64 * 1e-7, p.lat as f64 * 1e-7];
    let inside = |p: &Node| (w..=e).contains(&ll(p)[0]) && (s..=n).contains(&ll(p)[1]);
    let bits = |a: u16| [('F', access::FOOT), ('B', access::BIKE), ('S', access::SCOOTER), ('P', access::PUSH), ('C', access::CAR), ('D', access::CAR_DEST)].iter().filter(|x| a & x.1 != 0).map(|x| x.0).collect::<String>();
    let mut out = vec![];
    for (i, x) in g.edges().iter().enumerate() {
        let line = g.line(i as u32, false);
        if !line.iter().any(inside) {
            continue;
        }
        let mut p = Map::new();
        p.insert("id".into(), json!(i));
        p.insert("name".into(), json!(g.string(x.name)));
        p.insert("class".into(), json!(format!("{:?}", Class::from_u8(x.class))));
        p.insert("surface".into(), json!(x.surface));
        p.insert("ab".into(), json!(bits(x.access(false))));
        p.insert("ba".into(), json!(bits(x.access(true))));
        p.insert("m".into(), json!(x.len_dm as f64 / 10.0));
        p.insert("up".into(), json!(x.up_dm as f64 / 10.0));
        p.insert("down".into(), json!(x.down_dm as f64 / 10.0));
        p.insert("sac".into(), json!(x.sac));
        p.insert("kmh".into(), json!(x.speed));
        p.insert("flags".into(), json!(FLAGS.iter().filter(|f| x.has(f.1)).map(|f| f.0).collect::<Vec<_>>().join(" ")));
        p.insert("beauty".into(), json!(x.beauty));
        if let Ok(k) = g.hours().binary_search_by_key(&(i as u32), |h| h.edge) {
            p.insert("hours".into(), json!(g.string(g.hours()[k].spec)));
        }
        for (k, v) in feat::NAMES.iter().zip(x.f) {
            p.insert((*k).into(), json!(v));
        }
        out.push(json!({ "type": "Feature", "geometry": { "type": "LineString", "coordinates": line.iter().map(ll).collect::<Vec<_>>() }, "properties": p }));
    }
    for p in g.pois() {
        let at = Node { lat: p.lat, lon: p.lon };
        if inside(&at) {
            out.push(json!({ "type": "Feature", "geometry": { "type": "Point", "coordinates": ll(&at) }, "properties": { "kind": format!("{:?}", PoiKind::ALL[p.kind as usize]), "name": g.string(p.name), "rank": p.rank } }));
        }
    }
    println!("{}", json!({ "type": "FeatureCollection", "features": out }));
    Ok(())
}
