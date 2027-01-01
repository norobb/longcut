// The map style from the tiles of the installed regions, the twin of map/MapStyle.kt.
// Kept as JSON: MapLibre reads the same on both systems. Glyphs are those of the Android app.
import Foundation

private typealias J = [String: Any]

/// `lerp` of Compose colours, which interpolates in Oklab: the same colours as on Android.
func blend(_ a: UInt32, _ b: UInt32, _ t: Double) -> UInt32 {
    func linear(_ v: UInt32) -> Double {
        let x = Double(v & 255) / 255
        return x <= 0.04045 ? x / 12.92 : pow((x + 0.055) / 1.055, 2.4)
    }
    func lab(_ c: UInt32) -> (Double, Double, Double) {
        let r = linear(c >> 16), g = linear(c >> 8), b = linear(c)
        let l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        let m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        let s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return (0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s)
    }
    let p = lab(a), q = lab(b)
    let big = p.0 + (q.0 - p.0) * t, x = p.1 + (q.1 - p.1) * t, y = p.2 + (q.2 - p.2) * t
    let l = pow(big + 0.3963377774 * x + 0.2158037573 * y, 3)
    let m = pow(big - 0.1055613458 * x - 0.0638541728 * y, 3)
    let s = pow(big - 0.0894841775 * x - 1.291485548 * y, 3)
    func out(_ v: Double) -> UInt32 {
        let c = v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1 / 2.4) - 0.055
        return UInt32((min(max(c, 0), 1) * 255).rounded())
    }
    let red = out(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s)
    let green = out(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s)
    let blue = out(-0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s)
    return red << 16 | green << 8 | blue
}

/// Linear mix in sRGB, for the colours of the route list.
func mix(_ a: UInt32, _ b: UInt32, _ t: Double) -> UInt32 {
    func channel(_ shift: UInt32) -> UInt32 {
        let x = Double(a >> shift & 255), y = Double(b >> shift & 255)
        return UInt32((x + (y - x) * t).rounded()) << shift
    }
    return channel(16) | channel(8) | channel(0)
}

private func css(_ c: UInt32) -> String { String(format: "#%06X", c) }

/// Colours of the map, from ground, water and moss of the design language. The map is ground, never a rival of the sign.
private struct MapColors {
    let dark: Bool
    let land, sea, water, shore, park, wood, sand, built, building: UInt32
    let road, roadMajor, roadEdge, path, rail: UInt32
    let text, textSoft, textWater, textPark, halo, shadow, light: UInt32
    let track, casing, done, other, me, alert: UInt32

    init(_ dark: Bool) {
        let ground = Sign.ground.hex(dark), ink = Sign.ink.hex(dark), water = Sign.water.hex(dark)
        let moss = Sign.moss.hex(dark), post = Sign.post.hex(dark)
        func on(_ t: Double) -> UInt32 { blend(ground, ink, t) }
        self.dark = dark
        land = ground
        sea = blend(ground, water, dark ? 0.26 : 0.30)
        self.water = blend(ground, water, dark ? 0.34 : 0.38)
        shore = blend(ground, water, dark ? 0.55 : 0.7)
        park = blend(ground, blend(moss, 0x6DB33F, 0.35), dark ? 0.17 : 0.26)
        wood = blend(ground, blend(moss, 0x6DB33F, 0.25), dark ? 0.25 : 0.38)
        sand = blend(ground, 0xE2B94A, dark ? 0.16 : 0.32)
        built = on(0.03)
        building = on(dark ? 0.07 : 0.085)
        road = dark ? on(0.16) : 0xFFFFFF
        roadMajor = dark ? on(0.2) : blend(0xFFFFFF, post, 0.12)
        roadEdge = on(dark ? 0.03 : 0.17)
        path = blend(ground, ink, dark ? 0.6 : 0.66)
        rail = on(0.24)
        text = ink
        textSoft = post
        textWater = dark ? water : blend(water, ink, 0.15)
        textPark = dark ? moss : blend(moss, ink, 0.1)
        halo = ground
        shadow = dark ? 0 : blend(ink, moss, 0.25)
        light = dark ? blend(post, ground, 0.2) : 0xFFFFFF
        track = Sign.blaze.hex(dark)
        casing = ink
        done = moss
        other = post
        me = water
        alert = Sign.rowan.hex(dark)
    }
}

