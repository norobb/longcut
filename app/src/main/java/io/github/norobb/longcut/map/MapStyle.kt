package io.github.norobb.longcut.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import io.github.norobb.longcut.ui.SignColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Absolute paths of the tile files of a region; `relief` may be missing. */
data class MapFiles(val id: String, val map: String, val relief: String?)

/**
 * Map colours, derived from ground, water and moss of the design language. The map is background, never a rival to the
 * sign.
 */
data class MapColors(
    val dark: Boolean,
    val land: Color, val sea: Color, val water: Color, val shore: Color,
    val park: Color, val wood: Color, val sand: Color, val built: Color, val building: Color,
    val road: Color, val roadMajor: Color, val roadEdge: Color, val path: Color, val rail: Color,
    val text: Color, val textSoft: Color, val textWater: Color, val textPark: Color, val halo: Color,
    val shadow: Color, val light: Color,
    val track: Color, val casing: Color, val done: Color, val other: Color, val me: Color, val alert: Color,
)

fun mapColors(s: SignColors): MapColors {
    val dark = s.dark
    val land = s.ground
    fun ink(t: Float) = lerp(land, s.ink, t)
    return MapColors(
        dark = dark,
        land = land,
        sea = lerp(land, s.water, if (dark) 0.26f else 0.30f),
        water = lerp(land, s.water, if (dark) 0.34f else 0.38f),
        shore = lerp(land, s.water, if (dark) 0.55f else 0.7f),
        park = lerp(land, lerp(s.moss, Color(0xFF6DB33F), 0.35f), if (dark) 0.17f else 0.26f),
        wood = lerp(land, lerp(s.moss, Color(0xFF6DB33F), 0.25f), if (dark) 0.25f else 0.38f),
        sand = lerp(land, Color(0xFFE2B94A), if (dark) 0.16f else 0.32f),
        built = ink(0.03f),
        building = ink(if (dark) 0.07f else 0.085f),
        road = if (dark) ink(0.16f) else Color.White,
        roadMajor = if (dark) ink(0.2f) else lerp(Color.White, s.post, 0.12f),
        roadEdge = ink(if (dark) 0.03f else 0.17f),
        path = lerp(land, s.ink, if (dark) 0.6f else 0.66f),
        rail = ink(0.24f),
        text = s.ink, textSoft = s.post, textWater = if (dark) s.water else lerp(s.water, s.ink, 0.15f), textPark = if (dark) s.moss else lerp(s.moss, s.ink, 0.1f), halo = land,
        shadow = if (dark) Color.Black else lerp(s.ink, s.moss, 0.25f),
        light = if (dark) lerp(s.post, land, 0.2f) else Color.White,
        track = s.blaze, casing = s.ink, done = s.moss, other = s.post, me = s.water, alert = s.rowan,
    )
}

/** Opacity belongs in its own properties, hence only RGB here. */
fun Color.hex() = "#%06X".format(toArgb() and 0xFFFFFF)

private fun json(v: Any?): JsonElement = when (v) {
    is JsonElement -> v
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k as String to json(x) })
    is List<*> -> JsonArray(v.map(::json))
    is Color -> JsonPrimitive(v.hex())
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    else -> JsonPrimitive(v as String?)
}

private fun e(vararg x: Any) = listOf(*x)
private fun zoom(vararg stops: Any) = listOf("interpolate", listOf("exponential", 1.5), listOf("zoom")) + stops
private fun linear(vararg stops: Any) = listOf("interpolate", listOf("linear"), listOf("zoom")) + stops
private fun has(key: String, vararg v: String) = e("in", e("coalesce", e("get", key), ""), e("literal", v.toList()))
private fun all(vararg x: Any) = listOf("all") + x
private fun any(vararg x: Any) = listOf("any") + x
private fun not(x: Any) = e("!", x)

/** A feature in a tile schema: layer and filter. */
private class Src(val layer: String, val filter: Any? = null)

