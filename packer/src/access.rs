//! Access, way class and danger of a way from its OSM tags. Implements docs/research/rules.md, section 3.

use crate::osm::{Tags, tag};
use longcut_core::format::{Class, NO_LIMIT, Surface, access, flag};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Land {
    De,
    Es,
    Fr,
    It,
    Pt,
    Nl,
    Pl,
    Tr,
    At,
    Ch,
    /// Unknown: e-scooter by pushing only, cautious speed limits.
    Other,
}

/// Statutory speed limits for cars without a sign, km/h.
pub struct Speeds {
    pub urban: u8,
    pub rural: u8,
    /// Expressway (motorroad).
    pub motorroad: u8,
    pub motorway: u8,
    pub living: u8,
}

/// Walking pace.
const WALK: u8 = 7;

impl Land {
    pub fn from_iso(code: &str) -> Land {
        use Land::*;
        match code {
            "DE" => De,
            "ES" => Es,
            "FR" => Fr,
            "IT" => It,
            "PT" => Pt,
            "NL" => Nl,
            "PL" => Pl,
            "TR" => Tr,
            "AT" => At,
            "CH" => Ch,
            _ => Other,
        }
    }

    /// From https://wiki.openstreetmap.org/wiki/Default_speed_limits (with legal sources), checked 2026-12-25.
    /// Where a value is missing there (expressway, living street), the lower neighboring value applies.
    pub fn speeds(self) -> Speeds {
        let s = |urban, rural, motorroad, motorway, living| Speeds { urban, rural, motorroad, motorway, living };
        match self {
            Land::De => s(50, 100, 100, NO_LIMIT, WALK),
            Land::Es => s(30, 90, 90, 120, 10),
            Land::Fr => s(50, 80, 80, 130, 20),
            Land::It => s(50, 90, 90, 130, 30),
            Land::Pt => s(50, 90, 100, 120, 20),
            Land::Nl => s(50, 80, 100, 130, 15),
            Land::Pl => s(50, 90, 100, 140, 20),
            Land::Tr => s(50, 90, 90, 120, 30),
            Land::At => s(50, 100, 100, 130, WALK),
            Land::Ch => s(50, 80, 100, 120, 20),
            Land::Other => s(30, 70, 80, 100, WALK),
        }
    }
}

/// Areas a way lies in (bits of `Place`).
pub mod place {
    pub const URBAN: u16 = 1;
    /// Parks and forest only count in the state of Hamburg (GrAnlV, LWaldG).
    pub const PARK: u16 = 2;
    pub const FOREST: u16 = 4;
    pub const MONTGO: u16 = 8;
    pub const BEACH: u16 = 16;
    pub const MILITARY: u16 = 32;
    /// Port, construction site, quarry: service roads there are not public.
    pub const PREMISES: u16 = 64;
    pub const INDUSTRIAL: u16 = 128;
    pub const PLAYGROUND: u16 = 256;
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Rules {
    pub access: u16,
    pub class: Class,
    pub surface: Surface,
    pub sac: u8,
    pub flags: u32,
    /// Speed limit for cars per direction.
    pub speed: [u8; 2],
}

/// Value of an access key, from the strictest to the freest.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
enum V {
    No,
    Sidepath,
    Dismount,
    Dest,
    Yes,
}

fn value(s: &str) -> V {
    let one = |v: &str| match v.trim() {
        "yes" | "designated" | "permissive" | "official" | "optional_sidepath" | "only" => V::Yes,
        "destination" | "customers" | "delivery" => V::Dest,
        "dismount" => V::Dismount,
        "use_sidepath" => V::Sidepath,
        _ => V::No,
    };
    // `destination;agricultural` allows both; an explicit `no` in the list wins.
    if s.split(';').any(|v| v.trim() == "no") { V::No } else { s.split(';').map(one).max().unwrap_or(V::No) }
}

/// Strictest value from `*:conditional`. Conditions on weight, dimensions and hazardous goods never concern us.
fn conditional(s: &str) -> Option<V> {
    let mut depth = 0;
    s.split(|c| {
        depth += (c == '(') as i32 - (c == ')') as i32;
        c == ';' && depth <= 0
    })
    .filter_map(|r| r.split_once('@'))
    .filter(|(_, c)| !["weight", "height", "length", "width", "axle", "hazmat", "trailer"].iter().any(|k| c.contains(k)))
    .map(|(v, _)| value(v.trim()))
    .min()
}

/// How far a vehicle may go.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
enum Go {
    No,
    Push,
    Ride,
}

/// Edge facility of a road (sidewalk or cycleway).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Side {
    Unknown,
    None,
    /// Mapped as its own line.
    Separate,
    Own,
}

struct Way<'a> {
    tags: &'a Tags,
    /// Tags derived from `traffic_sign`; apply where nothing explicit is given.
    sign: Vec<(&'static str, &'static str)>,
    land: Land,
    at: u16,
    class: Class,
    urban: bool,
    name: String,
}

/// Key of the profile that decided.
type Hit<'k> = Option<(&'k str, V)>;