// Expressions.
private func e(_ x: Any...) -> [Any] { x }
private func zoom(_ stops: Any...) -> [Any] { e("interpolate", e("exponential", 1.5), e("zoom")) + stops }
private func linear(_ stops: Any...) -> [Any] { e("interpolate", e("linear"), e("zoom")) + stops }
private func has(_ key: String, _ values: [String]) -> [Any] { e("in", e("coalesce", e("get", key), ""), e("literal", values)) }
private func all(_ x: Any...) -> [Any] { e("all") + x }
private func either(_ x: Any...) -> [Any] { e("any") + x }
private func not(_ x: Any) -> [Any] { e("!", x) }
private let point = e("==", e("geometry-type"), "Point")
private let lineString = e("==", e("geometry-type"), "LineString")
private let polygon = e("==", e("geometry-type"), "Polygon")

/// A feature in a tile schema: layer and filter.
private struct Src {
    let layer: String
    var filter: [Any]?
    init(_ layer: String, _ filter: [Any]? = nil) {
        self.layer = layer
        self.filter = filter
    }
}

/// What is painted, depending on where the tiles come from. Colours and lines stand only once, further down.
private struct Schema {
    let built: Src, green: [Src], reserve: Src, farm: Src, wood: Src, sand: Src, square: Src
    let water: Src, shore: Src, river: Src, building: Src, height: String, minHeight: String
    let rail: Src, ferry: Src, alley: Src, small: Src, major: Src, highway: Src
    let paths: Src, footway: Src, steps: Src
    let waterName: Src, riverName: Src, wayName: Src, streetName: Src, parkName: Src, sightName: [Src]
    let quarter: Src, hamlet: Src, town: Src, bigCity: [Any], townRank: [Any]
    let farCity: Src, country: Src
}

/// Protomaps Basemap: the packages of the regions.
private let protomaps: Schema = {
    func kind(_ k: [String]) -> [Any] { has("kind", k) }
    func detail(_ k: [String]) -> [Any] { has("kind_detail", k) }
    func land(_ k: [String]) -> Src { Src("landuse", kind(k)) }
    func roads(_ f: [Any]) -> Src { Src("roads", f) }
    let alley = all(kind(["minor_road", "other"]), detail(["service", "alley", "driveway", "parking_aisle"]))
    let stairs = detail(["steps"])
    let paths = all(kind(["path"]), not(stairs), not(detail(["sidewalk", "crossing", "pier"])))
    let town = detail(["city", "town", "village"])
    let rank = e("coalesce", e("get", "population_rank"), 0)
    return Schema(
        built: land(["residential", "industrial", "commercial", "railway", "aerodrome", "hospital", "school", "university", "college", "military"]),
        green: [land(["park", "garden", "grass", "meadow", "grassland", "golf_course", "cemetery", "allotments", "village_green", "recreation_ground", "scrub", "zoo"])],
        reserve: land(["national_park", "protected_area", "nature_reserve"]),
        farm: land(["farmland", "orchard"]), wood: land(["wood", "forest"]), sand: land(["beach", "sand"]), square: land(["pedestrian"]),
        water: Src("water"), shore: Src("water", kind(["ocean", "lake", "water", "river"])),
        river: Src("water", not(e("==", e("get", "tunnel"), "yes"))),
        building: Src("buildings"), height: "height", minHeight: "min_height",
        rail: roads(kind(["rail"])), ferry: roads(kind(["ferry"])), alley: roads(alley),
        // Protomaps lists living streets and play streets as "other".
        small: roads(all(kind(["minor_road", "other"]), not(alley))),
        major: roads(kind(["major_road", "medium_road"])), highway: roads(kind(["highway"])),
        paths: roads(all(paths, not(detail(["footway"])))), footway: roads(all(paths, detail(["footway"]))), steps: roads(all(kind(["path"]), stairs)),
        waterName: Src("water", point), riverName: Src("water", lineString),
        wayName: roads(kind(["path"])), streetName: roads(kind(["minor_road", "other", "major_road", "medium_road"])),
        parkName: Src("pois", kind(["park", "garden", "nature_reserve", "beach", "forest", "wood", "zoo"])),
        sightName: [Src("pois", kind(["peak", "viewpoint", "attraction", "castle", "monument", "museum", "lighthouse"]))],
        quarter: Src("places", kind(["neighbourhood", "macrohood"])),
        hamlet: Src("places", all(kind(["locality"]), not(town))), town: Src("places", all(kind(["locality"]), town)),
        bigCity: e(">=", rank, 9),
        townRank: e("-", 0, rank),
        farCity: Src("places", all(kind(["locality"]), detail(["city"]), e(">=", rank, 10))),
        country: Src("places", kind(["country"])))
}()

