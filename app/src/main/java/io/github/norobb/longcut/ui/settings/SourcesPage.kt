package io.github.norobb.longcut.ui.settings

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.map.IMAGERY
import io.github.norobb.longcut.ui.welcome.photoPairs
import io.github.norobb.longcut.ui.AppModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** License text from the assets. */
enum class License(val title: String, val asset: String) {
    ODBL("Open Database License 1.0", "licenses/ODbL-1.0.txt"),
    CC_BY("Creative Commons BY 4.0", "licenses/CC-BY-4.0.txt"),
    DL_DE("Datenlizenz Deutschland – Namensnennung 2.0", "licenses/DL-DE-BY-2.0.txt"),
    OFL_PARK("SIL Open Font License 1.1, National Park", "fonts/OFL-NationalPark.txt"),
    OFL_NOTO("SIL Open Font License 1.1, Noto Sans", "fonts/OFL-NotoSans.txt"),
    APACHE("Apache License 2.0", "licenses/Apache-2.0.txt"),
    BSD_MAPLIBRE("BSD 2-Clause, MapLibre", "licenses/BSD-2-MapLibre.txt"),
    MIT_BROUTER("MIT License, BRouter", "licenses/BRouter-MIT.txt"),
    MIT_FST("MIT License, fst", "licenses/MIT-fst.txt"),
    AGPL("AGPL-3.0", "licenses/AGPL-3.0.txt"),
    OPENRAIL("BigScience Open RAIL-M License", "licenses/OpenRAIL-M-Supertonic.txt"),
    MIT_SUPERTONIC("MIT License, Supertonic", "licenses/MIT-Supertonic.txt"),
    MIT_ONNX("MIT License, ONNX Runtime", "licenses/MIT-onnxruntime.txt"),
}

/** Names and required attributions stay in the original, only the explanation is translated. */
private class Source(val name: String, @StringRes val what: Int, val credit: String = "", val url: String = "", val license: License? = null)

/** The attribution sits with the images themselves, so that the map and the sources page never drift apart. */
private fun imagery(id: String, name: String, url: String) = Source(name, R.string.sources_aerial, IMAGERY.first { it.id == id }.credit, url)