/** What gets painted, depending on where the tiles come from. Colours and lines are listed only once, further down. */
private class Schema(
    val built: Src, val green: List<Src>, val reserve: Src, val farm: Src, val wood: Src, val sand: Src, val square: Src,
    val water: Src, val shore: Src, val river: Src, val building: Src, val height: String, val minHeight: String,
    val rail: Src, val ferry: Src, val alley: Src, val small: Src, val major: Src, val highway: Src,
    val paths: Src, val footway: Src, val steps: Src,
    val waterName: Src, val riverName: Src, val wayName: Src, val streetName: Src, val parkName: Src, val sightName: List<Src>,
    val quarter: Src, val hamlet: Src, val town: Src, val bigCity: Any, val townRank: Any,
    val farCity: Src, val country: Src,
)

private val POINT = e("==", e("geometry-type"), "Point")
private val LINE = e("==", e("geometry-type"), "LineString")

/** Protomaps Basemap: the packages of the regions. */
private val protomaps: Schema = run {
    fun kind(vararg k: String) = has("kind", *k)
    fun detail(vararg k: String) = has("kind_detail", *k)
    fun land(vararg k: String) = Src("landuse", kind(*k))
    fun roads(f: Any) = Src("roads", f)
    val alley = all(kind("minor_road", "other"), detail("service", "alley", "driveway", "parking_aisle"))
    val stairs = detail("steps")
    val paths = all(kind("path"), not(stairs), not(detail("sidewalk", "crossing", "pier")))
    val town = detail("city", "town", "village")
    Schema(
        built = land("residential", "industrial", "commercial", "railway", "aerodrome", "hospital", "school", "university", "college", "military"),
        green = listOf(land("park", "garden", "grass", "meadow", "grassland", "golf_course", "cemetery", "allotments", "village_green", "recreation_ground", "scrub", "zoo")),
        reserve = land("national_park", "protected_area", "nature_reserve"),
        farm = land("farmland", "orchard"), wood = land("wood", "forest"), sand = land("beach", "sand"), square = land("pedestrian"),
        water = Src("water"), shore = Src("water", kind("ocean", "lake", "water", "river")),
        river = Src("water", not(e("==", e("get", "tunnel"), "yes"))),
        building = Src("buildings"), height = "height", minHeight = "min_height",
        rail = roads(kind("rail")), ferry = roads(kind("ferry")), alley = roads(alley),
        // Protomaps lists living streets and play streets as „other“.
        small = roads(all(kind("minor_road", "other"), not(alley))),
        major = roads(kind("major_road", "medium_road")), highway = roads(kind("highway")),
        paths = roads(all(paths, not(detail("footway")))), footway = roads(all(paths, detail("footway"))), steps = roads(all(kind("path"), stairs)),
        waterName = Src("water", POINT), riverName = Src("water", LINE),
        wayName = roads(kind("path")), streetName = roads(kind("minor_road", "other", "major_road", "medium_road")),
        parkName = Src("pois", kind("park", "garden", "nature_reserve", "beach", "forest", "wood", "zoo")),
        sightName = listOf(Src("pois", kind("peak", "viewpoint", "attraction", "castle", "monument", "museum", "lighthouse"))),
        quarter = Src("places", kind("neighbourhood", "macrohood")),
        hamlet = Src("places", all(kind("locality"), not(town))), town = Src("places", all(kind("locality"), town)),
        bigCity = e(">=", e("coalesce", e("get", "population_rank"), 0), 9),
        townRank = e("-", 0, e("coalesce", e("get", "population_rank"), 0)),
        farCity = Src("places", all(kind("locality"), detail("city"), e(">=", e("coalesce", e("get", "population_rank"), 0), 10))),
        country = Src("places", kind("country")),
    )
}