impl<'a> Way<'a> {
    fn get(&self, key: &str) -> Option<&'a str> {
        let sign = || self.sign.iter().find(|s| s.0 == key).map(|s| s.1);
        match tag(self.tags, key) {
            Some("yes") if key == "bicycle" && sign() == Some("designated") => Some("designated"),
            Some(v) => Some(v),
            None => sign(),
        }
    }
    fn is(&self, key: &str, values: &[&str]) -> bool {
        self.get(key).is_some_and(|v| values.contains(&v))
    }
    fn on(&self, bit: u16) -> bool {
        self.at & bit != 0
    }

    /// Most specific key first, per key the direction first. Second value: tightening
    /// by conditions we do not evaluate.
    fn pick<'k>(&self, keys: &[&'k str], back: bool) -> (Hit<'k>, Hit<'k>) {
        let mut cap: Hit = None;
        for &k in keys {
            if let Some(v) = tag(self.tags, &format!("{k}:conditional")).and_then(conditional)
                && cap.is_none_or(|c| v < c.1)
            {
                cap = Some((k, v));
            }
            let dir = format!("{k}:{}", if back { "backward" } else { "forward" });
            if let Some(v) = self.get(&dir).or_else(|| self.get(k)) {
                return (Some((k, value(v))), cap);
            }
        }
        (None, cap)
    }

    fn speed(&self) -> Option<u32> {
        let v = self.get("maxspeed")?;
        let digits: String = v.chars().skip_while(|c| !c.is_ascii_digit()).take_while(char::is_ascii_digit).collect();
        match digits.parse::<u32>() {
            Ok(n) if v.contains("mph") => Some(n * 8 / 5),
            Ok(n) => Some(n),
            _ if v == "none" => Some(130),
            _ if v == "walk" || v.contains("living") => Some(10),
            _ => None,
        }
    }
    /// Lanes per direction.
    fn lanes(&self) -> Option<u32> {
        let n: u32 = self.get("lanes")?.parse().ok()?;
        Some(if self.is("oneway", &["yes", "-1"]) { n } else { n.div_ceil(2) })
    }

    fn sides(&self, key: &str, read: impl Fn(&str) -> Side) -> Side {
        let v: Vec<Side> = [String::new(), ":both".into(), ":left".into(), ":right".into()]
            .iter()
            .filter_map(|s| self.get(&format!("{key}{s}")).map(&read))
            .collect();
        [Side::Own, Side::Separate, Side::None].into_iter().find(|s| v.contains(s)).unwrap_or(Side::Unknown)
    }
    fn sidewalk(&self) -> Side {
        self.sides("sidewalk", |v| match v {
            "separate" | "use_sidepath" => Side::Separate,
            "no" | "none" => Side::None,
            _ => Side::Own,
        })
    }
    fn cycleway(&self) -> Side {
        if !road(self.class) {
            return Side::Unknown;
        }
        self.sides("cycleway", |v| match v {
            "track" | "lane" | "opposite_track" | "opposite_lane" | "share_busway" | "shoulder" => Side::Own,
            "separate" | "sidepath" | "use_sidepath" => Side::Separate,
            "no" | "none" => Side::None,
            _ => Side::Unknown,
        })
    }
    fn sidewalk_cycling(&self) -> bool {
        ["left", "right", "both"].iter().any(|s| self.is(&format!("sidewalk:{s}:bicycle"), &["yes", "designated"]))
    }
    fn cycle_street(&self) -> bool {
        self.is("bicycle_road", &["yes"]) || self.is("cyclestreet", &["yes"])
    }
    fn tunnel(&self) -> bool {
        self.get("tunnel").is_some_and(|v| !matches!(v, "no" | "building_passage" | "culvert"))
    }

    /// Walkable? Second value: destination traffic only.
    fn foot(&self, back: bool) -> (bool, bool) {
        let one_way = match self.get("conveying").or_else(|| self.get("oneway:foot")) {
            Some("forward" | "yes") if self.get("conveying") != Some("yes") => back,
            Some("backward" | "-1") => !back,
            Some("reversible") => true,
            _ => false,
        };
        if one_way {
            return (false, false);
        }
        let (hit, cap) = self.pick(&["foot", "access"], back);
        let base = self.foot_default();
        let apply = |h: Hit| match h {
            Some(("foot", v)) => (v >= V::Dest, v == V::Dest),
            Some((_, v)) => (v >= V::Dest && base, v == V::Dest),
            None => (base, false),
        };
        let (a, b) = (apply(hit), apply(cap));
        (a.0 && (cap.is_none() || b.0), a.1 || cap.is_some() && b.1)
    }

    fn foot_default(&self) -> bool {
        let walk = self.sidewalk();
        match self.class {
            Class::Trunk => walk == Side::Own,
            Class::Bridleway | Class::Corridor => false,
            Class::Cycleway => walk == Side::Own,
            _ if walk == Side::Separate && road(self.class) => false,
            c if road(c) && self.tunnel() && self.urban && self.speed().is_none_or(|s| s > 30) => walk == Side::Own,
            _ => true,
        }
    }

    /// One-way rule: is `back` the forbidden direction for bikes? Second value: opened for bikes only.
    fn against(&self, back: bool) -> (bool, bool) {
        let turn = |v: &str| match v {
            "yes" | "true" | "1" => Some(back),
            "-1" | "reverse" => Some(!back),
            "no" | "alternating" => Some(false),
            _ => Some(true),
        };
        let round = self.is("junction", &["roundabout", "circular"]);
        let all = self.get("oneway").or(round.then_some("yes")).and_then(turn).unwrap_or(false);
        let opposite = ["cycleway", "cycleway:left", "cycleway:right", "cycleway:both"].iter().any(|k| self.get(k).is_some_and(|v| v.starts_with("opposite")))
            || ["left", "right", "both"].iter().any(|s| self.is(&format!("cycleway:{s}:oneway"), &["no", "-1"]));
        let dir = if back { "bicycle:backward" } else { "bicycle:forward" };
        let bike = match self.get("oneway:bicycle").and_then(turn) {
            Some(v) => v,
            None => all && !opposite && !self.get(dir).is_some_and(|v| value(v) >= V::Dest),
        };
        (bike, all && !bike)
    }

    fn bike(&self, back: bool, foot: bool) -> (Go, bool) {
        let push = if foot { Go::Push } else { Go::No };
        let base = self.bike_default(push);
        let (hit, cap) = self.pick(&["bicycle", "vehicle", "access"], back);
        let explicit = hit.is_some_and(|h| h.0 == "bicycle" && h.1 >= V::Dest);
        let trail = matches!(self.class, Class::Path | Class::Footway);
        if self.on(place::MONTGO) && trail || self.on(place::BEACH) && !road(self.class) && !explicit {
            return (Go::No, false);
        }
        let apply = |h: Hit| match h {
            Some(("bicycle", V::Yes | V::Dest)) => Go::Ride,
            Some(("bicycle" | "vehicle", V::No | V::Sidepath | V::Dismount)) => push,
            Some((_, V::Yes | V::Dest)) | None => base,
            Some(_) => Go::No,
        };
        let mut go = apply(hit);
        if cap.is_some() {
            go = go.min(apply(cap));
        }
        let rough = matches!(self.class, Class::Path | Class::Footway | Class::Track)
            && (self.is("smoothness", &["horrible", "very_horrible", "impassable"])
                || self.is("sac_scale", &["mountain_hiking"])
                || self.get("mtb:scale").is_some_and(|v| !v.starts_with(['0', '1'])));
        if matches!(self.class, Class::Steps | Class::Corridor) || self.on(place::PLAYGROUND) || rough || self.against(back).0 {
            go = go.min(push);
        }
        (go, [hit, cap].into_iter().flatten().any(|h| h.1 == V::Dest))
    }

    fn bike_default(&self, push: Go) -> Go {
        match self.class {
            Class::Trunk if self.cycleway() != Side::Own && !self.sidewalk_cycling() => Go::No,
            Class::Bridleway | Class::Corridor => Go::No,
            Class::Pedestrian | Class::Steps => push,
            // In Hamburg parks and forests you may ride on paths, a sidewalk is not one of them.
            Class::Footway if self.at & (place::PARK | place::FOREST) != 0 && self.get("footway").is_none() => Go::Ride,
            Class::Footway => if via_verda(&self.name) && self.land == Land::Es { Go::Ride } else { push },
            // A path signed for pedestrians only is a footway.
            Class::Path if self.is("foot", &["designated", "official"]) => push,
            _ => Go::Ride,
        }
    }

    /// E-scooter. `later` = German rules from 2027-03-01.
    fn scooter(&self, back: bool, foot: bool, bike: Go, later: bool) -> Go {
        let push = if foot { Go::Push } else { Go::No };
        if !matches!(self.land, Land::De | Land::Es) {
            return push.min(bike);
        }
        let (barred, bike_only) = self.against(back);
        let wrong_way = barred || bike_only && !later;
        let limit = |g: Go| if wrong_way { g.min(push) } else { g };
        if let (Some((_, v)), cap) = self.pick(&["small_electric_vehicle", "electric_scooter"], back) {
            let v = cap.map_or(v, |c| v.min(c.1));
            return match v {
                V::Yes | V::Dest => limit(Go::Ride),
                V::Dismount | V::Sidepath => push,
                V::No => Go::No,
            };
        }
        // Keys for bikes apply too; `access=no` is not opened even by `bicycle=yes`.
        let shut = |keys| {
            let (hit, cap) = self.pick(keys, back);
            [hit, cap].into_iter().flatten().map(|h| h.1).min().unwrap_or(V::Yes)
        };
        if shut(&["access"]) < V::Dest && tag(self.tags, "vehicle").is_none_or(|v| value(v) < V::Dest) {
            return Go::No;
        }
        let g = if self.land == Land::De { self.scooter_de(push, bike, later, back, shut(&["vehicle"]), shut(&["motor_vehicle"])) } else { self.scooter_es(push, bike, shut(&["vehicle"])) };
        limit(g).min(bike)
    }

    fn scooter_de(&self, push: Go, bike: Go, later: bool, back: bool, vehicle: V, motor: V) -> Go {
        use Class::*;
        let signed = self.is("bicycle", &["designated", "official"]);
        let opened = self.pick(&["bicycle"], back).0.is_some_and(|h| h.1 >= V::Dest);
        let way = matches!(self.class, Path | Footway | Track | Pedestrian | Service);
        if self.on(place::PARK) && way && !signed {
            return push;
        }
        if self.on(place::FOREST) && way || self.on(place::BEACH) && !road(self.class) {
            return Go::No;
        }
        if vehicle < V::Dest && !(later && opened) {
            return push;
        }
        // Sign 260 today also applies to e-scooters, even with the "residents free" plate.
        if !later && motor < V::Yes && (road(self.class) || self.class == Track) && !signed && !self.cycle_street() {
            return push;
        }
        match self.class {
            Path | Track => if signed || later && opened { Go::Ride } else { Go::No },
            Footway if signed => Go::Ride,
            Footway | Pedestrian => if later && opened { Go::Ride } else { push },
            Bridleway | Steps | Corridor => Go::No,
            Trunk if self.cycleway() != Side::Own => Go::No,
            // Today an existing cycleway must be used.
            c if road(c) && !later && self.cycleway() == Side::Separate => push,
            _ => bike,
        }
    }

    fn scooter_es(&self, push: Go, bike: Go, vehicle: V) -> Go {
        use Class::*;
        if self.on(place::BEACH) && !road(self.class) || self.on(place::MONTGO) && matches!(self.class, Path | Footway | Track) || via_verda(&self.name) {
            return Go::No;
        }
        if self.is("bicycle", &["no", "use_sidepath"]) {
            return Go::No;
        }
        if vehicle < V::Dest {
            return push;
        }
        let signed = self.is("bicycle", &["designated", "official"]);
        // Where driving is slow, the e-scooter may go too; `ref` marks through roads between places and inside them.
        let calm = self.urban && self.get("ref").is_none() && !self.tunnel();
        let slow = self.speed().is_some_and(|s| s <= 30);
        let ok = match self.class {
            Cycleway => true,
            Footway if signed && !promenade(&self.name) => true,
            Footway | Pedestrian => return push,
            Path | Track => signed,
            Steps | Bridleway | Corridor => false,
            LivingStreet => !self.tunnel(),
            Service => self.urban && !self.tunnel(),
            Residential => calm && (slow || self.speed().is_none() && self.lanes().is_none_or(|l| l <= 1)),
            Unclassified | Tertiary => calm && slow,
            _ => false,
        };
        let own_track = !self.urban && road(self.class) && ["cycleway", "cycleway:both", "cycleway:left", "cycleway:right"].iter().any(|k| self.is(k, &["track"]));
        // Pushing stays allowed on the sidewalk next to a road that is too fast; else every town breaks into islands.
        let walk = self.urban && road(self.class) && self.sidewalk() == Side::Own;
        if ok || own_track { bike } else if walk { push } else { Go::No }
    }

    /// May cars go in this direction? `Some(true)`: only if start or destination lie there.
    fn car(&self, back: bool) -> Option<bool> {
        use Class::*;
        let public = matches!(self.class, Motorway | Trunk | Primary | Secondary | Tertiary | Unclassified | Residential | LivingStreet | Service);
        if !public && !matches!(self.class, Track | Pedestrian) || self.is("service", &["emergency_access"]) || self.against_car(back) {
            return None;
        }
        // Closed premises: only major roads or ways explicitly opened for cars.
        let through = matches!(self.class, Motorway | Trunk | Primary | Secondary | Tertiary);
        let opened = ["motorcar", "motor_vehicle", "vehicle", "access"].iter().any(|k| self.get(k).is_some_and(|v| value(v) >= V::Yes));
        if !opened && !through && (self.on(place::MILITARY) || self.on(place::PREMISES) && matches!(self.class, Service | Track)) {
            return None;
        }
        let keys = ["motorcar", "motor_vehicle", "vehicle", "access"];
        // For cars private means: in for whoever wants to get there, but never through.
        let drive = |v: &str| if v.split(';').any(|v| v.trim() == "private") && value(v) == V::No && !v.contains("no") { V::Dest } else { value(v) };
        let hit = keys.iter().find_map(|&k| {
            let dir = format!("{k}:{}", if back { "backward" } else { "forward" });
            self.get(&dir).or_else(|| self.get(k)).map(|v| (k, drive(v)))
        });
        let mut may = match hit {
            // `access=yes` alone does not turn a dirt track into a car road.
            Some(("access", _)) if !public => V::No,
            Some((_, v)) => v,
            None if public => V::Yes,
            None => V::No,
        };
        if let Some(cap) = keys.iter().find_map(|k| tag(self.tags, &format!("{k}:conditional")).and_then(conditional)) {
            may = may.min(cap);
        }
        if may < V::Dest {
            return None;
        }
        let ends_only = may == V::Dest
            || self.is("service", &["driveway", "drive-through", "parking_aisle"])
            || self.cycle_street() && hit.is_none_or(|h| h.0 == "access")
            || self.class == Service && self.on(place::INDUSTRIAL) && !opened;
        Some(ends_only)
    }

    /// One-way for cars: is `back` the forbidden direction?
    fn against_car(&self, back: bool) -> bool {
        let implied = self.is("junction", &["roundabout", "circular"]) || self.class == Class::Motorway;
        match ["oneway:motorcar", "oneway:motor_vehicle", "oneway:vehicle", "oneway"].iter().find_map(|k| self.get(k)) {
            Some("yes" | "true" | "1") => back,
            Some("-1" | "reverse") => !back,
            Some("no" | "alternating") => false,
            // `reversible` and unknown values: do not drive at all.
            Some(_) => true,
            None => implied && back,
        }
    }

    /// Speed limit for cars and whether it is only the national default.
    fn limit(&self, back: bool, surface: Surface) -> (u8, bool) {
        let table = self.land.speeds();
        // `DE:urban`, `DE:zone30`, `ES:zone:20`, `DE:rural` …
        let zone = |v: &str| {
            let (_, kind) = v.split_once(':')?;
            match kind {
                "urban" => Some(table.urban),
                "rural" => Some(table.rural),
                "motorway" => Some(table.motorway),
                "trunk" | "motorroad" => Some(table.motorroad),
                "living_street" => Some(table.living),
                _ => kind.trim_start_matches("zone").trim_start_matches(':').parse().ok(),
            }
        };
        let read = |v: &str| match v {
            "none" => Some(NO_LIMIT),
            "walk" => Some(WALK),
            _ if v.starts_with(|c: char| c.is_ascii_digit()) => kmh(v).map(|n| n.min(254) as u8),
            _ => zone(v),
        };
        let dir = if back { "maxspeed:backward" } else { "maxspeed:forward" };
        let tagged = self.get(dir).or_else(|| self.get("maxspeed")).and_then(read);
        let zoned = || ["maxspeed:type", "source:maxspeed", "zone:maxspeed", "zone:traffic"].iter().find_map(|k| self.get(k).and_then(zone));
        if let Some(v) = tagged.or_else(zoned) {
            return (v, false);
        }
        let v = match self.class {
            // Spain: urban motorway 80.
            Class::Motorway if self.land == Land::Es && self.urban => 80,
            Class::Motorway => table.motorway,
            _ if self.is("motorroad", &["yes"]) => table.motorroad,
            Class::LivingStreet => table.living,
            _ if self.cycle_street() => 30,
            _ if self.land == Land::Es && !matches!(surface, Surface::Paved | Surface::Cobble) => 30,
            _ if self.urban && self.land == Land::Es && self.lanes().is_some_and(|l| l >= 2) => 50,
            _ if self.urban => table.urban,
            _ => table.rural,
        };
        (v, true)
    }

    /// Fast or large road without space of its own for the profile.
    fn danger(&self, side: Side, foot: bool) -> bool {
        use Class::*;
        let big = matches!(self.class, Tertiary | Secondary | Primary | Trunk);
        if !road(self.class) || side == Side::Own || self.get("shoulder").is_some_and(|v| v != "no") || !foot && self.cycle_street() {
            return false;
        }
        let tagged = self.speed();
        let speed = tagged.unwrap_or(match (self.land, self.urban) {
            (Land::Es, true) => if big || self.lanes().is_some_and(|l| l > 1) { 50 } else { 30 },
            (Land::Es, false) => 90,
            (_, true) => 50,
            (_, false) => 100,
        });
        if self.tunnel() && speed > 30 {
            return true;
        }
        if !big {
            // Minor roads are mostly empty; dangerous only if they are built up and fast.
            return tagged.is_some_and(|s| s >= 70) && (self.lanes().is_some() || self.get("ref").is_some());
        }
        if !self.urban {
            return speed > 50;
        }
        let wide = self.lanes().is_some_and(|l| l >= 2);
        match (foot, side) {
            (true, Side::Unknown) => speed > 50 || wide && speed > 30,
            (true, _) => speed > 30,
            (false, _) if matches!(self.class, Primary | Trunk) => speed >= 50,
            (false, Side::Unknown) => speed > 50 || wide && speed > 30,
            (false, _) => speed > 50 || self.class == Secondary && speed >= 50 || wide && speed > 30,
        }
    }
}