/// OpenMapTiles: the tiles from the net.
private let openMapTiles: Schema = {
    func cls(_ k: [String]) -> [Any] { has("class", k) }
    func sub(_ k: [String]) -> [Any] { has("subclass", k) }
    func cover(_ k: [String]) -> Src { Src("landcover", cls(k)) }
    func way(_ f: [Any]) -> Src { Src("transportation", f) }
    let alley = all(cls(["service"]), has("service", ["alley", "driveway", "parking_aisle"]))
    let foot = all(cls(["path", "track"]), not(sub(["steps", "pedestrian"])))
    let rank = e("coalesce", e("get", "rank"), 99)
    return Schema(
        built: Src("landuse", cls(["residential", "industrial", "commercial", "retail", "railway", "hospital", "school", "university", "college", "military"])),
        green: [cover(["grass"]), Src("landuse", cls(["cemetery"]))],
        reserve: Src("park"),
        farm: cover(["farmland"]), wood: cover(["wood"]), sand: cover(["sand"]),
        square: way(sub(["pedestrian"])),
        water: Src("water", not(e("==", e("coalesce", e("get", "brunnel"), ""), "tunnel"))),
        shore: Src("water", cls(["ocean", "lake", "river"])),
        river: Src("waterway", not(has("brunnel", ["tunnel"]))),
        building: Src("building", not(e("==", e("coalesce", e("get", "hide_3d"), false), true))),
        height: "render_height", minHeight: "render_min_height",
        rail: way(cls(["rail", "transit"])), ferry: way(cls(["ferry"])), alley: way(alley),
        small: way(either(cls(["minor"]), sub(["pedestrian"]), all(cls(["service"]), not(alley)))),
        major: way(cls(["trunk", "primary", "secondary", "tertiary"])), highway: way(cls(["motorway"])),
        paths: way(all(foot, not(sub(["footway"])))), footway: way(all(foot, sub(["footway"]))), steps: way(sub(["steps"])),
        waterName: Src("water_name", point), riverName: Src("waterway"),
        wayName: Src("transportation_name", cls(["path", "track"])),
        streetName: Src("transportation_name", cls(["minor", "service", "tertiary", "secondary", "primary", "trunk"])),
        parkName: Src("poi", cls(["park", "garden", "zoo"])),
        sightName: [Src("mountain_peak"), Src("poi", cls(["attraction", "castle", "monument", "museum", "lighthouse"]))],
        quarter: Src("place", cls(["neighbourhood", "quarter", "suburb"])),
        hamlet: Src("place", cls(["hamlet"])), town: Src("place", cls(["city", "town", "village"])),
        bigCity: e("==", e("get", "class"), "city"),
        townRank: rank,
        farCity: Src("place", all(cls(["city"]), e("<=", rank, 4))), country: Src("place", cls(["country"])))
}()

private let regular = "National Park Regular"
private let medium = "National Park Bold"

/// GeoJSON sources that the view fills at run time.
let routeSource = "routes"
let placeSource = "places"
let meSource = "me"
let trafficSource = "traffic"
let cameraSource = "cameras"
let shopSource = "shops"
let pickSource = "pick"
private let maskSource = "regions"
private let worldSource = "world"
private let worldUntil = 7

/// Tiles from the net, only if the user has allowed it. Terms: https://openfreemap.org/tos/
let onlineTiles = "https://tiles.openfreemap.org/planet"
/// Ending of the layers the view shows and hides with what is in sight.
let onlineEnding = "@online"
let solidLayer = "solid"

private func orTrue(_ filter: [Any]?) -> Any {
    if let filter { return filter }
    return true
}