/** OpenMapTiles: the tiles from the network. */
private val openMapTiles: Schema = run {
    fun cls(vararg k: String) = has("class", *k)
    fun sub(vararg k: String) = has("subclass", *k)
    fun cover(vararg k: String) = Src("landcover", cls(*k))
    fun way(f: Any) = Src("transportation", f)
    val alley = all(cls("service"), has("service", "alley", "driveway", "parking_aisle"))
    val foot = all(cls("path", "track"), not(sub("steps", "pedestrian")))
    Schema(
        built = Src("landuse", cls("residential", "industrial", "commercial", "retail", "railway", "hospital", "school", "university", "college", "military")),
        green = listOf(cover("grass"), Src("landuse", cls("cemetery"))),
        reserve = Src("park"),
        farm = cover("farmland"), wood = cover("wood"), sand = cover("sand"),
        square = way(sub("pedestrian")),
        water = Src("water", not(e("==", e("coalesce", e("get", "brunnel"), ""), "tunnel"))),
        shore = Src("water", cls("ocean", "lake", "river")),
        river = Src("waterway", not(has("brunnel", "tunnel"))),
        building = Src("building", not(e("==", e("coalesce", e("get", "hide_3d"), false), true))),
        height = "render_height", minHeight = "render_min_height",
        rail = way(cls("rail", "transit")), ferry = way(cls("ferry")), alley = way(alley),
        small = way(any(cls("minor"), sub("pedestrian"), all(cls("service"), not(alley)))),
        major = way(cls("trunk", "primary", "secondary", "tertiary")), highway = way(cls("motorway")),
        paths = way(all(foot, not(sub("footway")))), footway = way(all(foot, sub("footway"))), steps = way(sub("steps")),
        waterName = Src("water_name", POINT), riverName = Src("waterway"),
        wayName = Src("transportation_name", cls("path", "track")),
        streetName = Src("transportation_name", cls("minor", "service", "tertiary", "secondary", "primary", "trunk")),
        parkName = Src("poi", cls("park", "garden", "zoo")),
        sightName = listOf(Src("mountain_peak"), Src("poi", cls("attraction", "castle", "monument", "museum", "lighthouse"))),
        quarter = Src("place", cls("neighbourhood", "quarter", "suburb")),
        hamlet = Src("place", cls("hamlet")), town = Src("place", cls("city", "town", "village")),
        bigCity = e("==", e("get", "class"), "city"),
        townRank = e("coalesce", e("get", "rank"), 99),
        farCity = Src("place", all(cls("city"), e("<=", e("coalesce", e("get", "rank"), 99), 4))), country = Src("place", cls("country")),
    )
}

private const val REGULAR = "National Park Regular"
private const val MEDIUM = "National Park Bold"

/** Sources that [LongcutMap] fills at runtime. */
const val SRC_ROUTES = "routes"
const val SRC_PLACES = "places"
const val SRC_ME = "me"
const val SRC_TRAFFIC = "traffic"
const val SRC_CAMERAS = "cameras"
const val SRC_SHOPS = "shops"
const val SRC_PICK = "pick"
private const val SRC_MASK = "regions"
private const val SRC_WORLD = "world"
private const val WORLD_UNTIL = 7

/** Tiles from the network, only if the user has allowed it. Terms: https://openfreemap.org/tos/ */
const val ONLINE_TILES = "https://tiles.openfreemap.org/planet"
/** Suffix of the layers that [LongcutMap] shows and hides depending on the view. */
const val ONLINE = "@online"
const val SOLID = "solid"
const val M_SHOP = "m-shop"
const val M_POI = "m-poi"

/**
 * Map style from the colour scheme. Paths, green, water and coast are up front, car roads recede.
 * One pair of sources per region; `lang` picks place names, if the translation is missing the local name applies.
 * With `online` the network tiles go underneath, invisible until [LongcutMap] needs them; otherwise the style holds no
 * address.
 * `boxes` are the rectangles of the regions (south, west, north, east): inside them they cover the network.
 * With `satellite`, aerial imagery lies over the areas; roads, names and route stay above it.
 */