/// Carriageway for general traffic.
pub fn road(c: Class) -> bool {
    use Class::*;
    matches!(c, Residential | Unclassified | Tertiary | Secondary | Primary | Trunk | Service | LivingStreet | Motorway)
}

pub fn via_verda(name: &str) -> bool {
    ["via verda", "vía verde", "via verde", "camí natural", "camino natural"].iter().any(|n| name.contains(n))
}

/// Name of a beach or waterfront promenade (lower case).
pub fn promenade(name: &str) -> bool {
    ["passeig marítim", "paseo marítimo", "passeig de la mar", "marineta cas", "promenade", "strandweg", "elbuferweg", "uferweg", "paseo del mar"]
        .iter()
        .any(|n| name.contains(n))
}

/// Traffic signs translated to tags (only those that regulate access).
fn signs(tags: &Tags) -> Vec<(&'static str, &'static str)> {
    let Some(s) = tag(tags, "traffic_sign") else { return vec![] };
    let codes: Vec<&str> = s.split([',', ';']).map(|c| c.trim().trim_start_matches("DE:").split(['[', ' ']).next().unwrap_or("")).collect();
    let has = |c: &str| codes.contains(&c);
    let mut v = vec![];
    let residents = has("1020-30");
    if has("237") {
        v.extend([("bicycle", "designated"), ("foot", "no")]);
    }
    if codes.iter().any(|c| *c == "240" || c.starts_with("241")) {
        v.extend([("bicycle", "designated"), ("foot", "designated")]);
    }
    if has("254") {
        v.push(("bicycle", "no"));
    }
    if has("259") {
        v.push(("foot", "no"));
    }
    if has("1022-10") && ["239", "242", "242.1", "250"].iter().any(|c| has(c)) {
        v.push(("bicycle", "yes"));
    }
    if has("1022-16") {
        v.push(("small_electric_vehicle", "yes"));
    }
    if has("250") {
        v.push(("vehicle", if residents { "destination" } else { "no" }));
    }
    if has("260") {
        v.push(("motor_vehicle", if residents { "destination" } else { "no" }));
    }
    if codes.iter().any(|c| c.starts_with("244")) {
        v.push(("bicycle_road", "yes"));
    }
    if codes.iter().any(|c| c.starts_with("331")) {
        v.push(("motorroad", "yes"));
    }
    v
}