private func layer(_ id: String, _ type: String, _ src: String, _ filter: [Any]?, _ paint: J, _ layout: J = [:], _ min: Double = 0) -> J {
    var l: J = ["id": id, "type": type, "source-layer": src, "paint": paint]
    if let filter { l["filter"] = filter }
    if !layout.isEmpty { l["layout"] = layout }
    if min != 0 { l["minzoom"] = min }
    return l
}

private func fill(_ id: String, _ src: Src, _ color: UInt32, _ min: Double = 0, _ opacity: Any = 1) -> J {
    layer(id, "fill", src.layer, all(polygon, orTrue(src.filter)), ["fill-color": css(color), "fill-opacity": opacity], [:], min)
}

private func ground(_ c: MapColors, _ s: Schema) -> [J] {
    var out: [J] = [fill("urban", s.built, c.built, 9)]
    for (i, g) in s.green.enumerated() { out.append(fill("green\(i)", g, c.park)) }
    out.append(fill("reserve", s.reserve, c.park, 0, 0.45))
    out.append(fill("farm", s.farm, c.park, 0, 0.28))
    out.append(fill("wood", s.wood, c.wood))
    out.append(fill("sand", s.sand, c.sand))
    out.append(fill("square", s.square, c.sand, 13, 0.45))
    out.append(fill("sea", s.water, c.sea))
    let shorePaint: J = ["line-color": css(c.shore), "line-width": zoom(9, 0.4, 14, 1.2, 18, 2.5), "line-opacity": 0.55]
    out.append(layer("shore", "line", s.shore.layer, all(polygon, orTrue(s.shore.filter)), shorePaint, [:], 9))
    let riverPaint: J = ["line-color": css(c.water), "line-width": zoom(9, 0.5, 14, 2, 18, 8)]
    out.append(layer("river", "line", s.river.layer, all(lineString, orTrue(s.river.filter)), riverPaint, ["line-cap": "round", "line-join": "round"], 9))
    return out
}

/// Buildings as solids, calm in the tones of the ground. Only to be seen while guided on a tilted map.
private func solid(_ c: MapColors, _ s: Schema) -> J {
    let paint: J = [
        "fill-extrusion-color": css(blend(c.land, c.text, c.dark ? 0.13 : 0.11)),
        "fill-extrusion-height": e("coalesce", e("get", s.height), 6),
        "fill-extrusion-base": e("coalesce", e("get", s.minHeight), 0),
        // Slightly see-through, so that ways behind houses can be guessed.
        "fill-extrusion-opacity": 0.85,
    ]
    return layer(solidLayer, "fill-extrusion", s.building.layer, all(polygon, orTrue(s.building.filter)), paint, [:], 15)
}

private func hillshade(_ c: MapColors, _ r: MapFiles) -> J {
    let paint: J = [
        "hillshade-exaggeration": linear(8, 0.4, 13, 0.3, 15, 0.0),
        "hillshade-shadow-color": css(c.shadow), "hillshade-highlight-color": css(c.light), "hillshade-accent-color": css(c.shadow),
    ]
    // The relief of a region stops at its tiles: far out that would be a straight line across the land.
    return ["id": "relief@\(r.id)", "type": "hillshade", "source": "relief-\(r.id)", "minzoom": worldUntil, "maxzoom": 15, "paint": paint]
}

private let roundLine: J = ["line-cap": "round", "line-join": "round"]