fun mapStyle(
    c: MapColors, regions: List<MapFiles>, lang: String, online: Boolean = false, boxes: List<DoubleArray> = emptyList(), satellite: Boolean = false,
): String {
    fun geo(data: String? = null) = mapOf("type" to "geojson", "data" to (data?.let(Json::parseToJsonElement) ?: mapOf("type" to "FeatureCollection", "features" to emptyList<Any>())))
    val sources = buildMap {
        for (id in listOf(SRC_ROUTES, SRC_PLACES, SRC_ME, SRC_TRAFFIC, SRC_CAMERAS, SRC_SHOPS, SRC_PICK)) put(id, geo())
        if (satellite) for (i in IMAGERY) i.boxes.forEachIndexed { n, b ->
            put("img-${i.id}$n", mapOf("type" to "raster", "tiles" to listOf(i.url), "tileSize" to 256, "minzoom" to i.minZoom, "maxzoom" to i.maxZoom, "bounds" to b.toList()))
        }
        if (online) {
            put("online", mapOf("type" to "vector", "url" to ONLINE_TILES))
            put(SRC_MASK, geo(boxesJson(boxes)))
        }
        // A region file only has tiles around itself, except the single one of zoom 0, which holds the whole world:
        // overzoomed, it keeps land and sea apart far out instead of ending in a straight edge.
        regions.firstOrNull()?.let { put(SRC_WORLD, mapOf("type" to "vector", "url" to "pmtiles://file://${it.map}", "maxzoom" to 0)) }
        for (r in regions) {
            put("map-${r.id}", mapOf("type" to "vector", "url" to "pmtiles://file://${r.map}"))
            // Encoding and tile size must be in the style, otherwise MapLibre reads wrong elevations.
            r.relief?.let {
                put("relief-${r.id}", mapOf("type" to "raster-dem", "url" to "pmtiles://file://$it", "tileSize" to 512, "encoding" to "terrarium"))
            }
        }
    }
    val net = if (online) listOf(ONLINE to "online") else emptyList()
    val local = regions.map { "@${it.id}" to "map-${it.id}" }
    fun schema(tag: String) = if (tag == ONLINE) openMapTiles else protomaps
    fun on(list: List<Pair<String, String>>, part: (Schema) -> List<Map<String, Any>>): List<Map<String, Any>> {
        val per = list.map { (tag, src) -> part(schema(tag)).map { l -> l.at(tag, src) } }
        // Interleaved layer by layer, so that at the border of two regions neither paints over the other.
        // Call network and regions separately: their schemas have different numbers of layers.
        return (0 until (per.firstOrNull()?.size ?: 0)).flatMap { i -> per.map { it[i] } }
    }
    val mask = if (online) listOf(mapOf("id" to SRC_MASK, "type" to "fill", "source" to SRC_MASK, "paint" to mapOf("fill-color" to c.land))) else emptyList()
    val world = if (regions.isEmpty()) emptyList() else listOf(
        fill("world", Src("water"), c.sea) + mapOf("source" to SRC_WORLD, "maxzoom" to WORLD_UNTIL),
    )
    // Land under everything, so that the coarse sea of the world tile never covers a region's own coast.
    val earth = on(local) { listOf(fill("earth", Src("earth"), c.land) + mapOf("maxzoom" to WORLD_UNTIL)) }
    val layers = listOf(mapOf("id" to "bg", "type" to "background", "paint" to mapOf("background-color" to c.land))) + world + earth +
        on(net) { ground(c, it) } + on(net) { ways(c, it) } + mask +
        on(local) { ground(c, it) } +
        regions.filter { it.relief != null && !satellite }.map { hillshade(c, it) } +
        on(local) { ways(c, it) } +
        imagery(satellite) + if (!satellite) { emptyList() } else {
            // The roads once more, translucent; the buildings stay under the imagery and can be tapped there.
            // The „+“ goes before the marker, otherwise [LongcutMap] no longer shows the network layers.
            fun over(list: List<Pair<String, String>>) = on(list) { s -> ways(c, s).filter { it["id"] != "building" }.map { faint(it) + ("id" to "${it["id"]}+") } }
            over(net) + over(local)
        } +
        on(net) { listOf(solid(c, it)) } + on(local) { listOf(solid(c, it)) } +
        traffic(c, false) + picked(c) + routes(c) + on(net) { labels(c, lang, it) } + on(local) { labels(c, lang, it) } + traffic(c, true) + overlayMarks(c) + marks(c)
    return json(
        mapOf(
            "version" to 8,
            "glyphs" to "asset://fonts/{fontstack}/{range}.pbf",
            "sources" to sources,
            "layers" to layers,
        ),
    ).toString()
}

private fun imagery(on: Boolean): List<Map<String, Any>> = if (!on) emptyList() else IMAGERY.flatMap { i ->
    i.boxes.indices.map { n -> mapOf("id" to "img-${i.id}$n", "type" to "raster", "source" to "img-${i.id}$n", "minzoom" to i.minZoom) }
}

@Suppress("UNCHECKED_CAST")
private fun faint(l: Map<String, Any>) = l + ("paint" to (l["paint"] as Map<String, Any>) + ("line-opacity" to 0.55))