/// Number from a `maxspeed` value in km/h.
pub fn kmh(v: &str) -> Option<u32> {
    let digits: String = v.chars().skip_while(|c| !c.is_ascii_digit()).take_while(char::is_ascii_digit).collect();
    let n = digits.parse::<u32>().ok()?;
    Some(if v.contains("mph") { (n * 1609 + 500) / 1000 } else { n })
}

fn class(highway: &str) -> Option<Class> {
    use Class::*;
    Some(match highway {
        "path" => Path,
        "footway" => Footway,
        "pedestrian" => Pedestrian,
        "steps" => Steps,
        "track" => Track,
        "cycleway" => Cycleway,
        "living_street" => LivingStreet,
        "service" => Service,
        "residential" | "road" => Residential,
        "unclassified" => Unclassified,
        "tertiary" | "tertiary_link" => Tertiary,
        "secondary" | "secondary_link" => Secondary,
        "primary" | "primary_link" => Primary,
        "trunk" | "trunk_link" => Trunk,
        "bridleway" => Bridleway,
        "corridor" => Corridor,
        "motorway" | "motorway_link" => Motorway,
        // Construction site, proposed, bus guideway, via ferrata …
        _ => return None,
    })
}

fn urban(tags: &Tags, at: u16) -> bool {
    for k in ["zone:traffic", "maxspeed:type", "source:maxspeed", "zone:maxspeed", "maxspeed"] {
        let v = tag(tags, k).unwrap_or("").to_ascii_lowercase();
        if v.contains("rural") {
            return false;
        }
        if v.contains("urban") || v.contains(":zone") || v.contains("living") {
            return true;
        }
    }
    let fast = tag(tags, "maxspeed").and_then(|v| v.parse::<u32>().ok()).is_some_and(|s| s >= 70);
    at & place::URBAN != 0 && !fast
}

fn surface(tags: &Tags, class: Class) -> Surface {
    use Surface::*;
    let grade = tag(tags, "tracktype");
    let s = match tag(tags, "surface").map(|s| s.split([';', ',', ':']).next().unwrap_or("")) {
        Some("compacted" | "fine_gravel") => Compacted,
        Some("sett" | "cobblestone" | "unhewn_cobblestone") => Cobble,
        Some("gravel" | "pebblestone" | "shells" | "rock" | "stone" | "stepping_stones" | "unpaved") => Gravel,
        Some("ground" | "dirt" | "earth" | "grass" | "mud" | "woodchips" | "grass_paver" | "soil" | "clay") => Ground,
        Some("sand") => Sand,
        Some(_) => Paved,
        None => match (class, grade) {
            (_, Some("grade1")) => Paved,
            (_, Some("grade2")) => Compacted,
            (_, Some("grade3")) => Gravel,
            (_, Some(_)) => Ground,
            (Class::Track, _) => Gravel,
            (Class::Path | Class::Bridleway, _) => Ground,
            _ => Paved,
        },
    };
    let bad = matches!(tag(tags, "smoothness"), Some("very_bad" | "horrible" | "very_horrible" | "impassable"));
    if bad && (s as u8) < Gravel as u8 { Gravel } else { s }
}