private func ways(_ c: MapColors, _ s: Schema) -> [J] {
    func line(_ id: String, _ src: Src, _ color: UInt32, _ width: Any, _ min: Double, _ more: J = [:], _ layout: J = roundLine) -> J {
        var paint: J = ["line-color": css(color), "line-width": width]
        paint.merge(more) { $1 }
        return layer(id, "line", src.layer, src.filter, paint, layout, min)
    }
    let joined: J = ["line-join": "round"]
    var out: [J] = [fill("building", Src(s.building.layer), c.building, 13.5, linear(13.5, 0.0, 14.5, 1.0))]
    out.append(line("rail", s.rail, c.rail, zoom(10, 0.5, 18, 2.5), 11, ["line-opacity": 0.7]))
    out.append(line("ferry", s.ferry, c.shore, 1.2, 9, ["line-dasharray": [3, 3]], [:]))
    out.append(line("service", s.alley, c.road, zoom(14, 0.6, 18, 7), 14))
    out.append(line("minor-edge", s.small, c.roadEdge, zoom(12, 0.6, 14, 3, 18, 15), 13))
    out.append(line("minor", s.small, c.road, zoom(12, 0.4, 14, 2, 18, 13), 12))
    out.append(line("major-edge", s.major, c.roadEdge, zoom(9, 0.8, 14, 5, 18, 21), 11))
    out.append(line("major", s.major, c.roadMajor, zoom(8, 0.5, 14, 4, 18, 19), 8))
    out.append(line("highway", s.highway, c.roadMajor, zoom(6, 0.6, 14, 5, 18, 22), 6))
    out.append(line("path-edge", s.paths, c.land, zoom(13, 1.5, 16, 4, 18, 8), 14, ["line-opacity": 0.8]))
    // Pavements lie everywhere in towns; they stay fainter than paths, cycle ways and footpaths.
    out.append(line("footway", s.footway, c.path, zoom(13, 0.5, 16, 1.1, 18, 2.5), 13,
                    ["line-dasharray": [3, 2], "line-opacity": linear(13, 0.3, 15, 0.6)], joined))
    out.append(line("path", s.paths, c.path, zoom(12, 0.6, 14, 1.1, 16, 2, 18, 4), 12.5,
                    ["line-dasharray": [3.0, 1.6], "line-opacity": linear(12.5, 0.4, 14, 0.9)], joined))
    out.append(line("steps", s.steps, c.path, zoom(14, 2, 18, 9), 14, ["line-dasharray": [0.3, 0.3]], [:]))
    return out
}

private func labels(_ c: MapColors, _ lang: String, _ s: Schema) -> [J] {
    let name = e("coalesce", e("get", "name:\(lang)"), e("get", "name"))
    func label(_ id: String, _ src: Src, _ size: Any, _ color: UInt32, _ min: Double, _ font: String = regular, _ more: J = [:]) -> J {
        var layout: J = ["text-field": name, "text-font": [font], "text-size": size, "text-max-width": 8, "text-padding": 6]
        layout.merge(more) { $1 }
        let paint: J = ["text-color": css(color), "text-halo-color": css(c.halo), "text-halo-width": 1.4]
        return layer(id, "symbol", src.layer, src.filter, paint, layout, min)
    }
    let along: J = ["symbol-placement": "line", "symbol-spacing": 320]
    var out: [J] = [label("l-water", s.waterName, linear(8, 11, 16, 15), c.textWater, 8, regular, ["text-letter-spacing": 0.08])]
    out.append(label("l-river", s.riverName, 12, c.textWater, 13, regular, along))
    out.append(label("l-way", s.wayName, linear(15, 11, 18, 14), c.path, 15, regular, along))
    out.append(label("l-street", s.streetName, linear(14, 10.5, 18, 14), c.textSoft, 14.5, regular, along))
    out.append(label("l-park", s.parkName, linear(12, 11, 17, 14), c.textPark, 13, medium))
    for (i, src) in s.sightName.enumerated() { out.append(label("l-sight\(i)", src, linear(14, 11, 18, 13), c.textSoft, 15)) }
    out.append(label("l-quarter", s.quarter, linear(12, 11, 15, 14), c.textSoft, 12, regular, ["text-letter-spacing": 0.05]))
    out.append(label("l-hamlet", s.hamlet, linear(12, 11, 16, 14), c.textSoft, 12.5))
    let townSize = linear(8, e("case", s.bigCity, 17, 12), 14, e("case", s.bigCity, 25, 18))
    var town = label("l-town", s.town, townSize, c.text, 6, medium, ["symbol-sort-key": s.townRank])
    town["maxzoom"] = 12 // At neighbourhood scale a city label can cover the whole trip.
    out.append(town)
    // Far out: the big cities and the countries, so the map says where one is looking.
    var far = label("l-city-far", s.farCity, 14, c.text, 3, medium, ["symbol-sort-key": s.townRank])
    far["maxzoom"] = 6
    var country = label("l-country", s.country, 15, c.textSoft, 1, medium)
    country["maxzoom"] = 6
    out.append(far)
    out.append(country)
    return out
}