/** The selected building. */
private fun picked(c: MapColors): List<Map<String, Any>> = listOf(
    mapOf("id" to "pick-fill", "type" to "fill", "source" to SRC_PICK, "paint" to mapOf("fill-color" to c.track, "fill-opacity" to 0.65)),
    mapOf("id" to "pick-edge", "type" to "line", "source" to SRC_PICK, "paint" to mapOf("line-color" to c.casing, "line-width" to 3)),
)

private fun Map<String, Any>.at(tag: String, source: String): Map<String, Any> {
    val id = "${this["id"]}$tag"
    val hidden = tag == ONLINE || id.startsWith(SOLID)
    val layout = (this["layout"] as Map<*, *>?).orEmpty() + if (hidden) mapOf("visibility" to "none") else emptyMap()
    return this + mapOf("id" to id, "source" to source) + if (layout.isEmpty()) emptyMap() else mapOf("layout" to layout)
}

private fun layer(id: String, type: String, src: String, filter: Any?, paint: Map<String, Any>, layout: Map<String, Any> = emptyMap(), min: Number = 0) =
    buildMap {
        put("id", id); put("type", type); put("source-layer", src); put("paint", paint)
        if (filter != null) put("filter", filter)
        if (layout.isNotEmpty()) put("layout", layout)
        if (min != 0) put("minzoom", min)
    }

private val POLYGON = e("==", e("geometry-type"), "Polygon")

private fun fill(id: String, src: Src, color: Color, min: Number = 0, opacity: Any = 1) =
    layer(id, "fill", src.layer, all(POLYGON, src.filter ?: true), mapOf("fill-color" to color, "fill-opacity" to opacity), min = min)

private fun ground(c: MapColors, s: Schema) = listOf(fill("urban", s.built, c.built, 9)) +
    s.green.mapIndexed { i, g -> fill("green$i", g, c.park) } + listOf(
    fill("reserve", s.reserve, c.park, opacity = 0.45),
    fill("farm", s.farm, c.park, opacity = 0.28),
    fill("wood", s.wood, c.wood),
    fill("sand", s.sand, c.sand),
    fill("square", s.square, c.sand, 13, 0.45),
    fill("sea", s.water, c.sea),
    layer("shore", "line", s.shore.layer, all(POLYGON, s.shore.filter!!),
        mapOf("line-color" to c.shore, "line-width" to zoom(9, 0.4, 14, 1.2, 18, 2.5), "line-opacity" to 0.55), min = 9),
    layer("river", "line", s.river.layer, all(LINE, s.river.filter!!),
        mapOf("line-color" to c.water, "line-width" to zoom(9, 0.5, 14, 2, 18, 8)),
        mapOf("line-cap" to "round", "line-join" to "round"), 9),
)

/** Buildings as bodies, calm in the tones of the ground. Visible only during guidance with a tilted map. */
private fun solid(c: MapColors, s: Schema) = layer(
    SOLID, "fill-extrusion", s.building.layer, all(POLYGON, s.building.filter ?: true),
    mapOf(
        "fill-extrusion-color" to lerp(c.land, c.text, if (c.dark) 0.13f else 0.11f),
        "fill-extrusion-height" to e("coalesce", e("get", s.height), 6),
        "fill-extrusion-base" to e("coalesce", e("get", s.minHeight), 0),
        // Slightly translucent, so that paths behind houses can be guessed.
        "fill-extrusion-opacity" to 0.85,
    ),
    min = 15,
)

private fun hillshade(c: MapColors, r: MapFiles): Map<String, Any> = mapOf(
    "id" to "relief@${r.id}", "type" to "hillshade", "source" to "relief-${r.id}",
    // The relief of a region stops at its tiles: far out that would be a straight line across the land.
    "minzoom" to WORLD_UNTIL,
    // Just below 0.5 some Adreno drivers compute wrongly; from 15 on tile seams get in the way.
    "paint" to mapOf(
        "hillshade-exaggeration" to linear(8, 0.4, 13, 0.3, 15, 0.0),
        "hillshade-shadow-color" to c.shadow, "hillshade-highlight-color" to c.light, "hillshade-accent-color" to c.shadow,
    ),
    "maxzoom" to 15,
)