fn sac(tags: &Tags) -> u8 {
    let s = match tag(tags, "sac_scale") {
        None => 0,
        Some("strolling" | "hiking") => 1,
        Some("mountain_hiking") => 2,
        Some("alpine_hiking") => 4,
        Some("demanding_alpine_hiking") => 5,
        Some("difficult_alpine_hiking") => 6,
        // Treat unknown values like the first blocked level.
        Some(_) => 3,
    };
    let climb = ["ladder", "rungs", "assisted_trail", "safety_rope"].iter().any(|k| tag(tags, k).is_some_and(|v| v != "no"));
    let lost = matches!(tag(tags, "trail_visibility"), Some("horrible" | "no"));
    if climb || lost { s.max(3) } else { s }
}

/// `None` = usable for no profile.
pub fn rules(tags: &Tags, land: Land, at: u16) -> Option<Rules> {
    let class = if tag(tags, "man_made") == Some("pier") && tag(tags, "highway").is_none() { Class::Footway } else { class(tag(tags, "highway")?)? };
    let name = tag(tags, "name").unwrap_or("").to_lowercase();
    let w = Way { tags, sign: signs(tags), land, at, class, urban: urban(tags, at), name };
    if w.is("tidal", &["yes"]) || ["disused", "abandoned"].iter().any(|k| w.is(k, &["yes"])) || w.is("service", &["private", "privatweg"]) {
        return None;
    }
    // On someone else's premises only what is explicitly opened.
    let opened = ["access", "foot", "bicycle"].iter().any(|k| w.get(k).is_some_and(|v| value(v) >= V::Dest));
    let through = matches!(class, Class::Tertiary | Class::Secondary | Class::Primary | Class::Trunk);
    let sealed = !opened && (w.on(place::MILITARY) && !through || w.on(place::PREMISES) && matches!(class, Class::Service | Class::Track | Class::Path));
    // Motorway and expressway: cars only.
    let motor_only = class == Class::Motorway || w.is("motorroad", &["yes"]);
    let surface_of = surface(tags, class);

    let (mut bits, mut later, mut dest) = (0u16, true, false);
    let mut any_later = false;
    let (mut speed, mut assumed) = ([0u8; 2], false);
    for (back, shift) in [(false, 0), (true, access::BACK)] {
        if let Some(ends_only) = w.car(back) {
            bits |= if ends_only { access::CAR_DEST } else { access::CAR } << shift;
            let (v, guess) = w.limit(back, surface_of);
            speed[back as usize] = v;
            assumed |= guess;
        }
        if motor_only || sealed {
            continue;
        }
        let (foot, d1) = w.foot(back);
        // Pushing works where you may walk in this direction or the opposite one.
        let (bike, d2) = w.bike(back, foot);
        let scooter = w.scooter(back, foot, bike, false);
        let mut b = 0;
        if foot {
            b |= access::FOOT;
        }
        if bike == Go::Ride {
            b |= access::BIKE;
        }
        if scooter == Go::Ride {
            b |= access::SCOOTER;
        }
        if bike == Go::Push || scooter == Go::Push {
            b |= access::PUSH;
        }
        bits |= b << shift;
        dest |= d1 && foot || d2 && bike == Go::Ride;
        if land == Land::De && bike == Go::Ride {
            let new = w.scooter(back, foot, bike, true) == Go::Ride;
            later &= new;
            any_later |= new && scooter != Go::Ride;
        }
    }
    if bits == 0 {
        return None;
    }

    let mut flags = 0;
    let mut set = |on: bool, f: u32| if on { flags |= f };
    set(later && any_later, flag::SCOOTER_LATER);
    set(assumed, flag::SPEED_ASSUMED);
    set(["toll", "toll:motorcar", "toll:motor_vehicle"].iter().any(|k| tag(tags, k) == Some("yes")), flag::TOLL);
    set(tag(tags, "highway") == Some("motorway_link"), flag::MOTORWAY_LINK);
    let private = matches!(tag(tags, "service"), Some("driveway" | "drive-through" | "emergency_access")) || w.on(place::INDUSTRIAL) && class == Class::Service;
    set(dest || private && !opened, flag::DESTINATION);
    // "unknown" is also what the road cells say for a value they cannot name.
    let lit = tag(tags, "lit").filter(|v| *v != "unknown");
    let street = road(class) && !matches!(class, Class::Service | Class::Trunk | Class::Motorway) || class == Class::Pedestrian || tag(tags, "footway").is_some();
    set(lit.map_or(w.urban && street, |v| !matches!(v, "no" | "disused")), flag::LIT);
    set(lit.is_some(), flag::LIT_KNOWN);
    set(class == Class::Steps, flag::STEPS);
    set(w.tunnel(), flag::TUNNEL);
    set(tag(tags, "bridge").is_some_and(|v| v != "no"), flag::BRIDGE);
    set(w.is("junction", &["roundabout", "circular"]), flag::ROUNDABOUT);
    let kind = [tag(tags, "footway"), tag(tags, "path"), tag(tags, "cycleway").filter(|_| !road(class))];
    set(kind.iter().flatten().any(|v| matches!(*v, "crossing" | "traffic_island")), flag::CROSSING);
    set(kind.iter().flatten().any(|v| matches!(*v, "sidewalk" | "sidepath")) || w.is("is_sidepath", &["yes"]), flag::SIDEPATH);
    set(w.danger(w.sidewalk(), true), flag::DANGER_FOOT);
    let cycle = if w.sidewalk_cycling() { Side::Own } else { w.cycleway() };
    set(w.danger(cycle, false), flag::DANGER_BIKE);
    // Signed cycleway, in OSM often `highway=path`: as wide and even as a `cycleway`.
    let shown = if class == Class::Path && w.is("bicycle", &["designated"]) { Class::Cycleway } else { class };
    Some(Rules { access: bits, class: shown, surface: surface(tags, shown), sac: sac(tags), flags, speed })
}

/// Excursion boat instead of a connection?
pub fn tour(tags: &Tags) -> bool {
    let name = tag(tags, "name").unwrap_or("").to_lowercase();
    ["rundfahrt", "kreuzfahrt", "shuttle", "circle"].iter().any(|n| name.contains(n))
}

/// Ferry: only public crossings, no sightseeing tours for guests.
pub fn ferry(tags: &Tags) -> Option<Rules> {
    let v = |k| tag(tags, k);
    let public = v("foot").or(v("access")) == Some("yes");
    // Cars only where it is explicitly stated.
    let car = v("motorcar").or(v("motor_vehicle")).or(v("vehicle")) == Some("yes");
    if tour(tags) || !(public || car) || ["abandoned", "disused"].iter().any(|k| v(k) == Some("yes")) {
        return None;
    }
    let bike = v("bicycle") == Some("yes");
    let people = access::FOOT | if bike { access::BIKE | access::PUSH } else { 0 };
    let one = if public { people } else { 0 } | if car { access::CAR } else { 0 };
    Some(Rules { access: one | one << access::BACK, class: Class::Ferry, surface: Surface::Paved, sac: 0, flags: flag::FERRY | flag::LIT, speed: [0; 2] })
}