/// The way as painted: a yellow core with an edge, equally wide everywhere. Widths by beauty read as a fault.
private func routes(_ c: MapColors) -> [J] {
    func width(_ plus: Double) -> [Any] {
        var out = e("interpolate", e("exponential", 1.4), e("zoom"))
        for (z, k) in [(11, 0.65), (15, 1.0), (18, 1.9)] {
            out.append(z)
            out.append(k * (6 + plus))
        }
        return out
    }
    func line(_ id: String, _ role: String, _ color: UInt32, _ width: Any, _ opacity: Double = 1) -> J {
        let paint: J = ["line-color": css(color), "line-width": width, "line-opacity": opacity]
        return ["id": id, "type": "line", "source": routeSource, "filter": e("==", e("get", "role"), role), "layout": roundLine, "paint": paint]
    }
    var out: [J] = [line("r-other-edge", "other", c.halo, zoom(11, 4.5, 15, 7.5, 18, 12), 0.9)]
    out.append(line("r-other", "other", c.other, zoom(11, 2, 15, 3.5, 18, 7)))
    out.append(line("r-done", "done", c.done, zoom(11, 2.5, 15, 5, 18, 9)))
    out.append(line("r-edge", "main", c.casing, width(4.5)))
    out.append(line("r-main", "main", c.track, width(0)))
    // Only while asked for: where one has to push.
    out.append(line("r-push-edge", "push", c.halo, zoom(11, 9, 15, 15, 18, 24)))
    out.append(line("r-push", "push", c.alert, zoom(11, 5, 15, 9, 18, 16)))
    return out
}

/// Lines of the traffic messages under the route, their signs above it. The kind shows in dash and sign, not only in colour.
private func traffic(_ c: MapColors, signs: Bool) -> [J] {
    func of(_ k: TrafficKind) -> [Any] { e("==", e("get", "kind"), k.rawValue) }
    if signs {
        return TrafficKind.allCases.map { k -> J in
            let layout: J = ["symbol-placement": "line-center", "icon-image": "traffic-\(k.rawValue)",
                             "icon-rotation-alignment": "viewport", "icon-allow-overlap": true]
            return ["id": "t-sign-\(k.rawValue)", "type": "symbol", "source": trafficSource, "filter": of(k), "minzoom": 11, "layout": layout]
        }
    }
    func line(_ id: String, _ k: TrafficKind, _ color: UInt32, _ width: Any, _ dash: [Double]? = nil) -> J {
        var paint: J = ["line-color": css(color), "line-width": width]
        if let dash { paint["line-dasharray"] = dash }
        return ["id": id, "type": "line", "source": trafficSource, "filter": of(k), "paint": paint]
    }
    let wide = zoom(11, 3, 15, 7, 18, 14)
    let edge = zoom(11, 5, 15, 10, 18, 18)
    var out: [J] = [line("t-jam", .jam, c.alert, wide, [0.5, 0.35])]
    out.append(line("t-works-edge", .roadworks, c.casing, edge))
    out.append(line("t-works", .roadworks, c.track, wide, [1.4, 1.0]))
    out.append(line("t-closed-edge", .closed, c.casing, edge))
    out.append(line("t-closed", .closed, c.alert, wide))
    return out
}

/// The chosen building.
private func pickedLayers(_ c: MapColors) -> [J] {
    let filled: J = ["fill-color": css(c.track), "fill-opacity": 0.65]
    let edge: J = ["line-color": css(c.casing), "line-width": 3]
    return [["id": "pick-fill", "type": "fill", "source": pickSource, "paint": filled],
            ["id": "pick-edge", "type": "line", "source": pickSource, "paint": edge]]
}

private func namedMark(_ c: MapColors, _ id: String, _ source: String, _ offset: Double) -> J {
    let layout: J = [
        "icon-image": e("get", "icon"), "icon-allow-overlap": true, "text-field": e("get", "name"), "text-font": [medium],
        "text-size": 12, "text-anchor": "top", "text-offset": e(0, offset), "text-optional": true, "text-max-width": 8,
    ]
    let paint: J = ["text-color": css(c.text), "text-halo-color": css(c.halo), "text-halo-width": 1.6]
    return ["id": id, "type": "symbol", "source": source, "layout": layout, "paint": paint]
}