private fun ways(c: MapColors, s: Schema): List<Map<String, Any>> {
    val round = mapOf("line-cap" to "round", "line-join" to "round")
    fun line(id: String, src: Src, color: Color, width: Any, min: Number, more: Map<String, Any> = emptyMap(), layout: Map<String, Any> = round) =
        layer(id, "line", src.layer, src.filter, mapOf("line-color" to color, "line-width" to width) + more, layout, min)
    // Footpaths, cycleways, trails: what the app is there for.
    return listOf(
        fill("building", Src(s.building.layer), c.building, 13.5, linear(13.5, 0.0, 14.5, 1.0)),
        line("rail", s.rail, c.rail, zoom(10, 0.5, 18, 2.5), 11, mapOf("line-opacity" to 0.7)),
        line("ferry", s.ferry, c.shore, 1.2, 9, mapOf("line-dasharray" to e(3, 3)), emptyMap()),
        line("service", s.alley, c.road, zoom(14, 0.6, 18, 7), 14),
        line("minor-edge", s.small, c.roadEdge, zoom(12, 0.6, 14, 3, 18, 15), 13),
        line("minor", s.small, c.road, zoom(12, 0.4, 14, 2, 18, 13), 12),
        line("major-edge", s.major, c.roadEdge, zoom(9, 0.8, 14, 5, 18, 21), 11),
        line("major", s.major, c.roadMajor, zoom(8, 0.5, 14, 4, 18, 19), 8),
        line("highway", s.highway, c.roadMajor, zoom(6, 0.6, 14, 5, 18, 22), 6),
        line("path-edge", s.paths, c.land, zoom(13, 1.5, 16, 4, 18, 8), 14, mapOf("line-opacity" to 0.8)),
        // Pavements are everywhere in cities; they stay fainter than trails, cycle and pedestrian paths.
        line("footway", s.footway, c.path, zoom(13, 0.5, 16, 1.1, 18, 2.5), 13, mapOf("line-dasharray" to e(3, 2), "line-opacity" to linear(13, 0.3, 15, 0.6)), mapOf("line-join" to "round")),
        line("path", s.paths, c.path, zoom(12, 0.6, 14, 1.1, 16, 2, 18, 4), 12.5, mapOf("line-dasharray" to e(3, 1.6), "line-opacity" to linear(12.5, 0.4, 14, 0.9)), mapOf("line-join" to "round")),
        line("steps", s.steps, c.path, zoom(14, 2, 18, 9), 14, mapOf("line-dasharray" to e(0.3, 0.3)), emptyMap()),
    )
}

private fun labels(c: MapColors, lang: String, s: Schema): List<Map<String, Any>> {
    val name = e("coalesce", e("get", "name:$lang"), e("get", "name"))
    fun text(id: String, src: Src, size: Any, color: Color, min: Number, font: String = REGULAR, layout: Map<String, Any> = emptyMap()) =
        layer(id, "symbol", src.layer, src.filter,
            mapOf("text-color" to color, "text-halo-color" to c.halo, "text-halo-width" to 1.4),
            mapOf("text-field" to name, "text-font" to e(font), "text-size" to size, "text-max-width" to 8, "text-padding" to 6) + layout, min)
    val along = mapOf("symbol-placement" to "line", "symbol-spacing" to 320)
    return listOf(
        text("l-water", s.waterName, linear(8, 11, 16, 15), c.textWater, 8, layout = mapOf("text-letter-spacing" to 0.08)),
        text("l-river", s.riverName, 12, c.textWater, 13, layout = along),
        text("l-way", s.wayName, linear(15, 11, 18, 14), c.path, 15, layout = along),
        text("l-street", s.streetName, linear(14, 10.5, 18, 14), c.textSoft, 14.5, layout = along),
        text("l-park", s.parkName, linear(12, 11, 17, 14), c.textPark, 13, MEDIUM),
    ) + s.sightName.mapIndexed { i, src -> text("l-sight$i", src, linear(14, 11, 18, 13), c.textSoft, 15) } + listOf(
        text("l-quarter", s.quarter, linear(12, 11, 15, 14), c.textSoft, 12, layout = mapOf("text-letter-spacing" to 0.05)),
        text("l-hamlet", s.hamlet, linear(12, 11, 16, 14), c.textSoft, 12.5),
        text("l-town", s.town, e("interpolate", e("linear"), e("zoom"),
            8, e("case", s.bigCity, 17, 12),
            14, e("case", s.bigCity, 25, 18)),
            c.text, 6, MEDIUM, mapOf("symbol-sort-key" to s.townRank)),
        // Far out: the big cities and the countries, so the map says where one is looking.
        text("l-city-far", s.farCity, 14, c.text, 3, MEDIUM, mapOf("symbol-sort-key" to s.townRank)) + mapOf("maxzoom" to 6),
        text("l-country", s.country, 15, c.textSoft, 1, MEDIUM) + mapOf("maxzoom" to 6),
    )
}