/// Bits that cannot get past a node (gate, fence, turnstile).
pub fn barrier(tags: &Tags) -> u16 {
    const WHEELS: u16 = access::BIKE | access::SCOOTER | access::PUSH;
    const ALL: u16 = access::FOOT | WHEELS;
    let Some(b) = tag(tags, "barrier").or_else(|| tag(tags, "entrance").or_else(|| tag(tags, "door")).map(|_| "door")) else { return 0 };
    // Everything stops cars that is not usually open or built to drive through.
    let open = tag(tags, "barrier").is_none() || matches!(b, "gate" | "lift_gate" | "toll_booth" | "border_control" | "cattle_grid" | "sally_port" | "height_restrictor" | "kerb" | "entrance" | "no");
    let base = match b {
        // Continuous obstacles where a way in OSM only runs on by mistake.
        "wall" | "fence" | "hedge" | "ditch" | "retaining_wall" | "city_wall" | "guard_rail" => ALL,
        "full-height_turnstile" => ALL,
        "stile" | "turnstile" => WHEELS,
        "kissing_gate" => access::BIKE | access::SCOOTER,
        _ if matches!(tag(tags, "locked"), Some("yes")) => ALL,
        _ => 0,
    };
    let get = |k: &str| {
        let hard = tag(tags, k).map(value);
        let soft = tag(tags, &format!("{k}:conditional")).and_then(conditional);
        match (hard, soft) {
            (Some(a), Some(b)) => Some(a.min(b)),
            (a, b) => a.or(b.filter(|b| *b < V::Dest)),
        }
    };
    let foot = match get("foot").or_else(|| get("access")) {
        Some(v) if v >= V::Dest => 0,
        Some(_) => access::FOOT,
        None => base & access::FOOT,
    };
    let ride = match get("bicycle").or_else(|| get("vehicle")).or_else(|| get("access")) {
        Some(v) if v >= V::Dest => 0,
        Some(_) => access::BIKE | access::SCOOTER,
        None => base & (access::BIKE | access::SCOOTER),
    };
    // At a gate pushing counts like walking, unless it is physically too narrow.
    let push = if ride != 0 && (foot != 0 || base == WHEELS) { access::PUSH } else { 0 };
    let car = match ["motorcar", "motor_vehicle", "vehicle", "access"].iter().find_map(|k| get(k)) {
        Some(v) if v >= V::Dest => 0,
        Some(_) => access::CARS,
        None if open && !matches!(tag(tags, "locked"), Some("yes")) => 0,
        None => access::CARS,
    };
    foot | ride | push | car
}

#[cfg(test)]
mod tests {
    use super::*;
    use place::*;

    fn tags(s: &str) -> Tags {
        s.split_whitespace().map(|t| t.split_once('=').unwrap()).map(|(k, v)| (k.into(), if k == "name" { v.replace('_', " ") } else { v.into() }.into())).collect()
    }
    /// Result forth (and back): F foot, B bike, S e-scooter, P push, L e-scooter from 2027-03-01, D destination only.
    fn both(t: &Tags, land: Land, at: u16) -> [String; 2] {
        let walk = access::FOOT | access::BIKE | access::SCOOTER | access::PUSH;
        let Some(r) = rules(t, land, at).filter(|r| r.access & (walk | walk << access::BACK) != 0) else { return ["-".into(), "-".into()] };
        [r.access & access::DIR, r.access >> access::BACK & access::DIR].map(|a| {
            let mut s = String::new();
            for (b, c) in [(access::FOOT, 'F'), (access::BIKE, 'B'), (access::SCOOTER, 'S'), (access::PUSH, 'P')] {
                if a & b != 0 {
                    s.push(c);
                }
            }
            for (f, c) in [(flag::SCOOTER_LATER, 'L'), (flag::DESTINATION, 'D')] {
                if r.flags & f != 0 {
                    s.push(c);
                }
            }
            s
        })
    }
    fn check(rows: &[(&str, Land, u16, &str)]) {
        for (t, land, at, want) in rows {
            assert_eq!(both(&tags(t), *land, *at)[0], *want, "{t} {land:?} {at:#b}");
        }
    }
    use Land::{De, Es};

    /// rules.md 3.2, every row
    #[test]
    fn defaults() {
        check(&[
            ("highway=motorway", De, 0, "-"),
            ("highway=motorway_link", Es, 0, "-"),
            ("highway=primary motorroad=yes foot=yes", De, 0, "-"),
            ("highway=trunk", De, 0, "-"),
            ("highway=trunk sidewalk=right cycleway:right=track", De, 0, "FBS"),
            ("highway=trunk sidewalk=both cycleway=lane", Es, 0, "FB"),
            ("highway=primary", De, URBAN, "FBS"),
            ("highway=secondary", De, 0, "FBS"),
            ("highway=primary", Es, URBAN, "FB"),
            ("highway=secondary maxspeed=30", Es, URBAN, "FB"),
            ("highway=tertiary", De, 0, "FBS"),
            ("highway=tertiary maxspeed=30", Es, URBAN, "FBS"),
            ("highway=tertiary", Es, URBAN, "FB"),
            ("highway=tertiary sidewalk=both", Es, URBAN, "FBP"),
            ("highway=tertiary maxspeed=30 ref=CV-1", Es, URBAN, "FB"),
            ("highway=tertiary maxspeed=30", Es, 0, "FB"),
            ("highway=unclassified", De, 0, "FBS"),
            ("highway=unclassified", Es, URBAN, "FB"),
            ("highway=unclassified maxspeed=30", Es, URBAN, "FBS"),
            ("highway=residential", De, URBAN, "FBS"),
            ("highway=residential", Es, URBAN, "FBS"),
            ("highway=residential lanes=2", Es, URBAN, "FBS"),
            ("highway=residential lanes=2 oneway=yes", Es, URBAN, "FB"),
            ("highway=residential maxspeed=50", Es, URBAN, "FB"),
            ("highway=residential", Es, 0, "FB"),
            ("highway=living_street", De, URBAN, "FBS"),
            ("highway=living_street", Es, 0, "FBS"),
            ("highway=service", De, 0, "FBS"),
            ("highway=service", Es, 0, "FB"),
            ("highway=service", Es, URBAN, "FBS"),
            ("highway=residential bicycle_road=yes motor_vehicle=no", De, URBAN, "FBS"),
            ("highway=residential cyclestreet=yes maxspeed=30", Es, URBAN, "FBS"),
            ("highway=residential cyclestreet=yes maxspeed=30", Es, 0, "FB"),
            ("highway=cycleway", De, 0, "BS"),
            ("highway=cycleway foot=designated", De, 0, "FBS"),
            ("highway=cycleway", Es, 0, "BS"),
            ("highway=pedestrian", De, URBAN, "FP"),
            ("highway=pedestrian", Es, URBAN, "FP"),
            ("highway=footway", De, URBAN, "FP"),
            ("highway=footway footway=sidewalk", Es, URBAN, "FP"),
            ("highway=path", De, 0, "FB"),
            ("highway=path", Es, 0, "FB"),
            ("highway=path", Es, MONTGO, "F"),
            ("highway=track", De, 0, "FB"),
            ("highway=track", Es, MONTGO, "FB"),
            ("highway=bridleway", De, 0, "-"),
            ("highway=bridleway foot=yes", De, 0, "F"),
            ("highway=steps", De, 0, "FP"),
            ("highway=steps bicycle=yes", Es, 0, "FP"),
            ("highway=construction", De, 0, "-"),
            ("highway=proposed foot=yes", De, 0, "-"),
            ("highway=corridor", De, 0, "-"),
            ("highway=corridor foot=yes", De, 0, "F"),
        ]);
    }