private func overlayMarks(_ c: MapColors) -> [J] {
    var shop = namedMark(c, "m-shop", shopSource, 1.2)
    shop["minzoom"] = 13
    let camera: J = ["id": "m-camera", "type": "symbol", "source": cameraSource, "minzoom": 11,
                     "layout": ["icon-image": "camera", "icon-anchor": "bottom", "icon-allow-overlap": true] as J]
    return [shop, camera]
}

private func marks(_ c: MapColors) -> [J] {
    // Keep both endpoints visible even when the style has no symbol images yet.
    func endpoint(_ icon: String, _ color: UInt32) -> J {
        let paint: J = ["circle-radius": 7, "circle-color": css(color),
                        "circle-stroke-width": 3, "circle-stroke-color": css(c.light)]
        return ["id": "m-dot-\(icon)", "type": "circle", "source": placeSource,
                "filter": e("==", e("get", "icon"), icon), "paint": paint]
    }
    let accuracy: J = ["id": "m-acc", "type": "fill", "source": meSource, "filter": polygon,
                       "paint": ["fill-color": css(c.me), "fill-opacity": 0.16] as J]
    var poi = namedMark(c, "m-poi", placeSource, 1.3)
    poi["filter"] = e("==", e("get", "role"), "poi")
    let meLayout: J = ["icon-image": e("get", "icon"), "icon-rotate": e("get", "bearing"), "icon-rotation-alignment": "map",
                       "icon-allow-overlap": true, "icon-ignore-placement": true]
    let notCar: [Any] = e("!=", e("get", "icon"), vehicleImageName)
    let me: J = ["id": "m-me", "type": "symbol", "source": meSource, "filter": e("all", point, notCar), "layout": meLayout]
    // The driven vehicle is a picture in three dimensions already turned and tilted: it stays upright.
    let carLayout: J = ["icon-image": e("get", "icon"), "icon-rotation-alignment": "viewport", "icon-pitch-alignment": "viewport",
                        "icon-allow-overlap": true, "icon-ignore-placement": true]
    let car: J = ["id": "m-car", "type": "symbol", "source": meSource, "filter": e("==", e("get", "icon"), vehicleImageName),
                  "layout": carLayout]
    let pinLayout: J = ["icon-image": e("get", "icon"), "icon-anchor": "bottom", "icon-allow-overlap": true, "icon-ignore-placement": true]
    let pin: J = ["id": "m-pin", "type": "symbol", "source": placeSource, "filter": e("==", e("get", "role"), "pin"), "layout": pinLayout]
    return [accuracy, poi, endpoint("start", c.me), endpoint("pin", c.alert), me, car, pin]
}

private func placed(_ l: J, _ tag: String, _ source: String) -> J {
    var out = l
    let id = "\(l["id"] ?? "")\(tag)"
    out["id"] = id
    out["source"] = source
    // Hidden until the view needs it: MapLibre does not load invisible layers.
    if tag == onlineEnding || id.hasPrefix(solidLayer) {
        var layout = l["layout"] as? J ?? [:]
        layout["visibility"] = "none"
        out["layout"] = layout
    }
    return out
}

/// Layer by layer over all regions, so that at a border none paints over its neighbour.
/// Net and regions are called apart: their schemas have different numbers of layers.
private func on(_ list: [(tag: String, source: String)], _ part: (Schema) -> [J]) -> [J] {
    let per = list.map { entry in
        part(entry.tag == onlineEnding ? openMapTiles : protomaps).map { placed($0, entry.tag, entry.source) }
    }
    var out: [J] = []
    for i in 0..<(per.first?.count ?? 0) { out += per.map { $0[i] } }
    return out
}

private func faint(_ l: J) -> J {
    var out = l
    var paint = l["paint"] as? J ?? [:]
    paint["line-opacity"] = 0.55
    out["paint"] = paint
    out["id"] = "\(l["id"] ?? "")+"
    return out
}