/**
 * The way as painted: a yellow core with an edge, equally wide everywhere. Widths by beauty read as a fault.
 */
private fun routes(c: MapColors): List<Map<String, Any>> {
    fun width(plus: Number) = e("interpolate", e("exponential", 1.4), e("zoom")) +
        listOf(11 to 0.65, 15 to 1.0, 18 to 1.9).flatMap { (z, k) -> listOf(z, k * (6 + plus.toDouble())) }
    fun line(id: String, role: String, color: Any, width: Any, opacity: Number = 1) = mapOf(
        "id" to id, "type" to "line", "source" to SRC_ROUTES, "filter" to e("==", e("get", "role"), role),
        "layout" to mapOf("line-cap" to "round", "line-join" to "round"),
        "paint" to mapOf("line-color" to color, "line-width" to width, "line-opacity" to opacity),
    )
    return listOf(
        line("r-other-edge", "other", c.halo, zoom(11, 4.5, 15, 7.5, 18, 12), 0.9),
        line("r-other", "other", c.other, zoom(11, 2, 15, 3.5, 18, 7)),
        line("r-done", "done", c.done, zoom(11, 2.5, 15, 5, 18, 9)),
        line("r-edge", "main", c.casing, width(4.5)),
        line("r-main", "main", c.track, width(0)),
        // Only while asked for: where one has to push.
        line("r-push-edge", "push", c.halo, zoom(11, 9, 15, 15, 18, 24)),
        line("r-push", "push", c.alert, zoom(11, 5, 15, 9, 18, 16)),
    )
}

/**
 * Lines of the traffic reports under the route, their symbols above it. The kind is recognisable by stroke and symbol,
 * not only by colour.
 */
private fun traffic(c: MapColors, signs: Boolean): List<Map<String, Any>> {
    fun of(k: TrafficKind) = e("==", e("get", "kind"), k.name)
    // A stretch carries its sign in the middle, a spot on itself; one placement cannot do both.
    if (signs) return TrafficKind.entries.flatMap { k ->
        listOf(Triple("t-sign-${k.name}", LINE, "line-center"), Triple("t-spot-${k.name}", POINT, "point")).map { (id, shape, place) ->
            mapOf(
                "id" to id, "type" to "symbol", "source" to SRC_TRAFFIC, "filter" to all(of(k), shape), "minzoom" to 11,
                "layout" to mapOf("symbol-placement" to place, "icon-image" to "traffic-${k.name}", "icon-rotation-alignment" to "viewport", "icon-allow-overlap" to true),
            )
        }
    }
    fun line(id: String, k: TrafficKind, color: Color, width: Any, dash: List<Any>? = null) = mapOf(
        "id" to id, "type" to "line", "source" to SRC_TRAFFIC, "filter" to of(k),
        "paint" to mapOf("line-color" to color, "line-width" to width) + if (dash != null) mapOf("line-dasharray" to dash) else emptyMap(),
    )
    val wide = zoom(11, 3, 15, 7, 18, 14)
    val edge = zoom(11, 5, 15, 10, 18, 18)
    return listOf(
        line("t-jam", TrafficKind.JAM, c.alert, wide, e(0.5, 0.35)),
        line("t-accident-edge", TrafficKind.ACCIDENT, c.casing, edge),
        line("t-accident", TrafficKind.ACCIDENT, c.alert, wide, e(2, 0.6)),
        line("t-hazard", TrafficKind.HAZARD, c.track, wide, e(0.5, 0.35)),
        line("t-works-edge", TrafficKind.ROADWORKS, c.casing, edge),
        line("t-works", TrafficKind.ROADWORKS, c.track, wide, e(1.4, 1.0)),
        line("t-closed-edge", TrafficKind.CLOSED, c.casing, edge),
        line("t-closed", TrafficKind.CLOSED, c.alert, wide),
    )
}