private val groups: List<Pair<Int, List<Source>>> = listOf(
    R.string.sources_map to listOf(
        Source("OpenStreetMap", R.string.sources_osm, "© OpenStreetMap contributors, ODbL 1.0", "https://www.openstreetmap.org/copyright", License.ODBL),
        Source("Protomaps Basemap", R.string.sources_protomaps, "Protomaps, © OpenStreetMap, Natural Earth, ESA WorldCover", "https://protomaps.com"),
        Source("BRouter", R.string.live_map, "© BRouter contributors, © OpenStreetMap contributors, ODbL 1.0", "https://brouter.de/", License.MIT_BROUTER),
        Source("OpenFreeMap", R.string.sources_openfreemap, "OpenFreeMap © OpenMapTiles Data from OpenStreetMap", "https://openfreemap.org"),
        Source(
            "ESA WorldCover 2021", R.string.sources_worldcover,
            "© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium",
            "https://esa-worldcover.org", License.CC_BY,
        ),
        Source(
            "Meta and WRI Canopy Height Maps v2", R.string.sources_canopy,
            "Meta and World Resources Institute (WRI) - 2026. Version 2 High Resolution Canopy Height Maps (CHMv2). Source imagery for CHM © 2016 Vantor.",
            "https://ai.meta.com/blog/world-resources-institute-dino-canopy-height-maps-v2/", License.CC_BY,
        ),
        Source(
            "ScenicOrNot", R.string.sources_scenic,
            "Contains information from ScenicOrNot, which is made available here under the Open Database License (ODbL).",
            "https://scenicornot.datasciencelab.co.uk", License.ODBL,
        ),
    ),
    R.string.sources_relief to listOf(
        Source(
            "Mapterhorn", R.string.sources_mapterhorn,
            "U.S. Geological Survey, 3DEP, public domain. AHN.nl, AHN5, CC BY 4.0. Direção-Geral do Território, CC BY 4.0. ČÚZK, DMR 4G, CC BY 4.0. " +
                "GUGiK, Numeryczny Model Terenu. IGN, RGE ALTI and LiDAR HD, Licence Ouverte 2.0. Scottish Government, LiDAR for Scotland, OGL v3.0.",
            url = "https://mapterhorn.com/attribution",
        ),
        Source(
            "Copernicus DEM GLO-30", R.string.sources_copernicus,
            "produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. " +
                "The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30.",
            "https://dataspace.copernicus.eu/explore-data/data-collections/copernicus-contributing-missions/collections-description/COP-DEM",
        ),
        Source(
            "DGM 1 Hamburg", R.string.sources_dem_hh,
            "Freie und Hansestadt Hamburg, Landesbetrieb Geoinformation und Vermessung (LGV), dl-de/by-2-0",
            "https://metaver.de/trefferanzeige?docuuid=A39B4E86-15E2-4BF7-BA82-66F9913D5640", License.DL_DE,
        ),
        Source("DGM 1 Schleswig-Holstein", R.string.sources_dem_sh, "© GeoBasis-DE/LVermGeo SH/CC BY 4.0", "https://geodaten.schleswig-holstein.de", License.CC_BY),
        Source("DGM1 Niedersachsen", R.string.sources_dem_ni, "Landesamt für Geoinformation und Landesvermessung Niedersachsen (LGLN), CC BY 4.0", "https://www.lgln.niedersachsen.de", License.CC_BY),
        Source(
            "MDT02 / MDT05, Instituto Geográfico Nacional", R.string.sources_dem_es, "CC-BY 4.0 scne.es",
            "https://centrodedescargas.cnig.es", License.CC_BY,
        ),
    ),
    R.string.sources_imagery to listOf(
        imagery("s2", "Sentinel-2 cloudless", "https://s2maps.eu"),
        imagery("es", "PNOA", "https://pnoa.ign.es"),
        imagery("fr", "BD ORTHO", "https://geoservices.ign.fr/bdortho"),
        imagery("nl", "PDOK Luchtfoto", "https://www.pdok.nl"),
        imagery("us", "USGS Imagery", "https://basemap.nationalmap.gov"),
        imagery("pl", "Geoportal Ortofotomapa", "https://www.geoportal.gov.pl"),
        imagery("cz", "ČÚZK Ortofoto", "https://geoportal.cuzk.gov.cz"),
        imagery("hh", "DOP Hamburg", "https://metaver.de"),
    ),
    R.string.sources_online_search to listOf(
        Source("Photon", R.string.sources_online_search, "komoot. © OpenStreetMap contributors, ODbL 1.0", "https://photon.komoot.io", License.ODBL),
        Source("CartoCiudad", R.string.sources_online_search, "CartoCiudad, CC BY 4.0 scne.es", "https://www.cartociudad.es", License.CC_BY),
        Source("Wikimedia Commons", R.string.sources_commons, "Wikimedia Commons", "https://commons.wikimedia.org"),
        Source("Mangrove", R.string.sources_mangrove, "Mangrove Reviews, CC BY 4.0", "https://mangrove.reviews", License.CC_BY),
    ),
    R.string.drive_traffic to listOf(
        Source("Autobahn GmbH", R.string.car_traffic, "Die Autobahn GmbH des Bundes", "https://autobahn.api.bund.dev"),
        Source("DGT", R.string.drive_camera_list, "Dirección General de Tráfico, CC BY", "https://nap.dgt.es/dataset/radares-fijos-dgt", License.CC_BY),
        Source("Servei Català de Trànsit", R.string.car_traffic, "Generalitat de Catalunya, Servei Català de Trànsit", "https://transit.gencat.cat/ca/el_servei/dades-estadistiques/dades-obertes/"),
        Source("Bison Futé", R.string.car_traffic, "Bison Futé / DIR, Licence Ouverte 2.0", "https://www.data.gouv.fr/datasets/evenements-routiers-sur-le-reseau-routier-national-non-concede"),
        Source("NDW", R.string.car_traffic, "Nationaal Dataportaal Wegverkeer", "https://opendata.ndw.nu"),
        Source("NYC DOT", R.string.car_traffic, "City of New York, NYC Open Data", "https://data.cityofnewyork.us/d/i4gi-tjb9"),
    ),
    R.string.sources_software to listOf(
        Source("National Park", R.string.sources_font_ui, "Copyright 2025 The National Park Project Authors", "https://github.com/benhoepner/National-Park", License.OFL_PARK),
        Source("Noto Sans", R.string.sources_font_map, "Copyright 2022 The Noto Project Authors", license = License.OFL_NOTO),
        Source("Material Symbols", R.string.sources_symbols, "Google, Apache 2.0", "https://fonts.google.com/icons", License.APACHE),
        Source("MapLibre Native", R.string.sources_maplibre, "© MapLibre contributors, MapTiler.com, Mapbox. BSD 2-Clause", "https://maplibre.org", License.BSD_MAPLIBRE),
        Source("AndroidX, Jetpack Compose, Kotlin, kotlinx", R.string.sources_android, "Google, JetBrains. Apache 2.0", license = License.APACHE),
        Source("Google Play services", R.string.google_title, "Google. Android Software Development Kit License", "https://developer.android.com/studio/terms"),
        Source("serde, memmap2, bytemuck, jni-rs", R.string.sources_rust, "Apache 2.0", license = License.APACHE),
        Source("fst", R.string.sources_fst, "© 2015 Andrew Gallant, MIT", license = License.MIT_FST),
        Source(
            "Supertonic 3, model", R.string.sources_voice_model, "Copyright (c) 2026 Supertone Inc., BigScience Open RAIL-M",
            "https://huggingface.co/Supertone/supertonic-3", License.OPENRAIL,
        ),
        Source("Supertonic, code", R.string.sources_voice_code, "Copyright (c) 2025 Supertone Inc., MIT", "https://github.com/supertone-inc/supertonic", License.MIT_SUPERTONIC),
        Source("sherpa-onnx", R.string.sources_sherpa, "k2-fsa, Apache 2.0", "https://github.com/k2-fsa/sherpa-onnx", License.APACHE),
        Source("ONNX Runtime", R.string.sources_onnx, "Copyright (c) Microsoft Corporation, MIT", "https://github.com/microsoft/onnxruntime", License.MIT_ONNX),
    ),
    R.string.sources_own to listOf(Source("Longcut", R.string.sources_longcut, "Copyright (c) 2026 norobb, AGPL-3.0", license = License.AGPL)),
)