    /// rules.md 3.3, every row
    #[test]
    fn overrides() {
        check(&[
            ("highway=service access=private", De, 0, "-"),
            ("highway=service access=no bicycle=yes", De, 0, "B"),
            ("highway=service access=private foot=yes", Es, URBAN, "F"),
            ("highway=service access=no small_electric_vehicle=yes", De, 0, "S"),
            ("highway=residential foot=no", De, 0, "BS"),
            ("highway=residential bicycle=no", De, 0, "FP"),
            ("highway=residential bicycle=no foot=no", De, 0, "-"),
            ("highway=residential bicycle=no", Es, URBAN, "FP"),
            ("highway=path bicycle=dismount", De, 0, "FP"),
            ("highway=residential vehicle=no", De, 0, "FP"),
            ("highway=residential vehicle=no bicycle=yes", De, 0, "FBPL"),
            ("highway=residential vehicle=no", Es, URBAN, "FP"),
            ("highway=unclassified motor_vehicle=no", De, 0, "FBPL"),
            ("highway=unclassified motor_vehicle=destination", De, 0, "FBPL"),
            ("highway=unclassified motor_vehicle=no", Es, 0, "FB"),
            ("highway=path bicycle=designated foot=designated", De, 0, "FBS"),
            ("highway=footway bicycle=designated", De, 0, "FBS"),
            ("highway=track bicycle=designated motor_vehicle=no", De, 0, "FBS"),
            ("highway=path bicycle=designated", Es, 0, "FBS"),
            ("highway=footway bicycle=designated name=Marineta_Casiana", Es, 0, "FBP"),
            ("highway=footway bicycle=yes", De, URBAN, "FBPL"),
            ("highway=pedestrian bicycle=yes", De, URBAN, "FBPL"),
            ("highway=footway bicycle=yes", Es, URBAN, "FBP"),
            ("highway=path bicycle=yes", De, 0, "FBL"),
            ("highway=path bicycle=yes", De, PARK, "FBP"),
            ("highway=path bicycle=yes", De, FOREST, "FB"),
            ("highway=path bicycle=yes", Es, 0, "FB"),
            ("highway=footway small_electric_vehicle=yes", De, 0, "FSP"),
            ("highway=cycleway small_electric_vehicle=discouraged", De, 0, "B"),
            ("highway=footway small_electric_vehicle=only", De, 0, "FSP"),
            ("highway=footway bicycle=yes small_electric_vehicle=no", De, 0, "FB"),
            ("highway=cycleway electric_scooter=no", Es, 0, "B"),
            ("highway=cycleway small_electric_vehicle=no", De, 0, "B"),
            ("highway=secondary cycleway:both=lane", De, URBAN, "FBS"),
            ("highway=secondary cycleway:both=separate", De, URBAN, "FBPL"),
            ("highway=tertiary cycleway:both=lane maxspeed=30", Es, URBAN, "FBS"),
            ("highway=tertiary cycleway:both=lane maxspeed=50", Es, URBAN, "FB"),
            ("highway=secondary cycleway:right=track", Es, 0, "FBS"),
            ("highway=secondary bicycle=use_sidepath", De, URBAN, "FP"),
            ("highway=secondary sidewalk=no", De, 0, "FBS"),
            ("highway=secondary sidewalk=separate", De, URBAN, "BS"),
            ("highway=secondary bicycle=no sidewalk:right:bicycle=yes", De, URBAN, "FP"),
            ("highway=trunk sidewalk=both sidewalk:right:bicycle=yes", De, 0, "FB"),
            ("highway=secondary tunnel=yes", De, URBAN, "BS"),
            ("highway=secondary tunnel=yes sidewalk=both", De, URBAN, "FBS"),
            ("highway=residential tunnel=yes maxspeed=30", Es, URBAN, "FB"),
            ("highway=cycleway tunnel=yes", Es, URBAN, "BS"),
            ("highway=path traffic_sign=DE:240", De, 0, "FBS"),
            ("highway=path traffic_sign=DE:237", De, 0, "BS"),
            ("highway=footway traffic_sign=DE:239,1022-10", De, 0, "FBPL"),
            ("highway=footway traffic_sign=DE:1022-10", De, 0, "FP"),
            ("highway=unclassified traffic_sign=DE:260,1026-36", De, 0, "FBPL"),
            ("highway=track traffic_sign=DE:250", De, 0, "FP"),
            ("highway=service traffic_sign=DE:250,1020-30", De, 0, "FBSD"),
            ("highway=path traffic_sign=DE:254", De, 0, "FP"),
            // Unknown and conditional: the stricter value
            ("highway=service access=quark", De, 0, "-"),
            ("highway=service access=agricultural;destination", De, 0, "FBSD"),
            ("highway=pedestrian bicycle:conditional=yes@(20:00-10:00)", De, 0, "FP"),
            ("highway=footway bicycle=yes bicycle:conditional=no@(08:00-20:00)", De, 0, "FP"),
            ("highway=path access:conditional=no@Sep-Oct", De, 0, "-"),
            ("highway=residential vehicle:conditional=no@(weight>3.5)", De, 0, "FBS"),
        ]);
    }

    #[test]
    fn one_way() {
        let t = |s: &str, l| both(&tags(s), l, URBAN);
        assert_eq!(t("highway=residential oneway=yes", De), ["FBS", "FP"]);
        assert_eq!(t("highway=residential oneway=-1", De), ["FP", "FBS"]);
        assert_eq!(t("highway=residential oneway=yes oneway:bicycle=no", De), ["FBSL", "FBPL"]);
        assert_eq!(t("highway=residential oneway=yes oneway:bicycle=no", Es), ["FBS", "FBP"]);
        assert_eq!(t("highway=tertiary junction=roundabout", De), ["FBS", "FP"]);
        assert_eq!(t("highway=cycleway oneway=yes foot=yes", De), ["FBS", "FP"]);
        assert_eq!(t("highway=residential vehicle:backward=no bicycle:backward=yes", De), ["FBSL", "FBPL"]);
        assert_eq!(t("highway=steps conveying=forward", De), ["FP", ""]);
    }

    /// rules.md 3.4 and closed areas
    #[test]
    fn areas() {
        check(&[
            ("highway=footway", De, PARK, "FBP"),
            ("highway=footway bicycle=no", De, PARK, "FP"),
            ("highway=footway", De, PARK | PLAYGROUND, "FP"),
            ("highway=cycleway", De, PARK, "BS"),
            ("highway=path bicycle=designated", De, PARK, "FBS"),
            ("highway=path small_electric_vehicle=yes", De, PARK, "FBS"),
            ("highway=footway", De, FOREST, "FB"),
            ("highway=track", De, FOREST, "FB"),
            ("highway=footway", Es, MONTGO, "F"),
            ("highway=footway bicycle=yes name=Via_Verda", Es, 0, "FB"),
            ("highway=footway bicycle=yes name=Marineta_Casiana", Es, 0, "FBP"),
            ("highway=pedestrian name=Marqués_de_Campo", Es, URBAN, "FP"),
            ("highway=pedestrian name=Carrer_la_Via bicycle=yes", Es, URBAN, "FBP"),
            ("highway=path", Es, BEACH, "F"),
            ("highway=track", De, MILITARY, "-"),
            ("highway=residential", De, MILITARY, "-"),
            ("highway=secondary", De, MILITARY, "FBS"),
            ("highway=path foot=yes", De, MILITARY, "FB"),
            ("highway=service", De, PREMISES, "-"),
            ("highway=tertiary", De, PREMISES, "FBS"),
            ("highway=service", De, INDUSTRIAL, "FBSD"),
            ("highway=service service=driveway", De, 0, "FBSD"),
        ]);
    }