enum MapStyle {
    /// Ways, green, water and coast stand in front, car roads step back. One pair of sources per region;
    /// `lang` chooses the place names, without a translation the local name counts.
    /// With `online` the tiles of the net lie underneath, hidden until needed; else no address stands in the style.
    /// `boxes` are the rectangles of the regions (south, west, north, east): inside they cover the net.
    /// With `satellite` aerial images lie over the areas; roads, names and route stay above them.
    static func json(dark: Bool, regions: [MapFiles], lang: String = appLanguage, online: Bool = false,
                     boxes: [[Double]] = [], satellite: Bool = false) -> String {
        let c = MapColors(dark)
        func geo(_ data: Any? = nil) -> J {
            ["type": "geojson", "data": data ?? ["type": "FeatureCollection", "features": [Any]()] as J]
        }
        var sources: J = [:]
        for id in [routeSource, placeSource, meSource, trafficSource, cameraSource, shopSource, pickSource] { sources[id] = geo() }
        var images: [J] = []
        if satellite {
            for i in IMAGERY {
                for (n, b) in i.boxes.enumerated() {
                    let id = "img-\(i.id)\(n)"
                    sources[id] = ["type": "raster", "tiles": [i.url], "tileSize": 256, "minzoom": i.minZoom, "maxzoom": i.maxZoom, "bounds": b] as J
                    images.append(["id": id, "type": "raster", "source": id, "minzoom": i.minZoom])
                }
            }
        }
        if online {
            sources["online"] = ["type": "vector", "url": onlineTiles]
            sources[maskSource] = geo(try? JSONSerialization.jsonObject(with: boxesJson(boxes)))
        }
        // A region file only has tiles around itself, except the single one of zoom 0, which holds the whole world:
        // overzoomed, it keeps land and sea apart far out instead of ending in a straight edge.
        if let first = regions.first { sources[worldSource] = ["type": "vector", "url": "pmtiles://\(first.map.absoluteString)", "maxzoom": 0] as J }
        for r in regions {
            sources["map-\(r.id)"] = ["type": "vector", "url": "pmtiles://\(r.map.absoluteString)"]
            // Encoding and tile size have to stand in the style, else MapLibre reads wrong heights.
            if let relief = r.relief {
                sources["relief-\(r.id)"] = ["type": "raster-dem", "url": "pmtiles://\(relief.absoluteString)", "tileSize": 512, "encoding": "terrarium"] as J
            }
        }
        let net: [(tag: String, source: String)] = online ? [(tag: onlineEnding, source: "online")] : []
        let local: [(tag: String, source: String)] = regions.map { (tag: "@\($0.id)", source: "map-\($0.id)") }

        var layers: [J] = [["id": "bg", "type": "background", "paint": ["background-color": css(c.land)]]]
        if !regions.isEmpty {
            var world = fill("world", Src("water"), c.sea)
            world["source"] = worldSource
            world["maxzoom"] = worldUntil
            layers.append(world)
        }
        // Land under everything, so that the coarse sea of the world tile never covers a region's own coast.
        layers += on(local) { _ in
            var earth = fill("earth", Src("earth"), c.land)
            earth["maxzoom"] = worldUntil
            return [earth]
        }
        layers += on(net) { ground(c, $0) }
        layers += on(net) { ways(c, $0) }
        if online { layers.append(["id": maskSource, "type": "fill", "source": maskSource, "paint": ["fill-color": css(c.land)]]) }
        layers += on(local) { ground(c, $0) }
        if !satellite { layers += regions.filter { $0.relief != nil }.map { hillshade(c, $0) } }
        layers += on(local) { ways(c, $0) }
        layers += images
        if satellite {
            // The roads once more, see-through; the buildings stay under the picture and can be tapped there.
            // The "+" stands before the tag, else the view no longer shows the net layers.
            let over = { (s: Schema) -> [J] in ways(c, s).filter { $0["id"] as? String != "building" }.map(faint) }
            layers += on(net, over)
            layers += on(local, over)
        }
        layers += on(net) { [solid(c, $0)] }
        layers += on(local) { [solid(c, $0)] }
        layers += traffic(c, signs: false)
        layers += pickedLayers(c)
        layers += routes(c)
        layers += on(net) { labels(c, lang, $0) }
        layers += on(local) { labels(c, lang, $0) }
        layers += traffic(c, signs: true)
        layers += overlayMarks(c)
        layers += marks(c)
        let style: J = ["version": 8, "glyphs": "asset://fonts/{fontstack}/{range}.pbf", "sources": sources, "layers": layers]
        let data = try? JSONSerialization.data(withJSONObject: style, options: [.withoutEscapingSlashes])
        return String(decoding: data ?? Data(), as: UTF8.self)
    }
}