@Composable
fun SourcesPage(m: AppModel) = SourcesContent(m.regions.orEmpty(), m::back)

/** `open` shows the details of one source with its license text instead of the list. */
@Composable
fun SourcesContent(regions: List<Meta>, onBack: () -> Unit, open: String? = null, scrollTo: Int = 0) {
    var shown by rememberSaveable { mutableStateOf(open) }
    val list = rememberLazyListState(scrollTo)
    val ctx = LocalContext.current
    val web = LocalUriHandler.current
    val photos = remember { photoPairs(ctx).flatMap { listOf(it.left, it.right) } }
    val source = groups.asSequence().flatMap { it.second }.firstOrNull { it.name == shown }
    if (source != null) {
        BackHandler { shown = null }
        Detail(source) { shown = null }
        return
    }
    ListPage(stringResource(R.string.sources_title), onBack, list) {
        if (regions.isNotEmpty()) {
            header { stringResource(R.string.sources_regions) }
            itemsIndexed(regions) { i, r ->
                SegmentedListItem(
                    shapes = ListItemDefaults.segmentedShapes(i, regions.size),
                    colors = rowColors(),
                    supportingContent = { Text((r.attribution + listOfNotNull(dataDate(r.osmDate))).joinToString("\n")) },
                ) { Text(r.name) }
            }
        }
        groups.forEach { (title, sources) ->
            header { stringResource(title) }
            itemsIndexed(sources) { i, s ->
                SegmentedListItem(
                    onClick = { shown = s.name },
                    shapes = ListItemDefaults.segmentedShapes(i, sources.size),
                    colors = rowColors(),
                    supportingContent = { Text(stringResource(s.what)) },
                ) { Text(s.name) }
            }
        }
        header { stringResource(R.string.sources_photos) }
        itemsIndexed(photos) { i, p ->
            SegmentedListItem(
                onClick = { runCatching { web.openUri(p.sourceUrl) } },
                shapes = ListItemDefaults.segmentedShapes(i, photos.size),
                colors = rowColors(),
                trailingContent = { Icon(painterResource(R.drawable.ic_open), null) },
                supportingContent = { Text(stringResource(R.string.pairs_credit, p.author, p.license)) },
            ) { Text(p.text(LocalConfiguration.current.locales[0].language)) }
        }
    }
}

@Composable
private fun dataDate(iso: String): String? {
    val date = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return null
    val locale = LocalConfiguration.current.locales[0]
    return stringResource(R.string.sources_date, date.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMMMy"), locale)))
}

@Composable
private fun Detail(s: Source, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val web = LocalUriHandler.current
    // The fixed line breaks of the originals would break mid-sentence on a phone.
    val paragraphs = remember(s) {
        s.license?.let { l -> ctx.assets.open(l.asset).bufferedReader().use { it.readText() } }
            ?.split(Regex("\n\\s*\n"))?.map { p -> p.lines().joinToString(" ") { it.trim().trimStart('#').trim() }.trim() }
            ?.filter { it.isNotEmpty() }.orEmpty()
    }
    ListPage(s.name, onBack) {
        item {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, if (s.url.isEmpty()) 1 else 2),
                colors = rowColors(),
                supportingContent = if (s.credit.isEmpty()) null else ({ SelectionContainer { Text(s.credit) } }),
            ) { Text(stringResource(s.what)) }
        }
        if (s.url.isNotEmpty()) item {
            SegmentedListItem(
                onClick = { runCatching { web.openUri(s.url) } },
                shapes = ListItemDefaults.segmentedShapes(1, 2),
                colors = rowColors(),
                trailingContent = { Icon(painterResource(R.drawable.ic_open), null) },
                supportingContent = { Text(s.url) },
            ) { Text(stringResource(R.string.sources_web)) }
        }
        s.license?.let { l -> header { l.title } }
        items(paragraphs) { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium) }
    }
}