    #[test]
    fn danger() {
        let f = |s: &str, l, at| {
            let r = rules(&tags(s), l, at).unwrap().flags;
            (r & flag::DANGER_FOOT != 0, r & flag::DANGER_BIKE != 0)
        };
        assert_eq!(f("highway=secondary", De, 0), (true, true));
        assert_eq!(f("highway=secondary", De, URBAN), (false, false));
        assert_eq!(f("highway=secondary sidewalk=no", De, URBAN), (true, false));
        assert_eq!(f("highway=primary sidewalk=both", De, URBAN), (false, true));
        assert_eq!(f("highway=primary sidewalk=both cycleway:both=lane", De, URBAN), (false, false));
        assert_eq!(f("highway=secondary lanes=4", De, URBAN), (true, true));
        assert_eq!(f("highway=secondary maxspeed=30", De, 0), (false, false));
        assert_eq!(f("highway=tertiary shoulder=both", Es, 0), (false, false));
        assert_eq!(f("highway=tertiary", Es, 0), (true, true));
        assert_eq!(f("highway=unclassified", Es, 0), (false, false));
        assert_eq!(f("highway=unclassified maxspeed=100 lanes=2", De, 0), (true, true));
        assert_eq!(f("highway=residential tunnel=yes maxspeed=50 foot=yes", De, URBAN), (true, true));
        assert_eq!(f("highway=path", De, 0), (false, false));
    }

    #[test]
    fn details() {
        let r = |s: &str| rules(&tags(s), De, 0).unwrap();
        assert_eq!(r("highway=path sac_scale=quark").sac, 3);
        assert_eq!(r("highway=path trail_visibility=no").sac, 3);
        assert_eq!(r("highway=path sac_scale=mountain_hiking").access & access::DIR, access::FOOT | access::PUSH);
        assert_eq!(r("highway=track tracktype=grade2").surface, Surface::Compacted);
        assert_eq!(r("highway=footway surface=asphalt smoothness=horrible").surface, Surface::Gravel);
        assert_eq!(r("highway=path bicycle=designated").class, Class::Cycleway);
        assert!(r("highway=residential lit=no").flags & (flag::LIT | flag::LIT_KNOWN) == flag::LIT_KNOWN);
        for t in ["highway=residential", "highway=residential lit=unknown"] {
            assert_eq!(rules(&tags(t), De, URBAN).unwrap().flags, flag::LIT | flag::SPEED_ASSUMED);
        }
        assert_eq!(ferry(&tags("route=ferry foot=yes bicycle=yes")).unwrap().access, 0xBB);
        assert!(ferry(&tags("route=ferry foot=yes name=Alsterkreuzfahrt:_Jungfernstieg")).is_none());
        assert!(ferry(&tags("route=ferry foot=customers")).is_none());
        assert!(ferry(&tags("route=ferry")).is_none());
    }

    #[test]
    fn barriers() {
        const W: u16 = access::BIKE | access::SCOOTER | access::PUSH;
        const C: u16 = access::CARS;
        for (t, want) in [
            ("barrier=bollard", C),
            ("barrier=gate", 0),
            ("barrier=lift_gate", 0),
            ("barrier=bollard motor_vehicle=yes", 0),
            ("barrier=gate access=private", 15 | C),
            ("barrier=gate access=private foot=yes", access::BIKE | access::SCOOTER | C),
            ("barrier=gate access=private foot=yes bicycle=yes", C),
            ("barrier=gate locked=yes", 15 | C),
            ("barrier=stile", W | C),
            ("barrier=wall", 15 | C),
            ("barrier=cycle_barrier bicycle=dismount", access::BIKE | access::SCOOTER | C),
            ("entrance=yes access=no", 15 | C),
            ("highway=crossing", 0),
        ] {
            assert_eq!(barrier(&tags(t)), want, "{t}");
        }
    }

    /// For cars: C free, c only at the ends, then the limit (`?` = national default), forth and back.
    #[test]
    fn cars() {
        let car = |t: &str, land, at| {
            let Some(r) = rules(&tags(t), land, at) else { return ["-".to_string(), "-".to_string()] };
            [false, true].map(|back| {
                let a = r.access >> if back { access::BACK } else { 0 };
                let kind = if a & access::CAR != 0 { "C" } else if a & access::CAR_DEST != 0 { "c" } else { return "-".into() };
                let guess = if r.flags & flag::SPEED_ASSUMED != 0 { "?" } else { "" };
                format!("{kind}{}{guess}", r.speed[back as usize])
            })
        };
        for (t, land, at, want) in [
            ("highway=motorway", De, 0, ["C255?", "-"]),
            // Without `oneway` ramps count as one-way too: better a detour than a wrong-way driver.
            ("highway=motorway_link maxspeed=60", De, 0, ["C60", "-"]),
            ("highway=primary motorroad=yes", De, 0, ["C100?", "C100?"]),
            ("highway=secondary", De, 0, ["C100?", "C100?"]),
            ("highway=residential", De, URBAN, ["C50?", "C50?"]),
            ("highway=residential", Es, URBAN, ["C30?", "C30?"]),
            ("highway=primary lanes=4", Es, URBAN, ["C50?", "C50?"]),
            ("highway=residential", Land::Other, URBAN, ["C30?", "C30?"]),
            ("highway=residential maxspeed=DE:zone30", De, URBAN, ["C30", "C30"]),
            ("highway=residential zone:maxspeed=DE:20", De, URBAN, ["C20", "C20"]),
            ("highway=secondary maxspeed=DE:rural", De, URBAN, ["C100", "C100"]),
            ("highway=living_street", Es, URBAN, ["C10?", "C10?"]),
            ("highway=primary maxspeed:forward=70 maxspeed=50", De, 0, ["C70", "C50"]),
            ("highway=residential oneway=yes maxspeed=30", De, 0, ["C30", "-"]),
            ("highway=residential oneway=-1 maxspeed=30", De, 0, ["-", "C30"]),
            ("highway=residential oneway=yes oneway:bicycle=no maxspeed=30", De, 0, ["C30", "-"]),
            ("highway=tertiary junction=roundabout maxspeed=50", De, 0, ["C50", "-"]),
            ("highway=residential access=private maxspeed=30", De, 0, ["c30", "c30"]),
            ("highway=unclassified motor_vehicle=destination maxspeed=30", De, 0, ["c30", "c30"]),
            ("highway=unclassified motor_vehicle=agricultural", De, 0, ["-", "-"]),
            ("highway=unclassified vehicle=no", De, 0, ["-", "-"]),
            ("highway=unclassified traffic_sign=DE:260", De, 0, ["-", "-"]),
            ("highway=service service=driveway maxspeed=10", De, 0, ["c10", "c10"]),
            ("highway=track access=yes", De, 0, ["-", "-"]),
            ("highway=track motor_vehicle=yes maxspeed=30", De, 0, ["C30", "C30"]),
            ("highway=cycleway", De, 0, ["-", "-"]),
            ("highway=footway motor_vehicle=yes", De, 0, ["-", "-"]),
            ("highway=service", De, PREMISES, ["-", "-"]),
        ] {
            assert_eq!(car(t, land, at), want, "{t} {land:?}");
        }
        // Outside the known countries the e-scooter stays with pushing.
        assert_eq!(rules(&tags("highway=residential small_electric_vehicle=yes"), Land::Other, URBAN).unwrap().access & access::DIR, access::FOOT | access::BIKE | access::PUSH | access::CAR);
        assert_eq!(ferry(&tags("route=ferry motorcar=yes")).unwrap().access & access::DIR, access::CAR);
    }
}
