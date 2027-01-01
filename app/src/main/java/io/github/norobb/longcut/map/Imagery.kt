package io.github.norobb.longcut.map

/**
 * Free aerial imagery, from bottom to top. [boxes]: west, south, east, north. Services that return white instead of
 * nothing outside their country (Spain, Poland, the Netherlands, Hamburg) are outlined more tightly;
 * those that answer 404 outside (France, Czechia) lie above them.
 * National aerials only from zoom 8: further out their rectangles and gaps show as straight edges over Sentinel-2.
 * shortcut: rectangles instead of the border line; a white strip may remain at borders.
 */
class Imagery(val id: String, val url: String, val maxZoom: Int, val credit: String, val boxes: List<DoubleArray>, val minZoom: Int = 8)

private fun box(w: Double, s: Double, e: Double, n: Double) = doubleArrayOf(w, s, e, n)
private const val WMS = "SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap&STYLES=&SRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&FORMAT=image/jpeg"

val IMAGERY = listOf(
    Imagery(
        "s2", "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2020_3857/default/GoogleMapsCompatible/{z}/{y}/{x}.jpg", 14,
        "Sentinel-2 cloudless 2020 by EOX, CC BY-NC-SA 4.0, modified Copernicus Sentinel data", listOf(box(-180.0, -85.0, 180.0, 85.0)), minZoom = 0,
    ),
    Imagery(
        "us", "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}", 16, "USGS The National Map",
        listOf(box(-124.8, 24.5, -66.9, 49.4), box(-168.0, 54.0, -130.0, 71.5), box(-160.3, 18.9, -154.8, 22.3)),
    ),
    Imagery(
        "pl", "https://mapy.geoportal.gov.pl/wss/service/PZGIK/ORTO/WMS/StandardResolution?LAYERS=Raster&$WMS", 19, "Geoportal.gov.pl, GUGiK",
        listOf(box(14.7, 51.0, 23.6, 54.3), box(16.9, 50.3, 23.9, 51.0), box(18.6, 49.8, 23.6, 50.3), box(19.2, 49.4, 22.8, 49.8), box(16.0, 54.3, 18.9, 54.8)),
    ),
    Imagery("cz", "https://ags.cuzk.gov.cz/arcgis1/rest/services/ORTOFOTO_WM/MapServer/tile/{z}/{y}/{x}", 19, "ČÚZK", listOf(box(12.0, 48.5, 18.9, 51.1))),
    Imagery(
        "nl", "https://service.pdok.nl/hwh/luchtfotorgb/wmts/v1_0/Actueel_orthoHR/EPSG:3857/{z}/{x}/{y}.jpeg", 19, "PDOK, Beeldmateriaal Nederland, CC BY 4.0",
        listOf(box(3.35, 51.4, 6.0, 53.5), box(5.0, 51.45, 6.8, 53.5), box(5.65, 50.75, 6.05, 51.45)),
    ),
    Imagery(
        "es", "https://www.ign.es/wmts/pnoa-ma?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=OI.OrthoimageCoverage&STYLE=default&TILEMATRIXSET=GoogleMapsCompatible&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&FORMAT=image/jpeg",
        19, "PNOA, CC BY 4.0 scne.es",
        listOf(box(-9.35, 42.15, -6.2, 43.85), box(-6.2, 36.0, 4.4, 43.85), box(-7.4, 36.0, -6.2, 38.0), box(-7.0, 38.0, -6.2, 39.7), box(-18.2, 27.5, -13.3, 29.5)),
    ),
    Imagery(
        "fr", "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS&STYLE=normal&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&FORMAT=image/jpeg",
        19, "IGN, Licence Ouverte 2.0", listOf(box(-5.2, 41.3, 9.6, 51.1)),
    ),
    Imagery(
        "hh", "https://geodienste.hamburg.de/wms_dop_zeitreihe_belaubt?LAYERS=dop_zeitreihe_belaubt&$WMS", 19,
        "Freie und Hansestadt Hamburg, LGV, dl-de/by-2-0", listOf(box(9.73, 53.40, 10.33, 53.67)),
    ),
)

/** Whose imagery is visible in the view (south, west, north, east); nobody names what is completely covered. */
fun imageryCredits(view: DoubleArray, zoom: Double): List<String> {
    val here = IMAGERY.filter { i -> zoom >= i.minZoom && i.boxes.any { it[0] < view[3] && it[2] > view[1] && it[1] < view[2] && it[3] > view[0] } }
    val covering = here.indexOfLast { i -> i.boxes.any { it[0] <= view[1] && it[2] >= view[3] && it[1] <= view[0] && it[3] >= view[2] } }
    return here.drop(covering.coerceAtLeast(0)).map { it.credit }
}