private fun overlayMarks(c: MapColors): List<Map<String, Any>> = listOf(
    mapOf(
        "id" to M_SHOP, "type" to "symbol", "source" to SRC_SHOPS, "minzoom" to 13,
        "layout" to mapOf(
            "icon-image" to e("get", "icon"), "icon-allow-overlap" to true, "text-field" to e("get", "name"), "text-font" to e(MEDIUM),
            "text-size" to 12, "text-anchor" to "top", "text-offset" to e(0, 1.2), "text-optional" to true, "text-max-width" to 8,
        ),
        "paint" to mapOf("text-color" to c.text, "text-halo-color" to c.halo, "text-halo-width" to 1.6),
    ),
    mapOf(
        "id" to "m-camera", "type" to "symbol", "source" to SRC_CAMERAS, "minzoom" to 11,
        "layout" to mapOf("icon-image" to "camera", "icon-anchor" to "bottom", "icon-allow-overlap" to true),
    ),
)

// Keep endpoints visible while the renderer is still preparing text and icons.
private fun endpoint(icon: String, color: Color, stroke: Color) = mapOf(
    "id" to "m-dot-$icon", "type" to "circle", "source" to SRC_PLACES,
    "filter" to e("==", e("get", "icon"), icon),
    "paint" to mapOf("circle-radius" to 7, "circle-color" to color, "circle-stroke-width" to 3, "circle-stroke-color" to stroke),
)

private fun marks(c: MapColors): List<Map<String, Any>> = listOf(
    mapOf(
        "id" to "m-acc", "type" to "fill", "source" to SRC_ME, "filter" to e("==", e("geometry-type"), "Polygon"),
        "paint" to mapOf("fill-color" to c.me, "fill-opacity" to 0.16),
    ),
    mapOf(
        "id" to M_POI, "type" to "symbol", "source" to SRC_PLACES, "filter" to e("==", e("get", "role"), "poi"),
        "layout" to mapOf(
            "icon-image" to e("get", "icon"), "icon-allow-overlap" to true, "text-field" to e("get", "name"), "text-font" to e(MEDIUM),
            "text-size" to 12, "text-anchor" to "top", "text-offset" to e(0, 1.3), "text-optional" to true, "text-max-width" to 8,
        ),
        "paint" to mapOf("text-color" to c.text, "text-halo-color" to c.halo, "text-halo-width" to 1.6),
    ),
    endpoint("start", c.me, c.light),
    endpoint("pin", c.alert, c.light),
    mapOf(
        "id" to "m-me", "type" to "symbol", "source" to SRC_ME, "filter" to e("all", e("==", e("geometry-type"), "Point"), e("!=", e("get", "icon"), VEHICLE)),
        "layout" to mapOf(
            "icon-image" to e("get", "icon"), "icon-rotate" to e("get", "bearing"), "icon-rotation-alignment" to "map",
            "icon-allow-overlap" to true, "icon-ignore-placement" to true,
        ),
    ),
    // The driven vehicle is a picture in three dimensions already turned and tilted, see [VehicleLook]: it stays upright.
    mapOf(
        "id" to "m-car", "type" to "symbol", "source" to SRC_ME, "filter" to e("==", e("get", "icon"), VEHICLE),
        "layout" to mapOf(
            "icon-image" to e("get", "icon"), "icon-rotation-alignment" to "viewport", "icon-pitch-alignment" to "viewport",
            "icon-allow-overlap" to true, "icon-ignore-placement" to true,
        ),
    ),
    mapOf(
        "id" to "m-pin", "type" to "symbol", "source" to SRC_PLACES, "filter" to e("==", e("get", "role"), "pin"),
        "layout" to mapOf("icon-image" to e("get", "icon"), "icon-anchor" to "bottom", "icon-allow-overlap" to true, "icon-ignore-placement" to true),
    ),
)
